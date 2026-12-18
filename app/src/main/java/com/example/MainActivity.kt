package com.example

import android.app.Activity
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.PolicyConfigEntity
import com.example.ui.AdminAuthenticationDialog
import com.example.ui.AdminConsoleScreen
import com.example.ui.CommunicationsHubScreen
import com.example.ui.DocumentCameraAndAudioScreen
import com.example.ui.FirstTimeEnrollmentScreen
import com.example.ui.KioskDashboardScreen
import com.example.ui.PdfReportPreviewScreen
import com.example.ui.RecoveryKeyDisclosureDialog
import com.example.ui.SecurityHoldScreen
import com.example.ui.SupportDiagnosticsScreen
import com.example.ui.TermsAndPrivacyScreen
import com.example.ui.theme.ShieldKioskTheme
import com.example.ui.theme.StatusAlertCrimson
import com.example.ui.theme.StatusVerifiedGreen
import com.example.viewmodel.KioskViewModel

/**
 * WHAT THIS CLASS DOES (EXPLAINED FOR A BEGINNER):
 * Think of `MainActivity` as the main front door and frame of our kiosk operating screen!
 * 1. **3-Mode Theme Resolution**: Reads `policyConfig.themeMode` (`DARK` by default, `LIGHT`, or
 *    `SYSTEM` following Android's day/night mode) and wraps the whole app in `ShieldKioskTheme`.
 * 2. **Dedicated-Device Kiosk Guard**: When `MainActivity` resumes (`ON_RESUME`), it asks
 *    `KioskViewModel.onKioskActivityResumed()` to check the crash-loop safety breaker and lock
 *    ShieldKiosk onto the screen (`startLockTask()`).
 * 3. **No Task-Pull Race Condition**: Unlike v1 (which pulled the task back inside `onPause()` and
 *    accidentally fought with approved external apps!), Version 2 ONLY intercepts unauthorized user
 *    Home/Recents leaves inside `onUserLeaveHint()` when no approved external app session is active!
 *
 * DEPENDENCIES:
 * `KioskServiceLocator`, `KioskViewModel`, Jetpack Compose Material 3.
 */
class MainActivity : ComponentActivity() {

    private lateinit var kioskViewModel: KioskViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val services = KioskServiceLocator.getInstance(applicationContext)
        kioskViewModel = ViewModelProvider(
            this,
            KioskViewModel.Factory(services)
        )[KioskViewModel::class.java]

        setContent {
            val policyConfig by kioskViewModel.policyConfig.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val resolvedDarkTheme = when (policyConfig.themeMode) {
                PolicyConfigEntity.THEME_LIGHT -> false
                PolicyConfigEntity.THEME_SYSTEM -> systemDark
                else -> true // THEME_DARK is default
            }

            ShieldKioskTheme(darkTheme = resolvedDarkTheme) {
                ShieldKioskRootApp(viewModel = kioskViewModel)
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (::kioskViewModel.isInitialized) {
            kioskViewModel.enforcePosForegroundIfEscaped(taskId)
        }
    }
}

@Composable
fun ShieldKioskRootApp(
    viewModel: KioskViewModel
) {
    val uiState by viewModel.transientState.collectAsStateWithLifecycle()
    val policyConfig by viewModel.policyConfig.collectAsStateWithLifecycle()
    val latestTermsAck by viewModel.latestTermsAck.collectAsStateWithLifecycle()
    val activeAlerts by viewModel.activeAlerts.collectAsStateWithLifecycle()
    val allAlerts by viewModel.allAlerts.collectAsStateWithLifecycle()
    val totalAlertCount by viewModel.totalAlertCount.collectAsStateWithLifecycle()
    val simEventHistory by viewModel.simEventHistory.collectAsStateWithLifecycle()
    val totalSimEventCount by viewModel.totalSimEventCount.collectAsStateWithLifecycle()
    val activeSecurityHold by viewModel.activeSecurityHold.collectAsStateWithLifecycle()
    val dataUsageEvents by viewModel.dataUsageEvents.collectAsStateWithLifecycle()
    val recentAuditEvents by viewModel.recentAuditEvents.collectAsStateWithLifecycle()
    val recentCommLogs by viewModel.recentCommunicationLogs.collectAsStateWithLifecycle()
    val companyContacts by viewModel.companyContacts.collectAsStateWithLifecycle()
    val allCompanyContacts by viewModel.allCompanyContacts.collectAsStateWithLifecycle()
    val itRegisteredSims by viewModel.itRegisteredSims.collectAsStateWithLifecycle()
    val totalAuditCount by viewModel.totalAuditCount.collectAsStateWithLifecycle()
    val unsyncedAuditCount by viewModel.unsyncedAuditCount.collectAsStateWithLifecycle()
    val simSnapshots by viewModel.recentSimSnapshots.collectAsStateWithLifecycle()
    val simReplacementHistory by viewModel.simReplacementHistory.collectAsStateWithLifecycle()
    val appCacheClearEvents by viewModel.appCacheClearEvents.collectAsStateWithLifecycle()
    val syncState by viewModel.syncQueueState.collectAsStateWithLifecycle()
    val deviceBaseline by viewModel.deviceBaseline.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val activity = context as? Activity
    val systemCacheResultLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.onSystemStorageCacheResult(result.resultCode)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (activity != null) {
                    viewModel.onKioskActivityResumed(activity)
                } else {
                    viewModel.refreshAllDeviceTelemetry(force = false)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val hasAcceptedCurrentTerms =
        (latestTermsAck != null && latestTermsAck!!.noticeVersion >= policyConfig.requiredNoticeVersion) ||
            (uiState.cachedTermsAcceptedVersion >= policyConfig.requiredNoticeVersion)

    val currentHold = activeSecurityHold

    Box(modifier = Modifier.fillMaxSize()) {
        when {
            // Gate 1: First-Time IT Device Setup
            !uiState.isAdminEnrolled -> {
                FirstTimeEnrollmentScreen(
                    statusMessage = uiState.statusBannerMessage,
                    isErrorMessage = uiState.isErrorBanner,
                    onCompleteEnrollment = viewModel::completeInitialEnrollment
                )
            }

            // Gate 2: Authenticated IT Admin Console (Amber-Gold Authority Theme)
            uiState.isAdminAuthenticated && uiState.currentScreen == KioskViewModel.ActiveScreen.ADMIN_CONSOLE -> {
                AdminConsoleScreen(
                    config = policyConfig,
                    uiState = uiState,
                    allAlerts = allAlerts,
                    totalAlertCount = totalAlertCount,
                    simEvents = simEventHistory,
                    totalSimEventCount = totalSimEventCount,
                    simSnapshots = simSnapshots,
                    dataUsageEvents = dataUsageEvents,
                    auditEvents = recentAuditEvents,
                    totalAuditCount = totalAuditCount,
                    communicationLogs = recentCommLogs,
                    contacts = allCompanyContacts,
                    itRegisteredSims = itRegisteredSims,
                    simReplacements = simReplacementHistory,
                    hardwareInfo = viewModel.getDeviceStatusManager().readHardwareIdentifiers(policyConfig),
                    policyManager = viewModel.getPolicyManager(),
                    onMarkExternalIntent = viewModel::markApprovedExternalLaunchWindow,
                    onSetPosLayer1 = viewModel::setPosLayer1DefaultHome,
                    onSetPosLayer2 = viewModel::setPosLayer2AdminGuard,
                    onSetPosLayer3 = viewModel::setPosLayer3LockTask,
                    onToggleDarkMode = viewModel::toggleDarkModeTheme,
                    onSelectThemeMode = viewModel::setThemeMode,
                    onUpdateMobileDataPolicy = viewModel::updateMobileDataPolicy,
                    onUpdateAirplanePolicy = viewModel::updateAirplaneModePolicy,
                    onUpdatePolicy = { updated, desc ->
                        viewModel.updatePolicyConfiguration(updated, desc)
                    },
                    onAddContact = viewModel::addCompanyContact,
                    onUpdateContact = viewModel::updateCompanyContact,
                    onToggleContactActive = viewModel::toggleContactActive,
                    onDeleteContact = viewModel::deleteCompanyContact,
                    onRegisterItSimNumber = { slotIndex, slotLabel, number, notes ->
                        viewModel.registerItCompanySim(
                            slotIndex = slotIndex,
                            slotLabel = slotLabel,
                            number = number,
                            notes = notes
                        )
                    },
                    onRegisterOrReplaceSim = { slotIndex, slotLabel, number, iccid, carrier, status, reason, notes, oldSimStatus ->
                        viewModel.registerItCompanySim(
                            slotIndex = slotIndex,
                            slotLabel = slotLabel,
                            number = number,
                            notes = notes,
                            iccid = iccid,
                            carrier = carrier,
                            status = status,
                            reason = reason,
                            oldSimStatus = oldSimStatus
                        )
                    },
                    appCacheClearEvents = appCacheClearEvents,
                    onClearApprovedAppCache = { act, app -> viewModel.clearApprovedAppCache(act, app) },
                    onClearSelfCache = viewModel::clearShieldKioskOwnCache,
                    onOpenSystemCacheOptimization = { act ->
                        viewModel.openSystemStorageCacheOptimization(act) { intent ->
                            systemCacheResultLauncher.launch(intent)
                        }
                    },
                    onUpdateDeviceIdentifiers = viewModel::updateDeviceIdentifiers,
                    onToggleAllowManualNumbers = viewModel::setAllowManualDestinationNumbers,
                    onUpdateSecurityHoldPolicy = viewModel::updateSecurityHoldPolicy,
                    onUpdateAppUsageFilter = viewModel::refreshAppUsageAttribution,
                    onTogglePackageApproval = viewModel::togglePackageApproval,
                    onBumpNoticeVersion = viewModel::bumpPrivacyNoticeVersionForReAcknowledgement,
                    onResolveAlert = viewModel::resolveSecurityAlert,
                    onReviewSimIncident = viewModel::markSimIncidentReviewed,
                    onLoadMoreAlerts = viewModel::loadMoreSecurityAlerts,
                    onLoadMoreSimEvents = viewModel::loadMoreSimEvents,
                    onOpenCommsAuditTab = viewModel::recordCommunicationAuditTabOpened,
                    onChangeAdminPassword = viewModel::changeAdminPassword,
                    onStartTemporaryMaintenance = viewModel::startTemporaryMaintenanceMode,
                    onReactivatePosKiosk = viewModel::reactivatePosKioskLockdown,
                    onAdminLogoutExitKiosk = viewModel::logoutAdminAndDeactivatePosKiosk,
                    onViewEmergencyRecoveryGuide = viewModel::recordEmergencyRecoveryGuideViewed,
                    onRetireDevicePermanently = viewModel::retireDevicePermanently,
                    onResetCrashBreaker = viewModel::resetCrashLoopCircuitBreaker,
                    onToggleStrictMode = viewModel::toggleStrictModeDiagnostics,
                    onLoadMoreAuditEvents = viewModel::loadMoreAuditEvents,
                    onGenerateDeviceReport = viewModel::generateDeviceDiagnosticReport,
                    onGenerateDeviceAuditReport = viewModel::generateDeviceAndSimAuditReport,
                    onGeneratePdfReport = { viewModel.generateDeviceDiagnosticReport(30, true) },
                    onOpenPdfPreview = { viewModel.navigateTo(KioskViewModel.ActiveScreen.PDF_REPORT_PREVIEW) },
                    onSavePdfToUri = viewModel::saveGeneratedPdfToUri,
                    onSaveCsvToUri = viewModel::saveGeneratedCsvToUri,
                    onShareReport = viewModel::shareGeneratedReport,
                    onPrintPdf = viewModel::printGeneratedPdf,
                    onRefreshIntegrity = { viewModel.refreshAllDeviceTelemetry(force = true) },
                    onLockAndReturnToKiosk = viewModel::lockAdminSessionAndReturnToKiosk,
                    deviceBaseline = deviceBaseline
                )
            }

            uiState.isAdminAuthenticated && uiState.currentScreen == KioskViewModel.ActiveScreen.PDF_REPORT_PREVIEW -> {
                PdfReportPreviewScreen(
                    report = uiState.generatedReport,
                    csvReport = uiState.generatedCsvReport ?: uiState.generatedReport?.companionCsvReport,
                    deviceId = policyConfig.deviceId,
                    onMarkExternalIntent = viewModel::markApprovedExternalLaunchWindow,
                    onSaveToUri = viewModel::saveGeneratedPdfToUri,
                    onSaveCsvToUri = viewModel::saveGeneratedCsvToUri,
                    onShareReport = viewModel::shareGeneratedReport,
                    onPrintToWifiPrinter = viewModel::printGeneratedPdf,
                    onBackToAdmin = { viewModel.navigateTo(KioskViewModel.ActiveScreen.ADMIN_CONSOLE) }
                )
            }

            // Gate 2.5: Active IT Security Hold Gate (persists across restarts until IT releases!)
            currentHold != null && !policyConfig.isDeviceRetired && !policyConfig.isMaintenanceMode -> {
                SecurityHoldScreen(
                    config = policyConfig,
                    hold = currentHold,
                    onSubmitHoldReview = viewModel::reviewAndReleaseSecurityHold,
                    onOpenFullAdminConsole = viewModel::requestOpenAdminLogin
                )
            }

            // Gate 3: Mandatory Employee Terms & Privacy Notice Acknowledgement
            !hasAcceptedCurrentTerms -> {
                TermsAndPrivacyScreen(
                    config = policyConfig,
                    onAcceptNotice = viewModel::acceptTermsAndPrivacyNotice,
                    onOpenAdminConsole = viewModel::requestOpenAdminLogin
                )
            }

            // Gate 4: Secondary Kiosk Screens
            uiState.currentScreen == KioskViewModel.ActiveScreen.SUPPORT_DIAGNOSTICS -> {
                SupportDiagnosticsScreen(
                    config = policyConfig,
                    uiState = uiState,
                    isOnline = syncState.isDeviceOnline,
                    transportLabel = syncState.activeTransportLabel,
                    totalAuditCount = totalAuditCount,
                    onBack = { viewModel.navigateTo(KioskViewModel.ActiveScreen.KIOSK_DASHBOARD) }
                )
            }

            uiState.currentScreen == KioskViewModel.ActiveScreen.DOCUMENT_CAMERA_VIEWER -> {
                DocumentCameraAndAudioScreen(
                    config = policyConfig,
                    capturedDocs = uiState.capturedDocuments,
                    mediaManager = viewModel.getMediaManager(),
                    onMarkExternalIntent = viewModel::markApprovedExternalLaunchWindow,
                    onPrepareCapture = viewModel::prepareDocumentPhotoTarget,
                    onCaptureCompleted = viewModel::onDocumentPhotoResult,
                    onPostStatus = viewModel::postMessage,
                    onBack = { viewModel.navigateTo(KioskViewModel.ActiveScreen.KIOSK_DASHBOARD) }
                )
            }

            uiState.currentScreen == KioskViewModel.ActiveScreen.COMMUNICATIONS_HUB -> {
                CommunicationsHubScreen(
                    config = policyConfig,
                    contacts = companyContacts,
                    liveSimSlots = uiState.liveSimSlots,
                    commManager = viewModel.getCommunicationAuditManager(),
                    callAudioRouteManager = viewModel.getCallAudioRouteManager(),
                    initialTab = uiState.commHubInitialTab,
                    prefilledDestination = uiState.prefilledCommDestination,
                    prefilledContactName = uiState.prefilledCommContactName,
                    onInitiateCall = { destination, contactName ->
                        viewModel.executeControlledCall(destination, contactName) { callIntent ->
                            runCatching { context.startActivity(callIntent) }
                        }
                    },
                    onSendSms = { destination, message, contactName ->
                        viewModel.executeControlledSms(destination, message, contactName) { composeIntent ->
                            runCatching { context.startActivity(composeIntent) }
                        }
                    },
                    onBackToDashboard = {
                        viewModel.navigateTo(KioskViewModel.ActiveScreen.KIOSK_DASHBOARD)
                    }
                )
            }

            // Default: Color-Coded Employee Kiosk Dashboard
            else -> {
                KioskDashboardScreen(
                    config = policyConfig,
                    uiState = uiState,
                    syncState = syncState,
                    activeAlerts = activeAlerts,
                    unsyncedAuditCount = unsyncedAuditCount,
                    totalAuditCount = totalAuditCount,
                    deviceStatusManager = viewModel.getDeviceStatusManager(),
                    policyManager = viewModel.getPolicyManager(),
                    communicationAuditManager = viewModel.getCommunicationAuditManager(),
                    onMarkExternalIntent = viewModel::markApprovedExternalLaunchWindow,
                    onRefreshTelemetry = { viewModel.refreshAllDeviceTelemetry(force = true) },
                    onLaunchApprovedApp = viewModel::launchApprovedAppFromKiosk,
                    onOpenApprovedAppInfo = viewModel::openApprovedAppInfoFromKiosk,
                    appCacheClearEvents = appCacheClearEvents,
                    onClearApprovedAppCache = { act, app -> viewModel.clearApprovedAppCache(act, app, "EMPLOYEE_USER") },
                    onInitiateManagedComm = { rawNum, commType ->
                        if (commType == "SMS") {
                            viewModel.executeControlledSms(rawNum, "Official company message.") { intent ->
                                runCatching { context.startActivity(intent) }
                            }
                        } else {
                            viewModel.executeControlledCall(rawNum) { intent ->
                                runCatching { context.startActivity(intent) }
                            }
                        }
                    },
                    onOpenCommunicationsHub = { initialTab ->
                        viewModel.openCommunicationsHub(initialTab = initialTab)
                    },
                    onExecuteOrBlockFunction = viewModel::recordFunctionActionOrBlocked,
                    onOpenDocumentWorkspace = {
                        viewModel.navigateTo(KioskViewModel.ActiveScreen.DOCUMENT_CAMERA_VIEWER)
                    },
                    onOpenSupportDiagnostics = {
                        viewModel.navigateTo(KioskViewModel.ActiveScreen.SUPPORT_DIAGNOSTICS)
                    },
                    onRequestAdminConsole = viewModel::requestOpenAdminLogin
                )
            }
        }

        val pendingRecoveryKey = uiState.oneTimeEnrollmentRecoveryKey
        if (!pendingRecoveryKey.isNullOrBlank()) {
            RecoveryKeyDisclosureDialog(
                recoveryKey = pendingRecoveryKey,
                deviceId = policyConfig.deviceId,
                onConfirmSaved = viewModel::acknowledgeRecoveryKeySaved
            )
        }

        if (uiState.showAdminLoginModal) {
            AdminAuthenticationDialog(
                onDismiss = viewModel::dismissAdminLoginModal,
                onAuthenticatePassphrase = viewModel::authenticateAdmin,
                onRecoverWithKey = viewModel::recoverAdminAccess
            )
        }

        val banner = uiState.statusBannerMessage
        if (!banner.isNullOrBlank() && uiState.isAdminEnrolled) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(14.dp)
                    .fillMaxWidth()
                    .background(
                        if (uiState.isErrorBanner) StatusAlertCrimson else StatusVerifiedGreen,
                        MaterialTheme.shapes.medium
                    )
                    .clickable { viewModel.clearBanner() }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .testTag("status_feedback_banner")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = banner,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "Dismiss notification",
                        tint = Color.White
                    )
                }
            }
        }
    }
}
