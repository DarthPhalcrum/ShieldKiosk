package com.example.telemetry

import android.app.Activity
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import android.provider.Settings
import com.example.audit.AuditLogManager
import com.example.data.AppCacheClearEventEntity
import com.example.data.KioskDao
import com.example.data.PolicyConfigEntity
import com.example.policy.KioskPolicyManager
import com.example.reporting.PdfReportGenerator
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
    private val cacheBytesReader: ((String) -> Long)? = null,
    private val hasManageExternalStorageAccess: () -> Boolean = {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()
    },
    private val activityLauncher: ((Activity?, Intent) -> Unit)? = null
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

    suspend fun hasPendingCacheClearSessionInLedger(): Boolean = withContext(Dispatchers.IO) {
        pendingSession != null || dao.getPendingAppCacheClearEventsOnce(STATUS_PENDING_USER_ACTION).isNotEmpty()
    }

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
     * policy, sampling current cache size, persisting both the SHA-256 audit event and Room
     * `PENDING_USER_ACTION` ledger entry BEFORE opening Android App Info, and marking the row
     * `FAILED` if launching Settings fails.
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

        val preparedIntentResult = policyManager.prepareApprovedAppInfoIntent(
            packageName = packageName,
            config = config,
            callerContext = callerActivity ?: appContext
        )

        if (preparedIntentResult.isFailure) {
            val errMsg = preparedIntentResult.exceptionOrNull()?.message ?: "App Info could not be opened."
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

        val appInfoIntent = preparedIntentResult.getOrThrow()
        val beforeLabel = formatCacheSizeOrUnavailable(beforeBytes)
        val initSummary = "Cache optimization initiated for authorized app '$appDisplayName' ($packageName) by $cleanActor. Pre-clear cache: $beforeLabel. Tap 'Storage & cache -> Clear cache' in Android App Info, then return to ShieldKiosk."

        // Persist audit event, Room PENDING_USER_ACTION row, and pendingSession BEFORE launching Settings
        // so an immediate ON_RESUME or process death never loses or races the pending session!
        val createdSession = mutex.withLock {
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
            PendingCacheClearSession(
                eventId = rowId,
                eventUuid = eventUuid,
                deviceId = cleanDeviceId,
                packageName = packageName,
                appDisplayName = appDisplayName,
                actorIdentity = cleanActor,
                method = METHOD_ANDROID_APP_INFO,
                initiatedAtMs = nowMs,
                cacheBytesBefore = beforeBytes
            ).also { pendingSession = it }
        }

        val launchResult = launchActivitySafely(callerActivity, appInfoIntent)
        if (launchResult.isFailure) {
            val errMsg = launchResult.exceptionOrNull()?.message ?: "App Info could not be opened."
            markPendingSessionFailed(createdSession, errMsg)
            return@withContext CacheClearInitiationResult(
                success = false,
                eventId = createdSession.eventId,
                initiatedAtMs = nowMs,
                cacheBytesBefore = beforeBytes,
                message = errMsg
            )
        }

        CacheClearInitiationResult(
            success = true,
            eventId = createdSession.eventId,
            initiatedAtMs = nowMs,
            cacheBytesBefore = beforeBytes,
            message = "Opened App Info for $appDisplayName (pre-clear cache: $beforeLabel). Tap 'Clear cache' and return to record timestamp."
        )
    }

    /**
     * Completes and timestamps any pending cache-clear session (in-memory OR restored from Room
     * after process death) when the operator returns to ShieldKiosk (`MainActivity` `ON_RESUME`),
     * measuring real post-clear `cacheBytes` when OS Usage Access permits.
     */
    suspend fun completePendingCacheClearIfAny(): CacheClearCompletionResult? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val session = run {
                val inMemory = pendingSession
                if (inMemory != null) {
                    pendingSession = null
                    inMemory
                } else {
                    val persistedPending = dao.getPendingAppCacheClearEventsOnce(STATUS_PENDING_USER_ACTION)
                    if (persistedPending.isEmpty()) return@withLock null
                    val latestRow = persistedPending.first()
                    // Reconcile any older superseded pending rows so none remain orphaned forever
                    if (persistedPending.size > 1) {
                        val supersededAtMs = wallTimeProvider()
                        persistedPending.drop(1).forEach { staleRow ->
                            val supSummary = "Superseded pending cache maintenance session for '${staleRow.appDisplayName}' (${staleRow.packageName})."
                            val supSeq = auditLogManager.logEvent(
                                deviceId = staleRow.deviceId,
                                eventType = AuditLogManager.EventTypes.APP_CACHE_CLEAR_COMPLETED,
                                summary = supSummary,
                                relatedService = staleRow.packageName,
                                requiresItReview = false,
                                isCriticalSecurityEvent = false,
                                eventCategory = AuditLogManager.Categories.OPERATIONAL,
                                adminIdentity = staleRow.actorIdentity,
                                eventResult = "SUPERSEDED"
                            )
                            dao.updateAppCacheClearCompletion(
                                eventId = staleRow.id,
                                completedAtMs = supersededAtMs,
                                cacheBytesAfter = staleRow.cacheBytesBefore,
                                bytesFreed = 0L,
                                verificationStatus = STATUS_SUPERSEDED,
                                summary = supSummary,
                                linkedAuditSequence = supSeq
                            )
                        }
                    }
                    latestRow.toPendingSession()
                }
            }

            val completedMs = wallTimeProvider()

            if (session.method == METHOD_OS_STORAGE_CACHE) {
                return@withLock finalizeSystemStorageSession(
                    session = session,
                    completedMs = completedMs,
                    status = STATUS_COMPLETED_UNVERIFIED_NO_USAGE_ACCESS,
                    eventResult = "UNVERIFIED",
                    summary = "Returned from Android system storage/cache screen (${session.appDisplayName}). Exact user confirmation and byte delta were not reported by OS."
                )
            }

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
                eventResult = when (status) {
                    STATUS_NO_CACHE_REDUCTION_OBSERVED -> "NO_CHANGE"
                    STATUS_COMPLETED_UNVERIFIED_NO_USAGE_ACCESS -> "UNVERIFIED"
                    else -> "SUCCESS"
                },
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
    }

    /**
     * Completes a pending Android 11+ `StorageManager.ACTION_CLEAR_APP_CACHE` dialog session using
     * the explicit `ActivityResult` code (`RESULT_OK` vs `RESULT_CANCELED`), surviving process death
     * by restoring the pending row from Room when in-memory state was cleared.
     */
    suspend fun completePendingSystemStorageCacheWithResult(
        resultCode: Int
    ): CacheClearCompletionResult? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val session = run {
                val inMemory = pendingSession
                if (inMemory != null && inMemory.method == METHOD_OS_STORAGE_CACHE) {
                    pendingSession = null
                    inMemory
                } else {
                    val persisted = dao.getPendingAppCacheClearEventsOnce(STATUS_PENDING_USER_ACTION)
                        .firstOrNull { it.method == METHOD_OS_STORAGE_CACHE }
                        ?: return@withLock null
                    persisted.toPendingSession()
                }
            }

            val completedMs = wallTimeProvider()
            if (resultCode == Activity.RESULT_OK) {
                finalizeSystemStorageSession(
                    session = session,
                    completedMs = completedMs,
                    status = STATUS_SYSTEM_CACHE_CONFIRMED,
                    eventResult = "SUCCESS",
                    summary = "Android system cache cleanup confirmed by ${session.actorIdentity} (Activity.RESULT_OK)."
                )
            } else {
                finalizeSystemStorageSession(
                    session = session,
                    completedMs = completedMs,
                    status = STATUS_CANCELLED_BY_USER,
                    eventResult = "CANCELLED",
                    summary = "Android system cache cleanup dialog was cancelled by ${session.actorIdentity} (resultCode=$resultCode)."
                )
            }
        }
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
            deleteChildrenRecursively(root, preservedDirNames = PRESERVED_CACHE_DIR_NAMES)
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
     * Builds the official Android 11+ (`API 30+`) system cache cleanup dialog intent ONLY when
     * `MANAGE_EXTERNAL_STORAGE` all-files access is actually granted (and the activity resolves);
     * otherwise falls back to Android Internal Storage settings.
     */
    fun buildSystemStorageCacheIntent(forActivityResult: Boolean = false): Intent? {
        val pm = appContext.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasManageExternalStorageAccess()) {
            val clearAllIntent = Intent(StorageManager.ACTION_CLEAR_APP_CACHE).apply {
                if (!forActivityResult) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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
     * Initiates Android's system storage/cache cleanup UI by persisting a `PENDING_USER_ACTION`
     * record (with `completedAtMs = 0L`) and SHA-256 audit event BEFORE launching the system
     * screen, then completing or cancelling when the operator confirms, cancels, or returns.
     */
    suspend fun beginSystemStorageCacheOptimization(
        config: PolicyConfigEntity,
        actorIdentity: String = "IT_ADMIN",
        callerActivity: Activity? = null,
        onLaunchForResult: ((Intent) -> Unit)? = null
    ): CacheClearInitiationResult = withContext(Dispatchers.IO) {
        val cleanDeviceId = config.deviceId.ifBlank { "TPS1248" }
        val cleanActor = actorIdentity.trim().ifBlank { "IT_ADMIN" }
        val nowMs = wallTimeProvider()
        val offsetMinutes = TimeZone.getDefault().getOffset(nowMs) / 60_000

        if (config.isDeviceRetired) {
            return@withContext CacheClearInitiationResult(false, message = "Device has been permanently retired by IT.")
        }
        val intent = buildSystemStorageCacheIntent(forActivityResult = onLaunchForResult != null)
            ?: return@withContext CacheClearInitiationResult(false, message = "System storage cache settings are unavailable on this device.")

        val initSummary = "Initiated Android system storage/cache optimization (${intent.action}) by $cleanActor; awaiting user confirmation or return."
        val createdSession = mutex.withLock {
            val auditSeq = auditLogManager.logEvent(
                deviceId = cleanDeviceId,
                eventType = AuditLogManager.EventTypes.APP_CACHE_CLEAR_INITIATED,
                summary = initSummary,
                relatedService = "SystemStorageCache",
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
                    packageName = SYSTEM_STORAGE_PACKAGE,
                    appDisplayName = "Android System Cache",
                    initiatedAtMs = nowMs,
                    completedAtMs = 0L,
                    utcOffsetMinutes = offsetMinutes,
                    method = METHOD_OS_STORAGE_CACHE,
                    actorIdentity = cleanActor,
                    cacheBytesBefore = -1L,
                    cacheBytesAfter = -1L,
                    bytesFreed = 0L,
                    verificationStatus = STATUS_PENDING_USER_ACTION,
                    summary = initSummary,
                    linkedAuditSequence = auditSeq
                )
            )
            PendingCacheClearSession(
                eventId = rowId,
                eventUuid = eventUuid,
                deviceId = cleanDeviceId,
                packageName = SYSTEM_STORAGE_PACKAGE,
                appDisplayName = "Android System Cache",
                actorIdentity = cleanActor,
                method = METHOD_OS_STORAGE_CACHE,
                initiatedAtMs = nowMs,
                cacheBytesBefore = -1L
            ).also { pendingSession = it }
        }

        val launchRes = if (intent.action == StorageManager.ACTION_CLEAR_APP_CACHE && onLaunchForResult != null) {
            runCatching { onLaunchForResult(intent) }
        } else {
            launchActivitySafely(callerActivity, intent)
        }
        if (launchRes.isFailure) {
            val errMsg = launchRes.exceptionOrNull()?.message ?: "Could not open system storage cache screen."
            markPendingSessionFailed(createdSession, errMsg)
            return@withContext CacheClearInitiationResult(
                success = false,
                eventId = createdSession.eventId,
                initiatedAtMs = nowMs,
                message = errMsg
            )
        }

        CacheClearInitiationResult(
            success = true,
            eventId = createdSession.eventId,
            initiatedAtMs = nowMs,
            message = "Opened system storage cache cleanup screen. Return to ShieldKiosk to record completion or cancellation."
        )
    }

    private fun launchActivitySafely(callerActivity: Activity?, intent: Intent): Result<Unit> {
        return runCatching {
            val customLauncher = activityLauncher
            if (customLauncher != null) {
                customLauncher(callerActivity, intent)
            } else if (callerActivity != null) {
                callerActivity.startActivity(intent)
            } else {
                appContext.startActivity(intent)
            }
        }
    }

    private suspend fun markPendingSessionFailed(
        session: PendingCacheClearSession,
        errorMessage: String
    ) {
        val failMs = wallTimeProvider()
        mutex.withLock {
            if (pendingSession?.eventId == session.eventId) {
                pendingSession = null
            }
        }
        val failSummary = "Failed to launch cache maintenance screen for '${session.appDisplayName}' (${session.packageName}): $errorMessage"
        val failAuditSeq = auditLogManager.logEvent(
            deviceId = session.deviceId,
            eventType = AuditLogManager.EventTypes.APP_CACHE_CLEAR_COMPLETED,
            summary = failSummary,
            relatedService = session.packageName,
            requiresItReview = false,
            isCriticalSecurityEvent = false,
            eventCategory = AuditLogManager.Categories.OPERATIONAL,
            adminIdentity = session.actorIdentity,
            eventResult = "FAILED"
        )
        dao.updateAppCacheClearCompletion(
            eventId = session.eventId,
            completedAtMs = failMs,
            cacheBytesAfter = session.cacheBytesBefore,
            bytesFreed = 0L,
            verificationStatus = STATUS_FAILED,
            summary = failSummary,
            linkedAuditSequence = failAuditSeq
        )
    }

    private suspend fun finalizeSystemStorageSession(
        session: PendingCacheClearSession,
        completedMs: Long,
        status: String,
        eventResult: String,
        summary: String
    ): CacheClearCompletionResult {
        val auditSeq = auditLogManager.logEvent(
            deviceId = session.deviceId,
            eventType = AuditLogManager.EventTypes.APP_CACHE_CLEAR_COMPLETED,
            summary = summary,
            relatedService = "SystemStorageCache",
            requiresItReview = false,
            isCriticalSecurityEvent = false,
            eventCategory = AuditLogManager.Categories.OPERATIONAL,
            adminIdentity = session.actorIdentity,
            eventResult = eventResult
        )
        dao.updateAppCacheClearCompletion(
            eventId = session.eventId,
            completedAtMs = completedMs,
            cacheBytesAfter = -1L,
            bytesFreed = 0L,
            verificationStatus = status,
            summary = summary,
            linkedAuditSequence = auditSeq
        )
        return CacheClearCompletionResult(
            eventId = session.eventId,
            packageName = session.packageName,
            appDisplayName = session.appDisplayName,
            completedAtMs = completedMs,
            cacheBytesBefore = -1L,
            cacheBytesAfter = -1L,
            bytesFreed = 0L,
            verificationStatus = status,
            summary = summary
        )
    }

    private fun AppCacheClearEventEntity.toPendingSession(): PendingCacheClearSession =
        PendingCacheClearSession(
            eventId = id,
            eventUuid = eventUuid,
            deviceId = deviceId,
            packageName = packageName,
            appDisplayName = appDisplayName,
            actorIdentity = actorIdentity,
            method = method,
            initiatedAtMs = initiatedAtMs,
            cacheBytesBefore = cacheBytesBefore
        )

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
        const val SYSTEM_STORAGE_PACKAGE = "android.os.storage"

        val PRESERVED_CACHE_DIR_NAMES: Set<String> = setOf(
            PdfReportGenerator.AUDIT_REPORTS_CACHE_DIR
        )

        const val METHOD_ANDROID_APP_INFO = "ANDROID_APP_INFO_CACHE_CLEAR"
        const val METHOD_OS_STORAGE_CACHE = "OS_STORAGE_CACHE_DIALOG"
        const val METHOD_SELF_APP_CACHE = "SELF_APP_CACHE_CLEAR"

        const val STATUS_PENDING_USER_ACTION = "PENDING_USER_ACTION"
        const val STATUS_VERIFIED_CACHE_REDUCED = "VERIFIED_CACHE_REDUCED"
        const val STATUS_VERIFIED_ALREADY_CLEAN = "VERIFIED_ALREADY_CLEAN"
        const val STATUS_NO_CACHE_REDUCTION_OBSERVED = "NO_CACHE_REDUCTION_OBSERVED"
        const val STATUS_COMPLETED_UNVERIFIED_NO_USAGE_ACCESS = "COMPLETED_UNVERIFIED_NO_USAGE_ACCESS"
        const val STATUS_SELF_CACHE_CLEARED = "SELF_CACHE_CLEARED"
        const val STATUS_SYSTEM_CACHE_CONFIRMED = "SYSTEM_CACHE_CONFIRMED"
        const val STATUS_CANCELLED_BY_USER = "CANCELLED_BY_USER"
        const val STATUS_SUPERSEDED = "SUPERSEDED"
        const val STATUS_FAILED = "FAILED"

        val VERIFIED_CLEAR_STATUSES: Set<String> = setOf(
            STATUS_VERIFIED_CACHE_REDUCED,
            STATUS_VERIFIED_ALREADY_CLEAN,
            STATUS_SELF_CACHE_CLEARED,
            STATUS_SYSTEM_CACHE_CONFIRMED
        )

        fun isVerifiedCacheClear(event: AppCacheClearEventEntity): Boolean {
            return event.completedAtMs > 0L && event.verificationStatus in VERIFIED_CLEAR_STATUSES
        }

        /**
         * Formats a truthful UI status label for the latest cache maintenance event.
         * Only verified completed cache clears are labeled "Last cache clear"; pending, failed,
         * cancelled, no-reduction, or unverified sessions are explicitly labeled as maintenance
         * attempts with their verification status.
         */
        fun formatCacheMaintenanceStatusLabel(
            event: AppCacheClearEventEntity,
            timestampFormatter: (Long) -> String
        ): String {
            val ts = if (event.completedAtMs > 0L) event.completedAtMs else event.initiatedAtMs
            val formattedTs = timestampFormatter(ts)
            if (isVerifiedCacheClear(event)) {
                val freedPart = if (event.bytesFreed > 0L) {
                    " (-${DataUsageManager.formatDecimalBytes(event.bytesFreed)})"
                } else {
                    ""
                }
                return "Last cache clear: $formattedTs$freedPart"
            }
            return when (event.verificationStatus) {
                STATUS_PENDING_USER_ACTION ->
                    "Cache maintenance pending: $formattedTs (Awaiting return)"
                STATUS_FAILED ->
                    "Cache maintenance failed: $formattedTs"
                STATUS_CANCELLED_BY_USER ->
                    "Cache maintenance cancelled: $formattedTs"
                STATUS_NO_CACHE_REDUCTION_OBSERVED ->
                    "Cache check (no reduction): $formattedTs"
                STATUS_COMPLETED_UNVERIFIED_NO_USAGE_ACCESS ->
                    "Cache maintenance (unverified): $formattedTs"
                else ->
                    "Cache maintenance (${event.verificationStatus}): $formattedTs"
            }
        }

        fun formatCacheSizeOrUnavailable(bytes: Long): String {
            return if (bytes >= 0L) {
                DataUsageManager.formatDecimalBytes(bytes)
            } else {
                "Unavailable (Grant OS Usage Access)"
            }
        }
    }
}
