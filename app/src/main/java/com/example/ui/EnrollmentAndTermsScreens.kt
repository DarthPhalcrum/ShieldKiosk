package com.example.ui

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Policy
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.PolicyConfigEntity
import com.example.telemetry.DataUsageManager
import com.example.ui.theme.LocalKioskRoleColors

/**
 * WHAT THIS FILE DOES:
 * Implements the two mandatory security & transparency gates before any employee uses the kiosk:
 * 1. `FirstTimeEnrollmentScreen` (Amber-Gold IT Authority accents): Sets Device ID, Company Name,
 *    Monthly Data Cap, and encrypted IT Admin Passphrase—and generates a one-time Recovery Key.
 * 2. `TermsAndPrivacyScreen`: Displays a plain-language Company Device-Use & Privacy Notice
 *    requiring explicit acknowledgement before entering the Kiosk Dashboard.
 *
 * WHY WE NEED IT:
 * Tuned with concise labels and flexible `heightIn(min = ...)` boxes so all text fits cleanly
 * inside every input box and button in both Dark Mode (Default) and Light Mode.
 *
 * WHICH COMPONENTS USE IT:
 * Rendered by `MainActivity` whenever enrollment or notice acknowledgement is pending.
 *
 * IMPORTANT LIMITATIONS:
 * Includes a legal-review notice reminding organizations to review workplace disclosures with counsel.
 *
 * SENSITIVE INFORMATION:
 * Collects initial admin passphrase in UI state only until hashed via `AdminAuthenticationManager`.
 */

@Composable
fun FirstTimeEnrollmentScreen(
    statusMessage: String?,
    isErrorMessage: Boolean,
    onCompleteEnrollment: (
        deviceId: String,
        orgName: String,
        thresholdGb: String,
        passphrase: String,
        confirmPassphrase: String
    ) -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var deviceId by rememberSaveable { mutableStateOf("TPS1248") }
    var orgName by rememberSaveable { mutableStateOf("Acme Field Operations") }
    var thresholdGb by rememberSaveable { mutableStateOf("2.0") }
    var passphrase by rememberSaveable { mutableStateOf("") }
    var confirmPassphrase by rememberSaveable { mutableStateOf("") }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 580.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.AdminPanelSettings,
                        contentDescription = "IT Enrollment",
                        tint = roles.adminAccent,
                        modifier = Modifier.size(34.dp)
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.enrollment_title),
                            style = MaterialTheme.typography.headlineMedium,
                            color = roles.adminAccent
                        )
                        Text(
                            text = "POS Kiosk Lock • Keystore Encrypted",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.enrollment_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (!statusMessage.isNullOrBlank()) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (isErrorMessage) {
                                MaterialTheme.colorScheme.errorContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = statusMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isErrorMessage) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, roles.adminBorder, MaterialTheme.shapes.medium),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedTextField(
                            value = deviceId,
                            onValueChange = { deviceId = it },
                            label = { Text(stringResource(R.string.label_device_id)) },
                            supportingText = { Text("Unique ID (e.g., TPS1248)") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("enroll_device_id_input")
                        )

                        OutlinedTextField(
                            value = orgName,
                            onValueChange = { orgName = it },
                            label = { Text(stringResource(R.string.label_org_name)) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("enroll_org_name_input")
                        )

                        OutlinedTextField(
                            value = thresholdGb,
                            onValueChange = { thresholdGb = it },
                            label = { Text("Monthly Data Cap (GB)") },
                            supportingText = { Text("1.0 GB = 1,000,000,000 bytes") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("enroll_threshold_input")
                        )

                        HorizontalDivider()

                        OutlinedTextField(
                            value = passphrase,
                            onValueChange = { passphrase = it },
                            label = { Text(stringResource(R.string.label_admin_passphrase)) },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("enroll_passphrase_input")
                        )

                        OutlinedTextField(
                            value = confirmPassphrase,
                            onValueChange = { confirmPassphrase = it },
                            label = { Text(stringResource(R.string.label_confirm_passphrase)) },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("enroll_confirm_passphrase_input")
                        )

                        Button(
                            onClick = {
                                onCompleteEnrollment(
                                    deviceId,
                                    orgName,
                                    thresholdGb,
                                    passphrase,
                                    confirmPassphrase
                                )
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = roles.adminButtonBg,
                                contentColor = roles.adminOnButton
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .testTag("complete_enrollment_button")
                        ) {
                            Icon(Icons.Filled.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.btn_complete_enrollment))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RecoveryKeyDisclosureDialog(
    recoveryKey: String,
    deviceId: String,
    onConfirmSaved: () -> Unit
) {
    val roles = LocalKioskRoleColors.current
    AlertDialog(
        onDismissRequest = { /* Must explicitly confirm saving key */ },
        icon = {
            Icon(
                imageVector = Icons.Filled.Key,
                contentDescription = "IT Recovery Key",
                tint = roles.adminAccent
            )
        },
        title = { Text("One-Time IT Recovery Key") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Save this key for device $deviceId in your IT vault. It is hashed now and will NOT be shown again:",
                    style = MaterialTheme.typography.bodyMedium
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(roles.adminContainer, MaterialTheme.shapes.small)
                        .border(1.dp, roles.adminBorder, MaterialTheme.shapes.small)
                        .padding(12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = recoveryKey,
                        style = MaterialTheme.typography.titleLarge,
                        color = roles.adminOnContainer,
                        modifier = Modifier.testTag("generated_recovery_key_text")
                    )
                }
                Text(
                    "Only your IT Passphrase or this Recovery Key can unlock Admin Settings or deactivate POS Kiosk mode.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirmSaved,
                colors = ButtonDefaults.buttonColors(
                    containerColor = roles.adminButtonBg,
                    contentColor = roles.adminOnButton
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("confirm_recovery_key_saved_button")
            ) {
                Text("I Saved This Key")
            }
        }
    )
}

@Composable
fun TermsAndPrivacyScreen(
    config: PolicyConfigEntity,
    onAcceptNotice: () -> Unit,
    onOpenAdminConsole: () -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var checked by rememberSaveable { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 620.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Policy,
                        contentDescription = "Policy Notice",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(30.dp)
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.terms_title),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "${config.organizationName} • ${config.deviceId} • v${config.requiredNoticeVersion}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(roles.alertSurfaceWarning, MaterialTheme.shapes.medium)
                        .border(1.dp, roles.alertAccentWarning, MaterialTheme.shapes.medium)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.Warning,
                            contentDescription = null,
                            tint = roles.alertAccentWarning,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Compliance & Legal Review Notice",
                            style = MaterialTheme.typography.titleMedium,
                            color = roles.alertAccentWarning
                        )
                    }
                    Text(
                        text = "This template describes technical device behavior accurately, is not legal advice, and must be reviewed by qualified counsel before production rollout.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        DisclosureBullet(
                            title = "1. Managed POS / Kiosk Device",
                            body = "Device ${config.deviceId} is operated by ${config.organizationName}. ShieldKiosk stays active across restarts until an authorized IT Admin Logout."
                        )
                        DisclosureBullet(
                            title = "2. Color-Coded Utilities & Functions",
                            body = "Green buttons provide Daily Utilities (Calls, Messages, Calculator, Calendar, Alarm); Blue buttons provide IT-permitted Device Functions; Amber buttons are reserved for IT Admins."
                        )
                        DisclosureBullet(
                            title = "3. Operational Events Logged",
                            body = "Logs setup, policy updates, app/feature launches, connectivity changes, reboots, clock changes, admin logins/logouts, and PDF exports."
                        )
                        DisclosureBullet(
                            title = "4. Multi-Slot SIM & Per-App Data Byte Attribution",
                            body = "Monitors all physical SIM slots (presence, carrier, removal/swap) and measures aggregate + per-application Mobile/Wi-Fi/Hotspot byte volumes against a ${DataUsageManager.formatDecimalBytes(config.monthlyDataThresholdBytes)} cap. Never inspects URLs, websites visited, videos watched, search history, SMS text, or call audio."
                        )
                        DisclosureBullet(
                            title = "5. Policy Alerts & IT Security Holds",
                            body = "When configured by IT policy, unauthorized SIM changes, data cap overages, or policy violations record an audit alert and may place the device on an IT Security Hold pending administrator review."
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.medium)
                        .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium)
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = checked,
                        onCheckedChange = { checked = it },
                        modifier = Modifier.testTag("terms_acknowledge_checkbox")
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.terms_acknowledge_checkbox),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }

                Button(
                    onClick = onAcceptNotice,
                    enabled = checked,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .testTag("accept_terms_button")
                ) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.btn_accept_terms))
                }

                OutlinedButton(
                    onClick = onOpenAdminConsole,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .heightIn(min = 48.dp)
                        .border(1.dp, roles.adminBorder, MaterialTheme.shapes.small)
                        .testTag("terms_it_admin_button")
                ) {
                    Icon(
                        Icons.Filled.AdminPanelSettings,
                        contentDescription = null,
                        tint = roles.adminAccent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("IT Admin Access", color = roles.adminAccent)
                }
            }
        }
    }
}

@Composable
private fun DisclosureBullet(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
