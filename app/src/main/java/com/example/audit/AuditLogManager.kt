package com.example.audit

import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import com.example.data.AuditEventEntity
import com.example.data.KioskDao
import com.example.data.SecurityAlertEntity
import java.security.MessageDigest
import java.util.TimeZone
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * WHAT THIS CLASS DOES (EXPLAINED FOR A BEGINNER):
 * Imagine a numbered security logbook at the front desk of a building where every new line includes
 * a secret wax fingerprint (`SHA-256 hash`) of the line right above it. If anyone tears out page 5
 * or changes a word on page 5, page 6's fingerprint immediately stops matching!
 *
 * Version 2 upgrades `AuditLogManager` in three major ways:
 * 1. **Structured Admin Event Taxonomy (Section 12)**: Logs exact standardized event names
 *    (`ADMIN_PASSWORD_CHANGED`, `KIOSK_MAINTENANCE_STARTED`, `KIOSK_REACTIVATED`, `DEVICE_RETIRED`,
 *    `MOBILE_DATA_POLICY_CHANGED`, `AIRPLANE_MODE_POLICY_CHANGED`, `APPLICATION_AUTHORIZED`,
 *    `APPLICATION_LAUNCH_FAILED`, `THEME_CHANGED`, `SECURITY_POLICY_UPDATED`,
 *    `ADMIN_RECOVERY_REQUESTED`, `COMMUNICATION_AUDIT_ACCESSED`) along with `adminIdentity` and
 *    `eventResult` (`SUCCESS`, `BLOCKED`, `FAILED`).
 * 2. **Paginated Memory-Safe Chain Verification (Section 9)**: Instead of loading every single
 *    historical log row into RAM at once (which could crash older phones after months of use),
 *    `verifyChainIntegrity()` now reads in small 250-row pages on `Dispatchers.IO`!
 * 3. **Backward-Compatible Hash Verification**: Pre-upgrade v2 records (`adminIdentity == "LEGACY_V2"`)
 *    still verify cleanly with their original v2 hash formula, while all new v3 records seal
 *    `adminIdentity` and `eventResult` directly inside the SHA-256 hash!
 *
 * DEPENDENCIES:
 * `KioskDao`, `StatFs`, Java `MessageDigest("SHA-256")`, Kotlin Coroutines `Mutex`.
 *
 * LIMITATIONS:
 * Proves local sequence integrity (`LOCAL_UNVERIFIED`); cannot defeat a full OS root attacker who
 * rewrites the entire SQLite file and recomputes every hash from record #1.
 */
class AuditLogManager(
    private val appContext: Context,
    private val dao: KioskDao,
    private val freeSpaceProviderBytes: () -> Long = { queryInternalFreeBytes(appContext) }
) {
    private val writeMutex = Mutex()

    /**
     * Standardized Administrator & Kiosk Audit Event Names (Section 12).
     */
    object EventTypes {
        const val ADMIN_PASSWORD_CHANGED = "ADMIN_PASSWORD_CHANGED"
        const val KIOSK_MAINTENANCE_STARTED = "KIOSK_MAINTENANCE_STARTED"
        const val KIOSK_REACTIVATED = "KIOSK_REACTIVATED"
        const val DEVICE_RETIRED = "DEVICE_RETIRED"
        const val MOBILE_DATA_POLICY_CHANGED = "MOBILE_DATA_POLICY_CHANGED"
        const val AIRPLANE_MODE_POLICY_CHANGED = "AIRPLANE_MODE_POLICY_CHANGED"
        const val APPLICATION_AUTHORIZED = "APPLICATION_AUTHORIZED"
        const val APPLICATION_LAUNCH_FAILED = "APPLICATION_LAUNCH_FAILED"
        const val APPROVED_APP_INFO_OPENED = "APPROVED_APP_INFO_OPENED"
        const val APP_CACHE_CLEAR_INITIATED = "APP_CACHE_CLEAR_INITIATED"
        const val APP_CACHE_CLEAR_COMPLETED = "APP_CACHE_CLEAR_COMPLETED"
        const val THEME_CHANGED = "THEME_CHANGED"
        const val SECURITY_POLICY_UPDATED = "SECURITY_POLICY_UPDATED"
        const val ADMIN_RECOVERY_REQUESTED = "ADMIN_RECOVERY_REQUESTED"
        const val COMMUNICATION_AUDIT_ACCESSED = "COMMUNICATION_AUDIT_ACCESSED"
        const val POS_SHIELD_HOME_LAYER_CHANGED = "POS_SHIELD_HOME_LAYER_CHANGED"
        const val POS_SHIELD_ADMIN_GUARD_CHANGED = "POS_SHIELD_ADMIN_GUARD_CHANGED"
        const val LOCK_TASK_CONFIGURATION_CHANGED = "LOCK_TASK_CONFIGURATION_CHANGED"
        const val MAINTENANCE_MODE_EXITED = "MAINTENANCE_MODE_EXITED"

        // Phase 2 & 3 SIM Monitoring Event Types
        const val SIM_REMOVED = "SIM_REMOVED"
        const val SIM_INSERTED = "SIM_INSERTED"
        const val SIM_REPLACED = "SIM_REPLACED"
        const val SIM_STATE_CHANGED = "SIM_STATE_CHANGED"
        const val SIM_BECAME_UNAVAILABLE = "SIM_BECAME_UNAVAILABLE"
        const val SIM_BECAME_READY = "SIM_BECAME_READY"
        const val SIM_SUBSCRIPTION_CHANGED = "SIM_SUBSCRIPTION_CHANGED"
        const val NETWORK_PROVIDER_CHANGED = "NETWORK_PROVIDER_CHANGED"
        const val MONITORING_INTERRUPTED_OR_RESUMED = "MONITORING_INTERRUPTED_OR_RESUMED"
        const val DEVICE_SHUTDOWN_OBSERVED = "DEVICE_SHUTDOWN_OBSERVED"
        const val NORMAL_DEVICE_RESTART_SIM_UNCHANGED = "NORMAL_DEVICE_RESTART_SIM_UNCHANGED"
        const val SIM_STATE_UNKNOWN_OFFLINE = "SIM_STATE_UNKNOWN_OFFLINE"
        const val SIM_IDENTITY_CHANGED = "SIM_IDENTITY_CHANGED"
        const val TELEPHONY_SERVICE_INTERRUPTED = "TELEPHONY_SERVICE_INTERRUPTED"

        // Phase 4 Data Usage Attribution Event Types
        const val APPLICATION_USAGE_INCREASED = "APPLICATION_USAGE_INCREASED"
        const val DATA_WARNING_REACHED = "DATA_WARNING_REACHED"
        const val DATA_CRITICAL_REACHED = "DATA_CRITICAL_REACHED"
        const val DATA_THRESHOLD_EXCEEDED = "DATA_THRESHOLD_EXCEEDED"
        const val MOBILE_DATA_STATE_CHANGED = "MOBILE_DATA_STATE_CHANGED"
        const val HOTSPOT_STATE_CHANGED = "HOTSPOT_STATE_CHANGED"
        const val NETWORK_TYPE_CHANGED = "NETWORK_TYPE_CHANGED"

        // Phase 5 Security Hold Event Types
        const val SECURITY_HOLD_ACTIVATED = "SECURITY_HOLD_ACTIVATED"
        const val SECURITY_HOLD_RELEASED = "SECURITY_HOLD_RELEASED"
        const val SECURITY_HOLD_KEPT_RESTRICTED = "SECURITY_HOLD_KEPT_RESTRICTED"
        const val SECURITY_HOLD_POLICY_UPDATED = "SECURITY_HOLD_POLICY_UPDATED"

        // Phase 6 IT Diagnostic Report Event Types
        const val DEVICE_REPORT_GENERATED = "DEVICE_REPORT_GENERATED"

        // Managed Communications & Contact Directory Event Types
        const val CONTACT_ADDED = "CONTACT_ADDED"
        const val CONTACT_EDITED = "CONTACT_EDITED"
        const val CONTACT_STATUS_CHANGED = "CONTACT_STATUS_CHANGED"
        const val CONTACT_DELETED = "CONTACT_DELETED"
        const val IT_SIM_REGISTERED = "IT_SIM_REGISTERED"
        const val CALL_INITIATED = "CALL_INITIATED"
        const val CALL_CONNECTED = "CALL_CONNECTED"
        const val CALL_ENDED = "CALL_ENDED"
        const val CALL_FAILED = "CALL_FAILED"
        const val SMS_SUBMITTED = "SMS_SUBMITTED"
        const val SMS_FAILED = "SMS_FAILED"
        const val SMS_DELIVERY_CONFIRMED = "SMS_DELIVERY_CONFIRMED"

        // Device Baseline, Controlled Startup & Clock/Timezone Event Types
        const val DEVICE_BASELINE_ESTABLISHED = "DEVICE_BASELINE_ESTABLISHED"
        const val INITIAL_CLOCK_BASELINE = "INITIAL_CLOCK_BASELINE"
        const val NORMAL_REBOOT_CLOCK_RECONCILIATION = "NORMAL_REBOOT_CLOCK_RECONCILIATION"
        const val AUTOMATIC_TIME_SYNCHRONISATION = "AUTOMATIC_TIME_SYNCHRONISATION"
        const val AUTOMATIC_TIMEZONE_ADJUSTMENT = "AUTOMATIC_TIMEZONE_ADJUSTMENT"
        const val MANUAL_TIME_CHANGE_CONFIRMED = "MANUAL_TIME_CHANGE_CONFIRMED"
        const val CLOCK_CHANGE_SOURCE_UNKNOWN = "CLOCK_CHANGE_SOURCE_UNKNOWN"
        const val SIM_BASELINE_ESTABLISHED = "SIM_BASELINE_ESTABLISHED"
        const val SIM_BASELINE_OBSERVED = "SIM_BASELINE_OBSERVED"
    }

    object Categories {
        const val INFORMATIONAL = "INFORMATIONAL"
        const val OPERATIONAL = "OPERATIONAL"
        const val SECURITY_REVIEW = "SECURITY_REVIEW"
        const val CONFIRMED_SECURITY_EVENT = "CONFIRMED_SECURITY_EVENT"
    }

    /**
     * Records a structured POS Shield layer transition (Section 8) including Administrator,
     * Device ID, Layer Modified, Previous State, New State, Operation Result, and Failure Reason.
     */
    suspend fun logPosShieldLayerChange(
        deviceId: String,
        eventType: String,
        layerName: String,
        previousStateOn: Boolean,
        newStateOn: Boolean,
        adminIdentity: String,
        operationResult: String, // "SUCCESS", "BLOCKED", or "FAILED_ROLLED_BACK"
        failureReason: String? = null,
        extraDetail: String = ""
    ): Long {
        val prevLabel = if (previousStateOn) "ON" else "OFF"
        val newLabel = if (newStateOn) "ON" else "OFF"
        val structuredSummary = buildString {
            append("Layer=$layerName | Previous State=$prevLabel | New State=$newLabel | ")
            append("Administrator=$adminIdentity | Result=$operationResult")
            if (!failureReason.isNullOrBlank()) {
                append(" | Failure Reason=$failureReason")
            }
            if (extraDetail.isNotBlank()) {
                append(" | $extraDetail")
            }
        }
        return logEvent(
            deviceId = deviceId,
            eventType = eventType,
            summary = structuredSummary,
            eventSource = "POS_SHIELD_CONFIG",
            relatedService = layerName,
            requiresItReview = operationResult != "SUCCESS" || layerName == "LOCK_TASK_LAYER",
            isCriticalSecurityEvent = true,
            adminIdentity = adminIdentity,
            eventResult = operationResult
        )
    }

    data class ChainVerificationResult(
        val isIntact: Boolean,
        val totalRecordsChecked: Int,
        val firstBrokenSequenceNumber: Long?,
        val latestEntryHash: String,
        val explanation: String
    )

    data class StorageHealthStatus(
        val freeBytes: Long,
        val isLowStorageWarning: Boolean,
        val isCriticalEmergencyOnly: Boolean
    )

    fun observeRecentEvents(limit: Int = 100): Flow<List<AuditEventEntity>> =
        dao.observeRecentAuditEvents(limit)

    suspend fun getEventsPage(limit: Int = 60, offset: Int = 0): List<AuditEventEntity> =
        withContext(Dispatchers.IO) {
            dao.getAuditEventsDescendingPage(limit = limit, offset = offset)
        }

    fun observeTotalEventCount(): Flow<Int> = dao.observeTotalAuditCount()

    fun observeUnsyncedCount(): Flow<Int> = dao.observeUnsyncedAuditCount()

    fun checkStorageHealth(): StorageHealthStatus {
        val free = runCatching { freeSpaceProviderBytes() }.getOrDefault(500_000_000L)
        return StorageHealthStatus(
            freeBytes = free,
            isLowStorageWarning = free < LOW_STORAGE_WARNING_BYTES,
            isCriticalEmergencyOnly = free < CRITICAL_STORAGE_RESERVE_BYTES
        )
    }

    /**
     * Appends one tamper-evident audit entry safely inside a single-writer lock (`Mutex`).
     */
    suspend fun logEvent(
        deviceId: String,
        eventType: String,
        summary: String,
        eventSource: String = "LOCAL_DEVICE",
        simSlot: String = "SYSTEM",
        relatedService: String = "ShieldKiosk",
        requiresItReview: Boolean = false,
        isCriticalSecurityEvent: Boolean = true,
        adminIdentity: String = "SYSTEM",
        eventResult: String = "SUCCESS",
        eventCategory: String? = null,
        previousState: String = "",
        currentState: String = "",
        lastKnownValidAtMs: Long = 0L,
        confidenceStatus: String = "CONFIRMED"
    ): Long = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            val storageHealth = checkStorageHealth()
            if (storageHealth.isCriticalEmergencyOnly && !isCriticalSecurityEvent) {
                return@withLock -1L
            }

            val latest = dao.getLatestAuditEvent()
            val nextSequence = (latest?.sequenceNumber ?: 0L) + 1L
            val prevHash = latest?.entrySha256Hash ?: GENESIS_HASH

            val nowWallMs = System.currentTimeMillis()
            val offsetMinutes = TimeZone.getDefault().getOffset(nowWallMs) / 60_000
            val elapsedMs = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
            val uuid = UUID.randomUUID().toString()
            val reviewStatus = if (requiresItReview) REVIEW_REQUIRED else REVIEW_INFO
            val cleanDeviceId = deviceId.trim().ifBlank { "UNASSIGNED" }
            val cleanActor = adminIdentity.trim().ifBlank { "SYSTEM" }
            val cleanResult = eventResult.trim().ifBlank { "SUCCESS" }
            val resolvedCategory = eventCategory?.takeIf { it.isNotBlank() }
                ?: inferEventCategory(eventType, isCriticalSecurityEvent, requiresItReview, cleanResult)

            val computedHash = computeEntrySha256(
                previousHash = prevHash,
                sequenceNumber = nextSequence,
                eventUuid = uuid,
                deviceId = cleanDeviceId,
                eventType = eventType,
                wallClockTimestampMs = nowWallMs,
                utcOffsetMinutes = offsetMinutes,
                monotonicElapsedRealtimeMs = elapsedMs,
                summary = summary,
                adminIdentity = cleanActor,
                eventResult = cleanResult
            )

            val entity = AuditEventEntity(
                sequenceNumber = nextSequence,
                eventUuid = uuid,
                deviceId = cleanDeviceId,
                eventType = eventType,
                wallClockTimestampMs = nowWallMs,
                utcOffsetMinutes = offsetMinutes,
                monotonicElapsedRealtimeMs = elapsedMs,
                eventSource = eventSource,
                simSlot = simSlot.ifBlank { "SYSTEM" },
                relatedService = relatedService,
                summary = summary,
                syncStatus = SYNC_LOCAL_UNVERIFIED,
                reviewStatus = reviewStatus,
                previousEventHash = prevHash,
                entrySha256Hash = computedHash,
                adminIdentity = cleanActor,
                eventResult = cleanResult,
                eventCategory = resolvedCategory,
                previousState = previousState,
                currentState = currentState,
                lastKnownValidAtMs = if (lastKnownValidAtMs > 0L) lastKnownValidAtMs else nowWallMs,
                confidenceStatus = confidenceStatus
            )

            val insertedSeq = dao.insertAuditEvent(entity)

            if (storageHealth.isLowStorageWarning && eventType != "LOW_STORAGE_WARNING") {
                val existingAlert = dao.getActiveAlertByType("LOW_STORAGE_WARNING")
                if (existingAlert == null) {
                    val freeMb = storageHealth.freeBytes / 1_000_000L
                    dao.insertSecurityAlert(
                        SecurityAlertEntity(
                            alertUuid = UUID.randomUUID().toString(),
                            deviceId = cleanDeviceId,
                            alertType = "LOW_STORAGE_WARNING",
                            severity = "WARNING",
                            title = "Low Device Storage ($freeMb MB Free)",
                            details = "Device free storage fell below 100 MB. Non-essential periodic samples are paused to protect audit history. Export PDF reports and contact IT.",
                            createdAtMs = nowWallMs,
                            sourceAuditSequence = insertedSeq
                        )
                    )
                }
            }

            insertedSeq
        }
    }

    /**
     * Walks every audit record from #1 to the latest entry in memory-safe 250-row pages on
     * `Dispatchers.IO`, recalculating every SHA-256 hash and sequence link.
     */
    suspend fun verifyChainIntegrity(): ChainVerificationResult = withContext(Dispatchers.IO) {
        val totalCount = dao.getTotalAuditCountOnce()
        if (totalCount == 0) {
            return@withContext ChainVerificationResult(
                isIntact = true,
                totalRecordsChecked = 0,
                firstBrokenSequenceNumber = null,
                latestEntryHash = GENESIS_HASH,
                explanation = "No audit events recorded yet (Genesis state)."
            )
        }

        val latestHashOverall = dao.getLatestAuditEvent()?.entrySha256Hash ?: GENESIS_HASH
        var expectedSequence = 1L
        var expectedPrevHash = GENESIS_HASH
        var offset = 0
        var checkedCount = 0

        while (true) {
            val page = dao.getAuditEventsAscendingPage(limit = VERIFY_PAGE_SIZE, offset = offset)
            if (page.isEmpty()) break

            for (event in page) {
                checkedCount++
                if (event.sequenceNumber != expectedSequence) {
                    return@withContext ChainVerificationResult(
                        isIntact = false,
                        totalRecordsChecked = checkedCount,
                        firstBrokenSequenceNumber = event.sequenceNumber,
                        latestEntryHash = latestHashOverall,
                        explanation = "Missing audit sequence gap detected before #${event.sequenceNumber} (expected #$expectedSequence)."
                    )
                }
                if (event.previousEventHash != expectedPrevHash) {
                    return@withContext ChainVerificationResult(
                        isIntact = false,
                        totalRecordsChecked = checkedCount,
                        firstBrokenSequenceNumber = event.sequenceNumber,
                        latestEntryHash = latestHashOverall,
                        explanation = "Broken previous-hash link at sequence #${event.sequenceNumber}."
                    )
                }
                val recalculated = computeEntrySha256(
                    previousHash = event.previousEventHash,
                    sequenceNumber = event.sequenceNumber,
                    eventUuid = event.eventUuid,
                    deviceId = event.deviceId,
                    eventType = event.eventType,
                    wallClockTimestampMs = event.wallClockTimestampMs,
                    utcOffsetMinutes = event.utcOffsetMinutes,
                    monotonicElapsedRealtimeMs = event.monotonicElapsedRealtimeMs,
                    summary = event.summary,
                    adminIdentity = event.adminIdentity,
                    eventResult = event.eventResult
                )
                if (recalculated != event.entrySha256Hash) {
                    return@withContext ChainVerificationResult(
                        isIntact = false,
                        totalRecordsChecked = checkedCount,
                        firstBrokenSequenceNumber = event.sequenceNumber,
                        latestEntryHash = latestHashOverall,
                        explanation = "Content hash mismatch at sequence #${event.sequenceNumber}: record was modified after creation."
                    )
                }

                expectedPrevHash = event.entrySha256Hash
                expectedSequence++
            }
            offset += page.size
        }

        ChainVerificationResult(
            isIntact = true,
            totalRecordsChecked = checkedCount,
            firstBrokenSequenceNumber = null,
            latestEntryHash = latestHashOverall,
            explanation = "All $checkedCount local audit records passed SHA-256 chain & sequence verification (Local Only — Not Server-Verified)."
        )
    }

    suspend fun resolveAlertAsAdmin(
        alert: SecurityAlertEntity,
        deviceId: String,
        adminNotes: String,
        adminIdentity: String = "IT_ADMIN"
    ) {
        val cleanNotes = adminNotes.trim().ifBlank { "Reviewed and acknowledged by IT Administrator." }
        val resolutionSeq = logEvent(
            deviceId = deviceId,
            eventType = "ADMIN_ALERT_RESOLUTION",
            summary = "Resolved alert [${alert.alertType}] (orig seq #${alert.sourceAuditSequence}): $cleanNotes",
            eventSource = "ADMIN_CONSOLE",
            relatedService = "AlertReview",
            requiresItReview = false,
            isCriticalSecurityEvent = true,
            adminIdentity = adminIdentity,
            eventResult = "SUCCESS"
        )
        dao.markAlertResolvedWithAuditLink(
            alertId = alert.id,
            resolvedAtMs = System.currentTimeMillis(),
            notes = cleanNotes,
            resolutionAuditSeq = resolutionSeq
        )
    }

    companion object {
        const val GENESIS_HASH = "GENESIS_00000000000000000000000000000000000000000000000000000000"
        const val SYNC_LOCAL_UNVERIFIED = "LOCAL_UNVERIFIED"
        const val REVIEW_INFO = "INFO"
        const val REVIEW_REQUIRED = "REQUIRES_IT_REVIEW"
        const val LEGACY_V2_ACTOR = "LEGACY_V2"

        private const val VERIFY_PAGE_SIZE = 250
        const val LOW_STORAGE_WARNING_BYTES = 100_000_000L
        const val CRITICAL_STORAGE_RESERVE_BYTES = 15_000_000L

        fun computeEntrySha256(
            previousHash: String,
            sequenceNumber: Long,
            eventUuid: String,
            deviceId: String,
            eventType: String,
            wallClockTimestampMs: Long,
            utcOffsetMinutes: Int,
            monotonicElapsedRealtimeMs: Long,
            summary: String,
            adminIdentity: String = LEGACY_V2_ACTOR,
            eventResult: String = "SUCCESS"
        ): String {
            val canonicalPayload = buildString {
                append(previousHash).append('|')
                append(sequenceNumber).append('|')
                append(eventUuid).append('|')
                append(deviceId).append('|')
                append(eventType).append('|')
                append(wallClockTimestampMs).append('|')
                append(utcOffsetMinutes).append('|')
                append(monotonicElapsedRealtimeMs).append('|')
                append(summary)
                // Preserve exact hash compatibility with migrated v2 rows while sealing actor & result on v3+ rows
                if (adminIdentity != LEGACY_V2_ACTOR) {
                    append('|').append(adminIdentity)
                    append('|').append(eventResult)
                }
            }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(canonicalPayload.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        private fun queryInternalFreeBytes(context: Context): Long {
            val path = context.filesDir ?: Environment.getDataDirectory()
            val stat = StatFs(path.absolutePath)
            return stat.availableBlocksLong * stat.blockSizeLong
        }

        fun inferEventCategory(
            eventType: String,
            isCriticalSecurityEvent: Boolean,
            requiresItReview: Boolean,
            eventResult: String
        ): String {
            return when (eventType) {
                EventTypes.SIM_REMOVED,
                EventTypes.SIM_REPLACED,
                EventTypes.SECURITY_HOLD_ACTIVATED -> Categories.CONFIRMED_SECURITY_EVENT

                EventTypes.SIM_STATE_UNKNOWN_OFFLINE,
                EventTypes.SIM_IDENTITY_CHANGED,
                EventTypes.MANUAL_TIME_CHANGE_CONFIRMED,
                EventTypes.CLOCK_CHANGE_SOURCE_UNKNOWN,
                "CLOCK_OR_TIMEZONE_CHANGED",
                "CLOCK_CHANGE_OBSERVED",
                "ADMIN_LOGIN_FAILED",
                "ADMIN_LOGIN_LOCKOUT",
                "SECURITY_HOLD_AUTH_FAILED",
                "POLICY_BLOCKED_ATTEMPT" -> Categories.SECURITY_REVIEW

                EventTypes.DEVICE_BASELINE_ESTABLISHED,
                EventTypes.INITIAL_CLOCK_BASELINE,
                EventTypes.NORMAL_REBOOT_CLOCK_RECONCILIATION,
                EventTypes.AUTOMATIC_TIME_SYNCHRONISATION,
                EventTypes.AUTOMATIC_TIMEZONE_ADJUSTMENT,
                EventTypes.SIM_BASELINE_ESTABLISHED,
                EventTypes.SIM_BASELINE_OBSERVED,
                EventTypes.NORMAL_DEVICE_RESTART_SIM_UNCHANGED,
                EventTypes.DEVICE_SHUTDOWN_OBSERVED,
                "DEVICE_REBOOT_OBSERVED" -> Categories.INFORMATIONAL

                else -> when {
                    eventResult == "FAILED" || eventResult == "BLOCKED" || requiresItReview -> Categories.SECURITY_REVIEW
                    !isCriticalSecurityEvent -> Categories.OPERATIONAL
                    else -> Categories.OPERATIONAL
                }
            }
        }
    }
}
