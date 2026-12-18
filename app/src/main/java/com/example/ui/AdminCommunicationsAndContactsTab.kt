package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.ToggleOff
import androidx.compose.material.icons.filled.ToggleOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.example.data.CommunicationAuditEntity
import com.example.data.CompanyContactEntity
import com.example.data.ItSimRegistrationEntity
import com.example.data.PolicyConfigEntity
import com.example.reporting.PdfReportGenerator
import com.example.telemetry.CommunicationAuditManager
import com.example.telemetry.SimStatusManager
import com.example.ui.components.KioskInfoCard
import com.example.ui.components.KioskPrimaryButton
import com.example.ui.components.KioskSecondaryButton
import com.example.ui.components.KioskSectionHeader
import com.example.ui.components.KioskStatusBadge
import com.example.ui.components.KioskWarningBanner
import com.example.ui.components.ResponsiveLabelValueRow
import com.example.ui.components.ResponsiveTwoColumnOrStacked
import com.example.ui.theme.LocalKioskRoleColors
import com.example.ui.theme.StatusAlertCrimson
import com.example.ui.theme.StatusVerifiedGreen
import com.example.ui.theme.StatusWarningAmber

/**
 * WHAT THIS FILE DOES (IT ADMIN COMMUNICATIONS MANAGEMENT & AUDIT - BEGINNER FRIENDLY):
 * Provides full administrative management for:
 * 1. **Company Contacts Management**: Add, edit, deactivate, delete, and categorize company contacts.
 * 2. **Communications Audit Dashboard**: Rich summary cards (Total calls, answered/unanswered, SMS submitted/failed/confirmed),
 *    date/type/status filters, and expandable communication records.
 * 3. **International Policy & Billing Controls**: Configure home country prefix (+1, +263, +27) and toggle international calling.
 * 4. **IT-Registered SIM Numbers**: Authenticated company SIM registration separating verified numbers from employee-dialed numbers.
 */
@Composable
fun AdminCommunicationsAndContactsTab(
    config: PolicyConfigEntity,
    logs: List<CommunicationAuditEntity>,
    contacts: List<CompanyContactEntity>,
    itRegisteredSims: List<ItSimRegistrationEntity>,
    liveSimSlots: List<SimStatusManager.ObservedSimSlot>,
    adminIdentity: String,
    onToggleAllowManualNumbers: (Boolean) -> Unit = {},
    onUpdateInternationalPolicy: (allowInternational: Boolean, homeCountryDialCode: String) -> Unit,
    onAddContact: (displayName: String, primaryNumber: String, secondaryNumber: String, category: String, department: String, notes: String) -> Unit,
    onUpdateContact: (contact: CompanyContactEntity) -> Unit,
    onToggleContactActive: (contactId: Long, isActive: Boolean) -> Unit,
    onDeleteContact: (contactId: Long) -> Unit,
    onRegisterItSimNumber: (slotIndex: Int, slotLabel: String, registeredNumber: String, notes: String) -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var subTab by rememberSaveable { mutableIntStateOf(0) } // 0: Contacts, 1: Audit Log, 2: IT SIMs & Policy

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TabRow(
            selectedTabIndex = subTab,
            containerColor = roles.adminContainer,
            contentColor = roles.adminAccent,
            modifier = Modifier.fillMaxWidth()
        ) {
            Tab(
                selected = subTab == 0,
                onClick = { subTab = 0 },
                text = { Text("Directory (${contacts.size})", maxLines = 1) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("admin_comm_subtab_contacts")
            )
            Tab(
                selected = subTab == 1,
                onClick = { subTab = 1 },
                text = { Text("Audit Ledger (${logs.size})", maxLines = 1) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("admin_comm_subtab_audit")
            )
            Tab(
                selected = subTab == 2,
                onClick = { subTab = 2 },
                text = { Text("IT SIMs & Policy", maxLines = 1) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("admin_comm_subtab_policy")
            )
        }

        when (subTab) {
            0 -> AdminContactManagementSection(
                contacts = contacts,
                onAddContact = onAddContact,
                onUpdateContact = onUpdateContact,
                onToggleActive = onToggleContactActive,
                onDeleteContact = onDeleteContact
            )
            1 -> AdminCommunicationAuditSection(
                logs = logs,
                config = config
            )
            2 -> AdminSimRegistrationAndPolicySection(
                config = config,
                itRegisteredSims = itRegisteredSims,
                liveSimSlots = liveSimSlots,
                onToggleAllowManualNumbers = onToggleAllowManualNumbers,
                onUpdatePolicy = onUpdateInternationalPolicy,
                onRegisterSim = onRegisterItSimNumber
            )
        }
    }
}

// =============================================================================
// SUB-TAB 0: ADMIN CONTACT DIRECTORY MANAGEMENT
// =============================================================================

@Composable
private fun AdminContactManagementSection(
    contacts: List<CompanyContactEntity>,
    onAddContact: (displayName: String, primaryNumber: String, secondaryNumber: String, category: String, department: String, notes: String) -> Unit,
    onUpdateContact: (CompanyContactEntity) -> Unit,
    onToggleActive: (contactId: Long, isActive: Boolean) -> Unit,
    onDeleteContact: (contactId: Long) -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var editingContact by remember { mutableStateOf<CompanyContactEntity?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var categoryFilter by rememberSaveable { mutableStateOf("All") }

    val categories = remember(contacts) {
        val set = contacts.map { it.category }.filter { it.isNotBlank() }.toSet().sorted()
        listOf("All") + set
    }

    val filtered = remember(contacts, searchQuery, categoryFilter) {
        contacts.filter { c ->
            val matchCat = categoryFilter == "All" || c.category.equals(categoryFilter, ignoreCase = true)
            val matchSearch = searchQuery.isBlank() ||
                c.displayName.contains(searchQuery, ignoreCase = true) ||
                c.primaryNumber.contains(searchQuery) ||
                c.departmentOrRole.contains(searchQuery, ignoreCase = true)
            matchCat && matchSearch
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Company Contact Directory",
                        style = MaterialTheme.typography.titleLarge,
                        color = roles.adminAccent
                    )
                    Text(
                        text = "Approved contacts accessible by employees. Modifiable only by IT administrators.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                KioskPrimaryButton(
                    text = "Add Contact",
                    onClick = { showAddDialog = true },
                    icon = Icons.Filled.Add,
                    containerColor = roles.adminButtonBg,
                    modifier = Modifier.testTag("btn_admin_add_contact")
                )
            }
        }

        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text("Search Contacts") },
                placeholder = { Text("Filter by name, department, or number...") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("admin_search_contacts_input")
            )
        }

        if (categories.size > 1) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    categories.forEach { cat ->
                        FilterChip(
                            selected = categoryFilter == cat,
                            onClick = { categoryFilter = cat },
                            label = { Text(cat) },
                            modifier = Modifier.testTag("admin_filter_cat_$cat")
                        )
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                KioskInfoCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = if (contacts.isEmpty()) "No contacts in company directory. Tap 'Add Contact' to create one." else "No contacts match search filter.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(filtered, key = { it.id }) { contact ->
                AdminContactItemCard(
                    contact = contact,
                    onEdit = { editingContact = contact },
                    onToggleActive = { onToggleActive(contact.id, !contact.isActive) },
                    onDelete = { onDeleteContact(contact.id) }
                )
            }
        }
    }

    if (showAddDialog) {
        ContactFormDialog(
            title = "Add Company Contact",
            initialContact = null,
            onConfirm = { name, primary, sec, cat, dept, notes ->
                onAddContact(name, primary, sec, cat, dept, notes)
                showAddDialog = false
            },
            onDismiss = { showAddDialog = false }
        )
    }

    editingContact?.let { contact ->
        ContactFormDialog(
            title = "Edit Company Contact",
            initialContact = contact,
            onConfirm = { name, primary, sec, cat, dept, notes ->
                onUpdateContact(
                    contact.copy(
                        displayName = name,
                        primaryNumber = primary,
                        secondaryNumber = sec,
                        category = cat,
                        departmentOrRole = dept,
                        notes = notes
                    )
                )
                editingContact = null
            },
            onDismiss = { editingContact = null }
        )
    }
}

@Composable
private fun AdminContactItemCard(
    contact: CompanyContactEntity,
    onEdit: () -> Unit,
    onToggleActive: () -> Unit,
    onDelete: () -> Unit
) {
    val roles = LocalKioskRoleColors.current

    Card(
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (contact.isActive) MaterialTheme.colorScheme.surface else roles.lockedContainer
        ),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, if (contact.isActive) MaterialTheme.colorScheme.outlineVariant else roles.lockedBorder, RoundedCornerShape(10.dp))
            .testTag("admin_contact_item_${contact.id}")
    ) {
        Row(
            modifier = Modifier.padding(12.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = contact.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (contact.isActive) MaterialTheme.colorScheme.onSurface else roles.lockedContent
                    )
                    Spacer(Modifier.width(8.dp))
                    KioskStatusBadge(
                        label = if (contact.isActive) "ACTIVE" else "DEACTIVATED",
                        severity = if (contact.isActive) "GREEN" else "GREY"
                    )
                }
                Text(
                    text = "${contact.category} • ${if (contact.departmentOrRole.isNotBlank()) contact.departmentOrRole else "No Department"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = roles.adminAccent
                )
                Text(
                    text = "Primary: ${contact.primaryNumber}${if (contact.secondaryNumber.isNotBlank()) " • Secondary: ${contact.secondaryNumber}" else ""}",
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(onClick = onToggleActive, modifier = Modifier.size(44.dp)) {
                    Icon(
                        imageVector = if (contact.isActive) Icons.Filled.ToggleOn else Icons.Filled.ToggleOff,
                        contentDescription = "Toggle Active Status",
                        tint = if (contact.isActive) StatusVerifiedGreen else roles.lockedContent
                    )
                }
                IconButton(onClick = onEdit, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Filled.Edit, contentDescription = "Edit Contact", tint = roles.adminAccent)
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete Contact", tint = StatusAlertCrimson)
                }
            }
        }
    }
}

@Composable
private fun ContactFormDialog(
    title: String,
    initialContact: CompanyContactEntity?,
    onConfirm: (displayName: String, primaryNumber: String, secondaryNumber: String, category: String, department: String, notes: String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by rememberSaveable { mutableStateOf(initialContact?.displayName ?: "") }
    var primary by rememberSaveable { mutableStateOf(initialContact?.primaryNumber ?: "") }
    var secondary by rememberSaveable { mutableStateOf(initialContact?.secondaryNumber ?: "") }
    var category by rememberSaveable { mutableStateOf(initialContact?.category ?: "General") }
    var department by rememberSaveable { mutableStateOf(initialContact?.departmentOrRole ?: "") }
    var notes by rememberSaveable { mutableStateOf(initialContact?.notes ?: "") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Contact Name *") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("input_contact_name")
                )
                OutlinedTextField(
                    value = primary,
                    onValueChange = { primary = it },
                    label = { Text("Primary Phone Number *") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("input_contact_primary_phone")
                )
                OutlinedTextField(
                    value = secondary,
                    onValueChange = { secondary = it },
                    label = { Text("Secondary Phone Number (Optional)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = category,
                    onValueChange = { category = it },
                    label = { Text("Category (e.g. Operations, Dispatch)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = department,
                    onValueChange = { department = it },
                    label = { Text("Department / Role") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            KioskPrimaryButton(
                text = "Save Contact",
                onClick = { onConfirm(name, primary, secondary, category, department, notes) },
                enabled = name.isNotBlank() && primary.length >= 3,
                testTag = "btn_save_contact_confirm"
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

// =============================================================================
// SUB-TAB 1: IT COMMUNICATION AUDIT SECTION
// =============================================================================

@Composable
private fun AdminCommunicationAuditSection(
    logs: List<CommunicationAuditEntity>,
    config: PolicyConfigEntity
) {
    val roles = LocalKioskRoleColors.current
    var periodFilter by rememberSaveable { mutableStateOf("ALL") } // ALL, TODAY, WEEK, MONTH
    var typeFilter by rememberSaveable { mutableStateOf("ALL") } // ALL, CALL, SMS
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val periodStartMs = remember(periodFilter, logs.size) {
        val now = System.currentTimeMillis()
        when (periodFilter) {
            "TODAY" -> now - 24 * 3600 * 1000L
            "WEEK" -> now - 7 * 24 * 3600 * 1000L
            "MONTH" -> now - 30 * 24 * 3600 * 1000L
            else -> 0L
        }
    }

    val filteredLogs = remember(logs, periodStartMs, typeFilter, searchQuery) {
        logs.filter { item ->
            val matchPeriod = item.initiatedAtMs >= periodStartMs
            val matchType = typeFilter == "ALL" || item.communicationType.equals(typeFilter, ignoreCase = true)
            val matchSearch = searchQuery.isBlank() ||
                item.destinationNumber.contains(searchQuery) ||
                item.contactName.contains(searchQuery, ignoreCase = true) ||
                item.deviceId.contains(searchQuery, ignoreCase = true)
            matchPeriod && matchType && matchSearch
        }
    }

    val totalCalls = logs.count { it.communicationType == "CALL" }
    val connectedCalls = logs.count { it.communicationType == "CALL" && it.callOutcome == "ANSWERED" }
    val failedOrUnansweredCalls = logs.count { it.communicationType == "CALL" && it.callOutcome != "ANSWERED" }

    val totalSms = logs.count { it.communicationType == "SMS" }
    val submittedSms = logs.count { it.communicationType == "SMS" && it.submissionResult == "SUBMITTED" }
    val failedSms = logs.count { it.communicationType == "SMS" && it.submissionResult == "FAILED" }
    val confirmedDeliverySms = logs.count { it.communicationType == "SMS" && it.deliveryResult == "DELIVERY_CONFIRMED" }

    LazyColumn(
        modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Summary Cards
        item {
            ResponsiveTwoColumnOrStacked(
                thresholdWidth = 380.dp,
                contentLeft = {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("Calls: $totalCalls", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = roles.utilityBorder, softWrap = true)
                            Text("Connected: $connectedCalls • Unanswered: $failedOrUnansweredCalls", style = MaterialTheme.typography.labelSmall, softWrap = true)
                        }
                    }
                },
                contentRight = {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("SMS: $totalSms", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = roles.userFuncBorder, softWrap = true)
                            Text("Submitted: $submittedSms • Confirmed: $confirmedDeliverySms • Failed: $failedSms", style = MaterialTheme.typography.labelSmall, softWrap = true)
                        }
                    }
                }
            )
        }

        // Search & Filters
        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text("Filter Communication Records") },
                placeholder = { Text("Number, contact name, or device...") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("admin_comm_search_input")
            )
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("ALL" to "All Time", "TODAY" to "Today", "WEEK" to "Last 7 Days", "MONTH" to "Month").forEach { (code, label) ->
                    FilterChip(
                        selected = periodFilter == code,
                        onClick = { periodFilter = code },
                        label = { Text(label) }
                    )
                }
            }
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("ALL" to "All Types", "CALL" to "Calls Only", "SMS" to "SMS Only").forEach { (code, label) ->
                    FilterChip(
                        selected = typeFilter == code,
                        onClick = { typeFilter = code },
                        label = { Text(label) }
                    )
                }
            }
        }

        if (filteredLogs.isEmpty()) {
            item {
                KioskInfoCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "No communication records match the selected filters.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(filteredLogs, key = { it.id }) { log ->
                ExpandableCommunicationLogCard(log = log)
            }
        }
    }
}

@Composable
private fun ExpandableCommunicationLogCard(log: CommunicationAuditEntity) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val roles = LocalKioskRoleColors.current
    val isBlocked = log.policyOutcome != "ALLOWED"
    val isCall = log.communicationType == "CALL"

    Card(
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isBlocked) roles.alertSurfaceCritical else MaterialTheme.colorScheme.surface
        ),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, if (isBlocked) StatusAlertCrimson else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
            .testTag("comm_log_card_${log.id}")
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = if (isCall) Icons.Filled.Call else Icons.AutoMirrored.Filled.Message,
                        contentDescription = null,
                        tint = if (isBlocked) StatusAlertCrimson else roles.utilityBorder,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "${log.communicationType} -> ${log.destinationNumber}${if (log.contactName.isNotBlank()) " (${log.contactName})" else ""}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { expanded = !expanded }, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = "Expand details"
                    )
                }
            }

            Text(
                text = "${PdfReportGenerator.formatFullTimestamp(log.initiatedAtMs)} • Status: ${if (isCall) log.initiationResult else log.submissionResult} (${log.deliveryResult})",
                style = MaterialTheme.typography.labelSmall,
                color = when {
                    isBlocked -> StatusAlertCrimson
                    log.deliveryResult == "DELIVERY_CONFIRMED" || log.callOutcome == "ANSWERED" -> StatusVerifiedGreen
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )

            if (expanded) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("• Event UUID: ${log.eventUuid}", style = MaterialTheme.typography.labelSmall)
                    Text("• Device ID: ${log.deviceId} • SIM Slot: ${log.simSlot} (${log.carrierName})", style = MaterialTheme.typography.bodySmall)
                    Text("• Line: ${log.associatedLineNumber} • Classification: ${log.classification}", style = MaterialTheme.typography.bodySmall)
                    if (isCall) {
                        Text("• Call Duration: ${log.durationSeconds}s • Call Outcome: ${log.callOutcome}", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text("• SMS Submission: ${log.submissionResult} • Carrier Delivery: ${log.deliveryResult}", style = MaterialTheme.typography.bodySmall)
                    }
                    if (log.failureReason.isNotBlank()) {
                        Text("• Failure/Block Reason: ${log.failureReason}", style = MaterialTheme.typography.bodySmall, color = StatusAlertCrimson)
                    }
                    Text("• Linked Audit Sequence: #${log.linkedAuditSequence}", style = MaterialTheme.typography.labelSmall, color = roles.adminAccent)
                }
            }
        }
    }
}

// =============================================================================
// SUB-TAB 2: IT SIM REGISTRATION & INTERNATIONAL CALLING POLICY
// =============================================================================

@Composable
private fun AdminSimRegistrationAndPolicySection(
    config: PolicyConfigEntity,
    itRegisteredSims: List<ItSimRegistrationEntity>,
    liveSimSlots: List<SimStatusManager.ObservedSimSlot>,
    onToggleAllowManualNumbers: (Boolean) -> Unit = {},
    onUpdatePolicy: (allowInternational: Boolean, homeCountryDialCode: String) -> Unit,
    onRegisterSim: (slotIndex: Int, slotLabel: String, registeredNumber: String, notes: String) -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var homePrefix by rememberSaveable(config.homeCountryDialCode) { mutableStateOf(config.homeCountryDialCode) }
    var allowIntl by rememberSaveable(config.allowInternationalCalls) { mutableStateOf(config.allowInternationalCalls) }
    var allowManual by rememberSaveable(config.allowManualDestinationNumbers) { mutableStateOf(config.allowManualDestinationNumbers) }

    var selectedSlotIndex by rememberSaveable { mutableIntStateOf(0) }
    var regNumberInput by rememberSaveable { mutableStateOf("") }
    var regNotesInput by rememberSaveable { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Authenticated IT SIM Number Registration Card
        item {
            KioskInfoCard(modifier = Modifier.fillMaxWidth(), borderColor = roles.adminBorder) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "IT-REGISTERED SIM TELEPHONE NUMBER",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = roles.adminAccent
                    )
                    Text(
                        text = "Authenticate and register official company SIM numbers. Distinguishes confirmed company lines from numbers dialed manually by employees.",
                        style = MaterialTheme.typography.bodySmall
                    )

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        liveSimSlots.forEach { slot ->
                            FilterChip(
                                selected = selectedSlotIndex == slot.slotIndex,
                                onClick = { selectedSlotIndex = slot.slotIndex },
                                label = { Text(slot.slotLabel) }
                            )
                        }
                    }

                    OutlinedTextField(
                        value = regNumberInput,
                        onValueChange = { regNumberInput = it },
                        label = { Text("Registered Telephone Number (e.g. +263 77 123 4567)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        modifier = Modifier.fillMaxWidth().testTag("input_it_sim_number")
                    )

                    OutlinedTextField(
                        value = regNotesInput,
                        onValueChange = { regNotesInput = it },
                        label = { Text("Verification Notes / Billing Account") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    KioskPrimaryButton(
                        text = "Register Company SIM",
                        onClick = {
                            val slot = liveSimSlots.firstOrNull { it.slotIndex == selectedSlotIndex }
                            val label = slot?.slotLabel ?: "SIM SLOT ${selectedSlotIndex + 1}"
                            onRegisterSim(selectedSlotIndex, label, regNumberInput, regNotesInput)
                            regNumberInput = ""
                            regNotesInput = ""
                        },
                        enabled = regNumberInput.length >= 3,
                        containerColor = roles.adminButtonBg,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "btn_register_company_sim"
                    )

                    if (itRegisteredSims.isNotEmpty()) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        Text("Currently Registered Company SIMs:", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        itRegisteredSims.forEach { sim ->
                            Text(
                                text = "• ${sim.slotLabel}: ${sim.registeredNumber} (${sim.verificationStatus} by ${sim.registeredByAdmin})",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }

        // 2. International Call Guard Policy Card
        item {
            KioskInfoCard(modifier = Modifier.fillMaxWidth(), borderColor = roles.adminBorder) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "International Call Guard & Billing Protection",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = roles.adminAccent
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Allow Outbound International Calls & SMS", style = MaterialTheme.typography.bodyMedium)
                            Text("Blocks surprise international toll charges when disabled.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = allowIntl,
                            onCheckedChange = {
                                allowIntl = it
                                onUpdatePolicy(allowIntl, homePrefix)
                            },
                            modifier = Modifier.testTag("switch_allow_international")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = homePrefix,
                            onValueChange = { homePrefix = it },
                            label = { Text("Home Country Dial Code (e.g. +263, +1, +27)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f).testTag("input_home_prefix")
                        )
                        KioskSecondaryButton(
                            text = "Save Code",
                            onClick = { onUpdatePolicy(allowIntl, homePrefix) },
                            modifier = Modifier.testTag("btn_save_home_prefix")
                        )
                    }
                }
            }
        }

        // 3. Controlled Communications Destination Policy Card (Phase 3 Requirement)
        item {
            KioskInfoCard(modifier = Modifier.fillMaxWidth(), borderColor = roles.adminBorder) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Controlled Communications Destination Policy",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = roles.adminAccent
                    )
                    Text(
                        text = "Enforce corporate directory dialing. When disabled, employees can ONLY place calls and send messages to IT-approved Company Directory contacts, preventing dialer number bypass. When enabled, freeform numbers may be dialed but are audited as UNVERIFIED.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Allow Manual Destination Numbers (Dial Pad & Freeform SMS)",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (allowManual) "ENABLED • Employees can dial arbitrary numbers (Audited as Unverified)" else "DISABLED (Recommended) • Only Company Directory contacts can be called",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (allowManual) StatusWarningAmber else StatusVerifiedGreen
                            )
                        }
                        Switch(
                            checked = allowManual,
                            onCheckedChange = { checked ->
                                allowManual = checked
                                onToggleAllowManualNumbers(checked)
                            },
                            modifier = Modifier.testTag("switch_allow_manual_destinations")
                        )
                    }
                }
            }
        }
    }
}
