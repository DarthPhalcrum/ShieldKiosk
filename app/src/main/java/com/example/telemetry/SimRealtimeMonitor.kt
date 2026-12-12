package com.example.telemetry

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import android.telephony.PhoneStateListener
import android.telephony.ServiceState
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.example.data.KioskDao
import com.example.data.PolicyConfigEntity
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * WHAT THIS CLASS DOES (EXPLAINED FOR A BEGINNER):
 * Instead of waiting for someone to manually press a "Refresh" button, `SimRealtimeMonitor` keeps
 * a single, battery-friendly set of ears open for SIM tray and cellular subscription changes!
 *
 * HOW IT DETECTS CHANGES IMMEDIATELY (SECTION 2.1):
 * 1. `SubscriptionManager.OnSubscriptionsChangedListener` — fires immediately when a SIM card is
 *    inserted, removed, or swapped on Android 7.0+.
 * 2. Dynamic `BroadcastReceiver("android.intent.action.SIM_STATE_CHANGED")` — catches raw tray
 *    state transitions (`ABSENT`, `NOT_READY`, `READY`, `LOCKED`).
 * 3. `TelephonyCallback.ServiceStateListener` (Android 12+) / `PhoneStateListener` (Android 7–11) —
 *    catches mobile network operator & radio registration shifts.
 * 4. **Periodic Reconciliation + Heartbeat Gap Detection** — verifies SIM slots every 45 seconds
 *    while active and records `MONITORING_INTERRUPTED_OR_RESUMED` if the app/device was off for an
 *    extended window!
 *
 * MEMORY & DUPLICATION SAFETY:
 * Uses `AtomicBoolean` + `Mutex` so listeners are NEVER registered twice and concurrent callbacks
 * are debounced cleanly without race conditions.
 */
class SimRealtimeMonitor(
    context: Context,
    private val dao: KioskDao,
    private val simStatusManager: SimStatusManager,
    private val appScope: CoroutineScope,
    private val deviceBaselineManager: DeviceBaselineAndClockManager? = null
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val isStarted = AtomicBoolean(false)
    private val checkMutex = Mutex()

    private var reconciliationJob: Job? = null
    private var subscriptionListener: SubscriptionManager.OnSubscriptionsChangedListener? = null
    private var simBroadcastReceiver: BroadcastReceiver? = null
    private var modernTelephonyCallback: Any? = null

    @Suppress("DEPRECATION")
    private var legacyPhoneStateListener: PhoneStateListener? = null

    @Volatile
    var onSlotsUpdatedCallback: ((List<SimStatusManager.ObservedSimSlot>) -> Unit)? = null

    @Volatile
    private var lastTriggerAtMs: Long = 0L

    fun startMonitoring() {
        if (!isStarted.compareAndSet(false, true)) return

        checkHeartbeatGapOnStartup()
        registerSubscriptionObserver()
        registerSimStateBroadcastReceiver()
        registerTelephonyServiceObserver()

        reconciliationJob = appScope.launch {
            while (isActive) {
                delay(RECONCILIATION_INTERVAL_MS)
                recordHeartbeatNow()
                triggerReconciliation(SimStatusManager.METHOD_PERIODIC_RECONCILIATION, debounceMs = 1_500L)
            }
        }
    }

    fun stopMonitoring() {
        if (!isStarted.compareAndSet(true, false)) return
        reconciliationJob?.cancel()
        reconciliationJob = null

        val subManager = appContext.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
        subscriptionListener?.let { listener ->
            runCatching { subManager?.removeOnSubscriptionsChangedListener(listener) }
        }
        subscriptionListener = null

        simBroadcastReceiver?.let { receiver ->
            runCatching { appContext.unregisterReceiver(receiver) }
        }
        simBroadcastReceiver = null

        val tm = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (modernTelephonyCallback as? TelephonyCallback)?.let { cb ->
                runCatching { tm?.unregisterTelephonyCallback(cb) }
            }
            modernTelephonyCallback = null
        } else {
            @Suppress("DEPRECATION")
            legacyPhoneStateListener?.let { listener ->
                runCatching { tm?.listen(listener, PhoneStateListener.LISTEN_NONE) }
            }
            legacyPhoneStateListener = null
        }
    }

    private fun checkHeartbeatGapOnStartup() {
        val nowMs = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowBootCount = DeviceBaselineAndClockManager.queryBootCount(appContext)
        val prevHeartbeat = prefs.getLong(KEY_LAST_HEARTBEAT_MS, 0L)
        val prevElapsed = prefs.getLong(KEY_LAST_ELAPSED_MS, -1L)
        val prevBootCount = prefs.getInt(KEY_LAST_BOOT_COUNT, -1)

        val rebootDetected = simStatusManager.hasPendingBootAfterShutdown() ||
            (prevElapsed >= 0L && nowElapsed + 2_000L < prevElapsed) ||
            (prevBootCount > 0 && nowBootCount > prevBootCount) ||
            (prevHeartbeat > 0L && (nowMs - prevHeartbeat) >= MONITORING_GAP_THRESHOLD_MS)

        if (rebootDetected) {
            simStatusManager.markBootSessionStarted()
        }
        recordHeartbeatNow()

        appScope.launch {
            val cfg = dao.getPolicyConfigOnce() ?: PolicyConfigEntity()
            if (deviceBaselineManager != null) {
                val res = deviceBaselineManager.performControlledStartupReconciliation(
                    deviceId = cfg.deviceId,
                    isBootEvent = rebootDetected
                )
                onSlotsUpdatedCallback?.invoke(res.slots)
            }
            if (prevHeartbeat > 0L) {
                val gapMs = nowMs - prevHeartbeat
                // If monitoring was inactive for > 3 minutes, record transparent interruption/resumption
                if (gapMs >= MONITORING_GAP_THRESHOLD_MS) {
                    val gapSec = gapMs / 1000L
                    simStatusManager.recordMonitoringInterruptionOrResume(
                        deviceId = cfg.deviceId,
                        gapDurationSeconds = gapSec,
                        reasonSummary = "SIM & data monitoring resumed after ${gapSec}s inactive interval (device power-off, OS restart, or process standby). Running immediate hardware reconciliation."
                    )
                }
            }
            if (deviceBaselineManager == null) {
                triggerReconciliation(SimStatusManager.METHOD_BOOT_RECONCILIATION, debounceMs = 0L)
            }
            if (rebootDetected) {
                delay(POST_BOOT_SETTLE_VERIFICATION_DELAY_MS)
                if (isStarted.get() && !simStatusManager.isDeviceShuttingDown()) {
                    triggerReconciliation(SimStatusManager.METHOD_BOOT_RECONCILIATION, debounceMs = 0L)
                }
            }
        }
    }

    private fun recordHeartbeatNow() {
        prefs.edit()
            .putLong(KEY_LAST_HEARTBEAT_MS, System.currentTimeMillis())
            .putLong(KEY_LAST_ELAPSED_MS, SystemClock.elapsedRealtime())
            .putInt(KEY_LAST_BOOT_COUNT, DeviceBaselineAndClockManager.queryBootCount(appContext))
            .apply()
    }

    @SuppressLint("MissingPermission")
    private fun registerSubscriptionObserver() {
        val subManager = appContext.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
            ?: return
        val listener = object : SubscriptionManager.OnSubscriptionsChangedListener() {
            override fun onSubscriptionsChanged() {
                triggerReconciliation(SimStatusManager.METHOD_SUBSCRIPTION_LISTENER, debounceMs = 350L)
            }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                subManager.addOnSubscriptionsChangedListener(appContext.mainExecutor, listener)
            } else {
                subManager.addOnSubscriptionsChangedListener(listener)
            }
            subscriptionListener = listener
        }
    }

    private fun registerSimStateBroadcastReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == ACTION_SIM_STATE_CHANGED) {
                    triggerReconciliation(SimStatusManager.METHOD_SIM_STATE_BROADCAST, debounceMs = 350L)
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(ACTION_SIM_STATE_CHANGED),
                ContextCompat.RECEIVER_EXPORTED
            )
            simBroadcastReceiver = receiver
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerTelephonyServiceObserver() {
        if (!simStatusManager.hasPhoneStatePermission()) return
        val tm = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val cb = object : TelephonyCallback(), TelephonyCallback.ServiceStateListener {
                    override fun onServiceStateChanged(serviceState: ServiceState) {
                        triggerReconciliation(SimStatusManager.METHOD_TELEPHONY_CALLBACK, debounceMs = 800L)
                    }
                }
                tm.registerTelephonyCallback(appContext.mainExecutor, cb)
                modernTelephonyCallback = cb
            } else {
                @Suppress("DEPRECATION")
                val listener = object : PhoneStateListener() {
                    @Deprecated("Deprecated in API 31")
                    override fun onServiceStateChanged(serviceState: ServiceState?) {
                        triggerReconciliation(SimStatusManager.METHOD_TELEPHONY_CALLBACK, debounceMs = 800L)
                    }
                }
                @Suppress("DEPRECATION")
                tm.listen(listener, PhoneStateListener.LISTEN_SERVICE_STATE)
                legacyPhoneStateListener = listener
            }
        }
    }

    fun triggerReconciliation(detectionMethod: String, debounceMs: Long = 300L) {
        if (simStatusManager.isDeviceShuttingDown() && detectionMethod != SimStatusManager.METHOD_BOOT_RECONCILIATION) {
            return
        }

        val nowMs = System.currentTimeMillis()
        if (debounceMs > 0L && (nowMs - lastTriggerAtMs) < debounceMs) {
            return
        }
        lastTriggerAtMs = nowMs

        appScope.launch {
            checkMutex.withLock {
                if (simStatusManager.isDeviceShuttingDown() && detectionMethod != SimStatusManager.METHOD_BOOT_RECONCILIATION) {
                    return@withLock
                }
                recordHeartbeatNow()
                val cfg = dao.getPolicyConfigOnce() ?: PolicyConfigEntity()
                val slots = simStatusManager.inspectSimAndDetectChanges(
                    deviceId = cfg.deviceId,
                    detectionMethod = detectionMethod
                )
                onSlotsUpdatedCallback?.invoke(slots)
            }
        }
    }

    companion object {
        const val ACTION_SIM_STATE_CHANGED = "android.intent.action.SIM_STATE_CHANGED"
        private const val PREFS_NAME = "shield_sim_monitor_heartbeat"
        private const val KEY_LAST_HEARTBEAT_MS = "last_heartbeat_ms"
        private const val KEY_LAST_ELAPSED_MS = "last_elapsed_ms"
        private const val KEY_LAST_BOOT_COUNT = "last_boot_count"
        private const val RECONCILIATION_INTERVAL_MS = 900_000L // 15-minute relaxed battery-saving interval
        private const val MONITORING_GAP_THRESHOLD_MS = 180_000L
        private const val POST_BOOT_SETTLE_VERIFICATION_DELAY_MS = 15_000L
    }
}
