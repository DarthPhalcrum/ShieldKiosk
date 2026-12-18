package com.example

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.UserManager
import android.os.storage.StorageManager
import android.provider.Settings
import android.telephony.TelephonyManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.audit.AuditLogManager
import com.example.data.AppCacheClearEventEntity
import com.example.data.AuditEventEntity
import com.example.data.ItSimRegistrationEntity
import com.example.data.KioskDao
import com.example.data.KioskDatabase
import com.example.data.PolicyConfigEntity
import com.example.policy.KioskPolicyManager
import com.example.reporting.PdfReportGenerator
import com.example.security.AdminAuthenticationManager
import com.example.security.SecurityHoldManager
import com.example.sync.OfflineSyncEngine
import com.example.telemetry.AppCacheMaintenanceManager
import com.example.telemetry.CommunicationAuditManager
import com.example.telemetry.DataUsageManager
import com.example.telemetry.DeviceBaselineAndClockManager
import com.example.telemetry.DeviceStatusManager
import com.example.telemetry.SimStatusManager
import com.example.telemetry.SystemEventBroadcastReceiver
import com.example.telephony.CallAudioRouteManager
import com.example.ui.AdminConsoleScreen
import com.example.ui.AdminDeviceIdentityTab
import com.example.ui.KioskDashboardScreen
import com.example.ui.theme.ShieldKioskTheme
import com.example.viewmodel.KioskViewModel
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Targeted regression suite covering all 12 PR #1 review findings and all 5 v2.14 audit bugs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PrReviewAndV214AuditRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: KioskDatabase
    private lateinit var dao: KioskDao
    private lateinit var auditManager: AuditLogManager
    private lateinit var authManager: AdminAuthenticationManager
    private lateinit var policyManager: KioskPolicyManager
    private lateinit var holdManager: SecurityHoldManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearAllPrefs()
        database = Room.inMemoryDatabaseBuilder(context, KioskDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.kioskDao()
        auditManager = AuditLogManager(context, dao, freeSpaceProviderBytes = { 500_000_000L })
        authManager = AdminAuthenticationManager(context)
        policyManager = KioskPolicyManager(context)
        holdManager = SecurityHoldManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            adminAuthManager = authManager,
            policyManager = policyManager
        )
    }

    @After
    fun tearDown() {
        SystemEventBroadcastReceiver.ioDispatcher = Dispatchers.IO
        database.close()
        clearAllPrefs()
    }

    private fun clearAllPrefs() {
        listOf(
            "shield_baseline_clock_prefs",
            SimStatusManager.PREFS_SHUTDOWN,
            "shield_kiosk_admin_vault"
        ).forEach { name ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        val dpCtx = context.createDeviceProtectedStorageContext()
        listOf(
            "shield_kiosk_dp_sim_boot",
            "shield_baseline_dp_clock_boot"
        ).forEach { name ->
            dpCtx.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    private fun simSlot(
        slotIndex: Int,
        present: Boolean,
        stateCode: Int = if (present) TelephonyManager.SIM_STATE_READY else TelephonyManager.SIM_STATE_ABSENT,
        carrier: String = if (present) "Econet Wireless" else "No SIM Card",
        subId: String = if (present) "Sub#10" else "None (Empty Slot)",
        phone: String = if (present) "+263771000111" else SimStatusManager.PHONE_UNAVAILABLE_TEXT,
        iccid: String = if (present) "8926301000111222" else SimStatusManager.ICCID_RESTRICTED_TEXT
    ): SimStatusManager.ObservedSimSlot {
        return SimStatusManager.ObservedSimSlot(
            slotIndex = slotIndex,
            slotLabel = "SIM SLOT ${slotIndex + 1}",
            slotAvailability = when {
                present -> SimStatusManager.AVAILABILITY_PRESENT
                stateCode == TelephonyManager.SIM_STATE_ABSENT -> SimStatusManager.AVAILABILITY_NO_SIM
                else -> SimStatusManager.AVAILABILITY_UNKNOWN
            },
            simStateCode = stateCode,
            simStateLabel = SimStatusManager.mapSimStateToText(stateCode),
            isSimPresent = present,
            telecomProviderCategory = if (present) SimStatusManager.classifyTelecomProvider(carrier, carrier, "648-04") else "Unknown",
            carrierName = carrier,
            networkOperatorName = carrier,
            operatorMccMnc = if (present) "648-04" else "Unavailable",
            subscriptionIdLabel = subId,
            phoneNumberLabel = phone,
            simIdentifierLabel = iccid,
            mobileNetworkStatus = if (present) "CONNECTED (4G LTE)" else "NO_SIM",
            slotStateClassification = SimStatusManager.classifySlotState(present, stateCode, false)
        )
    }

    private fun registerPackageAndActivity(action: String, pkg: String, cls: String) {
        val shadowPm = Shadows.shadowOf(context.packageManager)
        val component = ComponentName(pkg, cls)
        val activityInfo = ActivityInfo().apply {
            packageName = pkg
            name = cls
            exported = true
        }
        shadowPm.addOrUpdateActivity(activityInfo)
        shadowPm.addIntentFilterForActivity(component, IntentFilter(action).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
        })
    }

    @Test
    fun testPr1_pdf14FallbackRendersSectionFCacheEventsAcrossPagination() {
        val outFile = File(context.cacheDir, "fallback_section_f_${System.nanoTime()}.pdf")
        val cfg = PolicyConfigEntity(deviceId = "TPS-PDF14", organizationName = "Harare Field Ops")
        val manyAuditEvents = (1L..20L).map { seq ->
            AuditEventEntity(
                sequenceNumber = seq,
                eventUuid = "ev-$seq",
                deviceId = "TPS-PDF14",
                eventType = "POLICY_MODIFIED",
                wallClockTimestampMs = 1_760_100_000_000L + seq * 1_000L,
                utcOffsetMinutes = 120,
                monotonicElapsedRealtimeMs = seq * 1_000L,
                eventSource = "TEST",
                simSlot = "SYSTEM",
                relatedService = "ShieldKiosk",
                summary = "Audit entry number $seq for fallback pagination check",
                syncStatus = AuditLogManager.SYNC_LOCAL_UNVERIFIED,
                reviewStatus = AuditLogManager.REVIEW_INFO,
                previousEventHash = AuditLogManager.GENESIS_HASH,
                entrySha256Hash = "hash-$seq"
            )
        }
        val cacheEvents = listOf(
            AppCacheClearEventEntity(
                id = 1L,
                eventUuid = "cache-pdf14-1",
                deviceId = "TPS-PDF14",
                packageName = "com.smartpark.app",
                appDisplayName = "Smart Park",
                initiatedAtMs = 1_760_100_000_000L,
                completedAtMs = 1_760_100_015_000L,
                method = AppCacheMaintenanceManager.METHOD_ANDROID_APP_INFO,
                actorIdentity = "EMPLOYEE_USER",
                cacheBytesBefore = 24_500_000L,
                cacheBytesAfter = 0L,
                bytesFreed = 24_500_000L,
                verificationStatus = AppCacheMaintenanceManager.STATUS_VERIFIED_CACHE_REDUCED,
                summary = "Freed 24.50 MB"
            )
        )

        val pages = PdfReportGenerator(context).writeStandardPdf14Fallback(
            outFile = outFile,
            reportTitle = "Fallback Diagnostic Report",
            periodLabel = "Last 30 Days",
            nowMs = 1_760_100_020_000L,
            adminIdentity = "IT_ADMIN",
            config = cfg,
            chainVerification = AuditLogManager.ChainVerificationResult(true, 20, null, "hash-20", "Intact"),
            liveSimSlots = listOf(simSlot(0, present = true)),
            simEvents = emptyList(),
            latestDataSnapshot = null,
            appUsageReport = null,
            securityHolds = emptyList(),
            alerts = emptyList(),
            auditEvents = manyAuditEvents,
            cacheClearEvents = cacheEvents
        )

        val rawPdf = outFile.readText(Charsets.US_ASCII)
        val unescapedPdfText = rawPdf.replace("\\(", "(").replace("\\)", ")").replace("\\\\", "\\")
        assertTrue("Fallback PDF must start with %PDF-1.4 header", rawPdf.startsWith("%PDF-1.4"))
        assertTrue("Fallback PDF must terminate cleanly with %%EOF", rawPdf.trimEnd().endsWith("%%EOF"))
        assertTrue("Fallback PDF must return >= 1 page", pages >= 1)
        assertTrue("Fallback PDF must render SECTION F header", unescapedPdfText.contains("SECTION F: Application Cache Optimization (1 events)"))
        assertTrue("Fallback PDF must include app package & display name", unescapedPdfText.contains("Smart Park (com.smartpark.app)"))
        assertTrue("Fallback PDF must include verification status", unescapedPdfText.contains(AppCacheMaintenanceManager.STATUS_VERIFIED_CACHE_REDUCED))
        assertTrue(
            "Fallback PDF must include freed byte amount",
            unescapedPdfText.contains(DataUsageManager.formatDecimalBytes(24_500_000L))
        )
        outFile.delete()
    }

    @Test
    fun testPr2_pendingCacheClearSessionSurvivesProcessDeathViaRoom() = runBlocking {
        Shadows.shadowOf(context.packageManager).installPackage(
            PackageInfo().apply { packageName = "com.smartpark.app" }
        )
        val cfg = PolicyConfigEntity(deviceId = "TPS-DEATH-1", approvedPackagesCsv = "com.smartpark.app")
        var wallMs = 1_760_200_000_000L
        var cacheBytes = 18_000_000L

        val managerBeforeDeath = AppCacheMaintenanceManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            policyManager = policyManager,
            wallTimeProvider = { wallMs },
            cacheBytesReader = { cacheBytes },
            activityLauncher = { _, _ -> /* launched */ }
        )
        val initRes = managerBeforeDeath.beginApprovedAppCacheClear(
            packageName = "com.smartpark.app",
            appDisplayName = "Smart Park",
            config = cfg,
            actorIdentity = "EMPLOYEE_USER"
        )
        assertTrue(initRes.success)
        assertEquals(1, dao.getPendingAppCacheClearEventsOnce().size)

        // Simulate Android killing and recreating ShieldKiosk with fresh in-memory manager (pendingSession == null)
        val managerAfterDeath = AppCacheMaintenanceManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            policyManager = policyManager,
            wallTimeProvider = { wallMs },
            cacheBytesReader = { cacheBytes },
            activityLauncher = { _, _ -> }
        )
        assertFalse("Fresh process must not have in-memory pendingSession", managerAfterDeath.hasPendingCacheClearSession())
        assertTrue("Room ledger must still hold PENDING_USER_ACTION row", managerAfterDeath.hasPendingCacheClearSessionInLedger())

        wallMs += 20_000L
        cacheBytes = 0L
        val recovered = managerAfterDeath.completePendingCacheClearIfAny()
        assertNotNull("Process recreation must reconcile pending cache session from Room", recovered)
        assertEquals(AppCacheMaintenanceManager.STATUS_VERIFIED_CACHE_REDUCED, recovered!!.verificationStatus)
        assertEquals(18_000_000L, recovered.bytesFreed)
        assertEquals(wallMs, recovered.completedAtMs)
        assertEquals(0, dao.getPendingAppCacheClearEventsOnce().size)
        assertTrue(auditManager.verifyChainIntegrity().isIntact)
    }

    @Test
    fun testPr3_appInfoLaunchesAfterAuditAndRoomPersistAndMarksFailedOnLaunchError() = runBlocking {
        Shadows.shadowOf(context.packageManager).installPackage(
            PackageInfo().apply { packageName = "com.smartpark.app" }
        )
        val cfg = PolicyConfigEntity(deviceId = "TPS-ORDER-1", approvedPackagesCsv = "com.smartpark.app")
        var wallMs = 1_760_300_000_000L

        var sawPendingInMemoryAtLaunch = false
        var sawPendingInRoomAtLaunch = false
        var sawAuditEventAtLaunch = false
        lateinit var orderedMgr: AppCacheMaintenanceManager
        orderedMgr = AppCacheMaintenanceManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            policyManager = policyManager,
            wallTimeProvider = { wallMs },
            cacheBytesReader = { 5_000_000L },
            activityLauncher = { _, intent ->
                assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
                sawPendingInMemoryAtLaunch = orderedMgr.hasPendingCacheClearSession()
                runBlocking {
                    val pendingRows = dao.getPendingAppCacheClearEventsOnce()
                    sawPendingInRoomAtLaunch = pendingRows.size == 1 && pendingRows.first().completedAtMs == 0L
                    sawAuditEventAtLaunch = dao.getAllAuditEventsAscending()
                        .any { it.eventType == AuditLogManager.EventTypes.APP_CACHE_CLEAR_INITIATED }
                }
            }
        )

        val initRes = orderedMgr.beginApprovedAppCacheClear("com.smartpark.app", "Smart Park", cfg)
        assertTrue(initRes.success)
        assertTrue("pendingSession must be published BEFORE launching App Info", sawPendingInMemoryAtLaunch)
        assertTrue("Room PENDING_USER_ACTION row must be persisted BEFORE launching App Info", sawPendingInRoomAtLaunch)
        assertTrue("APP_CACHE_CLEAR_INITIATED audit row must exist BEFORE launching App Info", sawAuditEventAtLaunch)
        orderedMgr.completePendingCacheClearIfAny()

        // Failure case: if Activity launch throws, pending session must clear and persisted Room row must become FAILED
        wallMs += 5_000L
        val failingMgr = AppCacheMaintenanceManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            policyManager = policyManager,
            wallTimeProvider = { wallMs },
            cacheBytesReader = { 5_000_000L },
            activityLauncher = { _, _ -> throw SecurityException("Settings activity blocked by MDM") }
        )
        val failRes = failingMgr.beginApprovedAppCacheClear("com.smartpark.app", "Smart Park", cfg)
        assertFalse(failRes.success)
        assertFalse("Failed launch must clear in-memory pendingSession", failingMgr.hasPendingCacheClearSession())
        assertEquals("Failed launch must not leave PENDING_USER_ACTION rows in Room", 0, dao.getPendingAppCacheClearEventsOnce().size)
        val failedRow = dao.getLatestCacheClearForPackage("com.smartpark.app")!!
        assertEquals(AppCacheMaintenanceManager.STATUS_FAILED, failedRow.verificationStatus)
        assertEquals(wallMs, failedRow.completedAtMs)
        assertTrue(auditManager.verifyChainIntegrity().isIntact)
    }

    @Test
    fun testPr4_selfCacheCleanupPreservesAuditReportsAndDeletesTempAndStaleDirs() = runBlocking {
        val auditReportsDir = File(context.cacheDir, PdfReportGenerator.AUDIT_REPORTS_CACHE_DIR).apply { mkdirs() }
        val activePdf = File(auditReportsDir, "ShieldKiosk_DeviceReport_active.pdf").apply { writeText("%PDF-1.4 active") }
        val activeCsv = File(auditReportsDir, "ShieldKiosk_DeviceReport_active.csv").apply { writeText("SECTION,KEY") }
        val staleSharedReportsDir = File(context.cacheDir, "shared_reports").apply { mkdirs() }
        val staleFile = File(staleSharedReportsDir, "obsolete.tmp").apply { writeBytes(ByteArray(2048) { 3 }) }
        val rootTempFile = File(context.cacheDir, "scratch_buffer.tmp").apply { writeBytes(ByteArray(2048) { 5 }) }

        val cacheMgr = AppCacheMaintenanceManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            policyManager = policyManager
        )
        val result = cacheMgr.clearShieldKioskOwnCache("TPS-CLEAN-1", "IT_ADMIN")

        assertEquals(AppCacheMaintenanceManager.STATUS_SELF_CACHE_CLEARED, result.verificationStatus)
        assertTrue("Active PDF inside cacheDir/audit_reports must be preserved", activePdf.exists())
        assertTrue("Active CSV inside cacheDir/audit_reports must be preserved", activeCsv.exists())
        assertFalse("Root temp file must be deleted", rootTempFile.exists())
        assertFalse("Obsolete shared_reports file must not be falsely preserved", staleFile.exists())
        assertTrue("Freed bytes must reflect deleted temp files", result.bytesFreed >= 4096L)
    }

    @Test
    fun testPr5AndPr6_systemStorageCacheGatedOnManageExternalStorageAndTracksPendingCancelConfirm() = runBlocking {
        // Manifest declaration check (R13 / PR #5)
        val pkgInfo = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val requestedPermissions = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue(
            "AndroidManifest.xml must declare MANAGE_EXTERNAL_STORAGE",
            Manifest.permission.MANAGE_EXTERNAL_STORAGE in requestedPermissions
        )

        registerPackageAndActivity(
            action = StorageManager.ACTION_CLEAR_APP_CACHE,
            pkg = "com.android.storagemanager",
            cls = "com.android.storagemanager.ClearAppCacheActivity"
        )
        registerPackageAndActivity(
            action = Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
            pkg = "com.android.settings",
            cls = "com.android.settings.Settings\$StorageDashboardActivity"
        )

        val cfg = PolicyConfigEntity(deviceId = "TPS-SYS-CACHE")
        var wallMs = 1_760_400_000_000L

        // Without MANAGE_EXTERNAL_STORAGE granted, must fall back to ACTION_INTERNAL_STORAGE_SETTINGS
        val ungrantedMgr = AppCacheMaintenanceManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            policyManager = policyManager,
            wallTimeProvider = { wallMs },
            hasManageExternalStorageAccess = { false },
            activityLauncher = { _, _ -> }
        )
        val fallbackIntent = ungrantedMgr.buildSystemStorageCacheIntent()
        assertEquals(Settings.ACTION_INTERNAL_STORAGE_SETTINGS, fallbackIntent?.action)

        // With MANAGE_EXTERNAL_STORAGE granted, selects ACTION_CLEAR_APP_CACHE and omits NEW_TASK for ActivityResult
        var launchedForResultIntent: Intent? = null
        val grantedMgr = AppCacheMaintenanceManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            policyManager = policyManager,
            wallTimeProvider = { wallMs },
            hasManageExternalStorageAccess = { true },
            activityLauncher = { _, _ -> }
        )
        val clearAllForResultIntent = grantedMgr.buildSystemStorageCacheIntent(forActivityResult = true)
        assertEquals(StorageManager.ACTION_CLEAR_APP_CACHE, clearAllForResultIntent?.action)
        assertEquals(0, (clearAllForResultIntent?.flags ?: 0) and Intent.FLAG_ACTIVITY_NEW_TASK)

        // PR #6: Initiation MUST record PENDING_USER_ACTION with completedAtMs = 0L (NEVER premature completion!)
        val init1 = grantedMgr.beginSystemStorageCacheOptimization(
            config = cfg,
            actorIdentity = "IT_ADMIN",
            onLaunchForResult = { launchedForResultIntent = it }
        )
        assertTrue(init1.success)
        assertEquals(StorageManager.ACTION_CLEAR_APP_CACHE, launchedForResultIntent?.action)
        val pendingRow1 = dao.getLatestCacheClearForPackage(AppCacheMaintenanceManager.SYSTEM_STORAGE_PACKAGE)!!
        assertEquals(AppCacheMaintenanceManager.STATUS_PENDING_USER_ACTION, pendingRow1.verificationStatus)
        assertEquals("System cache optimization must NOT record completedAtMs before user confirms/cancels", 0L, pendingRow1.completedAtMs)

        // User cancels -> CANCELLED_BY_USER with real return timestamp (NOT verified clear!)
        wallMs += 7_000L
        val cancelRes = grantedMgr.completePendingSystemStorageCacheWithResult(Activity.RESULT_CANCELED)
        assertNotNull(cancelRes)
        assertEquals(AppCacheMaintenanceManager.STATUS_CANCELLED_BY_USER, cancelRes!!.verificationStatus)
        assertEquals(wallMs, cancelRes.completedAtMs)
        val cancelledRow = dao.getLatestCacheClearForPackage(AppCacheMaintenanceManager.SYSTEM_STORAGE_PACKAGE)!!
        assertFalse(AppCacheMaintenanceManager.isVerifiedCacheClear(cancelledRow))

        // User accepts -> SYSTEM_CACHE_CONFIRMED with real return timestamp
        wallMs += 10_000L
        assertTrue(grantedMgr.beginSystemStorageCacheOptimization(cfg, "IT_ADMIN", onLaunchForResult = {}).success)
        wallMs += 4_000L
        val okRes = grantedMgr.completePendingSystemStorageCacheWithResult(Activity.RESULT_OK)
        assertNotNull(okRes)
        assertEquals(AppCacheMaintenanceManager.STATUS_SYSTEM_CACHE_CONFIRMED, okRes!!.verificationStatus)
        assertEquals(wallMs, okRes.completedAtMs)
        val confirmedRow = dao.getLatestCacheClearForPackage(AppCacheMaintenanceManager.SYSTEM_STORAGE_PACKAGE)!!
        assertTrue(AppCacheMaintenanceManager.isVerifiedCacheClear(confirmedRow))

        // Storage Settings fallback returning after process death -> COMPLETED_UNVERIFIED_NO_USAGE_ACCESS
        wallMs += 10_000L
        assertTrue(ungrantedMgr.beginSystemStorageCacheOptimization(cfg, "IT_ADMIN").success)
        val recreatedMgr = AppCacheMaintenanceManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            policyManager = policyManager,
            wallTimeProvider = { wallMs + 6_000L },
            hasManageExternalStorageAccess = { false }
        )
        val resumeRes = recreatedMgr.completePendingCacheClearIfAny()
        assertNotNull(resumeRes)
        assertEquals(AppCacheMaintenanceManager.STATUS_COMPLETED_UNVERIFIED_NO_USAGE_ACCESS, resumeRes!!.verificationStatus)
        assertEquals(wallMs + 6_000L, resumeRes.completedAtMs)
    }

    @Test
    fun testPr7_abortedActionDialTrackerCleanedUpOnReturnAndBoundedPreDialTimeout() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val commMgr = CommunicationAuditManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            ioScope = scope,
            preDialStartTimeoutMs = 60L,
            maxCallObserveMs = 5_000L
        )
        val cfg = PolicyConfigEntity(
            deviceId = "TPS-DIAL-1",
            allowPhoneCalls = true,
            allowManualDestinationNumbers = true,
            homeCountryDialCode = "+263"
        )

        // Part A: Operator launches ACTION_DIAL, receives initial sticky IDLE, backs out to kiosk -> tracker cleaned immediately
        val attempt1 = commMgr.executeOutboundCall("0771002003", cfg, "SIM SLOT 1", "+263770000000", "Econet")
        assertTrue(attempt1.allowedToLaunch)
        var unreg1 = 0
        val tracker1 = CommunicationAuditManager.CallStateTracker(
            logId = attempt1.communicationLogId,
            destinationNumber = attempt1.sanitizedNumber,
            initiatedAtMs = System.currentTimeMillis(),
            isDirectCall = false
        )
        commMgr.registerTrackerAndScheduleTimeouts(tracker1) { unreg1++ }
        commMgr.handleCallStateTransition(tracker1, TelephonyManager.CALL_STATE_IDLE) { unreg1++ }
        assertEquals("Initial sticky IDLE must be ignored", 0, unreg1)
        assertTrue(attempt1.communicationLogId in commMgr.activeTrackedCallIds())

        commMgr.cancelUnstartedDialTrackersOnReturn()
        assertEquals("Returning without dialing must unregister tracker immediately", 1, unreg1)
        assertFalse(attempt1.communicationLogId in commMgr.activeTrackedCallIds())
        val row1 = dao.getRecentCommunicationLogsOnce(10).first { it.id == attempt1.communicationLogId }
        assertEquals("CANCELLED_BEFORE_DIAL", row1.initiationResult)
        assertEquals("CANCELLED_BEFORE_DIAL", row1.callOutcome)
        assertNotNull(row1.terminatedAtMs)

        // Part B: Operator stays in dialer without dialing -> bounded pre-dial timeout cleans up tracker
        val attempt2 = commMgr.executeOutboundCall("0774005006", cfg, "SIM SLOT 1", "+263770000000", "Econet")
        var unreg2 = 0
        val tracker2 = CommunicationAuditManager.CallStateTracker(
            logId = attempt2.communicationLogId,
            destinationNumber = attempt2.sanitizedNumber,
            initiatedAtMs = System.currentTimeMillis(),
            isDirectCall = false
        )
        commMgr.registerTrackerAndScheduleTimeouts(tracker2) { unreg2++ }
        Thread.sleep(140L)
        assertEquals("Bounded pre-dial timeout must unregister unstarted tracker", 1, unreg2)
        assertFalse(attempt2.communicationLogId in commMgr.activeTrackedCallIds())
        val row2 = dao.getRecentCommunicationLogsOnce(10).first { it.id == attempt2.communicationLogId }
        assertEquals("CANCELLED_BEFORE_DIAL", row2.initiationResult)
        assertEquals("NOT_STARTED", row2.callOutcome)

        // Part C: Active call entering OFFHOOK cancels pre-dial timeout and completes cleanly on real IDLE
        val attempt3 = commMgr.executeOutboundCall("0777008009", cfg, "SIM SLOT 1", "+263770000000", "Econet")
        var unreg3 = 0
        val tracker3 = CommunicationAuditManager.CallStateTracker(
            logId = attempt3.communicationLogId,
            destinationNumber = attempt3.sanitizedNumber,
            initiatedAtMs = System.currentTimeMillis(),
            isDirectCall = true
        )
        commMgr.registerTrackerAndScheduleTimeouts(tracker3) { unreg3++ }
        commMgr.handleCallStateTransition(tracker3, TelephonyManager.CALL_STATE_OFFHOOK) { unreg3++ }
        Thread.sleep(140L)
        assertEquals("Active OFFHOOK call must NOT be closed by pre-dial timeout", 0, unreg3)
        commMgr.handleCallStateTransition(tracker3, TelephonyManager.CALL_STATE_IDLE) { unreg3++ }
        assertEquals(1, unreg3)
        val row3 = dao.getRecentCommunicationLogsOnce(10).first { it.id == attempt3.communicationLogId }
        assertEquals("ENDED", row3.initiationResult)
        assertEquals("ANSWERED", row3.callOutcome)
    }

    @Test
    fun testPr9_settledBackToBaselineAcceptedInSettlingWindowAndRejectedOutside() = runBlocking {
        var wallMs = 1_760_500_000_000L
        var elapsedMs = 500_000L
        var tzId = "Africa/Harare"
        var bootCount = 2

        val simMgr = SimStatusManager(context, dao, auditManager, holdManager, elapsedRealtimeProvider = { elapsedMs })
            .apply { liveSlotObserver = { listOf(simSlot(0, present = true)) } }
        val clockMgr = DeviceBaselineAndClockManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            simStatusManager = simMgr,
            wallTimeProvider = { wallMs },
            elapsedRealtimeProvider = { elapsedMs },
            timezoneIdProvider = { tzId },
            autoTimeProvider = { false },
            autoTimeZoneProvider = { false },
            bootCountProvider = { bootCount }
        )
        clockMgr.ensureBaselineEstablished("TPS-TZ-BOUND")

        // 1. Inside boot-settling window: reboot -> UTC -> Africa/Harare MUST be accepted as INFORMATIONAL
        bootCount = 3
        elapsedMs = 15_000L
        wallMs += 30_000L
        tzId = "UTC"
        val earlyBootTime = clockMgr.evaluateClockOrTimezoneEvent("TPS-TZ-BOUND", Intent.ACTION_TIME_CHANGED)
        assertEquals(AuditLogManager.Categories.INFORMATIONAL, earlyBootTime.eventCategory)

        elapsedMs = 140_000L // within 180s post-boot settling window
        wallMs += 125_000L
        tzId = "Africa/Harare"
        val insideWindowSettling = clockMgr.evaluateClockOrTimezoneEvent("TPS-TZ-BOUND", Intent.ACTION_TIMEZONE_CHANGED)
        assertEquals(AuditLogManager.Categories.INFORMATIONAL, insideWindowSettling.eventCategory)
        assertEquals(AuditLogManager.EventTypes.NORMAL_REBOOT_CLOCK_RECONCILIATION, insideWindowSettling.classification)
        assertFalse("UTC -> baseline inside boot-settling window must not require IT review", insideWindowSettling.requiresItReview)

        // 2. Outside boot-settling window (hours later): manual Africa/Harare -> UTC -> Africa/Harare MUST require IT review!
        elapsedMs = 3_600_000L
        wallMs += 3_460_000L
        tzId = "UTC"
        val manualToUtc = clockMgr.evaluateClockOrTimezoneEvent("TPS-TZ-BOUND", Intent.ACTION_TIMEZONE_CHANGED)
        assertEquals(AuditLogManager.Categories.SECURITY_REVIEW, manualToUtc.eventCategory)
        assertTrue(manualToUtc.requiresItReview)

        elapsedMs = 3_630_000L
        wallMs += 30_000L
        tzId = "Africa/Harare"
        val outsideWindowBackToBaseline = clockMgr.evaluateClockOrTimezoneEvent("TPS-TZ-BOUND", Intent.ACTION_TIMEZONE_CHANGED)
        assertEquals(
            "UTC -> baseline outside boot-settling window with AUTO_TIME_ZONE=OFF must NOT bypass IT review",
            AuditLogManager.Categories.SECURITY_REVIEW,
            outsideWindowBackToBaseline.eventCategory
        )
        assertEquals(AuditLogManager.EventTypes.CLOCK_CHANGE_SOURCE_UNKNOWN, outsideWindowBackToBaseline.classification)
        assertTrue(outsideWindowBackToBaseline.requiresItReview)
    }

    @Test
    fun testPr10_transientNotReadyDoesNotSuppressSubsequentLiveOrBootAbsentAlerts() = runBlocking {
        var elapsed = 300_000L // past boot grace
        var slots = listOf(simSlot(0, present = true, carrier = "Econet Wireless", subId = "Sub#10"))
        val simMgr = SimStatusManager(context, dao, auditManager, holdManager, elapsedRealtimeProvider = { elapsed })
            .apply { liveSlotObserver = { slots } }

        // Establish occupied Slot 1 baseline
        simMgr.inspectSimAndDetectChanges("TPS-SIM-NR", SimStatusManager.METHOD_PERIODIC_RECONCILIATION)
        assertEquals(0, dao.getAllSecurityAlertsOnce(20).size)

        // Live transient NOT_READY without SubscriptionInfo (saves NOT_READY snapshot with isSimPresent=false)
        elapsed += 10_000L
        slots = listOf(simSlot(0, present = false, stateCode = TelephonyManager.SIM_STATE_NOT_READY, carrier = "No SIM Card", subId = "None (Empty Slot)"))
        simMgr.inspectSimAndDetectChanges("TPS-SIM-NR", SimStatusManager.METHOD_SIM_STATE_BROADCAST)
        assertEquals("Transient NOT_READY alone must not raise SIM_REMOVED alert", 0, dao.getAllSecurityAlertsOnce(20).size)

        // Genuine live ABSENT immediately after NOT_READY MUST still trigger CRITICAL SIM_REMOVED referencing original Econet SIM!
        elapsed += 10_000L
        slots = listOf(simSlot(0, present = false, stateCode = TelephonyManager.SIM_STATE_ABSENT))
        simMgr.inspectSimAndDetectChanges("TPS-SIM-NR", SimStatusManager.METHOD_SIM_STATE_BROADCAST)
        val liveRemovalAlert = dao.getActiveAlertByType(AuditLogManager.EventTypes.SIM_REMOVED)
        assertNotNull("Genuine ABSENT following transient NOT_READY must raise SIM_REMOVED alert", liveRemovalAlert)
        assertEquals("CRITICAL", liveRemovalAlert!!.severity)
        assertTrue("Removal alert must preserve original Econet SIM metadata", liveRemovalAlert.details.contains("Econet"))
        assertTrue("Removal alert must preserve original Sub#10 metadata", liveRemovalAlert.details.contains("Sub#10"))

        // Already-empty slot rebooting through NOT_READY -> ABSENT must NOT produce a duplicate removal alert!
        simMgr.recordDeviceShutdown("TPS-SIM-NR")
        elapsed = 10_000L
        simMgr.markBootSessionStarted()
        slots = listOf(simSlot(0, present = false, stateCode = TelephonyManager.SIM_STATE_NOT_READY))
        simMgr.inspectSimAndDetectChanges("TPS-SIM-NR", SimStatusManager.METHOD_SIM_STATE_BROADCAST)
        elapsed = 15_000L
        slots = listOf(simSlot(0, present = false, stateCode = TelephonyManager.SIM_STATE_ABSENT))
        simMgr.inspectSimAndDetectChanges("TPS-SIM-NR", SimStatusManager.METHOD_BOOT_RECONCILIATION)
        assertEquals(
            "Already-removed slot seeing NOT_READY -> ABSENT on reboot must not raise duplicate alert",
            1,
            dao.getAllSecurityAlertsOnce(20).size
        )

        // Now test offline removal path: Slot 2 READY -> shutdown -> NOT_READY -> boot ABSENT -> SIM_STATE_UNKNOWN_OFFLINE!
        elapsed = 400_000L
        slots = listOf(simSlot(1, present = true, carrier = "NetOne", subId = "Sub#22"))
        simMgr.inspectSimAndDetectChanges("TPS-SIM-NR", SimStatusManager.METHOD_PERIODIC_RECONCILIATION)
        simMgr.recordDeviceShutdown("TPS-SIM-NR")
        elapsed = 8_000L
        simMgr.markBootSessionStarted()
        slots = listOf(simSlot(1, present = false, stateCode = TelephonyManager.SIM_STATE_NOT_READY))
        simMgr.inspectSimAndDetectChanges("TPS-SIM-NR", SimStatusManager.METHOD_SIM_STATE_BROADCAST)
        elapsed = 12_000L
        slots = listOf(simSlot(1, present = false, stateCode = TelephonyManager.SIM_STATE_ABSENT))
        simMgr.inspectSimAndDetectChanges("TPS-SIM-NR", SimStatusManager.METHOD_BOOT_RECONCILIATION)

        val offlineAlert = dao.getActiveAlertByType(AuditLogManager.EventTypes.SIM_STATE_UNKNOWN_OFFLINE)
        assertNotNull("Boot ABSENT after transient NOT_READY on previously occupied slot must raise SIM_STATE_UNKNOWN_OFFLINE", offlineAlert)
        assertTrue(offlineAlert!!.details.contains("NetOne"))
    }

    @Test
    fun testPr11_adminDeviceIdentityTabSlotChipSwitchResolvesActiveSlotRegistration() {
        val cfg = PolicyConfigEntity(deviceId = "TPS-SLOT-UI")
        val slots = listOf(
            simSlot(0, present = false),
            simSlot(1, present = true, carrier = "Econet", subId = "Sub#20", phone = "+263779000111")
        )
        val regSlot2 = ItSimRegistrationEntity(
            id = 2L,
            slotIndex = 1,
            slotLabel = "SIM SLOT 2",
            registeredNumber = "+263779000111",
            registeredByAdmin = "IT_ADMIN",
            registeredAtMs = 1_760_000_000_000L,
            lastVerifiedAtMs = 1_760_000_000_000L,
            iccid = "89263099900011111111",
            carrier = "Econet",
            status = "ACTIVE",
            notes = "Slot 2 active line"
        )
        var capturedSlotIdx: Int? = null
        var capturedOldStatus: String? = null
        var capturedNewNumber: String? = null

        composeRule.setContent {
            ShieldKioskTheme(darkTheme = true) {
                AdminDeviceIdentityTab(
                    config = cfg,
                    adminIdentity = "IT_ADMIN",
                    liveSimSlots = slots,
                    itRegisteredSims = listOf(regSlot2),
                    simReplacements = emptyList(),
                    hardwareInfo = DeviceStatusManager(context).readHardwareIdentifiers(cfg),
                    onUpdateDeviceIdentifiers = { _, _ -> },
                    onRegisterOrReplaceSim = { slotIdx, _, num, _, _, _, _, _, oldStatus ->
                        capturedSlotIdx = slotIdx
                        capturedNewNumber = num
                        capturedOldStatus = oldStatus
                    },
                    onGenerateDeviceAuditReport = {}
                )
            }
        }
        composeRule.waitForIdle()

        // Open dialog (defaults to unregistered Slot 0)
        composeRule.onNodeWithTag("admin_device_identity_lazy_list")
            .performScrollToNode(hasTestTag("btn_open_register_sim_dialog"))
        composeRule.onNodeWithTag("btn_open_register_sim_dialog").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("input_old_sim_status").assertDoesNotExist()

        // Switch to registered Slot 1 chip -> Old SIM Status input & Previous SIM details MUST appear!
        composeRule.onNodeWithTag("sim_dialog_slot_chip_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("input_old_sim_status").assertIsDisplayed()
        composeRule.onNodeWithText("Previous SIM: +263779000111 (ICCID: 89263099900011111111)").assertIsDisplayed()

        // Customize old status + new number + save -> callback MUST receive Slot 1 & non-empty oldSimStatus
        composeRule.onNodeWithTag("input_old_sim_status").performTextClearance()
        composeRule.onNodeWithTag("input_old_sim_status").performTextInput("DEPLETED")
        composeRule.onNodeWithTag("input_new_sim_number").performTextClearance()
        composeRule.onNodeWithTag("input_new_sim_number").performTextInput("+263779000222")
        composeRule.onNodeWithTag("btn_save_sim_registration").performClick()
        composeRule.waitForIdle()

        assertEquals(1, capturedSlotIdx)
        assertEquals("+263779000222", capturedNewNumber)
        assertEquals("DEPLETED", capturedOldStatus)
    }

    @Test
    fun testPr12AndV214_cacheMaintenanceLabelsExcludeUnverifiedAndCallbacksAreWired() {
        val baseEvent = AppCacheClearEventEntity(
            id = 1L,
            eventUuid = "lbl-1",
            deviceId = "TPS-LBL",
            packageName = "com.smartpark.app",
            appDisplayName = "Smart Park",
            initiatedAtMs = 1_760_100_000_000L,
            completedAtMs = 1_760_100_010_000L,
            method = AppCacheMaintenanceManager.METHOD_ANDROID_APP_INFO,
            actorIdentity = "EMPLOYEE_USER",
            cacheBytesBefore = 10_000_000L,
            cacheBytesAfter = 0L,
            bytesFreed = 10_000_000L,
            verificationStatus = AppCacheMaintenanceManager.STATUS_VERIFIED_CACHE_REDUCED,
            summary = "Cleared"
        )
        val verifiedLabel = AppCacheMaintenanceManager.formatCacheMaintenanceStatusLabel(
            baseEvent,
            PdfReportGenerator::formatFullTimestamp
        )
        assertTrue(verifiedLabel.startsWith("Last cache clear:"))
        assertTrue(verifiedLabel.contains("-${DataUsageManager.formatDecimalBytes(10_000_000L)}"))

        val nonVerifiedStatuses = listOf(
            AppCacheMaintenanceManager.STATUS_PENDING_USER_ACTION to 0L,
            AppCacheMaintenanceManager.STATUS_FAILED to 1_760_100_010_000L,
            AppCacheMaintenanceManager.STATUS_CANCELLED_BY_USER to 1_760_100_010_000L,
            AppCacheMaintenanceManager.STATUS_NO_CACHE_REDUCTION_OBSERVED to 1_760_100_010_000L,
            AppCacheMaintenanceManager.STATUS_COMPLETED_UNVERIFIED_NO_USAGE_ACCESS to 1_760_100_010_000L
        )
        nonVerifiedStatuses.forEach { (status, completedAt) ->
            val ev = baseEvent.copy(verificationStatus = status, completedAtMs = completedAt, bytesFreed = 0L)
            assertFalse("Status $status must not be treated as verified clear", AppCacheMaintenanceManager.isVerifiedCacheClear(ev))
            val label = AppCacheMaintenanceManager.formatCacheMaintenanceStatusLabel(ev, PdfReportGenerator::formatFullTimestamp)
            assertFalse(
                "Non-verified status $status must NEVER be labeled 'Last cache clear' (got: $label)",
                label.lowercase().contains("last cache clear")
            )
        }

        // Compose test on KioskDashboardScreen: FAILED event must NOT display "Last cache clear"
        val cfg = PolicyConfigEntity(deviceId = "TPS-LBL", approvedPackagesCsv = "com.smartpark.app")
        val smartPark = KioskPolicyManager.InstalledAppItem(
            packageName = "com.smartpark.app",
            label = "Smart Park",
            isInstalled = true,
            isLaunchable = true,
            isApprovedByIt = true,
            shortDescription = "Parking app",
            category = "OPERATIONS"
        )
        val failedEvent = baseEvent.copy(
            verificationStatus = AppCacheMaintenanceManager.STATUS_FAILED,
            bytesFreed = 0L
        )
        var dashboardClearTapped = false
        composeRule.setContent {
            ShieldKioskTheme(darkTheme = true) {
                KioskDashboardScreen(
                    config = cfg,
                    uiState = KioskViewModel.UiTransientState(isAdminEnrolled = true, installedApps = listOf(smartPark)),
                    syncState = OfflineSyncEngine.SyncQueueState(),
                    activeAlerts = emptyList(),
                    unsyncedAuditCount = 0,
                    totalAuditCount = 1,
                    deviceStatusManager = DeviceStatusManager(context),
                    policyManager = policyManager,
                    communicationAuditManager = CommunicationAuditManager(
                        context,
                        dao,
                        auditManager,
                        CoroutineScope(Dispatchers.Unconfined)
                    ),
                    onMarkExternalIntent = {},
                    onRefreshTelemetry = {},
                    onLaunchApprovedApp = { _, _ -> },
                    onOpenApprovedAppInfo = { _, _ -> },
                    appCacheClearEvents = listOf(failedEvent),
                    onClearApprovedAppCache = { _, _ -> dashboardClearTapped = true },
                    onInitiateManagedComm = { _, _ -> },
                    onExecuteOrBlockFunction = { _, _, _, exec -> exec() },
                    onOpenDocumentWorkspace = {},
                    onOpenSupportDiagnostics = {},
                    onRequestAdminConsole = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dashboard_main_column")
            .performScrollToNode(hasTestTag("launch_app_com.smartpark.app"))
        composeRule.onNodeWithTag("last_cache_clear_com.smartpark.app", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("Cache maintenance failed:", substring = true)
        composeRule.onNodeWithTag("clear_cache_app_com.smartpark.app").performClick()
        assertTrue(dashboardClearTapped)
    }

    @Test
    fun testPr12AndV214_adminConsoleAppsTabShowsHonestLabelsAndWiresAllCacheCallbacks() {
        val cfg = PolicyConfigEntity(deviceId = "TPS-ADM-CACHE", approvedPackagesCsv = "com.smartpark.app,com.pos.app")
        val appVerified = KioskPolicyManager.InstalledAppItem(
            packageName = "com.smartpark.app",
            label = "Smart Park",
            isInstalled = true,
            isLaunchable = true,
            isApprovedByIt = true
        )
        val appUnverified = KioskPolicyManager.InstalledAppItem(
            packageName = "com.pos.app",
            label = "POS Terminal",
            isInstalled = true,
            isLaunchable = true,
            isApprovedByIt = true
        )
        val verifiedEv = AppCacheClearEventEntity(
            id = 1L,
            eventUuid = "adm-1",
            deviceId = "TPS-ADM-CACHE",
            packageName = "com.smartpark.app",
            appDisplayName = "Smart Park",
            initiatedAtMs = 1_760_100_000_000L,
            completedAtMs = 1_760_100_010_000L,
            method = AppCacheMaintenanceManager.METHOD_ANDROID_APP_INFO,
            bytesFreed = 4_000_000L,
            verificationStatus = AppCacheMaintenanceManager.STATUS_VERIFIED_CACHE_REDUCED,
            summary = "Cleared"
        )
        val unverifiedEv = verifiedEv.copy(
            id = 2L,
            eventUuid = "adm-2",
            packageName = "com.pos.app",
            appDisplayName = "POS Terminal",
            bytesFreed = 0L,
            verificationStatus = AppCacheMaintenanceManager.STATUS_COMPLETED_UNVERIFIED_NO_USAGE_ACCESS
        )
        var clearedSelf = false
        var openedSystemCache = false
        var clearedAppPkg: String? = null

        composeRule.setContent {
            ShieldKioskTheme(darkTheme = true) {
                AdminConsoleScreen(
                    config = cfg,
                    uiState = KioskViewModel.UiTransientState(
                        isAdminEnrolled = true,
                        isAdminAuthenticated = true,
                        installedApps = listOf(appVerified, appUnverified)
                    ),
                    allAlerts = emptyList(),
                    totalAlertCount = 0,
                    simEvents = emptyList(),
                    totalSimEventCount = 0,
                    simSnapshots = emptyList(),
                    dataUsageEvents = emptyList(),
                    auditEvents = emptyList(),
                    totalAuditCount = 0,
                    communicationLogs = emptyList(),
                    policyManager = policyManager,
                    onMarkExternalIntent = {},
                    onSetPosLayer1 = { _, _ -> },
                    onSetPosLayer2 = { _, _ -> },
                    onSetPosLayer3 = { _, _, _ -> },
                    onToggleDarkMode = {},
                    onSelectThemeMode = {},
                    onUpdateMobileDataPolicy = { _, _ -> },
                    onUpdateAirplanePolicy = {},
                    onUpdatePolicy = { _, _ -> },
                    appCacheClearEvents = listOf(verifiedEv, unverifiedEv),
                    onClearApprovedAppCache = { _, app -> clearedAppPkg = app.packageName },
                    onClearSelfCache = { clearedSelf = true },
                    onOpenSystemCacheOptimization = { openedSystemCache = true },
                    onTogglePackageApproval = { _, _, _ -> },
                    onBumpNoticeVersion = {},
                    onResolveAlert = { _, _ -> },
                    onOpenCommsAuditTab = {},
                    onChangeAdminPassword = { _, _, _ -> },
                    onStartTemporaryMaintenance = { _, _ -> },
                    onReactivatePosKiosk = {},
                    onAdminLogoutExitKiosk = {},
                    onViewEmergencyRecoveryGuide = {},
                    onRetireDevicePermanently = { _, _, _, _ -> },
                    onResetCrashBreaker = {},
                    onToggleStrictMode = {},
                    onLoadMoreAuditEvents = {},
                    onGeneratePdfReport = {},
                    onRefreshIntegrity = {},
                    onLockAndReturnToKiosk = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("admin_tab_3").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("admin_clear_self_cache_btn").performClick()
        composeRule.onNodeWithTag("admin_open_system_cache_btn").performClick()
        assertTrue(clearedSelf)
        assertTrue(openedSystemCache)

        composeRule.onNodeWithTag("admin_apps_allowlist_lazy_list")
            .performScrollToNode(hasTestTag("admin_last_cache_clear_com.smartpark.app"))
        composeRule.onNodeWithTag("admin_last_cache_clear_com.smartpark.app")
            .assertIsDisplayed()
            .assertTextContains("Last cache clear:", substring = true)
        composeRule.onNodeWithTag("admin_clear_cache_com.smartpark.app").performClick()
        assertEquals("com.smartpark.app", clearedAppPkg)

        composeRule.onNodeWithTag("admin_apps_allowlist_lazy_list")
            .performScrollToNode(hasTestTag("admin_last_cache_clear_com.pos.app"))
        composeRule.onNodeWithTag("admin_last_cache_clear_com.pos.app")
            .assertIsDisplayed()
            .assertTextContains("Cache maintenance (unverified):", substring = true)
    }

    @Test
    fun testV214_auditLogManagerNormalizesBlankDeviceIdBeforeHashing() = runBlocking {
        auditManager.logEvent(deviceId = "", eventType = "TEST_BLANK_ID", summary = "Empty device id")
        auditManager.logEvent(deviceId = "   ", eventType = "TEST_WS_ID", summary = "Whitespace device id")
        auditManager.logEvent(deviceId = "  TPS-TRIM  ", eventType = "TEST_TRIM_ID", summary = "Padded device id")

        val events = dao.getAllAuditEventsAscending()
        assertEquals(3, events.size)
        assertEquals("UNASSIGNED", events[0].deviceId)
        assertEquals("UNASSIGNED", events[1].deviceId)
        assertEquals("TPS-TRIM", events[2].deviceId)

        val verification = auditManager.verifyChainIntegrity()
        assertTrue(
            "SHA-256 chain must stay intact when blank/whitespace deviceId is normalized before hashing: ${verification.explanation}",
            verification.isIntact
        )
        assertEquals(3, verification.totalRecordsChecked)
    }

    @Test
    fun testV214_roomMigration6To7DefaultsAllowManualDestinationNumbersFalse() {
        val dbName = "test_migration_v6_to_v7_${System.nanoTime()}.db"
        val v6Helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `policy_config` (
                                `id` INTEGER NOT NULL PRIMARY KEY,
                                `deviceId` TEXT NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `it_registered_sims` (
                                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `slotIndex` INTEGER NOT NULL,
                                `slotLabel` TEXT NOT NULL,
                                `registeredNumber` TEXT NOT NULL,
                                `registeredByAdmin` TEXT NOT NULL,
                                `registeredAtMs` INTEGER NOT NULL,
                                `verificationStatus` TEXT NOT NULL DEFAULT 'VERIFIED_BY_IT',
                                `lastVerifiedAtMs` INTEGER NOT NULL,
                                `notes` TEXT NOT NULL DEFAULT ''
                            )
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        v6Helper.writableDatabase.use { db ->
            db.execSQL("INSERT INTO policy_config (id, deviceId) VALUES (1, 'TPS-V6')")
        }
        v6Helper.close()

        val v7Helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(7) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        if (oldVersion == 6 && newVersion == 7) {
                            KioskDatabase.MIGRATION_6_7.migrate(db)
                        }
                    }
                })
                .build()
        )
        v7Helper.writableDatabase.use { db ->
            db.query("SELECT allowManualDestinationNumbers FROM policy_config WHERE id = 1").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(
                    "MIGRATION_6_7 must default allowManualDestinationNumbers to 0 (fail-closed)",
                    0,
                    c.getInt(0)
                )
            }
        }
        v7Helper.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun testV214_callAudioRouteManagerReturnsFalseOnAudioManagerException() {
        val realAm = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val throwingReadMgr = CallAudioRouteManager(
            context = context,
            audioManager = realAm,
            readMicMute = { throw SecurityException("AudioService access denied") },
            writeMicMute = { _, _ -> }
        )
        assertFalse(
            "ensureMicrophoneUnmuted must return false (never true) when reading mic mute throws",
            throwingReadMgr.ensureMicrophoneUnmuted()
        )

        val throwingWriteMgr = CallAudioRouteManager(
            context = context,
            audioManager = realAm,
            readMicMute = { true },
            writeMicMute = { _, _ -> throw RuntimeException("AudioFlinger binder failure") }
        )
        assertFalse(
            "ensureMicrophoneUnmuted must return false (never true) when setting mic mute throws",
            throwingWriteMgr.ensureMicrophoneUnmuted()
        )

        var micMuted = true
        val workingMgr = CallAudioRouteManager(
            context = context,
            audioManager = realAm,
            readMicMute = { micMuted },
            writeMicMute = { _, muted -> micMuted = muted }
        )
        assertTrue(workingMgr.ensureMicrophoneUnmuted())
        assertFalse(micMuted)
    }

    @Test
    fun testV214_systemEventBroadcastReceiverDefersWorkAfterGoAsync() {
        val queuedRunnables = CopyOnWriteArrayList<Runnable>()
        val manualDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                queuedRunnables.add(block)
            }
        }
        SystemEventBroadcastReceiver.ioDispatcher = manualDispatcher

        val dpCtx = context.createDeviceProtectedStorageContext()
        val simDpPrefs = dpCtx.getSharedPreferences("shield_kiosk_dp_sim_boot", Context.MODE_PRIVATE)
        val clockDpPrefs = dpCtx.getSharedPreferences("shield_baseline_dp_clock_boot", Context.MODE_PRIVATE)
        assertFalse(simDpPrefs.getBoolean("dp_sim_boot_pending", false))
        assertFalse(clockDpPrefs.getBoolean("dp_clock_boot_pending", false))

        // 1. Direct-boot locked broadcast: must defer even Direct-Boot SharedPreferences writes until after goAsync()
        val userManager = context.getSystemService(Context.USER_SERVICE) as UserManager
        Shadows.shadowOf(userManager).setUserUnlocked(false)
        val receiver = SystemEventBroadcastReceiver()
        receiver.onReceive(context, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))

        assertEquals("LOCKED_BOOT_COMPLETED must enqueue async work via goAsync()", 1, queuedRunnables.size)
        assertFalse(
            "Direct-boot SIM prefs must NOT be written synchronously before async coroutine runs",
            simDpPrefs.getBoolean("dp_sim_boot_pending", false)
        )
        assertFalse(
            "Direct-boot clock prefs must NOT be written synchronously before async coroutine runs",
            clockDpPrefs.getBoolean("dp_clock_boot_pending", false)
        )

        // Running the queued async block completes the deferred Direct-Boot writes cleanly
        queuedRunnables.removeAt(0).run()
        assertTrue("Deferred async boot block must write Direct-Boot SIM signal", simDpPrefs.getBoolean("dp_sim_boot_pending", false))
        assertTrue("Deferred async boot block must write Direct-Boot clock signal", clockDpPrefs.getBoolean("dp_clock_boot_pending", false))

        // 2. Unlocked BOOT_COMPLETED & ACTION_SHUTDOWN must also enqueue async work after goAsync() without sync writes
        simDpPrefs.edit().clear().commit()
        clockDpPrefs.edit().clear().commit()
        Shadows.shadowOf(userManager).setUserUnlocked(true)
        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        receiver.onReceive(context, Intent(Intent.ACTION_SHUTDOWN))
        assertEquals("Both BOOT_COMPLETED and ACTION_SHUTDOWN must enqueue async work after goAsync()", 2, queuedRunnables.size)
        assertFalse("BOOT_COMPLETED must not write Direct-Boot SIM prefs synchronously before async runs", simDpPrefs.getBoolean("dp_sim_boot_pending", false))
        assertFalse("BOOT_COMPLETED must not write Direct-Boot clock prefs synchronously before async runs", clockDpPrefs.getBoolean("dp_clock_boot_pending", false))
    }
}
