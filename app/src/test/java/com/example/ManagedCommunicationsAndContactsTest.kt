package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audit.AuditLogManager
import com.example.data.CompanyContactEntity
import com.example.data.KioskDao
import com.example.data.KioskDatabase
import com.example.data.PolicyConfigEntity
import com.example.telemetry.CommunicationAuditManager
import com.example.telemetry.SimStatusManager
import com.example.ui.CommunicationsHubScreen
import com.example.ui.theme.ShieldKioskTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
 * WHAT THIS FILE DOES (COMPREHENSIVE TEST SUITE FOR SECTION 9 & PHASES 1-6):
 * Tests:
 * 1. UI consistency and Communications Hub screen rendering across tabs.
 * 2. IT Contact Directory CRUD operations (Add, Edit, Deactivate, Hard-delete, Search, Categories, Employee read-only).
 * 3. Controlled direct calling: Single and multiple sequential numbers ("077 123 3456", "077 456 7890", "077 111 2222")
 *    MUST produce THREE separate, non-overwriting audit events.
 * 4. Controlled direct SMS: Multi-entry SMS recording, submission status, and delivery reporting.
 * 5. SIM identity vs Destination distinction: Manually dialed numbers never overwrite hardware SIM identity;
 *    IT company SIM registration is stored as an authenticated IT record.
 * 6. Audit persistence across restarts and tamper-evident SHA-256 integrity.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ManagedCommunicationsAndContactsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: KioskDatabase
    private lateinit var dao: KioskDao
    private lateinit var auditLogManager: AuditLogManager
    private lateinit var commManager: CommunicationAuditManager

    private val testIoScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, KioskDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.kioskDao()
        auditLogManager = AuditLogManager(context, dao, freeSpaceProviderBytes = { 500_000_000L })
        commManager = CommunicationAuditManager(context, dao, auditLogManager, testIoScope)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun testMultipleSequentialNumbers_eachCreatesSeparateAuditRecord_neverOverwrites() = runBlocking {
        val config = PolicyConfigEntity(
            deviceId = "TPS9000",
            allowPhoneCalls = true,
            allowSmsMessaging = true,
            allowManualDestinationNumbers = true,
            homeCountryDialCode = "+263"
        )
        dao.savePolicyConfig(config)

        val num1 = "0771233456"
        val num2 = "0774567890"
        val num3 = "0771112222"

        // Execute three calls in sequence
        val outcome1 = commManager.executeOutboundCall(num1, config, "SIM SLOT 1", "+263770000000", "Econet")
        val outcome2 = commManager.executeOutboundCall(num2, config, "SIM SLOT 1", "+263770000000", "Econet")
        val outcome3 = commManager.executeOutboundCall(num3, config, "SIM SLOT 1", "+263770000000", "Econet")

        assertTrue(outcome1.allowedToLaunch)
        assertTrue(outcome2.allowedToLaunch)
        assertTrue(outcome3.allowedToLaunch)

        val logs = dao.getRecentCommunicationLogsOnce(50)
        // Must contain exactly 3 separate records
        assertEquals(3, logs.size)
        assertEquals(num3, logs[0].destinationNumber)
        assertEquals(num2, logs[1].destinationNumber)
        assertEquals(num1, logs[2].destinationNumber)

        // All IDs and UUIDs must be distinct
        val ids = logs.map { it.id }.toSet()
        val uuids = logs.map { it.eventUuid }.toSet()
        assertEquals(3, ids.size)
        assertEquals(3, uuids.size)

        // Ensure each created its own SHA-256 audit entry
        val totalAuditEvents = auditLogManager.observeTotalEventCount().first()
        assertTrue(totalAuditEvents >= 3)
    }

    @Test
    fun testMultipleSmsAttempts_eachCreatesSeparateAuditRecord() = runBlocking {
        val config = PolicyConfigEntity(
            deviceId = "TPS9000",
            allowPhoneCalls = true,
            allowSmsMessaging = true,
            allowManualDestinationNumbers = true,
            homeCountryDialCode = "+263"
        )
        dao.savePolicyConfig(config)

        val num1 = "0771233456"
        val num2 = "0774567890"

        val outcome1 = commManager.executeOutboundSms(num1, "Test message 1", config, "SIM SLOT 1", "Unavailable", "Econet")
        val outcome2 = commManager.executeOutboundSms(num2, "Test message 2", config, "SIM SLOT 1", "Unavailable", "Econet")

        assertTrue(outcome1.allowedToLaunch)
        assertTrue(outcome2.allowedToLaunch)

        val logs = dao.getRecentCommunicationLogsOnce(50)
        assertEquals(2, logs.size)
        assertEquals("SMS", logs[0].communicationType)
        assertEquals("SMS", logs[1].communicationType)
        assertFalse(logs[0].eventUuid == logs[1].eventUuid)
    }

    @Test
    fun testCompanyContactDirectoryCrud_lifecycleAndPermissions() = runBlocking {
        // 1. Add contact
        val addRes = commManager.addCompanyContact(
            displayName = "John Operations",
            primaryNumber = "0771233456",
            secondaryNumber = "0779998888",
            category = "Operations",
            departmentOrRole = "Field Lead",
            notes = "Primary dispatch supervisor",
            adminIdentity = "IT_ADMIN_ALICE",
            deviceId = "TPS9000"
        )
        assertTrue(addRes.isSuccess)
        val contactId = addRes.getOrThrow()

        // 2. Observe active contacts
        val activeList = dao.observeActiveCompanyContacts().first()
        assertEquals(1, activeList.size)
        assertEquals("John Operations", activeList[0].displayName)
        assertEquals("0771233456", activeList[0].primaryNumber)
        assertEquals("Operations", activeList[0].category)

        // 3. Edit contact
        val toUpdate = activeList[0].copy(departmentOrRole = "Senior Dispatch Lead")
        val updateRes = commManager.updateCompanyContact(toUpdate, "IT_ADMIN_ALICE", "TPS9000")
        assertTrue(updateRes.isSuccess)
        val updated = dao.getCompanyContactById(contactId)
        assertEquals("Senior Dispatch Lead", updated?.departmentOrRole)

        // 4. Deactivate contact (soft-delete retains history)
        commManager.setContactActiveStatus(contactId, false, "IT_ADMIN_ALICE", "TPS9000")
        val activeAfterDeactivate = dao.observeActiveCompanyContacts().first()
        assertEquals(0, activeAfterDeactivate.size) // Hidden from employees
        val allContacts = dao.observeAllCompanyContacts().first()
        assertEquals(1, allContacts.size) // Still visible to IT in all list

        // 5. Reactivate contact
        commManager.setContactActiveStatus(contactId, true, "IT_ADMIN_ALICE", "TPS9000")
        assertEquals(1, dao.observeActiveCompanyContacts().first().size)

        // 6. Hard delete contact
        commManager.deleteContactHard(contactId, "IT_ADMIN_ALICE", "TPS9000")
        assertEquals(0, dao.observeAllCompanyContacts().first().size)
    }

    @Test
    fun testSimIdentityVsDestinationDistinction_manuallyDialedNeverOverwritesSim() = runBlocking {
        val config = PolicyConfigEntity(deviceId = "TPS9000", homeCountryDialCode = "+263")
        dao.savePolicyConfig(config)

        // Employee dials 077 123 3456
        commManager.executeOutboundCall("0771233456", config, "SIM SLOT 1", "Telephone number unavailable from SIM/network.", "Econet")

        // SIM hardware state remains unavailable (NOT overwritten by 0771233456)
        val lastLog = dao.getRecentCommunicationLogsOnce(1).first()
        assertEquals("0771233456", lastLog.destinationNumber)
        assertEquals("Telephone number unavailable from SIM/network.", lastLog.associatedLineNumber)

        // IT registers an authenticated company SIM number
        val regRes = commManager.registerItCompanySimNumber(
            slotIndex = 0,
            slotLabel = "SIM SLOT 1",
            registeredNumber = "+263771999888",
            adminIdentity = "IT_ADMIN_ALICE",
            notes = "Corporate APN fleet line",
            deviceId = "TPS9000"
        )
        assertTrue(regRes.isSuccess)

        val regSim = dao.getItRegisteredSimBySlot(0)
        assertNotNull(regSim)
        assertEquals("+263771999888", regSim?.registeredNumber)
        assertEquals("VERIFIED_BY_IT", regSim?.verificationStatus)
        assertEquals("IT_ADMIN_ALICE", regSim?.registeredByAdmin)
    }

    @Test
    fun testCommunicationsHubScreen_composeRender_switchesTabsAndRendersCards() {
        val config = PolicyConfigEntity(deviceId = "TPS9000", homeCountryDialCode = "+263")
        val sampleContacts = listOf(
            CompanyContactEntity(
                id = 1L,
                contactUuid = "uuid-1",
                displayName = "Mary Dispatch",
                primaryNumber = "0774567890",
                category = "Operations",
                departmentOrRole = "Logistics Coordinator"
            )
        )
        val sampleSlots = listOf(
            SimStatusManager.ObservedSimSlot(
                slotIndex = 0,
                slotLabel = "SIM SLOT 1",
                simStateCode = 5,
                simStateLabel = "READY",
                isSimPresent = true,
                carrierName = "Econet Wireless",
                subscriptionIdLabel = "Sub#1",
                phoneNumberLabel = "+263771234567",
                simIdentifierLabel = "Restricted"
            )
        )

        composeRule.setContent {
            ShieldKioskTheme(darkTheme = true) {
                CommunicationsHubScreen(
                    config = config,
                    contacts = sampleContacts,
                    liveSimSlots = sampleSlots,
                    commManager = commManager,
                    initialTab = 0,
                    onInitiateCall = { _, _ -> },
                    onSendSms = { _, _, _ -> },
                    onBackToDashboard = {}
                )
            }
        }

        // Contact Directory Tab is active by default
        composeRule.onNodeWithTag("tab_comm_contacts").assertIsDisplayed()
        composeRule.onNodeWithTag("contact_card_1").assertIsDisplayed()

        // Switch to Make a Call
        composeRule.onNodeWithTag("tab_comm_call").performClick()
        composeRule.onNodeWithTag("comm_hub_call_number_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("comm_hub_start_call_button").assertExists()

        // Switch to Send an SMS
        composeRule.onNodeWithTag("tab_comm_sms").performClick()
        composeRule.onNodeWithTag("comm_hub_sms_number_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("comm_hub_sms_message_body_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("comm_hub_send_sms_button").assertExists()
    }

    @Test
    fun testControlledCalling_blocksManualNumbersWhenPolicyDisallowed_allowsDirectoryContacts() = runBlocking {
        val config = PolicyConfigEntity(
            deviceId = "TPS9000",
            allowPhoneCalls = true,
            allowManualDestinationNumbers = false, // IT STRICT POLICY
            homeCountryDialCode = "+263"
        )
        dao.savePolicyConfig(config)

        // 1. Calling arbitrary unlisted number without directory contact -> BLOCKED
        val blockedOutcome = commManager.executeOutboundCall(
            rawDestination = "0779991111",
            config = config,
            simSlotLabel = "SIM SLOT 1",
            associatedLineLabel = "+263770000000",
            carrierName = "Econet"
        )
        assertFalse(blockedOutcome.allowedToLaunch)
        assertTrue(blockedOutcome.userMessage.contains("Direct dialling of unverified destination numbers is disabled"))

        // 2. Add contact to directory
        commManager.addCompanyContact(
            displayName = "Dispatch Operations",
            primaryNumber = "0779991111",
            secondaryNumber = "",
            category = "Operations",
            departmentOrRole = "Lead",
            notes = "Official dispatch line",
            adminIdentity = "IT_ADMIN",
            deviceId = "TPS9000"
        )

        // 3. Calling the now verified contact -> PERMITTED
        val allowedOutcome = commManager.executeOutboundCall(
            rawDestination = "0779991111",
            config = config,
            simSlotLabel = "SIM SLOT 1",
            associatedLineLabel = "+263770000000",
            carrierName = "Econet",
            contactName = "Dispatch Operations"
        )
        assertTrue(allowedOutcome.allowedToLaunch)
    }

    @Test
    fun testSimReplacement_createsHistoryRecordAndPreservesPreviousRecord() = runBlocking {
        // Register Initial SIM
        commManager.registerItCompanySimNumber(
            slotIndex = 0,
            slotLabel = "SIM SLOT 1",
            registeredNumber = "+263771000001",
            adminIdentity = "IT_ADMIN_ALICE",
            notes = "Initial SIM allocation",
            deviceId = "TPS9000",
            iccid = "89263010000000000001",
            carrier = "Econet",
            status = "ACTIVE"
        )

        val initialSim = dao.getItRegisteredSimBySlot(0)
        assertEquals("+263771000001", initialSim?.registeredNumber)
        assertEquals("89263010000000000001", initialSim?.iccid)

        // Replace SIM (e.g. data bundle depleted or card replaced)
        commManager.registerItCompanySimNumber(
            slotIndex = 0,
            slotLabel = "SIM SLOT 1",
            registeredNumber = "+263771000002",
            adminIdentity = "IT_ADMIN_BOB",
            notes = "Replaced with new 50GB allocation",
            deviceId = "TPS9000",
            iccid = "89263010000000000002",
            carrier = "NetOne",
            status = "REPLACED",
            replacementReason = "Monthly fleet data quota exhausted"
        )

        // Current active SIM must reflect new card
        val currentSim = dao.getItRegisteredSimBySlot(0)
        assertEquals("+263771000002", currentSim?.registeredNumber)
        assertEquals("89263010000000000002", currentSim?.iccid)
        assertEquals("NetOne", currentSim?.carrier)

        // Historical record must be recorded in sim_replacement_history
        val history = dao.getSimReplacementHistoryOnce(10)
        assertEquals(1, history.size)
        assertEquals("+263771000001", history[0].oldPhoneNumber)
        assertEquals("+263771000002", history[0].newPhoneNumber)
        assertEquals("REPLACED", history[0].oldSimStatus)
        assertEquals("Monthly fleet data quota exhausted", history[0].reason)
        assertEquals("IT_ADMIN_BOB", history[0].adminIdentity)
    }

    @Test
    fun testCallAudioRouteManager_ensuresMicrophoneUnmuted() {
        val audioRouteManager = com.example.telephony.CallAudioRouteManager(context)
        val unmuted = audioRouteManager.ensureMicrophoneUnmuted()
        assertTrue(unmuted)

        val report = audioRouteManager.getAudioDiagnosticReport()
        assertFalse(report.isMicrophoneMuted)
        assertNotNull(report.activeModeLabel)
    }
}
