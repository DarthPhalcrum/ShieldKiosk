package com.example.viewmodel

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.KioskServiceLocator
import com.example.audit.AuditLogManager
import com.example.data.AppCacheClearEventEntity
import com.example.data.AuditEventEntity
import com.example.data.CommunicationAuditEntity
import com.example.data.CompanyContactEntity
import com.example.data.DataUsageEventEntity
import com.example.data.DataUsageSnapshotEntity
import com.example.data.DeviceBaselineEntity
import com.example.data.ItSimRegistrationEntity
import com.example.data.PolicyConfigEntity
import com.example.data.SecurityAlertEntity
import com.example.data.SecurityHoldEntity
import com.example.data.SimEventHistoryEntity
import com.example.data.SimReplacementRecordEntity
import com.example.data.SimStateSnapshotEntity
import com.example.data.TermsAcknowledgementEntity
import com.example.media.KioskMediaManager
import com.example.policy.KioskPolicyManager
import com.example.reporting.CsvReportGenerator
import com.example.reporting.PdfReportGenerator
import com.example.security.AdminAuthenticationManager
import com.example.security.CrashRecoveryManager
import com.example.security.SecurityHoldManager
import com.example.sync.OfflineSyncEngine
import com.example.telemetry.AppCacheMaintenanceManager
import com.example.telemetry.AppDataUsageManager
import com.example.telemetry.DataUsageManager
import com.example.telemetry.DeviceStatusManager
import com.example.telemetry.SimStatusManager
import java.io.File
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * WHAT THIS CLASS DOES (EXPLAINED FOR A BEGINNER):
 * Think of `KioskViewModel` as the control tower for ShieldKiosk:
 * - Coordinates real-time multi-slot SIM monitoring (`SimRealtimeMonitor` + `SimStatusManager`)
 * - Queries per-application Mobile & Wi-Fi data attribution (`AppDataUsageManager`)
 * - Evaluates and releases configurable IT Security Holds (`SecurityHoldManager`)
 * - Enforces the 3 independent POS Shield security layers (`KioskPolicyManager`)
 * - Generates offline PDF + CSV Device Diagnostic Reports (`PdfReportGenerator` + `CsvReportGenerator`)
 * - Paginates alerts, SIM incidents, and SHA-256 audit records so large histories never crash RAM!
 */
class KioskViewModel(
    private val services: KioskServiceLocator
) : ViewModel() {

    enum class ActiveScreen {
        KIOSK_DASHBOARD,
        COMMUNICATIONS_HUB,
        SUPPORT_DIAGNOSTICS,
        DOCUMENT_CAMERA_VIEWER,
        ADMIN_CONSOLE,
        PDF_REPORT_PREVIEW
    }

    data class UiTransientState(
        val isAdminEnrolled: Boolean = false,
        val oneTimeEnrollmentRecoveryKey: String? = null,
        val currentScreen: ActiveScreen = ActiveScreen.KIOSK_DASHBOARD,
        val isAdminAuthenticated: Boolean = false,
        val activeAdminIdentity: String = "IT_ADMIN",
        val showAdminLoginModal: Boolean = false,
        val statusBannerMessage: String? = null,
        val isErrorBanner: Boolean = false,
        val enrollmentMode: KioskPolicyManager.EnrollmentMode = KioskPolicyManager.EnrollmentMode.STANDARD_FALLBACK,
        val isLockTaskActive: Boolean = false,
        val posReadiness: KioskPolicyManager.PosLockdownReadiness = KioskPolicyManager.PosLockdownReadiness(
            operatingState = PolicyConfigEntity.STATE_NORMAL_KIOSK,
            layer1ConfiguredOn = true,
            layer2ConfiguredOn = true,
            layer3ConfiguredOn = false,
            isMaintenanceMode = false,
            isDeviceRetired = false,
            isHomeAliasEnabled = true,
            isDefaultHomeSelected = false,
            isDeviceAdminActive = false,
            isDeviceOwner = false,
            isScreenPinnedOrLockTask = false,
            isConsumerSingleAppPinned = false
        ),
        val lockTaskPrecheck: KioskPolicyManager.LockTaskPrerequisiteCheck? = null,
        val osLockTaskStateLabel: String = "LOCK_TASK_INACTIVE",
        val crashDiagnostics: CrashRecoveryManager.CrashDiagnosticsSnapshot? = null,
        val liveTelemetry: DeviceStatusManager.LiveDeviceTelemetry? = null,
        val liveSimSlots: List<SimStatusManager.ObservedSimSlot> = emptyList(),
        val dataEvaluation: DataUsageManager.DataUsageEvaluation? = null,
        val appUsageReport: AppDataUsageManager.AppUsageReport? = null,
        val isLoadingAppUsage: Boolean = false,
        val selectedUsagePeriod: AppDataUsageManager.PeriodFilter = AppDataUsageManager.PeriodFilter.CURRENT_MONTH,
        val customRangeDays: Int = 14,
        val selectedSimScope: String = "AGGREGATE",
        val storageHealth: AuditLogManager.StorageHealthStatus? = null,
        val installedApps: List<KioskPolicyManager.InstalledAppItem> = emptyList(),
        val chainVerification: AuditLogManager.ChainVerificationResult? = null,
        val generatedReport: PdfReportGenerator.GeneratedPdfReport? = null,
        val generatedCsvReport: CsvReportGenerator.GeneratedCsvReport? = null,
        val isGeneratingPdf: Boolean = false,
        val capturedDocuments: List<KioskMediaManager.CapturedDocumentItem> = emptyList(),
        val auditPageLimit: Int = 100,
        val alertsPageLimit: Int = 60,
        val simEventsPageLimit: Int = 60,
        val commHubInitialTab: Int = 0,
        val prefilledCommDestination: String = "",
        val prefilledCommContactName: String = "",
        val cachedTermsAcceptedVersion: Int = -1
    )

    @Volatile
    private var isApprovedExternalSessionActive: Boolean = false

    @Volatile
    private var approvedExternalWindowUntilElapsedMs: Long = 0L

    @Volatile
    private var lastFullRefreshElapsedMs: Long = 0L

    private val refreshMutex = Mutex()

    private val auditLimitFlow = MutableStateFlow(100)
    private val alertsLimitFlow = MutableStateFlow(60)
    private val simEventsLimitFlow = MutableStateFlow(60)

    private val _transient = MutableStateFlow(
        UiTransientState(
            isAdminEnrolled = services.adminAuthManager.isAdminEnrolled(),
            enrollmentMode = services.policyManager.getEnrollmentMode(),
            isLockTaskActive = services.policyManager.isLockTaskCurrentlyActive(),
            posReadiness = services.policyManager.evaluatePosLockdownReadiness(
                PolicyConfigEntity(),
                services.adminAuthManager.isRecoveryMechanismAvailable()
            ),
            lockTaskPrecheck = services.policyManager.validateLockTaskPrerequisites(
                PolicyConfigEntity(),
                services.adminAuthManager,
                services.crashRecoveryManager
            ),
            osLockTaskStateLabel = services.policyManager.getLockTaskStateLabel(),
            crashDiagnostics = services.crashRecoveryManager.getDiagnosticsSnapshot(),
            storageHealth = services.auditLogManager.checkStorageHealth(),
            cachedTermsAcceptedVersion = services.getCachedAcceptedTermsVersion()
        )
    )
    val transientState: StateFlow<UiTransientState> = _transient.asStateFlow()

    val policyConfig: StateFlow<PolicyConfigEntity> = services.dao.observePolicyConfig()
        .map { dbConfig -> dbConfig ?: PolicyConfigEntity() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PolicyConfigEntity())

    val latestTermsAck: StateFlow<TermsAcknowledgementEntity?> =
        services.dao.observeLatestTermsAcknowledgement()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val activeAlerts: StateFlow<List<SecurityAlertEntity>> =
        services.dao.observeActiveUnresolvedAlerts()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    val allAlerts: StateFlow<List<SecurityAlertEntity>> =
        alertsLimitFlow.flatMapLatest { limit ->
            services.dao.observeSecurityAlertsLimited(limit)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val totalAlertCount: StateFlow<Int> =
        services.dao.observeTotalSecurityAlertCount()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val simEventHistory: StateFlow<List<SimEventHistoryEntity>> =
        simEventsLimitFlow.flatMapLatest { limit ->
            services.dao.observeSimEventHistory(limit)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val totalSimEventCount: StateFlow<Int> =
        services.dao.observeTotalSimEventCount()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val activeSecurityHold: StateFlow<SecurityHoldEntity?> =
        services.securityHoldManager.observeActiveHold()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val securityHoldHistory: StateFlow<List<SecurityHoldEntity>> =
        services.dao.observeSecurityHoldHistory(50)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val dataUsageEvents: StateFlow<List<DataUsageEventEntity>> =
        services.dao.observeDataUsageEvents(60)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    val recentAuditEvents: StateFlow<List<AuditEventEntity>> =
        auditLimitFlow.flatMapLatest { limit ->
            services.auditLogManager.observeRecentEvents(limit)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val recentCommunicationLogs: StateFlow<List<CommunicationAuditEntity>> =
        services.communicationAuditManager.observeRecentLogs(100)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val companyContacts: StateFlow<List<CompanyContactEntity>> =
        services.communicationAuditManager.observeActiveContacts()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val allCompanyContacts: StateFlow<List<CompanyContactEntity>> =
        services.communicationAuditManager.observeAllContacts()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val itRegisteredSims: StateFlow<List<ItSimRegistrationEntity>> =
        services.communicationAuditManager.observeItRegisteredSims()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val simReplacementHistory: StateFlow<List<SimReplacementRecordEntity>> =
        services.communicationAuditManager.observeSimReplacementHistory()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val appCacheClearEvents: StateFlow<List<AppCacheClearEventEntity>> =
        services.dao.observeRecentAppCacheClearEvents(100)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val totalAuditCount: StateFlow<Int> =
        services.auditLogManager.observeTotalEventCount()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val unsyncedAuditCount: StateFlow<Int> =
        services.auditLogManager.observeUnsyncedCount()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val latestDataSnapshot: StateFlow<DataUsageSnapshotEntity?> =
        services.dao.observeLatestDataUsageSnapshot()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val recentSimSnapshots: StateFlow<List<SimStateSnapshotEntity>> =
        services.dao.observeRecentSimSnapshots(40)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val syncQueueState: StateFlow<OfflineSyncEngine.SyncQueueState> =
        services.offlineSyncEngine.syncState

    val deviceBaseline: StateFlow<DeviceBaselineEntity?> =
        services.dao.observeDeviceBaseline()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        services.offlineSyncEngine.startMonitoring()
        services.simRealtimeMonitor.onSlotsUpdatedCallback = { updatedSlots ->
            _transient.update { it.copy(liveSimSlots = updatedSlots) }
        }
        services.simRealtimeMonitor.startMonitoring()
        refreshAllDeviceTelemetry(force = true)
    }

    override fun onCleared() {
        services.simRealtimeMonitor.onSlotsUpdatedCallback = null
        services.simRealtimeMonitor.stopMonitoring()
        services.offlineSyncEngine.stopMonitoring()
        services.mediaManager.stopAudioOperations()
        clearGeneratedPdfPreviewFromMemory()
        super.onCleared()
    }

    fun markApprovedExternalLaunchWindow(durationMs: Long = 30_000L) {
        isApprovedExternalSessionActive = true
        approvedExternalWindowUntilElapsedMs = SystemClock.elapsedRealtime() + durationMs
    }

    fun onKioskActivityResumed(activity: Activity) {
        isApprovedExternalSessionActive = false
        val cfg = policyConfig.value
        val crashPaused = services.crashRecoveryManager.isCrashLoopDetected()
        if (!crashPaused) {
            services.policyManager.engageLockTaskIfPermitted(activity, cfg)
        }
        val recoveryReady = services.adminAuthManager.isRecoveryMechanismAvailable()
        _transient.update {
            it.copy(
                isLockTaskActive = services.policyManager.isLockTaskCurrentlyActive(),
                posReadiness = services.policyManager.evaluatePosLockdownReadiness(cfg, recoveryReady),
                lockTaskPrecheck = services.policyManager.validateLockTaskPrerequisites(
                    cfg,
                    services.adminAuthManager,
                    services.crashRecoveryManager
                ),
                osLockTaskStateLabel = services.policyManager.getLockTaskStateLabel(),
                crashDiagnostics = services.crashRecoveryManager.getDiagnosticsSnapshot()
            )
        }
        services.communicationAuditManager.cancelUnstartedDialTrackersOnReturn()
        viewModelScope.launch {
            val completed = services.appCacheMaintenanceManager.completePendingCacheClearIfAny()
            if (completed != null) {
                postMessage(
                    completed.summary,
                    isError = completed.verificationStatus == AppCacheMaintenanceManager.STATUS_FAILED
                )
            }
        }
        refreshAllDeviceTelemetry(force = false)
    }

    fun enforcePosForegroundIfEscaped(taskId: Int) {
        val cfg = policyConfig.value
        val ui = _transient.value
        val hasActiveHold = activeSecurityHold.value != null
        val shouldKeepKioskForeground =
            (hasActiveHold || cfg.posLayer1DefaultHomeEnabled || cfg.posLayer3LockTaskEnabled) &&
                !cfg.isMaintenanceMode &&
                !cfg.isDeviceRetired
        if (!ui.isAdminEnrolled || !shouldKeepKioskForeground) {
            return
        }
        if (!hasActiveHold && (ui.isAdminAuthenticated || isApprovedExternalSessionActive)) return
        if (!hasActiveHold && SystemClock.elapsedRealtime() < approvedExternalWindowUntilElapsedMs) return
        if (services.crashRecoveryManager.isCrashLoopDetected()) return

        services.policyManager.bringKioskTaskToFront(taskId)
    }

    fun refreshAllDeviceTelemetry(force: Boolean = true) {
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!force && lastFullRefreshElapsedMs > 0L && (nowElapsed - lastFullRefreshElapsedMs) < 12_000L) {
            return
        }
        lastFullRefreshElapsedMs = nowElapsed

        viewModelScope.launch {
            refreshMutex.withLock {
                withContext(Dispatchers.IO) {
                    val currentPolicy = services.dao.getPolicyConfigOnce() ?: PolicyConfigEntity().also {
                        services.dao.savePolicyConfig(it)
                    }
                    val activeHome = currentPolicy.posLayer1DefaultHomeEnabled &&
                        !currentPolicy.isMaintenanceMode &&
                        !currentPolicy.isDeviceRetired
                    services.policyManager.enableHomeLauncherAlias(activeHome)
                    services.offlineSyncEngine.refreshConnectivityAndAudit()

                    val telemetry = services.deviceStatusManager.captureTelemetry()
                    val recon = services.deviceBaselineAndClockManager.performControlledStartupReconciliation(
                        deviceId = currentPolicy.deviceId,
                        isBootEvent = services.simStatusManager.hasPendingBootAfterShutdown()
                    )
                    val slots = recon.slots
                    val primarySim = slots.firstOrNull { it.isSimPresent } ?: slots.firstOrNull()
                    val dataEval = services.dataUsageManager.sampleAndEvaluateUsage(
                        config = currentPolicy,
                        activeSimSlot = primarySim?.slotLabel ?: "SIM SLOT 1",
                        carrierName = primarySim?.carrierName ?: "Unavailable",
                        isHotspotActive = telemetry.isHotspotLikelyActive
                    )
                    val uiNow = _transient.value
                    val customStart = if (uiNow.selectedUsagePeriod == AppDataUsageManager.PeriodFilter.CUSTOM_RANGE) {
                        System.currentTimeMillis() - (uiNow.customRangeDays * 24L * 60L * 60L * 1000L)
                    } else {
                        null
                    }
                    val appReport = services.appDataUsageManager.queryAppUsageReport(
                        config = currentPolicy,
                        periodFilter = uiNow.selectedUsagePeriod,
                        customStartMs = customStart,
                        customEndMs = System.currentTimeMillis(),
                        requestedSimScope = uiNow.selectedSimScope,
                        isHotspotCurrentlyActive = telemetry.isHotspotLikelyActive,
                        recordSummaryEvent = false
                    )

                    val apps = services.policyManager.getInstalledLauncherApps(currentPolicy.approvedPackagesCsv)
                    val chain = services.auditLogManager.verifyChainIntegrity()
                    val storage = services.auditLogManager.checkStorageHealth()
                    val docs = services.mediaManager.listCapturedDocuments()
                    val recoveryReady = services.adminAuthManager.isRecoveryMechanismAvailable()
                    val readiness = services.policyManager.evaluatePosLockdownReadiness(currentPolicy, recoveryReady)
                    val precheck = services.policyManager.validateLockTaskPrerequisites(
                        currentPolicy,
                        services.adminAuthManager,
                        services.crashRecoveryManager
                    )
                    val lockLabel = services.policyManager.getLockTaskStateLabel()
                    val crashDiag = services.crashRecoveryManager.getDiagnosticsSnapshot()
                    val enrolled = services.adminAuthManager.isAdminEnrolled()
                    val mode = services.policyManager.getEnrollmentMode()
                    val lockActive = services.policyManager.isLockTaskCurrentlyActive()

                    _transient.update {
                        it.copy(
                            isAdminEnrolled = enrolled,
                            enrollmentMode = mode,
                            isLockTaskActive = lockActive,
                            posReadiness = readiness,
                            lockTaskPrecheck = precheck,
                            osLockTaskStateLabel = lockLabel,
                            crashDiagnostics = crashDiag,
                            liveTelemetry = telemetry,
                            liveSimSlots = slots,
                            dataEvaluation = dataEval,
                            appUsageReport = appReport,
                            installedApps = apps,
                            chainVerification = chain,
                            storageHealth = storage,
                            capturedDocuments = docs
                        )
                    }
                }
            }
        }
    }

    /**
     * Phase 4: Updates per-application data usage attribution filters (`Today`, `Last 7 Days`,
     * `Current Month`, `Custom Range`, and `SIM Scope`) on `Dispatchers.IO`.
     */
    fun refreshAppUsageAttribution(
        periodFilter: AppDataUsageManager.PeriodFilter = _transient.value.selectedUsagePeriod,
        customDays: Int = _transient.value.customRangeDays,
        simScope: String = _transient.value.selectedSimScope,
        recordSummaryEvent: Boolean = false
    ) {
        val safeDays = customDays.coerceIn(1, 365)
        _transient.update {
            it.copy(
                isLoadingAppUsage = true,
                selectedUsagePeriod = periodFilter,
                customRangeDays = safeDays,
                selectedSimScope = simScope
            )
        }
        viewModelScope.launch {
            val cfg = policyConfig.value
            val nowMs = System.currentTimeMillis()
            val startMs = if (periodFilter == AppDataUsageManager.PeriodFilter.CUSTOM_RANGE) {
                nowMs - (safeDays * 24L * 60L * 60L * 1000L)
            } else {
                null
            }
            val hotspotActive = _transient.value.liveTelemetry?.isHotspotLikelyActive == true
            val report = services.appDataUsageManager.queryAppUsageReport(
                config = cfg,
                periodFilter = periodFilter,
                customStartMs = startMs,
                customEndMs = nowMs,
                requestedSimScope = simScope,
                isHotspotCurrentlyActive = hotspotActive,
                recordSummaryEvent = recordSummaryEvent
            )
            _transient.update {
                it.copy(
                    isLoadingAppUsage = false,
                    appUsageReport = report
                )
            }
        }
    }

    // -------------------- PAGINATION HELPERS (PHASE 1) --------------------

    fun loadMoreAuditEvents() {
        val nextLimit = (auditLimitFlow.value + 100).coerceAtMost(2_500)
        auditLimitFlow.value = nextLimit
        _transient.update { it.copy(auditPageLimit = nextLimit) }
    }

    fun loadMoreSecurityAlerts() {
        val nextLimit = (alertsLimitFlow.value + 60).coerceAtMost(1_500)
        alertsLimitFlow.value = nextLimit
        _transient.update { it.copy(alertsPageLimit = nextLimit) }
    }

    fun loadMoreSimEvents() {
        val nextLimit = (simEventsLimitFlow.value + 60).coerceAtMost(1_500)
        simEventsLimitFlow.value = nextLimit
        _transient.update { it.copy(simEventsPageLimit = nextLimit) }
    }

    fun markSimIncidentReviewed(event: SimEventHistoryEntity, notes: String) {
        if (!_transient.value.isAdminAuthenticated) return
        val actor = _transient.value.activeAdminIdentity
        val cfg = policyConfig.value
        val cleanNotes = notes.trim().ifBlank { "Reviewed and acknowledged by IT Administrator." }
        viewModelScope.launch {
            val nowMs = System.currentTimeMillis()
            services.dao.markSimEventReviewed(
                eventId = event.id,
                adminIdentity = actor,
                reviewedAtMs = nowMs,
                notes = cleanNotes
            )
            services.auditLogManager.logEvent(
                deviceId = cfg.deviceId,
                eventType = "SIM_EVENT_REVIEWED",
                summary = "IT Admin ($actor) reviewed SIM incident [${event.eventType}] on ${event.slotLabel}: $cleanNotes",
                eventSource = "ADMIN_CONSOLE",
                simSlot = event.slotLabel,
                relatedService = "SimIncidentReview",
                adminIdentity = actor,
                eventResult = "SUCCESS"
            )
            postMessage("SIM incident marked reviewed by $actor.", isError = false)
        }
    }

    // -------------------- PHASE 5: SECURITY HOLD REVIEW & RELEASE --------------------

    fun reviewAndReleaseSecurityHold(
        adminIdentityInput: String,
        passphraseOrRecoveryKey: String,
        newPassphraseIfRecovery: String,
        useRecoveryKey: Boolean,
        acknowledgedIncident: Boolean,
        keepRestrictedMode: Boolean,
        releaseCommentsInput: String
    ) {
        viewModelScope.launch {
            val res = services.securityHoldManager.reviewAndReleaseHold(
                adminIdentityInput = adminIdentityInput,
                passphraseOrRecoveryKey = passphraseOrRecoveryKey,
                newPassphraseIfRecovery = newPassphraseIfRecovery,
                useRecoveryKey = useRecoveryKey,
                acknowledgedIncident = acknowledgedIncident,
                keepRestrictedMode = keepRestrictedMode,
                releaseCommentsInput = releaseCommentsInput
            )
            if (res.success) {
                _transient.update {
                    it.copy(
                        oneTimeEnrollmentRecoveryKey = res.rotatedRecoveryKey ?: it.oneTimeEnrollmentRecoveryKey,
                        statusBannerMessage = res.message,
                        isErrorBanner = false
                    )
                }
                refreshAllDeviceTelemetry(force = true)
            } else {
                postMessage(res.message, isError = true)
            }
        }
    }

    fun updateSecurityHoldPolicy(
        holdOnSimRemoval: Boolean,
        holdOnSimReplacement: Boolean,
        holdOnDataThreshold: Boolean,
        holdOnUnapprovedApp: Boolean,
        holdOnOtherSecurityEvents: Boolean,
        itSupportLabel: String
    ) {
        if (!_transient.value.isAdminAuthenticated) return
        val current = policyConfig.value
        val updated = current.copy(
            holdOnSimRemoval = holdOnSimRemoval,
            holdOnSimReplacement = holdOnSimReplacement,
            holdOnDataThreshold = holdOnDataThreshold,
            holdOnUnapprovedApp = holdOnUnapprovedApp,
            holdOnOtherSecurityEvents = holdOnOtherSecurityEvents,
            itSupportContactLabel = itSupportLabel.trim().ifBlank { current.itSupportContactLabel }
        )
        updatePolicyConfiguration(
            updated = updated,
            changeDescription = "Updated Security Hold Triggers: SimRemoval=$holdOnSimRemoval, SimReplacement=$holdOnSimReplacement, DataThreshold=$holdOnDataThreshold, UnapprovedApp=$holdOnUnapprovedApp, Other=$holdOnOtherSecurityEvents",
            explicitEventType = AuditLogManager.EventTypes.SECURITY_HOLD_POLICY_UPDATED
        )
    }

    // -------------------- STEP 1: FIRST-TIME IT ENROLLMENT --------------------

    fun completeInitialEnrollment(
        deviceIdInput: String,
        organizationInput: String,
        thresholdDecimalGbInput: String,
        passphraseInput: String,
        confirmPassphraseInput: String
    ) {
        val cleanDeviceId = deviceIdInput.trim().uppercase()
        val cleanOrg = organizationInput.trim()
        if (cleanDeviceId.length < 3) {
            postMessage("Enter a Device ID (3+ chars, e.g., TPS1248).", isError = true)
            return
        }
        if (cleanOrg.isBlank()) {
            postMessage("Enter your Company Name.", isError = true)
            return
        }
        if (passphraseInput != confirmPassphraseInput) {
            postMessage("Passphrase and confirmation do not match.", isError = true)
            return
        }
        val gbDouble = thresholdDecimalGbInput.toDoubleOrNull()
        if (gbDouble == null || gbDouble < 0.1 || gbDouble > 500.0) {
            postMessage("Enter a monthly mobile data cap between 0.1 and 500 GB.", isError = true)
            return
        }
        val thresholdBytes = (gbDouble * DataUsageManager.ONE_DECIMAL_GB).toLong()

        val result = services.adminAuthManager.enrollInitialAdmin(passphraseInput)
        if (!result.success) {
            postMessage(result.errorMessage ?: "Enrollment failed.", isError = true)
            return
        }

        viewModelScope.launch {
            val nowMs = System.currentTimeMillis()
            val newConfig = PolicyConfigEntity(
                id = 1,
                deviceId = cleanDeviceId,
                organizationName = cleanOrg,
                monthlyDataThresholdBytes = thresholdBytes,
                useDarkTheme = true,
                themeMode = PolicyConfigEntity.THEME_DARK,
                isKioskLockActive = true,
                posLayer1DefaultHomeEnabled = true,
                posLayer2AdminGuardEnabled = true,
                posLayer3LockTaskEnabled = false,
                kioskOperatingState = PolicyConfigEntity.STATE_NORMAL_KIOSK,
                lastPolicyAppliedAtMs = nowMs,
                lastKnownGoodLayersCsv = "1,1,0",
                isMaintenanceMode = false,
                isDeviceRetired = false,
                updatedAtMs = nowMs
            )
            services.dao.savePolicyConfig(newConfig)
            val dpcNote = services.policyManager.applyEnterprisePolicies(newConfig)

            services.auditLogManager.logEvent(
                deviceId = cleanDeviceId,
                eventType = "DEVICE_ENROLLED",
                summary = "Completed IT Setup for '$cleanOrg'. POS Shield Defaults: L1 Home=ON, L2 Guard=ON, L3 LockTask=OFF, Theme=DARK, Cap=${DataUsageManager.formatDecimalBytes(thresholdBytes)}. $dpcNote",
                eventSource = "IT_ENROLLMENT_WIZARD",
                relatedService = "Enrollment",
                adminIdentity = "IT_ADMIN",
                eventResult = "SUCCESS"
            )
            services.deviceBaselineAndClockManager.ensureBaselineEstablished(cleanDeviceId)

            _transient.update {
                it.copy(
                    isAdminEnrolled = true,
                    oneTimeEnrollmentRecoveryKey = result.generatedRecoveryKey
                )
            }
            refreshAllDeviceTelemetry(force = true)
        }
    }

    fun acknowledgeRecoveryKeySaved() {
        _transient.update { it.copy(oneTimeEnrollmentRecoveryKey = null) }
    }

    // -------------------- STEP 2: EMPLOYEE PRIVACY & TERMS NOTICE --------------------

    fun acceptTermsAndPrivacyNotice() {
        viewModelScope.launch {
            val cfg = policyConfig.value
            val nowMs = System.currentTimeMillis()
            val offsetMin = TimeZone.getDefault().getOffset(nowMs) / 60_000
            val ack = TermsAcknowledgementEntity(
                noticeVersion = cfg.requiredNoticeVersion,
                deviceId = cfg.deviceId,
                acknowledgedAtMs = nowMs,
                utcOffsetMinutes = offsetMin,
                acknowledgedStatement = "User acknowledged Company Device-Use & Privacy Notice v${cfg.requiredNoticeVersion} prior to kiosk access."
            )
            // Persist synchronously to SharedPreferences first so instant restarts never flash terms
            services.setCachedAcceptedTerms(cfg.requiredNoticeVersion, nowMs)
            _transient.update { it.copy(cachedTermsAcceptedVersion = cfg.requiredNoticeVersion) }

            services.dao.insertTermsAcknowledgement(ack)
            services.auditLogManager.logEvent(
                deviceId = cfg.deviceId,
                eventType = "TERMS_NOTICE_ACKNOWLEDGED",
                summary = "Employee acknowledged Company Device-Use & Privacy Notice (v${cfg.requiredNoticeVersion}).",
                relatedService = "TermsAndPrivacyScreen",
                adminIdentity = "EMPLOYEE_USER"
            )
            postMessage("Notice v${cfg.requiredNoticeVersion} acknowledged.", isError = false)
        }
    }

    // -------------------- NAVIGATION & MEMORY MANAGEMENT --------------------

    fun navigateTo(screen: ActiveScreen) {
        if ((screen == ActiveScreen.ADMIN_CONSOLE || screen == ActiveScreen.PDF_REPORT_PREVIEW) &&
            !_transient.value.isAdminAuthenticated
        ) {
            _transient.update { it.copy(showAdminLoginModal = true) }
            return
        }
        if (_transient.value.currentScreen == ActiveScreen.PDF_REPORT_PREVIEW &&
            screen != ActiveScreen.PDF_REPORT_PREVIEW
        ) {
            clearGeneratedPdfPreviewFromMemory()
        }
        _transient.update { it.copy(currentScreen = screen) }
    }

    fun clearGeneratedPdfPreviewFromMemory() {
        _transient.update { state ->
            state.copy(generatedReport = null)
        }
    }

    fun requestOpenAdminLogin() {
        if (_transient.value.isAdminAuthenticated) {
            _transient.update { it.copy(currentScreen = ActiveScreen.ADMIN_CONSOLE) }
        } else {
            _transient.update { it.copy(showAdminLoginModal = true) }
        }
    }

    fun dismissAdminLoginModal() {
        _transient.update { it.copy(showAdminLoginModal = false) }
    }

    fun clearBanner() {
        _transient.update { it.copy(statusBannerMessage = null) }
    }

    fun postMessage(message: String, isError: Boolean = false) {
        _transient.update {
            it.copy(statusBannerMessage = message, isErrorBanner = isError)
        }
    }

    // -------------------- SECTION 5: APPROVED APP LAUNCHING --------------------

    fun launchApprovedAppFromKiosk(
        callerActivity: Activity?,
        app: KioskPolicyManager.InstalledAppItem
    ) {
        val cfg = policyConfig.value
        isApprovedExternalSessionActive = true
        approvedExternalWindowUntilElapsedMs = SystemClock.elapsedRealtime() + 60_000L

        val result = if (callerActivity != null) {
            services.policyManager.launchApprovedPackage(app.packageName, cfg, callerActivity)
        } else {
            services.policyManager.launchApprovedPackage(app.packageName, cfg)
        }

        viewModelScope.launch {
            result.onSuccess {
                services.auditLogManager.logEvent(
                    deviceId = cfg.deviceId,
                    eventType = "APPROVED_APP_LAUNCHED",
                    summary = "Launched approved app '${app.label}' (${app.packageName}).",
                    relatedService = app.packageName,
                    isCriticalSecurityEvent = false,
                    adminIdentity = "EMPLOYEE_USER",
                    eventResult = "SUCCESS"
                )
            }.onFailure { err ->
                isApprovedExternalSessionActive = false
                val seq = services.auditLogManager.logEvent(
                    deviceId = cfg.deviceId,
                    eventType = AuditLogManager.EventTypes.APPLICATION_LAUNCH_FAILED,
                    summary = "Failed/blocked launch of '${app.label}' (${app.packageName}): ${err.message}",
                    relatedService = app.packageName,
                    isCriticalSecurityEvent = true,
                    adminIdentity = "EMPLOYEE_USER",
                    eventResult = "FAILED"
                )
                if (!app.isApprovedByIt) {
                    services.securityHoldManager.evaluateAndTriggerHoldIfConfigured(
                        category = SecurityHoldManager.HoldTriggerCategory.UNAPPROVED_APP,
                        eventType = AuditLogManager.EventTypes.APPLICATION_LAUNCH_FAILED,
                        publicReasonHeadline = "An unapproved application access attempt was detected.",
                        internalDetails = "Attempted launch of unapproved package ${app.packageName}: ${err.message}",
                        sourceAuditSequence = seq
                    )
                }
                postMessage(err.message ?: "Application could not be launched.", isError = true)
            }
        }
    }

    /**
     * Initiates timestamped cache optimization for an IT-approved app (triggered via either the
     * visible 'Clear Cache' button or press-and-hold shortcut). Opens Android System App Info
     * (`ACTION_APPLICATION_DETAILS_SETTINGS`) while recording pre-clear cache bytes (when Usage
     * Access is granted) and completes/timestamps the record automatically on `ON_RESUME`.
     */
    fun openApprovedAppInfoFromKiosk(
        callerActivity: Activity?,
        app: KioskPolicyManager.InstalledAppItem
    ) {
        clearApprovedAppCache(callerActivity = callerActivity, app = app, actorIdentity = "EMPLOYEE_USER")
    }

    fun clearApprovedAppCache(
        callerActivity: Activity?,
        app: KioskPolicyManager.InstalledAppItem,
        actorIdentity: String = if (_transient.value.isAdminAuthenticated) _transient.value.activeAdminIdentity else "EMPLOYEE_USER"
    ) {
        isApprovedExternalSessionActive = true
        approvedExternalWindowUntilElapsedMs = SystemClock.elapsedRealtime() + 60_000L

        viewModelScope.launch {
            val cfg = services.dao.getPolicyConfigOnce() ?: policyConfig.value
            val initResult = services.appCacheMaintenanceManager.beginApprovedAppCacheClear(
                packageName = app.packageName,
                appDisplayName = app.label,
                config = cfg,
                actorIdentity = actorIdentity,
                callerActivity = callerActivity
            )
            if (initResult.success) {
                services.auditLogManager.logEvent(
                    deviceId = cfg.deviceId,
                    eventType = AuditLogManager.EventTypes.APPROVED_APP_INFO_OPENED,
                    summary = "Opened Android App Info for approved app '${app.label}' (${app.packageName}) for timestamped cache optimization.",
                    relatedService = app.packageName,
                    requiresItReview = false,
                    isCriticalSecurityEvent = false,
                    eventCategory = AuditLogManager.Categories.OPERATIONAL,
                    adminIdentity = actorIdentity,
                    eventResult = "SUCCESS"
                )
                postMessage(initResult.message, isError = false)
            } else {
                isApprovedExternalSessionActive = false
                postMessage(initResult.message, isError = true)
            }
        }
    }

    fun clearShieldKioskOwnCache() {
        val actor = if (_transient.value.isAdminAuthenticated) _transient.value.activeAdminIdentity else "EMPLOYEE_USER"
        viewModelScope.launch {
            val cfg = services.dao.getPolicyConfigOnce() ?: policyConfig.value
            val result = services.appCacheMaintenanceManager.clearShieldKioskOwnCache(
                deviceId = cfg.deviceId,
                actorIdentity = actor
            )
            postMessage(result.summary, isError = false)
        }
    }

    fun openSystemStorageCacheOptimization(
        callerActivity: Activity?,
        onLaunchForResult: ((Intent) -> Unit)? = null
    ) {
        val actor = if (_transient.value.isAdminAuthenticated) _transient.value.activeAdminIdentity else "EMPLOYEE_USER"
        isApprovedExternalSessionActive = true
        approvedExternalWindowUntilElapsedMs = SystemClock.elapsedRealtime() + 60_000L
        viewModelScope.launch {
            val cfg = services.dao.getPolicyConfigOnce() ?: policyConfig.value
            val result = services.appCacheMaintenanceManager.beginSystemStorageCacheOptimization(
                config = cfg,
                actorIdentity = actor,
                callerActivity = callerActivity,
                onLaunchForResult = onLaunchForResult
            )
            if (!result.success) {
                isApprovedExternalSessionActive = false
            }
            postMessage(result.message, isError = !result.success)
        }
    }

    fun onSystemStorageCacheResult(resultCode: Int) {
        viewModelScope.launch {
            val completed = services.appCacheMaintenanceManager
                .completePendingSystemStorageCacheWithResult(resultCode)
            if (completed != null) {
                postMessage(
                    completed.summary,
                    isError = completed.verificationStatus == AppCacheMaintenanceManager.STATUS_FAILED
                )
            }
        }
    }

    // -------------------- SECTION 8: MANAGED COMMUNICATIONS HUB & CONTACTS --------------------

    fun openCommunicationsHub(initialTab: Int = 0, destination: String = "", contactName: String = "") {
        _transient.update {
            it.copy(
                currentScreen = ActiveScreen.COMMUNICATIONS_HUB,
                commHubInitialTab = initialTab,
                prefilledCommDestination = destination,
                prefilledCommContactName = contactName
            )
        }
    }

    fun executeControlledCall(
        rawDestination: String,
        contactName: String = "",
        onIntentReady: (Intent) -> Unit
    ) {
        val cfg = policyConfig.value
        val primarySim = _transient.value.liveSimSlots.firstOrNull { it.isSimPresent }
            ?: _transient.value.liveSimSlots.firstOrNull()
        // Ensure bidirectional telephony audio is enabled and microphone unmuted!
        services.callAudioRouteManager.prepareForOutboundCall()
        viewModelScope.launch {
            val outcome = services.communicationAuditManager.executeOutboundCall(
                rawDestination = rawDestination,
                config = cfg,
                simSlotLabel = primarySim?.slotLabel ?: "SIM SLOT 1",
                associatedLineLabel = primarySim?.phoneNumberLabel ?: SimStatusManager.PHONE_UNAVAILABLE_TEXT,
                carrierName = primarySim?.carrierName ?: "Unavailable",
                contactName = contactName
            )
            if (outcome.allowedToLaunch) {
                markApprovedExternalLaunchWindow(60_000L)
                postMessage(outcome.userMessage, isError = false)
                outcome.launchIntent?.let { onIntentReady(it) }
            } else {
                services.callAudioRouteManager.resetAudioModeToNormal()
                postMessage(outcome.userMessage, isError = true)
            }
        }
    }

    fun executeControlledSms(
        rawDestination: String,
        messageBody: String,
        contactName: String = "",
        onIntentReady: ((Intent) -> Unit)? = null
    ) {
        val cfg = policyConfig.value
        val primarySim = _transient.value.liveSimSlots.firstOrNull { it.isSimPresent }
            ?: _transient.value.liveSimSlots.firstOrNull()
        viewModelScope.launch {
            val outcome = services.communicationAuditManager.executeOutboundSms(
                rawDestination = rawDestination,
                messageBody = messageBody,
                config = cfg,
                simSlotLabel = primarySim?.slotLabel ?: "SIM SLOT 1",
                associatedLineLabel = primarySim?.phoneNumberLabel ?: SimStatusManager.PHONE_UNAVAILABLE_TEXT,
                carrierName = primarySim?.carrierName ?: "Unavailable",
                contactName = contactName
            )
            if (outcome.allowedToLaunch) {
                if (outcome.launchIntent != null && onIntentReady != null) {
                    markApprovedExternalLaunchWindow(60_000L)
                    onIntentReady(outcome.launchIntent)
                }
                postMessage(outcome.userMessage, isError = false)
            } else {
                postMessage(outcome.userMessage, isError = true)
            }
        }
    }

    // Contact Management Methods for IT Admin
    fun addCompanyContact(
        displayName: String,
        primaryNumber: String,
        secondaryNumber: String,
        category: String,
        department: String,
        notes: String
    ) {
        if (!_transient.value.isAdminAuthenticated) return
        val admin = _transient.value.activeAdminIdentity
        val devId = policyConfig.value.deviceId
        viewModelScope.launch {
            val res = services.communicationAuditManager.addCompanyContact(
                displayName = displayName,
                primaryNumber = primaryNumber,
                secondaryNumber = secondaryNumber,
                category = category,
                departmentOrRole = department,
                notes = notes,
                adminIdentity = admin,
                deviceId = devId
            )
            if (res.isSuccess) {
                postMessage("Contact '$displayName' added to directory.", isError = false)
            } else {
                postMessage(res.exceptionOrNull()?.message ?: "Could not add contact.", isError = true)
            }
        }
    }

    fun updateCompanyContact(contact: CompanyContactEntity) {
        if (!_transient.value.isAdminAuthenticated) return
        val admin = _transient.value.activeAdminIdentity
        val devId = policyConfig.value.deviceId
        viewModelScope.launch {
            val res = services.communicationAuditManager.updateCompanyContact(contact, admin, devId)
            if (res.isSuccess) {
                postMessage("Contact '${contact.displayName}' updated.", isError = false)
            } else {
                postMessage(res.exceptionOrNull()?.message ?: "Could not update contact.", isError = true)
            }
        }
    }

    fun toggleContactActive(contactId: Long, isActive: Boolean) {
        if (!_transient.value.isAdminAuthenticated) return
        val admin = _transient.value.activeAdminIdentity
        val devId = policyConfig.value.deviceId
        viewModelScope.launch {
            val res = services.communicationAuditManager.setContactActiveStatus(contactId, isActive, admin, devId)
            if (res.isSuccess) {
                postMessage("Contact status updated.", isError = false)
            } else {
                postMessage("Could not update contact status.", isError = true)
            }
        }
    }

    fun deleteCompanyContact(contactId: Long) {
        if (!_transient.value.isAdminAuthenticated) return
        val admin = _transient.value.activeAdminIdentity
        val devId = policyConfig.value.deviceId
        viewModelScope.launch {
            val res = services.communicationAuditManager.deleteContactHard(contactId, admin, devId)
            if (res.isSuccess) {
                postMessage("Contact deleted from directory.", isError = false)
            } else {
                postMessage("Could not delete contact.", isError = true)
            }
        }
    }

    fun registerItCompanySim(
        slotIndex: Int,
        slotLabel: String,
        number: String,
        notes: String,
        iccid: String = "",
        carrier: String = "",
        status: String = "ACTIVE",
        reason: String = "",
        oldSimStatus: String = ""
    ) {
        if (!_transient.value.isAdminAuthenticated) return
        val admin = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            val devId = (services.dao.getPolicyConfigOnce() ?: policyConfig.value).deviceId
            val res = services.communicationAuditManager.registerItCompanySimNumber(
                slotIndex = slotIndex,
                slotLabel = slotLabel,
                registeredNumber = number,
                adminIdentity = admin,
                notes = notes,
                deviceId = devId,
                iccid = iccid,
                carrier = carrier,
                status = status,
                replacementReason = reason,
                oldSimStatus = oldSimStatus
            )
            if (res.isSuccess) {
                postMessage("Official company SIM recorded for $slotLabel.", isError = false)
            } else {
                postMessage(res.exceptionOrNull()?.message ?: "Could not register SIM number.", isError = true)
            }
        }
    }

    fun updateDeviceIdentifiers(serial: String, assetTag: String) {
        if (!_transient.value.isAdminAuthenticated) return
        val admin = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            val current = services.dao.getPolicyConfigOnce() ?: policyConfig.value
            val updated = current.copy(
                manualDeviceSerial = serial.trim(),
                manualAssetTag = assetTag.trim(),
                updatedAtMs = System.currentTimeMillis()
            )
            services.dao.savePolicyConfig(updated)
            services.auditLogManager.logEvent(
                deviceId = current.deviceId,
                eventType = "DEVICE_IDENTIFIERS_UPDATED",
                summary = "IT updated manual device identity: Serial=[${serial.trim()}], AssetTag=[${assetTag.trim()}] by $admin.",
                eventSource = "ADMIN_CONSOLE",
                adminIdentity = admin,
                eventResult = "SUCCESS"
            )
            postMessage("Device serial & asset tag updated.", isError = false)
        }
    }

    fun setAllowManualDestinationNumbers(allowed: Boolean) {
        if (!_transient.value.isAdminAuthenticated) return
        val admin = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            val current = services.dao.getPolicyConfigOnce() ?: policyConfig.value
            val updated = current.copy(
                allowManualDestinationNumbers = allowed,
                updatedAtMs = System.currentTimeMillis()
            )
            services.dao.savePolicyConfig(updated)
            services.auditLogManager.logEvent(
                deviceId = current.deviceId,
                eventType = "POLICY_MODIFIED",
                summary = "IT updated allowManualDestinationNumbers=$allowed by $admin.",
                eventSource = "ADMIN_CONSOLE",
                adminIdentity = admin,
                eventResult = "SUCCESS"
            )
            postMessage(
                if (allowed) "Manual dialling/messaging enabled (unverified destinations audited)." else "Manual dialling disabled (only company directory permitted).",
                isError = false
            )
        }
    }

    fun generateDeviceAndSimAuditReport(onComplete: (PdfReportGenerator.GeneratedPdfReport) -> Unit = {}) {
        if (!_transient.value.isAdminAuthenticated) return
        val admin = _transient.value.activeAdminIdentity
        val cfg = policyConfig.value
        val slots = _transient.value.liveSimSlots
        val registeredSims = itRegisteredSims.value
        val replacements = simReplacementHistory.value
        val events = simEventHistory.value
        val alertsList = activeAlerts.value

        viewModelScope.launch {
            postMessage("Generating Device & SIM Audit Report...", isError = false)
            val csvReport = runCatching {
                services.csvReportGenerator.generateDeviceAndSimReportCsv(
                    config = cfg,
                    adminIdentity = admin,
                    liveSimSlots = slots,
                    itRegisteredSims = registeredSims,
                    simReplacements = replacements,
                    simEvents = events,
                    alerts = alertsList
                )
            }.getOrNull()

            val pdfReport = services.pdfReportGenerator.generateDeviceAndSimAuditReportPdf(
                config = cfg,
                adminIdentity = admin,
                liveSimSlots = slots,
                itRegisteredSims = registeredSims,
                simReplacements = replacements,
                simEvents = events,
                alerts = alertsList,
                companionCsv = csvReport
            )

            services.auditLogManager.logEvent(
                deviceId = cfg.deviceId,
                eventType = "DEVICE_SIM_AUDIT_REPORT_GENERATED",
                summary = "IT generated Device & SIM Audit Report (${pdfReport.pageCount} pages, SHA: ${pdfReport.pdfSha256Digest.take(12)}) by $admin.",
                eventSource = "ADMIN_CONSOLE",
                adminIdentity = admin,
                eventResult = "SUCCESS"
            )

            _transient.update {
                it.copy(
                    generatedReport = pdfReport,
                    generatedCsvReport = csvReport,
                    currentScreen = ActiveScreen.PDF_REPORT_PREVIEW
                )
            }
            onComplete(pdfReport)
        }
    }

    fun getCallAudioRouteManager(): com.example.telephony.CallAudioRouteManager = services.callAudioRouteManager

    fun recordCommunicationAuditTabOpened() {
        if (!_transient.value.isAdminAuthenticated) return
        val cfg = policyConfig.value
        val actor = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            services.auditLogManager.logEvent(
                deviceId = cfg.deviceId,
                eventType = AuditLogManager.EventTypes.COMMUNICATION_AUDIT_ACCESSED,
                summary = "Authorized administrator ($actor) accessed the Outbound Call/SMS Communication Audit view.",
                eventSource = "ADMIN_CONSOLE",
                relatedService = "CommunicationAudit",
                adminIdentity = actor,
                eventResult = "SUCCESS"
            )
        }
    }

    fun recordFunctionActionOrBlocked(
        functionName: String,
        isPermitted: Boolean,
        opensExternalActivity: Boolean = false,
        onPermittedExecute: () -> Unit
    ) {
        val cfg = policyConfig.value
        val allowed = isPermitted && !cfg.isRestrictedState && !cfg.isDeviceRetired
        viewModelScope.launch {
            if (allowed) {
                if (opensExternalActivity) {
                    markApprovedExternalLaunchWindow(30_000L)
                }
                services.auditLogManager.logEvent(
                    deviceId = cfg.deviceId,
                    eventType = "AUTHORIZED_FUNCTION_USED",
                    summary = "Used authorized feature: $functionName.",
                    relatedService = functionName,
                    isCriticalSecurityEvent = false,
                    adminIdentity = "EMPLOYEE_USER",
                    eventResult = "SUCCESS"
                )
                onPermittedExecute()
            } else {
                val reason = when {
                    cfg.isDeviceRetired -> "Device is retired."
                    cfg.isRestrictedState -> "Device is in IT Restricted State."
                    else -> "Disabled by IT policy."
                }
                val seq = services.auditLogManager.logEvent(
                    deviceId = cfg.deviceId,
                    eventType = "POLICY_BLOCKED_ATTEMPT",
                    summary = "Blocked employee access to '$functionName': $reason",
                    relatedService = functionName,
                    isCriticalSecurityEvent = true,
                    adminIdentity = "EMPLOYEE_USER",
                    eventResult = "BLOCKED"
                )
                services.securityHoldManager.evaluateAndTriggerHoldIfConfigured(
                    category = SecurityHoldManager.HoldTriggerCategory.OTHER_SECURITY_EVENT,
                    eventType = "POLICY_BLOCKED_ATTEMPT",
                    publicReasonHeadline = "A restricted device policy violation was detected.",
                    internalDetails = "Blocked attempt on '$functionName': $reason",
                    sourceAuditSequence = seq
                )
                postMessage("Locked by IT: $functionName", isError = true)
            }
        }
    }

    // -------------------- IT ADMIN AUTHENTICATION, PASSWORD CHANGE & RECOVERY --------------------

    fun setAdminIdentityLabel(identityLabel: String) {
        val clean = identityLabel.trim().ifBlank { "IT_ADMIN" }.take(32)
        _transient.update { it.copy(activeAdminIdentity = clean) }
    }

    fun authenticateAdmin(passphrase: String, adminIdentityInput: String = "IT_ADMIN") {
        val cfg = policyConfig.value
        val cleanActor = adminIdentityInput.trim().ifBlank { "IT_ADMIN" }.take(32)
        when (val res = services.adminAuthManager.verifyAdminPassphrase(passphrase)) {
            is AdminAuthenticationManager.AuthAttemptResult.Authenticated -> {
                viewModelScope.launch {
                    services.auditLogManager.logEvent(
                        deviceId = cfg.deviceId,
                        eventType = "ADMIN_LOGIN_SUCCESS",
                        summary = "IT Administrator ($cleanActor) authenticated into Admin Console.",
                        eventSource = "ADMIN_CONSOLE",
                        relatedService = "AdminAuth",
                        adminIdentity = cleanActor,
                        eventResult = "SUCCESS"
                    )
                }
                _transient.update {
                    it.copy(
                        isAdminAuthenticated = true,
                        activeAdminIdentity = cleanActor,
                        showAdminLoginModal = false,
                        currentScreen = ActiveScreen.ADMIN_CONSOLE,
                        statusBannerMessage = "IT Admin Console unlocked ($cleanActor).",
                        isErrorBanner = false
                    )
                }
            }

            is AdminAuthenticationManager.AuthAttemptResult.InvalidCredentials -> {
                viewModelScope.launch {
                    services.auditLogManager.logEvent(
                        deviceId = cfg.deviceId,
                        eventType = "ADMIN_LOGIN_FAILED",
                        summary = "Failed IT Admin login attempt #${res.failedAttempts}.",
                        eventSource = "ADMIN_CONSOLE",
                        relatedService = "AdminAuth",
                        requiresItReview = res.failedAttempts >= 2,
                        adminIdentity = cleanActor,
                        eventResult = "FAILED"
                    )
                }
                postMessage("Incorrect passphrase (attempt #${res.failedAttempts}).", isError = true)
            }

            is AdminAuthenticationManager.AuthAttemptResult.LockedOut -> {
                viewModelScope.launch {
                    val seq = services.auditLogManager.logEvent(
                        deviceId = cfg.deviceId,
                        eventType = "ADMIN_LOGIN_LOCKOUT",
                        summary = "Admin login locked out for ${res.remainingSeconds}s after repeated failed attempts.",
                        eventSource = "ADMIN_CONSOLE",
                        relatedService = "AdminAuth",
                        requiresItReview = true,
                        adminIdentity = cleanActor,
                        eventResult = "BLOCKED"
                    )
                    services.securityHoldManager.evaluateAndTriggerHoldIfConfigured(
                        category = SecurityHoldManager.HoldTriggerCategory.OTHER_SECURITY_EVENT,
                        eventType = "ADMIN_LOGIN_LOCKOUT",
                        publicReasonHeadline = "Repeated failed administrator sign-in attempts were detected.",
                        internalDetails = "Admin login locked out (${res.remainingSeconds}s).",
                        sourceAuditSequence = seq
                    )
                }
                postMessage("Too many failed attempts. Wait ${res.remainingSeconds}s.", isError = true)
            }
        }
    }

    fun changeAdminPassword(
        currentPassphrase: String,
        newPassphrase: String,
        confirmNewPassphrase: String
    ) {
        if (!_transient.value.isAdminAuthenticated) return
        val cfg = policyConfig.value
        val actor = _transient.value.activeAdminIdentity
        val result = services.adminAuthManager.changeAdminPassphrase(
            currentPassphrase = currentPassphrase,
            newPassphrase = newPassphrase,
            confirmNewPassphrase = confirmNewPassphrase
        )
        viewModelScope.launch {
            if (result.success) {
                services.auditLogManager.logEvent(
                    deviceId = cfg.deviceId,
                    eventType = AuditLogManager.EventTypes.ADMIN_PASSWORD_CHANGED,
                    summary = "IT Administrator ($actor) verified existing credentials and rotated the encrypted Admin Passphrase.",
                    eventSource = "ADMIN_CONSOLE",
                    relatedService = "AdminAuth",
                    adminIdentity = actor,
                    eventResult = "SUCCESS"
                )
                postMessage("Admin passphrase updated & re-encrypted in Keystore.", isError = false)
            } else {
                services.auditLogManager.logEvent(
                    deviceId = cfg.deviceId,
                    eventType = AuditLogManager.EventTypes.ADMIN_PASSWORD_CHANGED,
                    summary = "Password change rejected: ${result.errorMessage}",
                    eventSource = "ADMIN_CONSOLE",
                    relatedService = "AdminAuth",
                    requiresItReview = true,
                    adminIdentity = actor,
                    eventResult = "FAILED"
                )
                postMessage(result.errorMessage ?: "Password change failed.", isError = true)
            }
        }
    }

    fun recoverAdminAccess(recoveryKey: String, newPassphrase: String) {
        val cfg = policyConfig.value
        val result = services.adminAuthManager.resetPassphraseWithRecoveryKey(recoveryKey, newPassphrase)
        if (!result.success) {
            viewModelScope.launch {
                services.auditLogManager.logEvent(
                    deviceId = cfg.deviceId,
                    eventType = AuditLogManager.EventTypes.ADMIN_RECOVERY_REQUESTED,
                    summary = "Failed IT Recovery Key attempt: ${result.errorMessage}",
                    eventSource = "ADMIN_RECOVERY",
                    requiresItReview = true,
                    adminIdentity = "IT_RECOVERY",
                    eventResult = "FAILED"
                )
            }
            postMessage(result.errorMessage ?: "Invalid recovery key.", isError = true)
            return
        }

        viewModelScope.launch {
            val recoveredConfig = cfg.copy(
                kioskOperatingState = services.policyManager.resolveOperatingState(
                    cfg.copy(kioskOperatingState = PolicyConfigEntity.STATE_NORMAL_KIOSK)
                ),
                updatedAtMs = System.currentTimeMillis()
            )
            services.dao.savePolicyConfig(recoveredConfig)
            services.auditLogManager.logEvent(
                deviceId = cfg.deviceId,
                eventType = AuditLogManager.EventTypes.ADMIN_RECOVERY_REQUESTED,
                summary = "Entered ADMIN_RECOVERY_MODE, reset passphrase via valid Recovery Key, rotated Recovery Key, and preserved POS Shield layers (L1=${cfg.posLayer1DefaultHomeEnabled}, L2=${cfg.posLayer2AdminGuardEnabled}, L3=${cfg.posLayer3LockTaskEnabled}).",
                eventSource = "ADMIN_RECOVERY",
                requiresItReview = true,
                adminIdentity = "IT_RECOVERY",
                eventResult = "SUCCESS"
            )
            _transient.update {
                it.copy(
                    isAdminAuthenticated = true,
                    showAdminLoginModal = false,
                    oneTimeEnrollmentRecoveryKey = result.generatedRecoveryKey,
                    currentScreen = ActiveScreen.ADMIN_CONSOLE
                )
            }
            refreshAllDeviceTelemetry(force = true)
        }
    }

    fun lockAdminSessionAndReturnToKiosk() {
        val cfg = policyConfig.value
        val actor = _transient.value.activeAdminIdentity
        clearGeneratedPdfPreviewFromMemory()
        viewModelScope.launch {
            services.auditLogManager.logEvent(
                deviceId = cfg.deviceId,
                eventType = "ADMIN_SESSION_LOCKED",
                summary = "IT Admin ($actor) locked Admin Console and returned to Kiosk Dashboard.",
                eventSource = "ADMIN_CONSOLE",
                isCriticalSecurityEvent = false,
                adminIdentity = actor,
                eventResult = "SUCCESS"
            )
        }
        _transient.update {
            it.copy(
                isAdminAuthenticated = false,
                currentScreen = ActiveScreen.KIOSK_DASHBOARD,
                statusBannerMessage = "Admin locked • Kiosk security active."
            )
        }
    }

    // -------------------- SECTION 7: THEME MODE (DARK DEFAULT / LIGHT / SYSTEM) --------------------

    fun setThemeMode(themeMode: String) {
        if (!_transient.value.isAdminAuthenticated) return
        val normalized = when (themeMode) {
            PolicyConfigEntity.THEME_LIGHT -> PolicyConfigEntity.THEME_LIGHT
            PolicyConfigEntity.THEME_SYSTEM -> PolicyConfigEntity.THEME_SYSTEM
            else -> PolicyConfigEntity.THEME_DARK
        }
        val current = policyConfig.value
        val updated = current.copy(
            themeMode = normalized,
            useDarkTheme = normalized != PolicyConfigEntity.THEME_LIGHT,
            updatedAtMs = System.currentTimeMillis()
        )
        val actor = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            services.dao.savePolicyConfig(updated)
            services.auditLogManager.logEvent(
                deviceId = updated.deviceId,
                eventType = AuditLogManager.EventTypes.THEME_CHANGED,
                summary = "IT Admin ($actor) changed display theme mode to $normalized.",
                eventSource = "ADMIN_CONSOLE",
                relatedService = "Appearance",
                adminIdentity = actor,
                eventResult = "SUCCESS"
            )
            postMessage("Theme updated to $normalized.", isError = false)
        }
    }

    fun toggleDarkModeTheme(enableDark: Boolean) {
        setThemeMode(if (enableDark) PolicyConfigEntity.THEME_DARK else PolicyConfigEntity.THEME_LIGHT)
    }

    // -------------------- SECTION 4: MOBILE DATA & AIRPLANE POLICY --------------------

    fun updateMobileDataPolicy(mode: String, allowEmployeePanel: Boolean) {
        if (!_transient.value.isAdminAuthenticated) return
        val current = policyConfig.value
        val actor = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            val stamped = current.copy(
                mobileDataPolicyMode = mode,
                allowMobileDataSettings = allowEmployeePanel,
                updatedAtMs = System.currentTimeMillis()
            )
            services.dao.savePolicyConfig(stamped)
            val dpcNote = services.policyManager.applyEnterprisePolicies(stamped)
            services.auditLogManager.logEvent(
                deviceId = stamped.deviceId,
                eventType = AuditLogManager.EventTypes.MOBILE_DATA_POLICY_CHANGED,
                summary = "Mobile Data policy set to mode=$mode, allowEmployeePanel=$allowEmployeePanel ($dpcNote)",
                eventSource = "ADMIN_CONSOLE",
                relatedService = "MobileDataPolicy",
                adminIdentity = actor,
                eventResult = "SUCCESS"
            )
            postMessage("Mobile Data policy updated ($mode).", isError = false)
            refreshAllDeviceTelemetry(force = true)
        }
    }

    fun updateAirplaneModePolicy(allowEmployeeSettings: Boolean) {
        if (!_transient.value.isAdminAuthenticated) return
        val current = policyConfig.value
        val actor = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            val stamped = current.copy(
                allowAirplaneModeSettings = allowEmployeeSettings,
                updatedAtMs = System.currentTimeMillis()
            )
            services.dao.savePolicyConfig(stamped)
            val dpcNote = services.policyManager.applyEnterprisePolicies(stamped)
            services.auditLogManager.logEvent(
                deviceId = stamped.deviceId,
                eventType = AuditLogManager.EventTypes.AIRPLANE_MODE_POLICY_CHANGED,
                summary = "Airplane Mode settings access set to $allowEmployeeSettings ($dpcNote)",
                eventSource = "ADMIN_CONSOLE",
                relatedService = "AirplaneModePolicy",
                adminIdentity = actor,
                eventResult = "SUCCESS"
            )
            postMessage("Airplane Mode policy saved.", isError = false)
            refreshAllDeviceTelemetry(force = true)
        }
    }

    // -------------------- POS SHIELD INDEPENDENT 3-LAYER CONTROLS --------------------

    fun setPosLayer1DefaultHome(activity: Activity?, enabled: Boolean) {
        if (!_transient.value.isAdminAuthenticated) return
        val actor = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            val current = policyConfig.value
            val prev = current.posLayer1DefaultHomeEnabled
            val nowMs = System.currentTimeMillis()
            val draft = current.copy(
                posLayer1DefaultHomeEnabled = enabled,
                isKioskLockActive = enabled || current.posLayer2AdminGuardEnabled || current.posLayer3LockTaskEnabled
            )
            val updated = draft.copy(
                kioskOperatingState = services.policyManager.resolveOperatingState(draft),
                lastPolicyAppliedAtMs = nowMs,
                lastKnownGoodLayersCsv = services.policyManager.encodeLayersCsv(
                    enabled,
                    current.posLayer2AdminGuardEnabled,
                    current.posLayer3LockTaskEnabled
                ),
                updatedAtMs = nowMs
            )
            services.dao.savePolicyConfig(updated)

            // Configure or remove persistent preferred activity via DevicePolicyManager
            val (appliedSuccess, resultDesc) = services.policyManager.setPersistentPreferredHomeActivity(enabled)
            val dpcNote = services.policyManager.applyEnterprisePolicies(updated, activity)

            val isDefault = services.policyManager.isSelectedAsDefaultHomeApp()
            val opResult = when {
                !enabled -> "SUCCESS"
                isDefault -> "SUCCESS"
                appliedSuccess -> "PENDING_CONFIRMATION"
                else -> "REQUIRES_MANUAL_ACTION"
            }

            services.auditLogManager.logPosShieldLayerChange(
                deviceId = updated.deviceId,
                eventType = AuditLogManager.EventTypes.POS_SHIELD_HOME_LAYER_CHANGED,
                layerName = "DEFAULT_HOME_LAYER",
                previousStateOn = prev,
                newStateOn = enabled,
                adminIdentity = actor,
                operationResult = opResult,
                extraDetail = "$resultDesc | $dpcNote | isDefaultHome=$isDefault"
            )

            // If enabled but Android hasn't made it default yet, launch supported selection intent
            if (enabled && !isDefault && activity != null) {
                runCatching {
                    activity.startActivity(services.policyManager.buildRequestDefaultHomeIntent())
                }
            }

            refreshAllDeviceTelemetry(force = true)

            val feedback = when {
                !enabled -> "POS Shield Layer 1 (Default Home) disabled. Android default launcher restored."
                isDefault -> "POS Shield Layer 1 (Default Home) enabled and verified as Android Default Home."
                services.policyManager.getEnrollmentMode() == KioskPolicyManager.EnrollmentMode.DEVICE_OWNER ->
                    "Layer 1 persistent preference registered. Please confirm ShieldKiosk in the Android prompt."
                else -> "Layer 1 enabled. Please confirm ShieldKiosk as default Home in Android settings."
            }
            postMessage(feedback, isError = false)
        }
    }

    fun setPosLayer2AdminGuard(activity: Activity?, enabled: Boolean) {
        if (!_transient.value.isAdminAuthenticated) return
        val actor = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            val current = policyConfig.value
            val prev = current.posLayer2AdminGuardEnabled
            val nowMs = System.currentTimeMillis()
            val draft = current.copy(
                posLayer2AdminGuardEnabled = enabled,
                isKioskLockActive = current.posLayer1DefaultHomeEnabled || enabled || current.posLayer3LockTaskEnabled
            )
            val updated = draft.copy(
                kioskOperatingState = services.policyManager.resolveOperatingState(draft),
                lastPolicyAppliedAtMs = nowMs,
                lastKnownGoodLayersCsv = services.policyManager.encodeLayersCsv(
                    current.posLayer1DefaultHomeEnabled,
                    enabled,
                    current.posLayer3LockTaskEnabled
                ),
                updatedAtMs = nowMs
            )
            services.dao.savePolicyConfig(updated)
            val dpcNote = services.policyManager.applyEnterprisePolicies(updated, activity)
            services.auditLogManager.logPosShieldLayerChange(
                deviceId = updated.deviceId,
                eventType = AuditLogManager.EventTypes.POS_SHIELD_ADMIN_GUARD_CHANGED,
                layerName = "DEVICE_ADMIN_GUARD_LAYER",
                previousStateOn = prev,
                newStateOn = enabled,
                adminIdentity = actor,
                operationResult = "SUCCESS",
                extraDetail = dpcNote
            )
            refreshAllDeviceTelemetry(force = true)
            postMessage(
                "POS Shield Layer 2 (Device Admin Guard) set to ${if (enabled) "ON" else "OFF"}. Layer 1 & Layer 3 unchanged.",
                isError = false
            )
        }
    }

    fun setPosLayer3LockTask(
        activity: Activity?,
        enabled: Boolean,
        adminConfirmedWarning: Boolean
    ) {
        if (!_transient.value.isAdminAuthenticated) return
        val actor = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            val current = policyConfig.value
            val prev = current.posLayer3LockTaskEnabled

            if (enabled && !adminConfirmedWarning) {
                val reason = "Administrator must explicitly confirm the Lock Task restriction warning before activation."
                services.auditLogManager.logPosShieldLayerChange(
                    deviceId = current.deviceId,
                    eventType = AuditLogManager.EventTypes.LOCK_TASK_CONFIGURATION_CHANGED,
                    layerName = "LOCK_TASK_LAYER",
                    previousStateOn = prev,
                    newStateOn = true,
                    adminIdentity = actor,
                    operationResult = "BLOCKED",
                    failureReason = reason
                )
                postMessage(reason, isError = true)
                return@launch
            }

            val transition = services.policyManager.setLayer3LockTaskSafely(
                enableLockTask = enabled,
                currentConfig = current,
                activity = activity,
                authManager = services.adminAuthManager,
                crashRecoveryManager = services.crashRecoveryManager
            )
            services.dao.savePolicyConfig(transition.updatedConfig)
            services.auditLogManager.logPosShieldLayerChange(
                deviceId = transition.updatedConfig.deviceId,
                eventType = AuditLogManager.EventTypes.LOCK_TASK_CONFIGURATION_CHANGED,
                layerName = "LOCK_TASK_LAYER",
                previousStateOn = prev,
                newStateOn = enabled,
                adminIdentity = actor,
                operationResult = transition.resultCode,
                failureReason = transition.failureReason,
                extraDetail = transition.userMessage
            )
            refreshAllDeviceTelemetry(force = true)
            postMessage(transition.userMessage, isError = !transition.success)
        }
    }

    // -------------------- MAINTENANCE EXIT, RESTORE & RETIREMENT --------------------

    fun startTemporaryMaintenanceMode(activity: Activity?, confirmPassphrase: String) {
        if (!_transient.value.isAdminAuthenticated) return
        val verify = services.adminAuthManager.verifyAdminPassphrase(confirmPassphrase)
        if (verify !is AdminAuthenticationManager.AuthAttemptResult.Authenticated) {
            postMessage("Re-enter valid IT Admin passphrase to start Maintenance Mode.", isError = true)
            return
        }

        val actor = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            val current = policyConfig.value
            val updated = current.copy(
                isMaintenanceMode = true,
                kioskOperatingState = PolicyConfigEntity.STATE_MAINTENANCE,
                updatedAtMs = System.currentTimeMillis()
            )
            services.dao.savePolicyConfig(updated)
            val msg = services.policyManager.enterTemporaryMaintenanceMode(activity, updated)
            services.auditLogManager.logEvent(
                deviceId = updated.deviceId,
                eventType = AuditLogManager.EventTypes.KIOSK_MAINTENANCE_STARTED,
                summary = "IT Admin ($actor) entered MAINTENANCE_MODE (saved layers preserved: L1=${updated.posLayer1DefaultHomeEnabled}, L2=${updated.posLayer2AdminGuardEnabled}, L3=${updated.posLayer3LockTaskEnabled}). $msg",
                eventSource = "ADMIN_CONSOLE",
                requiresItReview = true,
                adminIdentity = actor,
                eventResult = "SUCCESS"
            )
            refreshAllDeviceTelemetry(force = true)
            postMessage(msg, isError = false)
        }
    }

    fun reactivatePosKioskLockdown(activity: Activity?) {
        if (!_transient.value.isAdminAuthenticated) return
        val actor = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            val current = policyConfig.value
            val transition = services.policyManager.exitMaintenanceAndRestoreConfiguredLayers(
                activity = activity,
                config = current,
                authManager = services.adminAuthManager,
                crashRecoveryManager = services.crashRecoveryManager
            )
            val updated = transition.updatedConfig
            services.dao.savePolicyConfig(updated)
            services.auditLogManager.logEvent(
                deviceId = updated.deviceId,
                eventType = AuditLogManager.EventTypes.MAINTENANCE_MODE_EXITED,
                summary = "IT Admin ($actor) exited MAINTENANCE_MODE -> ${updated.kioskOperatingState}. ${transition.userMessage}",
                eventSource = "ADMIN_CONSOLE",
                adminIdentity = actor,
                eventResult = transition.resultCode
            )
            services.auditLogManager.logEvent(
                deviceId = updated.deviceId,
                eventType = AuditLogManager.EventTypes.KIOSK_REACTIVATED,
                summary = "Restored configured POS Shield layers (L1=${updated.posLayer1DefaultHomeEnabled}, L2=${updated.posLayer2AdminGuardEnabled}, L3=${updated.posLayer3LockTaskEnabled}).",
                eventSource = "ADMIN_CONSOLE",
                adminIdentity = actor,
                eventResult = "SUCCESS"
            )
            refreshAllDeviceTelemetry(force = true)
            postMessage(transition.userMessage, isError = !transition.success)
        }
    }

    fun logoutAdminAndDeactivatePosKiosk(activity: Activity?) {
        if (!_transient.value.isAdminAuthenticated) return
        val actor = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            val current = policyConfig.value
            val updated = current.copy(
                isMaintenanceMode = true,
                kioskOperatingState = PolicyConfigEntity.STATE_MAINTENANCE,
                updatedAtMs = System.currentTimeMillis()
            )
            services.dao.savePolicyConfig(updated)
            services.auditLogManager.logEvent(
                deviceId = updated.deviceId,
                eventType = AuditLogManager.EventTypes.KIOSK_MAINTENANCE_STARTED,
                summary = "Authenticated IT Admin ($actor) executed 'IT Admin Logout & Exit Kiosk' -> MAINTENANCE_MODE (preserving L1=${updated.posLayer1DefaultHomeEnabled}, L2=${updated.posLayer2AdminGuardEnabled}, L3=${updated.posLayer3LockTaskEnabled}).",
                eventSource = "ADMIN_CONSOLE",
                requiresItReview = true,
                isCriticalSecurityEvent = true,
                adminIdentity = actor,
                eventResult = "SUCCESS"
            )
            _transient.update {
                it.copy(
                    isAdminAuthenticated = false,
                    currentScreen = ActiveScreen.KIOSK_DASHBOARD
                )
            }
            val msg = services.policyManager.deactivatePosKioskOnAdminLogout(activity)
            refreshAllDeviceTelemetry(force = true)
            postMessage(msg, isError = false)
        }
    }

    fun recordEmergencyRecoveryGuideViewed() {
        if (!_transient.value.isAdminAuthenticated) return
        val cfg = policyConfig.value
        val actor = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            services.auditLogManager.logEvent(
                deviceId = cfg.deviceId,
                eventType = AuditLogManager.EventTypes.ADMIN_RECOVERY_REQUESTED,
                summary = "IT Admin ($actor) opened Emergency Device Recovery procedure.",
                eventSource = "ADMIN_CONSOLE",
                adminIdentity = actor,
                eventResult = "SUCCESS"
            )
            postMessage("Emergency Recovery Guide unlocked & logged.", isError = false)
        }
    }

    fun retireDevicePermanently(
        activity: Activity?,
        confirmPassphrase: String,
        typedDeviceIdConfirmation: String,
        confirmedCheckbox: Boolean
    ) {
        if (!_transient.value.isAdminAuthenticated) return
        val cfg = policyConfig.value
        val actor = _transient.value.activeAdminIdentity

        if (!confirmedCheckbox) {
            postMessage("Check the confirmation box before retiring this device.", isError = true)
            return
        }
        if (!typedDeviceIdConfirmation.trim().equals(cfg.deviceId, ignoreCase = true)) {
            postMessage("Typed Device ID must match '${cfg.deviceId}' exactly.", isError = true)
            return
        }
        val verify = services.adminAuthManager.verifyAdminPassphrase(confirmPassphrase)
        if (verify !is AdminAuthenticationManager.AuthAttemptResult.Authenticated) {
            postMessage("Incorrect IT Admin passphrase. Retirement aborted.", isError = true)
            return
        }

        viewModelScope.launch {
            val nowMs = System.currentTimeMillis()
            val retiredConfig = cfg.copy(
                isKioskLockActive = false,
                posLayer1DefaultHomeEnabled = false,
                posLayer2AdminGuardEnabled = false,
                posLayer3LockTaskEnabled = false,
                kioskOperatingState = PolicyConfigEntity.STATE_DEVICE_RETIREMENT,
                isMaintenanceMode = false,
                isRestrictedState = false,
                isDeviceRetired = true,
                lastPolicyAppliedAtMs = nowMs,
                updatedAtMs = nowMs
            )
            services.dao.savePolicyConfig(retiredConfig)
            val decommissionSummary = services.policyManager.retireDevicePermanently(
                activity = activity,
                mediaManager = services.mediaManager
            )
            val retireSeq = services.auditLogManager.logEvent(
                deviceId = retiredConfig.deviceId,
                eventType = AuditLogManager.EventTypes.DEVICE_RETIRED,
                summary = "PERMANENT DEVICE RETIREMENT executed by $actor for device ${retiredConfig.deviceId}. $decommissionSummary",
                eventSource = "ADMIN_CONSOLE",
                requiresItReview = true,
                isCriticalSecurityEvent = true,
                adminIdentity = actor,
                eventResult = "SUCCESS"
            )
            services.dao.releaseActiveSecurityHolds(
                releasedAtMs = nowMs,
                releasedByAdmin = actor,
                decision = "DEVICE_RETIRED",
                comments = "Released during permanent device retirement.",
                releaseAuditSeq = retireSeq
            )
            _transient.update {
                it.copy(
                    isAdminAuthenticated = false,
                    currentScreen = ActiveScreen.KIOSK_DASHBOARD
                )
            }
            refreshAllDeviceTelemetry(force = true)
            postMessage("Device ${retiredConfig.deviceId} permanently retired & unlocked.", isError = false)
        }
    }

    // -------------------- CRASH & STRICTMODE DIAGNOSTICS --------------------

    fun resetCrashLoopCircuitBreaker() {
        if (!_transient.value.isAdminAuthenticated) return
        services.crashRecoveryManager.resetCrashLoopCircuitBreaker()
        _transient.update {
            it.copy(crashDiagnostics = services.crashRecoveryManager.getDiagnosticsSnapshot())
        }
        postMessage("Crash-loop circuit breaker reset.", isError = false)
    }

    fun toggleStrictModeDiagnostics(enabled: Boolean) {
        if (!_transient.value.isAdminAuthenticated) return
        services.crashRecoveryManager.setStrictModeDiagnostics(enabled)
        _transient.update {
            it.copy(crashDiagnostics = services.crashRecoveryManager.getDiagnosticsSnapshot())
        }
        postMessage(
            if (enabled) "StrictMode thread/leak log diagnostics enabled."
            else "StrictMode diagnostics disabled.",
            isError = false
        )
    }

    // -------------------- GENERAL POLICY & ALLOWLIST UPDATES --------------------

    fun updatePolicyConfiguration(
        updated: PolicyConfigEntity,
        changeDescription: String,
        explicitEventType: String = AuditLogManager.EventTypes.SECURITY_POLICY_UPDATED
    ) {
        if (!_transient.value.isAdminAuthenticated) return
        val actor = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            val previous = policyConfig.value
            val stamped = updated.copy(updatedAtMs = System.currentTimeMillis())
            services.dao.savePolicyConfig(stamped)
            val dpcNote = services.policyManager.applyEnterprisePolicies(stamped)

            if (previous.deviceId != stamped.deviceId) {
                services.auditLogManager.logEvent(
                    deviceId = stamped.deviceId,
                    eventType = "DEVICE_ID_CHANGED",
                    summary = "IT ($actor) changed Device ID from '${previous.deviceId}' to '${stamped.deviceId}'.",
                    eventSource = "ADMIN_CONSOLE",
                    requiresItReview = true,
                    adminIdentity = actor
                )
            }

            services.auditLogManager.logEvent(
                deviceId = stamped.deviceId,
                eventType = explicitEventType,
                summary = "$changeDescription ($dpcNote)",
                eventSource = "ADMIN_CONSOLE",
                adminIdentity = actor,
                eventResult = "SUCCESS"
            )
            postMessage("Saved: $changeDescription", isError = false)
            refreshAllDeviceTelemetry(force = true)
        }
    }

    fun togglePackageApproval(packageName: String, appLabel: String, approve: Boolean) {
        if (!_transient.value.isAdminAuthenticated) return
        val current = policyConfig.value
        val mutableSet = services.policyManager.parseApprovedPackages(current.approvedPackagesCsv).toMutableSet()
        if (approve) mutableSet.add(packageName) else mutableSet.remove(packageName)
        val newCsv = mutableSet.sorted().joinToString(",")
        updatePolicyConfiguration(
            updated = current.copy(approvedPackagesCsv = newCsv),
            changeDescription = if (approve) {
                "Authorized app '$appLabel' ($packageName) for Kiosk & LockTask allowlist"
            } else {
                "Revoked app '$appLabel' ($packageName) from Kiosk allowlist"
            },
            explicitEventType = AuditLogManager.EventTypes.APPLICATION_AUTHORIZED
        )
    }

    fun bumpPrivacyNoticeVersionForReAcknowledgement() {
        if (!_transient.value.isAdminAuthenticated) return
        val current = policyConfig.value
        val nextVer = current.requiredNoticeVersion + 1
        updatePolicyConfiguration(
            updated = current.copy(requiredNoticeVersion = nextVer),
            changeDescription = "Published Terms & Privacy Notice v$nextVer (requires fresh employee acknowledgement)."
        )
    }

    fun resolveSecurityAlert(alert: SecurityAlertEntity, adminNotes: String) {
        if (!_transient.value.isAdminAuthenticated) return
        val actor = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            services.auditLogManager.resolveAlertAsAdmin(
                alert = alert,
                deviceId = policyConfig.value.deviceId,
                adminNotes = adminNotes,
                adminIdentity = actor
            )
            postMessage("Alert reviewed & appended to audit chain.", isError = false)
            refreshAllDeviceTelemetry(force = true)
        }
    }

    // -------------------- PHASE 6: GENERATE DEVICE REPORT (PDF + CSV + SHARE/SAVE/PRINT) --------------------

    fun generateAndPreviewPdfReport(daysBack: Int = 30) {
        generateDeviceDiagnosticReport(daysBack = daysBack, openPreviewScreen = true)
    }

    fun generateDeviceDiagnosticReport(
        daysBack: Int = 30,
        openPreviewScreen: Boolean = true
    ) {
        if (!_transient.value.isAdminAuthenticated) return
        _transient.update { it.copy(isGeneratingPdf = true) }
        val actor = _transient.value.activeAdminIdentity

        viewModelScope.launch {
            val cfg = policyConfig.value
            val nowMs = System.currentTimeMillis()
            val startMs = nowMs - (daysBack * 24L * 60L * 60L * 1000L)
            val chain = services.auditLogManager.verifyChainIntegrity()
            val dataSnap = services.dao.getLatestDataUsageSnapshot()
            val liveSlots = services.simStatusManager.inspectSimAndDetectChanges(
                deviceId = cfg.deviceId,
                detectionMethod = SimStatusManager.METHOD_PERIODIC_RECONCILIATION
            )
            val sims = services.dao.getRecentSimSnapshotsOnce(40)
            val simEvents = services.dao.getSimEventHistoryOnce(200)
            val holds = services.dao.getSecurityHoldHistoryOnce(100)
            val alerts = services.dao.getAllSecurityAlertsOnce(250)
            val events = services.dao.getAuditEventsInRange(startMs, nowMs + 60_000L, maxRows = 400)
            val hotspotActive = _transient.value.liveTelemetry?.isHotspotLikelyActive == true
            val appUsage = services.appDataUsageManager.queryAppUsageReport(
                config = cfg,
                periodFilter = _transient.value.selectedUsagePeriod,
                requestedSimScope = _transient.value.selectedSimScope,
                isHotspotCurrentlyActive = hotspotActive,
                recordSummaryEvent = false
            )
            val posReadiness = services.policyManager.evaluatePosLockdownReadiness(
                cfg,
                services.adminAuthManager.isRecoveryMechanismAvailable()
            )
            val baselineSnap = services.dao.getDeviceBaselineOnce()
            val cacheClearLogs = services.dao.getRecentAppCacheClearEventsOnce(100)
            val appVersionLabel = "v${BuildConfig.VERSION_NAME} (Code ${BuildConfig.VERSION_CODE})"
            val periodLabel = "Last $daysBack Days (${appUsage.periodFilter.displayLabel} App Attribution)"

            val csvReport = services.csvReportGenerator.generateDeviceReportCsv(
                periodLabel = periodLabel,
                adminIdentity = actor,
                appVersionLabel = appVersionLabel,
                config = cfg,
                posReadiness = posReadiness,
                chainVerification = chain,
                liveSimSlots = liveSlots,
                simEvents = simEvents,
                latestDataSnapshot = dataSnap,
                appUsageReport = appUsage,
                securityHolds = holds,
                alerts = alerts,
                auditEvents = events,
                deviceBaseline = baselineSnap,
                cacheClearEvents = cacheClearLogs
            )

            val pdfReport = services.pdfReportGenerator.generateAuditReportPdf(
                reportTitle = "IT Device Diagnostic & Security Report",
                periodLabel = periodLabel,
                config = cfg,
                chainVerification = chain,
                latestDataSnapshot = dataSnap,
                simSnapshots = sims,
                alerts = alerts,
                auditEvents = events,
                adminIdentity = actor,
                appVersionLabel = appVersionLabel,
                posReadiness = posReadiness,
                liveSimSlots = liveSlots,
                simEvents = simEvents,
                appUsageReport = appUsage,
                securityHolds = holds,
                companionCsv = csvReport,
                deviceBaseline = baselineSnap,
                cacheClearEvents = cacheClearLogs
            )

            services.auditLogManager.logEvent(
                deviceId = cfg.deviceId,
                eventType = AuditLogManager.EventTypes.DEVICE_REPORT_GENERATED,
                summary = "IT Admin ($actor) generated Device Diagnostic Report: PDF='${pdfReport.fileName}' (${pdfReport.pageCount}p, SHA256=${pdfReport.pdfSha256Digest.take(12)}...) + CSV='${csvReport.fileName}' (${csvReport.rowCount} rows).",
                eventSource = "ADMIN_CONSOLE",
                relatedService = "DeviceReportGenerator",
                adminIdentity = actor,
                eventResult = "SUCCESS"
            )

            _transient.update {
                it.copy(
                    isGeneratingPdf = false,
                    liveSimSlots = liveSlots,
                    appUsageReport = appUsage,
                    generatedReport = pdfReport,
                    generatedCsvReport = csvReport,
                    currentScreen = if (openPreviewScreen) ActiveScreen.PDF_REPORT_PREVIEW else it.currentScreen,
                    statusBannerMessage = "Generated PDF (${pdfReport.pageCount} pages) & CSV (${csvReport.rowCount} rows).",
                    isErrorBanner = false
                )
            }
        }
    }

    fun saveGeneratedPdfToUri(destinationUri: Uri) {
        val report = _transient.value.generatedReport ?: return
        val cfg = policyConfig.value
        val actor = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            services.pdfReportGenerator.exportPdfToSafUri(report.pdfFile, destinationUri)
                .onSuccess {
                    services.auditLogManager.logEvent(
                        deviceId = cfg.deviceId,
                        eventType = "PDF_REPORT_EXPORTED",
                        summary = "Exported PDF report '${report.fileName}' to authorized URI.",
                        eventSource = "ADMIN_CONSOLE",
                        relatedService = "StorageAccessFramework",
                        adminIdentity = actor
                    )
                    postMessage("PDF saved: ${report.fileName}", isError = false)
                }
                .onFailure { err ->
                    postMessage("Failed to save PDF: ${err.localizedMessage}", isError = true)
                }
        }
    }

    fun saveGeneratedCsvToUri(destinationUri: Uri) {
        val csv = _transient.value.generatedCsvReport
            ?: _transient.value.generatedReport?.companionCsvReport
            ?: return
        val cfg = policyConfig.value
        val actor = _transient.value.activeAdminIdentity
        viewModelScope.launch {
            services.csvReportGenerator.exportFileToSafUri(csv.csvFile, destinationUri)
                .onSuccess {
                    services.auditLogManager.logEvent(
                        deviceId = cfg.deviceId,
                        eventType = "CSV_REPORT_EXPORTED",
                        summary = "Exported CSV report '${csv.fileName}' (${csv.rowCount} rows) to authorized URI.",
                        eventSource = "ADMIN_CONSOLE",
                        relatedService = "StorageAccessFramework",
                        adminIdentity = actor
                    )
                    postMessage("CSV saved: ${csv.fileName}", isError = false)
                }
                .onFailure { err ->
                    postMessage("Failed to save CSV: ${err.localizedMessage}", isError = true)
                }
        }
    }

    fun shareGeneratedReport(activity: Activity, shareCsvInsteadOfPdf: Boolean = false) {
        val cfg = policyConfig.value
        val actor = _transient.value.activeAdminIdentity
        val file: File
        val mime: String
        if (shareCsvInsteadOfPdf) {
            val csv = _transient.value.generatedCsvReport
                ?: _transient.value.generatedReport?.companionCsvReport
            if (csv == null) {
                postMessage("Generate a Device Report first before sharing CSV.", isError = true)
                return
            }
            file = csv.csvFile
            mime = "text/csv"
        } else {
            val pdf = _transient.value.generatedReport
            if (pdf == null) {
                postMessage("Generate a Device Report first before sharing PDF.", isError = true)
                return
            }
            file = pdf.pdfFile
            mime = "application/pdf"
        }

        markApprovedExternalLaunchWindow(45_000L)
        runCatching {
            val chooser = services.csvReportGenerator.buildShareReportFileIntent(
                reportFile = file,
                mimeType = mime,
                subject = "ShieldKiosk IT Device Report — ${cfg.deviceId}"
            )
            activity.startActivity(chooser)
            viewModelScope.launch {
                services.auditLogManager.logEvent(
                    deviceId = cfg.deviceId,
                    eventType = "DEVICE_REPORT_SHARED",
                    summary = "IT Admin ($actor) opened Android Share Sheet for '${file.name}' ($mime).",
                    eventSource = "ADMIN_CONSOLE",
                    relatedService = "FileProviderShare",
                    adminIdentity = actor
                )
            }
        }.onFailure { err ->
            postMessage("Unable to open Share Sheet: ${err.localizedMessage}", isError = true)
        }
    }

    fun printGeneratedPdf(activity: Activity) {
        val report = _transient.value.generatedReport ?: return
        val cfg = policyConfig.value
        val actor = _transient.value.activeAdminIdentity
        markApprovedExternalLaunchWindow(45_000L)
        services.networkPrintController.printPdfToNetworkPrinter(
            activity = activity,
            pdfFile = report.pdfFile,
            jobDisplayName = "ShieldKiosk_${cfg.deviceId}_Report"
        ) { success, statusMsg ->
            viewModelScope.launch {
                services.auditLogManager.logEvent(
                    deviceId = cfg.deviceId,
                    eventType = if (success) "PDF_PRINT_SPOOLED" else "PDF_PRINT_FAILED",
                    summary = statusMsg,
                    eventSource = "ADMIN_CONSOLE",
                    relatedService = "PrintManager",
                    adminIdentity = actor,
                    eventResult = if (success) "SUCCESS" else "FAILED"
                )
                postMessage(statusMsg, isError = !success)
            }
        }
    }

    // -------------------- DOCUMENT CAMERA & POLICY HELPERS --------------------

    fun prepareDocumentPhotoTarget(): Pair<File, Uri> {
        markApprovedExternalLaunchWindow(45_000L)
        return services.mediaManager.createDocumentCaptureTarget()
    }

    fun onDocumentPhotoResult(capturedFile: File, success: Boolean) {
        viewModelScope.launch {
            val cfg = policyConfig.value
            if (success && capturedFile.exists() && capturedFile.length() > 0L) {
                services.auditLogManager.logEvent(
                    deviceId = cfg.deviceId,
                    eventType = "DOCUMENT_PHOTO_CAPTURED",
                    summary = "Captured document image '${capturedFile.name}' (${capturedFile.length() / 1024} KB) into internal vault.",
                    relatedService = "DocumentCamera",
                    isCriticalSecurityEvent = false,
                    adminIdentity = "EMPLOYEE_USER"
                )
                _transient.update { it.copy(capturedDocuments = services.mediaManager.listCapturedDocuments()) }
                postMessage("Saved photo: ${capturedFile.name}", isError = false)
            } else {
                runCatching { capturedFile.delete() }
            }
        }
    }

    fun getMediaManager(): KioskMediaManager = services.mediaManager
    fun getDeviceStatusManager(): DeviceStatusManager = services.deviceStatusManager
    fun getPolicyManager(): KioskPolicyManager = services.policyManager
    fun getCommunicationAuditManager() = services.communicationAuditManager

    class Factory(private val services: KioskServiceLocator) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return KioskViewModel(services) as T
        }
    }
}
