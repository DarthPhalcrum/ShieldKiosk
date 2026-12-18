package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * WHAT THIS FILE DOES (EXPLAINED FOR A BEGINNER):
 * Defines `KioskDao`—the safe SQL commands that read and write to our database tables.
 *
 * WHY WE NEED IT:
 * 1. **Append-Only Security**: Notice there is NO `DELETE` command on `audit_events`,
 *    `communication_logs`, `sim_event_history`, or `data_usage_events`! Historical security records
 *    cannot be silently erased.
 * 2. **Paginated Queries (`LIMIT :limit`)**: Prevents `OutOfMemoryError` or UI slowdowns during
 *    heavy stress tests with hundreds or thousands of SIM or data alerts!
 */
@Dao
interface KioskDao {

    // -------------------- APPEND-ONLY AUDIT EVENTS --------------------

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAuditEvent(event: AuditEventEntity): Long

    @Query("SELECT * FROM audit_events ORDER BY sequenceNumber DESC LIMIT 1")
    suspend fun getLatestAuditEvent(): AuditEventEntity?

    @Query("SELECT * FROM audit_events ORDER BY sequenceNumber ASC")
    suspend fun getAllAuditEventsAscending(): List<AuditEventEntity>

    @Query("SELECT * FROM audit_events ORDER BY sequenceNumber ASC LIMIT :limit OFFSET :offset")
    suspend fun getAuditEventsAscendingPage(limit: Int, offset: Int): List<AuditEventEntity>

    @Query("SELECT * FROM audit_events ORDER BY sequenceNumber DESC LIMIT :limit OFFSET :offset")
    suspend fun getAuditEventsDescendingPage(limit: Int, offset: Int): List<AuditEventEntity>

    @Query("SELECT * FROM audit_events ORDER BY sequenceNumber DESC LIMIT :limit")
    fun observeRecentAuditEvents(limit: Int = 100): Flow<List<AuditEventEntity>>

    @Query("SELECT COUNT(*) FROM audit_events")
    fun observeTotalAuditCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM audit_events")
    suspend fun getTotalAuditCountOnce(): Int

    @Query("SELECT COUNT(*) FROM audit_events WHERE syncStatus = 'LOCAL_UNVERIFIED'")
    fun observeUnsyncedAuditCount(): Flow<Int>

    @Query(
        "SELECT * FROM audit_events WHERE wallClockTimestampMs BETWEEN :startMs AND :endMs ORDER BY sequenceNumber ASC LIMIT :maxRows"
    )
    suspend fun getAuditEventsInRange(
        startMs: Long,
        endMs: Long,
        maxRows: Int = 500
    ): List<AuditEventEntity>

    // -------------------- POLICY CONFIGURATION --------------------

    @Query("SELECT * FROM policy_config WHERE id = 1 LIMIT 1")
    fun observePolicyConfig(): Flow<PolicyConfigEntity?>

    @Query("SELECT * FROM policy_config WHERE id = 1 LIMIT 1")
    suspend fun getPolicyConfigOnce(): PolicyConfigEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePolicyConfig(config: PolicyConfigEntity)

    // -------------------- TERMS & PRIVACY ACKNOWLEDGEMENTS --------------------

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTermsAcknowledgement(ack: TermsAcknowledgementEntity): Long

    @Query("SELECT * FROM terms_acknowledgements ORDER BY acknowledgedAtMs DESC LIMIT 1")
    fun observeLatestTermsAcknowledgement(): Flow<TermsAcknowledgementEntity?>

    @Query("SELECT * FROM terms_acknowledgements ORDER BY acknowledgedAtMs DESC LIMIT 1")
    suspend fun getLatestTermsAcknowledgementOnce(): TermsAcknowledgementEntity?

    // -------------------- MOBILE DATA USAGE SNAPSHOTS --------------------

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertDataUsageSnapshot(snapshot: DataUsageSnapshotEntity): Long

    @Query("SELECT * FROM data_usage_snapshots ORDER BY id DESC LIMIT 1")
    suspend fun getLatestDataUsageSnapshot(): DataUsageSnapshotEntity?

    @Query("SELECT * FROM data_usage_snapshots ORDER BY id DESC LIMIT 1")
    fun observeLatestDataUsageSnapshot(): Flow<DataUsageSnapshotEntity?>

    @Query(
        "SELECT COALESCE(SUM(deltaMobileBytesAdded), 0) FROM data_usage_snapshots WHERE billingYearMonth = :yearMonth"
    )
    suspend fun getAccumulatedDeltaBytesForMonth(yearMonth: String): Long

    @Query("SELECT * FROM data_usage_snapshots ORDER BY recordedAtMs DESC LIMIT :limit")
    suspend fun getRecentDataSnapshots(limit: Int = 50): List<DataUsageSnapshotEntity>

    // -------------------- SIM CARD SNAPSHOTS --------------------

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSimSnapshot(snapshot: SimStateSnapshotEntity): Long

    @Query("SELECT * FROM sim_state_snapshots WHERE slotIndex = :slotIndex ORDER BY id DESC LIMIT 1")
    suspend fun getLatestSimSnapshotForSlot(slotIndex: Int): SimStateSnapshotEntity?

    @Query(
        "SELECT * FROM sim_state_snapshots WHERE slotIndex = :slotIndex AND isSimPresent = 1 ORDER BY id DESC LIMIT 1"
    )
    suspend fun getLastPresentSimSnapshotForSlot(slotIndex: Int): SimStateSnapshotEntity?

    @Query(
        "SELECT * FROM sim_state_snapshots WHERE slotIndex = :slotIndex AND (isSimPresent = 1 OR simStateCode = :absentStateCode) ORDER BY id DESC LIMIT 1"
    )
    suspend fun getLatestConfirmedPresenceSnapshotForSlot(
        slotIndex: Int,
        absentStateCode: Int = android.telephony.TelephonyManager.SIM_STATE_ABSENT
    ): SimStateSnapshotEntity?

    @Query("SELECT * FROM sim_state_snapshots ORDER BY observedAtMs DESC LIMIT :limit")
    fun observeRecentSimSnapshots(limit: Int = 30): Flow<List<SimStateSnapshotEntity>>

    @Query("SELECT * FROM sim_state_snapshots ORDER BY observedAtMs DESC LIMIT :limit")
    suspend fun getRecentSimSnapshotsOnce(limit: Int = 40): List<SimStateSnapshotEntity>

    // -------------------- SIM INCIDENT EVENT HISTORY (PHASE 2 & 3) --------------------

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSimEventHistory(event: SimEventHistoryEntity): Long

    @Query("SELECT * FROM sim_event_history ORDER BY occurredAtMs DESC LIMIT :limit")
    fun observeSimEventHistory(limit: Int = 60): Flow<List<SimEventHistoryEntity>>

    @Query("SELECT * FROM sim_event_history ORDER BY occurredAtMs DESC LIMIT :limit")
    suspend fun getSimEventHistoryOnce(limit: Int = 200): List<SimEventHistoryEntity>

    @Query("SELECT COUNT(*) FROM sim_event_history")
    fun observeTotalSimEventCount(): Flow<Int>

    @Query(
        """
        UPDATE sim_event_history
        SET isReviewedByIt = 1,
            reviewedByAdmin = :adminIdentity,
            reviewedAtMs = :reviewedAtMs,
            reviewNotes = :notes
        WHERE id = :eventId
        """
    )
    suspend fun markSimEventReviewed(
        eventId: Long,
        adminIdentity: String,
        reviewedAtMs: Long,
        notes: String
    )

    // -------------------- SECURITY & THRESHOLD ALERTS (PAGINATED) --------------------

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSecurityAlert(alert: SecurityAlertEntity): Long

    @Query("SELECT * FROM security_alerts ORDER BY createdAtMs DESC LIMIT :limit")
    fun observeSecurityAlertsLimited(limit: Int = 60): Flow<List<SecurityAlertEntity>>

    @Query("SELECT * FROM security_alerts ORDER BY createdAtMs DESC LIMIT 200")
    fun observeAllSecurityAlerts(): Flow<List<SecurityAlertEntity>>

    @Query("SELECT COUNT(*) FROM security_alerts")
    fun observeTotalSecurityAlertCount(): Flow<Int>

    @Query("SELECT * FROM security_alerts WHERE isResolvedByAdmin = 0 ORDER BY createdAtMs DESC LIMIT 50")
    fun observeActiveUnresolvedAlerts(): Flow<List<SecurityAlertEntity>>

    @Query("SELECT * FROM security_alerts ORDER BY createdAtMs DESC LIMIT :limit")
    suspend fun getAllSecurityAlertsOnce(limit: Int = 250): List<SecurityAlertEntity>

    @Query(
        "SELECT * FROM security_alerts WHERE alertType = :alertType AND isResolvedByAdmin = 0 LIMIT 1"
    )
    suspend fun getActiveAlertByType(alertType: String): SecurityAlertEntity?

    @Query(
        "SELECT * FROM security_alerts WHERE alertType = :alertType AND isResolvedByAdmin = 0 ORDER BY createdAtMs DESC"
    )
    suspend fun getActiveAlertsByType(alertType: String): List<SecurityAlertEntity>

    @Query(
        """
        UPDATE security_alerts 
        SET isResolvedByAdmin = 1, 
            resolvedAtMs = :resolvedAtMs, 
            resolutionNotes = :notes, 
            resolutionAuditSequence = :resolutionAuditSeq 
        WHERE id = :alertId
        """
    )
    suspend fun markAlertResolvedWithAuditLink(
        alertId: Long,
        resolvedAtMs: Long,
        notes: String,
        resolutionAuditSeq: Long
    )

    // -------------------- PERSISTENT IT SECURITY HOLDS (PHASE 5) --------------------

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSecurityHold(hold: SecurityHoldEntity): Long

    @Query("SELECT * FROM security_holds WHERE isActive = 1 ORDER BY triggeredAtMs DESC LIMIT 1")
    fun observeActiveSecurityHold(): Flow<SecurityHoldEntity?>

    @Query("SELECT * FROM security_holds WHERE isActive = 1 ORDER BY triggeredAtMs DESC LIMIT 1")
    suspend fun getActiveSecurityHoldOnce(): SecurityHoldEntity?

    @Query("SELECT * FROM security_holds ORDER BY triggeredAtMs DESC LIMIT :limit")
    fun observeSecurityHoldHistory(limit: Int = 50): Flow<List<SecurityHoldEntity>>

    @Query("SELECT * FROM security_holds ORDER BY triggeredAtMs DESC LIMIT :limit")
    suspend fun getSecurityHoldHistoryOnce(limit: Int = 100): List<SecurityHoldEntity>

    @Query(
        """
        UPDATE security_holds
        SET isActive = 0,
            releasedAtMs = :releasedAtMs,
            releasedByAdmin = :releasedByAdmin,
            releaseDecision = :decision,
            releaseComments = :comments,
            releaseAuditSequence = :releaseAuditSeq
        WHERE isActive = 1
        """
    )
    suspend fun releaseActiveSecurityHolds(
        releasedAtMs: Long,
        releasedByAdmin: String,
        decision: String,
        comments: String,
        releaseAuditSeq: Long
    )

    // -------------------- DATA USAGE EVENTS (PHASE 4) --------------------

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertDataUsageEvent(event: DataUsageEventEntity): Long

    @Query("SELECT * FROM data_usage_events ORDER BY recordedAtMs DESC LIMIT :limit")
    fun observeDataUsageEvents(limit: Int = 60): Flow<List<DataUsageEventEntity>>

    @Query("SELECT * FROM data_usage_events ORDER BY recordedAtMs DESC LIMIT :limit")
    suspend fun getDataUsageEventsOnce(limit: Int = 150): List<DataUsageEventEntity>

    // -------------------- LAWFUL COMMUNICATION AUDIT METADATA --------------------

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCommunicationLog(entry: CommunicationAuditEntity): Long

    @Query(
        """
        UPDATE communication_logs
        SET terminatedAtMs = :terminatedAtMs,
            durationSeconds = :durationSeconds,
            initiationResult = :initiationResult,
            callOutcome = :callOutcome
        WHERE id = :id
        """
    )
    suspend fun updateCallCompletionMetadata(
        id: Long,
        terminatedAtMs: Long?,
        durationSeconds: Long,
        initiationResult: String = "ENDED",
        callOutcome: String = "UNKNOWN"
    )

    @Query(
        """
        UPDATE communication_logs
        SET submissionResult = :submissionResult,
            deliveryResult = :deliveryResult,
            failureReason = :failureReason,
            confirmationAtMs = :confirmationAtMs
        WHERE id = :id
        """
    )
    suspend fun updateSmsStatusMetadata(
        id: Long,
        submissionResult: String,
        deliveryResult: String,
        failureReason: String,
        confirmationAtMs: Long
    )

    @Query("SELECT * FROM communication_logs ORDER BY initiatedAtMs DESC LIMIT :limit")
    fun observeRecentCommunicationLogs(limit: Int = 100): Flow<List<CommunicationAuditEntity>>

    @Query("SELECT * FROM communication_logs ORDER BY initiatedAtMs DESC LIMIT :limit")
    suspend fun getRecentCommunicationLogsOnce(limit: Int = 100): List<CommunicationAuditEntity>

    @Query("SELECT COUNT(*) FROM communication_logs")
    fun observeTotalCommunicationLogCount(): Flow<Int>

    // -------------------- COMPANY CONTACT DIRECTORY (PHASE 2) --------------------

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCompanyContact(contact: CompanyContactEntity): Long

    @Update
    suspend fun updateCompanyContact(contact: CompanyContactEntity)

    @Query("SELECT * FROM company_contacts WHERE isActive = 1 ORDER BY displayName ASC")
    fun observeActiveCompanyContacts(): Flow<List<CompanyContactEntity>>

    @Query("SELECT * FROM company_contacts ORDER BY displayName ASC")
    fun observeAllCompanyContacts(): Flow<List<CompanyContactEntity>>

    @Query("SELECT * FROM company_contacts WHERE id = :contactId LIMIT 1")
    suspend fun getCompanyContactById(contactId: Long): CompanyContactEntity?

    @Query("SELECT * FROM company_contacts WHERE isActive = 1 AND (primaryNumber = :number OR secondaryNumber = :number) LIMIT 1")
    suspend fun findContactByNumber(number: String): CompanyContactEntity?

    @Query("SELECT DISTINCT category FROM company_contacts WHERE category != '' ORDER BY category ASC")
    fun observeContactCategories(): Flow<List<String>>

    @Query("UPDATE company_contacts SET isActive = :isActive, updatedAtMs = :updatedAtMs, updatedByAdmin = :admin WHERE id = :contactId")
    suspend fun setContactActiveStatus(contactId: Long, isActive: Boolean, updatedAtMs: Long, admin: String)

    @Query("DELETE FROM company_contacts WHERE id = :contactId")
    suspend fun deleteCompanyContactHard(contactId: Long)

    // -------------------- IT-REGISTERED SIM TELEPHONE NUMBERS (PHASE 6) --------------------

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveItRegisteredSim(registeredSim: ItSimRegistrationEntity): Long

    @Query("SELECT * FROM it_registered_sims ORDER BY slotIndex ASC")
    fun observeItRegisteredSims(): Flow<List<ItSimRegistrationEntity>>

    @Query("SELECT * FROM it_registered_sims WHERE slotIndex = :slotIndex LIMIT 1")
    suspend fun getItRegisteredSimBySlot(slotIndex: Int): ItSimRegistrationEntity?

    // -------------------- SIM REPLACEMENT & INVENTORY HISTORY (PHASE 4) --------------------

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSimReplacementRecord(record: SimReplacementRecordEntity): Long

    @Query("SELECT * FROM sim_replacement_history ORDER BY replacedAtMs DESC")
    fun observeSimReplacementHistory(): Flow<List<SimReplacementRecordEntity>>

    @Query("SELECT * FROM sim_replacement_history ORDER BY replacedAtMs DESC LIMIT :limit")
    suspend fun getSimReplacementHistoryOnce(limit: Int = 100): List<SimReplacementRecordEntity>

    @Query("SELECT * FROM sim_replacement_history WHERE slotIndex = :slotIndex ORDER BY replacedAtMs DESC")
    suspend fun getReplacementsForSlot(slotIndex: Int): List<SimReplacementRecordEntity>

    // -------------------- INITIAL & ONGOING DEVICE BASELINE (PHASE 1) --------------------

    @Query("SELECT * FROM device_baseline WHERE id = 1 LIMIT 1")
    fun observeDeviceBaseline(): Flow<DeviceBaselineEntity?>

    @Query("SELECT * FROM device_baseline WHERE id = 1 LIMIT 1")
    suspend fun getDeviceBaselineOnce(): DeviceBaselineEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveDeviceBaseline(baseline: DeviceBaselineEntity)

    @Query("SELECT * FROM audit_events WHERE eventCategory = :category ORDER BY sequenceNumber DESC LIMIT :limit")
    fun observeAuditEventsByCategory(category: String, limit: Int = 100): Flow<List<AuditEventEntity>>

    // -------------------- TIMESTAMPED APP CACHE OPTIMIZATION LOGS (SCHEMA V9) --------------------

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAppCacheClearEvent(event: AppCacheClearEventEntity): Long

    @Query(
        """
        UPDATE app_cache_clear_events
        SET completedAtMs = :completedAtMs,
            cacheBytesAfter = :cacheBytesAfter,
            bytesFreed = :bytesFreed,
            verificationStatus = :verificationStatus,
            summary = :summary,
            linkedAuditSequence = :linkedAuditSequence
        WHERE id = :eventId
        """
    )
    suspend fun updateAppCacheClearCompletion(
        eventId: Long,
        completedAtMs: Long,
        cacheBytesAfter: Long,
        bytesFreed: Long,
        verificationStatus: String,
        summary: String,
        linkedAuditSequence: Long
    )

    @Query("SELECT * FROM app_cache_clear_events ORDER BY initiatedAtMs DESC LIMIT :limit")
    fun observeRecentAppCacheClearEvents(limit: Int = 100): Flow<List<AppCacheClearEventEntity>>

    @Query("SELECT * FROM app_cache_clear_events ORDER BY initiatedAtMs DESC LIMIT :limit")
    suspend fun getRecentAppCacheClearEventsOnce(limit: Int = 100): List<AppCacheClearEventEntity>

    @Query("SELECT * FROM app_cache_clear_events WHERE packageName = :packageName ORDER BY initiatedAtMs DESC, id DESC LIMIT 1")
    suspend fun getLatestCacheClearForPackage(packageName: String): AppCacheClearEventEntity?

    @Query(
        """
        SELECT * FROM app_cache_clear_events
        WHERE verificationStatus = :pendingStatus
        ORDER BY initiatedAtMs DESC, id DESC
        """
    )
    suspend fun getPendingAppCacheClearEventsOnce(
        pendingStatus: String = "PENDING_USER_ACTION"
    ): List<AppCacheClearEventEntity>
}
