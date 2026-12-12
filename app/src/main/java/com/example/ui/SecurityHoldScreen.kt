package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.GppBad
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LockReset
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.PolicyConfigEntity
import com.example.data.SecurityHoldEntity
import com.example.reporting.PdfReportGenerator
import com.example.ui.components.ResponsiveLabelValueRow
import com.example.ui.theme.LocalKioskRoleColors
import com.example.ui.theme.StatusAlertCrimson

/**
 * WHAT THIS FILE DOES (EXPLAINED FOR A BEGINNER):
 * Imagine a bright red airport security gate that drops down if someone pulls out the company SIM
 * card or breaks an IT security rule (when IT has turned that Security Hold rule ON).
 *
 * - **Employees** see a clear, polite, non-technical notice (`DEVICE SECURITY HOLD`, what happened,
 *   Device ID, SIM Slot, Date/Time, and how to call IT Support) without exposing internal hashes
 *   or ICCID details, and they CANNOT swipe or press Back to dismiss it.
 * - **IT Administrators** can tap **"IT Administrator Review & Release"**, enter their encrypted
 *   IT Passphrase (or Emergency Offline Recovery Key), inspect the full incident details, check the
 *   acknowledgement box, write their investigation notes, and choose whether to **Restore Normal
 *   Kiosk Access** or **Keep Restricted Mode Active**!
 */
@Composable
fun SecurityHoldScreen(
    config: PolicyConfigEntity,
    hold: SecurityHoldEntity,
    onSubmitHoldReview: (
        adminIdentity: String,
        passphraseOrRecoveryKey: String,
        newPassphraseIfRecovery: String,
        useRecoveryKey: Boolean,
        acknowledgedIncident: Boolean,
        keepRestrictedMode: Boolean,
        releaseComments: String
    ) -> Unit,
    onOpenFullAdminConsole: () -> Unit
) {
    // Non-dismissible by employee Back button
    BackHandler(enabled = true) {
        /* Security Hold cannot be dismissed without IT authentication */
    }

    val roles = LocalKioskRoleColors.current
    var showReleaseDialog by rememberSaveable { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("security_hold_root"),
        color = Color(0xFF1A080B)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 620.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.GppBad,
                    contentDescription = "Device Security Hold Active",
                    tint = StatusAlertCrimson,
                    modifier = Modifier.size(64.dp)
                )

                Text(
                    text = stringResource(R.string.security_hold_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color.White,
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("security_hold_headline")
                )

                Text(
                    text = hold.publicReasonHeadline,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color(0xFFFCA5A5),
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center
                )

                Text(
                    text = "${stringResource(R.string.security_hold_restricted_sub)}\n${stringResource(R.string.security_hold_contact_it)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFE2E8F0),
                    textAlign = TextAlign.Center
                )

                // Employee-safe Incident Reference Card (no sensitive internal tokens/ICCIDs)
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.5.dp, StatusAlertCrimson, MaterialTheme.shapes.medium),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF2B1115))
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HoldMetaRow("Device ID", config.deviceId)
                        HoldMetaRow("Company", config.organizationName)
                        HoldMetaRow("Event Type", hold.triggerEventType)
                        HoldMetaRow("SIM Slot", hold.simSlotLabel)
                        HoldMetaRow(
                            "Event Date & Time",
                            PdfReportGenerator.formatFullTimestamp(hold.triggeredAtMs)
                        )
                        HoldMetaRow("Audit Reference", "Seq #${hold.sourceAuditSequence}")
                    }
                }

                // IT Support Contact Instruction Banner
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B))
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SupportAgent,
                            contentDescription = null,
                            tint = Color(0xFFFBBF24),
                            modifier = Modifier.size(26.dp)
                        )
                        Column {
                            Text(
                                text = "IT Support Instructions",
                                style = MaterialTheme.typography.titleSmall,
                                color = Color(0xFFFDE68A),
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = config.itSupportContactLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White
                            )
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))

                Button(
                    onClick = { showReleaseDialog = true },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = roles.adminButtonBg,
                        contentColor = roles.adminOnButton
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .testTag("open_hold_release_dialog_button")
                ) {
                    Icon(Icons.Filled.LockReset, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("IT Administrator Review & Release", fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = onOpenFullAdminConsole,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .border(1.dp, roles.adminBorder, MaterialTheme.shapes.small)
                        .testTag("hold_open_admin_console_button")
                ) {
                    Icon(
                        Icons.Filled.AdminPanelSettings,
                        contentDescription = null,
                        tint = roles.adminAccent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Open IT Admin Console (Diagnostics & Export)", color = roles.adminAccent)
                }
            }
        }
    }

    if (showReleaseDialog) {
        SecurityHoldReleaseDialog(
            hold = hold,
            onDismiss = { showReleaseDialog = false },
            onSubmit = { actor, secret, newPw, useRecovery, ack, keepRestricted, comments ->
                onSubmitHoldReview(actor, secret, newPw, useRecovery, ack, keepRestricted, comments)
            }
        )
    }
}

@Composable
private fun HoldMetaRow(label: String, value: String) {
    ResponsiveLabelValueRow(
        label = label,
        value = value,
        showDivider = true
    )
}

@Composable
private fun SecurityHoldReleaseDialog(
    hold: SecurityHoldEntity,
    onDismiss: () -> Unit,
    onSubmit: (
        adminIdentity: String,
        passphraseOrRecoveryKey: String,
        newPassphraseIfRecovery: String,
        useRecoveryKey: Boolean,
        acknowledgedIncident: Boolean,
        keepRestrictedMode: Boolean,
        releaseComments: String
    ) -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var adminIdentity by rememberSaveable { mutableStateOf("IT_ADMIN") }
    var useRecoveryKey by rememberSaveable { mutableStateOf(false) }
    var secretInput by rememberSaveable { mutableStateOf("") }
    var newPassphraseInput by rememberSaveable { mutableStateOf("") }
    var acknowledged by rememberSaveable { mutableStateOf(false) }
    var keepRestricted by rememberSaveable { mutableStateOf(false) }
    var releaseComments by rememberSaveable { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("security_hold_release_dialog"),
        icon = {
            Icon(
                imageVector = if (useRecoveryKey) Icons.Filled.Key else Icons.Filled.AdminPanelSettings,
                contentDescription = null,
                tint = roles.adminAccent
            )
        },
        title = {
            Text(
                text = "IT Security Hold Review & Release",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(roles.alertSurfaceCritical, MaterialTheme.shapes.small)
                        .padding(10.dp)
                ) {
                    Text(
                        text = "Trigger: ${hold.triggerEventType} (${hold.simSlotLabel})\nIncident Summary: ${hold.internalIncidentDetails}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                OutlinedTextField(
                    value = adminIdentity,
                    onValueChange = { adminIdentity = it },
                    label = { Text("Administrator ID / Name") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("hold_admin_identity_input")
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !useRecoveryKey,
                        onClick = { useRecoveryKey = false },
                        label = { Text("IT Passphrase") },
                        modifier = Modifier.testTag("hold_mode_passphrase_chip")
                    )
                    FilterChip(
                        selected = useRecoveryKey,
                        onClick = { useRecoveryKey = true },
                        label = { Text("Recovery Key") },
                        modifier = Modifier.testTag("hold_mode_recovery_chip")
                    )
                }

                OutlinedTextField(
                    value = secretInput,
                    onValueChange = { secretInput = it },
                    label = {
                        Text(if (useRecoveryKey) "16-Char Offline Recovery Key" else "IT Admin Passphrase")
                    },
                    singleLine = true,
                    visualTransformation = if (useRecoveryKey) {
                        androidx.compose.ui.text.input.VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("hold_secret_input")
                )

                if (useRecoveryKey) {
                    OutlinedTextField(
                        value = newPassphraseInput,
                        onValueChange = { newPassphraseInput = it },
                        label = { Text("New Admin Passphrase (8+ chars)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("hold_recovery_new_pw_input")
                    )
                }

                Text(
                    text = "Post-Review Device Mode:",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !keepRestricted,
                        onClick = { keepRestricted = false },
                        label = { Text("Restore Kiosk") },
                        modifier = Modifier.testTag("hold_decision_restore_chip")
                    )
                    FilterChip(
                        selected = keepRestricted,
                        onClick = { keepRestricted = true },
                        label = { Text("Keep Restricted") },
                        modifier = Modifier.testTag("hold_decision_restrict_chip")
                    )
                }

                OutlinedTextField(
                    value = releaseComments,
                    onValueChange = { releaseComments = it },
                    label = { Text("IT Release Reason / Investigation Notes") },
                    placeholder = { Text("e.g., Authorized SIM swap verified with Telecom desk") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("hold_release_comments_input")
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Checkbox(
                        checked = acknowledged,
                        onCheckedChange = { acknowledged = it },
                        modifier = Modifier.testTag("hold_acknowledge_checkbox")
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "I have reviewed and acknowledged this security incident.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSubmit(
                        adminIdentity,
                        secretInput,
                        newPassphraseInput,
                        useRecoveryKey,
                        acknowledged,
                        keepRestricted,
                        releaseComments
                    )
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = roles.adminButtonBg,
                    contentColor = roles.adminOnButton
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("submit_hold_release_button")
            ) {
                Text("Verify & Apply")
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Cancel")
            }
        }
    )
}
