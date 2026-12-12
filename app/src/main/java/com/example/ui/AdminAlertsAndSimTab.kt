package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.SimCardAlert
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.DeviceBaselineEntity
import com.example.data.SecurityAlertEntity
import com.example.data.SimEventHistoryEntity
import com.example.data.SimStateSnapshotEntity
import com.example.reporting.PdfReportGenerator
import com.example.reporting.ReportVisualGroup
import com.example.telemetry.SimStatusManager
import com.example.ui.components.ResponsiveLabelValueRow
import com.example.ui.theme.LocalKioskRoleColors
import com.example.ui.theme.StatusAlertCrimson
import com.example.ui.theme.StatusVerifiedGreen
import com.example.ui.theme.StatusWarningAmber

/**
 * WHAT THIS FILE DOES (EXPLAINED FOR A BEGINNER):
 * Implements the crash-proof, paginated **`IT ADMIN -> ALERTS & SIM`** dashboard!
 *
 * WHY THE OLD SCREEN CRASHED & HOW THIS FIXES IT (PHASE 1):
 * Previously, both `SecurityAlertEntity` (`id = 1, 2, 3...`) and `SimStateSnapshotEntity`
 * (`id = 1, 2, 3...`) were placed inside the SAME `LazyColumn` with bare numeric keys (`key = { it.id }`).
 * As soon as a SIM removal alert (`id = 1`) and SIM snapshot (`id = 1`) existed together, Jetpack
 * Compose crashed with `IllegalArgumentException: Key "1" was already used`!
 * Here, EVERY list section uses **strictly unique prefixed keys** (`"slot_..."`, `"alert_..."`,
 * `"simev_..."`, `"simsnap_..."`) AND bounded Room queries with `"Load More"` pagination!
 *
 * MULTI-SLOT SIM MONITORING (PHASES 2 & 3):
 * - Automatically displays **all physical SIM slots** supported by the phone (`SIM SLOT 1`,
 *   `SIM SLOT 2` on dual-SIM devices—even if Slot 2 is empty!), never hardcoding Slot 1 only.
 * - Color-coded status badges: **Green** (Present & Ready), **Grey** (Empty Slot), **Amber**
 *   (Not Ready / Partial Info), **Red** (Error or Tamper/Removal Event).
 * - Displays Econet / NetOne / Telecel / Other / Unknown classification, phone number (or exact
 *   unavailable text), ICCID restriction text, MCC-MNC, and expandable SIM incident history.
 */
@Composable
fun AdminAlertsAndSimTab(
    liveSimSlots: List<SimStatusManager.ObservedSimSlot>,
    alerts: List<SecurityAlertEntity>,
    totalAlertCount: Int,
    simEvents: List<SimEventHistoryEntity>,
    totalSimEventCount: Int,
    simSnapshots: List<SimStateSnapshotEntity>,
    onRefreshSimHardware: () -> Unit,
    onResolveAlert: (SecurityAlertEntity, String) -> Unit,
    onReviewSimIncident: (SimEventHistoryEntity, String) -> Unit,
    onLoadMoreAlerts: () -> Unit,
    onLoadMoreSimEvents: () -> Unit,
    deviceBaseline: DeviceBaselineEntity? = null
) {
    val roles = LocalKioskRoleColors.current
    var selectedFilter by rememberSaveable { mutableStateOf("ALL") } // ALL, ALERTS, SIM_EVENTS, SNAPSHOTS

    val openAlertCount = alerts.count { !it.isResolvedByAdmin }
    val unreviewedSimCount = simEvents.count { !it.isReviewedByIt }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 760.dp)
            .padding(14.dp)
            .testTag("admin_alerts_sim_lazy_list"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Live Multi-Slot SIM Hardware Header
        item(key = "header_live_sim_slots") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Physical SIM Slots (${liveSimSlots.size} Detected)",
                        style = MaterialTheme.typography.titleLarge,
                        color = roles.adminAccent
                    )
                    Text(
                        text = "Event-driven + periodic hardware verification across all device modem slots.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = onRefreshSimHardware,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("refresh_sim_slots_button")
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh SIM Slots", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Check Now")
                }
            }
        }

        if (liveSimSlots.isEmpty()) {
            item(key = "empty_live_sim_slots") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Text(
                        text = "Inspecting device modem slots... Tap 'Check Now' if SIM state has not loaded yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        } else {
            items(
                items = liveSimSlots,
                key = { slot -> "slot_card_${slot.slotIndex}" }
            ) { slot ->
                PhysicalSimSlotCard(slot = slot)
            }
        }

        // 1b. Device Monitoring & Baseline Summary Card (Phase 6)
        item(key = "device_monitoring_baseline_card") {
            val baseStatus = deviceBaseline?.baselineStatus ?: DeviceBaselineEntity.STATUS_NOT_CREATED
            val baselineAccent = when (baseStatus) {
                DeviceBaselineEntity.STATUS_ESTABLISHED -> StatusVerifiedGreen
                DeviceBaselineEntity.STATUS_INITIALISING -> StatusWarningAmber
                else -> ReportVisualGroup.DEVICE_AND_BASELINE.composeAccentColor()
            }
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.2.dp, baselineAccent.copy(alpha = 0.7f), MaterialTheme.shapes.medium)
                    .testTag("device_monitoring_baseline_card"),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = "DEVICE MONITORING & BASELINE",
                        style = MaterialTheme.typography.titleMedium,
                        color = baselineAccent,
                        fontWeight = FontWeight.Bold
                    )
                    HorizontalDivider()
                    ResponsiveLabelValueRow("Baseline Status", baseStatus)
                    ResponsiveLabelValueRow(
                        "Last Reconciliation",
                        PdfReportGenerator.formatFullTimestamp(deviceBaseline?.lastReconciledAtMs ?: 0L)
                    )
                    ResponsiveLabelValueRow(
                        "Last Boot Event",
                        PdfReportGenerator.formatFullTimestamp(deviceBaseline?.lastBootAtMs ?: 0L)
                    )
                    ResponsiveLabelValueRow(
                        "Timezone & Auto Clock",
                        "${deviceBaseline?.lastReconciledTimezoneId?.ifBlank { java.util.TimeZone.getDefault().id } ?: java.util.TimeZone.getDefault().id} • AutoTime=${if (deviceBaseline?.baselineAutoTimeEnabled != false) "ON" else "OFF"}, AutoTZ=${if (deviceBaseline?.baselineAutoTimeZoneEnabled != false) "ON" else "OFF"}"
                    )
                    ResponsiveLabelValueRow(
                        "Clock Monitoring Status",
                        deviceBaseline?.lastClockStatus ?: "INITIAL_CLOCK_BASELINE"
                    )
                }
            }
        }

        // 2. Section Filter Bar
        item(key = "filter_bar_alerts_sim") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "ALL" to "All",
                        "ALERTS" to "Alerts ($openAlertCount Open)",
                        "SIM_EVENTS" to "SIM History (${simEvents.size})",
                        "SNAPSHOTS" to "Snapshots"
                    ).forEach { (code, label) ->
                        FilterChip(
                            selected = selectedFilter == code,
                            onClick = { selectedFilter = code },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("alerts_sim_filter_$code")
                        )
                    }
                }
            }
        }

        // 3. Security, Billing, Data & SIM Alerts Section
        if (selectedFilter == "ALL" || selectedFilter == "ALERTS") {
            item(key = "section_title_security_alerts") {
                Text(
                    text = "Security, Data & SIM Alerts ($openAlertCount Open / $totalAlertCount Total)",
                    style = MaterialTheme.typography.titleMedium,
                    color = roles.adminAccent,
                    fontWeight = FontWeight.Bold
                )
            }

            if (alerts.isEmpty()) {
                item(key = "empty_security_alerts") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Text(
                            text = "No unresolved security, threshold, or SIM alerts recorded.",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            } else {
                items(
                    items = alerts,
                    key = { alert -> "alert_${alert.id}" }
                ) { alert ->
                    SecurityAlertItemCard(
                        alert = alert,
                        onResolveAlert = onResolveAlert
                    )
                }

                if (alerts.size < totalAlertCount) {
                    item(key = "btn_load_more_alerts") {
                        OutlinedButton(
                            onClick = onLoadMoreAlerts,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("load_more_alerts_button")
                        ) {
                            Text("Load More Alerts (Showing ${alerts.size} of $totalAlertCount)")
                        }
                    }
                }
            }
        }

        // 4. Expandable SIM Incident & State Transition History
        if (selectedFilter == "ALL" || selectedFilter == "SIM_EVENTS") {
            item(key = "section_title_sim_events") {
                Text(
                    text = "SIM Incident & Transition Log ($unreviewedSimCount Unreviewed / $totalSimEventCount Total)",
                    style = MaterialTheme.typography.titleMedium,
                    color = roles.adminAccent,
                    fontWeight = FontWeight.Bold
                )
            }

            if (simEvents.isEmpty()) {
                item(key = "empty_sim_events") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Text(
                            text = "No SIM insertion, removal, replacement, or radio transition events logged yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            } else {
                items(
                    items = simEvents,
                    key = { ev -> "simev_${ev.id}" }
                ) { ev ->
                    ExpandableSimIncidentCard(
                        event = ev,
                        onReviewSimIncident = onReviewSimIncident
                    )
                }

                if (simEvents.size < totalSimEventCount) {
                    item(key = "btn_load_more_sim_events") {
                        OutlinedButton(
                            onClick = onLoadMoreSimEvents,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("load_more_sim_events_button")
                        ) {
                            Text("Load More SIM Events (Showing ${simEvents.size} of $totalSimEventCount)")
                        }
                    }
                }
            }
        }

        // 5. Raw SIM Slot Observations
        if (selectedFilter == "ALL" || selectedFilter == "SNAPSHOTS") {
            item(key = "section_title_sim_snapshots") {
                Text(
                    text = "Recent Raw SIM Slot Snapshots (${simSnapshots.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = roles.adminAccent,
                    fontWeight = FontWeight.Bold
                )
            }

            items(
                items = simSnapshots,
                key = { snap -> "simsnap_${snap.id}" }
            ) { sim ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "${sim.slotLabel}: ${sim.slotAvailability} (${sim.simStateLabel}) • ${sim.telecomProviderCategory} (${sim.carrierName})",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "${PdfReportGenerator.formatFullTimestamp(sim.observedAtMs)} | ${sim.subscriptionIdLabel} | MCC-MNC: ${sim.operatorMccMnc}",
                            style = MaterialTheme.typography.labelSmall
                        )
                        Text(
                            text = "Phone: ${sim.phoneNumberLabel}\nICCID: ${sim.simIdentifierLabel}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PhysicalSimSlotCard(slot: SimStatusManager.ObservedSimSlot) {
    val badgeColor = when (slot.statusSeverity) {
        "GREEN" -> StatusVerifiedGreen
        "RED" -> StatusAlertCrimson
        "AMBER" -> StatusWarningAmber
        else -> Color(0xFF64748B) // GREY for empty physical slot
    }
    val statusBadgeText = when (slot.slotStateClassification) {
        SimStatusManager.SLOT_STATE_PRESENT -> if (slot.statusSeverity == "RED") "ALERT / ERROR" else "PRESENT & READY"
        SimStatusManager.SLOT_STATE_EMPTY -> "EMPTY / NO SIM PRESENT"
        SimStatusManager.SLOT_STATE_LOCKED -> "LOCKED"
        SimStatusManager.SLOT_STATE_NOT_READY -> "NOT READY"
        SimStatusManager.SLOT_STATE_TEMPORARILY_UNAVAILABLE -> "TEMP UNAVAILABLE"
        SimStatusManager.SLOT_STATE_UNSUPPORTED -> "UNSUPPORTED"
        else -> when (slot.statusSeverity) {
            "GREEN" -> "PRESENT & READY"
            "RED" -> "ALERT / ERROR"
            "AMBER" -> "PARTIAL / NOT READY"
            else -> "UNKNOWN"
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.5.dp, badgeColor, MaterialTheme.shapes.medium)
            .testTag("sim_slot_card_${slot.slotIndex}"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (slot.statusSeverity == "RED") Icons.Filled.SimCardAlert else Icons.Filled.SimCard,
                        contentDescription = slot.slotLabel,
                        tint = badgeColor,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = slot.slotLabel,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(badgeColor)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = statusBadgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            HorizontalDivider()

            SimFieldLine("Slot Classification", "${slot.slotStateClassification} (${slot.slotAvailability})")
            SimFieldLine("SIM State", slot.simStateLabel)
            SimFieldLine(
                "Telecom Provider",
                "${slot.telecomProviderCategory} (Carrier: ${slot.carrierName})"
            )
            SimFieldLine(
                "Network Operator",
                "${slot.networkOperatorName} (MCC-MNC: ${slot.operatorMccMnc})"
            )
            SimFieldLine("Mobile Network Status", slot.mobileNetworkStatus)
            SimFieldLine("Subscription ID", slot.subscriptionIdLabel)
            SimFieldLine("Registered Phone Number", slot.phoneNumberLabel)
            SimFieldLine("SIM Serial (ICCID)", slot.simIdentifierLabel)
            SimFieldLine(
                "Last State Change",
                if (slot.lastStateChangeAtMs > 0L) {
                    PdfReportGenerator.formatFullTimestamp(slot.lastStateChangeAtMs)
                } else {
                    "Initial Check"
                }
            )
            SimFieldLine(
                "Last Monitoring Check",
                PdfReportGenerator.formatFullTimestamp(slot.lastCheckAtMs)
            )
        }
    }
}

@Composable
private fun SimFieldLine(label: String, value: String) {
    ResponsiveLabelValueRow(
        label = label,
        value = value,
        isMonospaceValue = label.contains("ICCID") || label.contains("Subscription")
    )
}

@Composable
private fun SecurityAlertItemCard(
    alert: SecurityAlertEntity,
    onResolveAlert: (SecurityAlertEntity, String) -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var expanded by rememberSaveable(alert.id) { mutableStateOf(!alert.isResolvedByAdmin) }
    var noteInput by rememberSaveable(alert.id) {
        mutableStateOf("Verified with employee and telecom statement.")
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
            .testTag("security_alert_card_${alert.id}"),
        colors = CardDefaults.cardColors(
            containerColor = if (alert.isResolvedByAdmin) {
                MaterialTheme.colorScheme.surface
            } else {
                roles.alertSurfaceCritical
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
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
                        imageVector = if (alert.isResolvedByAdmin) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                        contentDescription = null,
                        tint = if (alert.isResolvedByAdmin) StatusVerifiedGreen else roles.alertAccentCritical,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "${alert.title} (#${alert.sourceAuditSequence})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand"
                )
            }

            Text(
                text = PdfReportGenerator.formatFullTimestamp(alert.createdAtMs),
                style = MaterialTheme.typography.labelSmall
            )

            if (expanded) {
                Text(text = alert.details, style = MaterialTheme.typography.bodySmall)
                if (alert.isResolvedByAdmin) {
                    Text(
                        text = "RESOLVED (Seq #${alert.resolutionAuditSequence}): ${alert.resolutionNotes}",
                        style = MaterialTheme.typography.labelSmall,
                        color = StatusVerifiedGreen
                    )
                } else {
                    OutlinedTextField(
                        value = noteInput,
                        onValueChange = { noteInput = it },
                        label = { Text("IT Resolution Note") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("resolve_note_${alert.id}")
                    )
                    Button(
                        onClick = { onResolveAlert(alert, noteInput) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = roles.adminButtonBg,
                            contentColor = roles.adminOnButton
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("resolve_alert_btn_${alert.id}")
                    ) {
                        Text("Record Resolution")
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpandableSimIncidentCard(
    event: SimEventHistoryEntity,
    onReviewSimIncident: (SimEventHistoryEntity, String) -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var expanded by rememberSaveable(event.id) { mutableStateOf(false) }
    var reviewNote by rememberSaveable(event.id) {
        mutableStateOf("SIM transition verified by IT Administrator.")
    }

    val isCritical = event.eventType == "SIM_REMOVED" || event.eventType == "SIM_REPLACED"
    val accent = when {
        isCritical && !event.isReviewedByIt -> StatusAlertCrimson
        event.confidenceLevel == SimStatusManager.CONFIDENCE_INFERRED -> StatusWarningAmber
        else -> StatusVerifiedGreen
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, accent.copy(alpha = 0.5f), MaterialTheme.shapes.medium)
            .clickable { expanded = !expanded }
            .testTag("sim_incident_card_${event.id}"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${event.slotLabel} • ${event.eventType}",
                    style = MaterialTheme.typography.titleSmall,
                    color = accent,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = event.confidenceLevel,
                    style = MaterialTheme.typography.labelSmall,
                    color = accent
                )
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "Collapse details" else "Expand details"
                )
            }

            Text(
                text = "${PdfReportGenerator.formatFullTimestamp(event.occurredAtMs)} • Method: ${event.detectionMethod}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (expanded) {
                HorizontalDivider()
                SimFieldLine("Previous Provider / SIM", "${event.previousProvider} (${event.previousSimIdentity})")
                SimFieldLine("New Provider / SIM", "${event.newProvider} (${event.newSimIdentity})")
                SimFieldLine("Previous Phone", event.previousPhoneNumber)
                SimFieldLine("New Phone", event.newPhoneNumber)
                Text(
                    text = event.summaryDetails,
                    style = MaterialTheme.typography.bodySmall
                )

                if (event.isReviewedByIt) {
                    Text(
                        text = "Reviewed by ${event.reviewedByAdmin}: ${event.reviewNotes}",
                        style = MaterialTheme.typography.labelSmall,
                        color = StatusVerifiedGreen
                    )
                } else {
                    OutlinedTextField(
                        value = reviewNote,
                        onValueChange = { reviewNote = it },
                        label = { Text("IT Review Comment") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = { onReviewSimIncident(event, reviewNote) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = roles.adminButtonBg,
                            contentColor = roles.adminOnButton
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("review_sim_event_btn_${event.id}")
                    ) {
                        Text("Mark Incident Reviewed")
                    }
                }
            }
        }
    }
}
