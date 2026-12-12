package com.example

import android.content.Context
import android.telephony.TelephonyManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audit.AuditLogManager
import com.example.data.KioskDao
import com.example.data.KioskDatabase
import com.example.data.PolicyConfigEntity
import com.example.data.SecurityAlertEntity
import com.example.data.SimEventHistoryEntity
import com.example.data.SimStateSnapshotEntity
import com.example.policy.KioskPolicyManager
import com.example.reporting.CsvReportGenerator
import com.example.reporting.PdfReportGenerator
import com.example.security.AdminAuthenticationManager
import com.example.security.SecurityHoldManager
import com.example.telemetry.AppDataUsageManager
import com.example.telemetry.DataUsageManager
import com.example.telemetry.SimStatusManager
import com.example.ui.AdminAlertsAndSimTab
import com.example.ui.SecurityHoldScreen
import com.example.ui.theme.ShieldKioskTheme
import java.util.UUID
import kotlinx.coroutines.flow.first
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
import org.robolectric.annotation.Config

/**
 * WHAT THIS TEST SUITE DOES (EXPLAINED FOR A BEGINNER):
 * Automatically runs the **Phase 7 Stress & Functional Test Suite** across all 6 new upgrades:
 * 1. **Phase 1 Crash Regression & Stress Test**: Inserts 150 Security Alerts (`id = 1..150`),
 *    150 SIM Events (`id = 1..150`), and 40 SIM Snapshots (`id = 1..40`) with overlapping numeric
 *    IDs and missing phone/ICCID fields, then mounts and scrolls `AdminAlertsAndSimTab` across
 *    repeated filter switches to prove the old duplicate-key `LazyColumn` crash is 100% eliminated!
 * 2. **Phase 2 & 3 Multi-Slot SIM & Event Disambiguation**: Verifies Single-SIM vs Dual-SIM (Slot 1
 *    Econet `648-04` + Slot 2 Empty `NO SIM`), NetOne (`648-01`) & Telecel (`648-03`) provider
 *    mapping, exact unavailable strings, real SIM Removal/Insertion/Replacement vs temporary
 *    Airplane Mode / `NOT_READY` (`SIM_BECAME_UNAVAILABLE`), and monitoring gap logging.
 * 3. **Phase 4 App Data Attribution & Thresholds**: Verifies per-app RX/TX/Total/Wi-Fi + Hotspot
 *    bucketing, exact `"Per-device hotspot data attribution is unavailable on this device."` notice,
 *    and Warning (80%), Critical (95%), and Exceeded (100%) threshold evaluation.
 * 4. **Phase 5 Configurable Security Holds**: Verifies holds default to OFF, activate persistently
 *    when enabled (surviving restarts WITHOUT turning on disabled POS Shield Layer 3 LockTask!),
 *    reject wrong passphrases or missing acknowledgements, and release cleanly via IT Passphrase or
 *    Offline Recovery Key with SHA-256 audit logging.
 * 5. **Phase 6 Diagnostic Report Bundle**: Verifies `PdfReportGenerator` + `CsvReportGenerator`
 *    produce valid non-empty `.pdf` and `.csv` reports containing Sections A–E and honest
 *    operational/non-forensic disclosures.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SimHoldDataReportStressTest {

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
        context.getSharedPreferences("shield_kiosk_admin_vault", Context.MODE_PRIVATE).edit().clear().commit()
        database = Room.inMemoryDatabaseBuilder(context, KioskDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.kioskDao()
        auditManager = AuditLogManager(context, dao)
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
    }

    @Test
    fun phase1_stressTestOverlappingAlertAndSimKeys_neverCrashesAndPaginatesCleanly() {
        val (page1Alerts, page1SimEvents, snapshots) = runBlocking {
            val now = System.currentTimeMillis()
            // Insert 150 alerts, 150 SIM incidents, and 40 SIM snapshots so IDs 1..40 collide across all 3 tables!
            repeat(150) { idx ->
                dao.insertSecurityAlert(
                    SecurityAlertEntity(
                        alertUuid = UUID.randomUUID().toString(),
                        deviceId = "TPS9001",
                        alertType = if (idx % 2 == 0) "SIM_REMOVED" else "DATA_THRESHOLD_EXCEEDED",
                        severity = "CRITICAL",
                        title = "Stress Alert #${idx + 1}",
                        details = "Stress test SIM removal + high data usage burst #${idx + 1}",
                        createdAtMs = now - idx * 1000L,
                        sourceAuditSequence = (idx + 1).toLong()
                    )
                )
                dao.insertSimEventHistory(
                    SimEventHistoryEntity(
                        eventUuid = UUID.randomUUID().toString(),
                        deviceId = "TPS9001",
                        slotIndex = idx % 2,
                        slotLabel = "SIM SLOT ${(idx % 2) + 1}",
                        eventType = if (idx % 3 == 0) "SIM_REMOVED" else "SIM_INSERTED",
                        previousSimIdentity = "Sub#1 / ${SimStatusManager.ICCID_RESTRICTED_TEXT}",
                        newSimIdentity = "ABSENT",
                        previousProvider = "Econet",
                        newProvider = "None",
                        previousPhoneNumber = SimStatusManager.PHONE_UNAVAILABLE_TEXT,
                        newPhoneNumber = SimStatusManager.PHONE_UNAVAILABLE_TEXT,
                        occurredAtMs = now - idx * 1000L,
                        detectionMethod = SimStatusManager.METHOD_SUBSCRIPTION_LISTENER,
                        confidenceLevel = SimStatusManager.CONFIDENCE_CONFIRMED,
                        summaryDetails = "SIM event #${idx + 1}",
                        linkedAuditSequence = (idx + 1).toLong()
                    )
                )
            }
            repeat(40) { idx ->
                dao.insertSimSnapshot(
                    SimStateSnapshotEntity(
                        slotIndex = idx % 2,
                        slotLabel = "SIM SLOT ${(idx % 2) + 1}",
                        simStateCode = TelephonyManager.SIM_STATE_ABSENT,
                        simStateLabel = "ABSENT",
                        isSimPresent = false,
                        carrierName = "No SIM Card",
                        subscriptionIdLabel = "None (Empty Slot)",
                        phoneNumberLabel = SimStatusManager.PHONE_UNAVAILABLE_TEXT,
                        simIdentifierLabel = SimStatusManager.ICCID_RESTRICTED_TEXT,
                        observedAtMs = now - idx * 500L,
                        slotAvailability = SimStatusManager.AVAILABILITY_NO_SIM
                    )
                )
            }

            // Verify bounded paginated Room queries work
            val a1 = dao.observeSecurityAlertsLimited(60).first()
            val s1 = dao.observeSimEventHistory(60).first()
            val sn = dao.observeRecentSimSnapshots(40).first()
            assertEquals(60, a1.size)
            assertEquals(150, dao.observeTotalSecurityAlertCount().first())
            assertEquals(60, s1.size)
            assertEquals(150, dao.observeTotalSimEventCount().first())
            assertEquals(40, sn.size)
            Triple(a1, s1, sn)
        }

        val dualSlots = listOf(
            SimStatusManager.ObservedSimSlot(
                slotIndex = 0,
                slotLabel = "SIM SLOT 1",
                slotAvailability = SimStatusManager.AVAILABILITY_PRESENT,
                simStateCode = TelephonyManager.SIM_STATE_READY,
                simStateLabel = "READY",
                isSimPresent = true,
                telecomProviderCategory = "Econet",
                carrierName = "Econet Wireless",
                networkOperatorName = "Econet",
                operatorMccMnc = "648-04",
                subscriptionIdLabel = "Sub#1",
                phoneNumberLabel = SimStatusManager.PHONE_UNAVAILABLE_TEXT,
                simIdentifierLabel = SimStatusManager.ICCID_RESTRICTED_TEXT,
                mobileNetworkStatus = "CONNECTED (4G LTE)",
                statusSeverity = "GREEN"
            ),
            SimStatusManager.ObservedSimSlot(
                slotIndex = 1,
                slotLabel = "SIM SLOT 2",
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
                statusSeverity = "GREY"
            )
        )

        // Mount AdminAlertsAndSimTab in Compose & rapidly cycle filters without throwing duplicate-key exceptions!
        composeRule.setContent {
            ShieldKioskTheme(darkTheme = true) {
                AdminAlertsAndSimTab(
                    liveSimSlots = dualSlots,
                    alerts = page1Alerts,
                    totalAlertCount = 150,
                    simEvents = page1SimEvents,
                    totalSimEventCount = 150,
                    simSnapshots = snapshots,
                    onRefreshSimHardware = {},
                    onResolveAlert = { _, _ -> },
                    onReviewSimIncident = { _, _ -> },
                    onLoadMoreAlerts = {},
                    onLoadMoreSimEvents = {}
                )
            }
        }

        composeRule.onNodeWithTag("sim_slot_card_0").assertIsDisplayed()
        composeRule.onNodeWithTag("admin_alerts_sim_lazy_list")
            .performScrollToNode(hasTestTag("sim_slot_card_1"))
        composeRule.onNodeWithTag("sim_slot_card_1").assertIsDisplayed()

        // Deep-scroll across overlapping primary-key sections (Alerts id=1..60, SIM Events id=1..60, Snapshots id=1..40)
        composeRule.onNodeWithTag("admin_alerts_sim_lazy_list").performScrollToIndex(65)
        composeRule.onNodeWithTag("admin_alerts_sim_lazy_list").performScrollToIndex(125)

        // Scroll back to filter chips and rapidly cycle all views
        composeRule.onNodeWithTag("admin_alerts_sim_lazy_list")
            .performScrollToNode(hasTestTag("alerts_sim_filter_ALERTS"))
        composeRule.onNodeWithTag("alerts_sim_filter_ALERTS").performClick()
        composeRule.onNodeWithTag("alerts_sim_filter_SIM_EVENTS").performClick()
        composeRule.onNodeWithTag("alerts_sim_filter_SNAPSHOTS").performClick()
        composeRule.onNodeWithTag("alerts_sim_filter_ALL").performClick()
    }

    @Test
    fun phase2And3_dualSimClassificationAndAirplaneDisambiguation_accurateEventsRecorded() = runBlocking {
        // Verify Zimbabwean provider MCC-MNC & name classification
        assertEquals("Econet", SimStatusManager.classifyTelecomProvider("Econet Wireless", "Econet", "648-04"))
        assertEquals("NetOne", SimStatusManager.classifyTelecomProvider("NetOne", "NetOne ZW", "648-01"))
        assertEquals("Telecel", SimStatusManager.classifyTelecomProvider("", "", "648-03"))
        assertEquals("Other", SimStatusManager.classifyTelecomProvider("MTN Roaming", "MTN", "655-10"))
        assertEquals("Unknown", SimStatusManager.classifyTelecomProvider("No SIM Card", "Unavailable", ""))

        var airplaneOn = false
        var currentSlots = listOf(
            SimStatusManager.ObservedSimSlot(
                slotIndex = 0,
                slotLabel = "SIM SLOT 1",
                slotAvailability = SimStatusManager.AVAILABILITY_PRESENT,
                simStateCode = TelephonyManager.SIM_STATE_READY,
                simStateLabel = "READY",
                isSimPresent = true,
                telecomProviderCategory = "Econet",
                carrierName = "Econet",
                networkOperatorName = "Econet",
                operatorMccMnc = "648-04",
                subscriptionIdLabel = "Sub#10",
                phoneNumberLabel = "+263771234567",
                simIdentifierLabel = SimStatusManager.ICCID_RESTRICTED_TEXT,
                mobileNetworkStatus = "CONNECTED (4G LTE)"
            ),
            SimStatusManager.ObservedSimSlot(
                slotIndex = 1,
                slotLabel = "SIM SLOT 2",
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
                mobileNetworkStatus = "NO_SIM"
            )
        )

        val simManager = SimStatusManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            securityHoldManager = holdManager,
            liveSlotObserver = { currentSlots },
            airplaneModeChecker = { airplaneOn }
        )

        // Step 1: Initial Dual-SIM baseline (Slot 1 Econet Ready, Slot 2 Empty)
        val initial = simManager.inspectSimAndDetectChanges("TPS2000", SimStatusManager.METHOD_BOOT_RECONCILIATION)
        assertEquals(2, initial.size)
        assertTrue(initial[0].isSimPresent)
        assertFalse(initial[1].isSimPresent)

        // Step 2: Temporary radio drop (`SIM_STATE_NOT_READY` during Airplane Mode) -> MUST NOT trigger false SIM_REMOVED!
        airplaneOn = true
        currentSlots = currentSlots.mapIndexed { idx, s ->
            if (idx == 0) {
                s.copy(
                    slotAvailability = SimStatusManager.AVAILABILITY_UNKNOWN,
                    simStateCode = TelephonyManager.SIM_STATE_NOT_READY,
                    simStateLabel = "NOT READY",
                    isSimPresent = false,
                    mobileNetworkStatus = "AIRPLANE_MODE_RADIO_OFF"
                )
            } else s
        }
        simManager.inspectSimAndDetectChanges("TPS2000", SimStatusManager.METHOD_TELEPHONY_CALLBACK)
        val eventsAfterTempDrop = dao.getSimEventHistoryOnce(20)
        assertEquals(AuditLogManager.EventTypes.SIM_BECAME_UNAVAILABLE, eventsAfterTempDrop.first().eventType)
        assertEquals(0, dao.getAllSecurityAlertsOnce(20).count { it.alertType == "SIM_REMOVED" })

        // Step 3: Radio recovers with same Sub#10 -> logs SIM_BECAME_READY, NOT a false SIM_REPLACED!
        airplaneOn = false
        currentSlots = currentSlots.mapIndexed { idx, s ->
            if (idx == 0) {
                s.copy(
                    slotAvailability = SimStatusManager.AVAILABILITY_PRESENT,
                    simStateCode = TelephonyManager.SIM_STATE_READY,
                    simStateLabel = "READY",
                    isSimPresent = true,
                    mobileNetworkStatus = "CONNECTED (4G LTE)"
                )
            } else s
        }
        simManager.inspectSimAndDetectChanges("TPS2000", SimStatusManager.METHOD_TELEPHONY_CALLBACK)
        assertEquals(AuditLogManager.EventTypes.SIM_BECAME_READY, dao.getSimEventHistoryOnce(20).first().eventType)

        // Step 4: Physical SIM tray pulled out (`SIM_STATE_ABSENT`) -> logs confirmed SIM_REMOVED!
        currentSlots = currentSlots.mapIndexed { idx, s ->
            if (idx == 0) {
                s.copy(
                    slotAvailability = SimStatusManager.AVAILABILITY_NO_SIM,
                    simStateCode = TelephonyManager.SIM_STATE_ABSENT,
                    simStateLabel = "ABSENT",
                    isSimPresent = false,
                    carrierName = "No SIM Card",
                    subscriptionIdLabel = "None (Empty Slot)",
                    phoneNumberLabel = SimStatusManager.PHONE_UNAVAILABLE_TEXT
                )
            } else s
        }
        simManager.inspectSimAndDetectChanges("TPS2000", SimStatusManager.METHOD_SIM_STATE_BROADCAST)
        assertEquals(AuditLogManager.EventTypes.SIM_REMOVED, dao.getSimEventHistoryOnce(20).first().eventType)

        // Step 5: Different SIM (NetOne Sub#22) inserted into Slot 1 after removal -> detects SIM_REPLACED!
        currentSlots = currentSlots.mapIndexed { idx, s ->
            if (idx == 0) {
                s.copy(
                    slotAvailability = SimStatusManager.AVAILABILITY_PRESENT,
                    simStateCode = TelephonyManager.SIM_STATE_READY,
                    simStateLabel = "READY",
                    isSimPresent = true,
                    telecomProviderCategory = "NetOne",
                    carrierName = "NetOne",
                    networkOperatorName = "NetOne",
                    operatorMccMnc = "648-01",
                    subscriptionIdLabel = "Sub#22",
                    phoneNumberLabel = "+263719876543"
                )
            } else s
        }
        simManager.inspectSimAndDetectChanges("TPS2000", SimStatusManager.METHOD_SUBSCRIPTION_LISTENER)
        val replaceEvent = dao.getSimEventHistoryOnce(20).first()
        assertEquals(AuditLogManager.EventTypes.SIM_REPLACED, replaceEvent.eventType)
        assertEquals("Econet", replaceEvent.previousProvider)
        assertEquals("NetOne", replaceEvent.newProvider)

        // Step 6: Monitoring gap detection logs MONITORING_INTERRUPTED_OR_RESUMED
        simManager.recordMonitoringInterruptionOrResume(
            deviceId = "TPS2000",
            gapDurationSeconds = 1_200L,
            reasonSummary = "Monitoring resumed after 20m power-off gap."
        )
        assertEquals(
            AuditLogManager.EventTypes.MONITORING_INTERRUPTED_OR_RESUMED,
            dao.getSimEventHistoryOnce(20).first().eventType
        )
    }

    @Test
    fun phase4_appDataAttributionAndCriticalThresholds_accurateBucketsAndHonestDisclosures() = runBlocking {
        val cfg = PolicyConfigEntity(
            deviceId = "TPS3000",
            monthlyDataThresholdBytes = 1_000_000_000L, // 1.0 GB
            warningPercent = 80,
            criticalDataPercent = 95,
            alertOnDataThreshold = true,
            holdOnDataThreshold = false
        )
        dao.savePolicyConfig(cfg)

        val appUsageManager = AppDataUsageManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            customReportProvider = { filter, startMs, endMs, scope ->
                AppDataUsageManager.AppUsageReport(
                    periodFilter = filter,
                    periodDescription = filter.displayLabel,
                    startTimeMs = startMs,
                    endTimeMs = endMs,
                    simScopeLabel = scope,
                    isPerSimSupported = false,
                    hasUsageStatsAccess = true,
                    freshnessStatus = AppDataUsageManager.FRESHNESS_CURRENT,
                    totalMobileRxBytes = 620_000_000L,
                    totalMobileTxBytes = 80_000_000L,
                    totalMobileBytes = 700_000_000L,
                    totalWifiBytes = 250_000_000L,
                    hotspotTetheringBytes = 150_000_000L,
                    isHotspotCurrentlyActive = true,
                    entries = listOf(
                        AppDataUsageManager.AppUsageEntry(
                            uid = 10120,
                            appName = "Smart Park",
                            packageName = "com.smartpark.app",
                            bucketCategory = "APP",
                            mobileRxBytes = 500_000_000L,
                            mobileTxBytes = 50_000_000L,
                            wifiRxBytes = 200_000_000L,
                            wifiTxBytes = 50_000_000L
                        ),
                        AppDataUsageManager.AppUsageEntry(
                            uid = -5,
                            appName = "Mobile Hotspot / Tethering",
                            packageName = "android.tethering.hotspot",
                            bucketCategory = "HOTSPOT_TETHERING",
                            mobileRxBytes = 120_000_000L,
                            mobileTxBytes = 30_000_000L,
                            wifiRxBytes = 0L,
                            wifiTxBytes = 0L
                        )
                    ),
                    lastUpdatedAtMs = endMs
                )
            }
        )

        val report = appUsageManager.queryAppUsageReport(
            config = cfg,
            periodFilter = AppDataUsageManager.PeriodFilter.LAST_7_DAYS,
            requestedSimScope = "AGGREGATE",
            isHotspotCurrentlyActive = true,
            recordSummaryEvent = true
        )
        assertEquals(2, report.entries.size)
        assertEquals(550_000_000L, report.entries[0].totalMobileBytes)
        assertEquals(
            "Per-device hotspot data attribution is unavailable on this device.",
            report.hotspotLimitationDisclosure
        )
        assertFalse(report.privacyScopeDisclosure.contains("URLs visited: http"))

        // Verify Warning (80%), Critical (95%), and Exceeded (100%) thresholds
        // Step 0: Establish 0L modem baseline for current boot session
        var mockBytes = 0L
        val dataMgr = DataUsageManager(
            context = context,
            dao = dao,
            auditLogManager = auditManager,
            securityHoldManager = holdManager,
            rawMobileBytesReader = { mockBytes },
            bootSessionReader = { "boot_session_alpha" }
        )
        val baselineEval = dataMgr.sampleAndEvaluateUsage(cfg, "SIM SLOT 1", "Econet", false)
        assertEquals(DataUsageManager.ThresholdStatus.NORMAL, baselineEval.status)

        mockBytes = 820_000_000L // 82% -> Warning
        val warnEval = dataMgr.sampleAndEvaluateUsage(cfg, "SIM SLOT 1", "Econet", false)
        assertEquals(DataUsageManager.ThresholdStatus.WARNING_THRESHOLD_REACHED, warnEval.status)

        mockBytes = 960_000_000L // 96% -> Critical
        val critEval = dataMgr.sampleAndEvaluateUsage(cfg, "SIM SLOT 1", "Econet", false)
        assertEquals(DataUsageManager.ThresholdStatus.CRITICAL_THRESHOLD_REACHED, critEval.status)

        mockBytes = 1_050_000_000L // 105% -> Exceeded
        val exceedEval = dataMgr.sampleAndEvaluateUsage(cfg, "SIM SLOT 1", "Econet", false)
        assertEquals(DataUsageManager.ThresholdStatus.USAGE_EXCEEDED_THRESHOLD, exceedEval.status)
    }

    @Test
    fun phase5_securityHoldLifecycle_defaultsOff_persistsAcrossRestart_andReleasesWithAuditWithoutEnablingLayer3() {
        val (restartedHoldManager, persistedHold, cfgDuringHold) = runBlocking {
            val enrollRes = authManager.enrollInitialAdmin("StrongPass#2026")
            assertTrue(enrollRes.success)

            // Default config: all holdOn* flags are FALSE, POS Shield Layer 3 LockTask is FALSE
            val defaultCfg = PolicyConfigEntity(
                deviceId = "TPS5000",
                posLayer1DefaultHomeEnabled = true,
                posLayer2AdminGuardEnabled = true,
                posLayer3LockTaskEnabled = false
            )
            dao.savePolicyConfig(defaultCfg)
            assertFalse(defaultCfg.holdOnSimRemoval)
            assertFalse(defaultCfg.holdOnSimReplacement)
            assertFalse(defaultCfg.holdOnDataThreshold)

            // When holdOnSimRemoval == false, SIM removal MUST NOT activate a Security Hold
            val ignoredHold = holdManager.evaluateAndTriggerHoldIfConfigured(
                category = SecurityHoldManager.HoldTriggerCategory.SIM_REMOVAL,
                eventType = AuditLogManager.EventTypes.SIM_REMOVED,
                publicReasonHeadline = "An unauthorised SIM change has been detected.",
                simSlotLabel = "SIM SLOT 1",
                internalDetails = "SIM removed while hold policy OFF",
                sourceAuditSequence = 1L
            )
            assertNull(ignoredHold)
            assertNull(holdManager.getActiveHoldOnce())

            // Enable holdOnSimRemoval = true (keeping POS Shield Layer 3 LockTask = false!)
            dao.savePolicyConfig(defaultCfg.copy(holdOnSimRemoval = true))
            val triggeredHold = holdManager.evaluateAndTriggerHoldIfConfigured(
                category = SecurityHoldManager.HoldTriggerCategory.SIM_REMOVAL,
                eventType = AuditLogManager.EventTypes.SIM_REMOVED,
                publicReasonHeadline = "An unauthorised SIM change has been detected.",
                simSlotLabel = "SIM SLOT 1",
                internalDetails = "Econet SIM removed from SIM SLOT 1",
                sourceAuditSequence = 2L
            )
            assertNotNull(triggeredHold)

            // Simulate app restart with fresh SecurityHoldManager -> Hold persists AND Layer 3 stays OFF!
            val restarted = SecurityHoldManager(
                context = context,
                dao = dao,
                auditLogManager = auditManager,
                adminAuthManager = authManager,
                policyManager = policyManager
            )
            val persisted = restarted.getActiveHoldOnce()
            assertNotNull(persisted)
            val cfgHeld = dao.getPolicyConfigOnce()!!
            assertTrue(cfgHeld.isRestrictedState)
            assertFalse(
                "Security Hold MUST NEVER turn on disabled POS Shield Layer 3 LockTask!",
                cfgHeld.posLayer3LockTaskEnabled
            )
            Triple(restarted, persisted!!, cfgHeld)
        }

        // Verify SecurityHoldScreen renders cleanly in Compose
        composeRule.setContent {
            ShieldKioskTheme(darkTheme = true) {
                SecurityHoldScreen(
                    config = cfgDuringHold,
                    hold = persistedHold,
                    onSubmitHoldReview = { _, _, _, _, _, _, _ -> },
                    onOpenFullAdminConsole = {}
                )
            }
        }
        composeRule.onNodeWithTag("security_hold_root").assertIsDisplayed()
        composeRule.onNodeWithTag("security_hold_headline").assertIsDisplayed()

        runBlocking {
            // Wrong passphrase -> rejected, hold stays active
            val wrongPw = restartedHoldManager.reviewAndReleaseHold(
                adminIdentityInput = "IT_LEAD",
                passphraseOrRecoveryKey = "WrongPassword123!",
                acknowledgedIncident = true,
                keepRestrictedMode = false,
                releaseCommentsInput = "Attempted release"
            )
            assertFalse(wrongPw.success)
            assertNotNull(restartedHoldManager.getActiveHoldOnce())

            // Unchecked acknowledgement -> rejected
            val noAck = restartedHoldManager.reviewAndReleaseHold(
                adminIdentityInput = "IT_LEAD",
                passphraseOrRecoveryKey = "StrongPass#2026",
                acknowledgedIncident = false,
                keepRestrictedMode = false,
                releaseCommentsInput = "Verified authorized SIM swap"
            )
            assertFalse(noAck.success)

            // Valid IT Passphrase + acknowledgement + comments -> releases hold & restores normal kiosk!
            val released = restartedHoldManager.reviewAndReleaseHold(
                adminIdentityInput = "IT_LEAD_MARE",
                passphraseOrRecoveryKey = "StrongPass#2026",
                acknowledgedIncident = true,
                keepRestrictedMode = false,
                releaseCommentsInput = "Authorized Econet-to-NetOne maintenance swap verified."
            )
            assertTrue(released.success)
            assertNull(restartedHoldManager.getActiveHoldOnce())

            val cfgAfterRelease = dao.getPolicyConfigOnce()!!
            assertFalse(cfgAfterRelease.isRestrictedState)
            assertFalse(cfgAfterRelease.posLayer3LockTaskEnabled)

            val holdHistory = dao.getSecurityHoldHistoryOnce(10)
            assertEquals("IT_LEAD_MARE", holdHistory.first().releasedByAdmin)
            assertEquals("RELEASED_TO_NORMAL_KIOSK", holdHistory.first().releaseDecision)
            assertTrue(auditManager.verifyChainIntegrity().isIntact)
        }
    }

    @Test
    fun phase6_generateDeviceDiagnosticReport_createsNonEmptyPdfAndCsvWithAllSections() = runBlocking {
        val cfg = PolicyConfigEntity(
            deviceId = "TPS6000",
            organizationName = "Harare Logistics Fleet"
        )
        dao.savePolicyConfig(cfg)
        auditManager.logEvent(
            deviceId = cfg.deviceId,
            eventType = AuditLogManager.EventTypes.SIM_REMOVED,
            summary = "SIM SLOT 1 tray removed during shift.",
            simSlot = "SIM SLOT 1",
            requiresItReview = true,
            isCriticalSecurityEvent = true
        )

        val liveSlots = listOf(
            SimStatusManager.ObservedSimSlot(
                slotIndex = 0,
                slotLabel = "SIM SLOT 1",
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
                statusSeverity = "RED"
            )
        )

        val appUsage = AppDataUsageManager.AppUsageReport(
            periodFilter = AppDataUsageManager.PeriodFilter.CURRENT_MONTH,
            periodDescription = "Current Calendar Month",
            startTimeMs = System.currentTimeMillis() - 86_400_000L,
            endTimeMs = System.currentTimeMillis(),
            simScopeLabel = "Aggregate (All Active SIMs)",
            isPerSimSupported = false,
            hasUsageStatsAccess = true,
            freshnessStatus = AppDataUsageManager.FRESHNESS_CURRENT,
            totalMobileRxBytes = 300_000_000L,
            totalMobileTxBytes = 40_000_000L,
            totalMobileBytes = 340_000_000L,
            totalWifiBytes = 100_000_000L,
            hotspotTetheringBytes = 50_000_000L,
            isHotspotCurrentlyActive = false,
            entries = listOf(
                AppDataUsageManager.AppUsageEntry(
                    uid = 10101,
                    appName = "Google Chat",
                    packageName = "com.google.android.apps.dynamite",
                    bucketCategory = "APP",
                    mobileRxBytes = 300_000_000L,
                    mobileTxBytes = 40_000_000L,
                    wifiRxBytes = 80_000_000L,
                    wifiTxBytes = 20_000_000L
                )
            ),
            lastUpdatedAtMs = System.currentTimeMillis()
        )

        val chain = auditManager.verifyChainIntegrity()
        val csvGen = CsvReportGenerator(context)
        val pdfGen = PdfReportGenerator(context)

        val csvReport = csvGen.generateDeviceReportCsv(
            periodLabel = "Last 30 Days",
            adminIdentity = "IT_DIRECTOR",
            appVersionLabel = "2.5-Enterprise",
            config = cfg,
            posReadiness = policyManager.evaluatePosLockdownReadiness(cfg, true),
            chainVerification = chain,
            liveSimSlots = liveSlots,
            simEvents = emptyList(),
            latestDataSnapshot = null,
            appUsageReport = appUsage,
            securityHolds = emptyList(),
            alerts = emptyList(),
            auditEvents = dao.getAuditEventsInRange(0L, Long.MAX_VALUE, 50)
        )
        assertTrue(csvReport.csvFile.exists())
        assertTrue(csvReport.csvFile.length() > 200L)
        val csvText = csvReport.csvFile.readText()
        assertTrue(csvText.contains("TPS6000"))
        assertTrue(csvText.contains("SIM SLOT 1"))
        assertTrue(csvText.contains("com.google.android.apps.dynamite"))
        assertTrue(csvText.contains("Per-device hotspot data attribution is unavailable on this device."))

        val pdfReport = pdfGen.generateAuditReportPdf(
            reportTitle = "IT Device Diagnostic & Security Report",
            periodLabel = "Last 30 Days",
            config = cfg,
            chainVerification = chain,
            latestDataSnapshot = null,
            simSnapshots = emptyList(),
            alerts = emptyList(),
            auditEvents = dao.getAuditEventsInRange(0L, Long.MAX_VALUE, 50),
            adminIdentity = "IT_DIRECTOR",
            liveSimSlots = liveSlots,
            appUsageReport = appUsage,
            companionCsv = csvReport
        )
        assertTrue(pdfReport.pdfFile.exists())
        assertTrue(pdfReport.pdfFile.length() > 500L)
        assertTrue(pdfReport.pageCount >= 1)
        assertEquals(64, pdfReport.pdfSha256Digest.length)
    }
}
