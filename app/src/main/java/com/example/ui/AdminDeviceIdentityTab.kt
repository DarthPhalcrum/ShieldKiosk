package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.filled.Assignment
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import com.example.data.ItSimRegistrationEntity
import com.example.data.PolicyConfigEntity
import com.example.data.SimReplacementRecordEntity
import com.example.reporting.PdfReportGenerator
import com.example.telemetry.DeviceStatusManager
import com.example.telemetry.SimStatusManager
import com.example.ui.components.KioskInfoCard
import com.example.ui.components.KioskPrimaryButton
import com.example.ui.components.KioskSecondaryButton
import com.example.ui.components.KioskSectionHeader
import com.example.ui.components.KioskStatusBadge
import com.example.ui.components.ResponsiveLabelValueRow
import com.example.ui.theme.LocalKioskRoleColors
import com.example.ui.theme.StatusAlertCrimson
import com.example.ui.theme.StatusVerifiedGreen
import com.example.ui.theme.StatusWarningAmber

/**
 * WHAT THIS FILE DOES (EXPLAINED FOR A BEGINNER):
 * Implements the required:
 * IT ADMIN -> DEVICE MANAGEMENT -> DEVICE IDENTITY & SIM INVENTORY
 *
 * FEATURES (SECTIONS 4, 5, 6):
 * 1. **Complete Device Identification**: Displays Company Device ID, Model, Android OS, and
 *    Hardware Serial Number with transparent source tags:
 *    - "AUTOMATICALLY DETECTED" (read via Android framework APIs)
 *    - "IT-REGISTERED" (entered via authenticated IT override)
 *    - "UNVERIFIED" (restricted on Android 10+ without IT override)
 * 2. **Manual Serial & Asset Tag Override**: Authenticated IT dialog to assign verified serial
 *    number and asset tag when hardware APIs are restricted.
 * 3. **SIM Registration & Lifecycle Tracking**: Displays detected vs IT-registered telephone numbers,
 *    ICCID (SIM serial number), telecom carrier, and live SIM status.
 * 4. **SIM Replacement History**: Complete audit tracking when a SIM is replaced or renewed.
 *    Captures old SIM status (depleted, stolen, replaced, etc.), new SIM details, reason,
 *    admin identity, and timestamp without erasing previous records.
 * 5. **Dedicated Audit Report Trigger**: Prominent [ GENERATE DEVICE & SIM AUDIT REPORT ] button
 *    that creates a professional, structured PDF and CSV.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminDeviceIdentityTab(
    config: PolicyConfigEntity,
    liveSimSlots: List<SimStatusManager.ObservedSimSlot>,
    itRegisteredSims: List<ItSimRegistrationEntity>,
    simReplacements: List<SimReplacementRecordEntity>,
    hardwareInfo: DeviceStatusManager.HardwareIdentityInfo,
    adminIdentity: String,
    onUpdateDeviceIdentifiers: (serial: String, assetTag: String) -> Unit,
    onRegisterOrReplaceSim: (slotIndex: Int, slotLabel: String, number: String, iccid: String, carrier: String, status: String, reason: String, notes: String, oldSimStatus: String) -> Unit,
    onGenerateDeviceAuditReport: () -> Unit
) {
    val roles = LocalKioskRoleColors.current

    var showEditDeviceDialog by rememberSaveable { mutableStateOf(false) }
    var showRegisterSimDialog by rememberSaveable { mutableStateOf(false) }
    var selectedSlotForEdit by rememberSaveable { mutableIntStateOf(0) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp)
            .testTag("admin_device_identity_lazy_list"),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Top Action: Quick-Access Audit Report Banner
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 820.dp)
                    .border(1.5.dp, roles.adminBorder, RoundedCornerShape(12.dp))
                    .testTag("device_audit_report_banner"),
                colors = CardDefaults.cardColors(containerColor = roles.adminContainer)
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp)
                ) {
                    val isCompact = maxWidth < 460.dp
                    if (isCompact) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "DEVICE & SIM AUDIT REPORT",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = roles.adminOnContainer,
                                softWrap = true
                            )
                            Text(
                                text = "Generate a structured PDF and CSV audit report containing Sections A-E: Device ID, SIM assignments, replacement history, and security incidents.",
                                style = MaterialTheme.typography.bodySmall,
                                color = roles.adminOnContainer.copy(alpha = 0.85f),
                                softWrap = true
                            )
                            KioskPrimaryButton(
                                text = "GENERATE AUDIT REPORT",
                                onClick = onGenerateDeviceAuditReport,
                                icon = Icons.Filled.PictureAsPdf,
                                containerColor = roles.adminButtonBg,
                                contentColor = roles.adminOnButton,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("btn_generate_device_audit_report")
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "DEVICE & SIM AUDIT REPORT",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = roles.adminOnContainer,
                                    softWrap = true
                                )
                                Text(
                                    text = "Generate a structured PDF and CSV audit report containing Sections A-E: Device ID, SIM assignments, replacement history, and security incidents.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = roles.adminOnContainer.copy(alpha = 0.85f),
                                    softWrap = true
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            KioskPrimaryButton(
                                text = "GENERATE AUDIT REPORT",
                                onClick = onGenerateDeviceAuditReport,
                                icon = Icons.Filled.PictureAsPdf,
                                containerColor = roles.adminButtonBg,
                                contentColor = roles.adminOnButton,
                                modifier = Modifier.testTag("btn_generate_device_audit_report")
                            )
                        }
                    }
                }
            }
        }

        // Section 1: Physical Device Identification Card
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 820.dp)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                    .testTag("device_identity_card"),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val isCompact = maxWidth < 420.dp
                        if (isCompact) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.PhoneAndroid, contentDescription = null, tint = roles.adminAccent, modifier = Modifier.size(24.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Device Identification", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, softWrap = true)
                                }
                                OutlinedButton(
                                    onClick = { showEditDeviceDialog = true },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp).testTag("btn_edit_device_identifiers")
                                ) {
                                    Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Edit Serial / Asset Tag")
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f, fill = false)) {
                                    Icon(Icons.Filled.PhoneAndroid, contentDescription = null, tint = roles.adminAccent, modifier = Modifier.size(24.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Device Identification", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, softWrap = true)
                                }
                                Spacer(Modifier.width(8.dp))
                                OutlinedButton(
                                    onClick = { showEditDeviceDialog = true },
                                    modifier = Modifier.heightIn(min = 40.dp).testTag("btn_edit_device_identifiers")
                                ) {
                                    Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Edit Serial / Asset Tag")
                                }
                            }
                        }
                    }

                    HorizontalDivider()

                    // Identity Details Grid
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        IdentityFieldRow(label = "Company Device ID", value = config.deviceId, badge = "PRIMARY IDENTIFIER", badgeSeverity = "GREEN")
                        IdentityFieldRow(
                            label = "Hardware Serial Number",
                            value = hardwareInfo.effectiveSerial,
                            badge = hardwareInfo.serialSource,
                            badgeSeverity = if (hardwareInfo.serialSource == "IT-REGISTERED") "GREEN" else if (hardwareInfo.serialSource == "AUTOMATICALLY DETECTED") "BLUE" else "AMBER"
                        )
                        IdentityFieldRow(
                            label = "Corporate Asset Tag",
                            value = hardwareInfo.assetTag,
                            badge = hardwareInfo.assetTagSource,
                            badgeSeverity = if (hardwareInfo.assetTagSource == "IT-REGISTERED") "GREEN" else "GREY"
                        )
                        IdentityFieldRow(label = "Manufacturer & Model", value = "${hardwareInfo.manufacturer} ${hardwareInfo.model}")
                        IdentityFieldRow(label = "Operating System", value = "${hardwareInfo.androidVersion} (API ${hardwareInfo.sdkInt})")
                        IdentityFieldRow(label = "Assigned Organization", value = config.organizationName)
                        IdentityFieldRow(
                            label = "Device Operational Status",
                            value = config.kioskOperatingState,
                            badge = if (config.isDeviceRetired) "RETIRED" else if (config.isMaintenanceMode) "MAINTENANCE" else "ACTIVE",
                            badgeSeverity = if (config.isDeviceRetired) "GREY" else if (config.isMaintenanceMode) "AMBER" else "GREEN"
                        )
                    }
                }
            }
        }

        // Section 2: Current SIM Slot Assignments & Registration Card
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 820.dp)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                    .testTag("sim_assignments_card"),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val isCompact = maxWidth < 440.dp
                        if (isCompact) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.SimCard, contentDescription = null, tint = roles.utilityBorder, modifier = Modifier.size(24.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("SIM Slot Assignments & Registration", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, softWrap = true)
                                }
                                Button(
                                    onClick = {
                                        selectedSlotForEdit = 0
                                        showRegisterSimDialog = true
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = roles.adminButtonBg, contentColor = roles.adminOnButton),
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp).testTag("btn_open_register_sim_dialog")
                                ) {
                                    Icon(Icons.Filled.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Register / Replace SIM")
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f, fill = false)) {
                                    Icon(Icons.Filled.SimCard, contentDescription = null, tint = roles.utilityBorder, modifier = Modifier.size(24.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("SIM Slot Assignments & Registration", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, softWrap = true)
                                }
                                Spacer(Modifier.width(8.dp))
                                Button(
                                    onClick = {
                                        selectedSlotForEdit = 0
                                        showRegisterSimDialog = true
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = roles.adminButtonBg, contentColor = roles.adminOnButton),
                                    modifier = Modifier.heightIn(min = 40.dp).testTag("btn_open_register_sim_dialog")
                                ) {
                                    Icon(Icons.Filled.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Register / Replace SIM")
                                }
                            }
                        }
                    }

                    Text(
                        text = "Every physical modem SIM slot is monitored. Distinguishes automatically detected telephony values from authenticated IT-registered company records.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    HorizontalDivider()

                    if (liveSimSlots.isEmpty()) {
                        Text("No SIM slots detected by hardware modem.", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        liveSimSlots.forEach { slot ->
                            val regSim = itRegisteredSims.firstOrNull { it.slotIndex == slot.slotIndex }
                            SimSlotInventoryItem(
                                slot = slot,
                                registeredSim = regSim,
                                onEditSim = {
                                    selectedSlotForEdit = slot.slotIndex
                                    showRegisterSimDialog = true
                                }
                            )
                        }
                    }
                }
            }
        }

        // Section 3: Chronological SIM Replacement & Lifecycle History
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 820.dp)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                    .testTag("sim_replacement_history_card"),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.History, contentDescription = null, tint = roles.adminAccent, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "SIM Replacement & Lifecycle History (${simReplacements.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "Maintains a complete audit trail when data allocations are renewed, SIM cards are lost/stolen, or numbers are reassigned. Previous records are never overwritten.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    HorizontalDivider()

                    if (simReplacements.isEmpty()) {
                        Text(
                            text = "No SIM replacements recorded yet. Use [ Register / Replace SIM ] when swapping cards or updating data allocations.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            simReplacements.forEach { rec ->
                                SimReplacementRow(record = rec)
                            }
                        }
                    }
                }
            }
        }
    }

    // Dialog 1: Manual Device Identifiers Override
    if (showEditDeviceDialog) {
        var serialInput by rememberSaveable { mutableStateOf(config.manualDeviceSerial) }
        var assetTagInput by rememberSaveable { mutableStateOf(config.manualAssetTag) }

        AlertDialog(
            onDismissRequest = { showEditDeviceDialog = false },
            icon = { Icon(Icons.Filled.Edit, contentDescription = null, tint = roles.adminAccent) },
            title = { Text("Register Hardware Identifiers") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "On Android 10+, Google restricts access to the hardware serial number and IMEI. Enter your company's confirmed hardware serial number and asset tag to link this station.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = serialInput,
                        onValueChange = { serialInput = it },
                        label = { Text("Hardware Serial Number") },
                        placeholder = { Text("e.g. SN-892401824 or IMEI") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("input_manual_serial")
                    )
                    OutlinedTextField(
                        value = assetTagInput,
                        onValueChange = { assetTagInput = it },
                        label = { Text("Company Asset Tag") },
                        placeholder = { Text("e.g. AST-TPS-0042") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("input_manual_asset_tag")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onUpdateDeviceIdentifiers(serialInput, assetTagInput)
                        showEditDeviceDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = roles.adminButtonBg, contentColor = roles.adminOnButton),
                    modifier = Modifier.testTag("btn_save_device_identifiers")
                ) {
                    Text("Save Identifiers")
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditDeviceDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Dialog 2: Register or Replace SIM Card
    if (showRegisterSimDialog) {
        RegisterOrReplaceSimDialog(
            liveSimSlots = liveSimSlots,
            itRegisteredSims = itRegisteredSims,
            selectedSlotForEdit = selectedSlotForEdit,
            onDismiss = { showRegisterSimDialog = false },
            onSave = { slotIndex, slotLabel, number, iccid, carrier, status, reason, notes, oldSimStatus ->
                onRegisterOrReplaceSim(
                    slotIndex,
                    slotLabel,
                    number,
                    iccid,
                    carrier,
                    status,
                    reason,
                    notes,
                    oldSimStatus
                )
                showRegisterSimDialog = false
            }
        )
    }
}

private data class SimDialogFormDefaults(
    val number: String,
    val iccid: String,
    val carrier: String,
    val status: String,
    val notes: String
)

private fun buildSimDialogFormDefaults(
    slot: SimStatusManager.ObservedSimSlot?,
    reg: ItSimRegistrationEntity?
): SimDialogFormDefaults {
    val defaultCarrier = slot?.carrierName ?: "Econet"
    return SimDialogFormDefaults(
        number = reg?.registeredNumber.orEmpty(),
        iccid = reg?.iccid.orEmpty(),
        carrier = reg?.carrier?.ifBlank { defaultCarrier } ?: defaultCarrier,
        status = reg?.status?.ifBlank { "ACTIVE" } ?: "ACTIVE",
        notes = reg?.notes.orEmpty()
    )
}

@Composable
private fun RegisterOrReplaceSimDialog(
    liveSimSlots: List<SimStatusManager.ObservedSimSlot>,
    itRegisteredSims: List<ItSimRegistrationEntity>,
    selectedSlotForEdit: Int,
    onDismiss: () -> Unit,
    onSave: (
        slotIndex: Int,
        slotLabel: String,
        number: String,
        iccid: String,
        carrier: String,
        status: String,
        reason: String,
        notes: String,
        oldSimStatus: String
    ) -> Unit
) {
    val roles = LocalKioskRoleColors.current
    val initialSlot = liveSimSlots.firstOrNull { it.slotIndex == selectedSlotForEdit } ?: liveSimSlots.firstOrNull()
    val initialSlotIndex = initialSlot?.slotIndex ?: 0
    val initialDefaults = buildSimDialogFormDefaults(
        slot = initialSlot,
        reg = itRegisteredSims.firstOrNull { it.slotIndex == initialSlotIndex }
    )

    var slotIndexInput by rememberSaveable { mutableIntStateOf(initialSlotIndex) }
    var newNumberInput by rememberSaveable { mutableStateOf(initialDefaults.number) }
    var newIccidInput by rememberSaveable { mutableStateOf(initialDefaults.iccid) }
    var newCarrierInput by rememberSaveable { mutableStateOf(initialDefaults.carrier) }
    var oldStatusInput by rememberSaveable { mutableStateOf("REPLACED") }
    var newStatusInput by rememberSaveable { mutableStateOf(initialDefaults.status) }
    var reasonInput by rememberSaveable { mutableStateOf("") }
    var notesInput by rememberSaveable { mutableStateOf(initialDefaults.notes) }

    // Always resolve registration from the currently selected slot chip, not the initial dialog slot!
    val activeSlotReg = itRegisteredSims.firstOrNull { it.slotIndex == slotIndexInput }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.SwapHoriz, contentDescription = null, tint = roles.adminAccent) },
        title = { Text("Register / Replace SIM Card") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Registering a new SIM will record the replacement in the audit history while updating the active SIM for this slot.",
                    style = MaterialTheme.typography.bodySmall
                )

                // Slot selector
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    liveSimSlots.forEach { s ->
                        FilterChip(
                            selected = slotIndexInput == s.slotIndex,
                            onClick = {
                                slotIndexInput = s.slotIndex
                                val defaults = buildSimDialogFormDefaults(
                                    slot = s,
                                    reg = itRegisteredSims.firstOrNull { it.slotIndex == s.slotIndex }
                                )
                                newNumberInput = defaults.number
                                newIccidInput = defaults.iccid
                                newCarrierInput = defaults.carrier
                                newStatusInput = defaults.status
                                notesInput = defaults.notes
                                oldStatusInput = "REPLACED"
                                reasonInput = ""
                            },
                            label = { Text(s.slotLabel) },
                            modifier = Modifier.testTag("sim_dialog_slot_chip_${s.slotIndex}")
                        )
                    }
                }

                if (activeSlotReg != null) {
                    Text(
                        text = "Previous SIM: ${activeSlotReg.registeredNumber} (ICCID: ${activeSlotReg.iccid.ifBlank { "Unavailable" }})",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = roles.adminAccent
                    )
                    OutlinedTextField(
                        value = oldStatusInput,
                        onValueChange = { oldStatusInput = it },
                        label = { Text("Old SIM Status (e.g. REPLACED, DEPLETED, STOLEN)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("input_old_sim_status")
                    )
                }

                OutlinedTextField(
                    value = newNumberInput,
                    onValueChange = { newNumberInput = it },
                    label = { Text("New Registered Phone Number") },
                    placeholder = { Text("e.g. +263 77 123 4567") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("input_new_sim_number")
                )

                OutlinedTextField(
                    value = newIccidInput,
                    onValueChange = { newIccidInput = it.take(22) },
                    label = { Text("SIM Serial Number / ICCID (20 digits)") },
                    placeholder = { Text("e.g. 89263012345678901234") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("input_new_sim_iccid")
                )

                OutlinedTextField(
                    value = newCarrierInput,
                    onValueChange = { newCarrierInput = it },
                    label = { Text("Telecom Provider (Econet, NetOne, Telecel)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = reasonInput,
                    onValueChange = { reasonInput = it },
                    label = { Text("Reason for Replacement / Plan Renewal") },
                    placeholder = { Text("e.g. Monthly data renewed / Old SIM depleted") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("input_sim_replacement_reason")
                )

                OutlinedTextField(
                    value = notesInput,
                    onValueChange = { notesInput = it },
                    label = { Text("Billing / Account Notes") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val slotLabel = liveSimSlots.firstOrNull { it.slotIndex == slotIndexInput }?.slotLabel ?: "SIM SLOT ${slotIndexInput + 1}"
                    onSave(
                        slotIndexInput,
                        slotLabel,
                        newNumberInput,
                        newIccidInput,
                        newCarrierInput,
                        newStatusInput,
                        reasonInput,
                        notesInput,
                        if (activeSlotReg != null) oldStatusInput else ""
                    )
                },
                enabled = newNumberInput.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = roles.adminButtonBg, contentColor = roles.adminOnButton),
                modifier = Modifier.testTag("btn_save_sim_registration")
            ) {
                Text("Save SIM Record")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun IdentityFieldRow(
    label: String,
    value: String,
    badge: String? = null,
    badgeSeverity: String = "GREY"
) {
    ResponsiveLabelValueRow(
        label = label,
        value = value,
        badge = badge,
        badgeSeverity = badgeSeverity
    )
}

@Composable
private fun SimSlotInventoryItem(
    slot: SimStatusManager.ObservedSimSlot,
    registeredSim: ItSimRegistrationEntity?,
    onEditSim: () -> Unit
) {
    val roles = LocalKioskRoleColors.current

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, roles.utilityBorder.copy(alpha = 0.5f), RoundedCornerShape(8.dp)),
        colors = CardDefaults.cardColors(containerColor = roles.utilityContainer.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val isCompact = maxWidth < 360.dp
                if (isCompact) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = slot.slotLabel,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            KioskStatusBadge(
                                label = if (slot.isSimPresent) "SIM PRESENT" else "NO SIM CARD",
                                severity = if (slot.isSimPresent) "GREEN" else "GREY"
                            )
                        }
                        TextButton(onClick = onEditSim, modifier = Modifier.align(Alignment.End)) {
                            Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Edit / Swap")
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = slot.slotLabel,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.width(8.dp))
                            KioskStatusBadge(
                                label = if (slot.isSimPresent) "SIM PRESENT" else "NO SIM CARD",
                                severity = if (slot.isSimPresent) "GREEN" else "GREY"
                            )
                        }
                        TextButton(onClick = onEditSim) {
                            Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Edit / Swap")
                        }
                    }
                }
            }

            HorizontalDivider()

            ResponsiveLabelValueRow(
                label = "Telecom Provider",
                value = slot.carrierName.ifBlank { registeredSim?.carrier ?: "Unavailable" }
            )

            ResponsiveLabelValueRow(
                label = "Detected Phone Number",
                value = slot.phoneNumberLabel
            )

            ResponsiveLabelValueRow(
                label = "IT-Registered Number",
                value = registeredSim?.registeredNumber ?: "Not Registered",
                valueColor = if (registeredSim != null) StatusVerifiedGreen else StatusWarningAmber
            )

            ResponsiveLabelValueRow(
                label = "SIM Serial Number (ICCID)",
                value = registeredSim?.iccid?.ifBlank { slot.simIdentifierLabel } ?: slot.simIdentifierLabel,
                isMonospaceValue = true
            )

            ResponsiveLabelValueRow(
                label = "SIM Status",
                value = registeredSim?.status ?: if (slot.isSimPresent) "ACTIVE" else "NO_SIM",
                badge = registeredSim?.status ?: if (slot.isSimPresent) "ACTIVE" else "NO_SIM",
                badgeSeverity = if (registeredSim?.status == "DEPLETED" || registeredSim?.status == "STOLEN") "RED" else if (slot.isSimPresent) "GREEN" else "GREY"
            )

            if (registeredSim != null && registeredSim.notes.isNotBlank()) {
                Text(
                    text = "• Notes: ${registeredSim.notes}",
                    style = MaterialTheme.typography.labelSmall,
                    color = roles.adminAccent,
                    softWrap = true
                )
            }
        }
    }
}

@Composable
private fun SimReplacementRow(record: SimReplacementRecordEntity) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val isCompact = maxWidth < 360.dp
                if (isCompact) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "${record.slotLabel} • ${PdfReportGenerator.formatFullTimestamp(record.replacedAtMs)}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            softWrap = true
                        )
                        KioskStatusBadge(label = record.oldSimStatus, severity = "AMBER")
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${record.slotLabel} • ${PdfReportGenerator.formatFullTimestamp(record.replacedAtMs)}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            softWrap = true,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(Modifier.width(8.dp))
                        KioskStatusBadge(label = record.oldSimStatus, severity = "AMBER")
                    }
                }
            }

            Text(
                text = "Old: ${record.oldPhoneNumber} (${record.oldCarrier}) -> New: ${record.newPhoneNumber} (${record.newCarrier})",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                softWrap = true
            )

            if (record.newIccid.isNotBlank()) {
                Text(
                    text = "New ICCID: ${record.newIccid}",
                    style = MaterialTheme.typography.labelSmall,
                    softWrap = true
                )
            }

            Text(
                text = "Reason: ${record.reason} • By Admin: ${record.adminIdentity}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                softWrap = true
            )
        }
    }
}
