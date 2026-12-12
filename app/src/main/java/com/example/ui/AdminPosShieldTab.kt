package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.PolicyConfigEntity
import com.example.policy.KioskPolicyManager
import com.example.reporting.PdfReportGenerator
import com.example.ui.theme.LocalKioskRoleColors
import com.example.ui.theme.StatusAlertCrimson
import com.example.ui.theme.StatusVerifiedGreen
import com.example.ui.theme.StatusWarningAmber
import com.example.viewmodel.KioskViewModel

/**
 * WHAT THIS FILE DOES (EXPLAINED FOR A BEGINNER):
 * Imagine a pilot's safety control panel inside `IT ADMIN SETTINGS -> POS SHIELD` where each of
 * the **three security layers** has its own separate ON/OFF switch—and flipping one switch NEVER
 * flips the others behind your back!
 *
 * 1. **Layer 1: Default Home Application (`DEFAULT: ON`)** — Makes ShieldKiosk the phone's main
 *    Home screen across Home button presses and phone restarts.
 * 2. **Layer 2: Device Administrator Guard (`DEFAULT: ON`)** — Blocks unauthorized uninstall and
 *    protects managed settings (using Enterprise Device Owner when enrolled, or Legacy Device
 *    Administrator on standard phones).
 * 3. **Layer 3: Lock Task / Screen Lock Configuration (`OPTIONAL — DEFAULT: OFF`)** — Lives ONLY
 *    here inside the authenticated IT Admin Console (never on the employee Home screen!), shows
 *    live pre-flight safety checks, and requires explicit administrator confirmation of the warning
 *    before enabling Enterprise LockTask.
 */

const val LOCK_TASK_REQUIRED_WARNING_TEXT =
    "Enabling this feature will restrict device navigation to the applications and system functions authorized by IT. Ensure that approved applications and administrator recovery procedures have been tested before activation."

@Composable
fun AdminPosShieldTab(
    config: PolicyConfigEntity,
    uiState: KioskViewModel.UiTransientState,
    onToggleLayer1DefaultHome: (Boolean) -> Unit,
    onToggleLayer2AdminGuard: (Boolean) -> Unit,
    onToggleLayer3LockTask: (enabled: Boolean, adminConfirmedWarning: Boolean) -> Unit,
    onRequestOsDefaultHome: () -> Unit,
    onRequestOsDeviceAdmin: () -> Unit,
    onExitMaintenanceRestoreLayers: () -> Unit
) {
    val roles = LocalKioskRoleColors.current
    val readiness = uiState.posReadiness
    val precheck = uiState.lockTaskPrecheck
    var showLockTaskWarningDialog by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 760.dp)
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Live POS Shield Telemetry & Readiness Overview (Section 7)
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.5.dp, roles.adminBorder, MaterialTheme.shapes.medium)
                .testTag("pos_shield_telemetry_card"),
            colors = CardDefaults.cardColors(containerColor = roles.adminContainer)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Security,
                        contentDescription = null,
                        tint = roles.adminAccent,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "POS Shield 3-Layer Security Status",
                        style = MaterialTheme.typography.titleLarge,
                        color = roles.adminOnContainer
                    )
                }

                TelemetrySummaryRow(
                    label = "Current Kiosk State",
                    value = readiness.operatingState,
                    valueTag = "pos_shield_operating_state",
                    highlightColor = if (config.isMaintenanceMode) StatusWarningAmber else StatusVerifiedGreen
                )
                TelemetrySummaryRow(
                    label = "Current Lock Task State",
                    value = uiState.osLockTaskStateLabel,
                    valueTag = "pos_shield_lock_task_state",
                    highlightColor = if (readiness.isConsumerSingleAppPinned) {
                        StatusAlertCrimson
                    } else {
                        roles.adminOnContainer
                    }
                )
                TelemetrySummaryRow(
                    label = "Enrollment Status",
                    value = uiState.enrollmentMode.title
                )
                TelemetrySummaryRow(
                    label = "Approved Applications",
                    value = "${readiness.approvedRegistryCount} configured in IT registry"
                )
                TelemetrySummaryRow(
                    label = "Installed Approved Applications",
                    value = "${readiness.installedApprovedCount} installed (${readiness.lockTaskCompatibleApprovedCount} LockTask-compatible)"
                )
                TelemetrySummaryRow(
                    label = "Administrator Recovery Availability",
                    value = if (readiness.isAdminRecoveryAvailable) {
                        "AVAILABLE (Passphrase + Offline Recovery Key Ready)"
                    } else {
                        "INCOMPLETE (Verify Credentials Before Enabling Lock Task)"
                    },
                    highlightColor = if (readiness.isAdminRecoveryAvailable) {
                        StatusVerifiedGreen
                    } else {
                        StatusAlertCrimson
                    }
                )
                TelemetrySummaryRow(
                    label = "Last Successful Policy Application",
                    value = if (readiness.lastPolicyAppliedAtMs > 0L) {
                        PdfReportGenerator.formatFullTimestamp(readiness.lastPolicyAppliedAtMs)
                    } else {
                        "Default Enrollment Baseline"
                    }
                )

                if (config.isMaintenanceMode) {
                    Button(
                        onClick = onExitMaintenanceRestoreLayers,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = roles.adminButtonBg,
                            contentColor = roles.adminOnButton
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("pos_shield_exit_maintenance_btn")
                    ) {
                        Text("Exit Maintenance & Restore Configured Layers")
                    }
                }
            }
        }

        // 2. Layer 1: Default Home Application (Default = ON)
        IndependentLayerCard(
            layerTitle = "Layer 1: Default Home Application",
            defaultBadge = "DEFAULT: ON",
            icon = Icons.Filled.Home,
            description = "Makes ShieldKiosk the device's primary Home launcher across Home presses and restarts while allowing approved external apps to open freely.",
            isConfiguredOn = config.posLayer1DefaultHomeEnabled,
            osEffectiveStatus = when (readiness.launcherStatus) {
                KioskPolicyManager.LauncherStatus.DISABLED -> "DISABLED by IT Policy"
                KioskPolicyManager.LauncherStatus.ENABLED_AND_ACTIVE -> "ENABLED AND ACTIVE (Verified OS Default Home)"
                KioskPolicyManager.LauncherStatus.ENABLED_BUT_NOT_DEFAULT -> "ENABLED BUT NOT DEFAULT (Awaiting Android Home Selection)"
                KioskPolicyManager.LauncherStatus.WAITING_FOR_CONFIRMATION -> "WAITING FOR ANDROID CONFIRMATION"
                KioskPolicyManager.LauncherStatus.MANAGEMENT_PRIVILEGES_MISSING -> "DEVICE MANAGEMENT PRIVILEGES MISSING (Standard Mode)"
            },
            isOsSatisfied = !config.posLayer1DefaultHomeEnabled || readiness.isDefaultHomeSelected,
            switchTag = "pos_layer1_switch",
            onToggle = onToggleLayer1DefaultHome,
            optionalOsActionLabel = if (config.posLayer1DefaultHomeEnabled && !readiness.isDefaultHomeSelected) {
                "Confirm ShieldKiosk as OS Default Home"
            } else {
                null
            },
            optionalOsActionTag = "pos_layer1_select_home_btn",
            onOptionalOsAction = onRequestOsDefaultHome
        )

        // 3. Layer 2: Device Administrator Guard (Default = ON)
        IndependentLayerCard(
            layerTitle = "Layer 2: Device Administrator Guard",
            defaultBadge = "DEFAULT: ON",
            icon = Icons.Filled.AdminPanelSettings,
            description = "Prevents unauthorized removal or tampering. Uses modern Android Enterprise Device Owner policies when provisioned, or Legacy Device Administrator uninstall guard on standard devices while preserving recovery.",
            isConfiguredOn = config.posLayer2AdminGuardEnabled,
            osEffectiveStatus = when {
                !config.posLayer2AdminGuardEnabled -> "OFF by IT Policy"
                readiness.isDeviceOwner -> "ACTIVE (Enterprise Device Owner Protection)"
                readiness.isDeviceAdminActive -> "ACTIVE (Legacy Device Admin Uninstall Guard)"
                else -> "ON (Tap below to activate OS Device Admin Guard)"
            },
            isOsSatisfied = !config.posLayer2AdminGuardEnabled || readiness.isDeviceAdminActive || readiness.isDeviceOwner,
            switchTag = "pos_layer2_switch",
            onToggle = onToggleLayer2AdminGuard,
            optionalOsActionLabel = if (config.posLayer2AdminGuardEnabled && !readiness.isDeviceAdminActive && !readiness.isDeviceOwner) {
                "Activate OS Device Admin Guard"
            } else {
                null
            },
            optionalOsActionTag = "pos_layer2_activate_admin_btn",
            onOptionalOsAction = onRequestOsDeviceAdmin
        )

        // 4. Layer 3: Lock Task / Screen Lock Configuration (OPTIONAL — Default = OFF)
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.5.dp, roles.adminBorder, MaterialTheme.shapes.medium)
                .testTag("lock_task_config_card"),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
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
                            imageVector = Icons.Filled.Lock,
                            contentDescription = null,
                            tint = roles.adminAccent,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "Lock Task / Screen Lock Configuration",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = roles.adminAccent
                            )
                            Text(
                                text = "Layer 3 (Optional Strict Kiosk Lock • Default: OFF)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Switch(
                        checked = config.posLayer3LockTaskEnabled,
                        onCheckedChange = { wantEnabled ->
                            if (wantEnabled) {
                                showLockTaskWarningDialog = true
                            } else {
                                onToggleLayer3LockTask(false, true)
                            }
                        },
                        modifier = Modifier.testTag("pos_layer3_switch")
                    )
                }

                Text(
                    text = "Restricts Recent Apps, Split-Screen, and unauthorized app switching using Android Enterprise LockTask allowlisting (never consumer single-app Screen Pinning). Approved apps (Smart Park, Google Photos, Google Chat, Messages, Phone, Calculator, etc.) remain usable and return via Home/Back.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (precheck != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = "Pre-Activation Safety Verification",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        PrecheckItemRow("Enterprise Device Owner Privilege", precheck.hasDeviceOwnerPrivilege)
                        PrecheckItemRow("Kiosk Healthy & No Crash Loop", precheck.isKioskHealthyNoCrashLoop)
                        PrecheckItemRow(
                            "Installed & LockTask-Compatible Approved Apps (${precheck.compatibleApprovedCount})",
                            precheck.hasInstalledCompatibleApprovedApps
                        )
                        PrecheckItemRow("Admin Passphrase & Recovery Key Ready", precheck.isRecoveryMechanismReady)
                        PrecheckItemRow("Normal Management State (Not Maintenance/Retired)", precheck.isManagementStateValid)

                        if (precheck.blockingReasons.isNotEmpty()) {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                            precheck.blockingReasons.forEach { reason ->
                                Text(
                                    text = "• $reason",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = StatusWarningAmber
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showLockTaskWarningDialog) {
        AlertDialog(
            onDismissRequest = { showLockTaskWarningDialog = false },
            title = {
                Text(
                    text = "Confirm Lock Task / Screen Lock Activation",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = LOCK_TASK_REQUIRED_WARNING_TEXT,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("lock_task_warning_message")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showLockTaskWarningDialog = false
                        onToggleLayer3LockTask(true, true)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = StatusAlertCrimson),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("confirm_enable_lock_task_button")
                ) {
                    Text("Confirm & Enable Lock Task", color = Color.White)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showLockTaskWarningDialog = false },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("cancel_enable_lock_task_button")
                ) {
                    Text("Cancel")
                }
            },
            modifier = Modifier.testTag("lock_task_warning_dialog")
        )
    }
}

@Composable
private fun IndependentLayerCard(
    layerTitle: String,
    defaultBadge: String,
    icon: ImageVector,
    description: String,
    isConfiguredOn: Boolean,
    osEffectiveStatus: String,
    isOsSatisfied: Boolean,
    switchTag: String,
    onToggle: (Boolean) -> Unit,
    optionalOsActionLabel: String?,
    optionalOsActionTag: String,
    onOptionalOsAction: () -> Unit
) {
    val roles = LocalKioskRoleColors.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, roles.adminBorder, MaterialTheme.shapes.medium),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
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
                    Icon(icon, contentDescription = null, tint = roles.adminAccent, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(
                            text = layerTitle,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = defaultBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = roles.adminAccent
                        )
                    }
                }
                Switch(
                    checked = isConfiguredOn,
                    onCheckedChange = onToggle,
                    modifier = Modifier.testTag(switchTag)
                )
            }

            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (isOsSatisfied) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                    contentDescription = null,
                    tint = if (isOsSatisfied) StatusVerifiedGreen else StatusWarningAmber,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = osEffectiveStatus,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isOsSatisfied) StatusVerifiedGreen else StatusWarningAmber
                )
            }

            if (optionalOsActionLabel != null) {
                OutlinedButton(
                    onClick = onOptionalOsAction,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(optionalOsActionTag)
                ) {
                    Text(optionalOsActionLabel)
                }
            }
        }
    }
}

@Composable
private fun TelemetrySummaryRow(
    label: String,
    value: String,
    valueTag: String? = null,
    highlightColor: Color? = null
) {
    val roles = LocalKioskRoleColors.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = roles.adminOnContainer.copy(alpha = 0.78f)
        )
        Box(modifier = if (valueTag != null) Modifier.testTag(valueTag) else Modifier) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = highlightColor ?: roles.adminOnContainer
            )
        }
        HorizontalDivider(color = roles.adminBorder.copy(alpha = 0.35f))
    }
}

@Composable
private fun PrecheckItemRow(label: String, passed: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = if (passed) Icons.Filled.CheckCircle else Icons.Filled.Warning,
            contentDescription = null,
            tint = if (passed) StatusVerifiedGreen else StatusWarningAmber,
            modifier = Modifier.size(15.dp)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (passed) MaterialTheme.colorScheme.onSurface else StatusWarningAmber
        )
    }
}
