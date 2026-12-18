package com.example

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.telephony.TelephonyManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.audit.AuditLogManager
import com.example.data.AppCacheClearEventEntity
import com.example.data.KioskDao
import com.example.data.KioskDatabase
import com.example.data.PolicyConfigEntity
import com.example.data.SecurityAlertEntity
import com.example.data.SimStateSnapshotEntity
import com.example.policy.KioskPolicyManager
import com.example.reporting.CsvReportGenerator
import com.example.reporting.PdfReportGenerator
import com.example.security.AdminAuthenticationManager
import com.example.security.SecurityHoldManager
import com.example.sync.OfflineSyncEngine
import com.example.telemetry.AppCacheMaintenanceManager
import com.example.telemetry.CommunicationAuditManager
import com.example.telemetry.DeviceBaselineAndClockManager
import com.example.telemetry.DeviceStatusManager
import com.example.telemetry.SimStatusManager
import com.example.ui.KioskDashboardScreen
import com.example.ui.theme.ShieldKioskTheme
import com.example.viewmodel.KioskViewModel
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BootReconciliationCacheAndBugFixesTest {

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

    @Test
    fun testIssue1_simNotReadyNotTreatedAsPresent_preventsEmptyDualSimFalseRemovalOnRestart() = runBlocking {
        assertFalse(
            "SIM_STATE_NOT_READY without SubscriptionInfo must NOT be treated as physically present",
            SimStatusManager.isSimPhysicallyPresentState(TelephonyManager.SIM_STATE_NOT_READY, hasSubscriptionInfo = false)
        )
        assertTrue(
            "SIM_STATE_READY must be treated as physically present",
            SimStatusManager.isSimPhysicallyPresentState(TelephonyManager.SIM_STATE_READY, hasSubscriptionInfo = false)
        )
        assertTrue(
            "Active SubscriptionInfo proves physical SIM presence",
            SimStatusManager.isSimPhysicallyPresentState(TelephonyManager.SIM_STATE_NOT_READY, hasSubscriptionInfo = true)
        )

        var elapsed = 30_000L
        var slots = listOf(
            simSlot(0, present = true),
            simSlot(1, present = false)
        )
        val simMgr = SimStatusManager(context, dao, auditManager, holdManager, elapsedRealtimeProvider = { elapsed })
            .apply { liveSlotObserver = { slots } }

        // Establish dual-SIM baseline (Slot 1 Econet, Slot 2 empty)
        simMgr.inspectSimAndDetectChanges("TPS-REBOOT-1", SimStatusManager.METHOD_PERIODIC_RECONCILIATION)
        assertEquals(0, dao.getAllSecurityAlertsOnce(50).size)

        // Simulate restart where empty Slot 2 briefly reports NOT_READY (not present), then ABSENT
        simMgr.recordDeviceShutdown("TPS-REBOOT-1")
        elapsed = 8_000L
        simMgr.markBootSessionStarted()
        slots = listOf(
            simSlot(0, present = true),
            simSlot(1, present = false, stateCode = TelephonyManager.SIM_STATE_NOT_READY, carrier = "No SIM Card")
        )
        simMgr.inspectSimAndDetectChanges("TPS-REBOOT-1", SimStatusManager.METHOD_SIM_STATE_BROADCAST)

        elapsed = 12_000L
        slots = listOf(
            simSlot(0, present = true),
            simSlot(1, present = false, stateCode = TelephonyManager.SIM_STATE_ABSENT)
        )
        simMgr.inspectSimAndDetectChanges("TPS-REBOOT-1", SimStatusManager.METHOD_BOOT_RECONCILIATION)

        assertEquals(
            "Empty Slot 2 NOT_READY -> ABSENT across restart must never raise any SIM alert",
            0,
            dao.getAllSecurityAlertsOnce(50).size
        )
    }

    @Test
    fun testIssue1_sameSubIdOrIccidWithCarrierOrPhoneFluctuation_neverFlagsFalseSimChangeOnRestart() = runBlocking {
        var elapsed = 40_000L
        var slots = listOf(
            simSlot(0, present = true, carrier = "Econet Wireless", subId = "Sub#10", phone = "+263771000111", iccid = "8926301000111222")
        )
        val simMgr = SimStatusManager(context, dao, auditManager, holdManager, elapsedRealtimeProvider = { elapsed })
            .apply { liveSlotObserver = { slots } }

        simMgr.inspectSimAndDetectChanges("TPS-CARRIER-FLAP", SimStatusManager.METHOD_PERIODIC_RECONCILIATION)
        assertEquals(0, dao.getAllSecurityAlertsOnce(50).size)

        // Restart 1: Same Sub#10 & ICCID, but RIL temporarily reports "No service" and national format "0771000111"
        simMgr.recordDeviceShutdown("TPS-CARRIER-FLAP")
        elapsed = 10_000L
        simMgr.markBootSessionStarted()
        slots = listOf(
            simSlot(0, present = true, carrier = "No service", subId = "Sub#10", phone = "0771000111", iccid = "8926301000111222")
        )
        simMgr.inspectSimAndDetectChanges("TPS-CARRIER-FLAP", SimStatusManager.METHOD_BOOT_RECONCILIATION)
        assertEquals("Same ICCID/SubID with 'No service' carrier string must not alert", 0, dao.getAllSecurityAlertsOnce(50).size)

        // Restart 2: Restricted ICCID & Unavailable SubID, carrier string shifts from "Econet Wireless" -> "Econet" -> "CARD 1"
        val restrictedSnap = SimStateSnapshotEntity(
            slotIndex = 0,
            slotLabel = "SIM SLOT 1",
            simStateCode = TelephonyManager.SIM_STATE_READY,
            simStateLabel = "READY",
            isSimPresent = true,
            carrierName = "Econet Wireless",
            subscriptionIdLabel = "Unavailable",
            phoneNumberLabel = SimStatusManager.PHONE_UNAVAILABLE_TEXT,
            simIdentifierLabel = SimStatusManager.ICCID_RESTRICTED_TEXT,
            observedAtMs = System.currentTimeMillis(),
            telecomProviderCategory = "Econet"
        )
        val shortNameSlot = simSlot(
            0, present = true, carrier = "Econet", subId = "Unavailable",
            phone = SimStatusManager.PHONE_UNAVAILABLE_TEXT, iccid = SimStatusManager.ICCID_RESTRICTED_TEXT
        )
        val placeholderSlot = simSlot(
            0, present = true, carrier = "CARD 1", subId = "Unavailable",
            phone = SimStatusManager.PHONE_UNAVAILABLE_TEXT, iccid = SimStatusManager.ICCID_RESTRICTED_TEXT
        )
        assertFalse("Econet Wireless vs Econet is same provider", simMgr.hasSubscriptionChanged(restrictedSnap, shortNameSlot))
        assertFalse("Placeholder 'CARD 1' must not trigger SIM change", simMgr.hasSubscriptionChanged(restrictedSnap, placeholderSlot))

        // Genuine different ICCID MUST still be flagged as a real SIM change!
        val swappedSlot = simSlot(
            0, present = true, carrier = "NetOne", subId = "Sub#99", phone = "+263712999888", iccid = "8926309999888777"
        )
        slots = listOf(swappedSlot)
        simMgr.inspectSimAndDetectChanges("TPS-CARRIER-FLAP", SimStatusManager.METHOD_BOOT_RECONCILIATION)
        assertNotNull(
            "Genuine different SIM ICCID/SubID must still trigger SIM_IDENTITY_CHANGED",
            dao.getActiveAlertByType(AuditLogManager.EventTypes.SIM_IDENTITY_CHANGED)
        )
    }

    @Test
    fun testIssue1_case3SnapshotTimestampNotSwappedAndMultipleOfflineAlertsAutoResolve() = runBlocking {
        var elapsed = 20_000L
        var slots = listOf(simSlot(0, present = true))
        val simMgr = SimStatusManager(context, dao, auditManager, holdManager, elapsedRealtimeProvider = { elapsed })
            .apply { liveSlotObserver = { slots } }

        simMgr.inspectSimAndDetectChanges("TPS-SNAP-TS", SimStatusManager.METHOD_PERIODIC_RECONCILIATION)
        val initialSnap = dao.getLatestSimSnapshotForSlot(0)!!

        // Insert two open SIM_STATE_UNKNOWN_OFFLINE alerts for SIM SLOT 1 to simulate legacy/raced duplicates
        repeat(2) { idx ->
            dao.insertSecurityAlert(
                SecurityAlertEntity(
                    alertUuid = UUID.randomUUID().toString(),
                    deviceId = "TPS-SNAP-TS",
                    alertType = AuditLogManager.EventTypes.SIM_STATE_UNKNOWN_OFFLINE,
                    severity = "WARNING",
                    title = "SIM State Unknown (Offline Period) (SIM SLOT 1)",
                    details = "Duplicate offline alert #$idx on SIM SLOT 1",
                    createdAtMs = System.currentTimeMillis() + idx,
                    sourceAuditSequence = 1L
                )
            )
        }
        assertEquals(2, dao.getActiveAlertsByType(AuditLogManager.EventTypes.SIM_STATE_UNKNOWN_OFFLINE).size)

        // Boot reconciliation with exact same SIM must resolve ALL open offline alerts AND save observedAtMs > lastStateChangeAtMs
        Thread.sleep(15)
        simMgr.inspectSimAndDetectChanges("TPS-SNAP-TS", SimStatusManager.METHOD_BOOT_RECONCILIATION)
        val afterBootSnap = dao.getLatestSimSnapshotForSlot(0)!!
        assertTrue(
            "Case 3 must advance observedAtMs to current wall time",
            afterBootSnap.observedAtMs > initialSnap.observedAtMs
        )
        assertEquals(
            "Case 3 must preserve original lastStateChangeAtMs unchanged",
            initialSnap.lastStateChangeAtMs,
            afterBootSnap.lastStateChangeAtMs
        )
        assertTrue(
            "Case 3 observedAtMs must strictly exceed preserved lastStateChangeAtMs (not swapped)",
            afterBootSnap.observedAtMs > afterBootSnap.lastStateChangeAtMs
        )
        assertEquals(
            "All duplicate SIM_STATE_UNKNOWN_OFFLINE alerts for SIM SLOT 1 must auto-resolve",
            0,
            dao.getActiveAlertsByType(AuditLogManager.EventTypes.SIM_STATE_UNKNOWN_OFFLINE).size
        )
    }

    @Test
    fun testIssue1And2_directBootSignalPersistsAndProtectsDelayedBootTimezoneAndSimEvents() = runBlocking {
        var wallMs = 1_750_500_000_000L
        var elapsedMs = 25_000L
        var tzId = "UTC"
        val simMgr = SimStatusManager(context, dao, auditManager, holdManager, elapsedRealtimeProvider = { elapsedMs })
            .apply { liveSlotObserver = { listOf(simSlot(0, present = true)) } }
        val baselineMgr = DeviceBaselineAndClockManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            simStatusManager = simMgr,
            wallTimeProvider = { wallMs },
            elapsedRealtimeProvider = { elapsedMs },
            timezoneIdProvider = { tzId },
            autoTimeProvider = { false },
            autoTimeZoneProvider = { false },
            bootCountProvider = { 0 }
        )
        baselineMgr.ensureBaselineEstablished("TPS-DP-BOOT")

        // Simulate LOCKED_BOOT_COMPLETED writing Direct-Boot safe signals before CE storage is unlocked
        elapsedMs = 6_000L
        SimStatusManager.markDirectBootSimSignalSynchronously(context, elapsedMs)
        DeviceBaselineAndClockManager.markDirectBootClockSignalSynchronously(context, elapsedMs)

        // Unlock happens later at 150s uptime (past 120s heuristic, inside 180s DP boot grace!)
        elapsedMs = 150_000L
        wallMs += 150_000L
        tzId = "Africa/Harare"
        assertTrue("SimStatusManager must absorb Direct-Boot signal into boot grace", simMgr.isWithinBootSettlingGrace())

        val tzRes = baselineMgr.evaluateClockOrTimezoneEvent("TPS-DP-BOOT", Intent.ACTION_TIMEZONE_CHANGED)
        assertEquals(AuditLogManager.Categories.INFORMATIONAL, tzRes.eventCategory)
        assertFalse("Direct-Boot protected timezone settling must not require IT review", tzRes.requiresItReview)
    }

    @Test
    fun testIssue2_postRebootMultipleEventsAndEquivalentTimezoneOffsets_noFalseErrorWhileGenuineChangeAlerts() = runBlocking {
        var wallMs = 1_750_600_000_000L
        var elapsedMs = 500_000L
        var tzId = "Africa/Harare"
        var bootCount = 4

        val simMgr = SimStatusManager(context, dao, auditManager, holdManager, elapsedRealtimeProvider = { elapsedMs })
            .apply { liveSlotObserver = { listOf(simSlot(0, present = true)) } }
        val mgr = DeviceBaselineAndClockManager(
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
        mgr.ensureBaselineEstablished("TPS-TZ-EQUIV")

        // Reboot occurs, and TIME_CHANGED arrives BEFORE BOOT_COMPLETED at elapsed=15s
        bootCount = 5
        elapsedMs = 15_000L
        wallMs += 40_000L
        tzId = "UTC"
        val earlyTime = mgr.evaluateClockOrTimezoneEvent("TPS-TZ-EQUIV", Intent.ACTION_TIME_CHANGED)
        assertEquals(AuditLogManager.Categories.INFORMATIONAL, earlyTime.eventCategory)

        // At elapsed=140s (> 120s), delayed NITZ settles UTC -> Africa/Harare. Because reboot anchored
        // the 180s boot grace window, this MUST still be classified INFORMATIONAL!
        elapsedMs = 140_000L
        wallMs += 125_000L
        tzId = "Africa/Harare"
        val delayedBootTz = mgr.evaluateClockOrTimezoneEvent("TPS-TZ-EQUIV", Intent.ACTION_TIMEZONE_CHANGED)
        assertEquals(AuditLogManager.Categories.INFORMATIONAL, delayedBootTz.eventCategory)
        assertFalse(delayedBootTz.requiresItReview)

        // Past boot grace (elapsed=300s), OS/NITZ alternates between equivalent UTC+2 aliases
        elapsedMs = 300_000L
        wallMs += 160_000L
        tzId = "Africa/Maputo"
        val equivTz1 = mgr.evaluateClockOrTimezoneEvent("TPS-TZ-EQUIV", Intent.ACTION_TIMEZONE_CHANGED)
        assertEquals(AuditLogManager.Categories.INFORMATIONAL, equivTz1.eventCategory)
        assertFalse("Equivalent UTC+2 alias Africa/Maputo must not raise timezone review", equivTz1.requiresItReview)

        elapsedMs = 320_000L
        wallMs += 20_000L
        tzId = "GMT+02:00"
        val equivTz2 = mgr.evaluateClockOrTimezoneEvent("TPS-TZ-EQUIV", Intent.ACTION_TIMEZONE_CHANGED)
        assertEquals(AuditLogManager.Categories.INFORMATIONAL, equivTz2.eventCategory)
        assertFalse("Equivalent UTC+2 alias GMT+02:00 must not raise timezone review", equivTz2.requiresItReview)

        // Genuine manual timezone change to different UTC offset (America/New_York) MUST still flag SECURITY_REVIEW!
        elapsedMs = 360_000L
        wallMs += 40_000L
        tzId = "America/New_York"
        val genuineTzChange = mgr.evaluateClockOrTimezoneEvent("TPS-TZ-EQUIV", Intent.ACTION_TIMEZONE_CHANGED)
        assertEquals(AuditLogManager.Categories.SECURITY_REVIEW, genuineTzChange.eventCategory)
        assertEquals(AuditLogManager.EventTypes.CLOCK_CHANGE_SOURCE_UNKNOWN, genuineTzChange.classification)
        assertTrue(genuineTzChange.requiresItReview)
    }

    @Test
    fun testIssue3_approvedAppCacheClearRecordsTimestampsBeforeAfterBytesAndVerifiesOnResume() = runBlocking {
        // Register com.smartpark.app as installed in Robolectric PackageManager
        val shadowPm = Shadows.shadowOf(context.packageManager)
        val pkgInfo = PackageInfo().apply { packageName = "com.smartpark.app" }
        shadowPm.installPackage(pkgInfo)

        val config = PolicyConfigEntity(
            deviceId = "TPS-CACHE-01",
            approvedPackagesCsv = "com.smartpark.app"
        )
        var simulatedWallMs = 1_760_100_000_000L
        var simulatedCacheBytes = 24_500_000L

        val cacheMgr = AppCacheMaintenanceManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            policyManager = policyManager,
            wallTimeProvider = { simulatedWallMs },
            cacheBytesReader = { simulatedCacheBytes }
        )

        // 1. Unapproved package must be blocked and logged cleanly
        val blocked = cacheMgr.beginApprovedAppCacheClear(
            packageName = "com.unauthorized.app",
            appDisplayName = "Unauthorized",
            config = config
        )
        assertFalse(blocked.success)
        assertFalse(cacheMgr.hasPendingCacheClearSession())

        // 2. Approved package initiates timestamped cache clear (24.5 MB before)
        val initRes = cacheMgr.beginApprovedAppCacheClear(
            packageName = "com.smartpark.app",
            appDisplayName = "Smart Park",
            config = config,
            actorIdentity = "EMPLOYEE_USER"
        )
        assertTrue(initRes.success)
        assertEquals(24_500_000L, initRes.cacheBytesBefore)
        assertTrue(cacheMgr.hasPendingCacheClearSession())

        // Simulate user clearing cache in Android App Info and returning 12s later
        simulatedWallMs += 12_000L
        simulatedCacheBytes = 0L
        val compRes = cacheMgr.completePendingCacheClearIfAny()
        assertNotNull(compRes)
        assertEquals(AppCacheMaintenanceManager.STATUS_VERIFIED_CACHE_REDUCED, compRes!!.verificationStatus)
        assertEquals(24_500_000L, compRes.bytesFreed)
        assertEquals(simulatedWallMs, compRes.completedAtMs)
        assertFalse(cacheMgr.hasPendingCacheClearSession())

        // 3. When OS Usage Access is unavailable (-1L), honestly record COMPLETED_UNVERIFIED_NO_USAGE_ACCESS
        simulatedCacheBytes = -1L
        simulatedWallMs += 30_000L
        assertTrue(cacheMgr.beginApprovedAppCacheClear("com.smartpark.app", "Smart Park", config).success)
        simulatedWallMs += 5_000L
        val unverifiedComp = cacheMgr.completePendingCacheClearIfAny()
        assertNotNull(unverifiedComp)
        assertEquals(AppCacheMaintenanceManager.STATUS_COMPLETED_UNVERIFIED_NO_USAGE_ACCESS, unverifiedComp!!.verificationStatus)

        // 4. Direct self-cache clear deletes temp files while preserving cacheDir/audit_reports
        val auditReportsDir = File(context.cacheDir, PdfReportGenerator.AUDIT_REPORTS_CACHE_DIR).apply { mkdirs() }
        val preservedReport = File(auditReportsDir, "keep_me_report.pdf").apply {
            writeText("%PDF-1.4 preserved")
        }
        val dummyCacheFile = File(context.cacheDir, "temp_cache_test.tmp").apply {
            writeBytes(ByteArray(4096) { 7 })
        }
        assertTrue(dummyCacheFile.exists())
        val selfRes = cacheMgr.clearShieldKioskOwnCache("TPS-CACHE-01", "IT_ADMIN")
        assertEquals(AppCacheMaintenanceManager.STATUS_SELF_CACHE_CLEARED, selfRes.verificationStatus)
        assertTrue("Self cache clear must free temp bytes", selfRes.bytesFreed >= 4096L)
        assertFalse(dummyCacheFile.exists())
        assertTrue("Self cache clear must preserve audit_reports directory", preservedReport.exists())
        assertEquals("%PDF-1.4 preserved", preservedReport.readText())

        // 5. Verify Room ledger, SHA-256 chain integrity, AND Section F in CSV & PDF diagnostic reports
        val storedEvents = dao.getRecentAppCacheClearEventsOnce(20)
        assertEquals(4, storedEvents.size)
        assertTrue(auditManager.verifyChainIntegrity().isIntact)

        val readiness = policyManager.evaluatePosLockdownReadiness(config, true)
        val csv = CsvReportGenerator(context).generateDeviceReportCsv(
            periodLabel = "Last 30 Days",
            adminIdentity = "IT_ADMIN",
            appVersionLabel = "v${BuildConfig.VERSION_NAME}",
            config = config,
            posReadiness = readiness,
            chainVerification = auditManager.verifyChainIntegrity(),
            liveSimSlots = emptyList(),
            simEvents = emptyList(),
            latestDataSnapshot = null,
            appUsageReport = null,
            securityHolds = emptyList(),
            alerts = emptyList(),
            auditEvents = dao.getAllAuditEventsAscending(),
            cacheClearEvents = storedEvents
        )
        val csvContent = csv.csvFile.readText()
        assertTrue("CSV must include Section F cache optimization records", csvContent.contains("F_CACHE_OPTIMIZATION"))
        assertTrue(csvContent.contains("com.smartpark.app"))

        val pdf = PdfReportGenerator(context).generateAuditReportPdf(
            reportTitle = "Cache Optimization Diagnostic Test",
            periodLabel = "Last 30 Days",
            config = config,
            chainVerification = auditManager.verifyChainIntegrity(),
            latestDataSnapshot = null,
            simSnapshots = emptyList(),
            alerts = emptyList(),
            auditEvents = dao.getAllAuditEventsAscending(),
            cacheClearEvents = storedEvents
        )
        assertTrue(pdf.pdfFile.exists() && pdf.pdfFile.length() > 100L)
        assertEquals(PdfReportGenerator.AUDIT_REPORTS_CACHE_DIR, pdf.pdfFile.parentFile?.name)
        assertTrue(pdf.pageCount >= 1)
        assertEquals(64, pdf.pdfSha256Digest.length)
        val pdfBytes = pdf.pdfFile.readBytes()
        assertEquals("%PDF-", String(pdfBytes.copyOfRange(0, 5), Charsets.US_ASCII))
    }

    @Test
    fun testIssue3_roomMigration8To9_preservesExistingDataAndCreatesAppCacheClearTable() {
        val dbName = "test_migration_v8_to_v9_${System.nanoTime()}.db"
        val v8Helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(8) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `device_baseline` (
                                `id` INTEGER NOT NULL PRIMARY KEY,
                                `baselineStatus` TEXT NOT NULL,
                                `deviceId` TEXT NOT NULL
                            )
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        v8Helper.writableDatabase.use { db ->
            db.execSQL("INSERT INTO device_baseline (id, baselineStatus, deviceId) VALUES (1, 'BASELINE_ESTABLISHED', 'TPS-V8')")
        }
        v8Helper.close()

        val v9Helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(KioskDatabase.CURRENT_SCHEMA_VERSION) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        if (oldVersion == 8 && newVersion == 9) {
                            KioskDatabase.MIGRATION_8_9.migrate(db)
                        }
                    }
                })
                .build()
        )
        v9Helper.writableDatabase.use { db ->
            db.query("SELECT deviceId FROM device_baseline WHERE id = 1").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("TPS-V8", c.getString(0))
            }
            db.execSQL(
                """
                INSERT INTO app_cache_clear_events (
                    eventUuid, deviceId, packageName, appDisplayName, initiatedAtMs,
                    completedAtMs, utcOffsetMinutes, method, actorIdentity,
                    cacheBytesBefore, cacheBytesAfter, bytesFreed, verificationStatus, summary, linkedAuditSequence
                ) VALUES (
                    'cache-mig-1', 'TPS-V8', 'com.smartpark.app', 'Smart Park', 1760000000000,
                    1760000010000, 120, 'ANDROID_APP_INFO_CACHE_CLEAR', 'EMPLOYEE_USER',
                    5000000, 0, 5000000, 'VERIFIED_CACHE_REDUCED', 'Cleared 5 MB', 1
                )
                """.trimIndent()
            )
            db.query("SELECT packageName, bytesFreed FROM app_cache_clear_events WHERE eventUuid = 'cache-mig-1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("com.smartpark.app", c.getString(0))
                assertEquals(5_000_000L, c.getLong(1))
            }
        }
        v9Helper.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun testIssue3_dashboardCardShowsClearCacheButtonAndLastClearedTimestamp() {
        val cfg = PolicyConfigEntity(
            deviceId = "TPS-CACHE-UI",
            approvedPackagesCsv = "com.smartpark.app"
        )
        val approvedItem = KioskPolicyManager.InstalledAppItem(
            packageName = "com.smartpark.app",
            label = "Smart Park",
            isInstalled = true,
            isLaunchable = true,
            isApprovedByIt = true,
            shortDescription = "Parking enforcement client",
            category = "OPERATIONS"
        )
        val cacheEvent = AppCacheClearEventEntity(
            id = 1L,
            eventUuid = "ui-cache-1",
            deviceId = "TPS-CACHE-UI",
            packageName = "com.smartpark.app",
            appDisplayName = "Smart Park",
            initiatedAtMs = 1_760_100_000_000L,
            completedAtMs = 1_760_100_010_000L,
            method = AppCacheMaintenanceManager.METHOD_ANDROID_APP_INFO,
            actorIdentity = "EMPLOYEE_USER",
            cacheBytesBefore = 12_000_000L,
            cacheBytesAfter = 0L,
            bytesFreed = 12_000_000L,
            verificationStatus = AppCacheMaintenanceManager.STATUS_VERIFIED_CACHE_REDUCED,
            summary = "Cleared 12 MB"
        )
        var clearedPkg: String? = null

        composeRule.setContent {
            ShieldKioskTheme(darkTheme = true) {
                KioskDashboardScreen(
                    config = cfg,
                    uiState = KioskViewModel.UiTransientState(
                        isAdminEnrolled = true,
                        installedApps = listOf(approvedItem)
                    ),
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
                    appCacheClearEvents = listOf(cacheEvent),
                    onClearApprovedAppCache = { _, app -> clearedPkg = app.packageName },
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
        composeRule.onNodeWithTag("clear_cache_app_com.smartpark.app").performClick()
        composeRule.waitForIdle()

        assertEquals("com.smartpark.app", clearedPkg)
    }

    @Test
    fun testAuditBugFixes_simRegistrationOldStatusAndStickyIdleCallGuardAndDeactivatedContactAndPdf() = runBlocking {
        val commMgr = CommunicationAuditManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            ioScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )

        // 1. SIM Registration + Replacement preserves oldSimStatus, iccid, carrier, and notes accurately
        assertTrue(
            commMgr.registerItCompanySimNumber(
                slotIndex = 0,
                slotLabel = "SIM SLOT 1",
                registeredNumber = "+263771111111",
                adminIdentity = "IT_LEAD",
                notes = "Initial billing note",
                deviceId = "TPS-AUDIT-1",
                iccid = "89263011111111111111",
                carrier = "Econet",
                status = "ACTIVE"
            ).isSuccess
        )
        // 1b. Updating notes only (even when dialog forwards default oldSimStatus="REPLACED") must NOT create a false replacement record
        assertTrue(
            commMgr.registerItCompanySimNumber(
                slotIndex = 0,
                slotLabel = "SIM SLOT 1",
                registeredNumber = "+263771111111",
                adminIdentity = "IT_LEAD",
                notes = "Updated note only",
                deviceId = "TPS-AUDIT-1",
                iccid = "89263011111111111111",
                carrier = "Econet",
                status = "ACTIVE",
                replacementReason = "",
                oldSimStatus = "REPLACED"
            ).isSuccess
        )
        assertEquals(
            "Editing notes with unchanged SIM identity must not create a false replacement record",
            0,
            dao.getSimReplacementHistoryOnce(10).size
        )
        assertEquals("Updated note only", dao.getItRegisteredSimBySlot(0)!!.notes)

        assertTrue(
            commMgr.registerItCompanySimNumber(
                slotIndex = 0,
                slotLabel = "SIM SLOT 1",
                registeredNumber = "+263772222222",
                adminIdentity = "IT_LEAD",
                notes = "Replacement billing note",
                deviceId = "TPS-AUDIT-1",
                iccid = "89263022222222222222",
                carrier = "NetOne",
                status = "ACTIVE",
                replacementReason = "Old SIM lost in field",
                oldSimStatus = "LOST"
            ).isSuccess
        )
        val regSim = dao.getItRegisteredSimBySlot(0)!!
        assertEquals("+263772222222", regSim.registeredNumber)
        assertEquals("89263022222222222222", regSim.iccid)
        assertEquals("NetOne", regSim.carrier)
        assertEquals("Replacement billing note", regSim.notes)

        val replHistory = dao.getSimReplacementHistoryOnce(10)
        assertEquals(1, replHistory.size)
        assertEquals("LOST", replHistory[0].oldSimStatus)
        assertEquals("Old SIM lost in field", replHistory[0].reason)

        // 2. Deactivated company contact must NOT bypass allowManualDestinationNumbers = false
        val addRes = commMgr.addCompanyContact(
            displayName = "Former Dispatch",
            primaryNumber = "+263773333333",
            secondaryNumber = "",
            category = "Operations",
            departmentOrRole = "Dispatch",
            notes = "",
            adminIdentity = "IT_LEAD",
            deviceId = "TPS-AUDIT-1"
        )
        val contactId = addRes.getOrThrow()
        assertNotNull(dao.findContactByNumber("+263773333333"))
        commMgr.setContactActiveStatus(contactId, isActive = false, adminIdentity = "IT_LEAD", deviceId = "TPS-AUDIT-1")
        assertNull("Deactivated contact must not be returned by findContactByNumber", dao.findContactByNumber("+263773333333"))

        val lockedCfg = PolicyConfigEntity(
            deviceId = "TPS-AUDIT-1",
            allowPhoneCalls = true,
            allowManualDestinationNumbers = false,
            homeCountryDialCode = "+263"
        )
        val blockedDeactivatedCall = commMgr.executeOutboundCall(
            rawDestination = "+263773333333",
            config = lockedCfg,
            simSlotLabel = "SIM SLOT 1",
            associatedLineLabel = "+263772222222",
            carrierName = "NetOne"
        )
        assertFalse("Calling a deactivated contact when manual numbers are disabled must be blocked", blockedDeactivatedCall.allowedToLaunch)

        // 3. Initial sticky CALL_STATE_IDLE must NOT prematurely terminate call before OFFHOOK
        val activeContactRes = commMgr.addCompanyContact(
            displayName = "Active HQ",
            primaryNumber = "+263774444444",
            secondaryNumber = "",
            category = "Operations",
            departmentOrRole = "HQ",
            notes = "",
            adminIdentity = "IT_LEAD",
            deviceId = "TPS-AUDIT-1"
        )
        assertTrue(activeContactRes.isSuccess)
        val callOutcome = commMgr.executeOutboundCall(
            rawDestination = "+263774444444",
            config = lockedCfg,
            simSlotLabel = "SIM SLOT 1",
            associatedLineLabel = "+263772222222",
            carrierName = "NetOne"
        )
        assertTrue(callOutcome.allowedToLaunch)
        assertEquals("Active HQ", callOutcome.contactName)

        var completedCallbackCount = 0
        val tracker = CommunicationAuditManager.CallStateTracker(
            logId = callOutcome.communicationLogId,
            destinationNumber = "+263774444444",
            initiatedAtMs = System.currentTimeMillis()
        )
        // Initial sticky IDLE delivered on registration must be ignored
        commMgr.handleCallStateTransition(tracker, TelephonyManager.CALL_STATE_IDLE) { completedCallbackCount++ }
        assertEquals("Initial sticky IDLE must NOT complete/unregister listener", 0, completedCallbackCount)

        // OFFHOOK marks CONNECTED with terminatedAtMs == null (not 0L)
        commMgr.handleCallStateTransition(tracker, TelephonyManager.CALL_STATE_OFFHOOK) { completedCallbackCount++ }
        val connectedLog = dao.getRecentCommunicationLogsOnce(10).first { it.id == callOutcome.communicationLogId }
        assertEquals("CONNECTED", connectedLog.initiationResult)
        assertNull("OFFHOOK must leave terminatedAtMs null until call ends", connectedLog.terminatedAtMs)

        // Subsequent IDLE terminates the call cleanly
        commMgr.handleCallStateTransition(tracker, TelephonyManager.CALL_STATE_IDLE) { completedCallbackCount++ }
        assertEquals(1, completedCallbackCount)
        val endedLog = dao.getRecentCommunicationLogsOnce(10).first { it.id == callOutcome.communicationLogId }
        assertEquals("ENDED", endedLog.initiationResult)
        assertEquals("ANSWERED", endedLog.callOutcome)
        assertNotNull(endedLog.terminatedAtMs)
        assertTrue(endedLog.durationSeconds >= 1L)

        // 4. Device & SIM Audit PDF & CSV generate cleanly with honest hardware identity (no Build.SERIAL 'unknown' claim)
        val deviceSimPdf = PdfReportGenerator(context).generateDeviceAndSimAuditReportPdf(
            config = lockedCfg,
            adminIdentity = "IT_LEAD",
            liveSimSlots = listOf(simSlot(0, present = true)),
            itRegisteredSims = listOf(regSim),
            simReplacements = replHistory,
            simEvents = emptyList(),
            alerts = emptyList()
        )
        assertTrue(deviceSimPdf.pdfFile.exists() && deviceSimPdf.pdfFile.length() > 100L)
        assertEquals(PdfReportGenerator.AUDIT_REPORTS_CACHE_DIR, deviceSimPdf.pdfFile.parentFile?.name)
        assertTrue(deviceSimPdf.pageCount >= 1)
        assertEquals(64, deviceSimPdf.pdfSha256Digest.length)
        val deviceSimPdfBytes = deviceSimPdf.pdfFile.readBytes()
        assertEquals("%PDF-", String(deviceSimPdfBytes.copyOfRange(0, 5), Charsets.US_ASCII))
        assertTrue(String(deviceSimPdfBytes, Charsets.ISO_8859_1).contains("%%EOF"))

        val deviceSimCsv = CsvReportGenerator(context).generateDeviceAndSimReportCsv(
            config = lockedCfg,
            adminIdentity = "IT_LEAD",
            liveSimSlots = listOf(simSlot(0, present = true)),
            itRegisteredSims = listOf(regSim),
            simReplacements = replHistory,
            simEvents = emptyList(),
            alerts = emptyList()
        )
        val csvText = deviceSimCsv.csvFile.readText()
        assertFalse("Unverified hardware serial must NOT be mislabeled SYSTEM_DETECTED", csvText.contains("HARDWARE_SERIAL,unknown,SOURCE,SYSTEM_DETECTED"))
        assertTrue("Device & SIM CSV must preserve LOST old SIM status", csvText.contains("Old SIM lost in field"))
    }
}
