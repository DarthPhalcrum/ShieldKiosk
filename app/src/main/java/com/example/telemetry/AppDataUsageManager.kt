package com.example.telemetry

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.TrafficStats
import android.os.Build
import android.os.Process
import com.example.audit.AuditLogManager
import com.example.data.DataUsageEventEntity
import com.example.data.KioskDao
import com.example.data.PolicyConfigEntity
import java.util.Calendar
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * WHAT THIS CLASS DOES (EXPLAINED FOR A BEGINNER):
 * Answers the IT Administrator's question: *"Which installed applications used the company SIM's
 * mobile data (and Wi-Fi) today, this week, or this month—and was Hotspot/Tethering used?"*
 *
 * HOW IT WORKS HONESTLY WITHIN ANDROID PRIVACY RULES:
 * 1. Uses Android's official `NetworkStatsManager.querySummary()` when `PACKAGE_USAGE_STATS` (Usage
 *    Access) or Device Owner privileges are active, grouping byte buckets by app UID/package and
 *    separating **Mobile Received (RX)**, **Mobile Sent (TX)**, **Total Mobile**, **Wi-Fi**,
 *    **Tethering / Hotspot (`UID_TETHERING`)**, **Removed Apps (`UID_REMOVED`)**, and **Android System**.
 * 2. Supports IT date filters (**Today**, **Last 7 Days**, **Current Month**, **Custom Date Range**)
 *    and **SIM Scope** (per-SIM where subscriber identity is accessible, or honestly labeled
 *    **Aggregate Across SIMs** on Android 10+ where `getSubscriberId` is restricted).
 * 3. **Strict Privacy & Honesty**:
 *    - Always states `"Per-device hotspot data attribution is unavailable on this device."` because
 *      stock Android exposes total hotspot tethering bytes (`UID_TETHERING`) rather than per-connected
 *      client MAC/IP totals.
 *    - NEVER inspects or claims knowledge of websites visited, URLs, videos watched, search queries,
 *      or message contents!
 */
class AppDataUsageManager(
    private val context: Context,
    private val dao: KioskDao,
    private val auditLogManager: AuditLogManager,
    private val customReportProvider: ((PeriodFilter, Long, Long, String) -> AppUsageReport)? = null
) {

    enum class PeriodFilter(val displayLabel: String) {
        TODAY("Today"),
        LAST_7_DAYS("Last 7 Days"),
        CURRENT_MONTH("Current Month"),
        CUSTOM_RANGE("Custom Range")
    }

    data class AppUsageEntry(
        val uid: Int,
        val appName: String,
        val packageName: String,
        val bucketCategory: String, // "APP", "HOTSPOT_TETHERING", "SYSTEM_OS", "REMOVED_APPS", "OTHER_UNCLASSIFIED"
        val mobileRxBytes: Long,
        val mobileTxBytes: Long,
        val wifiRxBytes: Long,
        val wifiTxBytes: Long
    ) {
        val totalMobileBytes: Long get() = mobileRxBytes + mobileTxBytes
        val totalWifiBytes: Long get() = wifiRxBytes + wifiTxBytes
    }

    data class AppUsageReport(
        val periodFilter: PeriodFilter,
        val periodDescription: String,
        val startTimeMs: Long,
        val endTimeMs: Long,
        val simScopeLabel: String,
        val isPerSimSupported: Boolean,
        val hasUsageStatsAccess: Boolean,
        val freshnessStatus: String, // "CURRENT", "DELAYED", "ESTIMATED", "UNAVAILABLE"
        val totalMobileRxBytes: Long,
        val totalMobileTxBytes: Long,
        val totalMobileBytes: Long,
        val totalWifiBytes: Long,
        val hotspotTetheringBytes: Long,
        val isHotspotCurrentlyActive: Boolean,
        val hotspotLimitationDisclosure: String = HOTSPOT_LIMITATION_TEXT,
        val privacyScopeDisclosure: String = PRIVACY_SCOPE_DISCLOSURE,
        val entries: List<AppUsageEntry>,
        val lastUpdatedAtMs: Long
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

    /**
     * Queries per-application Mobile (RX/TX) and Wi-Fi usage for the requested period, logs notable
     * top-consumer updates into `data_usage_events`, and returns a structured `AppUsageReport`.
     */
    suspend fun queryAppUsageReport(
        config: PolicyConfigEntity,
        periodFilter: PeriodFilter = PeriodFilter.CURRENT_MONTH,
        customStartMs: Long? = null,
        customEndMs: Long? = null,
        requestedSimScope: String = "AGGREGATE",
        isHotspotCurrentlyActive: Boolean = false,
        recordSummaryEvent: Boolean = false
    ): AppUsageReport = withContext(Dispatchers.IO) {
        val nowMs = System.currentTimeMillis()
        val (startMs, endMs, periodDesc) = resolveTimeWindow(periodFilter, nowMs, customStartMs, customEndMs)

        customReportProvider?.let { provider ->
            val provided = provider(periodFilter, startMs, endMs, requestedSimScope)
            if (recordSummaryEvent) {
                logTopConsumerEventIfNeeded(config, provided)
            }
            return@withContext provided
        }

        val hasAccess = hasUsageStatsPermission()
        if (!hasAccess) {
            // Honest degraded report when Usage Access has not yet been granted in OS settings
            val selfRx = TrafficStats.getUidRxBytes(Process.myUid()).coerceAtLeast(0L)
            val selfTx = TrafficStats.getUidTxBytes(Process.myUid()).coerceAtLeast(0L)
            val deviceMobTotal = run {
                val r = TrafficStats.getMobileRxBytes()
                val t = TrafficStats.getMobileTxBytes()
                if (r >= 0L && t >= 0L) r + t else 0L
            }
            val unattributed = (deviceMobTotal - (selfRx + selfTx)).coerceAtLeast(0L)
            val fallbackEntries = buildList {
                add(
                    AppUsageEntry(
                        uid = Process.myUid(),
                        appName = "ShieldKiosk (This App Since Boot)",
                        packageName = context.packageName,
                        bucketCategory = "APP",
                        mobileRxBytes = selfRx,
                        mobileTxBytes = selfTx,
                        wifiRxBytes = 0L,
                        wifiTxBytes = 0L
                    )
                )
                if (unattributed > 0L) {
                    add(
                        AppUsageEntry(
                            uid = -999,
                            appName = "Other Apps / Unclassified (Grant Usage Access for Per-App Breakdown)",
                            packageName = "unclassified.aggregate.os",
                            bucketCategory = "OTHER_UNCLASSIFIED",
                            mobileRxBytes = unattributed,
                            mobileTxBytes = 0L,
                            wifiRxBytes = 0L,
                            wifiTxBytes = 0L
                        )
                    )
                }
            }
            return@withContext AppUsageReport(
                periodFilter = periodFilter,
                periodDescription = "$periodDesc (Boot-Session Estimate — Grant OS Usage Access for Full Per-App History)",
                startTimeMs = startMs,
                endTimeMs = endMs,
                simScopeLabel = "Aggregate (Per-App OS Usage Access Not Yet Granted)",
                isPerSimSupported = false,
                hasUsageStatsAccess = false,
                freshnessStatus = FRESHNESS_ESTIMATED,
                totalMobileRxBytes = fallbackEntries.sumOf { it.mobileRxBytes },
                totalMobileTxBytes = fallbackEntries.sumOf { it.mobileTxBytes },
                totalMobileBytes = deviceMobTotal,
                totalWifiBytes = 0L,
                hotspotTetheringBytes = 0L,
                isHotspotCurrentlyActive = isHotspotCurrentlyActive,
                entries = fallbackEntries,
                lastUpdatedAtMs = nowMs
            )
        }

        val nsm = context.getSystemService(Context.NETWORK_STATS_SERVICE) as? NetworkStatsManager
            ?: return@withContext AppUsageReport(
                periodFilter = periodFilter,
                periodDescription = periodDesc,
                startTimeMs = startMs,
                endTimeMs = endMs,
                simScopeLabel = "Unavailable (No NetworkStatsManager)",
                isPerSimSupported = false,
                hasUsageStatsAccess = true,
                freshnessStatus = FRESHNESS_UNAVAILABLE,
                totalMobileRxBytes = 0L,
                totalMobileTxBytes = 0L,
                totalMobileBytes = 0L,
                totalWifiBytes = 0L,
                hotspotTetheringBytes = 0L,
                isHotspotCurrentlyActive = isHotspotCurrentlyActive,
                entries = emptyList(),
                lastUpdatedAtMs = nowMs
            )

        // On Android 10+ (API 29+), passing null subscriberId aggregates all mobile interfaces cleanly;
        // per-SIM subscriberId is restricted by Android 10+ privacy rules unless privileged carrier/system access exists.
        val perSimSupported = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && requestedSimScope != "AGGREGATE"
        val effectiveSimScopeLabel = if (requestedSimScope == "AGGREGATE") {
            "Aggregate (All Active SIMs)"
        } else if (!perSimSupported) {
            "Aggregate (Per-SIM Subscriber ID Restricted by Android 10+)"
        } else {
            requestedSimScope
        }

        val mobileByUid = querySummaryBucketsByUid(nsm, ConnectivityManager.TYPE_MOBILE, startMs, endMs)
        val wifiByUid = querySummaryBucketsByUid(nsm, ConnectivityManager.TYPE_WIFI, startMs, endMs)
        val allUids = (mobileByUid.keys + wifiByUid.keys).toSet()

        val pm = context.packageManager
        val entries = allUids.mapNotNull { uid ->
            val mob = mobileByUid[uid] ?: (0L to 0L)
            val wifi = wifiByUid[uid] ?: (0L to 0L)
            if (mob.first + mob.second + wifi.first + wifi.second <= 0L) {
                return@mapNotNull null
            }
            val (name, pkg, cat) = resolveUidIdentity(pm, uid)
            AppUsageEntry(
                uid = uid,
                appName = name,
                packageName = pkg,
                bucketCategory = cat,
                mobileRxBytes = mob.first,
                mobileTxBytes = mob.second,
                wifiRxBytes = wifi.first,
                wifiTxBytes = wifi.second
            )
        }.sortedWith(
            compareByDescending<AppUsageEntry> { it.totalMobileBytes }
                .thenByDescending { it.totalWifiBytes }
                .thenBy { it.appName.lowercase() }
        )

        val totalMobRx = entries.sumOf { it.mobileRxBytes }
        val totalMobTx = entries.sumOf { it.mobileTxBytes }
        val totalWifi = entries.sumOf { it.totalWifiBytes }
        val hotspotBytes = entries
            .filter { it.bucketCategory == "HOTSPOT_TETHERING" }
            .sumOf { it.totalMobileBytes }

        // NetworkStatsManager flushes periodic OS buckets (~every few minutes), so label DELAYED/CURRENT accurately
        val freshness = if (entries.isNotEmpty() || totalMobRx + totalMobTx == 0L) {
            FRESHNESS_CURRENT
        } else {
            FRESHNESS_DELAYED
        }

        val report = AppUsageReport(
            periodFilter = periodFilter,
            periodDescription = periodDesc,
            startTimeMs = startMs,
            endTimeMs = endMs,
            simScopeLabel = effectiveSimScopeLabel,
            isPerSimSupported = perSimSupported,
            hasUsageStatsAccess = true,
            freshnessStatus = freshness,
            totalMobileRxBytes = totalMobRx,
            totalMobileTxBytes = totalMobTx,
            totalMobileBytes = totalMobRx + totalMobTx,
            totalWifiBytes = totalWifi,
            hotspotTetheringBytes = hotspotBytes,
            isHotspotCurrentlyActive = isHotspotCurrentlyActive,
            entries = entries,
            lastUpdatedAtMs = nowMs
        )

        if (recordSummaryEvent) {
            logTopConsumerEventIfNeeded(config, report)
        }
        report
    }

    private suspend fun logTopConsumerEventIfNeeded(
        config: PolicyConfigEntity,
        report: AppUsageReport
    ) {
        val topApp = report.entries.firstOrNull { it.totalMobileBytes > 0L } ?: return
        val nowMs = System.currentTimeMillis()
        val summary = "Top mobile data consumer (${report.periodFilter.displayLabel}): ${topApp.appName} (${topApp.packageName}) used ${DataUsageManager.formatDecimalBytes(topApp.totalMobileBytes)} (RX=${DataUsageManager.formatDecimalBytes(topApp.mobileRxBytes)}, TX=${DataUsageManager.formatDecimalBytes(topApp.mobileTxBytes)})."
        val seq = auditLogManager.logEvent(
            deviceId = config.deviceId,
            eventType = AuditLogManager.EventTypes.APPLICATION_USAGE_INCREASED,
            summary = summary,
            simSlot = report.simScopeLabel,
            relatedService = topApp.packageName,
            isCriticalSecurityEvent = false
        )
        dao.insertDataUsageEvent(
            DataUsageEventEntity(
                eventUuid = UUID.randomUUID().toString(),
                deviceId = config.deviceId,
                eventType = AuditLogManager.EventTypes.APPLICATION_USAGE_INCREASED,
                packageNameOrBucket = topApp.packageName,
                appDisplayName = topApp.appName,
                mobileRxBytes = topApp.mobileRxBytes,
                mobileTxBytes = topApp.mobileTxBytes,
                wifiTotalBytes = topApp.totalWifiBytes,
                simSlotOrScope = report.simScopeLabel,
                networkTypeLabel = if (report.isHotspotCurrentlyActive) "MOBILE + HOTSPOT" else "MOBILE",
                recordedAtMs = nowMs,
                summary = summary,
                linkedAuditSequence = seq
            )
        )
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun querySummaryBucketsByUid(
        nsm: NetworkStatsManager,
        networkType: Int,
        startMs: Long,
        endMs: Long
    ): Map<Int, Pair<Long, Long>> {
        val result = HashMap<Int, Pair<Long, Long>>()
        runCatching {
            val stats: NetworkStats = nsm.querySummary(networkType, null, startMs, endMs) ?: return emptyMap()
            try {
                val bucket = NetworkStats.Bucket()
                while (stats.hasNextBucket()) {
                    stats.getNextBucket(bucket)
                    val uid = bucket.uid
                    val prev = result[uid] ?: (0L to 0L)
                    result[uid] = (prev.first + bucket.rxBytes.coerceAtLeast(0L)) to
                        (prev.second + bucket.txBytes.coerceAtLeast(0L))
                }
            } finally {
                runCatching { stats.close() }
            }
        }
        return result
    }

    private fun resolveUidIdentity(
        pm: PackageManager,
        uid: Int
    ): Triple<String, String, String> {
        return when (uid) {
            NetworkStats.Bucket.UID_TETHERING -> Triple(
                "Mobile Hotspot / Tethering",
                "android.tethering.hotspot",
                "HOTSPOT_TETHERING"
            )
            NetworkStats.Bucket.UID_REMOVED -> Triple(
                "Removed / Uninstalled Apps",
                "android.uid.removed",
                "REMOVED_APPS"
            )
            Process.SYSTEM_UID, 0 -> Triple(
                "Android OS & Core System",
                "android.system",
                "SYSTEM_OS"
            )
            else -> {
                val pkgs = runCatching { pm.getPackagesForUid(uid) }.getOrNull()
                val primaryPkg = pkgs?.firstOrNull()
                if (primaryPkg.isNullOrBlank()) {
                    Triple("Other / System UID $uid", "uid.$uid", "OTHER_UNCLASSIFIED")
                } else {
                    val label = runCatching {
                        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            pm.getApplicationInfo(primaryPkg, PackageManager.ApplicationInfoFlags.of(0L))
                        } else {
                            @Suppress("DEPRECATION")
                            pm.getApplicationInfo(primaryPkg, 0)
                        }
                        pm.getApplicationLabel(info).toString()
                    }.getOrNull()?.ifBlank { primaryPkg } ?: primaryPkg

                    val displayLabel = if ((pkgs.size) > 1) {
                        "$label (+${pkgs.size - 1} shared)"
                    } else {
                        label
                    }
                    Triple(displayLabel, primaryPkg, "APP")
                }
            }
        }
    }

    private fun resolveTimeWindow(
        filter: PeriodFilter,
        nowMs: Long,
        customStartMs: Long?,
        customEndMs: Long?
    ): Triple<Long, Long, String> {
        return when (filter) {
            PeriodFilter.TODAY -> {
                val cal = Calendar.getInstance().apply {
                    timeInMillis = nowMs
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                Triple(cal.timeInMillis, nowMs, "Today (Since 00:00 Local)")
            }
            PeriodFilter.LAST_7_DAYS -> {
                val start = nowMs - (7L * 24L * 60L * 60L * 1000L)
                Triple(start, nowMs, "Last 7 Days")
            }
            PeriodFilter.CURRENT_MONTH -> {
                val cal = Calendar.getInstance().apply {
                    timeInMillis = nowMs
                    set(Calendar.DAY_OF_MONTH, 1)
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                Triple(cal.timeInMillis, nowMs, "Current Calendar Month")
            }
            PeriodFilter.CUSTOM_RANGE -> {
                val end = (customEndMs ?: nowMs).coerceAtMost(nowMs)
                val start = (customStartMs ?: (end - 14L * 24L * 60L * 60L * 1000L)).coerceAtMost(end)
                val days = ((end - start) / (24L * 60L * 60L * 1000L)).coerceAtLeast(1L)
                Triple(start, end, "Custom Range ($days Days)")
            }
        }
    }

    companion object {
        const val HOTSPOT_LIMITATION_TEXT =
            "Per-device hotspot data attribution is unavailable on this device."
        const val PRIVACY_SCOPE_DISCLOSURE =
            "Records byte volumes by installed package/UID and tethering bucket only. Never inspects URLs, websites visited, videos watched, search history, or private message content."

        const val FRESHNESS_CURRENT = "CURRENT"
        const val FRESHNESS_DELAYED = "DELAYED"
        const val FRESHNESS_ESTIMATED = "ESTIMATED"
        const val FRESHNESS_UNAVAILABLE = "UNAVAILABLE"
    }
}
