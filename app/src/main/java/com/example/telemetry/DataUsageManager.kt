package com.example.telemetry

import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.TrafficStats
import android.os.Build
import android.os.Process
import android.provider.Settings
import com.example.audit.AuditLogManager
import com.example.data.DataUsageEventEntity
import com.example.data.DataUsageSnapshotEntity
import com.example.data.KioskDao
import com.example.data.PolicyConfigEntity
import com.example.data.SecurityAlertEntity
import com.example.security.SecurityHoldManager
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * WHAT THIS CLASS DOES (EXPLAINED FOR A BEGINNER):
 * Measures monthly Mobile Data usage safely across reboots, evaluates **Warning (%)**,
 * **Critical (%)**, and **100% Allowance Exceeded** thresholds, labels measurement freshness
 * (`CURRENT`, `DELAYED`, `ESTIMATED`, `UNAVAILABLE`), logs structured `DataUsageEventEntity` rows,
 * and triggers a persistent **IT Security Hold** when `holdOnDataThreshold` is enabled by IT!
 */
class DataUsageManager(
    private val context: Context,
    private val dao: KioskDao,
    private val auditLogManager: AuditLogManager,
    private val securityHoldManager: SecurityHoldManager? = null,
    private val rawMobileBytesReader: () -> Long = {
        val rx = TrafficStats.getMobileRxBytes()
        val tx = TrafficStats.getMobileTxBytes()
        if (rx == TrafficStats.UNSUPPORTED.toLong() || tx == TrafficStats.UNSUPPORTED.toLong()) {
            -1L
        } else {
            rx + tx
        }
    },
    private val bootSessionReader: () -> String = { readDeviceBootSessionId(context) }
) {

    enum class ThresholdStatus(val displayLabel: String) {
        NORMAL("Within Monthly Limit"),
        WARNING_THRESHOLD_REACHED("Warning Threshold Reached"),
        CRITICAL_THRESHOLD_REACHED("Critical Data Threshold Reached"),
        USAGE_EXCEEDED_THRESHOLD("Monthly Allowance Exceeded — Flagged for IT Review"),
        USAGE_MEASUREMENT_UNAVAILABLE("Usage Measurement Unavailable on Hardware"),
        USAGE_DATA_POTENTIALLY_INCOMPLETE("Estimated (Grant OS Usage Access for Full Historical Buckets)")
    }

    data class DataUsageEvaluation(
        val monthlyBytesUsed: Long,
        val thresholdBytes: Long,
        val status: ThresholdStatus,
        val measurementType: String,
        val freshnessStatus: String = "CURRENT", // CURRENT, DELAYED, ESTIMATED, UNAVAILABLE
        val hasHistoricalUsagePermission: Boolean,
        val samplingNote: String
    )

    fun hasUsageStatsPermission(): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        val isDo = runCatching { dpm?.isDeviceOwnerApp(context.packageName) == true }.getOrDefault(false)
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return isDo
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED || isDo
    }

    suspend fun sampleAndEvaluateUsage(
        config: PolicyConfigEntity,
        activeSimSlot: String,
        carrierName: String,
        isHotspotActive: Boolean
    ): DataUsageEvaluation {
        val nowMs = System.currentTimeMillis()
        val yearMonth = currentYearMonth(nowMs)
        val bootSession = bootSessionReader()
        val hasHistoricalAccess = hasUsageStatsPermission()

        val historicalMonthBytes = if (hasHistoricalAccess) {
            queryHistoricalMonthlyMobileBytes(nowMs)
        } else {
            null
        }

        val lastSnapshot = dao.getLatestDataUsageSnapshot()
        val previousAccumulatedThisMonth = dao.getAccumulatedDeltaBytesForMonth(yearMonth)

        val measurementType: String
        val freshness: String
        val rawReading: Long
        val deltaAdded: Long
        val monthlyTotal: Long

        if (historicalMonthBytes != null && historicalMonthBytes >= 0L) {
            measurementType = "HISTORICAL_NETWORK_STATS_BUCKET"
            freshness = AppDataUsageManager.FRESHNESS_CURRENT
            rawReading = historicalMonthBytes
            deltaAdded = (historicalMonthBytes - previousAccumulatedThisMonth).coerceAtLeast(0L)
            monthlyTotal = historicalMonthBytes
        } else {
            val trafficTotal = rawMobileBytesReader()
            if (trafficTotal < 0L) {
                val snapshot = DataUsageSnapshotEntity(
                    deviceId = config.deviceId,
                    recordedAtMs = nowMs,
                    billingYearMonth = yearMonth,
                    bootSessionId = bootSession,
                    rawCumulativeMobileBytes = -1L,
                    deltaMobileBytesAdded = 0L,
                    monthlyTotalBytes = previousAccumulatedThisMonth,
                    measurementType = "MEASUREMENT_UNAVAILABLE",
                    activeSimSlot = activeSimSlot,
                    carrierName = carrierName,
                    connectionType = "Mobile Data",
                    categoryLabel = "Aggregate Device Telemetry",
                    isHotspotActive = isHotspotActive
                )
                dao.insertDataUsageSnapshot(snapshot)
                return DataUsageEvaluation(
                    monthlyBytesUsed = previousAccumulatedThisMonth,
                    thresholdBytes = config.monthlyDataThresholdBytes,
                    status = ThresholdStatus.USAGE_MEASUREMENT_UNAVAILABLE,
                    measurementType = "MEASUREMENT_UNAVAILABLE",
                    freshnessStatus = AppDataUsageManager.FRESHNESS_UNAVAILABLE,
                    hasHistoricalUsagePermission = false,
                    samplingNote = "Device modem reported TrafficStats.UNSUPPORTED (-1). Verify physical cellular modem on target hardware."
                )
            }

            measurementType = "CUMULATIVE_COUNTER_DELTA"
            freshness = if (hasHistoricalAccess) {
                AppDataUsageManager.FRESHNESS_DELAYED
            } else {
                AppDataUsageManager.FRESHNESS_ESTIMATED
            }
            rawReading = trafficTotal
            deltaAdded = computeSafeCounterDelta(
                lastSnapshot = lastSnapshot,
                currentYearMonth = yearMonth,
                currentBootSession = bootSession,
                currentRawBytes = rawReading
            )
            monthlyTotal = previousAccumulatedThisMonth + deltaAdded
        }

        // Detect Hotspot state change vs previous snapshot
        if (lastSnapshot != null && lastSnapshot.isHotspotActive != isHotspotActive) {
            val hsText = "Hotspot state changed to ${if (isHotspotActive) "ACTIVE" else "INACTIVE"} on $activeSimSlot. ${AppDataUsageManager.HOTSPOT_LIMITATION_TEXT}"
            val hsSeq = auditLogManager.logEvent(
                deviceId = config.deviceId,
                eventType = AuditLogManager.EventTypes.HOTSPOT_STATE_CHANGED,
                summary = hsText,
                simSlot = activeSimSlot,
                relatedService = "HotspotMonitor",
                requiresItReview = isHotspotActive,
                isCriticalSecurityEvent = isHotspotActive
            )
            dao.insertDataUsageEvent(
                DataUsageEventEntity(
                    eventUuid = UUID.randomUUID().toString(),
                    deviceId = config.deviceId,
                    eventType = AuditLogManager.EventTypes.HOTSPOT_STATE_CHANGED,
                    packageNameOrBucket = "android.tethering.hotspot",
                    appDisplayName = "Mobile Hotspot",
                    mobileRxBytes = monthlyTotal,
                    mobileTxBytes = 0L,
                    wifiTotalBytes = 0L,
                    simSlotOrScope = activeSimSlot,
                    networkTypeLabel = if (isHotspotActive) "HOTSPOT_ON" else "HOTSPOT_OFF",
                    recordedAtMs = nowMs,
                    summary = hsText,
                    linkedAuditSequence = hsSeq
                )
            )
        }

        val category = if (isHotspotActive) {
            "Aggregate Mobile Data (Hotspot Interface Active)"
        } else {
            "Aggregate Authorized Device Usage"
        }

        val snapshot = DataUsageSnapshotEntity(
            deviceId = config.deviceId,
            recordedAtMs = nowMs,
            billingYearMonth = yearMonth,
            bootSessionId = bootSession,
            rawCumulativeMobileBytes = rawReading,
            deltaMobileBytesAdded = deltaAdded,
            monthlyTotalBytes = monthlyTotal,
            measurementType = measurementType,
            activeSimSlot = activeSimSlot,
            carrierName = carrierName,
            connectionType = "Mobile Data",
            categoryLabel = category,
            isHotspotActive = isHotspotActive
        )
        dao.insertDataUsageSnapshot(snapshot)

        if (deltaAdded >= 1_000_000L || isHotspotActive) {
            val evType = if (isHotspotActive) "HOTSPOT_USAGE_OBSERVED" else "MOBILE_DATA_SAMPLE"
            val summary = "Recorded ${formatDecimalBytes(deltaAdded)} delta (Monthly total: ${formatDecimalBytes(monthlyTotal)}, Freshness=$freshness) via $measurementType on $carrierName."
            val seq = auditLogManager.logEvent(
                deviceId = config.deviceId,
                eventType = evType,
                summary = summary,
                simSlot = activeSimSlot,
                relatedService = category,
                isCriticalSecurityEvent = false
            )
            dao.insertDataUsageEvent(
                DataUsageEventEntity(
                    eventUuid = UUID.randomUUID().toString(),
                    deviceId = config.deviceId,
                    eventType = "USAGE_STATS_UPDATED",
                    packageNameOrBucket = "aggregate.mobile",
                    appDisplayName = category,
                    mobileRxBytes = monthlyTotal,
                    mobileTxBytes = 0L,
                    wifiTotalBytes = 0L,
                    simSlotOrScope = activeSimSlot,
                    networkTypeLabel = carrierName,
                    recordedAtMs = nowMs,
                    summary = summary,
                    linkedAuditSequence = seq
                )
            )
        }

        return evaluateThresholdsAndRaiseAlerts(
            config = config,
            monthlyTotalBytes = monthlyTotal,
            measurementType = measurementType,
            freshnessStatus = freshness,
            hasHistoricalAccess = hasHistoricalAccess,
            activeSimSlot = activeSimSlot,
            carrierName = carrierName
        )
    }

    fun computeSafeCounterDelta(
        lastSnapshot: DataUsageSnapshotEntity?,
        currentYearMonth: String,
        currentBootSession: String,
        currentRawBytes: Long
    ): Long {
        if (currentRawBytes <= 0L) return 0L
        if (lastSnapshot == null || lastSnapshot.rawCumulativeMobileBytes < 0L) {
            return 0L
        }
        if (lastSnapshot.billingYearMonth != currentYearMonth) {
            return 0L
        }
        return if (
            lastSnapshot.bootSessionId == currentBootSession &&
            currentRawBytes >= lastSnapshot.rawCumulativeMobileBytes
        ) {
            currentRawBytes - lastSnapshot.rawCumulativeMobileBytes
        } else {
            currentRawBytes
        }
    }

    private suspend fun evaluateThresholdsAndRaiseAlerts(
        config: PolicyConfigEntity,
        monthlyTotalBytes: Long,
        measurementType: String,
        freshnessStatus: String,
        hasHistoricalAccess: Boolean,
        activeSimSlot: String,
        carrierName: String
    ): DataUsageEvaluation {
        val threshold = config.monthlyDataThresholdBytes.coerceAtLeast(1_000_000L)
        val warnPct = config.warningPercent.coerceIn(10, 99)
        val critPct = config.criticalDataPercent.coerceIn(warnPct, 100)
        val warningBytes = (threshold * warnPct) / 100L
        val criticalBytes = (threshold * critPct) / 100L
        val nowMs = System.currentTimeMillis()

        val status = when {
            monthlyTotalBytes >= threshold -> ThresholdStatus.USAGE_EXCEEDED_THRESHOLD
            monthlyTotalBytes >= criticalBytes -> ThresholdStatus.CRITICAL_THRESHOLD_REACHED
            monthlyTotalBytes >= warningBytes -> ThresholdStatus.WARNING_THRESHOLD_REACHED
            !hasHistoricalAccess -> ThresholdStatus.USAGE_DATA_POTENTIALLY_INCOMPLETE
            else -> ThresholdStatus.NORMAL
        }

        if (monthlyTotalBytes >= threshold) {
            val existing = dao.getActiveAlertByType("USAGE_EXCEEDED_THRESHOLD")
            if (existing == null) {
                val msg = "Monthly mobile data (${formatDecimalBytes(monthlyTotalBytes)}) reached/exceeded configured allowance (${formatDecimalBytes(threshold)} Decimal) on $activeSimSlot ($carrierName). Method: $measurementType ($freshnessStatus)."
                val auditSeq = auditLogManager.logEvent(
                    deviceId = config.deviceId,
                    eventType = AuditLogManager.EventTypes.DATA_THRESHOLD_EXCEEDED,
                    summary = msg,
                    simSlot = activeSimSlot,
                    relatedService = "DataUsageManager",
                    requiresItReview = true,
                    isCriticalSecurityEvent = true
                )
                if (config.alertOnDataThreshold) {
                    dao.insertSecurityAlert(
                        SecurityAlertEntity(
                            alertUuid = UUID.randomUUID().toString(),
                            deviceId = config.deviceId,
                            alertType = "USAGE_EXCEEDED_THRESHOLD",
                            severity = "CRITICAL",
                            title = "Monthly Mobile Data Threshold Exceeded",
                            details = "$msg Employees cannot clear this alert; IT Administrator review is required.",
                            createdAtMs = nowMs,
                            sourceAuditSequence = auditSeq
                        )
                    )
                }
                dao.insertDataUsageEvent(
                    DataUsageEventEntity(
                        eventUuid = UUID.randomUUID().toString(),
                        deviceId = config.deviceId,
                        eventType = AuditLogManager.EventTypes.DATA_THRESHOLD_EXCEEDED,
                        packageNameOrBucket = "threshold.exceeded",
                        appDisplayName = "Monthly Allowance Limit",
                        mobileRxBytes = monthlyTotalBytes,
                        mobileTxBytes = 0L,
                        wifiTotalBytes = 0L,
                        simSlotOrScope = activeSimSlot,
                        networkTypeLabel = carrierName,
                        recordedAtMs = nowMs,
                        summary = msg,
                        linkedAuditSequence = auditSeq
                    )
                )
                securityHoldManager?.evaluateAndTriggerHoldIfConfigured(
                    category = SecurityHoldManager.HoldTriggerCategory.DATA_THRESHOLD,
                    eventType = AuditLogManager.EventTypes.DATA_THRESHOLD_EXCEEDED,
                    publicReasonHeadline = "Monthly company mobile data threshold has been exceeded.",
                    simSlotLabel = activeSimSlot,
                    internalDetails = msg,
                    sourceAuditSequence = auditSeq
                )
            }
        } else if (monthlyTotalBytes >= criticalBytes) {
            val existing = dao.getActiveAlertByType("CRITICAL_THRESHOLD_REACHED")
            if (existing == null) {
                val msg = "Mobile data (${formatDecimalBytes(monthlyTotalBytes)}) reached critical ${critPct}% threshold of ${formatDecimalBytes(threshold)} limit on $activeSimSlot."
                val auditSeq = auditLogManager.logEvent(
                    deviceId = config.deviceId,
                    eventType = AuditLogManager.EventTypes.DATA_CRITICAL_REACHED,
                    summary = msg,
                    simSlot = activeSimSlot,
                    relatedService = "DataUsageManager",
                    requiresItReview = true,
                    isCriticalSecurityEvent = true
                )
                if (config.alertOnDataThreshold) {
                    dao.insertSecurityAlert(
                        SecurityAlertEntity(
                            alertUuid = UUID.randomUUID().toString(),
                            deviceId = config.deviceId,
                            alertType = "CRITICAL_THRESHOLD_REACHED",
                            severity = "CRITICAL",
                            title = "Critical Mobile Data Level ($critPct%)",
                            details = msg,
                            createdAtMs = nowMs,
                            sourceAuditSequence = auditSeq
                        )
                    )
                }
                securityHoldManager?.evaluateAndTriggerHoldIfConfigured(
                    category = SecurityHoldManager.HoldTriggerCategory.DATA_THRESHOLD,
                    eventType = AuditLogManager.EventTypes.DATA_CRITICAL_REACHED,
                    publicReasonHeadline = "Critical company mobile data threshold ($critPct%) has been reached.",
                    simSlotLabel = activeSimSlot,
                    internalDetails = msg,
                    sourceAuditSequence = auditSeq
                )
            }
        } else if (monthlyTotalBytes >= warningBytes) {
            val existing = dao.getActiveAlertByType("WARNING_THRESHOLD_REACHED")
            if (existing == null) {
                val msg = "Monthly mobile data (${formatDecimalBytes(monthlyTotalBytes)}) reached ${warnPct}% warning level of ${formatDecimalBytes(threshold)} limit."
                val auditSeq = auditLogManager.logEvent(
                    deviceId = config.deviceId,
                    eventType = AuditLogManager.EventTypes.DATA_WARNING_REACHED,
                    summary = msg,
                    simSlot = activeSimSlot,
                    relatedService = "DataUsageManager",
                    requiresItReview = true,
                    isCriticalSecurityEvent = true
                )
                if (config.alertOnDataThreshold) {
                    dao.insertSecurityAlert(
                        SecurityAlertEntity(
                            alertUuid = UUID.randomUUID().toString(),
                            deviceId = config.deviceId,
                            alertType = "WARNING_THRESHOLD_REACHED",
                            severity = "WARNING",
                            title = "Mobile Data Approaching Monthly Limit ($warnPct%)",
                            details = msg,
                            createdAtMs = nowMs,
                            sourceAuditSequence = auditSeq
                        )
                    )
                }
            }
        }

        val note = if (hasHistoricalAccess) {
            "Freshness: $freshnessStatus • Measured via Android NetworkStatsManager (OS buckets update periodically with brief sampling delay)."
        } else {
            "Freshness: $freshnessStatus • Measured via reboot-aware TrafficStats delta counters (grant Usage Access in Admin Console for per-app OS buckets)."
        }

        return DataUsageEvaluation(
            monthlyBytesUsed = monthlyTotalBytes,
            thresholdBytes = threshold,
            status = status,
            measurementType = measurementType,
            freshnessStatus = freshnessStatus,
            hasHistoricalUsagePermission = hasHistoricalAccess,
            samplingNote = note
        )
    }

    @Suppress("DEPRECATION")
    private fun queryHistoricalMonthlyMobileBytes(nowMs: Long): Long? {
        val nsm = runCatching {
            context.getSystemService(Context.NETWORK_STATS_SERVICE) as? NetworkStatsManager
        }.getOrNull() ?: return null
        val startOfMonthCal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return runCatching {
            val bucket = nsm.querySummaryForDevice(
                ConnectivityManager.TYPE_MOBILE,
                null,
                startOfMonthCal.timeInMillis,
                nowMs
            )
            bucket.rxBytes + bucket.txBytes
        }.getOrNull()
    }

    companion object {
        const val ONE_DECIMAL_MB = 1_000_000L
        const val ONE_DECIMAL_GB = 1_000_000_000L
        const val DEFAULT_TWO_DECIMAL_GB = 2_000_000_000L

        fun currentYearMonth(timestampMs: Long = System.currentTimeMillis()): String {
            return SimpleDateFormat("yyyy-MM", Locale.US).format(Date(timestampMs))
        }

        fun formatDecimalBytes(bytes: Long): String {
            if (bytes < 0L) return "Unavailable"
            return when {
                bytes >= ONE_DECIMAL_GB -> String.format(Locale.US, "%.2f GB (%d MB)", bytes / 1_000_000_000.0, bytes / ONE_DECIMAL_MB)
                bytes >= ONE_DECIMAL_MB -> String.format(Locale.US, "%.1f MB", bytes / 1_000_000.0)
                bytes >= 1_000L -> String.format(Locale.US, "%.1f KB", bytes / 1_000.0)
                else -> "$bytes B"
            }
        }

        private fun readDeviceBootSessionId(context: Context): String {
            val bootCount = runCatching {
                Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
            }.getOrDefault(-1)
            return if (bootCount >= 0) "BOOT_$bootCount" else "BOOT_FALLBACK"
        }
    }
}
