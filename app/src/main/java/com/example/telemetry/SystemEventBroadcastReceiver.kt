package com.example.telemetry

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.UserManager
import com.example.MainActivity
import com.example.audit.AuditLogManager
import com.example.data.KioskDatabase
import com.example.data.PolicyConfigEntity
import com.example.policy.KioskPolicyManager
import com.example.security.AdminAuthenticationManager
import com.example.security.CrashRecoveryManager
import com.example.security.SecurityHoldManager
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
 */
class SystemEventBroadcastReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appContext = context.applicationContext
        val crashGuard = CrashRecoveryManager(appContext)

        if ((action == Intent.ACTION_LOCKED_BOOT_COMPLETED || action == Intent.ACTION_BOOT_COMPLETED) &&
            crashGuard.isCrashLoopDetected()
        ) {
            return
        }

        val isUserUnlocked = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            (appContext.getSystemService(Context.USER_SERVICE) as? UserManager)?.isUserUnlocked ?: true
        } else {
            true
        }
        if (action == Intent.ACTION_LOCKED_BOOT_COMPLETED || action == Intent.ACTION_BOOT_COMPLETED) {
            // Synchronously mark boot grace before async work or early return so rapid SIM/clock
            // broadcasts during startup never race against reconciliation.
            runCatching {
                val prefs = appContext.getSharedPreferences(SimStatusManager.PREFS_SHUTDOWN, Context.MODE_PRIVATE)
                prefs.edit()
                    .putBoolean(SimStatusManager.KEY_PENDING_BOOT_RECONCILIATION, true)
                    .putLong(
                        SimStatusManager.KEY_BOOT_GRACE_UNTIL_ELAPSED_MS,
                        android.os.SystemClock.elapsedRealtime() + SimStatusManager.DEFAULT_BOOT_GRACE_WINDOW_MS
                    )
                    .apply()
            }
        }

        if (action == Intent.ACTION_LOCKED_BOOT_COMPLETED && !isUserUnlocked) {
            launchKioskForegroundActivity(appContext)
            return
        }

        // Handle Device Shutdown / Power-off IMMEDIATELY and record pre-shutdown state
        if (action == Intent.ACTION_SHUTDOWN ||
            action == "android.intent.action.QUICKBOOT_POWEROFF" ||
            action == "com.htc.intent.action.QUICKBOOT_POWEROFF"
        ) {
            val pendingShutdown = goAsync()
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                try {
                    val db = KioskDatabase.getInstance(appContext)
                    val dao = db.kioskDao()
                    val auditManager = AuditLogManager(appContext, dao)
                    val adminAuth = AdminAuthenticationManager(appContext)
                    val policyManager = KioskPolicyManager(appContext)
                    val holdManager = SecurityHoldManager(
                        context = appContext,
                        dao = dao,
                        auditLogManager = auditManager,
                        adminAuthManager = adminAuth,
                        policyManager = policyManager
                    )
                    val simManager = SimStatusManager(appContext, dao, auditManager, holdManager)
                    val baselineManager = DeviceBaselineAndClockManager(appContext, dao, auditManager, simManager)
                    val config = dao.getPolicyConfigOnce() ?: PolicyConfigEntity()
                    simManager.recordDeviceShutdown(config.deviceId)
                    baselineManager.recordDeviceShutdownTimestamp(config.deviceId)

                    auditManager.logEvent(
                        deviceId = config.deviceId,
                        eventType = AuditLogManager.EventTypes.DEVICE_SHUTDOWN_OBSERVED,
                        summary = "Device power-off broadcast ($action) observed. Pre-shutdown SIM and clock baseline preserved synchronously.",
                        relatedService = "SystemShutdownReceiver",
                        isCriticalSecurityEvent = false,
                        eventCategory = AuditLogManager.Categories.INFORMATIONAL
                    )
                } finally {
                    runCatching { pendingShutdown?.finish() }
                }
            }
            return
        }

        if (!isUserUnlocked) return

        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val db = KioskDatabase.getInstance(appContext)
                val dao = db.kioskDao()
                val auditManager = AuditLogManager(appContext, dao)
                val adminAuth = AdminAuthenticationManager(appContext)
                val policyManager = KioskPolicyManager(appContext)
                val holdManager = SecurityHoldManager(
                    context = appContext,
                    dao = dao,
                    auditLogManager = auditManager,
                    adminAuthManager = adminAuth,
                    policyManager = policyManager
                )
                val simManager = SimStatusManager(appContext, dao, auditManager, holdManager)
                val baselineManager = DeviceBaselineAndClockManager(appContext, dao, auditManager, simManager)
                val config = dao.getPolicyConfigOnce() ?: PolicyConfigEntity()
                val activeHold = holdManager.getActiveHoldOnce()

                when (action) {
                    Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_LOCKED_BOOT_COMPLETED -> {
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
                            auditManager.logEvent(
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
                            val dataManager = DataUsageManager(appContext, dao, auditManager, holdManager)
                            dataManager.sampleAndEvaluateUsage(
                                config = config,
                                activeSimSlot = primarySlot?.slotLabel ?: "SIM SLOT 1",
                                carrierName = primarySlot?.carrierName ?: "Unavailable",
                                isHotspotActive = false
                            )
                            // If a new hold was triggered by genuine SIM/data rule, pull Hold UI to front!
                            if (holdManager.getActiveHoldOnce() != null) {
                                launchKioskForegroundActivity(appContext)
                            }
                        }
                    }

                    SimRealtimeMonitor.ACTION_SIM_STATE_CHANGED -> {
                        baselineManager.ensureBaselineEstablished(config.deviceId)
                        simManager.inspectSimAndDetectChanges(
                            deviceId = config.deviceId,
                            detectionMethod = SimStatusManager.METHOD_SIM_STATE_BROADCAST
                        )
                        if (holdManager.getActiveHoldOnce() != null && !config.isMaintenanceMode && !config.isDeviceRetired) {
                            launchKioskForegroundActivity(appContext)
                        }
                    }

                    Intent.ACTION_TIME_CHANGED,
                    Intent.ACTION_TIMEZONE_CHANGED,
                    Intent.ACTION_DATE_CHANGED -> {
                        baselineManager.evaluateClockOrTimezoneEvent(
                            deviceId = config.deviceId,
                            action = action
                        )
                    }
                }
            } finally {
                runCatching { pendingResult?.finish() }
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
}
