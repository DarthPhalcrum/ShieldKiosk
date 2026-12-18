package com.example.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * WHAT THIS FILE DOES (EXPLAINED FOR A BEGINNER):
 * Think of a database like a set of neat ruled notebooks stored safely inside the phone's flash
 * memory. Each `@Entity` class below is one notebook table with labeled columns:
 * 1. `AuditEventEntity`: Our permanent, numbered security ledger sealed with SHA-256 hashes.
 * 2. `PolicyConfigEntity`: The IT Administrator's rulebook (Dark/Light/System theme, POS Shield
 *    independent 3-layer switches, Security Hold triggers, Data Thresholds, and Approved Apps).
 * 3. `TermsAcknowledgementEntity`: Proof of when an employee accepted the Device-Use & Privacy Notice.
 * 4. `DataUsageSnapshotEntity`: Monthly mobile data readings (using Decimal GB = 1,000,000,000 B).
 * 5. `SimStateSnapshotEntity`: Detailed hardware observations for all physical SIM slots (SIM 1, SIM 2).
 * 6. `SecurityAlertEntity`: Open and IT-reviewed security/billing/SIM/data alerts.
 * 7. `CommunicationAuditEntity`: Lawful metadata for calls and SMS initiated from the managed pad.
 * 8. `SimEventHistoryEntity` (Phase 2 & 3): Append-only SIM card incident history (insertions,
 *    removals, replacements, radio unavailability, detection method, and confidence level).
 * 9. `SecurityHoldEntity` (Phase 5): Persistent IT Security Holds that survive restarts and reboots
 *    until an authenticated IT Administrator reviews and releases them.
 * 10. `DataUsageEventEntity` (Phase 4): Structured application/network data usage events.
 *
 * DEPENDENCIES:
 * Jetpack Room annotations (`@Entity`, `@PrimaryKey`, `@Index`).
 */

@Entity(
    tableName = "audit_events",
    indices = [Index(value = ["eventUuid"], unique = true)]
)
data class AuditEventEntity(
    @PrimaryKey(autoGenerate = true)
    val sequenceNumber: Long = 0L,
    val eventUuid: String,
    val deviceId: String,
    val eventType: String,
    val wallClockTimestampMs: Long,
    val utcOffsetMinutes: Int,
    val monotonicElapsedRealtimeMs: Long,
    val eventSource: String,
    val simSlot: String,
    val relatedService: String,
    val summary: String,
    val syncStatus: String,
    val reviewStatus: String,
    val previousEventHash: String,
    val entrySha256Hash: String,
    val adminIdentity: String = "SYSTEM",
    val eventResult: String = "SUCCESS",
    val eventCategory: String = "OPERATIONAL",
    val previousState: String = "",
    val currentState: String = "",
    val lastKnownValidAtMs: Long = 0L,
    val confidenceStatus: String = "CONFIRMED"
)

@Entity(tableName = "policy_config")
data class PolicyConfigEntity(
    @PrimaryKey
    val id: Int = 1,
    val deviceId: String = "TPS1248",
    val organizationName: String = "Enterprise Operations",
    val monthlyDataThresholdBytes: Long = 2_000_000_000L,
    val warningPercent: Int = 80,
    val allowWifiSettings: Boolean = true,
    val allowBluetooth: Boolean = false,
    val allowAirplaneModeSettings: Boolean = false,
    val allowHotspotSettings: Boolean = false,
    val allowCamera: Boolean = true,
    val allowGalleryViewer: Boolean = true,
    val allowAudioSpeakerTest: Boolean = true,
    val allowPhoneCalls: Boolean = true,
    val allowSmsMessaging: Boolean = true,
    val allowCalculator: Boolean = true,
    val allowCalendar: Boolean = true,
    val allowAlarm: Boolean = true,
    val allowAppInstallWorkflows: Boolean = false,
    val useDarkTheme: Boolean = true,
    val isKioskLockActive: Boolean = true,
    val isRestrictedState: Boolean = false,
    val approvedPackagesCsv: String = "com.android.dialer,com.google.android.dialer,com.android.messaging,com.google.android.apps.messaging,com.android.calculator2,com.google.android.calculator",
    val requiredNoticeVersion: Int = 1,
    val updatedAtMs: Long = 0L,
    val themeMode: String = THEME_DARK,
    val mobileDataPolicyMode: String = MOBILE_DATA_ENABLED,
    val allowMobileDataSettings: Boolean = false,
    val allowNotificationShade: Boolean = false,
    val allowInternationalCalls: Boolean = false,
    val homeCountryDialCode: String = "+1",
    val isMaintenanceMode: Boolean = false,
    val isDeviceRetired: Boolean = false,
    val posLayer1DefaultHomeEnabled: Boolean = true,
    val posLayer2AdminGuardEnabled: Boolean = true,
    val posLayer3LockTaskEnabled: Boolean = false,
    val kioskOperatingState: String = STATE_NORMAL_KIOSK,
    val lastPolicyAppliedAtMs: Long = 0L,
    val lastKnownGoodLayersCsv: String = "1,1,0",
    // ---- Phase 4 & Phase 5 Configurable Data & Security Hold Policies ----
    /** Critical data usage threshold % (e.g. 95% or 100%) before monthly allowance exhaustion. */
    val criticalDataPercent: Int = 95,
    /** Whether reaching Warning / Critical / Allowance thresholds raises IT alerts. */
    val alertOnDataThreshold: Boolean = true,
    /** Security Hold switches — ALL OFF by default so events alert IT unless IT enables auto-hold! */
    val holdOnSimRemoval: Boolean = false,
    val holdOnSimReplacement: Boolean = false,
    val holdOnDataThreshold: Boolean = false,
    val holdOnUnapprovedApp: Boolean = false,
    val holdOnOtherSecurityEvents: Boolean = false,
    /** Employee-safe IT Helpdesk contact instruction shown on the Security Hold screen. */
    val itSupportContactLabel: String = "Contact Corporate IT Desk",
    /** Phase 3: IT policy switch to control manual dialpad/SMS entry (when true, freeform dialing permitted; when false, only company directory contacts permitted). */
    val allowManualDestinationNumbers: Boolean = true,
    /** Phase 4: Authenticated IT manual device hardware serial override / asset tag when system serial is unavailable. */
    val manualDeviceSerial: String = "",
    val manualAssetTag: String = ""
) {
    companion object {
        const val THEME_DARK = "DARK"
        const val THEME_LIGHT = "LIGHT"
        const val THEME_SYSTEM = "SYSTEM"

        const val MOBILE_DATA_ENABLED = "ENABLED"
        const val MOBILE_DATA_DISABLED_BY_POLICY = "DISABLED_BY_POLICY"
        const val MOBILE_DATA_POLICY_RESTRICTED = "POLICY_RESTRICTED"

        const val STATE_NORMAL_KIOSK = "NORMAL_KIOSK_MODE"
        const val STATE_MAINTENANCE = "MAINTENANCE_MODE"
        const val STATE_LOCK_TASK_ENABLED = "LOCK_TASK_ENABLED"
        const val STATE_LOCK_TASK_DISABLED = "LOCK_TASK_DISABLED"
        const val STATE_ADMIN_RECOVERY = "ADMIN_RECOVERY_MODE"
        const val STATE_DEVICE_RETIREMENT = "DEVICE_RETIREMENT_MODE"
        const val STATE_SECURITY_HOLD = "SECURITY_HOLD_ACTIVE"
    }
}

@Entity(tableName = "terms_acknowledgements")
data class TermsAcknowledgementEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val noticeVersion: Int,
    val deviceId: String,
    val acknowledgedAtMs: Long,
    val utcOffsetMinutes: Int,
    val acknowledgedStatement: String
)

@Entity(tableName = "data_usage_snapshots")
data class DataUsageSnapshotEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val deviceId: String,
    val recordedAtMs: Long,
    val billingYearMonth: String,
    val bootSessionId: String,
    val rawCumulativeMobileBytes: Long,
    val deltaMobileBytesAdded: Long,
    val monthlyTotalBytes: Long,
    val measurementType: String,
    val activeSimSlot: String,
    val carrierName: String,
    val connectionType: String,
    val categoryLabel: String,
    val isHotspotActive: Boolean
)

@Entity(tableName = "sim_state_snapshots")
data class SimStateSnapshotEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val slotIndex: Int,
    val slotLabel: String,
    val simStateCode: Int,
    val simStateLabel: String,
    val isSimPresent: Boolean,
    val carrierName: String,
    val subscriptionIdLabel: String,
    val phoneNumberLabel: String,
    val simIdentifierLabel: String,
    val observedAtMs: Long,
    // ---- Phase 2 Rich Hardware & Carrier Fields ----
    /** "SIM PRESENT", "NO SIM", or "UNKNOWN" */
    val slotAvailability: String = "UNKNOWN",
    /** "Econet", "NetOne", "Telecel", "Other", or "Unknown" */
    val telecomProviderCategory: String = "Unknown",
    val networkOperatorName: String = "Unavailable",
    val operatorMccMnc: String = "Unavailable",
    val networkRegistrationState: String = "UNKNOWN",
    /** "GREEN", "GREY", "AMBER", or "RED" */
    val statusSeverity: String = "GREY",
    val retrievedFieldsCsv: String = "",
    val unavailableFieldsCsv: String = "",
    val lastStateChangeAtMs: Long = 0L,
    /** Explicit 7-value state machine: PRESENT, EMPTY, LOCKED, NOT_READY, TEMPORARILY_UNAVAILABLE, UNKNOWN, UNSUPPORTED */
    val slotStateClassification: String = "UNKNOWN"
)

@Entity(tableName = "security_alerts")
data class SecurityAlertEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val alertUuid: String,
    val deviceId: String,
    val alertType: String,
    val severity: String,
    val title: String,
    val details: String,
    val createdAtMs: Long,
    val sourceAuditSequence: Long,
    val isResolvedByAdmin: Boolean = false,
    val resolvedAtMs: Long? = null,
    val resolutionNotes: String? = null,
    val resolutionAuditSequence: Long? = null
)

@Entity(
    tableName = "communication_logs",
    indices = [
        Index(value = ["eventUuid"], unique = true),
        Index(value = ["initiatedAtMs"]),
        Index(value = ["destinationNumber"]),
        Index(value = ["communicationType"])
    ]
)
data class CommunicationAuditEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    /** Unique UUID for every single communication attempt to prevent overwriting */
    val eventUuid: String,
    val deviceId: String,
    val simSlot: String,
    val associatedLineNumber: String,
    val destinationNumber: String,
    val contactName: String = "",
    val communicationType: String, // "CALL" or "SMS"
    val direction: String = "OUTGOING",
    val classification: String, // "DOMESTIC", "INTERNATIONAL", "EMERGENCY"
    val initiatedAtMs: Long,
    val terminatedAtMs: Long? = null,
    val durationSeconds: Long = 0L,
    val carrierName: String,
    val policyOutcome: String, // "ALLOWED", "BLOCKED_INTERNATIONAL", "BLOCKED_POLICY"
    /** Call status: "BUTTON_PRESSED", "INITIATED", "CONNECTED", "ENDED", "FAILED", "BLOCKED" */
    val initiationResult: String = "INITIATED",
    /** Call outcome: "ANSWERED", "UNANSWERED", "REJECTED", "BUSY", "UNKNOWN" */
    val callOutcome: String = "UNKNOWN",
    /** SMS submission: "SUBMITTED", "FAILED", "SENDING" */
    val submissionResult: String = "SUBMITTED",
    /** SMS delivery report: "DELIVERY_CONFIRMED", "DELIVERY_PENDING", "DELIVERY_UNAVAILABLE", "DELIVERY_FAILED" */
    val deliveryResult: String = "DELIVERY_UNAVAILABLE",
    val failureReason: String = "",
    val confirmationAtMs: Long? = null,
    val syncStatus: String = "LOCAL_UNVERIFIED",
    val linkedAuditSequence: Long
)

/**
 * Company-Managed Contact Directory Table:
 * IT-managed approved contacts for employees to call or SMS without manual dialling errors.
 * Supports soft-deletion (isActive = false) so historical logs always retain contact links.
 */
@Entity(
    tableName = "company_contacts",
    indices = [
        Index(value = ["contactUuid"], unique = true),
        Index(value = ["primaryNumber"]),
        Index(value = ["displayName"]),
        Index(value = ["category"])
    ]
)
data class CompanyContactEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val contactUuid: String,
    val displayName: String,
    val primaryNumber: String,
    val secondaryNumber: String = "",
    val category: String = "General", // e.g. Operations, Support, Administration, Dispatch
    val departmentOrRole: String = "",
    val notes: String = "",
    val isActive: Boolean = true,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val createdByAdmin: String = "IT_ADMIN",
    val updatedByAdmin: String = "IT_ADMIN"
)

/**
 * IT-Registered SIM Telephone Number Table:
 * Distinguishes unverified manually dialed numbers from authenticated IT-registered company SIM numbers.
 */
@Entity(
    tableName = "it_registered_sims",
    indices = [Index(value = ["slotIndex"], unique = true)]
)
data class ItSimRegistrationEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val slotIndex: Int,
    val slotLabel: String,
    val registeredNumber: String,
    val registeredByAdmin: String,
    val registeredAtMs: Long,
    val verificationStatus: String = "VERIFIED_BY_IT", // "VERIFIED_BY_IT", "PENDING_VERIFICATION"
    val lastVerifiedAtMs: Long = System.currentTimeMillis(),
    val notes: String = "",
    val iccid: String = "",
    val carrier: String = "",
    val status: String = "ACTIVE" // "ACTIVE", "INACTIVE", "DEPLETED", "SUSPENDED", "REMOVED", "REPLACED", "STOLEN", "RETIRED"
)

/**
 * Phase 4 & 5 Audit Table:
 * Tracks the complete lifecycle and replacement history of SIM cards assigned to this device,
 * recording the old SIM status (depleted, stolen, damaged, replaced), the new SIM details,
 * reason for swap, authenticated IT admin, and timestamp.
 */
@Entity(
    tableName = "sim_replacement_history",
    indices = [
        Index(value = ["replacementUuid"], unique = true),
        Index(value = ["slotIndex"]),
        Index(value = ["replacedAtMs"])
    ]
)
data class SimReplacementRecordEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val replacementUuid: String,
    val deviceId: String,
    val slotIndex: Int,
    val slotLabel: String,
    val oldPhoneNumber: String,
    val oldIccid: String,
    val oldCarrier: String,
    val oldSimStatus: String, // "REPLACED", "DEPLETED", "STOLEN", "LOST", "DAMAGED", "RETIRED"
    val newPhoneNumber: String,
    val newIccid: String,
    val newCarrier: String,
    val reason: String,
    val adminIdentity: String,
    val replacedAtMs: Long,
    val notes: String = ""
)

/**
 * Phase 2 & Phase 3 Append-Only SIM Incident History Table:
 * Records every detected SIM removal, insertion, replacement, temporary unavailability, network
 * provider change, and monitoring interruption with explicit `detectionMethod` and `confidenceLevel`
 * (`CONFIRMED` vs `INFERRED`).
 */
@Entity(
    tableName = "sim_event_history",
    indices = [Index(value = ["eventUuid"], unique = true)]
)
data class SimEventHistoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val eventUuid: String,
    val deviceId: String,
    val slotIndex: Int,
    val slotLabel: String,
    val eventType: String,
    val previousSimIdentity: String,
    val newSimIdentity: String,
    val previousProvider: String,
    val newProvider: String,
    val previousPhoneNumber: String,
    val newPhoneNumber: String,
    val occurredAtMs: Long,
    /** e.g. SUBSCRIPTION_LISTENER, SIM_STATE_BROADCAST, TELEPHONY_CALLBACK, PERIODIC_RECONCILIATION, BOOT_RECONCILIATION */
    val detectionMethod: String,
    /** "CONFIRMED" or "INFERRED" */
    val confidenceLevel: String,
    val summaryDetails: String,
    val isReviewedByIt: Boolean = false,
    val reviewedByAdmin: String? = null,
    val reviewedAtMs: Long? = null,
    val reviewNotes: String? = null,
    val linkedAuditSequence: Long
)

/**
 * Phase 5 Persistent IT Security Hold Table:
 * When enabled by IT policy, locks the device into a prominent non-dismissible hold screen across
 * app restarts and device reboots until an authenticated IT Administrator reviews and releases it.
 */
@Entity(
    tableName = "security_holds",
    indices = [Index(value = ["holdUuid"], unique = true)]
)
data class SecurityHoldEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val holdUuid: String,
    val deviceId: String,
    val triggerEventType: String,
    val publicReasonHeadline: String,
    val simSlotLabel: String,
    val internalIncidentDetails: String,
    val triggeredAtMs: Long,
    val isActive: Boolean = true,
    val sourceAuditSequence: Long,
    val releasedAtMs: Long? = null,
    val releasedByAdmin: String? = null,
    /** "RELEASED_TO_NORMAL_KIOSK" or "KEPT_RESTRICTED" */
    val releaseDecision: String? = null,
    val releaseComments: String? = null,
    val releaseAuditSequence: Long? = null
)

/**
 * Phase 4 Structured Data Usage Event Ledger:
 * Records application usage spikes, threshold crossings, mobile data / hotspot / network type
 * transitions, and monitoring gap detections.
 */
@Entity(
    tableName = "data_usage_events",
    indices = [Index(value = ["eventUuid"], unique = true)]
)
data class DataUsageEventEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val eventUuid: String,
    val deviceId: String,
    val eventType: String,
    val packageNameOrBucket: String,
    val appDisplayName: String,
    val mobileRxBytes: Long,
    val mobileTxBytes: Long,
    val wifiTotalBytes: Long,
    val simSlotOrScope: String,
    val networkTypeLabel: String,
    val recordedAtMs: Long,
    val summary: String,
    val linkedAuditSequence: Long
)

/**
 * Initial & Ongoing Device Hardware/Clock/SIM Baseline Table (Phase 1):
 * Prevents false security alarms (such as `CLOCK_CHANGE_OBSERVED` or false SIM removals)
 * during first enrollment, normal Android startup, empty dual-SIM slots, or automatic NITZ/NTP
 * time synchronization.
 */
@Entity(tableName = "device_baseline")
data class DeviceBaselineEntity(
    @PrimaryKey
    val id: Int = 1,
    /** BASELINE_NOT_CREATED, BASELINE_INITIALISING, BASELINE_ESTABLISHED, BASELINE_REQUIRES_RECONCILIATION */
    val baselineStatus: String = STATUS_NOT_CREATED,
    val deviceId: String = "TPS1248",
    val manufacturer: String = "",
    val model: String = "",
    val androidVersion: String = "",
    val sdkInt: Int = 0,
    val baselineCreatedAtMs: Long = 0L,
    val baselineWallTimeMs: Long = 0L,
    val baselineElapsedRealtimeMs: Long = 0L,
    val baselineTimezoneId: String = "",
    val baselineAutoTimeEnabled: Boolean = true,
    val baselineAutoTimeZoneEnabled: Boolean = true,
    val expectedSimSlotCount: Int = 1,
    val simSlotsBaselineSummary: String = "",
    val lastBootCount: Int = 0,
    val lastBootAtMs: Long = 0L,
    val lastShutdownAtMs: Long = 0L,
    val lastReconciledAtMs: Long = 0L,
    val lastReconciledElapsedMs: Long = 0L,
    val lastReconciledTimezoneId: String = "",
    val lastClockStatus: String = "INITIAL_CLOCK_BASELINE"
) {
    companion object {
        const val STATUS_NOT_CREATED = "BASELINE_NOT_CREATED"
        const val STATUS_INITIALISING = "BASELINE_INITIALISING"
        const val STATUS_ESTABLISHED = "BASELINE_ESTABLISHED"
        const val STATUS_REQUIRES_RECONCILIATION = "BASELINE_REQUIRES_RECONCILIATION"
    }
}

/**
 * Timestamped Application Cache Optimization Ledger (Schema v9):
 * Tracks every cache-clearing action initiated for IT-authorized applications, OS storage cache
 * cleanup, or ShieldKiosk's own local temp cache with exact timestamps, UTC offset, actor,
 * before/after cache size (when OS Usage Access permits `StorageStatsManager` inspection), and
 * honest verification status.
 */
@Entity(
    tableName = "app_cache_clear_events",
    indices = [
        Index(value = ["eventUuid"], unique = true),
        Index(value = ["packageName"]),
        Index(value = ["initiatedAtMs"])
    ]
)
data class AppCacheClearEventEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val eventUuid: String,
    val deviceId: String,
    val packageName: String,
    val appDisplayName: String,
    val initiatedAtMs: Long,
    val completedAtMs: Long = 0L,
    val utcOffsetMinutes: Int = 0,
    /** ANDROID_APP_INFO_CACHE_CLEAR, OS_STORAGE_CACHE_DIALOG, or SELF_APP_CACHE_CLEAR */
    val method: String,
    val actorIdentity: String = "EMPLOYEE_USER",
    /** -1L when OS Usage Access / StorageStatsManager is unavailable on this device/API. */
    val cacheBytesBefore: Long = -1L,
    /** -1L when OS Usage Access / StorageStatsManager is unavailable on this device/API. */
    val cacheBytesAfter: Long = -1L,
    val bytesFreed: Long = 0L,
    /**
     * PENDING_USER_ACTION, VERIFIED_CACHE_REDUCED, VERIFIED_ALREADY_CLEAN,
     * NO_CACHE_REDUCTION_OBSERVED, COMPLETED_UNVERIFIED_NO_USAGE_ACCESS, SELF_CACHE_CLEARED, FAILED
     */
    val verificationStatus: String,
    val summary: String,
    val linkedAuditSequence: Long = 0L
)


