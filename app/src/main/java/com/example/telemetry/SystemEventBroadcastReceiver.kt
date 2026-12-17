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
            // Synchronously mark Direct-Boot safe boot grace for BOTH SIM & Clock managers before
            // async work or early Direct-Boot return so rapid SIM/timezone broadcasts never race!
            val nowElapsed = runCatching { android.os.SystemClock.elapsedRealtime() }.getOrDefault(0L)
            SimStatusManager.markDirectBootSimSignalSynchronously(appContext, nowElapsed)
            DeviceBaselineAndClockManager.markDirectBootClockSignalSynchronously(appContext, nowElapsed)
            if (isUserUnlocked) {
                runCatching {
                    val services = KioskServiceLocator.getInstance(appContext)
                    services.deviceBaselineAndClockManager.markSystemBootBroadcastReceived()
                }
            }
        }

        if (action == Intent.ACTION_LOCKED_BOOT_COMPLETED && !isUserUnlocked) {
            launchKioskForegroundActivity(appContext)
            return
        }

        // Handle Device Shutdown / Power-off IMMEDIATELY and record pre-shutdown state synchronously
        // on the shared singleton SimStatusManager so live SimRealtimeMonitor ignores radio teardown!
        if (action == Intent.ACTION_SHUTDOWN ||
            action == "android.intent.action.QUICKBOOT_POWEROFF" ||
            action == "com.htc.intent.action.QUICKBOOT_POWEROFF"
        ) {
            if (isUserUnlocked) {
                runCatching {
                    KioskServiceLocator.getInstance(appContext).simStatusManager.recordDeviceShutdown("SHUTDOWN")
                }
            }
            val pendingShutdown = goAsync()
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                try {
                    if (!isUserUnlocked) return@launch
                    val services = KioskServiceLocator.getInstance(appContext)
                    val dao = services.dao
                    val auditManager = services.auditLogManager
                    val simManager = services.simStatusManager
                    val baselineManager = services.deviceBaselineAndClockManager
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
                // Reuse the process-wide singleton service locator so AuditLogManager.writeMutex,
                // SimStatusManager.inspectMutex, and DeviceBaselineAndClockManager.mutex are shared!
                val services = KioskServiceLocator.getInstance(appContext)
                val dao = services.dao
                val auditManager = services.auditLogManager
                val policyManager = services.policyManager
                val holdManager = services.securityHoldManager
                val simManager = services.simStatusManager
                val baselineManager = services.deviceBaselineAndClockManager
                val dataManager = services.dataUsageManager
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
