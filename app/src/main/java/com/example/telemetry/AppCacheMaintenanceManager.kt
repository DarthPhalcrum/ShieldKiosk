package com.example.telemetry

import android.app.Activity
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.os.storage.StorageManager
import android.provider.Settings
import com.example.audit.AuditLogManager
import com.example.data.AppCacheClearEventEntity
import com.example.data.KioskDao
import com.example.data.PolicyConfigEntity
import com.example.policy.KioskPolicyManager
import java.io.File
import java.util.TimeZone
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Manages timestamped cache optimization for IT-authorized applications, OS storage cache
 * cleanup, and ShieldKiosk's own local temporary cache.
 *
 * Honest Android OS Security Boundaries:
 * - Standard Android apps (including Device Owner DPCs) cannot silently delete another app's
 *   private cache directory without wiping all of its user data/login state.
 * - For authorized third-party apps, ShieldKiosk opens Android's per-app App Info screen
 *   (`Settings.ACTION_APPLICATION_DETAILS_SETTINGS`) where operators can tap "Storage & cache ->
 *   Clear cache" without IT Admin login (and without erasing credentials unless desired).
 * - Whenever Android 8.0+ (`API 26+`) Usage Access (`PACKAGE_USAGE_STATS`) is granted, this
 *   manager measures real `StorageStatsManager.cacheBytes` BEFORE launch and UPON RETURN to
 *   ShieldKiosk, calculating exact freed bytes and writing a timestamped, SHA-256-audited record.
 *   When Usage Access is unavailable, it honestly labels the event `COMPLETED_UNVERIFIED_NO_USAGE_ACCESS`.
 */
class AppCacheMaintenanceManager(
    context: Context,
    private val dao: KioskDao,
    private val auditLogManager: AuditLogManager,
    private val policyManager: KioskPolicyManager,
    private val wallTimeProvider: () -> Long = { System.currentTimeMillis() },
    private val cacheBytesReader: ((String) -> Long)? = null
) {
    private val appContext = context.applicationContext
    private val mutex = Mutex()

    data class PendingCacheClearSession(
        val eventId: Long,
        val eventUuid: String,
        val deviceId: String,
        val packageName: String,
        val appDisplayName: String,
        val actorIdentity: String,
        val method: String,
        val initiatedAtMs: Long,
        val cacheBytesBefore: Long
    )

    data class CacheClearInitiationResult(
        val success: Boolean,
        val eventId: Long = 0L,
        val initiatedAtMs: Long = 0L,
        val cacheBytesBefore: Long = -1L,
        val message: String
    )

    data class CacheClearCompletionResult(
        val eventId: Long,
        val packageName: String,
        val appDisplayName: String,
        val completedAtMs: Long,
        val cacheBytesBefore: Long,
        val cacheBytesAfter: Long,
        val bytesFreed: Long,
        val verificationStatus: String,
        val summary: String
    )

    @Volatile
    private var pendingSession: PendingCacheClearSession? = null

    fun hasPendingCacheClearSession(): Boolean = pendingSession != null

    /**
     * Queries an installed package's current OS cache bytes via `StorageStatsManager` (API 26+
     * with `PACKAGE_USAGE_STATS` granted). Returns `-1L` honestly if unavailable or restricted.
     */
    fun queryPackageCacheBytes(packageName: String): Long {
        cacheBytesReader?.let { reader ->
            return runCatching { reader(packageName) }.getOrDefault(-1L)
        }
        if (packageName == appContext.packageName) {
            return computeDirectorySizeBytes(appContext.cacheDir) +
                (appContext.externalCacheDir?.let { computeDirectorySizeBytes(it) } ?: 0L)
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return -1L
        return runCatching {
            val ssm = appContext.getSystemService(Context.STORAGE_STATS_SERVICE) as? StorageStatsManager
                ?: return -1L
            val stats = ssm.queryStatsForPackage(
                StorageManager.UUID_DEFAULT,
                packageName,
                Process.myUserHandle()
            )
            stats.cacheBytes
        }.getOrDefault(-1L)
    }

    /**
     * Initiates a timestamped cache-clear workflow for an IT-authorized app by validating kiosk
     * policy, sampling current cache size, opening Android App Info, and recording both a Room
     * cache-maintenance ledger entry and a SHA-256 audit event.
     */
    suspend fun beginApprovedAppCacheClear(
        packageName: String,
        appDisplayName: String,
        config: PolicyConfigEntity,
        actorIdentity: String = "EMPLOYEE_USER",
        callerActivity: Activity? = null
    ): CacheClearInitiationResult = withContext(Dispatchers.IO) {
        val cleanDeviceId = config.deviceId.ifBlank { "TPS1248" }
        val cleanActor = actorIdentity.trim().ifBlank { "EMPLOYEE_USER" }
        val nowMs = wallTimeProvider()
        val offsetMinutes = TimeZone.getDefault().getOffset(nowMs) / 60_000
        val beforeBytes = queryPackageCacheBytes(packageName)

        val openResult = if (callerActivity != null) {
            policyManager.openApprovedAppInfo(packageName, config, callerActivity)
        } else {
            policyManager.openApprovedAppInfo(packageName, config)
        }

        if (openResult.isFailure) {
            val errMsg = openResult.exceptionOrNull()?.message ?: "App Info could not be opened."
            val auditSeq = auditLogManager.logEvent(
                deviceId = cleanDeviceId,
                eventType = AuditLogManager.EventTypes.APP_CACHE_CLEAR_INITIATED,
                summary = "Cache optimization blocked/failed for '$appDisplayName' ($packageName): $errMsg",
                relatedService = packageName,
                requiresItReview = false,
                isCriticalSecurityEvent = false,
                eventCategory = AuditLogManager.Categories.OPERATIONAL,
                adminIdentity = cleanActor,
                eventResult = "FAILED"
            )
            dao.insertAppCacheClearEvent(
                AppCacheClearEventEntity(
                    eventUuid = UUID.randomUUID().toString(),
                    deviceId = cleanDeviceId,
                    packageName = packageName,
                    appDisplayName = appDisplayName,
                    initiatedAtMs = nowMs,
                    completedAtMs = nowMs,
                    utcOffsetMinutes = offsetMinutes,
                    method = METHOD_ANDROID_APP_INFO,
                    actorIdentity = cleanActor,
                    cacheBytesBefore = beforeBytes,
                    cacheBytesAfter = beforeBytes,
                    bytesFreed = 0L,
                    verificationStatus = STATUS_FAILED,
                    summary = "Failed to open App Info for $appDisplayName ($packageName): $errMsg",
                    linkedAuditSequence = auditSeq
                )
            )
            return@withContext CacheClearInitiationResult(
                success = false,
                initiatedAtMs = nowMs,
                cacheBytesBefore = beforeBytes,
                message = errMsg
            )
        }

        mutex.withLock {
            val beforeLabel = formatCacheSizeOrUnavailable(beforeBytes)
            val initSummary = "Cache optimization initiated for authorized app '$appDisplayName' ($packageName) by $cleanActor. Pre-clear cache: $beforeLabel. Tap 'Storage & cache -> Clear cache' in Android App Info, then return to ShieldKiosk."
            val auditSeq = auditLogManager.logEvent(
                deviceId = cleanDeviceId,
                eventType = AuditLogManager.EventTypes.APP_CACHE_CLEAR_INITIATED,
                summary = initSummary,
                relatedService = packageName,
                requiresItReview = false,
                isCriticalSecurityEvent = false,
                eventCategory = AuditLogManager.Categories.OPERATIONAL,
                adminIdentity = cleanActor,
                eventResult = "SUCCESS"
            )
            val eventUuid = UUID.randomUUID().toString()
            val rowId = dao.insertAppCacheClearEvent(
                AppCacheClearEventEntity(
                    eventUuid = eventUuid,
                    deviceId = cleanDeviceId,
                    packageName = packageName,
                    appDisplayName = appDisplayName,
                    initiatedAtMs = nowMs,
                    completedAtMs = 0L,
                    utcOffsetMinutes = offsetMinutes,
                    method = METHOD_ANDROID_APP_INFO,
                    actorIdentity = cleanActor,
                    cacheBytesBefore = beforeBytes,
                    cacheBytesAfter = -1L,
                    bytesFreed = 0L,
                    verificationStatus = STATUS_PENDING_USER_ACTION,
                    summary = initSummary,
                    linkedAuditSequence = auditSeq
                )
            )
            pendingSession = PendingCacheClearSession(
                eventId = rowId,
                eventUuid = eventUuid,
                deviceId = cleanDeviceId,
                packageName = packageName,
                appDisplayName = appDisplayName,
                actorIdentity = cleanActor,
                method = METHOD_ANDROID_APP_INFO,
                initiatedAtMs = nowMs,
                cacheBytesBefore = beforeBytes
            )
            CacheClearInitiationResult(
                success = true,
                eventId = rowId,
                initiatedAtMs = nowMs,
                cacheBytesBefore = beforeBytes,
                message = "Opened App Info for $appDisplayName (pre-clear cache: $beforeLabel). Tap 'Clear cache' and return to record timestamp."
            )
        }
    }

    /**
     * Completes and timestamps any pending authorized-app cache clear session when the operator
     * returns to ShieldKiosk (`MainActivity` `ON_RESUME`), measuring real post-clear `cacheBytes`
     * when OS Usage Access permits.
     */
    suspend fun completePendingCacheClearIfAny(): CacheClearCompletionResult? = withContext(Dispatchers.IO) {
        val session = mutex.withLock {
            val current = pendingSession ?: return@withContext null
            pendingSession = null
            current
        }
        val completedMs = wallTimeProvider()
        val afterBytes = queryPackageCacheBytes(session.packageName)
        val beforeBytes = session.cacheBytesBefore

        val (status, freed, summary) = when {
            beforeBytes > 0L && afterBytes in 0L until beforeBytes -> {
                val delta = beforeBytes - afterBytes
                Triple(
                    STATUS_VERIFIED_CACHE_REDUCED,
                    delta,
                    "Verified cache reduced for '${session.appDisplayName}' (${session.packageName}): ${DataUsageManager.formatDecimalBytes(beforeBytes)} -> ${DataUsageManager.formatDecimalBytes(afterBytes)} (freed ${DataUsageManager.formatDecimalBytes(delta)})."
                )
            }
            beforeBytes == 0L && afterBytes == 0L -> {
                Triple(
                    STATUS_VERIFIED_ALREADY_CLEAN,
                    0L,
                    "Verified cache already clean (0 B) for '${session.appDisplayName}' (${session.packageName})."
                )
            }
            beforeBytes >= 0L && afterBytes >= beforeBytes -> {
                Triple(
                    STATUS_NO_CACHE_REDUCTION_OBSERVED,
                    0L,
                    "Returned from App Info for '${session.appDisplayName}' (${session.packageName}) with no measured cache reduction (${DataUsageManager.formatDecimalBytes(beforeBytes)} -> ${DataUsageManager.formatDecimalBytes(afterBytes)})."
                )
            }
            else -> {
                Triple(
                    STATUS_COMPLETED_UNVERIFIED_NO_USAGE_ACCESS,
                    0L,
                    "Cache maintenance session completed for '${session.appDisplayName}' (${session.packageName}). Exact byte delta unavailable without OS Usage Access permission."
                )
            }
        }

        val auditSeq = auditLogManager.logEvent(
            deviceId = session.deviceId,
            eventType = AuditLogManager.EventTypes.APP_CACHE_CLEAR_COMPLETED,
            summary = summary,
            relatedService = session.packageName,
            requiresItReview = false,
            isCriticalSecurityEvent = false,
            eventCategory = AuditLogManager.Categories.OPERATIONAL,
            adminIdentity = session.actorIdentity,
            eventResult = if (status == STATUS_NO_CACHE_REDUCTION_OBSERVED) "NO_CHANGE" else "SUCCESS",
            previousState = formatCacheSizeOrUnavailable(beforeBytes),
            currentState = formatCacheSizeOrUnavailable(afterBytes)
        )

        dao.updateAppCacheClearCompletion(
            eventId = session.eventId,
            completedAtMs = completedMs,
            cacheBytesAfter = afterBytes,
            bytesFreed = freed,
            verificationStatus = status,
            summary = summary,
            linkedAuditSequence = auditSeq
        )

        CacheClearCompletionResult(
            eventId = session.eventId,
            packageName = session.packageName,
            appDisplayName = session.appDisplayName,
            completedAtMs = completedMs,
            cacheBytesBefore = beforeBytes,
            cacheBytesAfter = afterBytes,
            bytesFreed = freed,
            verificationStatus = status,
            summary = summary
        )
    }

    /**
     * Directly clears ShieldKiosk's own non-essential temporary cache files (`cacheDir` and
     * `externalCacheDir`), measures exact freed bytes, and records a timestamped SHA-256 audit row.
     */
    suspend fun clearShieldKioskOwnCache(
        deviceId: String,
        actorIdentity: String = "IT_ADMIN"
    ): CacheClearCompletionResult = withContext(Dispatchers.IO) {
        val cleanDeviceId = deviceId.ifBlank { "TPS1248" }
        val cleanActor = actorIdentity.trim().ifBlank { "IT_ADMIN" }
        val nowMs = wallTimeProvider()
        val offsetMinutes = TimeZone.getDefault().getOffset(nowMs) / 60_000

        val cacheRoots = listOfNotNull(appContext.cacheDir, appContext.externalCacheDir)
        val beforeBytes = cacheRoots.sumOf { computeDirectorySizeBytes(it) }
        cacheRoots.forEach { root ->
            deleteChildrenRecursively(root, preservedDirNames = setOf("shared_reports"))
        }
        val afterBytes = cacheRoots.sumOf { computeDirectorySizeBytes(it) }
        val freed = (beforeBytes - afterBytes).coerceAtLeast(0L)

        val summary = "ShieldKiosk local temp cache cleared by $cleanActor: ${DataUsageManager.formatDecimalBytes(beforeBytes)} -> ${DataUsageManager.formatDecimalBytes(afterBytes)} (freed ${DataUsageManager.formatDecimalBytes(freed)})."
        val auditSeq = auditLogManager.logEvent(
            deviceId = cleanDeviceId,
            eventType = AuditLogManager.EventTypes.APP_CACHE_CLEAR_COMPLETED,
            summary = summary,
            relatedService = appContext.packageName,
            requiresItReview = false,
            isCriticalSecurityEvent = false,
            eventCategory = AuditLogManager.Categories.OPERATIONAL,
            adminIdentity = cleanActor,
            eventResult = "SUCCESS",
            previousState = DataUsageManager.formatDecimalBytes(beforeBytes),
            currentState = DataUsageManager.formatDecimalBytes(afterBytes)
        )

        val rowId = dao.insertAppCacheClearEvent(
            AppCacheClearEventEntity(
                eventUuid = UUID.randomUUID().toString(),
                deviceId = cleanDeviceId,
                packageName = appContext.packageName,
                appDisplayName = "ShieldKiosk",
                initiatedAtMs = nowMs,
                completedAtMs = nowMs,
                utcOffsetMinutes = offsetMinutes,
                method = METHOD_SELF_APP_CACHE,
                actorIdentity = cleanActor,
                cacheBytesBefore = beforeBytes,
                cacheBytesAfter = afterBytes,
                bytesFreed = freed,
                verificationStatus = STATUS_SELF_CACHE_CLEARED,
                summary = summary,
                linkedAuditSequence = auditSeq
            )
        )

        CacheClearCompletionResult(
            eventId = rowId,
            packageName = appContext.packageName,
            appDisplayName = "ShieldKiosk",
            completedAtMs = nowMs,
            cacheBytesBefore = beforeBytes,
            cacheBytesAfter = afterBytes,
            bytesFreed = freed,
            verificationStatus = STATUS_SELF_CACHE_CLEARED,
            summary = summary
        )
    }

    /**
     * Builds the official Android 11+ (`API 30+`) system cache cleanup dialog intent when
     * supported by the OS, falling back to Android Internal Storage settings otherwise.
     */
    fun buildSystemStorageCacheIntent(): Intent? {
        val pm = appContext.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val clearAllIntent = Intent(StorageManager.ACTION_CLEAR_APP_CACHE).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (clearAllIntent.resolveActivity(pm) != null) {
                return clearAllIntent
            }
        }
        val storageIntent = Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (storageIntent.resolveActivity(pm) != null) storageIntent else null
    }

    /**
     * Opens the system storage/cache cleanup UI (when permitted by kiosk state) and writes a
     * timestamped maintenance audit record.
     */
    suspend fun beginSystemStorageCacheOptimization(
        config: PolicyConfigEntity,
        actorIdentity: String = "IT_ADMIN",
        callerActivity: Activity? = null
    ): CacheClearInitiationResult = withContext(Dispatchers.IO) {
        val cleanDeviceId = config.deviceId.ifBlank { "TPS1248" }
        val cleanActor = actorIdentity.trim().ifBlank { "IT_ADMIN" }
        val nowMs = wallTimeProvider()
        val offsetMinutes = TimeZone.getDefault().getOffset(nowMs) / 60_000

        if (config.isDeviceRetired) {
            return@withContext CacheClearInitiationResult(false, message = "Device has been permanently retired by IT.")
        }
        val intent = buildSystemStorageCacheIntent()
            ?: return@withContext CacheClearInitiationResult(false, message = "System storage cache settings are unavailable on this device.")

        val launchRes = runCatching {
            if (callerActivity != null) {
                callerActivity.startActivity(intent)
            } else {
                appContext.startActivity(intent)
            }
        }
        if (launchRes.isFailure) {
            return@withContext CacheClearInitiationResult(
                false,
                message = launchRes.exceptionOrNull()?.message ?: "Could not open system storage cache screen."
            )
        }

        val summary = "Opened Android system storage/cache optimization dialog (${intent.action}) by $cleanActor."
        val auditSeq = auditLogManager.logEvent(
            deviceId = cleanDeviceId,
            eventType = AuditLogManager.EventTypes.APP_CACHE_CLEAR_INITIATED,
            summary = summary,
            relatedService = "SystemStorageCache",
            requiresItReview = false,
            isCriticalSecurityEvent = false,
            eventCategory = AuditLogManager.Categories.OPERATIONAL,
            adminIdentity = cleanActor,
            eventResult = "SUCCESS"
        )
        val rowId = dao.insertAppCacheClearEvent(
            AppCacheClearEventEntity(
                eventUuid = UUID.randomUUID().toString(),
                deviceId = cleanDeviceId,
                packageName = "android.os.storage",
                appDisplayName = "Android System Cache",
                initiatedAtMs = nowMs,
                completedAtMs = nowMs,
                utcOffsetMinutes = offsetMinutes,
                method = METHOD_OS_STORAGE_CACHE,
                actorIdentity = cleanActor,
                cacheBytesBefore = -1L,
                cacheBytesAfter = -1L,
                bytesFreed = 0L,
                verificationStatus = STATUS_COMPLETED_UNVERIFIED_NO_USAGE_ACCESS,
                summary = summary,
                linkedAuditSequence = auditSeq
            )
        )
        CacheClearInitiationResult(
            success = true,
            eventId = rowId,
            initiatedAtMs = nowMs,
            message = "Opened system storage cache cleanup screen and recorded timestamp."
        )
    }

    private fun computeDirectorySizeBytes(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { f ->
            if (f.isFile) total += f.length()
        }
        return total
    }

    private fun deleteChildrenRecursively(root: File, preservedDirNames: Set<String>) {
        val children = root.listFiles() ?: return
        for (child in children) {
            if (child.isDirectory && child.name in preservedDirNames) continue
            runCatching { child.deleteRecursively() }
        }
    }

    companion object {
        const val METHOD_ANDROID_APP_INFO = "ANDROID_APP_INFO_CACHE_CLEAR"
        const val METHOD_OS_STORAGE_CACHE = "OS_STORAGE_CACHE_DIALOG"
        const val METHOD_SELF_APP_CACHE = "SELF_APP_CACHE_CLEAR"

        const val STATUS_PENDING_USER_ACTION = "PENDING_USER_ACTION"
        const val STATUS_VERIFIED_CACHE_REDUCED = "VERIFIED_CACHE_REDUCED"
        const val STATUS_VERIFIED_ALREADY_CLEAN = "VERIFIED_ALREADY_CLEAN"
        const val STATUS_NO_CACHE_REDUCTION_OBSERVED = "NO_CACHE_REDUCTION_OBSERVED"
        const val STATUS_COMPLETED_UNVERIFIED_NO_USAGE_ACCESS = "COMPLETED_UNVERIFIED_NO_USAGE_ACCESS"
        const val STATUS_SELF_CACHE_CLEARED = "SELF_CACHE_CLEARED"
        const val STATUS_FAILED = "FAILED"

        fun formatCacheSizeOrUnavailable(bytes: Long): String {
            return if (bytes >= 0L) {
                DataUsageManager.formatDecimalBytes(bytes)
            } else {
                "Unavailable (Grant OS Usage Access)"
            }
        }
    }
}
