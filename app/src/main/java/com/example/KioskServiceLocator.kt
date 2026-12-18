package com.example

import android.content.Context
import com.example.audit.AuditLogManager
import com.example.data.KioskDao
import com.example.data.KioskDatabase
import com.example.media.KioskMediaManager
import com.example.policy.KioskPolicyManager
import com.example.reporting.CsvReportGenerator
import com.example.reporting.NetworkPrintController
import com.example.reporting.PdfReportGenerator
import com.example.security.AdminAuthenticationManager
import com.example.security.CrashRecoveryManager
import com.example.security.SecurityHoldManager
import com.example.sync.OfflineSyncEngine
import com.example.telemetry.AppCacheMaintenanceManager
import com.example.telemetry.AppDataUsageManager
import com.example.telemetry.CommunicationAuditManager
import com.example.telemetry.DataUsageManager
import com.example.telemetry.DeviceBaselineAndClockManager
import com.example.telemetry.DeviceStatusManager
import com.example.telemetry.SimRealtimeMonitor
import com.example.telemetry.SimStatusManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * WHAT THIS CLASS DOES (EXPLAINED FOR A BEGINNER):
 * Wires together all of ShieldKiosk's helper managers in one place using simple **Constructor
 * Injection**, installs `CrashRecoveryManager`, and coordinates real-time SIM monitoring, per-app
 * data attribution, configurable IT Security Holds, and PDF/CSV report generation!
 *
 * DEPENDENCIES:
 * Uses `applicationContext` exclusively so zero `Activity` screen references are ever leaked in RAM.
 */
class KioskServiceLocator(context: Context) {
    private val appContext = context.applicationContext
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val crashRecoveryManager = CrashRecoveryManager(appContext).also {
        it.installSafeUncaughtExceptionHandler()
        it.applySavedStrictModeIfEnabled()
    }

    val database: KioskDatabase = KioskDatabase.getInstance(appContext)
    val dao: KioskDao = database.kioskDao()

    val auditLogManager = AuditLogManager(appContext, dao)
    val adminAuthManager = AdminAuthenticationManager(appContext)
    val policyManager = KioskPolicyManager(appContext)
    val securityHoldManager = SecurityHoldManager(
        context = appContext,
        dao = dao,
        auditLogManager = auditLogManager,
        adminAuthManager = adminAuthManager,
        policyManager = policyManager
    )

    val deviceStatusManager = DeviceStatusManager(appContext)
    val dataUsageManager = DataUsageManager(
        context = appContext,
        dao = dao,
        auditLogManager = auditLogManager,
        securityHoldManager = securityHoldManager
    )
    val appDataUsageManager = AppDataUsageManager(
        context = appContext,
        dao = dao,
        auditLogManager = auditLogManager
    )
    val appCacheMaintenanceManager = AppCacheMaintenanceManager(
        context = appContext,
        dao = dao,
        auditLogManager = auditLogManager,
        policyManager = policyManager
    )
    val simStatusManager = SimStatusManager(
        context = appContext,
        dao = dao,
        auditLogManager = auditLogManager,
        securityHoldManager = securityHoldManager
    )
    val deviceBaselineAndClockManager = DeviceBaselineAndClockManager(
        context = appContext,
        dao = dao,
        auditLogManager = auditLogManager,
        simStatusManager = simStatusManager
    )
    val simRealtimeMonitor = SimRealtimeMonitor(
        context = appContext,
        dao = dao,
        simStatusManager = simStatusManager,
        appScope = appScope,
        deviceBaselineManager = deviceBaselineAndClockManager
    )

    val communicationAuditManager =
        CommunicationAuditManager(appContext, dao, auditLogManager, appScope)
    val offlineSyncEngine = OfflineSyncEngine(appContext, dao, auditLogManager, appScope)
    val pdfReportGenerator = PdfReportGenerator(appContext)
    val csvReportGenerator = CsvReportGenerator(appContext)
    val networkPrintController = NetworkPrintController()
    val mediaManager = KioskMediaManager(appContext)
    val callAudioRouteManager = com.example.telephony.CallAudioRouteManager(appContext)

    private val persistentPrefs = appContext.getSharedPreferences(PREFS_PERSISTENT_STATE, Context.MODE_PRIVATE)

    fun getCachedAcceptedTermsVersion(): Int {
        return persistentPrefs.getInt(KEY_ACCEPTED_TERMS_VERSION, -1)
    }

    fun getCachedAcceptedTermsTimestamp(): Long {
        return persistentPrefs.getLong(KEY_ACCEPTED_TERMS_TIME_MS, 0L)
    }

    fun setCachedAcceptedTerms(version: Int, timestampMs: Long) {
        persistentPrefs.edit()
            .putInt(KEY_ACCEPTED_TERMS_VERSION, version)
            .putLong(KEY_ACCEPTED_TERMS_TIME_MS, timestampMs)
            .apply()
    }

    companion object {
        private const val PREFS_PERSISTENT_STATE = "shield_kiosk_persistent_state"
        private const val KEY_ACCEPTED_TERMS_VERSION = "accepted_terms_version"
        private const val KEY_ACCEPTED_TERMS_TIME_MS = "accepted_terms_time_ms"

        @Volatile
        private var INSTANCE: KioskServiceLocator? = null

        fun getInstanceOrNull(): KioskServiceLocator? = INSTANCE

        fun getInstance(context: Context): KioskServiceLocator {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: KioskServiceLocator(context).also { INSTANCE = it }
            }
        }
    }
}
