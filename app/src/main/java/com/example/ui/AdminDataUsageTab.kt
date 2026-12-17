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
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.DataUsageEventEntity
import com.example.data.PolicyConfigEntity
import com.example.reporting.PdfReportGenerator
import com.example.telemetry.AppDataUsageManager
import com.example.telemetry.DataUsageManager
import com.example.ui.theme.LocalKioskRoleColors
import com.example.ui.theme.StatusAlertCrimson
import com.example.ui.theme.StatusVerifiedGreen
import com.example.ui.theme.StatusWarningAmber
import com.example.viewmodel.KioskViewModel
import java.util.Locale

/**
 * WHAT THIS FILE DOES (EXPLAINED FOR A BEGINNER):
 * Gives the IT Administrator a complete **Application-Level Data Usage Diagnostics** tab inside the
 * Admin Console (`IT ADMIN -> DATA USAGE`)!
 *
 * - Shows which installed applications used Mobile Data (Received RX, Sent TX, Total Mobile) and
 *   Wi-Fi data across **Today**, **Last 7 Days**, **Current Month**, or a **Custom Date Range**.
 * - Separates **Mobile Hotspot / Tethering (`UID_TETHERING`)**, **Removed Apps**, and **Android OS**,
 *   and honestly displays `"Per-device hotspot data attribution is unavailable on this device."`
 *   without ever inspecting or claiming knowledge of URLs, videos watched, or private messages!
 * - Lets IT configure **Monthly Data Allowance (GB)**, **Warning %** (default 80%), **Critical %**
 *   (default 95%), **Alert on Threshold**, and **Security Hold on Threshold**!
 */
@Composable
fun AdminDataUsageTab(
    config: PolicyConfigEntity,
    uiState: KioskViewModel.UiTransientState,
    dataUsageEvents: List<DataUsageEventEntity>,
    onUpdateFilter: (AppDataUsageManager.PeriodFilter, Int, String, Boolean) -> Unit,
    onUpdateThresholdPolicy: (PolicyConfigEntity, String) -> Unit,
    onOpenUsageAccessSettings: () -> Unit
) {
    val roles = LocalKioskRoleColors.current
    val report = uiState.appUsageReport
    val eval = uiState.dataEvaluation

    var allowanceGbInput by rememberSaveable(config.monthlyDataThresholdBytes) {
        mutableStateOf(
            String.format(Locale.US, "%.2f", config.monthlyDataThresholdBytes / 1_000_000_000.0)
        )
    }
    var warningPctInput by rememberSaveable(config.warningPercent) {
        mutableStateOf(config.warningPercent.toString())
    }
    var criticalPctInput by rememberSaveable(config.criticalDataPercent) {
        mutableStateOf(config.criticalDataPercent.toString())
    }
    var customDaysInput by rememberSaveable(uiState.customRangeDays) {
        mutableStateOf(uiState.customRangeDays.toString())
    }

    val usedBytes = eval?.monthlyBytesUsed ?: report?.totalMobileBytes ?: 0L
    val capBytes = config.monthlyDataThresholdBytes.coerceAtLeast(1L)
    val usageFraction = (usedBytes.toFloat() / capBytes.toFloat()).coerceIn(0f, 1f)

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 760.dp)
            .padding(14.dp)
            .testTag("admin_data_usage_lazy_list"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Monthly Allowance, Warning/Critical Thresholds & Freshness Status Card
        item(key = "data_threshold_policy_card") {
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.DataUsage, contentDescription = null, tint = roles.adminAccent)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Data Allowance & Threshold Policy",
                                style = MaterialTheme.typography.titleLarge,
                                color = roles.adminAccent
                            )
                        }
                        Text(
                            text = "Freshness: ${report?.freshnessStatus ?: eval?.freshnessStatus ?: "CHECKING"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (report?.hasUsageStatsAccess == true) StatusVerifiedGreen else StatusWarningAmber,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Text(
                        text = "Monthly Mobile Used: ${DataUsageManager.formatDecimalBytes(usedBytes)} / ${DataUsageManager.formatDecimalBytes(capBytes)} (${(usageFraction * 100).toInt()}%)",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    LinearProgressIndicator(
                        progress = { usageFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(MaterialTheme.shapes.small),
                        color = when {
                            usageFraction >= 1f -> StatusAlertCrimson
                            usageFraction >= (config.criticalDataPercent / 100f) -> StatusAlertCrimson
                            usageFraction >= (config.warningPercent / 100f) -> StatusWarningAmber
                            else -> StatusVerifiedGreen
                        }
                    )

                    if (report?.hasUsageStatsAccess == false) {
                        OutlinedButton(
                            onClick = onOpenUsageAccessSettings,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("data_tab_grant_usage_access_button")
                        ) {
                            Text("Grant OS Usage Access for Full Per-Application History")
                        }
                    }

                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val isCompact = maxWidth < 460.dp
                        if (isCompact) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = allowanceGbInput,
                                    onValueChange = { allowanceGbInput = it },
                                    label = { Text("Allowance (GB)") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("data_allowance_gb_input")
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = warningPctInput,
                                        onValueChange = { warningPctInput = it },
                                        label = { Text("Warn %") },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("data_warning_pct_input")
                                    )
                                    OutlinedTextField(
                                        value = criticalPctInput,
                                        onValueChange = { criticalPctInput = it },
                                        label = { Text("Crit %") },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("data_critical_pct_input")
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = allowanceGbInput,
                                    onValueChange = { allowanceGbInput = it },
                                    label = { Text("Allowance (GB)") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    modifier = Modifier
                                        .weight(1.2f)
                                        .testTag("data_allowance_gb_input")
                                )
                                OutlinedTextField(
                                    value = warningPctInput,
                                    onValueChange = { warningPctInput = it },
                                    label = { Text("Warn %") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier
                                        .weight(0.9f)
                                        .testTag("data_warning_pct_input")
                                )
                                OutlinedTextField(
                                    value = criticalPctInput,
                                    onValueChange = { criticalPctInput = it },
                                    label = { Text("Crit %") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier
                                        .weight(0.9f)
                                        .testTag("data_critical_pct_input")
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Alert IT When Threshold Reached", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = config.alertOnDataThreshold,
                            onCheckedChange = { enabled ->
                                onUpdateThresholdPolicy(
                                    config.copy(alertOnDataThreshold = enabled),
                                    "Set Alert on Data Threshold = $enabled"
                                )
                            },
                            modifier = Modifier.testTag("switch_alert_on_data_threshold")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Trigger Security Hold When Allowance Exceeded",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = config.holdOnDataThreshold,
                            onCheckedChange = { enabled ->
                                onUpdateThresholdPolicy(
                                    config.copy(holdOnDataThreshold = enabled),
                                    "Set Security Hold on Data Threshold = $enabled"
                                )
                            },
                            modifier = Modifier.testTag("switch_hold_on_data_threshold")
                        )
                    }

                    Button(
                        onClick = {
                            val gb = allowanceGbInput.toDoubleOrNull()
                            val warn = warningPctInput.toIntOrNull()?.coerceIn(10, 99) ?: config.warningPercent
                            val crit = criticalPctInput.toIntOrNull()?.coerceIn(warn, 100) ?: config.criticalDataPercent
                            if (gb != null && gb >= 0.05) {
                                val bytes = (gb * DataUsageManager.ONE_DECIMAL_GB).toLong()
                                onUpdateThresholdPolicy(
                                    config.copy(
                                        monthlyDataThresholdBytes = bytes,
                                        warningPercent = warn,
                                        criticalDataPercent = crit
                                    ),
                                    "Updated Data Policy: Cap=${DataUsageManager.formatDecimalBytes(bytes)}, Warn=$warn%, Critical=$crit%"
                                )
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = roles.adminButtonBg,
                            contentColor = roles.adminOnButton
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("save_data_thresholds_button")
                    ) {
                        Text("Save Data Allowance & Thresholds")
                    }
                }
            }
        }

        // 2. Reporting Period & SIM Scope Filter Card
        item(key = "data_period_sim_filter_card") {
            Card(
                modifier = Modifier.fillMaxWidth(),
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
                        Text(
                            text = "Attribution Period & SIM Scope",
                            style = MaterialTheme.typography.titleMedium,
                            color = roles.adminAccent,
                            fontWeight = FontWeight.Bold
                        )
                        OutlinedButton(
                            onClick = {
                                val days = customDaysInput.toIntOrNull() ?: uiState.customRangeDays
                                onUpdateFilter(uiState.selectedUsagePeriod, days, uiState.selectedSimScope, true)
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("refresh_app_usage_button")
                        ) {
                            if (uiState.isLoadingAppUsage) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Refresh")
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AppDataUsageManager.PeriodFilter.entries.forEach { period ->
                            FilterChip(
                                selected = uiState.selectedUsagePeriod == period,
                                onClick = {
                                    val days = customDaysInput.toIntOrNull() ?: uiState.customRangeDays
                                    onUpdateFilter(period, days, uiState.selectedSimScope, false)
                                },
                                label = { Text(period.displayLabel, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.testTag("usage_period_chip_${period.name}")
                            )
                        }
                    }

                    if (uiState.selectedUsagePeriod == AppDataUsageManager.PeriodFilter.CUSTOM_RANGE) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = customDaysInput,
                                onValueChange = { customDaysInput = it },
                                label = { Text("Lookback Days (1–365)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("custom_range_days_input")
                            )
                            Button(
                                onClick = {
                                    val days = (customDaysInput.toIntOrNull() ?: 14).coerceIn(1, 365)
                                    onUpdateFilter(
                                        AppDataUsageManager.PeriodFilter.CUSTOM_RANGE,
                                        days,
                                        uiState.selectedSimScope,
                                        false
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("Apply")
                            }
                        }
                    }

                    // SIM Scope Selector
                    val scopes = buildList {
                        add("AGGREGATE" to "Aggregate")
                        uiState.liveSimSlots.forEach { s ->
                            add(s.slotLabel to s.slotLabel)
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        scopes.forEach { (scopeKey, label) ->
                            FilterChip(
                                selected = uiState.selectedSimScope == scopeKey,
                                onClick = {
                                    val days = customDaysInput.toIntOrNull() ?: uiState.customRangeDays
                                    onUpdateFilter(uiState.selectedUsagePeriod, days, scopeKey, false)
                                },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.testTag("sim_scope_chip_${scopeKey.replace(" ", "_")}")
                            )
                        }
                    }

                    Text(
                        text = "Active Window: ${report?.periodDescription ?: "Loading..."} • Scope: ${report?.simScopeLabel ?: "Aggregate"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 3. Hotspot & Tethering Attribution + Honest Privacy Scope Card
        item(key = "hotspot_tethering_disclosure_card") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, roles.userFuncBorder, MaterialTheme.shapes.medium),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.WifiTethering,
                            contentDescription = null,
                            tint = roles.userFuncIconAndBadge
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Hotspot / Tethering & Attribution Scope",
                            style = MaterialTheme.typography.titleMedium,
                            color = roles.userFuncIconAndBadge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "Current Hotspot State: ${if (report?.isHotspotCurrentlyActive == true) "ACTIVE" else "INACTIVE"} • Recorded Hotspot/Tethering Volume: ${DataUsageManager.formatDecimalBytes(report?.hotspotTetheringBytes ?: 0L)}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = report?.hotspotLimitationDisclosure
                            ?: AppDataUsageManager.HOTSPOT_LIMITATION_TEXT,
                        style = MaterialTheme.typography.bodySmall,
                        color = StatusWarningAmber,
                        modifier = Modifier.testTag("hotspot_limitation_text")
                    )
                    Text(
                        text = report?.privacyScopeDisclosure
                            ?: AppDataUsageManager.PRIVACY_SCOPE_DISCLOSURE,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 4. Per-Application Mobile & Wi-Fi Breakdown List
        item(key = "header_per_app_entries") {
            Text(
                text = "Per-Application & System Data Attribution (${report?.entries?.size ?: 0} Buckets)",
                style = MaterialTheme.typography.titleMedium,
                color = roles.adminAccent,
                fontWeight = FontWeight.Bold
            )
        }

        val entries = report?.entries.orEmpty()
        if (entries.isEmpty()) {
            item(key = "empty_app_usage_entries") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Text(
                        text = "No nonzero network buckets recorded for the selected time window.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        } else {
            items(
                items = entries,
                key = { entry -> "app_usage_${entry.uid}_${entry.packageName}" }
            ) { entry ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("app_usage_row_${entry.packageName}"),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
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
                            Text(
                                text = entry.appName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = entry.bucketCategory,
                                style = MaterialTheme.typography.labelSmall,
                                color = roles.adminAccent
                            )
                        }
                        Text(
                            text = entry.packageName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Mobile RX: ${DataUsageManager.formatDecimalBytes(entry.mobileRxBytes)}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "Mobile TX: ${DataUsageManager.formatDecimalBytes(entry.mobileTxBytes)}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Total Mobile: ${DataUsageManager.formatDecimalBytes(entry.totalMobileBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Wi-Fi Total: ${DataUsageManager.formatDecimalBytes(entry.totalWifiBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                }
            }
        }

        // 5. Recent Data Usage Threshold & Top-Consumer Events
        if (dataUsageEvents.isNotEmpty()) {
            item(key = "header_data_usage_events") {
                Text(
                    text = "Recent Data Usage Events (${dataUsageEvents.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = roles.adminAccent,
                    fontWeight = FontWeight.Bold
                )
            }
            items(
                items = dataUsageEvents.take(20),
                key = { ev -> "data_ev_${ev.id}" }
            ) { ev ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "${ev.eventType} • ${ev.appDisplayName}",
                            style = MaterialTheme.typography.titleSmall,
                            color = roles.adminAccent
                        )
                        Text(
                            text = "${PdfReportGenerator.formatFullTimestamp(ev.recordedAtMs)} • ${ev.networkTypeLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(text = ev.summary, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
