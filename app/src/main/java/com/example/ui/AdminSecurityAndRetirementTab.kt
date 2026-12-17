package com.example.ui

import android.app.Activity
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SettingsBrightness
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.PolicyConfigEntity
import com.example.reporting.PdfReportGenerator
import com.example.security.CrashRecoveryManager
import com.example.ui.theme.LocalKioskRoleColors
import com.example.ui.theme.StatusAlertCrimson
import com.example.ui.theme.StatusVerifiedGreen

/**
 * WHAT THIS FILE DOES (EXPLAINED FOR A BEGINNER):
 * Think of this tab as the **Master Vault Room** inside the IT Admin Console! Regular employees can
 * NEVER reach this screen because it requires unlocking the Admin Console first, AND dangerous
 * actions ask the IT Administrator to re-type their password a second time just to be extra safe.
 *
 * Here, an authenticated IT Administrator can:
 * 1. **Choose Display Appearance (`DARK` Default, `LIGHT`, or `SYSTEM`)** — persisted in SQLite so
 *    restarting the phone keeps the chosen theme without resetting any security rules!
 * 2. **Change the IT Admin Passphrase** (Section 10) — verifies the old password first, checks that
 *    the new password has 8+ characters plus a letter and number/symbol, encrypts it with a brand-new
 *    Android Keystore AES-GCM key, and logs `ADMIN_PASSWORD_CHANGED`.
 * 3. **Inspect Crash-Loop Circuit Breaker & StrictMode Diagnostics** (Section 9) — shows recent
 *    crash counts, lets IT reset the 3-crashes-in-60s safety pause, and toggles `StrictMode` logs.
 * 4. **Temporary Maintenance Mode & Emergency Recovery Guide** (Section 11A, 11B, 11C) — temporarily
 *    lifts Kiosk lock so a technician can service Wi-Fi/OS updates, then reactivates Kiosk Mode in
 *    one tap!
 * 5. **Permanent Device Retirement / Decommissioning** (Section 11D) — when a phone is being sold,
 *    reassigned, or sent for repair, IT re-enters the admin password, types the exact Device ID
 *    (e.g., `TPS1248`), checks the confirmation box, and permanently removes all kiosk locks,
 *    clears workspace document photos, and releases Device Owner / Device Admin control!
 */

@Composable
fun AdminSecurityAndRetirementTab(
    config: PolicyConfigEntity,
    crashDiagnostics: CrashRecoveryManager.CrashDiagnosticsSnapshot?,
    onSelectThemeMode: (String) -> Unit,
    onUpdateSecurityHoldPolicy: (
        holdOnSimRemoval: Boolean,
        holdOnSimReplacement: Boolean,
        holdOnDataThreshold: Boolean,
        holdOnUnapprovedApp: Boolean,
        holdOnOtherSecurityEvents: Boolean,
        itSupportLabel: String
    ) -> Unit = { _, _, _, _, _, _ -> },
    onChangeAdminPassword: (currentPw: String, newPw: String, confirmPw: String) -> Unit,
    onStartTemporaryMaintenance: (Activity?, confirmPw: String) -> Unit,
    onReactivateKioskMode: (Activity?) -> Unit,
    onViewEmergencyRecoveryGuide: () -> Unit,
    onExportFinalPdfBeforeRetire: () -> Unit,
    onRetireDevicePermanently: (Activity?, confirmPw: String, typedDeviceId: String, confirmedBox: Boolean) -> Unit,
    onResetCrashBreaker: () -> Unit,
    onToggleStrictMode: (Boolean) -> Unit
) {
    val roles = LocalKioskRoleColors.current
    val activity = LocalContext.current as? Activity

    // Security Hold support contact state
    var holdSupportLabel by rememberSaveable(config.itSupportContactLabel) {
        mutableStateOf(config.itSupportContactLabel)
    }

    // Password change state
    var currentPw by rememberSaveable { mutableStateOf("") }
    var newPw by rememberSaveable { mutableStateOf("") }
    var confirmPw by rememberSaveable { mutableStateOf("") }

    // Maintenance & Recovery state
    var maintenanceConfirmPw by rememberSaveable { mutableStateOf("") }
    var showRecoveryGuide by rememberSaveable { mutableStateOf(false) }

    // Permanent Device Retirement state
    var retireConfirmPw by rememberSaveable { mutableStateOf("") }
    var retireTypedDeviceId by rememberSaveable { mutableStateOf("") }
    var retireChecked by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 760.dp)
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // ==================== 0. SECURITY HOLD POLICY (SECTION 3.2 — ALL OFF BY DEFAULT) ====================
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.5.dp, roles.adminBorder, MaterialTheme.shapes.medium),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Security, contentDescription = null, tint = roles.adminAccent)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Security Hold Policy (Automatic Triggers)",
                        style = MaterialTheme.typography.titleLarge,
                        color = roles.adminAccent
                    )
                }
                Text(
                    text = "All triggers are OFF by default (events log & alert IT without locking out the user). When enabled below, matching events place a persistent 'DEVICE SECURITY HOLD' screen across restarts until released via IT Passphrase or Recovery Key — WITHOUT auto-enabling POS Shield Layer 3 LockTask if Layer 3 is OFF.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HoldTriggerSwitchRow(
                    label = "Hold Device on SIM Removal",
                    checked = config.holdOnSimRemoval,
                    tag = "switch_hold_sim_removal"
                ) { enabled ->
                    onUpdateSecurityHoldPolicy(
                        enabled,
                        config.holdOnSimReplacement,
                        config.holdOnDataThreshold,
                        config.holdOnUnapprovedApp,
                        config.holdOnOtherSecurityEvents,
                        holdSupportLabel
                    )
                }
                HoldTriggerSwitchRow(
                    label = "Hold Device on SIM Replacement / Swap",
                    checked = config.holdOnSimReplacement,
                    tag = "switch_hold_sim_replacement"
                ) { enabled ->
                    onUpdateSecurityHoldPolicy(
                        config.holdOnSimRemoval,
                        enabled,
                        config.holdOnDataThreshold,
                        config.holdOnUnapprovedApp,
                        config.holdOnOtherSecurityEvents,
                        holdSupportLabel
                    )
                }
                HoldTriggerSwitchRow(
                    label = "Hold Device When Monthly Data Threshold Exceeded",
                    checked = config.holdOnDataThreshold,
                    tag = "switch_hold_data_threshold"
                ) { enabled ->
                    onUpdateSecurityHoldPolicy(
                        config.holdOnSimRemoval,
                        config.holdOnSimReplacement,
                        enabled,
                        config.holdOnUnapprovedApp,
                        config.holdOnOtherSecurityEvents,
                        holdSupportLabel
                    )
                }
                HoldTriggerSwitchRow(
                    label = "Hold Device on Unapproved App Launch Attempt",
                    checked = config.holdOnUnapprovedApp,
                    tag = "switch_hold_unapproved_app"
                ) { enabled ->
                    onUpdateSecurityHoldPolicy(
                        config.holdOnSimRemoval,
                        config.holdOnSimReplacement,
                        config.holdOnDataThreshold,
                        enabled,
                        config.holdOnOtherSecurityEvents,
                        holdSupportLabel
                    )
                }
                HoldTriggerSwitchRow(
                    label = "Hold Device on Other Policy / Lockout Violations",
                    checked = config.holdOnOtherSecurityEvents,
                    tag = "switch_hold_other_security"
                ) { enabled ->
                    onUpdateSecurityHoldPolicy(
                        config.holdOnSimRemoval,
                        config.holdOnSimReplacement,
                        config.holdOnDataThreshold,
                        config.holdOnUnapprovedApp,
                        enabled,
                        holdSupportLabel
                    )
                }

                OutlinedTextField(
                    value = holdSupportLabel,
                    onValueChange = { holdSupportLabel = it },
                    label = { Text("IT Support Contact Shown on Hold Screen") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("hold_support_contact_input")
                )

                Button(
                    onClick = {
                        onUpdateSecurityHoldPolicy(
                            config.holdOnSimRemoval,
                            config.holdOnSimReplacement,
                            config.holdOnDataThreshold,
                            config.holdOnUnapprovedApp,
                            config.holdOnOtherSecurityEvents,
                            holdSupportLabel
                        )
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = roles.adminButtonBg,
                        contentColor = roles.adminOnButton
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("save_hold_support_contact_button")
                ) {
                    Text("Save Security Hold Contact")
                }
            }
        }

        // ==================== 1. 3-MODE APPEARANCE (DARK DEFAULT / LIGHT / SYSTEM) ====================
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, roles.adminBorder, MaterialTheme.shapes.medium),
            colors = CardDefaults.cardColors(containerColor = roles.adminContainer)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Display Appearance (IT Admin Only)",
                    style = MaterialTheme.typography.titleLarge,
                    color = roles.adminAccent
                )
                Text(
                    text = "Dark Mode is the default commercial kiosk theme. Changes save permanently across app & phone restarts without resetting policies.",
                    style = MaterialTheme.typography.bodySmall,
                    color = roles.adminOnContainer.copy(alpha = 0.88f)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ThemeOptionButton(
                        label = "Dark (Default)",
                        icon = Icons.Filled.DarkMode,
                        selected = config.themeMode == PolicyConfigEntity.THEME_DARK,
                        tag = "theme_btn_DARK",
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectThemeMode(PolicyConfigEntity.THEME_DARK) }
                    )
                    ThemeOptionButton(
                        label = "Light",
                        icon = Icons.Filled.LightMode,
                        selected = config.themeMode == PolicyConfigEntity.THEME_LIGHT,
                        tag = "theme_btn_LIGHT",
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectThemeMode(PolicyConfigEntity.THEME_LIGHT) }
                    )
                    ThemeOptionButton(
                        label = "System",
                        icon = Icons.Filled.SettingsBrightness,
                        selected = config.themeMode == PolicyConfigEntity.THEME_SYSTEM,
                        tag = "theme_btn_SYSTEM",
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectThemeMode(PolicyConfigEntity.THEME_SYSTEM) }
                    )
                }
            }
        }

        // ==================== 2. CHANGE IT ADMIN PASSPHRASE (SECTION 10) ====================
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Key, contentDescription = null, tint = roles.adminAccent)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Change IT Admin Passphrase",
                        style = MaterialTheme.typography.titleLarge,
                        color = roles.adminAccent
                    )
                }
                Text(
                    text = "Requires your existing passphrase. New passphrase must be 8+ characters with at least one letter and one number or symbol (stored via PBKDF2 + Android Keystore AES-GCM).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = currentPw,
                    onValueChange = { currentPw = it },
                    label = { Text("Current Admin Passphrase") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("change_pw_current")
                )
                OutlinedTextField(
                    value = newPw,
                    onValueChange = { newPw = it },
                    label = { Text("New Strong Passphrase (8+ chars)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("change_pw_new")
                )
                OutlinedTextField(
                    value = confirmPw,
                    onValueChange = { confirmPw = it },
                    label = { Text("Confirm New Passphrase") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("change_pw_confirm")
                )

                Button(
                    onClick = {
                        onChangeAdminPassword(currentPw, newPw, confirmPw)
                        currentPw = ""
                        newPw = ""
                        confirmPw = ""
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = roles.adminButtonBg,
                        contentColor = roles.adminOnButton
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("change_pw_submit_button")
                ) {
                    Text("Verify & Update Encrypted Passphrase")
                }
            }
        }

        // ==================== 3. TEMPORARY MAINTENANCE EXIT & EMERGENCY RECOVERY (SECTION 11A/B/C) ====================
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
                    Icon(Icons.Filled.Build, contentDescription = null, tint = roles.adminAccent)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Temporary Maintenance Mode & Recovery",
                        style = MaterialTheme.typography.titleLarge,
                        color = roles.adminAccent
                    )
                }

                if (config.isMaintenanceMode || !config.isKioskLockActive) {
                    Text(
                        text = "STATUS: Kiosk Lockdown is currently PAUSED for IT Maintenance. Tap below to restore full dedicated-device lockdown.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = StatusAlertCrimson,
                        fontWeight = FontWeight.SemiBold
                    )
                    Button(
                        onClick = { onReactivateKioskMode(activity) },
                        colors = ButtonDefaults.buttonColors(containerColor = StatusVerifiedGreen),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .testTag("reactivate_from_maintenance_button")
                    ) {
                        Icon(Icons.Filled.Security, contentDescription = null, tint = Color.White)
                        Spacer(Modifier.width(8.dp))
                        Text("Reactivate Kiosk Mode Now", color = Color.White)
                    }
                } else {
                    Text(
                        text = "Need to open full Android Settings, install updates, or service SIM/Wi-Fi? Re-enter your IT Admin passphrase to temporarily pause Kiosk Lock without retiring the device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = maintenanceConfirmPw,
                        onValueChange = { maintenanceConfirmPw = it },
                        label = { Text("Re-Enter Admin Passphrase to Confirm Maintenance") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("maintenance_confirm_pw")
                    )
                    Button(
                        onClick = {
                            onStartTemporaryMaintenance(activity, maintenanceConfirmPw)
                            maintenanceConfirmPw = ""
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = roles.adminButtonBg,
                            contentColor = roles.adminOnButton
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("start_maintenance_button")
                    ) {
                        Text("Start Temporary Maintenance Mode")
                    }
                }

                HorizontalDivider()

                OutlinedButton(
                    onClick = {
                        showRecoveryGuide = !showRecoveryGuide
                        if (showRecoveryGuide) {
                            onViewEmergencyRecoveryGuide()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("view_emergency_recovery_button")
                ) {
                    Text(
                        if (showRecoveryGuide) "Hide Emergency Recovery Procedure"
                        else "View Emergency Device Recovery Procedure"
                    )
                }

                if (showRecoveryGuide) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = roles.adminContainer)
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Authorized Emergency Recovery Options (No Hidden Backdoors):",
                                style = MaterialTheme.typography.titleSmall,
                                color = roles.adminOnContainer,
                                fontWeight = FontWeight.Bold
                            )
                            val adminReceiverComponent = "${com.example.BuildConfig.APPLICATION_ID}/${com.example.policy.KioskDeviceAdminReceiver::class.java.name}"
                            Text(
                                text = "1. One-Time Offline Recovery Key: Open the IT Admin Login dialog on the Kiosk Dashboard -> tap 'Use Offline Recovery Key' -> enter the 12-character Recovery Key printed at enrollment. It resets your passphrase and rotates to a brand-new Recovery Key.\n" +
                                    "2. Crash-Loop Auto-Pause: If ShieldKiosk ever crashes 3 times within 60 seconds, CrashRecoveryManager automatically pauses boot/LockTask relaunch so you can service the phone.\n" +
                                    "3. Physical IT Desk ADB Recovery (if USB Debugging was left enabled by IT): Connect via USB and run `adb shell am start -a android.settings.SETTINGS` or `adb shell dpm remove-active-admin $adminReceiverComponent`.",
                                style = MaterialTheme.typography.bodySmall,
                                color = roles.adminOnContainer
                            )
                        }
                    }
                }
            }
        }

        // ==================== 4. CRASH-LOOP CIRCUIT BREAKER & STRICTMODE (SECTION 9) ====================
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.HealthAndSafety, contentDescription = null, tint = roles.adminAccent)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Stability & Crash-Loop Circuit Breaker",
                        style = MaterialTheme.typography.titleLarge,
                        color = roles.adminAccent
                    )
                }
                val crashPaused = crashDiagnostics?.isCrashLoopPaused == true
                Text(
                    text = if (crashPaused) {
                        "CIRCUIT BREAKER TRIPPED: ${crashDiagnostics?.recentCrashCountInWindow} crashes in 60s. Auto-lock paused for safety!"
                    } else {
                        "Healthy: ${crashDiagnostics?.recentCrashCountInWindow ?: 0} crashes in last 60s."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (crashPaused) StatusAlertCrimson else StatusVerifiedGreen,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Last Crash Record: ${crashDiagnostics?.lastCrashSummary ?: "None"}" +
                        if ((crashDiagnostics?.lastCrashTimestampMs ?: 0L) > 0L) {
                            " (${PdfReportGenerator.formatFullTimestamp(crashDiagnostics!!.lastCrashTimestampMs)})"
                        } else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("StrictMode Thread/Leak Log Diagnostics", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Logs disk/network UI-thread or leaked-closable warnings to Logcat during QA testing.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = crashDiagnostics?.isStrictModeDiagnosticsEnabled == true,
                        onCheckedChange = onToggleStrictMode,
                        modifier = Modifier.testTag("switch_strict_mode")
                    )
                }

                OutlinedButton(
                    onClick = onResetCrashBreaker,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("reset_crash_breaker_button")
                ) {
                    Text("Reset Crash-Loop Circuit Breaker")
                }
            }
        }

        // ==================== 5. PERMANENT DEVICE RETIREMENT / DECOMMISSIONING (SECTION 11D) ====================
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.5.dp, StatusAlertCrimson, MaterialTheme.shapes.medium),
            colors = CardDefaults.cardColors(containerColor = roles.alertSurfaceCritical)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.DeleteForever, contentDescription = null, tint = StatusAlertCrimson)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Retire Device (Permanent Decommission)",
                        style = MaterialTheme.typography.titleLarge,
                        color = StatusAlertCrimson
                    )
                }
                Text(
                    text = "Use ONLY when permanently removing ${config.deviceId} from kiosk service (sale, reassignment, or factory reset). Lifts all OS restrictions, removes persistent Home launcher, deletes captured workspace photos, and relinquishes Device Owner / Device Admin privileges.",
                    style = MaterialTheme.typography.bodySmall
                )

                OutlinedButton(
                    onClick = onExportFinalPdfBeforeRetire,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("retire_export_final_pdf_button")
                ) {
                    Icon(Icons.Filled.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Step 1 (Recommended): Export Final Audit PDF")
                }

                OutlinedTextField(
                    value = retireConfirmPw,
                    onValueChange = { retireConfirmPw = it },
                    label = { Text("Re-Enter IT Admin Passphrase") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("retire_pw_input")
                )

                OutlinedTextField(
                    value = retireTypedDeviceId,
                    onValueChange = { retireTypedDeviceId = it },
                    label = { Text("Type Exact Device ID (${config.deviceId}) to Confirm") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("retire_device_id_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = retireChecked,
                        onCheckedChange = { retireChecked = it },
                        modifier = Modifier.testTag("retire_confirm_checkbox")
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "I confirm permanent decommissioning of ${config.deviceId} and release of Kiosk/Device Owner locks.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Button(
                    onClick = {
                        onRetireDevicePermanently(
                            activity,
                            retireConfirmPw,
                            retireTypedDeviceId,
                            retireChecked
                        )
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = StatusAlertCrimson),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp)
                        .testTag("retire_device_submit_button")
                ) {
                    Icon(Icons.Filled.Warning, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Permanently Retire & Unlock Device", color = Color.White)
                }
            }
        }
    }
}

@Composable
private fun ThemeOptionButton(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    tag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val roles = LocalKioskRoleColors.current
    if (selected) {
        Button(
            onClick = onClick,
            colors = ButtonDefaults.buttonColors(
                containerColor = roles.adminButtonBg,
                contentColor = roles.adminOnButton
            ),
            modifier = modifier
                .heightIn(min = 48.dp)
                .testTag(tag)
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            modifier = modifier
                .heightIn(min = 48.dp)
                .testTag(tag)
        ) {
            Icon(icon, contentDescription = null, tint = roles.adminAccent, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun HoldTriggerSwitchRow(
    label: String,
    checked: Boolean,
    tag: String,
    onChanged: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onChanged,
            modifier = Modifier.testTag(tag)
        )
    }
    HorizontalDivider()
}

