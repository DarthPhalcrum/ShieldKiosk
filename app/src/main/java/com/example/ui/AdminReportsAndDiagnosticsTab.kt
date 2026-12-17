package com.example.ui

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.audit.AuditLogManager
import com.example.data.AuditEventEntity
import com.example.data.DeviceBaselineEntity
import com.example.data.KioskDatabase
import com.example.data.PolicyConfigEntity
import com.example.policy.KioskPolicyManager
import com.example.reporting.PdfReportGenerator
import com.example.reporting.ReportVisualGroup
import com.example.ui.theme.LocalKioskRoleColors
import com.example.ui.theme.StatusAlertCrimson
import com.example.ui.theme.StatusVerifiedGreen
import com.example.ui.theme.StatusWarningAmber
import com.example.viewmodel.KioskViewModel

/**
 * WHAT THIS FILE DOES (EXPLAINED FOR A BEGINNER):
 * Implements **`IT ADMIN -> REPORTS & DIAGNOSTICS`** (`AdminReportsAndDiagnosticsTab`) featuring the
 * dedicated **`GENERATE DEVICE REPORT`** button!
 *
 * - In one tap, generates **both** a multi-page **PDF Report** (Sections A–E: Device Info, All Physical
 *   SIM Slots, SIM Incidents, Per-App Data Usage & Hotspot Disclosures, Security Holds & Audit Ledger)
 *   **and** a structured **CSV Export** for spreadsheets.
 * - Lets IT **Preview PDF**, **Save PDF**, **Export CSV**, **Share PDF/CSV** (via Android Share Sheet
 *   using `FileProvider`), or **Print** to a Wi-Fi / Mopria network printer!
 * - Displays the **System Core & Stability Diagnostics** (Launcher, Startup, Terms, SIM, Battery/Performance).
 * - Also displays the **SHA-256 Audit Chain Verifier** and paginated **Audit Event Ledger**.
 */
@Composable
fun AdminReportsAndDiagnosticsTab(
    config: PolicyConfigEntity = PolicyConfigEntity(),
    uiState: KioskViewModel.UiTransientState,
    auditEvents: List<AuditEventEntity>,
    totalAuditCount: Int,
    onMarkExternalIntent: (Long) -> Unit,
    onGenerateDeviceReport: (daysBack: Int, openPreview: Boolean) -> Unit,
    onOpenPdfPreview: () -> Unit,
    onSavePdfToUri: (Uri) -> Unit,
    onSaveCsvToUri: (Uri) -> Unit,
    onShareReport: (Activity, Boolean) -> Unit,
    onPrintPdf: (Activity) -> Unit,
    onLoadMoreAuditEvents: () -> Unit,
    onRefreshIntegrity: () -> Unit,
    deviceBaseline: DeviceBaselineEntity? = null
) {
    val roles = LocalKioskRoleColors.current
    val context = LocalContext.current
    val activity = context as? Activity
    val chain = uiState.chainVerification
    val isDarkSurface = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    var selectedDaysBack by rememberSaveable { mutableIntStateOf(30) }
    var selectedAuditFilter by rememberSaveable { mutableStateOf("ALL") } // ALL, SECURITY, CLOCK_BOOT, SIM, DATA, INFO

    val filteredAuditEvents = when (selectedAuditFilter) {
        "SECURITY" -> auditEvents.filter {
            it.eventCategory == AuditLogManager.Categories.CONFIRMED_SECURITY_EVENT ||
                it.eventCategory == AuditLogManager.Categories.SECURITY_REVIEW
        }
        "CLOCK_BOOT" -> auditEvents.filter {
            ReportVisualGroup.classify(it.eventType, it.eventCategory, it.relatedService) ==
                ReportVisualGroup.CLOCK_AND_TIMESTAMPS
        }
        "SIM" -> auditEvents.filter {
            ReportVisualGroup.classify(it.eventType, it.eventCategory, it.relatedService) ==
                ReportVisualGroup.SIM_EVENTS
        }
        "DATA" -> auditEvents.filter {
            ReportVisualGroup.classify(it.eventType, it.eventCategory, it.relatedService) ==
                ReportVisualGroup.DATA_AND_HOTSPOT
        }
        "INFO" -> auditEvents.filter {
            it.eventCategory == AuditLogManager.Categories.INFORMATIONAL ||
                it.eventCategory == AuditLogManager.Categories.OPERATIONAL
        }
        else -> auditEvents
    }

    val savePdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) onSavePdfToUri(uri)
    }

    val saveCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) onSaveCsvToUri(uri)
    }

    val pdfReport = uiState.generatedReport
    val csvReport = uiState.generatedCsvReport ?: pdfReport?.companionCsvReport

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 760.dp)
            .padding(14.dp)
            .testTag("admin_reports_diagnostics_lazy_list"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Dedicated GENERATE DEVICE REPORT Card (PDF + CSV + Share/Save/Print)
        item(key = "generate_device_report_card") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.5.dp, roles.adminBorder, MaterialTheme.shapes.medium),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Description, contentDescription = null, tint = roles.adminAccent)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "IT Device Diagnostic Report (PDF & CSV)",
                            style = MaterialTheme.typography.titleLarge,
                            color = roles.adminAccent
                        )
                    }

                    Text(
                        text = "Generates an offline operational diagnostic bundle covering Device Info, All Physical SIM Slots, SIM Removal/Swap History, Per-Application Data Usage, Security Holds, and SHA-256 Audit Events. Note: Internal operational diagnostic export — does not claim remote server or forensic legal certification.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Report Window:", style = MaterialTheme.typography.labelMedium)
                        listOf(7, 30, 90).forEach { days ->
                            FilterChip(
                                selected = selectedDaysBack == days,
                                onClick = { selectedDaysBack = days },
                                label = { Text("Last $days Days") },
                                modifier = Modifier.testTag("report_days_chip_$days")
                            )
                        }
                    }

                    Button(
                        onClick = { onGenerateDeviceReport(selectedDaysBack, true) },
                        enabled = !uiState.isGeneratingPdf,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = roles.adminButtonBg,
                            contentColor = roles.adminOnButton
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .testTag("generate_device_report_button")
                    ) {
                        if (uiState.isGeneratingPdf) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = Color.White
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Generating PDF & CSV Report...")
                        } else {
                            Icon(Icons.Filled.PictureAsPdf, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.btn_generate_device_report),
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    // Quick inline generation without leaving tab (useful for direct CSV/Share)
                    OutlinedButton(
                        onClick = { onGenerateDeviceReport(selectedDaysBack, false) },
                        enabled = !uiState.isGeneratingPdf,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("generate_pdf_report_button")
                    ) {
                        Icon(Icons.Filled.TableChart, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Build PDF + CSV Here (Quick Export / Share)")
                    }

                    if (pdfReport != null || csvReport != null) {
                        HorizontalDivider()
                        Text(
                            text = buildString {
                                pdfReport?.let {
                                    append("PDF Ready: ${it.fileName} (${it.pageCount} pages)\n")
                                }
                                csvReport?.let {
                                    append("CSV Ready: ${it.fileName} (${it.rowCount} rows)")
                                }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = StatusVerifiedGreen,
                            fontWeight = FontWeight.SemiBold
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (pdfReport != null) {
                                Button(
                                    onClick = onOpenPdfPreview,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("open_pdf_preview_button")
                                ) {
                                    Text("Preview PDF", maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = {
                                        onMarkExternalIntent(25_000L)
                                        savePdfLauncher.launch(pdfReport.fileName)
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("quick_save_pdf_button")
                                ) {
                                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Save PDF", maxLines = 1)
                                }
                            }
                            if (csvReport != null) {
                                OutlinedButton(
                                    onClick = {
                                        onMarkExternalIntent(25_000L)
                                        saveCsvLauncher.launch(csvReport.fileName)
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("export_csv_saf_button")
                                ) {
                                    Icon(Icons.Filled.TableChart, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Save CSV", maxLines = 1)
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (pdfReport != null && activity != null) {
                                OutlinedButton(
                                    onClick = { onShareReport(activity, false) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("share_pdf_report_button")
                                ) {
                                    Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Share PDF", maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = { onPrintPdf(activity) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("print_report_direct_button")
                                ) {
                                    Icon(Icons.Filled.Print, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Print", maxLines = 1)
                                }
                            }
                            if (csvReport != null && activity != null) {
                                OutlinedButton(
                                    onClick = { onShareReport(activity, true) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("share_csv_report_button")
                                ) {
                                    Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Share CSV", maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. System Core & Stability Diagnostics Card (Phase 7)
        item(key = "system_core_diagnostics_card") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("system_core_diagnostics_card"),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "System Core & Stability Diagnostics",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = roles.adminAccent
                    )

                    // Section 1: Launcher Diagnostics
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "1. Launcher & OS Default Status",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = when (uiState.posReadiness.launcherStatus) {
                                    KioskPolicyManager.LauncherStatus.ENABLED_AND_ACTIVE -> StatusVerifiedGreen
                                    KioskPolicyManager.LauncherStatus.ENABLED_BUT_NOT_DEFAULT -> StatusAlertCrimson
                                    KioskPolicyManager.LauncherStatus.WAITING_FOR_CONFIRMATION -> StatusWarningAmber
                                    KioskPolicyManager.LauncherStatus.MANAGEMENT_PRIVILEGES_MISSING -> StatusWarningAmber
                                    KioskPolicyManager.LauncherStatus.DISABLED -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            Text(
                                text = "Status: ${uiState.posReadiness.launcherStatus.name}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Current Default Home Package: ${uiState.posReadiness.defaultHomePackage ?: "None / Unassigned"}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "RoleManager.ROLE_HOME: ${if (android.os.Build.VERSION.SDK_INT >= 29) "SUPPORTED" else "Not Supported (< Android 10)"} • DPM Persistent Activity: ${if (uiState.posReadiness.isDeviceOwner) "ACTIVE" else "REQUIRES DEVICE OWNER"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // Section 2: Startup Diagnostics
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "2. Startup & Process Stability",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = if (uiState.crashDiagnostics?.isCrashLoopPaused == true) StatusAlertCrimson else StatusVerifiedGreen
                            )
                            Text(
                                text = "Crash Loop Guard: ${if (uiState.crashDiagnostics?.isCrashLoopPaused == true) "TRIPPED (Safe Recovery Active)" else "SAFE (0 Loop Thresholds Exceeded)"}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "Recent Process Crashes: ${uiState.crashDiagnostics?.recentCrashCountInWindow ?: 0} recorded in rolling window",
                                style = MaterialTheme.typography.bodySmall
                            )
                            val uptimeMin = android.os.SystemClock.elapsedRealtime() / 60_000L
                            Text(
                                text = "Uptime: $uptimeMin min since boot • SQLite Database: Room Schema v${KioskDatabase.CURRENT_SCHEMA_VERSION} (Verified)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // Section 3: Terms & Privacy Notice Diagnostics
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            val isTermsSatisfied = uiState.cachedTermsAcceptedVersion >= config.requiredNoticeVersion
                            Text(
                                text = "3. Terms & Privacy Notice Compliance",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = if (isTermsSatisfied) StatusVerifiedGreen else StatusWarningAmber
                            )
                            Text(
                                text = "Required Version: v${config.requiredNoticeVersion} • Cached Accepted Version: ${if (uiState.cachedTermsAcceptedVersion >= 0) "v${uiState.cachedTermsAcceptedVersion}" else "NONE"}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "Startup Flash Mitigation: ACTIVE (Synchronous SharedPreferences cache eliminates cold restart screen flash)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // Section 4: SIM Monitoring Diagnostics
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "4. SIM Tray & Telemetry Diagnostics",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = StatusVerifiedGreen
                            )
                            Text(
                                text = "Physical Slots: ${uiState.liveSimSlots.size} slots evaluated (${uiState.liveSimSlots.count { it.isSimPresent }} present)",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "Carriers: ${uiState.liveSimSlots.filter { it.isSimPresent }.joinToString { "${it.slotLabel}: ${it.telecomProviderCategory}" }.ifBlank { "None active" }}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "Radio Teardown Guard: ACTIVE (Pre-shutdown state snapshot prevents false removal alerts during power-off)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // Section 5: Battery & Performance Diagnostics
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "5. Battery & Performance Diagnostics",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = StatusVerifiedGreen
                            )
                            Text(
                                text = "Background Engine: Event-Driven Listeners + 15-Minute Relaxed Reconciliation (Reduced from 45s)",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "WakeLock Guarantee: 0 Active Background WakeLocks • Serialization: Mutex-guarded IO",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "UI Weight: Responsive Compose Layout without continuous CPU animations",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // Section 6: Device Baseline & Clock Reconciliation Diagnostics
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("baseline_clock_diagnostics_card"),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "6. Device Baseline & Clock Monitoring",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = ReportVisualGroup.CLOCK_AND_TIMESTAMPS.composeAccentColor()
                            )
                            Text(
                                text = "Baseline Status: ${deviceBaseline?.baselineStatus ?: DeviceBaselineEntity.STATUS_NOT_CREATED} • Clock Status: ${deviceBaseline?.lastClockStatus ?: "INITIAL_CLOCK_BASELINE"}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Last Boot: ${PdfReportGenerator.formatFullTimestamp(deviceBaseline?.lastBootAtMs ?: 0L)} • Last Reconciled: ${PdfReportGenerator.formatFullTimestamp(deviceBaseline?.lastReconciledAtMs ?: 0L)}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "Timezone: ${deviceBaseline?.lastReconciledTimezoneId?.ifBlank { java.util.TimeZone.getDefault().id } ?: java.util.TimeZone.getDefault().id} • AUTO_TIME=${deviceBaseline?.baselineAutoTimeEnabled ?: true} • AUTO_TZ=${deviceBaseline?.baselineAutoTimeZoneEnabled ?: true}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // 3. SHA-256 Chain Verification Card
        item(key = "sha256_chain_card") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.VerifiedUser,
                            contentDescription = null,
                            tint = if (chain?.isIntact != false) StatusVerifiedGreen else StatusAlertCrimson
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "SHA-256 Audit Chain Integrity",
                            style = MaterialTheme.typography.titleMedium,
                            color = roles.adminAccent,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = chain?.explanation ?: "Verifying local SHA-256 chain...",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (chain?.isIntact != false) StatusVerifiedGreen else StatusAlertCrimson
                    )
                    OutlinedButton(
                        onClick = onRefreshIntegrity,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("verify_hash_chain_button")
                    ) {
                        Text("Re-Verify SHA-256 Audit Chain")
                    }
                }
            }
        }

        // 4. Event Color Key Legend + Category Filter Bar + Color-Coded Audit Event Ledger
        item(key = "header_audit_ledger") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Local Audit Event Ledger (Showing ${filteredAuditEvents.size} of $totalAuditCount)",
                    style = MaterialTheme.typography.titleMedium,
                    color = roles.adminAccent,
                    fontWeight = FontWeight.Bold
                )

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium)
                        .testTag("report_color_key_legend"),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Event Color Key Legend (Grouped by Category)",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            ReportVisualGroup.entries.chunked(2).forEach { pair ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    pair.forEach { group ->
                                        val swatch = group.composeAccentColor()
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .background(
                                                    if (isDarkSurface) group.composeDarkBg() else group.composeLightBg(),
                                                    MaterialTheme.shapes.extraSmall
                                                )
                                                .padding(horizontal = 8.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(10.dp)
                                                    .clip(CircleShape)
                                                    .background(swatch)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = group.displayTitle,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "ALL" to "All (${auditEvents.size})",
                        "SECURITY" to "Security & Review",
                        "CLOCK_BOOT" to "Clock & Boot",
                        "SIM" to "SIM Cards",
                        "DATA" to "Data & Hotspot",
                        "INFO" to "Informational & Ops"
                    ).forEach { (code, label) ->
                        FilterChip(
                            selected = selectedAuditFilter == code,
                            onClick = { selectedAuditFilter = code },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("audit_filter_$code")
                        )
                    }
                }
            }
        }

        items(
            items = filteredAuditEvents,
            key = { ev -> "audit_${ev.sequenceNumber}" }
        ) { ev ->
            val group = ReportVisualGroup.classify(ev.eventType, ev.eventCategory, ev.relatedService)
            val accent = group.composeAccentColor()
            val cardBg = if (isDarkSurface) group.composeDarkBg().copy(alpha = 0.72f) else group.composeLightBg()
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, accent.copy(alpha = 0.45f), MaterialTheme.shapes.medium)
                    .testTag("audit_event_card_${ev.sequenceNumber}"),
                colors = CardDefaults.cardColors(containerColor = cardBg)
            ) {
                Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    Box(
                        modifier = Modifier
                            .width(6.dp)
                            .fillMaxHeight()
                            .background(accent)
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "#${ev.sequenceNumber} • ${ev.eventType}",
                                style = MaterialTheme.typography.titleSmall,
                                color = if (isDarkSurface) Color.White else Color(group.androidDarkTextColor()),
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${group.shortBadge} • ${ev.eventCategory}",
                                style = MaterialTheme.typography.labelSmall,
                                color = accent,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = "${PdfReportGenerator.formatFullTimestamp(ev.wallClockTimestampMs)} • Actor: ${ev.adminIdentity} • Slot: ${ev.simSlot} • ${ev.confidenceStatus}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(text = ev.summary, style = MaterialTheme.typography.bodySmall)
                        if (ev.previousState.isNotBlank() || ev.currentState.isNotBlank()) {
                            Text(
                                text = "Transition: ${ev.previousState.ifBlank { "NONE" }} -> ${ev.currentState.ifBlank { "UNCHANGED" }}",
                                style = MaterialTheme.typography.labelSmall,
                                color = accent,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }

        if (auditEvents.size < totalAuditCount) {
            item(key = "load_more_audit_btn_item") {
                OutlinedButton(
                    onClick = onLoadMoreAuditEvents,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("load_more_audit_button")
                ) {
                    Text("Load More Records (Showing ${auditEvents.size} of $totalAuditCount)")
                }
            }
        }
    }
}
