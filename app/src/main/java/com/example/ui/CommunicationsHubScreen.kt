package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.VolumeDown
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import android.media.AudioManager
import com.example.telephony.CallAudioRouteManager
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.CompanyContactEntity
import com.example.data.PolicyConfigEntity
import com.example.telemetry.CommunicationAuditManager
import com.example.telemetry.SimStatusManager
import com.example.ui.components.KioskInfoCard
import com.example.ui.components.KioskPrimaryButton
import com.example.ui.components.KioskSecondaryButton
import com.example.ui.components.KioskSectionHeader
import com.example.ui.components.KioskStatusBadge
import com.example.ui.components.KioskWarningBanner
import com.example.ui.theme.LocalKioskRoleColors
import com.example.ui.theme.StatusAlertCrimson
import com.example.ui.theme.StatusVerifiedGreen
import com.example.ui.theme.StatusWarningAmber

/**
 * WHAT THIS FILE DOES (EMPLOYEE COMMUNICATIONS HUB - BEGINNER FRIENDLY):
 * Provides the dedicated, controlled employee communications interface:
 * 1. **Company Contacts Tab**: Displays approved company contacts as clear, accessible cards.
 *    Employees can search by name or number and tap [ CALL ] or [ SMS ] to immediately populate
 *    the controlled workflow without manual dialling errors.
 * 2. **Make a Call Tab**: Controlled dialling interface with domestic/international policy check,
 *    live SIM status, and immediate audit creation.
 * 3. **Send an SMS Tab**: Controlled in-app SMS composer with real-time submission tracking.
 * 4. **Accessibility & Safety**: Minimum 48dp touch targets, responsive card layouts, and full
 *    BackHandler navigation so employees always return cleanly to the Kiosk Dashboard.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommunicationsHubScreen(
    config: PolicyConfigEntity,
    contacts: List<CompanyContactEntity>,
    liveSimSlots: List<SimStatusManager.ObservedSimSlot>,
    commManager: CommunicationAuditManager,
    callAudioRouteManager: CallAudioRouteManager? = null,
    initialTab: Int = 0,
    prefilledDestination: String = "",
    prefilledContactName: String = "",
    onInitiateCall: (destinationNumber: String, contactName: String) -> Unit,
    onSendSms: (destinationNumber: String, messageBody: String, contactName: String) -> Unit,
    onBackToDashboard: () -> Unit
) {
    BackHandler(onBack = onBackToDashboard)
    val roles = LocalKioskRoleColors.current

    var selectedTab by rememberSaveable { mutableIntStateOf(initialTab) }
    var activeDestinationNumber by rememberSaveable { mutableStateOf(prefilledDestination) }
    var activeContactName by rememberSaveable { mutableStateOf(prefilledContactName) }

    val primarySim = liveSimSlots.firstOrNull { it.isSimPresent } ?: liveSimSlots.firstOrNull()
    val simLabel = primarySim?.slotLabel ?: "SIM 1"
    val carrierName = primarySim?.carrierName ?: "Cellular"

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Communications Hub",
                            style = MaterialTheme.typography.titleLarge,
                            color = Color.White
                        )
                        Text(
                            text = "Controlled Calling & Messaging • $simLabel ($carrierName)",
                            style = MaterialTheme.typography.bodySmall,
                            color = roles.utilityOnContainer.copy(alpha = 0.85f)
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBackToDashboard,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("btn_comm_hub_back")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Return to Kiosk Dashboard",
                            tint = Color.White
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = roles.utilityContainer,
                    titleContentColor = Color.White
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            // Three Main Functions Tab Row
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = roles.utilityBorder,
                modifier = Modifier.fillMaxWidth()
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Contacts, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Contacts", maxLines = 1)
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("tab_comm_contacts")
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Call, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Make a Call", maxLines = 1)
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("tab_comm_call")
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.AutoMirrored.Filled.Message, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Send an SMS", maxLines = 1)
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("tab_comm_sms")
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                when (selectedTab) {
                    0 -> CompanyContactsTabContent(
                        contacts = contacts,
                        onSelectCall = { contact ->
                            activeDestinationNumber = contact.primaryNumber
                            activeContactName = contact.displayName
                            selectedTab = 1
                        },
                        onSelectSms = { contact ->
                            activeDestinationNumber = contact.primaryNumber
                            activeContactName = contact.displayName
                            selectedTab = 2
                        }
                    )
                    1 -> DirectCallingTabContent(
                        config = config,
                        initialNumber = activeDestinationNumber,
                        contactName = activeContactName,
                        commManager = commManager,
                        callAudioRouteManager = callAudioRouteManager,
                        simLabel = simLabel,
                        carrierName = carrierName,
                        onInitiateCall = onInitiateCall,
                        onSelectDirectory = { selectedTab = 0 },
                        onClearContact = {
                            activeContactName = ""
                            activeDestinationNumber = ""
                        }
                    )
                    2 -> DirectSmsTabContent(
                        config = config,
                        initialNumber = activeDestinationNumber,
                        contactName = activeContactName,
                        commManager = commManager,
                        simLabel = simLabel,
                        carrierName = carrierName,
                        onSendSms = onSendSms,
                        onSelectDirectory = { selectedTab = 0 },
                        onClearContact = {
                            activeContactName = ""
                            activeDestinationNumber = ""
                        }
                    )
                }
            }
        }
    }
}

// =============================================================================
// SUB-TAB 1: COMPANY CONTACTS DIRECTORY
// =============================================================================

@Composable
private fun CompanyContactsTabContent(
    contacts: List<CompanyContactEntity>,
    onSelectCall: (CompanyContactEntity) -> Unit,
    onSelectSms: (CompanyContactEntity) -> Unit
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf("All") }

    val categories = remember(contacts) {
        val set = contacts.map { it.category }.filter { it.isNotBlank() }.toSet().sorted()
        listOf("All") + set
    }

    val filteredContacts = remember(contacts, searchQuery, selectedCategory) {
        contacts.filter { contact ->
            val matchesCategory = selectedCategory == "All" || contact.category.equals(selectedCategory, ignoreCase = true)
            val matchesSearch = searchQuery.isBlank() ||
                contact.displayName.contains(searchQuery, ignoreCase = true) ||
                contact.primaryNumber.contains(searchQuery) ||
                contact.secondaryNumber.contains(searchQuery) ||
                contact.departmentOrRole.contains(searchQuery, ignoreCase = true)
            matchesCategory && matchesSearch
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 760.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Search & Filter Box
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = { Text("Search Company Contacts") },
            placeholder = { Text("Name, department, or phone number...") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.Clear, contentDescription = "Clear search")
                    }
                }
            },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("search_company_contacts_input")
        )

        // Category Filter Chips
        if (categories.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                categories.forEach { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text(cat) },
                        modifier = Modifier.testTag("filter_cat_$cat")
                    )
                }
            }
        }

        if (filteredContacts.isEmpty()) {
            KioskInfoCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = if (contacts.isEmpty()) "No company contacts configured by IT yet." else "No contacts match '$searchQuery'.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredContacts, key = { it.id }) { contact ->
                    EmployeeContactCard(
                        contact = contact,
                        onCall = { onSelectCall(contact) },
                        onSms = { onSelectSms(contact) }
                    )
                }
            }
        }
    }
}

@Composable
private fun EmployeeContactCard(
    contact: CompanyContactEntity,
    onCall: () -> Unit,
    onSms: () -> Unit
) {
    val roles = LocalKioskRoleColors.current

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
            .testTag("contact_card_${contact.id}")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = contact.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (contact.departmentOrRole.isNotBlank()) {
                        Text(
                            text = contact.departmentOrRole,
                            style = MaterialTheme.typography.bodySmall,
                            color = roles.utilityBorder,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = contact.primaryNumber,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                KioskStatusBadge(
                    label = contact.category,
                    severity = "GREEN",
                    icon = Icons.Filled.Category
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                KioskPrimaryButton(
                    text = "CALL",
                    onClick = onCall,
                    icon = Icons.Filled.Call,
                    containerColor = roles.utilityBorder,
                    modifier = Modifier.weight(1f),
                    testTag = "btn_contact_call_${contact.id}"
                )
                KioskSecondaryButton(
                    text = "SMS",
                    onClick = onSms,
                    icon = Icons.AutoMirrored.Filled.Message,
                    borderColor = roles.utilityBorder,
                    contentColor = roles.utilityBorder,
                    modifier = Modifier.weight(1f),
                    testTag = "btn_contact_sms_${contact.id}"
                )
            }
        }
    }
}

// =============================================================================
// SUB-TAB 2: DIRECT CONTROLLED CALLING
// =============================================================================

@Composable
private fun DirectCallingTabContent(
    config: PolicyConfigEntity,
    initialNumber: String,
    contactName: String,
    commManager: CommunicationAuditManager,
    callAudioRouteManager: CallAudioRouteManager?,
    simLabel: String,
    carrierName: String,
    onInitiateCall: (destinationNumber: String, contactName: String) -> Unit,
    onSelectDirectory: () -> Unit,
    onClearContact: () -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var numberInput by rememberSaveable(initialNumber) { mutableStateOf(initialNumber) }
    var currentContactName by rememberSaveable(contactName) { mutableStateOf(contactName) }

    var isSpeakerOn by remember { mutableStateOf(callAudioRouteManager?.getAudioDiagnosticReport()?.isSpeakerphoneActive == true) }

    val sanitized = remember(numberInput) { commManager.sanitizePhoneNumber(numberInput) }
    val classification = remember(sanitized, config.homeCountryDialCode) {
        if (sanitized.length >= 3) {
            commManager.classifyDestinationNumber(sanitized, config.homeCountryDialCode)
        } else null
    }

    val willBlockInternational =
        classification == CommunicationAuditManager.NumberClassification.INTERNATIONAL &&
            !config.allowInternationalCalls

    val isManualBlocked = !config.allowManualDestinationNumbers && currentContactName.isBlank()

    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 680.dp)
            .verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        KioskSectionHeader(
            title = "Make a Call",
            subtitle = "Active SIM: $simLabel ($carrierName) • Outbound metadata recorded to company ledger."
        )

        // Phase 1 Audio Hardware Routing Bar
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, roles.utilityBorder.copy(alpha = 0.5f), RoundedCornerShape(10.dp)),
            colors = CardDefaults.cardColors(containerColor = roles.utilityContainer.copy(alpha = 0.35f))
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                val isNarrow = maxWidth < 360.dp
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isNarrow) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.Hearing, contentDescription = null, tint = roles.utilityBorder, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "Call Audio Controls",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            KioskStatusBadge(
                                label = "MIC: ACTIVE & UNMUTED",
                                severity = "GREEN",
                                icon = Icons.Filled.Mic
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.Hearing, contentDescription = null, tint = roles.utilityBorder, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "Call Audio Controls",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            KioskStatusBadge(
                                label = "MIC: ACTIVE & UNMUTED",
                                severity = "GREEN",
                                icon = Icons.Filled.Mic
                            )
                        }
                    }

                    if (isNarrow) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            KioskSecondaryButton(
                                text = if (isSpeakerOn) "Loudspeaker: ON" else "Earpiece: ACTIVE",
                                icon = if (isSpeakerOn) Icons.Filled.VolumeUp else Icons.Filled.Hearing,
                                onClick = {
                                    val target = !isSpeakerOn
                                    callAudioRouteManager?.setSpeakerphoneEnabled(target)
                                    isSpeakerOn = target
                                },
                                borderColor = if (isSpeakerOn) StatusVerifiedGreen else roles.utilityBorder,
                                contentColor = if (isSpeakerOn) StatusVerifiedGreen else roles.utilityBorder,
                                modifier = Modifier.fillMaxWidth().testTag("btn_toggle_loudspeaker")
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Call Volume:",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = {
                                        callAudioRouteManager?.adjustCallVolume(false)
                                    },
                                    modifier = Modifier.size(44.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                                ) {
                                    Icon(Icons.Filled.VolumeDown, contentDescription = "Volume Down")
                                }
                                IconButton(
                                    onClick = {
                                        callAudioRouteManager?.adjustCallVolume(true)
                                    },
                                    modifier = Modifier.size(44.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                                ) {
                                    Icon(Icons.Filled.VolumeUp, contentDescription = "Volume Up")
                                }
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            KioskSecondaryButton(
                                text = if (isSpeakerOn) "Loudspeaker: ON" else "Earpiece: ACTIVE",
                                icon = if (isSpeakerOn) Icons.Filled.VolumeUp else Icons.Filled.Hearing,
                                onClick = {
                                    val target = !isSpeakerOn
                                    callAudioRouteManager?.setSpeakerphoneEnabled(target)
                                    isSpeakerOn = target
                                },
                                borderColor = if (isSpeakerOn) StatusVerifiedGreen else roles.utilityBorder,
                                contentColor = if (isSpeakerOn) StatusVerifiedGreen else roles.utilityBorder,
                                modifier = Modifier.weight(1.5f).testTag("btn_toggle_loudspeaker")
                            )

                            Row(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = {
                                        callAudioRouteManager?.adjustCallVolume(false)
                                    },
                                    modifier = Modifier.size(42.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                                ) {
                                    Icon(Icons.Filled.VolumeDown, contentDescription = "Volume Down")
                                }
                                IconButton(
                                    onClick = {
                                        callAudioRouteManager?.adjustCallVolume(true)
                                    },
                                    modifier = Modifier.size(42.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                                ) {
                                    Icon(Icons.Filled.VolumeUp, contentDescription = "Volume Up")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Phase 3 Controlled Destination Protection
        if (isManualBlocked) {
            KioskWarningBanner(
                title = "Manual Dialing Disabled by Policy",
                message = "Company security policy restricts phone calls to verified contacts in the Company Directory. Freeform dial pad entry is locked to prevent bypass.",
                isCritical = false
            )
            KioskPrimaryButton(
                text = "BROWSE COMPANY DIRECTORY",
                onClick = onSelectDirectory,
                icon = Icons.Filled.Contacts,
                containerColor = roles.utilityBorder,
                modifier = Modifier.fillMaxWidth().testTag("btn_browse_directory_for_call")
            )
        } else if (config.allowManualDestinationNumbers && currentContactName.isBlank()) {
            KioskStatusBadge(
                label = "MANUAL ENTRY PERMITTED (Audited as Unverified Destination)",
                severity = "AMBER",
                icon = Icons.Filled.Warning,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (currentContactName.isNotBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(roles.utilityContainer, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = StatusVerifiedGreen, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Verified Contact: $currentContactName",
                        style = MaterialTheme.typography.bodySmall,
                        color = roles.utilityOnContainer,
                        fontWeight = FontWeight.Bold
                    )
                }
                IconButton(onClick = {
                    currentContactName = ""
                    numberInput = ""
                    onClearContact()
                }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Clear, contentDescription = "Clear Contact", tint = roles.utilityOnContainer)
                }
            }
        }

        OutlinedTextField(
            value = numberInput,
            onValueChange = { if (!isManualBlocked) numberInput = it.take(24) },
            readOnly = currentContactName.isNotBlank() || isManualBlocked,
            label = { Text("Destination Telephone Number") },
            placeholder = { Text(if (isManualBlocked) "Select a contact from Directory..." else "e.g. 077 123 3456 or +263...") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            singleLine = true,
            trailingIcon = {
                if (currentContactName.isNotBlank()) {
                    Icon(Icons.Filled.Lock, contentDescription = "Locked to Verified Contact", tint = StatusVerifiedGreen)
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("comm_hub_call_number_input")
        )

        // Live Classification Badge
        if (classification != null) {
            val (badgeLabel, badgeColor) = when {
                classification == CommunicationAuditManager.NumberClassification.EMERGENCY ->
                    "EMERGENCY NUMBER • Always Permitted" to StatusVerifiedGreen
                willBlockInternational ->
                    "INTERNATIONAL ($sanitized) • BLOCKED BY IT POLICY" to StatusAlertCrimson
                classification == CommunicationAuditManager.NumberClassification.INTERNATIONAL ->
                    "INTERNATIONAL ($sanitized) • Flagged for IT Audit" to StatusWarningAmber
                else ->
                    "DOMESTIC (${config.homeCountryDialCode}) • Permitted" to StatusVerifiedGreen
            }
            KioskStatusBadge(
                label = badgeLabel,
                severity = if (willBlockInternational) "RED" else if (classification == CommunicationAuditManager.NumberClassification.INTERNATIONAL) "AMBER" else "GREEN",
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (willBlockInternational) {
            KioskWarningBanner(
                title = "International Calling Disabled",
                message = "Company policy blocks international numbers to prevent unexpected roaming/toll charges. Contact IT if an exception is required.",
                isCritical = true
            )
        }

        // Accessible Dial Keypad (48dp min touch targets)
        val dialRows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("+", "0", "#")
        )

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            dialRows.forEach { rowKeys ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    rowKeys.forEach { key ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .border(1.dp, roles.utilityBorder.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                                .background(roles.utilityContainer)
                                .padding(8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            KioskSecondaryButton(
                                text = key,
                                onClick = {
                                    if (!isManualBlocked && numberInput.length < 24) numberInput += key
                                },
                                enabled = !isManualBlocked && currentContactName.isBlank(),
                                modifier = Modifier.fillMaxWidth(),
                                testTag = "keypad_$key"
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(4.dp))

        KioskPrimaryButton(
            text = "CALL DESTINATION",
            onClick = {
                callAudioRouteManager?.prepareForOutboundCall(isSpeakerOn)
                onInitiateCall(numberInput, currentContactName)
            },
            enabled = sanitized.length >= 3 && !willBlockInternational && !isManualBlocked && config.allowPhoneCalls,
            icon = Icons.Filled.Phone,
            containerColor = if (willBlockInternational || isManualBlocked) StatusAlertCrimson else roles.utilityBorder,
            modifier = Modifier.fillMaxWidth(),
            testTag = "comm_hub_start_call_button"
        )
    }
}

// =============================================================================
// SUB-TAB 3: DIRECT CONTROLLED SMS
// =============================================================================

@Composable
private fun DirectSmsTabContent(
    config: PolicyConfigEntity,
    initialNumber: String,
    contactName: String,
    commManager: CommunicationAuditManager,
    simLabel: String,
    carrierName: String,
    onSendSms: (destinationNumber: String, messageBody: String, contactName: String) -> Unit,
    onSelectDirectory: () -> Unit,
    onClearContact: () -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var numberInput by rememberSaveable(initialNumber) { mutableStateOf(initialNumber) }
    var currentContactName by rememberSaveable(contactName) { mutableStateOf(contactName) }
    var messageBody by rememberSaveable { mutableStateOf("") }

    val sanitized = remember(numberInput) { commManager.sanitizePhoneNumber(numberInput) }
    val classification = remember(sanitized, config.homeCountryDialCode) {
        if (sanitized.length >= 3) {
            commManager.classifyDestinationNumber(sanitized, config.homeCountryDialCode)
        } else null
    }

    val willBlockInternational =
        classification == CommunicationAuditManager.NumberClassification.INTERNATIONAL &&
            !config.allowInternationalCalls

    val isManualBlocked = !config.allowManualDestinationNumbers && currentContactName.isBlank()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 680.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        KioskSectionHeader(
            title = "Send an SMS",
            subtitle = "Active SIM: $simLabel ($carrierName) • Direct message dispatch with delivery reporting."
        )

        // Phase 3 Controlled Destination Protection
        if (isManualBlocked) {
            KioskWarningBanner(
                title = "Manual Messaging Disabled by Policy",
                message = "Company security policy restricts SMS to verified contacts in the Company Directory. Freeform recipient entry is locked to prevent bypass.",
                isCritical = false
            )
            KioskPrimaryButton(
                text = "BROWSE COMPANY DIRECTORY",
                onClick = onSelectDirectory,
                icon = Icons.Filled.Contacts,
                containerColor = roles.utilityBorder,
                modifier = Modifier.fillMaxWidth().testTag("btn_browse_directory_for_sms")
            )
        } else if (config.allowManualDestinationNumbers && currentContactName.isBlank()) {
            KioskStatusBadge(
                label = "MANUAL ENTRY PERMITTED (Audited as Unverified Destination)",
                severity = "AMBER",
                icon = Icons.Filled.Warning,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (currentContactName.isNotBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(roles.utilityContainer, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = StatusVerifiedGreen, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Verified Contact: $currentContactName",
                        style = MaterialTheme.typography.bodySmall,
                        color = roles.utilityOnContainer,
                        fontWeight = FontWeight.Bold
                    )
                }
                IconButton(onClick = {
                    currentContactName = ""
                    numberInput = ""
                    onClearContact()
                }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Clear, contentDescription = "Clear Contact", tint = roles.utilityOnContainer)
                }
            }
        }

        OutlinedTextField(
            value = numberInput,
            onValueChange = { if (!isManualBlocked) numberInput = it.take(24) },
            readOnly = currentContactName.isNotBlank() || isManualBlocked,
            label = { Text("Recipient Telephone Number") },
            placeholder = { Text(if (isManualBlocked) "Select a contact from Directory..." else "e.g. 077 456 7890 or +263...") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            singleLine = true,
            trailingIcon = {
                if (currentContactName.isNotBlank()) {
                    Icon(Icons.Filled.Lock, contentDescription = "Locked to Verified Contact", tint = StatusVerifiedGreen)
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("comm_hub_sms_number_input")
        )

        OutlinedTextField(
            value = messageBody,
            onValueChange = { messageBody = it.take(480) },
            label = { Text("Message Body") },
            placeholder = { Text("Enter official company text message...") },
            minLines = 3,
            maxLines = 6,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("comm_hub_sms_message_body_input")
        )

        Text(
            text = "${messageBody.length}/480 characters • ${if (messageBody.length <= 160) "1 SMS part" else "${(messageBody.length / 153) + 1} multipart segments"}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        KioskPrimaryButton(
            text = "SEND SMS",
            onClick = { onSendSms(numberInput, messageBody, currentContactName) },
            enabled = sanitized.length >= 3 && messageBody.isNotBlank() && !willBlockInternational && !isManualBlocked && config.allowSmsMessaging,
            icon = Icons.AutoMirrored.Filled.Send,
            containerColor = if (willBlockInternational || isManualBlocked) StatusAlertCrimson else roles.utilityBorder,
            modifier = Modifier.fillMaxWidth(),
            testTag = "comm_hub_send_sms_button"
        )
    }
}
