package com.example.telemetry

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.UserManager
import com.example.KioskServiceLocator
import com.example.MainActivity
import com.example.audit.AuditLogManager
import com.example.data.PolicyConfigEntity
import com.example.security.CrashRecoveryManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * WHAT THIS CLASS DOES (EXPLAINED FOR A BEGINNER):
 * Listens for Android operating-system broadcasts when:
 * 1. The phone turns back on (`LOCKED_BOOT_COMPLETED` / `BOOT_COMPLETED`) — restores configured
 *    POS Shield layers OR brings up an active **Device Security Hold** immediately!
 * 2. A SIM card state changes (`android.intent.action.SIM_STATE_CHANGED`) — reconciles SIM slots
 *    even if the app UI is in the background!
 * 3. Someone adjusts the phone's clock or timezone (`TIME_SET` / `TIMEZONE_CHANGED`).
 *
 * Calls `goAsync()` immediately and performs all SharedPreferences, Room, and service-locator work
 * asynchronously off the main thread so broadcasts never block the UI thread or trigger ANRs.
 */
class SystemEventBroadcastReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appContext = context.applicationContext
        val isUserUnlocked = isDeviceUserUnlocked(appContext)
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + ioDispatcher).launch {
            try {
                handleBroadcastAsync(appContext, action, isUserUnlocked)
            } finally {
                runCatching { pendingResult?.finish() }
            }
        }
    }

    private fun isDeviceUserUnlocked(appContext: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            (appContext.getSystemService(Context.USER_SERVICE) as? UserManager)?.isUserUnlocked ?: true
        } else {
            true
        }
    }

    private suspend fun handleBroadcastAsync(
        appContext: Context,
        action: String,
        isUserUnlocked: Boolean
    ) {
        val isBootAction = action == Intent.ACTION_LOCKED_BOOT_COMPLETED || action == Intent.ACTION_BOOT_COMPLETED
        if (isBootAction) {
            if (CrashRecoveryManager(appContext).isCrashLoopDetected()) return
            val nowElapsed = runCatching { android.os.SystemClock.elapsedRealtime() }.getOrDefault(0L)
            SimStatusManager.markDirectBootSimSignalSynchronously(appContext, nowElapsed)
            DeviceBaselineAndClockManager.markDirectBootClockSignalSynchronously(appContext, nowElapsed)
            if (action == Intent.ACTION_LOCKED_BOOT_COMPLETED && !isUserUnlocked) {
                launchKioskForegroundActivity(appContext)
                return
            }
        }

        if (!isUserUnlocked) return

        if (isShutdownAction(action)) {
            handleShutdownAsync(appContext, action)
            return
        }

        // Reuse the process-wide singleton service locator so AuditLogManager.writeMutex,
        // SimStatusManager.inspectMutex, and DeviceBaselineAndClockManager.mutex are shared!
        val services = KioskServiceLocator.getInstance(appContext)
        val config = services.dao.getPolicyConfigOnce() ?: PolicyConfigEntity()

        when (action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_LOCKED_BOOT_COMPLETED -> {
                handleBootUnlockedAsync(appContext, services, config, action)
            }
            SimRealtimeMonitor.ACTION_SIM_STATE_CHANGED -> {
                services.deviceBaselineAndClockManager.ensureBaselineEstablished(config.deviceId)
                services.simStatusManager.inspectSimAndDetectChanges(
                    deviceId = config.deviceId,
                    detectionMethod = SimStatusManager.METHOD_SIM_STATE_BROADCAST
                )
                if (services.securityHoldManager.getActiveHoldOnce() != null &&
                    !config.isMaintenanceMode &&
                    !config.isDeviceRetired
                ) {
                    launchKioskForegroundActivity(appContext)
                }
            }
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_DATE_CHANGED -> {
                services.deviceBaselineAndClockManager.evaluateClockOrTimezoneEvent(
                    deviceId = config.deviceId,
                    action = action
                )
            }
        }
    }

    private fun isShutdownAction(action: String): Boolean {
        return action == Intent.ACTION_SHUTDOWN ||
            action == "android.intent.action.QUICKBOOT_POWEROFF" ||
            action == "com.htc.intent.action.QUICKBOOT_POWEROFF"
    }

    private suspend fun handleShutdownAsync(appContext: Context, action: String) {
        val services = KioskServiceLocator.getInstance(appContext)
        val config = services.dao.getPolicyConfigOnce() ?: PolicyConfigEntity()
        services.simStatusManager.recordDeviceShutdown(config.deviceId)
        services.deviceBaselineAndClockManager.recordDeviceShutdownTimestamp(config.deviceId)
        services.auditLogManager.logEvent(
            deviceId = config.deviceId,
            eventType = AuditLogManager.EventTypes.DEVICE_SHUTDOWN_OBSERVED,
            summary = "Device power-off broadcast ($action) observed. Pre-shutdown SIM and clock baseline preserved.",
            relatedService = "SystemShutdownReceiver",
            isCriticalSecurityEvent = false,
            eventCategory = AuditLogManager.Categories.INFORMATIONAL
        )
    }

    private suspend fun handleBootUnlockedAsync(
        appContext: Context,
        services: KioskServiceLocator,
        config: PolicyConfigEntity,
        action: String
    ) {
        val baselineManager = services.deviceBaselineAndClockManager
        val policyManager = services.policyManager
        val holdManager = services.securityHoldManager
        val activeHold = holdManager.getActiveHoldOnce()

        baselineManager.markSystemBootBroadcastReceived()
        policyManager.applyEnterprisePolicies(config)

        val shouldAutoLaunch = (
            activeHold != null ||
                config.posLayer1DefaultHomeEnabled ||
                config.posLayer3LockTaskEnabled
            ) &&
            !config.isMaintenanceMode &&
            !config.isDeviceRetired

        if (shouldAutoLaunch) {
            launchKioskForegroundActivity(appContext)
        }

        if (action == Intent.ACTION_BOOT_COMPLETED) {
            services.auditLogManager.logEvent(
                deviceId = config.deviceId,
                eventType = "DEVICE_REBOOT_OBSERVED",
                summary = "Device restarted (BOOT_COMPLETED). State=${policyManager.resolveOperatingState(config)}, ActiveSecurityHold=${activeHold != null}, L1=${config.posLayer1DefaultHomeEnabled}, L2=${config.posLayer2AdminGuardEnabled}, L3=${config.posLayer3LockTaskEnabled}.",
                relatedService = "SystemBootReceiver",
                isCriticalSecurityEvent = false,
                eventCategory = AuditLogManager.Categories.INFORMATIONAL
            )
            val recon = baselineManager.performControlledStartupReconciliation(
                deviceId = config.deviceId,
                isBootEvent = true
            )
            val primarySlot = recon.slots.firstOrNull { it.isSimPresent } ?: recon.slots.firstOrNull()
            services.dataUsageManager.sampleAndEvaluateUsage(
                config = config,
                activeSimSlot = primarySlot?.slotLabel ?: "SIM SLOT 1",
                carrierName = primarySlot?.carrierName ?: "Unavailable",
                isHotspotActive = false
            )
            if (holdManager.getActiveHoldOnce() != null) {
                launchKioskForegroundActivity(appContext)
            }
        }
    }

    private fun launchKioskForegroundActivity(appContext: Context) {
        runCatching {
            val launchIntent = Intent(appContext, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            appContext.startActivity(launchIntent)
        }
    }

    companion object {
        @Volatile
        internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    }
}
