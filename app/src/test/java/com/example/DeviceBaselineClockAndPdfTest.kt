package com.example

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.provider.Settings
import android.telephony.TelephonyManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.audit.AuditLogManager
import com.example.data.DeviceBaselineEntity
import com.example.data.KioskDao
import com.example.data.KioskDatabase
import com.example.data.PolicyConfigEntity
import com.example.policy.KioskDeviceAdminReceiver
import com.example.policy.KioskPolicyManager
import com.example.reporting.CsvReportGenerator
import com.example.reporting.PdfReportGenerator
import com.example.reporting.ReportVisualGroup
import com.example.security.AdminAuthenticationManager
import com.example.security.SecurityHoldManager
import com.example.sync.OfflineSyncEngine
import com.example.telemetry.CommunicationAuditManager
import com.example.telemetry.DeviceBaselineAndClockManager
import com.example.telemetry.DeviceStatusManager
import com.example.telemetry.SimStatusManager
import com.example.ui.AdminAlertsAndSimTab
import com.example.ui.AdminReportsAndDiagnosticsTab
import com.example.ui.KioskDashboardScreen
import com.example.ui.theme.ShieldKioskTheme
import com.example.viewmodel.KioskViewModel
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
class DeviceBaselineClockAndPdfTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: KioskDatabase
    private lateinit var dao: KioskDao
    private lateinit var auditManager: AuditLogManager
    private lateinit var authManager: AdminAuthenticationManager
    private lateinit var policyManager: KioskPolicyManager
    private lateinit var holdManager: SecurityHoldManager
    private lateinit var simManager: SimStatusManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearPrefs()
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
        simManager = SimStatusManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            securityHoldManager = holdManager
        )
    }

    @After
    fun tearDown() {
        database.close()
        clearPrefs()
    }

    private fun clearPrefs() {
        listOf(
            "shield_baseline_clock_prefs",
            SimStatusManager.PREFS_SHUTDOWN,
            "shield_kiosk_admin_vault"
        ).forEach { name ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    private fun emptySlot(slotIndex: Int = 0): SimStatusManager.ObservedSimSlot {
        return SimStatusManager.ObservedSimSlot(
            slotIndex = slotIndex,
            slotLabel = "SIM SLOT ${slotIndex + 1}",
            slotAvailability = SimStatusManager.AVAILABILITY_NO_SIM,
            simStateCode = TelephonyManager.SIM_STATE_ABSENT,
            simStateLabel = "ABSENT",
            isSimPresent = false,
            telecomProviderCategory = "Unknown",
            carrierName = "No SIM Card",
            networkOperatorName = "No Network (Empty Slot)",
            operatorMccMnc = "Unavailable",
            subscriptionIdLabel = "None (Empty Slot)",
            phoneNumberLabel = SimStatusManager.PHONE_UNAVAILABLE_TEXT,
            simIdentifierLabel = SimStatusManager.ICCID_RESTRICTED_TEXT,
            mobileNetworkStatus = "NO_SIM",
            statusSeverity = "GREY",
            slotStateClassification = SimStatusManager.SLOT_STATE_EMPTY
        )
    }

    private fun presentSimSlot(
        slotIndex: Int = 0,
        carrier: String = "Econet Wireless",
        subId: String = "Sub#10",
        phone: String = "+263771000111",
        iccid: String = "8926301000111222"
    ): SimStatusManager.ObservedSimSlot {
        return SimStatusManager.ObservedSimSlot(
            slotIndex = slotIndex,
            slotLabel = "SIM SLOT ${slotIndex + 1}",
            slotAvailability = SimStatusManager.AVAILABILITY_PRESENT,
            simStateCode = TelephonyManager.SIM_STATE_READY,
            simStateLabel = "READY",
            isSimPresent = true,
            telecomProviderCategory = SimStatusManager.classifyTelecomProvider(carrier, carrier, ""),
            carrierName = carrier,
            networkOperatorName = carrier,
            operatorMccMnc = "648-04",
            subscriptionIdLabel = subId,
            phoneNumberLabel = phone,
            simIdentifierLabel = iccid,
            mobileNetworkStatus = "CONNECTED (4G LTE)",
            statusSeverity = "GREEN",
            slotStateClassification = SimStatusManager.SLOT_STATE_PRESENT
        )
    }

    @Test
    fun scenario1_emptySimBaselineAndRepeatedReboots_noFalseClockOrSimAlarmsAndNoNaStrings() = runBlocking {
        var wallMs = 1_750_000_000_000L
        var elapsedMs = 20_000L
        var bootCount = 1

        simManager.liveSlotObserver = { listOf(emptySlot(0), emptySlot(1)) }
        val manager = DeviceBaselineAndClockManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            simStatusManager = simManager,
            wallTimeProvider = { wallMs },
            elapsedRealtimeProvider = { elapsedMs },
            timezoneIdProvider = { "Africa/Harare" },
            autoTimeProvider = { true },
            autoTimeZoneProvider = { true },
            bootCountProvider = { bootCount }
        )

        // First installation baseline establishment with two empty SIM slots
        val initial = manager.performControlledStartupReconciliation("TPS-NO-SIM", isBootEvent = false)
        assertEquals(DeviceBaselineEntity.STATUS_ESTABLISHED, initial.baseline.baselineStatus)
        assertEquals(2, initial.slots.size)
        assertTrue(initial.slots.all { it.slotStateClassification == SimStatusManager.SLOT_STATE_EMPTY })
        assertTrue(initial.slots.all { it.slotAvailability == SimStatusManager.AVAILABILITY_NO_SIM })

        // Simulate 3 normal phone restarts with empty SIM slots
        repeat(3) { idx ->
            bootCount += 1
            wallMs += 3_600_000L
            elapsedMs = 15_000L // Elapsed clock resets after reboot
            val recon = manager.performControlledStartupReconciliation("TPS-NO-SIM", isBootEvent = true)
            assertEquals(DeviceBaselineEntity.STATUS_ESTABLISHED, recon.baseline.baselineStatus)
            assertEquals(
                AuditLogManager.EventTypes.NORMAL_REBOOT_CLOCK_RECONCILIATION,
                recon.clockResult?.classification
            )
            // Also simulate OS TIME_SET firing shortly after boot settling
            val clockEv = manager.evaluateClockOrTimezoneEvent("TPS-NO-SIM", Intent.ACTION_TIME_CHANGED)
            assertEquals(
                AuditLogManager.Categories.INFORMATIONAL,
                clockEv.eventCategory
            )
            assertFalse("Boot #$idx should not create alert", clockEv.alertCreated)
        }

        val allEvents = dao.getAllAuditEventsAscending()
        assertFalse(
            "Must never log legacy CLOCK_CHANGE_OBSERVED",
            allEvents.any { it.eventType == "CLOCK_CHANGE_OBSERVED" }
        )
        assertFalse(
            "No spurious SIM_REMOVED or SIM_REPLACED for empty slots",
            allEvents.any {
                it.eventType == AuditLogManager.EventTypes.SIM_REMOVED ||
                    it.eventType == AuditLogManager.EventTypes.SIM_REPLACED
            }
        )
        assertEquals(0, dao.getAllSecurityAlertsOnce(100).size)
        assertNull(holdManager.getActiveHoldOnce())
        assertTrue(auditManager.verifyChainIntegrity().isIntact)
    }

    @Test
    fun scenario2_singleSimMultipleRebootsAndShutdown_recordsNormalRestartAndIntactChain() = runBlocking {
        var wallMs = 1_750_100_000_000L
        var elapsedMs = 45_000L
        var bootCount = 5

        simManager.liveSlotObserver = { listOf(presentSimSlot(0)) }
        val manager = DeviceBaselineAndClockManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            simStatusManager = simManager,
            wallTimeProvider = { wallMs },
            elapsedRealtimeProvider = { elapsedMs },
            timezoneIdProvider = { "Africa/Harare" },
            autoTimeProvider = { true },
            autoTimeZoneProvider = { true },
            bootCountProvider = { bootCount }
        )

        manager.ensureBaselineEstablished("TPS-SINGLE-01")
        simManager.inspectSimAndDetectChanges("TPS-SINGLE-01", SimStatusManager.METHOD_PERIODIC_RECONCILIATION)

        // Power down + Reboot twice with same SIM
        repeat(2) {
            simManager.recordDeviceShutdown("TPS-SINGLE-01")
            manager.recordDeviceShutdownTimestamp("TPS-SINGLE-01")

            bootCount += 1
            wallMs += 1_200_000L
            elapsedMs = 18_000L

            val recon = manager.performControlledStartupReconciliation("TPS-SINGLE-01", isBootEvent = true)
            assertEquals(SimStatusManager.SLOT_STATE_PRESENT, recon.slots.single().slotStateClassification)
            assertEquals(
                AuditLogManager.EventTypes.NORMAL_REBOOT_CLOCK_RECONCILIATION,
                recon.clockResult?.classification
            )
        }

        val events = dao.getAllAuditEventsAscending()
        assertTrue(events.any { it.eventType == AuditLogManager.EventTypes.NORMAL_DEVICE_RESTART_SIM_UNCHANGED })
        assertTrue(events.any { it.eventType == AuditLogManager.EventTypes.NORMAL_REBOOT_CLOCK_RECONCILIATION })
        assertEquals(0, dao.getAllSecurityAlertsOnce(50).size)
        assertNull(holdManager.getActiveHoldOnce())
        assertTrue(auditManager.verifyChainIntegrity().isIntact)
    }

    @Test
    fun scenario3_dualSimAndSlotTransitions_distinguishesEmptyInsertionLiveRemovalAndOfflineAbsence() = runBlocking {
        var slots = listOf(presentSimSlot(0), emptySlot(1))
        simManager.liveSlotObserver = { slots }

        val manager = DeviceBaselineAndClockManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            simStatusManager = simManager
        )
        manager.performControlledStartupReconciliation("TPS-DUAL-01", isBootEvent = false)

        // 1. Reboot with Slot 2 still empty -> empty->empty emits zero SIM alerts
        manager.performControlledStartupReconciliation("TPS-DUAL-01", isBootEvent = true)
        assertEquals(0, dao.getAllSecurityAlertsOnce(50).size)

        // 2. Insert second SIM into previously empty Slot 2 -> SIM_INSERTED (NOT SIM_REPLACED)
        slots = listOf(
            presentSimSlot(0),
            presentSimSlot(1, carrier = "NetOne", subId = "Sub#20", phone = "+263712000222", iccid = "8926302000222333")
        )
        val afterInsert = simManager.inspectSimAndDetectChanges("TPS-DUAL-01", SimStatusManager.METHOD_SIM_STATE_BROADCAST)
        assertEquals(2, afterInsert.size)
        assertTrue(afterInsert.all { it.slotStateClassification == SimStatusManager.SLOT_STATE_PRESENT })

        val simHistoryAfterInsert = dao.getSimEventHistoryOnce(50)
        assertTrue(simHistoryAfterInsert.any { it.slotIndex == 1 && it.eventType == AuditLogManager.EventTypes.SIM_INSERTED })
        assertFalse(simHistoryAfterInsert.any { it.eventType == AuditLogManager.EventTypes.SIM_REPLACED })

        // 3. Boot check with Slot 2 missing -> classified as SIM_STATE_UNKNOWN_OFFLINE (SECURITY_REVIEW)
        slots = listOf(presentSimSlot(0), emptySlot(1))
        simManager.inspectSimAndDetectChanges("TPS-DUAL-01", SimStatusManager.METHOD_BOOT_RECONCILIATION)
        val bootOfflineEvents = dao.getAllAuditEventsAscending()
        val offlineEv = bootOfflineEvents.last { it.eventType == AuditLogManager.EventTypes.SIM_STATE_UNKNOWN_OFFLINE }
        assertEquals(AuditLogManager.Categories.SECURITY_REVIEW, offlineEv.eventCategory)

        // 4. Live operational removal on Slot 1 -> confirmed SIM_REMOVED
        slots = listOf(emptySlot(0), emptySlot(1))
        simManager.inspectSimAndDetectChanges("TPS-DUAL-01", SimStatusManager.METHOD_SIM_STATE_BROADCAST)
        val allEvents = dao.getAllAuditEventsAscending()
        val liveRemoval = allEvents.last { it.eventType == AuditLogManager.EventTypes.SIM_REMOVED }
        assertEquals(AuditLogManager.Categories.CONFIRMED_SECURITY_EVENT, liveRemoval.eventCategory)
        assertEquals(SimStatusManager.SLOT_STATE_PRESENT, liveRemoval.previousState)
        assertEquals(SimStatusManager.SLOT_STATE_EMPTY, liveRemoval.currentState)

        // 5. Boot NOT_READY transition -> OPERATIONAL SIM_BECAME_UNAVAILABLE without false SIM_REMOVED
        val notReadySlot = emptySlot(0).copy(
            simStateCode = TelephonyManager.SIM_STATE_NOT_READY,
            simStateLabel = "NOT READY",
            slotStateClassification = SimStatusManager.SLOT_STATE_NOT_READY,
            slotAvailability = SimStatusManager.AVAILABILITY_UNKNOWN
        )
        slots = listOf(presentSimSlot(0), emptySlot(1))
        simManager.inspectSimAndDetectChanges("TPS-DUAL-01", SimStatusManager.METHOD_PERIODIC_RECONCILIATION)
        slots = listOf(notReadySlot, emptySlot(1))
        val unavailResult = simManager.inspectSimAndDetectChanges("TPS-DUAL-01", SimStatusManager.METHOD_BOOT_RECONCILIATION)
        assertEquals(SimStatusManager.SLOT_STATE_NOT_READY, unavailResult[0].slotStateClassification)
        val afterNotReady = dao.getAllAuditEventsAscending()
        assertEquals(AuditLogManager.EventTypes.SIM_BECAME_UNAVAILABLE, afterNotReady.last().eventType)
        assertEquals(AuditLogManager.Categories.OPERATIONAL, afterNotReady.last().eventCategory)
    }

    @Test
    fun scenario4_clockAndTimezoneClassifications_accuracyAndDeduplicationAndNoFalseHolds() = runBlocking {
        var wallMs = 1_750_200_000_000L
        var elapsedMs = 300_000L
        var tzId = "Africa/Harare"
        var autoTime = true
        var autoTz = true
        val bootCount = 10

        simManager.liveSlotObserver = { listOf(emptySlot(0)) }
        val manager = DeviceBaselineAndClockManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            simStatusManager = simManager,
            wallTimeProvider = { wallMs },
            elapsedRealtimeProvider = { elapsedMs },
            timezoneIdProvider = { tzId },
            autoTimeProvider = { autoTime },
            autoTimeZoneProvider = { autoTz },
            bootCountProvider = { bootCount }
        )
        manager.ensureBaselineEstablished("TPS-CLOCK-01")

        // A. Automatic NITZ / NTP sync while running -> INFORMATIONAL, no alert
        wallMs += 600_000L
        elapsedMs += 600_000L
        val nitzRes = manager.evaluateClockOrTimezoneEvent("TPS-CLOCK-01", Intent.ACTION_TIME_CHANGED)
        assertEquals(AuditLogManager.EventTypes.AUTOMATIC_TIME_SYNCHRONISATION, nitzRes.classification)
        assertEquals(AuditLogManager.Categories.INFORMATIONAL, nitzRes.eventCategory)
        assertFalse(nitzRes.alertCreated)

        // B. Immediate duplicate broadcast (e.g. DATE_CHANGED within < 8s) -> deduplicated = true
        elapsedMs += 1_000L
        wallMs += 500L
        val dupRes = manager.evaluateClockOrTimezoneEvent("TPS-CLOCK-01", Intent.ACTION_DATE_CHANGED)
        assertTrue(dupRes.deduplicated)

        // C. Normal midnight DATE_CHANGED rollover later with autoTime = false and minimal drift -> INFORMATIONAL
        elapsedMs += 60_000L
        wallMs += 60_000L
        autoTime = false
        val midnightRes = manager.evaluateClockOrTimezoneEvent("TPS-CLOCK-01", Intent.ACTION_DATE_CHANGED)
        assertEquals(AuditLogManager.EventTypes.AUTOMATIC_TIME_SYNCHRONISATION, midnightRes.classification)
        assertEquals(AuditLogManager.Categories.INFORMATIONAL, midnightRes.eventCategory)

        // D. Automatic TIMEZONE_CHANGED -> AUTOMATIC_TIMEZONE_ADJUSTMENT
        elapsedMs += 120_000L
        wallMs += 120_000L
        autoTz = true
        tzId = "Africa/Johannesburg"
        val tzAutoRes = manager.evaluateClockOrTimezoneEvent("TPS-CLOCK-01", Intent.ACTION_TIMEZONE_CHANGED)
        assertEquals(AuditLogManager.EventTypes.AUTOMATIC_TIMEZONE_ADJUSTMENT, tzAutoRes.classification)
        assertEquals(AuditLogManager.Categories.INFORMATIONAL, tzAutoRes.eventCategory)

        // E. Manual TIMEZONE_CHANGED with AUTO_TIME_ZONE = false -> CLOCK_CHANGE_SOURCE_UNKNOWN (SECURITY_REVIEW, no hold)
        elapsedMs += 120_000L
        wallMs += 120_000L
        autoTz = false
        tzId = "UTC"
        val tzUnknownRes = manager.evaluateClockOrTimezoneEvent("TPS-CLOCK-01", Intent.ACTION_TIMEZONE_CHANGED)
        assertEquals(AuditLogManager.EventTypes.CLOCK_CHANGE_SOURCE_UNKNOWN, tzUnknownRes.classification)
        assertEquals(AuditLogManager.Categories.SECURITY_REVIEW, tzUnknownRes.eventCategory)
        assertFalse(tzUnknownRes.alertCreated)
        assertNull(holdManager.getActiveHoldOnce())

        // F. Significant manual clock jump with AUTO_TIME = false during powered-on session -> MANUAL_TIME_CHANGE_CONFIRMED
        elapsedMs += 60_000L
        wallMs += 1_800_000L // +30 minutes wall jump in 60s elapsed
        autoTime = false
        val manualRes = manager.evaluateClockOrTimezoneEvent("TPS-CLOCK-01", Intent.ACTION_TIME_CHANGED)
        assertEquals(AuditLogManager.EventTypes.MANUAL_TIME_CHANGE_CONFIRMED, manualRes.classification)
        assertEquals(AuditLogManager.Categories.SECURITY_REVIEW, manualRes.eventCategory)
        assertTrue(manualRes.alertCreated)
        // Must NOT trigger a false Security Hold lockout on clock change
        assertNull(holdManager.getActiveHoldOnce())
    }

    @Test
    fun scenario5_roomMigration7To8_preservesExistingAuditAndSimRecordsAndCreatesDeviceBaseline() = runBlocking {
        val dbName = "migration_7_to_8_test.db"
        context.deleteDatabase(dbName)
        val dbFile: File = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Step 1: Create v7 SQLite schema and insert pre-upgrade rows
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(7) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `audit_events` (
                                `sequenceNumber` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `eventUuid` TEXT NOT NULL,
                                `deviceId` TEXT NOT NULL,
                                `eventType` TEXT NOT NULL,
                                `wallClockTimestampMs` INTEGER NOT NULL,
                                `utcOffsetMinutes` INTEGER NOT NULL,
                                `monotonicElapsedRealtimeMs` INTEGER NOT NULL,
                                `eventSource` TEXT NOT NULL,
                                `simSlot` TEXT NOT NULL,
                                `relatedService` TEXT NOT NULL,
                                `summary` TEXT NOT NULL,
                                `syncStatus` TEXT NOT NULL,
                                `reviewStatus` TEXT NOT NULL,
                                `previousEventHash` TEXT NOT NULL,
                                `entrySha256Hash` TEXT NOT NULL,
                                `adminIdentity` TEXT NOT NULL DEFAULT 'SYSTEM',
                                `eventResult` TEXT NOT NULL DEFAULT 'SUCCESS'
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_audit_events_eventUuid` ON `audit_events` (`eventUuid`)")
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `sim_state_snapshots` (
                                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `slotIndex` INTEGER NOT NULL,
                                `slotLabel` TEXT NOT NULL,
                                `simStateCode` INTEGER NOT NULL,
                                `simStateLabel` TEXT NOT NULL,
                                `isSimPresent` INTEGER NOT NULL,
                                `carrierName` TEXT NOT NULL,
                                `subscriptionIdLabel` TEXT NOT NULL,
                                `phoneNumberLabel` TEXT NOT NULL,
                                `simIdentifierLabel` TEXT NOT NULL,
                                `observedAtMs` INTEGER NOT NULL,
                                `slotAvailability` TEXT NOT NULL DEFAULT 'UNKNOWN',
                                `telecomProviderCategory` TEXT NOT NULL DEFAULT 'Unknown',
                                `networkOperatorName` TEXT NOT NULL DEFAULT 'Unavailable',
                                `operatorMccMnc` TEXT NOT NULL DEFAULT 'Unavailable',
                                `networkRegistrationState` TEXT NOT NULL DEFAULT 'UNKNOWN',
                                `statusSeverity` TEXT NOT NULL DEFAULT 'GREY',
                                `retrievedFieldsCsv` TEXT NOT NULL DEFAULT '',
                                `unavailableFieldsCsv` TEXT NOT NULL DEFAULT '',
                                `lastStateChangeAtMs` INTEGER NOT NULL DEFAULT 0
                            )
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        helper.writableDatabase.use { v7Db ->
            v7Db.execSQL(
                """
                INSERT INTO `audit_events` (
                    sequenceNumber, eventUuid, deviceId, eventType, wallClockTimestampMs,
                    utcOffsetMinutes, monotonicElapsedRealtimeMs, eventSource, simSlot,
                    relatedService, summary, syncStatus, reviewStatus, previousEventHash,
                    entrySha256Hash, adminIdentity, eventResult
                ) VALUES (
                    1, 'legacy-uuid-1', 'TPS-MIG-7', 'APPLICATION_AUTHORIZED', 1740000000000,
                    120, 5000, 'PolicyUi', 'SYSTEM', 'Whitelist', 'Legacy V7 event preserved',
                    'LOCAL_UNVERIFIED', 'NOT_REQUIRED', 'GENESIS', 'abc123legacyhash', 'IT_ADMIN', 'SUCCESS'
                )
                """.trimIndent()
            )
            v7Db.execSQL(
                """
                INSERT INTO `sim_state_snapshots` (
                    id, slotIndex, slotLabel, simStateCode, simStateLabel, isSimPresent,
                    carrierName, subscriptionIdLabel, phoneNumberLabel, simIdentifierLabel, observedAtMs
                ) VALUES (
                    1, 0, 'SIM SLOT 1', 5, 'READY', 1, 'Econet', 'Sub#1', '+263771111111', '892630001', 1740000000000
                )
                """.trimIndent()
            )
        }
        helper.close()

        // Step 2: Run actual MIGRATION_7_8 explicitly on the v7 database, verifying preservation
        val postMigrateHelper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(8) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        if (oldVersion == 7 && newVersion == 8) {
                            KioskDatabase.MIGRATION_7_8.migrate(db)
                        }
                    }
                })
                .build()
        )
        postMigrateHelper.writableDatabase.use { migratedDb ->
            migratedDb.query("SELECT eventUuid, eventCategory, confidenceStatus FROM audit_events").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("legacy-uuid-1", cursor.getString(0))
                assertEquals("OPERATIONAL", cursor.getString(1))
                assertEquals("CONFIRMED", cursor.getString(2))
            }
            migratedDb.query("SELECT carrierName, slotStateClassification FROM sim_state_snapshots").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Econet", cursor.getString(0))
                assertEquals("UNKNOWN", cursor.getString(1))
            }
            migratedDb.execSQL(
                """
                INSERT INTO device_baseline (
                    id, baselineStatus, deviceId, manufacturer, model, androidVersion, sdkInt,
                    baselineCreatedAtMs, baselineWallTimeMs, baselineElapsedRealtimeMs,
                    baselineTimezoneId, baselineAutoTimeEnabled, baselineAutoTimeZoneEnabled,
                    expectedSimSlotCount, simSlotsBaselineSummary, lastBootCount, lastBootAtMs,
                    lastShutdownAtMs, lastReconciledAtMs, lastReconciledElapsedMs,
                    lastReconciledTimezoneId, lastClockStatus
                ) VALUES (
                    1, 'BASELINE_ESTABLISHED', 'TPS-MIG-7', 'Samsung', 'SM-A235F', '14', 34,
                    1750000000000, 1750000000000, 10000, 'Africa/Harare', 1, 1,
                    2, 'SIM SLOT 1: PRESENT', 3, 1750000000000, 0, 1750000000000, 10000,
                    'Africa/Harare', 'INITIAL_CLOCK_BASELINE'
                )
                """.trimIndent()
            )
            migratedDb.query("SELECT baselineStatus, expectedSimSlotCount FROM device_baseline WHERE id = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("BASELINE_ESTABLISHED", cursor.getString(0))
                assertEquals(2, cursor.getInt(1))
            }
        }
        postMigrateHelper.close()
        context.deleteDatabase(dbName)
        Unit
    }

    @Test
    fun scenario6a_colorPaletteAndPdfCsvExport_validAndIncludesBaseline() = runBlocking {
        assertEquals(6, ReportVisualGroup.entries.size)
        assertEquals(6, ReportVisualGroup.entries.map { it.accentHex }.distinct().size)
        assertEquals(
            ReportVisualGroup.DEVICE_AND_BASELINE,
            ReportVisualGroup.classify(AuditLogManager.EventTypes.DEVICE_BASELINE_ESTABLISHED)
        )
        assertEquals(
            ReportVisualGroup.SECURITY_AND_TAMPER,
            ReportVisualGroup.classify(
                AuditLogManager.EventTypes.SIM_REMOVED,
                AuditLogManager.Categories.CONFIRMED_SECURITY_EVENT
            )
        )
        assertEquals(
            ReportVisualGroup.CLOCK_AND_TIMESTAMPS,
            ReportVisualGroup.classify(AuditLogManager.EventTypes.NORMAL_REBOOT_CLOCK_RECONCILIATION)
        )
        assertEquals(
            ReportVisualGroup.SIM_EVENTS,
            ReportVisualGroup.classify(AuditLogManager.EventTypes.SIM_INSERTED)
        )
        assertEquals(
            ReportVisualGroup.DATA_AND_HOTSPOT,
            ReportVisualGroup.classify(AuditLogManager.EventTypes.DATA_WARNING_REACHED)
        )
        assertEquals(
            ReportVisualGroup.COMMS_AND_OPERATIONS,
            ReportVisualGroup.classify(AuditLogManager.EventTypes.CALL_CONNECTED)
        )

        simManager.liveSlotObserver = { listOf(emptySlot(0), presentSimSlot(1, carrier = "NetOne", subId = "Sub#2")) }
        val manager = DeviceBaselineAndClockManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            simStatusManager = simManager
        )
        val recon = manager.performControlledStartupReconciliation("TPS-PDF-01", isBootEvent = false)
        auditManager.logEvent(
            deviceId = "TPS-PDF-01",
            eventType = AuditLogManager.EventTypes.CALL_CONNECTED,
            summary = "Company dispatch call connected cleanly.",
            eventCategory = AuditLogManager.Categories.OPERATIONAL
        )

        val cfg = PolicyConfigEntity(deviceId = "TPS-PDF-01", organizationName = "Bulawayo Fleet")
        val events = dao.getAllAuditEventsAscending()
        val chain = auditManager.verifyChainIntegrity()

        val csvReport = CsvReportGenerator(context).generateDeviceReportCsv(
            periodLabel = "Last 30 Days",
            adminIdentity = "IT_ADMIN",
            appVersionLabel = "2.5-Enterprise",
            config = cfg,
            posReadiness = policyManager.evaluatePosLockdownReadiness(cfg, true),
            chainVerification = chain,
            liveSimSlots = recon.slots,
            simEvents = emptyList(),
            latestDataSnapshot = null,
            appUsageReport = null,
            securityHolds = emptyList(),
            alerts = emptyList(),
            auditEvents = events,
            deviceBaseline = recon.baseline
        )
        val csvText = csvReport.csvFile.readText()
        assertTrue(csvText.contains("A_DEVICE_BASELINE"))
        assertTrue(csvText.contains("BASELINE_ESTABLISHED"))
        assertTrue(csvText.contains("EMPTY"))
        assertFalse("Diagnostic export must not contain ambiguous N/A placeholders", csvText.contains(",N/A,"))

        val pdfReport = PdfReportGenerator(context).generateAuditReportPdf(
            reportTitle = "IT Device Diagnostic & Security Report",
            periodLabel = "Last 30 Days",
            config = cfg,
            chainVerification = chain,
            latestDataSnapshot = null,
            simSnapshots = emptyList(),
            alerts = emptyList(),
            auditEvents = events,
            adminIdentity = "IT_ADMIN",
            liveSimSlots = recon.slots,
            companionCsv = csvReport,
            deviceBaseline = recon.baseline
        )
        assertTrue(pdfReport.pdfFile.exists())
        assertTrue(pdfReport.pdfFile.length() > 500L)
        assertTrue(pdfReport.pageCount >= 1)
        assertEquals(PdfReportGenerator.AUDIT_REPORTS_CACHE_DIR, pdfReport.pdfFile.parentFile?.name)
        assertEquals(64, pdfReport.pdfSha256Digest.length)
        val headerBytes = pdfReport.pdfFile.readBytes().copyOfRange(0, 5)
        assertEquals("%PDF-", String(headerBytes, Charsets.US_ASCII))
    }

    @Test
    fun scenario6b_adminAlertsTab_rendersBaselineCardAndExplicitSimStates() {
        val recon = runBlocking {
            simManager.liveSlotObserver = { listOf(emptySlot(0), presentSimSlot(1, carrier = "NetOne", subId = "Sub#2")) }
            val manager = DeviceBaselineAndClockManager(context, dao, auditManager, simManager)
            manager.performControlledStartupReconciliation("TPS-UI-01", isBootEvent = false)
        }

        composeRule.setContent {
            ShieldKioskTheme(darkTheme = true) {
                AdminAlertsAndSimTab(
                    liveSimSlots = recon.slots,
                    alerts = emptyList(),
                    totalAlertCount = 0,
                    simEvents = emptyList(),
                    totalSimEventCount = 0,
                    simSnapshots = emptyList(),
                    onRefreshSimHardware = {},
                    onResolveAlert = { _, _ -> },
                    onReviewSimIncident = { _, _ -> },
                    onLoadMoreAlerts = {},
                    onLoadMoreSimEvents = {},
                    deviceBaseline = recon.baseline
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("admin_alerts_sim_lazy_list")
            .performScrollToNode(hasTestTag("device_monitoring_baseline_card"))
        composeRule.onNodeWithTag("device_monitoring_baseline_card").assertIsDisplayed()
        composeRule.onNodeWithText("DEVICE MONITORING & BASELINE").assertIsDisplayed()
        composeRule.onNodeWithText("BASELINE_ESTABLISHED").assertIsDisplayed()
    }

    @Test
    fun scenario6c_adminReportsTab_rendersColorLegendBaselineDiagnosticsAndFilters() {
        val (recon, events, chain) = runBlocking {
            simManager.liveSlotObserver = { listOf(emptySlot(0), presentSimSlot(1)) }
            val manager = DeviceBaselineAndClockManager(context, dao, auditManager, simManager)
            val r = manager.performControlledStartupReconciliation("TPS-UI-02", isBootEvent = false)
            auditManager.logEvent(
                deviceId = "TPS-UI-02",
                eventType = AuditLogManager.EventTypes.NORMAL_REBOOT_CLOCK_RECONCILIATION,
                summary = "Normal boot clock check",
                eventCategory = AuditLogManager.Categories.INFORMATIONAL
            )
            Triple(r, dao.getAllAuditEventsAscending(), auditManager.verifyChainIntegrity())
        }
        val cfg = PolicyConfigEntity(deviceId = "TPS-UI-02", organizationName = "Bulawayo Fleet")

        composeRule.setContent {
            ShieldKioskTheme(darkTheme = false) {
                AdminReportsAndDiagnosticsTab(
                    config = cfg,
                    uiState = KioskViewModel.UiTransientState(chainVerification = chain),
                    auditEvents = events,
                    totalAuditCount = events.size,
                    onMarkExternalIntent = {},
                    onGenerateDeviceReport = { _, _ -> },
                    onOpenPdfPreview = {},
                    onSavePdfToUri = {},
                    onSaveCsvToUri = {},
                    onShareReport = { _, _ -> },
                    onPrintPdf = {},
                    onLoadMoreAuditEvents = {},
                    onRefreshIntegrity = {},
                    deviceBaseline = recon.baseline
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("admin_reports_diagnostics_lazy_list")
            .performScrollToNode(hasTestTag("report_color_key_legend"))
        composeRule.onNodeWithTag("report_color_key_legend").assertIsDisplayed()
        composeRule.onNodeWithTag("audit_filter_CLOCK_BOOT").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("audit_filter_SIM").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("audit_filter_DATA").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("audit_filter_ALL").performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun scenario7_postRebootTimezoneAndClockSettlingWithBootCountZero_noFalseErrorsWhileGenuineMidSessionErrorsStillReport() = runBlocking {
        var wallMs = 1_750_300_000_000L
        var elapsedMs = 40_000L
        var tzId = "UTC"
        var autoTime = false
        var autoTz = false
        val bootCount = 0 // Legacy device where Settings.Global.BOOT_COUNT == 0

        simManager.liveSlotObserver = { listOf(presentSimSlot(0)) }
        val localSimManager = SimStatusManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            securityHoldManager = holdManager,
            elapsedRealtimeProvider = { elapsedMs }
        ).apply {
            liveSlotObserver = { listOf(presentSimSlot(0)) }
        }
        val manager = DeviceBaselineAndClockManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            simStatusManager = localSimManager,
            wallTimeProvider = { wallMs },
            elapsedRealtimeProvider = { elapsedMs },
            timezoneIdProvider = { tzId },
            autoTimeProvider = { autoTime },
            autoTimeZoneProvider = { autoTz },
            bootCountProvider = { bootCount }
        )

        manager.ensureBaselineEstablished("TPS-TZ-BOOT")

        // Simulate real phone shutdown + fast 30s reboot (BOOT_COUNT still 0)
        localSimManager.recordDeviceShutdown("TPS-TZ-BOOT")
        manager.recordDeviceShutdownTimestamp("TPS-TZ-BOOT")
        elapsedMs = 12_000L
        wallMs += 30_000L
        manager.markSystemBootBroadcastReceived()
        manager.performControlledStartupReconciliation("TPS-TZ-BOOT", isBootEvent = true)

        // Carrier NITZ / boot settling fires TIMEZONE_CHANGED and TIME_CHANGED at 130s uptime (> 120s)
        // with AUTO_TIME_ZONE = false and AUTO_TIME = false
        elapsedMs = 130_000L
        wallMs += 118_000L
        tzId = "Africa/Harare"
        val bootTzRes = manager.evaluateClockOrTimezoneEvent("TPS-TZ-BOOT", Intent.ACTION_TIMEZONE_CHANGED)
        assertEquals(AuditLogManager.Categories.INFORMATIONAL, bootTzRes.eventCategory)
        assertFalse("Boot timezone settling must not require IT review", bootTzRes.requiresItReview)
        assertFalse("Boot timezone settling must not create alert", bootTzRes.alertCreated)

        elapsedMs = 145_000L
        wallMs += 600_000L // RTC sync adjustment right after boot
        val bootClockRes = manager.evaluateClockOrTimezoneEvent("TPS-TZ-BOOT", Intent.ACTION_TIME_CHANGED)
        assertEquals(AuditLogManager.Categories.INFORMATIONAL, bootClockRes.eventCategory)
        assertFalse("Boot RTC sync must not create alert", bootClockRes.alertCreated)
        assertEquals(0, dao.getAllSecurityAlertsOnce(50).size)

        // Now after the 180s post-boot grace expires, a GENUINE manual timezone & clock change occurs:
        elapsedMs = 300_000L
        wallMs += 155_000L
        tzId = "America/New_York"
        val genuineTzError = manager.evaluateClockOrTimezoneEvent("TPS-TZ-BOOT", Intent.ACTION_TIMEZONE_CHANGED)
        assertEquals(AuditLogManager.Categories.SECURITY_REVIEW, genuineTzError.eventCategory)
        assertTrue(genuineTzError.requiresItReview)

        elapsedMs = 360_000L
        wallMs += 3_600_000L // Genuine manual +1h clock jump while running
        val genuineClockAlert = manager.evaluateClockOrTimezoneEvent("TPS-TZ-BOOT", Intent.ACTION_TIME_CHANGED)
        assertEquals(AuditLogManager.EventTypes.MANUAL_TIME_CHANGE_CONFIRMED, genuineClockAlert.classification)
        assertTrue(genuineClockAlert.alertCreated)
    }

    @Test
    fun scenario8_bootSettlingTransientSimAbsent_suppressesFalseRemovalAndAutoResolvesOfflineAlertOnRecovery() = runBlocking {
        var elapsedMs = 20_000L
        var slots = listOf(presentSimSlot(0), emptySlot(1))
        val localSimManager = SimStatusManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            securityHoldManager = holdManager,
            elapsedRealtimeProvider = { elapsedMs }
        ).apply {
            liveSlotObserver = { slots }
        }
        val manager = DeviceBaselineAndClockManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            simStatusManager = localSimManager,
            elapsedRealtimeProvider = { elapsedMs }
        )

        // Baseline: SIM 1 present
        manager.performControlledStartupReconciliation("TPS-SIM-BOOT", isBootEvent = false)
        assertEquals(0, dao.getAllSecurityAlertsOnce(50).size)

        // Restart phone: BOOT_COMPLETED arrives, early SIM_STATE_CHANGED transiently reports ABSENT during boot grace
        localSimManager.recordDeviceShutdown("TPS-SIM-BOOT")
        elapsedMs = 5_000L
        manager.markSystemBootBroadcastReceived()
        slots = listOf(emptySlot(0), emptySlot(1))
        localSimManager.inspectSimAndDetectChanges("TPS-SIM-BOOT", SimStatusManager.METHOD_SIM_STATE_BROADCAST)

        // Must NOT trigger false SIM_REMOVED!
        assertFalse(
            "Transient ABSENT during boot grace must never trigger SIM_REMOVED",
            dao.getAllAuditEventsAscending().any { it.eventType == AuditLogManager.EventTypes.SIM_REMOVED }
        )
        assertEquals(0, dao.getAllSecurityAlertsOnce(50).size)

        // Even if an offline absence alert happened during slow boot, once the EXACT same SIM settles it auto-resolves!
        localSimManager.inspectSimAndDetectChanges("TPS-SIM-BOOT", SimStatusManager.METHOD_BOOT_RECONCILIATION)
        assertNotNull(dao.getActiveAlertByType(AuditLogManager.EventTypes.SIM_STATE_UNKNOWN_OFFLINE))

        elapsedMs = 18_000L
        slots = listOf(presentSimSlot(0), emptySlot(1))
        localSimManager.inspectSimAndDetectChanges("TPS-SIM-BOOT", SimStatusManager.METHOD_SUBSCRIPTION_LISTENER)
        assertNull(
            "Same SIM completing initialization must auto-resolve transient SIM_STATE_UNKNOWN_OFFLINE alert",
            dao.getActiveAlertByType(AuditLogManager.EventTypes.SIM_STATE_UNKNOWN_OFFLINE)
        )
        assertEquals(
            "Same SIM recovering after boot must not raise false SIM_INSERTED alert",
            0,
            dao.getAllSecurityAlertsOnce(50).count { !it.isResolvedByAdmin }
        )

        // Now after SIM 1 is verified PRESENT in this boot session, a genuine live physical removal MUST alert!
        elapsedMs = 60_000L
        slots = listOf(emptySlot(0), emptySlot(1))
        localSimManager.inspectSimAndDetectChanges("TPS-SIM-BOOT", SimStatusManager.METHOD_SIM_STATE_BROADCAST)
        assertNotNull(dao.getActiveAlertByType(AuditLogManager.EventTypes.SIM_REMOVED))
    }

    @Test
    fun scenario9_pressAndHoldApprovedAppOpensAppInfoAndAllowsCacheClearWithoutItLogin() {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val adminComponent = KioskDeviceAdminReceiver.getComponentName(context)
        val shadowDpm = Shadows.shadowOf(dpm)
        shadowDpm.setActiveAdmin(adminComponent)
        shadowDpm.setDeviceOwner(adminComponent)

        val cfg = PolicyConfigEntity(
            deviceId = "TPS-APPINFO",
            posLayer1DefaultHomeEnabled = true,
            posLayer2AdminGuardEnabled = true,
            posLayer3LockTaskEnabled = false,
            approvedPackagesCsv = "com.smartpark.app"
        )
        policyManager.applyEnterprisePolicies(cfg)

        // Verify DISALLOW_APPS_CONTROL is NOT enforced (operators can Clear Cache / Clear Data),
        // while DISALLOW_UNINSTALL_APPS + uninstall block on ShieldKiosk remain enforced!
        val um = context.getSystemService(Context.USER_SERVICE) as UserManager
        assertFalse(
            "DISALLOW_APPS_CONTROL must be cleared so operators can clear cache/data in App Info",
            um.hasUserRestriction(UserManager.DISALLOW_APPS_CONTROL)
        )
        assertTrue(um.hasUserRestriction(UserManager.DISALLOW_UNINSTALL_APPS))
        assertTrue(dpm.isUninstallBlocked(adminComponent, context.packageName))

        val appInfoIntent = policyManager.buildApprovedAppInfoIntent("com.smartpark.app")
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, appInfoIntent.action)
        assertEquals("package:com.smartpark.app", appInfoIntent.dataString)

        var launchedCount = 0
        var appInfoRequestedPkg: String? = null
        val approvedItem = KioskPolicyManager.InstalledAppItem(
            packageName = "com.smartpark.app",
            label = "Smart Park",
            isInstalled = true,
            isLaunchable = true,
            isApprovedByIt = true,
            shortDescription = "Parking enforcement client",
            category = "OPERATIONS"
        )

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
                    onLaunchApprovedApp = { _, app -> launchedCount++ },
                    onOpenApprovedAppInfo = { _, app -> appInfoRequestedPkg = app.packageName },
                    onClearApprovedAppCache = { _, app -> appInfoRequestedPkg = app.packageName },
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
        composeRule.onNodeWithTag("launch_app_com.smartpark.app")
            .performTouchInput { longClick() }
        composeRule.waitForIdle()

        assertEquals("com.smartpark.app", appInfoRequestedPkg)
        assertEquals(0, launchedCount)

        composeRule.onNodeWithTag("launch_app_com.smartpark.app").performClick()
        composeRule.waitForIdle()
        assertEquals(1, launchedCount)
    }
}
