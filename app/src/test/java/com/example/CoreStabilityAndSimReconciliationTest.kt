package com.example

import android.content.Context
import android.telephony.TelephonyManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audit.AuditLogManager
import com.example.data.KioskDatabase
import com.example.data.PolicyConfigEntity
import com.example.policy.KioskPolicyManager
import com.example.security.AdminAuthenticationManager
import com.example.security.SecurityHoldManager
import com.example.telemetry.SimStatusManager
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CoreStabilityAndSimReconciliationTest {

    private lateinit var context: Context
    private lateinit var database: KioskDatabase
    private lateinit var policyManager: KioskPolicyManager
    private lateinit var authManager: AdminAuthenticationManager
    private lateinit var auditManager: AuditLogManager
    private lateinit var holdManager: SecurityHoldManager
    private lateinit var simManager: SimStatusManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, KioskDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        policyManager = KioskPolicyManager(context)
        authManager = AdminAuthenticationManager(context)
        auditManager = AuditLogManager(context, database.kioskDao(), freeSpaceProviderBytes = { 500_000_000L })
        holdManager = SecurityHoldManager(
            context = context,
            dao = database.kioskDao(),
            auditLogManager = auditManager,
            adminAuthManager = authManager,
            policyManager = policyManager
        )
        simManager = SimStatusManager(
            context = context,
            dao = database.kioskDao(),
            auditLogManager = auditManager,
            securityHoldManager = holdManager
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun testLauncherFiveStatusesEvaluation() {
        // 1. Layer 1 disabled
        val configDisabled = PolicyConfigEntity(posLayer1DefaultHomeEnabled = false)
        val readinessDisabled = policyManager.evaluatePosLockdownReadiness(configDisabled, false)
        assertEquals(KioskPolicyManager.LauncherStatus.DISABLED, readinessDisabled.launcherStatus)

        // 2. Layer 1 enabled: resolves to valid active or pending launcher state
        val configEnabled = PolicyConfigEntity(posLayer1DefaultHomeEnabled = true)
        val readinessNotDefault = policyManager.evaluatePosLockdownReadiness(configEnabled, false)
        assertTrue(
            readinessNotDefault.launcherStatus == KioskPolicyManager.LauncherStatus.ENABLED_AND_ACTIVE ||
                readinessNotDefault.launcherStatus == KioskPolicyManager.LauncherStatus.WAITING_FOR_CONFIRMATION ||
                readinessNotDefault.launcherStatus == KioskPolicyManager.LauncherStatus.ENABLED_BUT_NOT_DEFAULT ||
                readinessNotDefault.launcherStatus == KioskPolicyManager.LauncherStatus.MANAGEMENT_PRIVILEGES_MISSING
        )
    }

    @Test
    fun testTermsAndConditionsFastCachePreventsStartupLoop() {
        val locator = KioskServiceLocator.getInstance(context)
        // Initially no cached version
        val initialCached = locator.getCachedAcceptedTermsVersion()

        // Employee accepts notice version 1
        val nowMs = System.currentTimeMillis()
        locator.setCachedAcceptedTerms(1, nowMs)

        assertEquals(1, locator.getCachedAcceptedTermsVersion())
        assertEquals(nowMs, locator.getCachedAcceptedTermsTimestamp())

        // Simulate startup evaluation
        val policyConfig = PolicyConfigEntity(requiredNoticeVersion = 1)
        val hasAcceptedImmediately = locator.getCachedAcceptedTermsVersion() >= policyConfig.requiredNoticeVersion
        assertTrue("Terms must be immediately satisfied from fast cache on startup without waiting for Room IO", hasAcceptedImmediately)

        // If IT increments requiredNoticeVersion to 2, fast cache correctly detects requirement
        val policyConfigV2 = PolicyConfigEntity(requiredNoticeVersion = 2)
        val hasAcceptedV2 = locator.getCachedAcceptedTermsVersion() >= policyConfigV2.requiredNoticeVersion
        assertFalse("New notice version must require re-acknowledgment", hasAcceptedV2)
    }

    @Test
    fun testShutdownSnapshotAndNormalRebootReconciliation() = runBlocking {
        val deviceId = "TEST-DEVICE-01"

        // Baseline: Phone has Econet SIM in slot 0
        val baselineSlot = SimStatusManager.ObservedSimSlot(
            slotIndex = 0,
            slotLabel = "SIM SLOT 1",
            simStateCode = TelephonyManager.SIM_STATE_READY,
            simStateLabel = "READY",
            isSimPresent = true,
            carrierName = "Econet Wireless",
            subscriptionIdLabel = "Sub#1",
            phoneNumberLabel = "+263771234567",
            simIdentifierLabel = "892630123456789"
        )
        simManager.liveSlotObserver = { listOf(baselineSlot) }
        simManager.inspectSimAndDetectChanges(deviceId, SimStatusManager.METHOD_BOOT_RECONCILIATION)

        // Verify initial baseline logged
        var events = database.kioskDao().getAllAuditEventsAscending()
        assertTrue(events.any { it.eventType == "SIM_BASELINE_OBSERVED" })

        // Device powers down: SystemEventBroadcastReceiver records shutdown
        simManager.recordDeviceShutdown(deviceId)
        assertTrue("Shutdown flag must be active", simManager.isDeviceShuttingDown())

        // During power-down, radio broadcasts absent: should be IGNORED by inspectSimAndDetectChanges
        val absentRadioSlot = SimStatusManager.ObservedSimSlot(
            slotIndex = 0,
            slotLabel = "SIM SLOT 1",
            simStateCode = TelephonyManager.SIM_STATE_ABSENT,
            simStateLabel = "ABSENT",
            isSimPresent = false,
            carrierName = "No SIM Card",
            subscriptionIdLabel = "None",
            phoneNumberLabel = "None",
            simIdentifierLabel = "None"
        )
        simManager.liveSlotObserver = { listOf(absentRadioSlot) }
        simManager.inspectSimAndDetectChanges(deviceId, SimStatusManager.METHOD_SIM_STATE_BROADCAST)

        // Confirm NO false SIM removal was logged during shutdown radio teardown!
        val falseRemovals = database.kioskDao().getAllAuditEventsAscending()
            .filter { it.eventType == AuditLogManager.EventTypes.SIM_REMOVED }
        assertEquals("Teardown broadcast during shutdown must not generate false SIM removal", 0, falseRemovals.size)

        // Device finishes reboot (BOOT_RECONCILIATION) with the SAME Econet SIM present
        simManager.liveSlotObserver = { listOf(baselineSlot) }
        val rebootSlots = simManager.inspectSimAndDetectChanges(deviceId, SimStatusManager.METHOD_BOOT_RECONCILIATION)

        assertFalse("Shutdown flag must be cleared after boot reconciliation", simManager.isDeviceShuttingDown())
        assertEquals(1, rebootSlots.size)
        assertTrue(rebootSlots[0].isSimPresent)

        // Verify it was classified as NORMAL DEVICE RESTART – SIM IDENTITY UNCHANGED
        events = database.kioskDao().getAllAuditEventsAscending()
        val restartEvent = events.find { it.eventType == AuditLogManager.EventTypes.NORMAL_DEVICE_RESTART_SIM_UNCHANGED }
        assertNotNull("Reboot with same SIM must be classified as NORMAL_DEVICE_RESTART_SIM_UNCHANGED", restartEvent)
        assertTrue(restartEvent!!.summary.contains("confirmed intact following device reboot"))

        // Ensure NO security hold was placed on normal reboot!
        val activeHold = holdManager.getActiveHoldOnce()
        assertEquals("Normal device reboot must NEVER trigger a security hold", null, activeHold)
    }

    @Test
    fun testRebootWithMissingSimClassifiedAsUnknownOffline() = runBlocking {
        val deviceId = "TEST-DEVICE-02"

        // Baseline: Phone has NetOne SIM in slot 0
        val baselineSlot = SimStatusManager.ObservedSimSlot(
            slotIndex = 0,
            slotLabel = "SIM SLOT 1",
            simStateCode = TelephonyManager.SIM_STATE_READY,
            simStateLabel = "READY",
            isSimPresent = true,
            carrierName = "NetOne Zimbabwe",
            subscriptionIdLabel = "Sub#2",
            phoneNumberLabel = "+263712345678",
            simIdentifierLabel = "892630234567890"
        )
        simManager.liveSlotObserver = { listOf(baselineSlot) }
        simManager.inspectSimAndDetectChanges(deviceId, SimStatusManager.METHOD_BOOT_RECONCILIATION)

        // Device shuts down
        simManager.recordDeviceShutdown(deviceId)

        // Device boots up, but SIM tray was removed while device was powered off
        val emptySlot = SimStatusManager.ObservedSimSlot(
            slotIndex = 0,
            slotLabel = "SIM SLOT 1",
            simStateCode = TelephonyManager.SIM_STATE_ABSENT,
            simStateLabel = "ABSENT",
            isSimPresent = false,
            carrierName = "No SIM Card",
            subscriptionIdLabel = "None",
            phoneNumberLabel = "None",
            simIdentifierLabel = "None"
        )
        simManager.liveSlotObserver = { listOf(emptySlot) }
        simManager.inspectSimAndDetectChanges(deviceId, SimStatusManager.METHOD_BOOT_RECONCILIATION)

        val events = database.kioskDao().getAllAuditEventsAscending()
        val offlineEvent = events.find { it.eventType == AuditLogManager.EventTypes.SIM_STATE_UNKNOWN_OFFLINE }
        assertNotNull("SIM absent on boot must be classified as SIM_STATE_UNKNOWN_OFFLINE", offlineEvent)
        assertTrue(offlineEvent!!.summary.contains("SIM STATE UNKNOWN – DEVICE WAS OFFLINE"))
    }

    @Test
    fun testLiveSimRemovalWhileDevicePoweredOn() = runBlocking {
        val deviceId = "TEST-DEVICE-03"

        // Baseline: Telecel SIM in slot 0
        val baselineSlot = SimStatusManager.ObservedSimSlot(
            slotIndex = 0,
            slotLabel = "SIM SLOT 1",
            simStateCode = TelephonyManager.SIM_STATE_READY,
            simStateLabel = "READY",
            isSimPresent = true,
            carrierName = "Telecel Zimbabwe",
            subscriptionIdLabel = "Sub#3",
            phoneNumberLabel = "+263731234567",
            simIdentifierLabel = "892630345678901"
        )
        simManager.liveSlotObserver = { listOf(baselineSlot) }
        simManager.inspectSimAndDetectChanges(deviceId, SimStatusManager.METHOD_BOOT_RECONCILIATION)

        // Tray pulled out WHILE RUNNING (no shutdown broadcast)
        val emptySlot = SimStatusManager.ObservedSimSlot(
            slotIndex = 0,
            slotLabel = "SIM SLOT 1",
            simStateCode = TelephonyManager.SIM_STATE_ABSENT,
            simStateLabel = "ABSENT",
            isSimPresent = false,
            carrierName = "No SIM Card",
            subscriptionIdLabel = "None",
            phoneNumberLabel = "None",
            simIdentifierLabel = "None"
        )
        simManager.liveSlotObserver = { listOf(emptySlot) }
        simManager.inspectSimAndDetectChanges(deviceId, SimStatusManager.METHOD_SIM_STATE_BROADCAST)

        val events = database.kioskDao().getAllAuditEventsAscending()
        val removalEvent = events.find { it.eventType == AuditLogManager.EventTypes.SIM_REMOVED }
        assertNotNull("Live removal must be classified as SIM_REMOVED", removalEvent)
        assertTrue(removalEvent!!.summary.contains("CONFIRMED SIM REMOVAL – DEVICE POWERED ON"))
    }
}
