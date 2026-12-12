package com.example

import android.content.Context
import android.telephony.TelephonyManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audit.AuditLogManager
import com.example.data.KioskDatabase
import com.example.data.PolicyConfigEntity
import com.example.data.TermsAcknowledgementEntity
import com.example.media.KioskMediaManager
import com.example.policy.KioskPolicyManager
import com.example.reporting.PdfReportGenerator
import com.example.security.AdminAuthenticationManager
import com.example.security.CrashRecoveryManager
import com.example.telemetry.CommunicationAuditManager
import com.example.telemetry.DataUsageManager
import com.example.telemetry.SimStatusManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * WHAT THIS TEST FILE DOES (EXPLAINED FOR A BEGINNER):
 * Runs fast, automated security and logic checks on the computer (using Robolectric) so we can
 * prove that our passwords, SHA-256 tamper-evident audit chain, 2 GB mobile data cap, SIM card
 * alerts, International Call blocker, Crash-Loop safety breaker, and Device Retirement all work
 * properly before installing onto real company phones!
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    private lateinit var context: Context
    private lateinit var database: KioskDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, KioskDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `app name matches ShieldKiosk`() {
        assertEquals("ShieldKiosk", context.getString(R.string.app_name))
    }

    @Test
    fun `enrollment, passphrase auth, lockout, and recovery key rotation work without hardcoded secrets`() {
        val auth = AdminAuthenticationManager(context)
        val enrollResult = auth.enrollInitialAdmin("StrongPass!2026")
        assertTrue(enrollResult.success)
        val recoveryKey = enrollResult.generatedRecoveryKey
        assertNotNull(recoveryKey)
        assertTrue(auth.isAdminEnrolled())

        assertEquals(
            AdminAuthenticationManager.AuthAttemptResult.Authenticated,
            auth.verifyAdminPassphrase("StrongPass!2026")
        )

        // 3 consecutive wrong guesses trigger cooldown lockout
        assertTrue(auth.verifyAdminPassphrase("wrong1") is AdminAuthenticationManager.AuthAttemptResult.InvalidCredentials)
        assertTrue(auth.verifyAdminPassphrase("wrong2") is AdminAuthenticationManager.AuthAttemptResult.InvalidCredentials)
        val thirdFailure = auth.verifyAdminPassphrase("wrong3")
        assertTrue(thirdFailure is AdminAuthenticationManager.AuthAttemptResult.LockedOut)

        // Valid recovery key resets passphrase, clears lockout, and rotates recovery key
        val resetResult = auth.resetPassphraseWithRecoveryKey(recoveryKey!!, "NewAdminPass#99")
        assertTrue(resetResult.success)
        assertEquals(
            AdminAuthenticationManager.AuthAttemptResult.Authenticated,
            auth.verifyAdminPassphrase("NewAdminPass#99")
        )
        // Old recovery key must no longer work after rotation
        assertFalse(auth.resetPassphraseWithRecoveryKey(recoveryKey, "AnotherPass#11").success)
    }

    @Test
    fun `admin passphrase change verifies current password, enforces strength, and rotates encrypted key`() {
        val auth = AdminAuthenticationManager(context)
        assertTrue(auth.enrollInitialAdmin("InitialPass#2026").success)

        // Wrong current password must be rejected
        assertFalse(
            auth.changeAdminPassphrase("WrongCurrent#1", "UpdatedPass$2027", "UpdatedPass$2027").success
        )

        // Weak new password (missing digit/symbol or too short) must be rejected
        assertFalse(
            auth.changeAdminPassphrase("InitialPass#2026", "onlyletters", "onlyletters").success
        )

        // Reusing identical password must be rejected
        assertFalse(
            auth.changeAdminPassphrase("InitialPass#2026", "InitialPass#2026", "InitialPass#2026").success
        )

        // Valid rotation succeeds and invalidates old password
        val rotated = auth.changeAdminPassphrase(
            currentPassphrase = "InitialPass#2026",
            newPassphrase = "RotatedVault#2027",
            confirmNewPassphrase = "RotatedVault#2027"
        )
        assertTrue(rotated.success)
        assertTrue(
            auth.verifyAdminPassphrase("InitialPass#2026") is AdminAuthenticationManager.AuthAttemptResult.InvalidCredentials
        )
        assertEquals(
            AdminAuthenticationManager.AuthAttemptResult.Authenticated,
            auth.verifyAdminPassphrase("RotatedVault#2027")
        )
    }

    @Test
    fun `append-only audit log verifies SHA-256 chain with actor metadata and detects SQL tampering`() = runBlocking {
        val dao = database.kioskDao()
        val audit = AuditLogManager(context, dao, freeSpaceProviderBytes = { 500_000_000L })

        audit.logEvent(
            deviceId = "TPS1248",
            eventType = "DEVICE_ENROLLED",
            summary = "Enrolled device TPS1248",
            adminIdentity = "IT_LEAD",
            eventResult = "SUCCESS"
        )
        audit.logEvent(
            deviceId = "TPS1248",
            eventType = AuditLogManager.EventTypes.THEME_CHANGED,
            summary = "Set theme DARK",
            adminIdentity = "IT_LEAD",
            eventResult = "SUCCESS"
        )
        audit.logEvent(
            deviceId = "TPS1248",
            eventType = AuditLogManager.EventTypes.SECURITY_POLICY_UPDATED,
            summary = "Disabled Bluetooth",
            adminIdentity = "IT_LEAD",
            eventResult = "SUCCESS"
        )

        val intactCheck = audit.verifyChainIntegrity()
        assertTrue(intactCheck.isIntact)
        assertEquals(3, intactCheck.totalRecordsChecked)

        // Simulate an attacker directly altering row #2 in SQLite behind the app's back
        database.openHelper.writableDatabase.execSQL(
            "UPDATE audit_events SET summary = 'Forged entry' WHERE sequenceNumber = 2"
        )

        val tamperedCheck = audit.verifyChainIntegrity()
        assertFalse(tamperedCheck.isIntact)
        assertEquals(2L, tamperedCheck.firstBrokenSequenceNumber)
    }

    @Test
    fun `storage exhaustion pauses non-critical telemetry while preserving critical events`() = runBlocking {
        val dao = database.kioskDao()
        val lowStorageAudit = AuditLogManager(context, dao, freeSpaceProviderBytes = { 5_000_000L })

        val routineSeq = lowStorageAudit.logEvent(
            deviceId = "TPS1248",
            eventType = "ROUTINE_HEARTBEAT",
            summary = "Non-essential sample",
            isCriticalSecurityEvent = false
        )
        assertEquals(-1L, routineSeq)

        val criticalSeq = lowStorageAudit.logEvent(
            deviceId = "TPS1248",
            eventType = "SIM_REMOVED",
            summary = "Critical SIM tray removal",
            isCriticalSecurityEvent = true
        )
        assertEquals(1L, criticalSeq)
    }

    @Test
    fun `mobile data counter prevents double counting across reboots and triggers 2GB decimal alert`() = runBlocking {
        val dao = database.kioskDao()
        val audit = AuditLogManager(context, dao, freeSpaceProviderBytes = { 500_000_000L })

        var simulatedBytes = 100_000_000L
        var simulatedBoot = "BOOT_1"
        val dataMgr = DataUsageManager(
            context = context,
            dao = dao,
            auditLogManager = audit,
            rawMobileBytesReader = { simulatedBytes },
            bootSessionReader = { simulatedBoot }
        )
        val config = PolicyConfigEntity(
            deviceId = "TPS1248",
            monthlyDataThresholdBytes = 2_000_000_000L,
            warningPercent = 80
        )

        val eval1 = dataMgr.sampleAndEvaluateUsage(config, "SIM 1", "Example Carrier", false)
        assertEquals(0L, eval1.monthlyBytesUsed)

        simulatedBytes = 1_800_000_000L
        val eval2 = dataMgr.sampleAndEvaluateUsage(config, "SIM 1", "Example Carrier", false)
        assertEquals(1_700_000_000L, eval2.monthlyBytesUsed)
        assertEquals(DataUsageManager.ThresholdStatus.WARNING_THRESHOLD_REACHED, eval2.status)

        simulatedBoot = "BOOT_2"
        simulatedBytes = 400_000_000L
        val eval3 = dataMgr.sampleAndEvaluateUsage(config, "SIM 1", "Example Carrier", false)
        assertEquals(2_100_000_000L, eval3.monthlyBytesUsed)
        assertEquals(DataUsageManager.ThresholdStatus.USAGE_EXCEEDED_THRESHOLD, eval3.status)

        val activeAlert = dao.getActiveAlertByType("USAGE_EXCEEDED_THRESHOLD")
        assertNotNull(activeAlert)
        audit.resolveAlertAsAdmin(activeAlert!!, "TPS1248", "Approved field update download", "IT_LEAD")

        val allAlerts = dao.getAllSecurityAlertsOnce()
        val resolved = allAlerts.first { it.id == activeAlert.id }
        assertTrue(resolved.isResolvedByAdmin)
        assertNotNull(resolved.resolutionAuditSequence)
    }

    @Test
    fun `SIM removal and replacement preserve cached history and label unavailable fields honestly`() = runBlocking {
        val dao = database.kioskDao()
        val audit = AuditLogManager(context, dao, freeSpaceProviderBytes = { 500_000_000L })

        var currentObserved = listOf(
            SimStatusManager.ObservedSimSlot(
                slotIndex = 0,
                slotLabel = "SIM 1",
                simStateCode = TelephonyManager.SIM_STATE_READY,
                simStateLabel = "READY",
                isSimPresent = true,
                carrierName = "Corporate Telecom",
                subscriptionIdLabel = "Sub#101",
                phoneNumberLabel = "Unavailable (Restricted by Carrier/OS)",
                simIdentifierLabel = "Unavailable (Restricted on Android 10+)"
            )
        )
        val simMgr = SimStatusManager(context, dao, audit) { currentObserved }

        simMgr.inspectSimAndDetectChanges("TPS1248")
        assertEquals(0, dao.getAllSecurityAlertsOnce().size)

        currentObserved = listOf(
            currentObserved[0].copy(
                simStateCode = TelephonyManager.SIM_STATE_ABSENT,
                simStateLabel = "ABSENT",
                isSimPresent = false,
                carrierName = "No SIM Card",
                subscriptionIdLabel = "Unavailable"
            )
        )
        simMgr.inspectSimAndDetectChanges("TPS1248")
        val removalAlert = dao.getActiveAlertByType("SIM_REMOVED")
        assertNotNull(removalAlert)
        assertTrue(removalAlert!!.details.contains("Corporate Telecom"))

        currentObserved = listOf(
            SimStatusManager.ObservedSimSlot(
                slotIndex = 0,
                slotLabel = "SIM 1",
                simStateCode = TelephonyManager.SIM_STATE_READY,
                simStateLabel = "READY",
                isSimPresent = true,
                carrierName = "Other Carrier",
                subscriptionIdLabel = "Sub#202",
                phoneNumberLabel = "Unavailable",
                simIdentifierLabel = "Unavailable"
            )
        )
        simMgr.inspectSimAndDetectChanges("TPS1248")
        val replaceAlert = dao.getActiveAlertByType("SIM_REPLACED")
        assertNotNull(replaceAlert)
    }

    @Test
    fun `international call guard blocks unauthorized foreign numbers, logs metadata, and allows domestic or emergency`() = runBlocking {
        val dao = database.kioskDao()
        val audit = AuditLogManager(context, dao, freeSpaceProviderBytes = { 500_000_000L })
        val commMgr = CommunicationAuditManager(
            context = context,
            dao = dao,
            auditLogManager = audit,
            ioScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )
        val config = PolicyConfigEntity(
            deviceId = "TPS1248",
            allowPhoneCalls = true,
            allowInternationalCalls = false,
            homeCountryDialCode = "+1"
        )

        // 1. Foreign UK number (+44) must be classified INTERNATIONAL and blocked!
        val intlOutcome = commMgr.executeOutboundCall(
            rawDestination = "+44 20 7946 0958",
            config = config,
            simSlotLabel = "SIM 1",
            associatedLineLabel = "Unavailable",
            carrierName = "Corporate Wireless"
        )
        assertFalse(intlOutcome.allowedToLaunch)
        assertEquals(CommunicationAuditManager.NumberClassification.INTERNATIONAL, intlOutcome.classification)
        assertNotNull(dao.getActiveAlertByType("INTERNATIONAL_CALL_ATTEMPT"))

        // 2. Domestic US number (+1 or local 10-digit) must be ALLOWED and logged
        val domOutcome = commMgr.executeOutboundCall(
            rawDestination = "555-867-5309",
            config = config,
            simSlotLabel = "SIM 1",
            associatedLineLabel = "Unavailable",
            carrierName = "Corporate Wireless"
        )
        assertTrue(domOutcome.allowedToLaunch)
        assertEquals(CommunicationAuditManager.NumberClassification.DOMESTIC, domOutcome.classification)

        // 3. Emergency 911 is ALWAYS permitted even under restricted state
        val emergOutcome = commMgr.executeOutboundCall(
            rawDestination = "911",
            config = config.copy(isRestrictedState = true, allowPhoneCalls = false),
            simSlotLabel = "SIM 1",
            associatedLineLabel = "Unavailable",
            carrierName = "Corporate Wireless"
        )
        assertTrue(emergOutcome.allowedToLaunch)
        assertEquals(CommunicationAuditManager.NumberClassification.EMERGENCY, emergOutcome.classification)

        val storedLogs = dao.getRecentCommunicationLogsOnce(20)
        assertEquals(3, storedLogs.size)
        assertEquals("BLOCKED_INTERNATIONAL", storedLogs.last().policyOutcome)
    }

    @Test
    fun `crash recovery circuit breaker trips at 3 crashes within 60 seconds and resets cleanly`() {
        val guard = CrashRecoveryManager(context)
        guard.resetCrashLoopCircuitBreaker()
        val baseMs = 1_760_000_000_000L

        guard.recordUncaughtCrash(IllegalStateException("Crash 1"), baseMs)
        assertFalse(guard.isCrashLoopDetected(baseMs + 1_000L))

        guard.recordUncaughtCrash(IllegalStateException("Crash 2"), baseMs + 5_000L)
        assertFalse(guard.isCrashLoopDetected(baseMs + 6_000L))

        guard.recordUncaughtCrash(IllegalStateException("Crash 3"), baseMs + 12_000L)
        assertTrue(guard.isCrashLoopDetected(baseMs + 15_000L))

        // After 61 seconds outside the window, breaker auto-clears
        assertFalse(guard.isCrashLoopDetected(baseMs + 80_000L))

        // Explicit admin reset clears immediately
        guard.recordUncaughtCrash(RuntimeException("Burst 1"), baseMs + 100_000L)
        guard.recordUncaughtCrash(RuntimeException("Burst 2"), baseMs + 101_000L)
        guard.recordUncaughtCrash(RuntimeException("Burst 3"), baseMs + 102_000L)
        assertTrue(guard.isCrashLoopDetected(baseMs + 103_000L))
        guard.resetCrashLoopCircuitBreaker()
        assertFalse(guard.isCrashLoopDetected(baseMs + 103_500L))
    }

    @Test
    fun `unapproved app launch is blocked by policy and PDF report generates offline file`() = runBlocking {
        val dao = database.kioskDao()
        val audit = AuditLogManager(context, dao, freeSpaceProviderBytes = { 500_000_000L })
        val policyManager = KioskPolicyManager(context)
        val config = PolicyConfigEntity(
            deviceId = "TPS1248",
            approvedPackagesCsv = "com.android.dialer"
        )
        dao.savePolicyConfig(config)
        dao.insertTermsAcknowledgement(
            TermsAcknowledgementEntity(
                noticeVersion = 1,
                deviceId = "TPS1248",
                acknowledgedAtMs = System.currentTimeMillis(),
                utcOffsetMinutes = 0,
                acknowledgedStatement = "Accepted"
            )
        )
        assertNotNull(dao.getLatestTermsAcknowledgementOnce())

        val blockedResult = policyManager.launchApprovedPackage("com.unauthorized.game", config)
        assertTrue(blockedResult.isFailure)

        audit.logEvent("TPS1248", AuditLogManager.EventTypes.APPLICATION_LAUNCH_FAILED, "Blocked com.unauthorized.game")
        val chain = audit.verifyChainIntegrity()
        val events = dao.getAllAuditEventsAscending()

        val pdfGen = PdfReportGenerator(context)
        val report = pdfGen.generateAuditReportPdf(
            reportTitle = "Unit Test Audit Report",
            periodLabel = "Last 30 Days",
            config = config,
            chainVerification = chain,
            latestDataSnapshot = null,
            simSnapshots = emptyList(),
            alerts = emptyList(),
            auditEvents = events
        )
        assertTrue(report.pdfFile.exists())
        assertTrue(report.pdfFile.length() > 0L)
        assertEquals(64, report.pdfSha256Digest.length)
    }

    @Test
    fun `theme modes, mobile data policy, maintenance exit, and permanent device retirement persist accurately`() = runBlocking {
        val dao = database.kioskDao()
        val policyManager = KioskPolicyManager(context)
        val mediaManager = KioskMediaManager(context)

        // 1. Defaults: DARK theme, Kiosk Lock ON, Shade OFF, International Calls OFF
        val defaultPolicy = PolicyConfigEntity()
        assertEquals(PolicyConfigEntity.THEME_DARK, defaultPolicy.themeMode)
        assertTrue(defaultPolicy.useDarkTheme)
        assertTrue(defaultPolicy.isKioskLockActive)
        assertFalse(defaultPolicy.allowNotificationShade)
        assertFalse(defaultPolicy.allowInternationalCalls)

        dao.savePolicyConfig(defaultPolicy)
        policyManager.applyEnterprisePolicies(defaultPolicy)
        assertTrue(policyManager.isHomeLauncherAliasEnabled())

        // 2. Persist SYSTEM theme + POLICY_RESTRICTED Mobile Data without losing Kiosk Lock
        dao.savePolicyConfig(
            defaultPolicy.copy(
                themeMode = PolicyConfigEntity.THEME_SYSTEM,
                mobileDataPolicyMode = PolicyConfigEntity.MOBILE_DATA_POLICY_RESTRICTED
            )
        )
        val savedPolicy = dao.getPolicyConfigOnce()!!
        assertEquals(PolicyConfigEntity.THEME_SYSTEM, savedPolicy.themeMode)
        assertEquals(PolicyConfigEntity.MOBILE_DATA_POLICY_RESTRICTED, savedPolicy.mobileDataPolicyMode)
        assertTrue(savedPolicy.isKioskLockActive)

        // 3. Temporary Maintenance Mode pauses Home launcher alias cleanly
        policyManager.enterTemporaryMaintenanceMode(activity = null, config = savedPolicy.copy(isMaintenanceMode = true))
        assertFalse(policyManager.isHomeLauncherAliasEnabled())

        // 4. Reactivating Kiosk Mode restores persistent Home launcher alias
        policyManager.reactivatePosKioskMode(activity = null, config = defaultPolicy)
        assertTrue(policyManager.isHomeLauncherAliasEnabled())

        // 5. Permanent Device Retirement clears workspace media and disables Home launcher alias
        val (dummyDoc, _) = mediaManager.createDocumentCaptureTarget()
        dummyDoc.writeText("sample_doc_bytes")
        assertTrue(mediaManager.listCapturedDocuments().isNotEmpty())

        policyManager.retireDevicePermanently(activity = null, mediaManager = mediaManager)
        assertFalse(policyManager.isHomeLauncherAliasEnabled())
        assertTrue(mediaManager.listCapturedDocuments().isEmpty())
    }
}
