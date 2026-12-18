package com.example.ui

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import android.net.Uri
import com.example.R
import com.example.data.AppCacheClearEventEntity
import com.example.data.AuditEventEntity
import com.example.data.CommunicationAuditEntity
import com.example.data.CompanyContactEntity
import com.example.data.DataUsageEventEntity
import com.example.data.DeviceBaselineEntity
import com.example.data.ItSimRegistrationEntity
import com.example.data.PolicyConfigEntity
import com.example.data.SecurityAlertEntity
import com.example.data.SimEventHistoryEntity
import com.example.data.SimStateSnapshotEntity
import com.example.policy.KioskPolicyManager
import com.example.reporting.PdfReportGenerator
import com.example.telemetry.AppCacheMaintenanceManager
import com.example.telemetry.AppDataUsageManager
import com.example.telemetry.DataUsageManager
import com.example.ui.theme.LocalKioskRoleColors
import com.example.ui.theme.StatusAlertCrimson
import com.example.ui.theme.StatusVerifiedGreen
import com.example.ui.theme.StatusWarningAmber
import com.example.viewmodel.KioskViewModel
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminConsoleScreen(
    config: PolicyConfigEntity,
    uiState: KioskViewModel.UiTransientState,
    allAlerts: List<SecurityAlertEntity>,
    totalAlertCount: Int = allAlerts.size,
    simEvents: List<SimEventHistoryEntity> = emptyList(),
    totalSimEventCount: Int = simEvents.size,
    simSnapshots: List<SimStateSnapshotEntity>,
    dataUsageEvents: List<DataUsageEventEntity> = emptyList(),
    auditEvents: List<AuditEventEntity>,
    totalAuditCount: Int,
    communicationLogs: List<CommunicationAuditEntity>,
    contacts: List<CompanyContactEntity> = emptyList(),
    itRegisteredSims: List<ItSimRegistrationEntity> = emptyList(),
    simReplacements: List<com.example.data.SimReplacementRecordEntity> = emptyList(),
    hardwareInfo: com.example.telemetry.DeviceStatusManager.HardwareIdentityInfo = com.example.telemetry.DeviceStatusManager.HardwareIdentityInfo(
        effectiveSerial = config.manualDeviceSerial.ifBlank { "UNKNOWN" },
        detectedSerial = "UNKNOWN",
        serialSource = if (config.manualDeviceSerial.isNotBlank()) "IT-REGISTERED" else "UNVERIFIED",
        assetTag = config.manualAssetTag.ifBlank { "NOT_ASSIGNED" },
        assetTagSource = if (config.manualAssetTag.isNotBlank()) "IT-REGISTERED" else "UNVERIFIED",
        manufacturer = android.os.Build.MANUFACTURER,
        model = android.os.Build.MODEL,
        hardware = android.os.Build.HARDWARE,
        fingerprint = android.os.Build.FINGERPRINT,
        androidVersion = android.os.Build.VERSION.RELEASE,
        sdkInt = android.os.Build.VERSION.SDK_INT
    ),
    policyManager: KioskPolicyManager,
    onMarkExternalIntent: (Long) -> Unit,
    onSetPosLayer1: (Activity?, Boolean) -> Unit,
    onSetPosLayer2: (Activity?, Boolean) -> Unit,
    onSetPosLayer3: (Activity?, Boolean, Boolean) -> Unit,
    onToggleDarkMode: (Boolean) -> Unit,
    onSelectThemeMode: (String) -> Unit,
    onUpdateMobileDataPolicy: (mode: String, allowPanel: Boolean) -> Unit,
    onUpdateAirplanePolicy: (Boolean) -> Unit,
    onUpdatePolicy: (PolicyConfigEntity, String) -> Unit,
    onAddContact: (displayName: String, primaryNumber: String, secondaryNumber: String, category: String, department: String, notes: String) -> Unit = { _, _, _, _, _, _ -> },
    onUpdateContact: (CompanyContactEntity) -> Unit = {},
    onToggleContactActive: (Long, Boolean) -> Unit = { _, _ -> },
    onDeleteContact: (Long) -> Unit = {},
    onRegisterItSimNumber: (Int, String, String, String) -> Unit = { _, _, _, _ -> },
    onRegisterOrReplaceSim: (Int, String, String, String, String, String, String, String, String) -> Unit = { _, _, _, _, _, _, _, _, _ -> },
    appCacheClearEvents: List<AppCacheClearEventEntity> = emptyList(),
    onClearApprovedAppCache: (Activity?, KioskPolicyManager.InstalledAppItem) -> Unit,
    onClearSelfCache: () -> Unit,
    onOpenSystemCacheOptimization: (Activity?) -> Unit,
    onUpdateDeviceIdentifiers: (String, String) -> Unit = { _, _ -> },
    onToggleAllowManualNumbers: (Boolean) -> Unit = {},
    onUpdateSecurityHoldPolicy: (Boolean, Boolean, Boolean, Boolean, Boolean, String) -> Unit = { _, _, _, _, _, _ -> },
    onUpdateAppUsageFilter: (AppDataUsageManager.PeriodFilter, Int, String, Boolean) -> Unit = { _, _, _, _ -> },
    onTogglePackageApproval: (packageName: String, label: String, approve: Boolean) -> Unit,
    onBumpNoticeVersion: () -> Unit,
    onResolveAlert: (SecurityAlertEntity, String) -> Unit,
    onReviewSimIncident: (SimEventHistoryEntity, String) -> Unit = { _, _ -> },
    onLoadMoreAlerts: () -> Unit = {},
    onLoadMoreSimEvents: () -> Unit = {},
    onOpenCommsAuditTab: () -> Unit,
    onChangeAdminPassword: (String, String, String) -> Unit,
    onStartTemporaryMaintenance: (Activity?, String) -> Unit,
    onReactivatePosKiosk: (Activity?) -> Unit,
    onAdminLogoutExitKiosk: (Activity?) -> Unit,
    onViewEmergencyRecoveryGuide: () -> Unit,
    onRetireDevicePermanently: (Activity?, String, String, Boolean) -> Unit,
    onResetCrashBreaker: () -> Unit,
    onToggleStrictMode: (Boolean) -> Unit,
    onLoadMoreAuditEvents: () -> Unit,
    onGenerateDeviceReport: (Int, Boolean) -> Unit = { _, _ -> },
    onGenerateDeviceAuditReport: () -> Unit = {},
    onGeneratePdfReport: () -> Unit,
    onOpenPdfPreview: () -> Unit = {},
    onSavePdfToUri: (Uri) -> Unit = {},
    onSaveCsvToUri: (Uri) -> Unit = {},
    onShareReport: (Activity, Boolean) -> Unit = { _, _ -> },
    onPrintPdf: (Activity) -> Unit = {},
    onRefreshIntegrity: () -> Unit,
    onLockAndReturnToKiosk: () -> Unit,
    deviceBaseline: DeviceBaselineEntity? = null
) {
    BackHandler(onBack = onLockAndReturnToKiosk)
    val roles = LocalKioskRoleColors.current
    val context = LocalContext.current
    val activity = context as? Activity

    val adminIntentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        onRefreshIntegrity()
    }

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf(
        "POS Shield",
        "Policy",
        "Device & SIM",
        "Apps",
        "Comms Audit",
        "Alerts & SIM",
        "Data Usage",
        "Reports & Diag",
        "Security & Exit"
    )

    // Log COMMUNICATION_AUDIT_ACCESSED whenever IT/HR navigates to the Comms Audit tab (now tab 4)
    LaunchedEffect(selectedTab) {
        if (selectedTab == 4) {
            onOpenCommsAuditTab()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = roles.adminHeaderGradientStart,
                    titleContentColor = Color.White
                ),
                title = {
                    Column {
                        Text(
                            text = "IT Admin • ${config.deviceId}",
                            style = MaterialTheme.typography.titleLarge,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${uiState.activeAdminIdentity} • Theme: ${config.themeMode} • ${uiState.enrollmentMode.title}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFFDE68A),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    Button(
                        onClick = onLockAndReturnToKiosk,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = roles.adminButtonBg,
                            contentColor = roles.adminOnButton
                        ),
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .heightIn(min = 48.dp)
                            .testTag("lock_admin_session_button")
                    ) {
                        Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Keep Kiosk", maxLines = 1)
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            ScrollableTabRow(
                selectedTabIndex = selectedTab,
                edgePadding = 12.dp,
                containerColor = roles.adminContainer,
                contentColor = roles.adminAccent
            ) {
                tabs.forEachIndexed { idx, label ->
                    Tab(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        text = {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1
                            )
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("admin_tab_$idx")
                    )
                }
            }

            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.TopCenter
            ) {
                when (selectedTab) {
                    0 -> AdminPosShieldTab(
                        config = config,
                        uiState = uiState,
                        onToggleLayer1DefaultHome = { enabled -> onSetPosLayer1(activity, enabled) },
                        onToggleLayer2AdminGuard = { enabled -> onSetPosLayer2(activity, enabled) },
                        onToggleLayer3LockTask = { enabled, confirmed ->
                            onSetPosLayer3(activity, enabled, confirmed)
                        },
                        onRequestOsDefaultHome = {
                            onMarkExternalIntent(25_000L)
                            runCatching {
                                adminIntentLauncher.launch(policyManager.buildRequestDefaultHomeIntent())
                            }
                        },
                        onRequestOsDeviceAdmin = {
                            onMarkExternalIntent(25_000L)
                            runCatching {
                                adminIntentLauncher.launch(policyManager.buildActivateDeviceAdminIntent())
                            }
                        },
                        onExitMaintenanceRestoreLayers = { onReactivatePosKiosk(activity) }
                    )

                    1 -> AdminPoliciesAndPosTab(
                        config = config,
                        onToggleDarkMode = onToggleDarkMode,
                        onSelectThemeMode = onSelectThemeMode,
                        onUpdateMobileDataPolicy = onUpdateMobileDataPolicy,
                        onUpdateAirplanePolicy = onUpdateAirplanePolicy,
                        onReactivatePosKiosk = { onReactivatePosKiosk(activity) },
                        onAdminLogoutExitKiosk = { onAdminLogoutExitKiosk(activity) },
                        onUpdatePolicy = onUpdatePolicy,
                        onBumpNoticeVersion = onBumpNoticeVersion,
                        onOpenUsageAccessSettings = {
                            onMarkExternalIntent(25_000L)
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    )

                    2 -> AdminDeviceIdentityTab(
                        config = config,
                        liveSimSlots = uiState.liveSimSlots,
                        itRegisteredSims = itRegisteredSims,
                        simReplacements = simReplacements,
                        hardwareInfo = hardwareInfo,
                        adminIdentity = uiState.activeAdminIdentity,
                        onUpdateDeviceIdentifiers = onUpdateDeviceIdentifiers,
                        onRegisterOrReplaceSim = onRegisterOrReplaceSim,
                        onGenerateDeviceAuditReport = onGenerateDeviceAuditReport
                    )

                    3 -> AdminAppsAllowlistTab(
                        installedApps = uiState.installedApps,
                        posReadiness = uiState.posReadiness,
                        allowInstallWorkflows = config.allowAppInstallWorkflows,
                        cacheClearEvents = appCacheClearEvents,
                        onToggleApp = onTogglePackageApproval,
                        onClearApprovedAppCache = { app -> onClearApprovedAppCache(activity, app) },
                        onClearSelfCache = onClearSelfCache,
                        onOpenSystemCacheOptimization = { onOpenSystemCacheOptimization(activity) },
                        onToggleInstallWorkflows = { allow ->
                            onUpdatePolicy(
                                config.copy(allowAppInstallWorkflows = allow),
                                "Set App Install Workflows = $allow"
                            )
                        }
                    )

                    4 -> AdminCommunicationsAndContactsTab(
                        config = config,
                        logs = communicationLogs,
                        contacts = contacts,
                        itRegisteredSims = itRegisteredSims,
                        liveSimSlots = uiState.liveSimSlots,
                        adminIdentity = uiState.activeAdminIdentity,
                        onToggleAllowManualNumbers = onToggleAllowManualNumbers,
                        onUpdateInternationalPolicy = { allowIntl, homePrefix ->
                            onUpdatePolicy(
                                config.copy(
                                    allowInternationalCalls = allowIntl,
                                    homeCountryDialCode = homePrefix
                                ),
                                "Updated International Call Policy: allow=$allowIntl, homeCode=$homePrefix"
                            )
                        },
                        onAddContact = onAddContact,
                        onUpdateContact = onUpdateContact,
                        onToggleContactActive = onToggleContactActive,
                        onDeleteContact = onDeleteContact,
                        onRegisterItSimNumber = onRegisterItSimNumber
                    )

                    5 -> AdminAlertsAndSimTab(
                        liveSimSlots = uiState.liveSimSlots,
                        alerts = allAlerts,
                        totalAlertCount = totalAlertCount,
                        simEvents = simEvents,
                        totalSimEventCount = totalSimEventCount,
                        simSnapshots = simSnapshots,
                        onRefreshSimHardware = onRefreshIntegrity,
                        onResolveAlert = onResolveAlert,
                        onReviewSimIncident = onReviewSimIncident,
                        onLoadMoreAlerts = onLoadMoreAlerts,
                        onLoadMoreSimEvents = onLoadMoreSimEvents,
                        deviceBaseline = deviceBaseline
                    )

                    6 -> AdminDataUsageTab(
                        config = config,
                        uiState = uiState,
                        dataUsageEvents = dataUsageEvents,
                        onUpdateFilter = onUpdateAppUsageFilter,
                        onUpdateThresholdPolicy = onUpdatePolicy,
                        onOpenUsageAccessSettings = {
                            onMarkExternalIntent(25_000L)
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    )

                    7 -> AdminReportsAndDiagnosticsTab(
                        config = config,
                        uiState = uiState,
                        auditEvents = auditEvents,
                        totalAuditCount = totalAuditCount,
                        onMarkExternalIntent = onMarkExternalIntent,
                        onGenerateDeviceReport = onGenerateDeviceReport,
                        onOpenPdfPreview = onOpenPdfPreview,
                        onSavePdfToUri = onSavePdfToUri,
                        onSaveCsvToUri = onSaveCsvToUri,
                        onShareReport = onShareReport,
                        onPrintPdf = onPrintPdf,
                        onLoadMoreAuditEvents = onLoadMoreAuditEvents,
                        onRefreshIntegrity = onRefreshIntegrity,
                        deviceBaseline = deviceBaseline
                    )

                    8 -> AdminSecurityAndRetirementTab(
                        config = config,
                        crashDiagnostics = uiState.crashDiagnostics,
                        onSelectThemeMode = onSelectThemeMode,
                        onUpdateSecurityHoldPolicy = onUpdateSecurityHoldPolicy,
                        onChangeAdminPassword = onChangeAdminPassword,
                        onStartTemporaryMaintenance = onStartTemporaryMaintenance,
                        onReactivateKioskMode = onReactivatePosKiosk,
                        onViewEmergencyRecoveryGuide = onViewEmergencyRecoveryGuide,
                        onExportFinalPdfBeforeRetire = onGeneratePdfReport,
                        onRetireDevicePermanently = onRetireDevicePermanently,
                        onResetCrashBreaker = onResetCrashBreaker,
                        onToggleStrictMode = onToggleStrictMode
                    )
                }
            }
        }
    }
}

@Composable
private fun AdminPoliciesAndPosTab(
    config: PolicyConfigEntity,
    onToggleDarkMode: (Boolean) -> Unit,
    onSelectThemeMode: (String) -> Unit,
    onUpdateMobileDataPolicy: (String, Boolean) -> Unit,
    onUpdateAirplanePolicy: (Boolean) -> Unit,
    onReactivatePosKiosk: () -> Unit,
    onAdminLogoutExitKiosk: () -> Unit,
    onUpdatePolicy: (PolicyConfigEntity, String) -> Unit,
    onBumpNoticeVersion: () -> Unit,
    onOpenUsageAccessSettings: () -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var deviceIdInput by rememberSaveable(config.deviceId) { mutableStateOf(config.deviceId) }
    var orgInput by rememberSaveable(config.organizationName) { mutableStateOf(config.organizationName) }
    var thresholdGbInput by rememberSaveable(config.monthlyDataThresholdBytes) {
        mutableStateOf(
            String.format(
                Locale.US,
                "%.2f",
                config.monthlyDataThresholdBytes / 1_000_000_000.0
            )
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 760.dp)
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Quick Display Theme Card (DARK Default / LIGHT / SYSTEM)
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, roles.adminBorder, MaterialTheme.shapes.medium),
            colors = CardDefaults.cardColors(containerColor = roles.adminContainer)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = if (config.useDarkTheme) Icons.Filled.DarkMode else Icons.Filled.LightMode,
                            contentDescription = null,
                            tint = roles.adminAccent,
                            modifier = Modifier.size(24.dp)
                        )
                        Column {
                            Text(
                                text = "Theme Mode: ${config.themeMode} (Default: DARK)",
                                style = MaterialTheme.typography.titleMedium,
                                color = roles.adminOnContainer
                            )
                            Text(
                                text = "Persists across reboots without resetting security policies.",
                                style = MaterialTheme.typography.bodySmall,
                                color = roles.adminOnContainer.copy(alpha = 0.85f)
                            )
                        }
                    }
                    Switch(
                        checked = config.useDarkTheme,
                        onCheckedChange = onToggleDarkMode,
                        modifier = Modifier.testTag("admin_dark_mode_switch")
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        PolicyConfigEntity.THEME_DARK to "Dark",
                        PolicyConfigEntity.THEME_LIGHT to "Light",
                        PolicyConfigEntity.THEME_SYSTEM to "System"
                    ).forEach { (modeKey, modeLabel) ->
                        FilterChip(
                            selected = config.themeMode == modeKey,
                            onClick = { onSelectThemeMode(modeKey) },
                            label = { Text(modeLabel) },
                            modifier = Modifier.testTag("policy_theme_chip_$modeKey")
                        )
                    }
                }
            }
        }

        // 2. System UI & Kiosk Session Exit Control (POS Shield layers live in 'POS Shield' tab)
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.5.dp, roles.adminBorder, MaterialTheme.shapes.medium),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "System UI & Kiosk Session Controls",
                    style = MaterialTheme.typography.titleLarge,
                    color = roles.adminAccent
                )
                Text(
                    text = "Configure independent POS Shield security layers (Default Home, Device Admin Guard, and optional Lock Task Mode) in the 'POS Shield' tab.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                PolicySwitchRow(
                    label = "Allow Notification Shade & Quick Settings Pull-Down (Device Owner enforces lock when OFF)",
                    checked = config.allowNotificationShade,
                    tag = "switch_notification_shade"
                ) { allowShade ->
                    onUpdatePolicy(
                        config.copy(allowNotificationShade = allowShade),
                        "Set Allow Notification Shade & Quick Settings = $allowShade"
                    )
                }

                if (!config.isMaintenanceMode && !config.isDeviceRetired) {
                    Button(
                        onClick = onAdminLogoutExitKiosk,
                        colors = ButtonDefaults.buttonColors(containerColor = StatusAlertCrimson),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .testTag("it_admin_logout_exit_kiosk_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("IT Admin Logout & Exit Kiosk", color = Color.White)
                    }
                } else if (config.isMaintenanceMode) {
                    Button(
                        onClick = onReactivatePosKiosk,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = roles.adminButtonBg,
                            contentColor = roles.adminOnButton
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .testTag("reactivate_pos_kiosk_button")
                    ) {
                        Icon(Icons.Filled.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Exit Maintenance & Restore Configured Layers")
                    }
                }
            }
        }

        // 3. Independent Mobile Data Policy Card (Section 4)
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, roles.userFuncBorder, MaterialTheme.shapes.medium),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CellTower, contentDescription = null, tint = roles.userFuncIconAndBadge)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Independent Mobile Data Policy",
                        style = MaterialTheme.typography.titleLarge,
                        color = roles.userFuncIconAndBadge
                    )
                }
                Text(
                    text = "Android 5.0+ restricts apps from silently flipping the cellular radio directly; ShieldKiosk enforces DISALLOW_CONFIG_MOBILE_NETWORKS in Device Owner mode and exposes Android 10+'s narrow Internet Connectivity panel only when permitted below.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        PolicyConfigEntity.MOBILE_DATA_ENABLED to "Enabled",
                        PolicyConfigEntity.MOBILE_DATA_DISABLED_BY_POLICY to "Disabled",
                        PolicyConfigEntity.MOBILE_DATA_POLICY_RESTRICTED to "Locked"
                    ).forEach { (mode, label) ->
                        FilterChip(
                            selected = config.mobileDataPolicyMode == mode,
                            onClick = {
                                val keepPanel = if (mode == PolicyConfigEntity.MOBILE_DATA_ENABLED) {
                                    config.allowMobileDataSettings
                                } else {
                                    false
                                }
                                onUpdateMobileDataPolicy(mode, keepPanel)
                            },
                            label = { Text(label) },
                            modifier = Modifier.testTag("mobile_data_mode_$mode")
                        )
                    }
                }

                PolicySwitchRow(
                    label = "Allow Employee Internet / Mobile Data Panel Slice",
                    checked = config.allowMobileDataSettings &&
                        config.mobileDataPolicyMode == PolicyConfigEntity.MOBILE_DATA_ENABLED,
                    tag = "switch_mobile_data_panel"
                ) { allowSlice ->
                    val targetMode = if (allowSlice) {
                        PolicyConfigEntity.MOBILE_DATA_ENABLED
                    } else {
                        config.mobileDataPolicyMode
                    }
                    onUpdateMobileDataPolicy(targetMode, allowSlice)
                }
            }
        }

        // 4. Daily Utilities Policy Toggles (Emerald Group)
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, roles.utilityBorder, MaterialTheme.shapes.medium),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Daily Utilities (Green Buttons)",
                    style = MaterialTheme.typography.titleLarge,
                    color = roles.utilityIconAndBadge
                )
                PolicySwitchRow("Allow Calls (Managed Kiosk Dial Pad)", config.allowPhoneCalls, "switch_calls") {
                    onUpdatePolicy(config.copy(allowPhoneCalls = it), "Set Allow Calls = $it")
                }
                PolicySwitchRow("Allow Messages (Managed SMS Pad)", config.allowSmsMessaging, "switch_sms") {
                    onUpdatePolicy(config.copy(allowSmsMessaging = it), "Set Allow Messages = $it")
                }
                PolicySwitchRow("Allow Calculator", config.allowCalculator, "switch_calculator") {
                    onUpdatePolicy(config.copy(allowCalculator = it), "Set Allow Calculator = $it")
                }
                PolicySwitchRow("Allow Calendar", config.allowCalendar, "switch_calendar") {
                    onUpdatePolicy(config.copy(allowCalendar = it), "Set Allow Calendar = $it")
                }
                PolicySwitchRow("Allow Alarm & Shift Timer", config.allowAlarm, "switch_alarm") {
                    onUpdatePolicy(config.copy(allowAlarm = it), "Set Allow Alarm = $it")
                }
            }
        }

        // 5. User Device Functions Policy Toggles (Cobalt Blue Group)
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, roles.userFuncBorder, MaterialTheme.shapes.medium),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "User Device Functions (Blue Buttons)",
                    style = MaterialTheme.typography.titleLarge,
                    color = roles.userFuncIconAndBadge
                )
                PolicySwitchRow("Allow Wi-Fi Picker Slice", config.allowWifiSettings, "switch_wifi") {
                    onUpdatePolicy(config.copy(allowWifiSettings = it), "Set Allow Wi-Fi = $it")
                }
                PolicySwitchRow("Allow Bluetooth", config.allowBluetooth, "switch_bluetooth") {
                    onUpdatePolicy(config.copy(allowBluetooth = it), "Set Allow Bluetooth = $it")
                }
                PolicySwitchRow("Allow Document Camera", config.allowCamera, "switch_camera") {
                    onUpdatePolicy(config.copy(allowCamera = it), "Set Allow Camera = $it")
                }
                PolicySwitchRow("Allow Photo Viewer", config.allowGalleryViewer, "switch_viewer") {
                    onUpdatePolicy(config.copy(allowGalleryViewer = it), "Set Allow Photo Viewer = $it")
                }
                PolicySwitchRow("Allow Mic & Speaker Check", config.allowAudioSpeakerTest, "switch_audio") {
                    onUpdatePolicy(config.copy(allowAudioSpeakerTest = it), "Set Allow Mic/Speaker = $it")
                }
                PolicySwitchRow("Allow Airplane Mode Settings", config.allowAirplaneModeSettings, "switch_airplane") {
                    onUpdateAirplanePolicy(it)
                }
                PolicySwitchRow("Allow Mobile Hotspot", config.allowHotspotSettings, "switch_hotspot") {
                    onUpdatePolicy(config.copy(allowHotspotSettings = it), "Set Allow Hotspot = $it")
                }
            }
        }

        // 6. Device ID, Data Cap & Emergency Restricted State
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Device ID, Data Cap & Compliance",
                    style = MaterialTheme.typography.titleLarge,
                    color = roles.adminAccent
                )
                PolicySwitchRow(
                    label = "Emergency Restricted Lockdown",
                    checked = config.isRestrictedState,
                    tag = "toggle_restricted_state_switch"
                ) { enabled ->
                    onUpdatePolicy(
                        config.copy(isRestrictedState = enabled),
                        if (enabled) "Enabled Emergency Restricted State" else "Cleared Restricted State"
                    )
                }

                OutlinedTextField(
                    value = deviceIdInput,
                    onValueChange = { deviceIdInput = it },
                    label = { Text("Device ID") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("admin_device_id_input")
                )
                OutlinedTextField(
                    value = orgInput,
                    onValueChange = { orgInput = it },
                    label = { Text("Company Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = thresholdGbInput,
                    onValueChange = { thresholdGbInput = it },
                    label = { Text("Monthly Data Cap (GB)") },
                    supportingText = { Text("Warning at ${config.warningPercent}% (1 GB = 1,000,000,000 B)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("admin_threshold_gb_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val parsedGb = thresholdGbInput.toDoubleOrNull()
                            if (parsedGb != null && parsedGb >= 0.05 && deviceIdInput.isNotBlank()) {
                                val newBytes = (parsedGb * DataUsageManager.ONE_DECIMAL_GB).toLong()
                                onUpdatePolicy(
                                    config.copy(
                                        deviceId = deviceIdInput.trim().uppercase(),
                                        organizationName = orgInput.trim().ifBlank { config.organizationName },
                                        monthlyDataThresholdBytes = newBytes
                                    ),
                                    "Updated ID=${deviceIdInput.trim().uppercase()} & Cap=${DataUsageManager.formatDecimalBytes(newBytes)}"
                                )
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = roles.adminButtonBg,
                            contentColor = roles.adminOnButton
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("save_identity_threshold_button")
                    ) {
                        Text("Save Settings", maxLines = 1)
                    }

                    OutlinedButton(
                        onClick = onOpenUsageAccessSettings,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("open_usage_access_button")
                    ) {
                        Text("OS Usage Access", maxLines = 1)
                    }
                }

                OutlinedButton(
                    onClick = onBumpNoticeVersion,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("bump_notice_version_button")
                ) {
                    Text("Require Fresh Terms Consent (v${config.requiredNoticeVersion + 1})")
                }
            }
        }
    }
}

@Composable
private fun PolicySwitchRow(
    label: String,
    checked: Boolean,
    tag: String,
    onChanged: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onChanged,
            modifier = Modifier.testTag(tag)
        )
    }
    HorizontalDivider()
}

@Composable
private fun AdminAppsAllowlistTab(
    installedApps: List<KioskPolicyManager.InstalledAppItem>,
    posReadiness: KioskPolicyManager.PosLockdownReadiness,
    allowInstallWorkflows: Boolean,
    cacheClearEvents: List<AppCacheClearEventEntity> = emptyList(),
    onToggleApp: (String, String, Boolean) -> Unit,
    onClearApprovedAppCache: (KioskPolicyManager.InstalledAppItem) -> Unit,
    onClearSelfCache: () -> Unit,
    onOpenSystemCacheOptimization: () -> Unit,
    onToggleInstallWorkflows: (Boolean) -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val filteredApps = installedApps.filter { app ->
        val q = searchQuery.trim().lowercase()
        q.isEmpty() ||
            app.label.lowercase().contains(q) ||
            app.packageName.lowercase().contains(q)
    }
    val latestCacheByPkg = cacheClearEvents
        .groupBy { it.packageName }
        .mapValues { (_, list) ->
            list.maxWithOrNull(
                compareBy<AppCacheClearEventEntity> { it.completedAtMs.coerceAtLeast(it.initiatedAtMs) }
                    .thenBy { it.id }
            )
        }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 760.dp)
            .padding(14.dp)
            .testTag("admin_apps_allowlist_lazy_list"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Approved Apps, Cache Optimization & LockTask",
                        style = MaterialTheme.typography.titleLarge,
                        color = roles.adminAccent
                    )
                    Text(
                        text = "Approve installed business and utility apps by their actual installed package identifier, and optimize memory by clearing cache with full UTC/local timestamp logging. Approved apps can also have cache cleared directly from the Kiosk Dashboard without IT login.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onClearSelfCache,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("admin_clear_self_cache_btn")
                        ) {
                            Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Clear Kiosk Cache", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = onOpenSystemCacheOptimization,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("admin_open_system_cache_btn")
                        ) {
                            Text("OS Storage Cache", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text("Search installed apps or package name") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("admin_apps_search_input")
                    )
                    PolicySwitchRow(
                        label = "Allow Managed App Install Workflows",
                        checked = allowInstallWorkflows,
                        tag = "switch_app_installs",
                        onChanged = onToggleInstallWorkflows
                    )
                }
            }
        }

        if (cacheClearEvents.isNotEmpty()) {
            item(key = "cache_clear_history_card") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, roles.adminBorder, MaterialTheme.shapes.medium)
                        .testTag("admin_cache_history_card"),
                    colors = CardDefaults.cardColors(containerColor = roles.adminContainer)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Timestamped Cache Optimization History (${cacheClearEvents.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = roles.adminOnContainer
                        )
                        cacheClearEvents.take(8).forEach { ev ->
                            val ts = if (ev.completedAtMs > 0L) ev.completedAtMs else ev.initiatedAtMs
                            val deltaLabel = if (ev.bytesFreed > 0L) {
                                " • Freed ${DataUsageManager.formatDecimalBytes(ev.bytesFreed)}"
                            } else {
                                ""
                            }
                            Text(
                                text = "• [${PdfReportGenerator.formatFullTimestamp(ts)}] ${ev.appDisplayName} (${ev.verificationStatus}$deltaLabel) — by ${ev.actorIdentity}",
                                style = MaterialTheme.typography.labelSmall,
                                color = roles.adminOnContainer
                            )
                        }
                    }
                }
            }
        }

        items(filteredApps, key = { it.packageName }) { app ->
            val lastClear = latestCacheByPkg[app.packageName]
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(text = app.label, style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = app.packageName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val warning = app.lockTaskCompatibilityWarning
                            if (warning != null) {
                                Text(
                                    text = "WARNING: $warning",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StatusWarningAmber,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.testTag("app_compat_warning_${app.packageName}")
                                )
                            } else {
                                Text(
                                    text = "Installed & LockTask Compatible",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StatusVerifiedGreen
                                )
                            }
                            if (lastClear != null) {
                                Text(
                                    text = AppCacheMaintenanceManager.formatCacheMaintenanceStatusLabel(
                                        event = lastClear,
                                        timestampFormatter = PdfReportGenerator::formatFullTimestamp
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (AppCacheMaintenanceManager.isVerifiedCacheClear(lastClear)) {
                                        StatusVerifiedGreen
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.testTag("admin_last_cache_clear_${app.packageName}")
                                )
                            }
                        }
                        Switch(
                            checked = app.isApprovedByIt,
                            onCheckedChange = { approve ->
                                onToggleApp(app.packageName, app.label, approve)
                            },
                            modifier = Modifier.testTag("toggle_pkg_${app.packageName}")
                        )
                    }
                    if (app.isApprovedByIt) {
                        OutlinedButton(
                            onClick = { onClearApprovedAppCache(app) },
                            modifier = Modifier
                                .heightIn(min = 40.dp)
                                .testTag("admin_clear_cache_${app.packageName}")
                        ) {
                            Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Clear App Cache (Timestamped)", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

