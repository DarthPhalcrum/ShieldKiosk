package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.CommunicationAuditEntity
import com.example.data.PolicyConfigEntity
import com.example.reporting.PdfReportGenerator
import com.example.telemetry.CommunicationAuditManager
import com.example.ui.theme.LocalKioskRoleColors
import com.example.ui.theme.StatusAlertCrimson
import com.example.ui.theme.StatusVerifiedGreen
import com.example.ui.theme.StatusWarningAmber

/**
 * WHAT THIS FILE DOES (EXPLAINED FOR A BEGINNER):
 * Imagine a hotel desk phone that checks whether you are dialing a local friend or an expensive
 * international country BEFORE connecting the call!
 *
 * 1. `KioskManagedCommunicationDialog`: Shown when an employee taps **Calls** or **Messages** on the
 *    Kiosk Dashboard. It gives a clean touch keypad, shows live whether the typed number is
 *    **DOMESTIC**, **INTERNATIONAL** (compared against IT's `homeCountryDialCode`, e.g. `+1` or `+27`),
 *    or **EMERGENCY**, blocks unauthorized international calls before any money is spent, and logs
 *    outbound metadata into ShieldKiosk's permanent SQLite database so deleting a call later inside
 *    Android's Phone app CANNOT erase the record!
 * 2. `AdminCommunicationAuditTab`: Shown ONLY to authenticated IT/HR Administrators inside the Admin
 *    Console (every visit is logged as `COMMUNICATION_AUDIT_ACCESSED`). It lets IT configure the
 *    Home Country Dial Code and International Call switch, explains honestly why Android sandboxes
 *    system CallLog deletions (and how to match our SIM/timestamp ledger with Carrier CDR bills),
 *    and filters Domestic vs. International communication logs.
 *
 * PRIVACY & PLAY COMPLIANCE:
 * Never records voice audio, never reads SMS message words, and never requests spyware permissions.
 */

@Composable
fun KioskManagedCommunicationDialog(
    communicationType: String, // "CALL" or "SMS"
    config: PolicyConfigEntity,
    commManager: CommunicationAuditManager,
    primarySimSlotLabel: String,
    carrierName: String,
    onSubmitNumber: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var numberInput by rememberSaveable { mutableStateOf("") }

    val sanitized = remember(numberInput) { commManager.sanitizePhoneNumber(numberInput) }
    val classification = remember(sanitized, config.homeCountryDialCode) {
        if (sanitized.length >= 3) {
            commManager.classifyDestinationNumber(sanitized, config.homeCountryDialCode)
        } else {
            null
        }
    }
    val willBlockInternational =
        classification == CommunicationAuditManager.NumberClassification.INTERNATIONAL &&
            !config.allowInternationalCalls

    val isSms = communicationType == "SMS"

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (isSms) Icons.AutoMirrored.Filled.Message else Icons.Filled.Call,
                    contentDescription = null,
                    tint = roles.utilityIconAndBadge,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (isSms) "Managed Kiosk SMS Pad" else "Managed Kiosk Dial Pad",
                    style = MaterialTheme.typography.titleLarge
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Active SIM: $primarySimSlotLabel ($carrierName) • Home Prefix: ${config.homeCountryDialCode}. Outbound number & SIM metadata are logged per Company Device Policy (no audio or SMS text is recorded).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = numberInput,
                    onValueChange = { numberInput = it.take(24) },
                    label = { Text("Destination Phone Number") },
                    placeholder = { Text("e.g. 5551234567 or ${config.homeCountryDialCode}...") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    trailingIcon = {
                        if (numberInput.isNotEmpty()) {
                            IconButton(
                                onClick = { numberInput = numberInput.dropLast(1) },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Backspace,
                                    contentDescription = "Delete last digit"
                                )
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("managed_comm_number_input")
                )

                if (classification != null) {
                    val badgeColor = when {
                        classification == CommunicationAuditManager.NumberClassification.EMERGENCY ->
                            StatusVerifiedGreen
                        willBlockInternational -> StatusAlertCrimson
                        classification == CommunicationAuditManager.NumberClassification.INTERNATIONAL ->
                            StatusWarningAmber
                        else -> StatusVerifiedGreen
                    }
                    val statusLabel = when {
                        classification == CommunicationAuditManager.NumberClassification.EMERGENCY ->
                            "EMERGENCY NUMBER • Always Permitted"
                        willBlockInternational ->
                            "INTERNATIONAL (${sanitized}) • BLOCKED BY IT POLICY"
                        classification == CommunicationAuditManager.NumberClassification.INTERNATIONAL ->
                            "INTERNATIONAL (${sanitized}) • Flagged for IT Audit"
                        else ->
                            "DOMESTIC (${config.homeCountryDialCode}) • Permitted"
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(badgeColor.copy(alpha = 0.16f))
                            .border(1.dp, badgeColor, MaterialTheme.shapes.small)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .testTag("managed_comm_classification_badge")
                    ) {
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = badgeColor,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Compact, accessible 4x3 keypad (48dp minimum touch targets)
                val rows = listOf(
                    listOf("1", "2", "3"),
                    listOf("4", "5", "6"),
                    listOf("7", "8", "9"),
                    listOf("+", "0", "#")
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    rows.forEach { rowKeys ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            rowKeys.forEach { key ->
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .clip(MaterialTheme.shapes.small)
                                        .background(roles.utilityContainer)
                                        .border(1.dp, roles.utilityBorder, MaterialTheme.shapes.small)
                                        .clickable {
                                            if (numberInput.length < 24) {
                                                numberInput += key
                                            }
                                        }
                                        .testTag("dial_key_$key"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = key,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = roles.utilityOnContainer,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmitNumber(numberInput) },
                enabled = sanitized.length >= 3,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (willBlockInternational) StatusAlertCrimson else roles.utilityBorder,
                    contentColor = Color.White
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("managed_comm_submit_button")
            ) {
                Text(
                    text = when {
                        willBlockInternational -> "Blocked (Log Attempt)"
                        isSms -> "Compose SMS"
                        else -> "Open Dialer"
                    }
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun AdminCommunicationAuditTab(
    config: PolicyConfigEntity,
    logs: List<CommunicationAuditEntity>,
    onUpdateInternationalPolicy: (allowInternational: Boolean, homeDialCode: String) -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var homePrefixInput by rememberSaveable(config.homeCountryDialCode) {
        mutableStateOf(config.homeCountryDialCode)
    }
    var showInternationalOnly by rememberSaveable { mutableStateOf(false) }

    val filteredLogs = remember(logs, showInternationalOnly) {
        if (showInternationalOnly) {
            logs.filter { it.classification == "INTERNATIONAL" }
        } else {
            logs
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 760.dp)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. International Call Guard & Home Country Prefix Policy Card
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, roles.adminBorder, MaterialTheme.shapes.medium),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.Public,
                            contentDescription = null,
                            tint = roles.adminAccent,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "International Call Guard & Billing Policy",
                            style = MaterialTheme.typography.titleLarge,
                            color = roles.adminAccent
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Allow Outbound International Calls & SMS",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "Keep OFF (default) to block surprise $300 international bills from foreign '+' or '00' prefixes.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = config.allowInternationalCalls,
                            onCheckedChange = { allow ->
                                val cleanCode = normalizeDialPrefix(homePrefixInput)
                                onUpdateInternationalPolicy(allow, cleanCode)
                            },
                            modifier = Modifier.testTag("switch_international_calls")
                        )
                    }

                    HorizontalDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = homePrefixInput,
                            onValueChange = { homePrefixInput = it.take(6) },
                            label = { Text("Home Country Code (e.g. +1, +27, +44)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("input_home_dial_code")
                        )
                        OutlinedButton(
                            onClick = {
                                val cleanCode = normalizeDialPrefix(homePrefixInput)
                                homePrefixInput = cleanCode
                                onUpdateInternationalPolicy(config.allowInternationalCalls, cleanCode)
                            },
                            modifier = Modifier
                                .heightIn(min = 52.dp)
                                .testTag("save_home_dial_code_button")
                        ) {
                            Text("Save Code", maxLines = 1)
                        }
                    }
                }
            }
        }

        // 2. Honest Carrier CDR & Deleted Call Log Disclosure Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = roles.adminContainer)
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.Security,
                            contentDescription = null,
                            tint = roles.adminAccent,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Carrier CDR Reconciliation & Deleted System Logs Notice",
                            style = MaterialTheme.typography.titleSmall,
                            color = roles.adminOnContainer,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = CommunicationAuditManager.DELETED_RECORDS_TECHNICAL_DISCLOSURE,
                        style = MaterialTheme.typography.bodySmall,
                        color = roles.adminOnContainer.copy(alpha = 0.9f)
                    )
                }
            }
        }

        // 3. Filter Row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Communication Ledger (${filteredLogs.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = roles.adminAccent
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !showInternationalOnly,
                        onClick = { showInternationalOnly = false },
                        label = { Text("All (${logs.size})") },
                        modifier = Modifier.testTag("comm_filter_all")
                    )
                    FilterChip(
                        selected = showInternationalOnly,
                        onClick = { showInternationalOnly = true },
                        label = { Text("International Only") },
                        modifier = Modifier.testTag("comm_filter_international")
                    )
                }
            }
        }

        if (filteredLogs.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Text(
                        text = if (showInternationalOnly) {
                            "No international call or SMS attempts recorded on this device."
                        } else {
                            "No kiosk-initiated call or SMS events recorded yet."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        } else {
            items(filteredLogs, key = { it.id }) { item ->
                val isIntl = item.classification == "INTERNATIONAL"
                val isBlocked = item.policyOutcome != "ALLOWED"
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isBlocked || isIntl) {
                            roles.alertSurfaceCritical
                        } else {
                            MaterialTheme.colorScheme.surface
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = if (isBlocked) Icons.Filled.Warning else Icons.Filled.SimCard,
                                    contentDescription = null,
                                    tint = if (isBlocked) StatusAlertCrimson else roles.adminAccent,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "${item.communicationType} -> ${item.destinationNumber}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = "${item.classification} • ${item.policyOutcome}",
                                style = MaterialTheme.typography.labelSmall,
                                color = when {
                                    isBlocked -> StatusAlertCrimson
                                    isIntl -> StatusWarningAmber
                                    else -> StatusVerifiedGreen
                                },
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = "${PdfReportGenerator.formatFullTimestamp(item.initiatedAtMs)} • ${item.simSlot} (${item.carrierName})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Line: ${item.associatedLineNumber} • Duration: ${item.durationSeconds}s • Audit Seq #${item.linkedAuditSequence}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }
}

private fun normalizeDialPrefix(raw: String): String {
    val digits = raw.filter { it.isDigit() }
    return if (digits.isBlank()) "+1" else "+$digits"
}
