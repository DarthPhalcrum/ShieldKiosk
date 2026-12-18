package com.example.ui

import android.Manifest
import android.app.Activity
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.AirplanemodeActive
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.asImageBitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.Bitmap
import android.graphics.Canvas
import com.example.ui.components.KioskStatusBadge
import com.example.ui.components.KioskSpacing
import com.example.ui.components.ResponsiveLabelValueRow
import com.example.ui.components.ResponsiveTwoColumnOrStacked
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.AppCacheClearEventEntity
import com.example.data.PolicyConfigEntity
import com.example.data.SecurityAlertEntity
import com.example.policy.KioskPolicyManager
import com.example.reporting.PdfReportGenerator
import com.example.sync.OfflineSyncEngine
import com.example.telemetry.AppCacheMaintenanceManager
import com.example.telemetry.CommunicationAuditManager
import com.example.telemetry.DataUsageManager
import com.example.telemetry.DeviceStatusManager
import com.example.ui.theme.LocalKioskRoleColors
import com.example.ui.theme.StatusAlertCrimson
import com.example.ui.theme.StatusVerifiedGreen
import com.example.ui.theme.StatusWarningAmber
import com.example.viewmodel.KioskViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * WHAT THIS FILE DOES (EXPLAINED FOR A BEGINNER):
 * Imagine the home screen of a bank payment terminal or delivery scanner: every button is sorted
 * into **three clear color families** (plus icons and text badges for colorblind accessibility!)
 * so employees never confuse everyday tools with IT Administrator controls:
 * 1. **Emerald Green = Daily Utilities** (`Calls`, `Messages`, `Calculator`, `Calendar`, `Alarm`).
 *    Tapping `Calls` or `Messages` opens `KioskManagedCommunicationDialog` first so ShieldKiosk
 *    checks Domestic vs. International policy and logs lawful SIM/number metadata!
 * 2. **Cobalt Blue = User Device Functions** (`Wi-Fi`, `Mobile Data`, `Bluetooth`, `Camera & Docs`,
 *    `Photo Viewer`, `Mic & Speaker`, `Airplane Mode`, `Hotspot`).
 * 3. **Amber Gold = IT Admin & Dedicated Kiosk Shield** (`POS Lockdown Shield`, `IT Admin Console`).
 *
 * VERSION 2 FIXES INCLUDED HERE:
 * - Independent **Mobile Data** tile (`func_mobile_data`) showing live cellular radio status and
 *   opening Android's narrow Internet Connectivity slice ONLY when IT policy allows.
 * - Foreground `Activity` launch of approved external apps (`onLaunchApprovedApp(activity, app)`)
 *   so approved apps open cleanly inside LockTask mode without getting blocked by Android 14–16!
 * - Responsive, non-clipping cards (`heightIn(min = 72.dp)`, max 2 lines where needed) so labels
 *   never get cut off even when Android's font size is turned up.
 */

@Composable
fun KioskDashboardScreen(
    config: PolicyConfigEntity,
    uiState: KioskViewModel.UiTransientState,
    syncState: OfflineSyncEngine.SyncQueueState,
    activeAlerts: List<SecurityAlertEntity>,
    unsyncedAuditCount: Int,
    totalAuditCount: Int,
    deviceStatusManager: DeviceStatusManager,
    policyManager: KioskPolicyManager,
    communicationAuditManager: CommunicationAuditManager,
    onMarkExternalIntent: (Long) -> Unit,
    onRefreshTelemetry: () -> Unit,
    onLaunchApprovedApp: (Activity?, KioskPolicyManager.InstalledAppItem) -> Unit,
    onOpenApprovedAppInfo: (Activity?, KioskPolicyManager.InstalledAppItem) -> Unit,
    appCacheClearEvents: List<AppCacheClearEventEntity> = emptyList(),
    onClearApprovedAppCache: (Activity?, KioskPolicyManager.InstalledAppItem) -> Unit,
    onInitiateManagedComm: (rawNumber: String, commType: String) -> Unit,
    onOpenCommunicationsHub: (initialTab: Int) -> Unit = {},
    onExecuteOrBlockFunction: (String, Boolean, Boolean, () -> Unit) -> Unit,
    onOpenDocumentWorkspace: () -> Unit,
    onOpenSupportDiagnostics: () -> Unit,
    onRequestAdminConsole: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val roles = LocalKioskRoleColors.current

    // Block exit via Back button when Layer 1 (Default Home) or Layer 3 (LockTask) is active
    BackHandler(
        enabled = (config.posLayer1DefaultHomeEnabled || config.posLayer3LockTaskEnabled) &&
            !config.isMaintenanceMode &&
            !config.isDeviceRetired
    ) {
        /* Root kiosk workspace stays pinned */
    }

    var activeUtilityModal by rememberSaveable { mutableStateOf<BuiltInUtilityType?>(null) }
    var activeManagedCommType by rememberSaveable { mutableStateOf<String?>(null) } // "CALL" or "SMS"

    var currentClockMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            currentClockMs = System.currentTimeMillis()
            delay(15_000L)
        }
    }

    val systemIntentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        onRefreshTelemetry()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        onRefreshTelemetry()
    }

    val telemetry = uiState.liveTelemetry
    val primarySim = uiState.liveSimSlots.firstOrNull { it.isSimPresent } ?: uiState.liveSimSlots.firstOrNull()
    val dataEval = uiState.dataEvaluation
    val posReadiness = uiState.posReadiness

    val mobileDataUserAllowed =
        config.mobileDataPolicyMode == PolicyConfigEntity.MOBILE_DATA_ENABLED &&
            config.allowMobileDataSettings &&
            !config.isRestrictedState &&
            !config.isDeviceRetired

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 880.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp)
                    .testTag("dashboard_main_column"),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                DashboardHeroHeader(
                    config = config,
                    clockMs = currentClockMs,
                    isOnline = syncState.isDeviceOnline,
                    transportLabel = syncState.activeTransportLabel,
                    posReadiness = posReadiness,
                    onRefresh = onRefreshTelemetry
                )

                ColorSchemeLegendStrip()

                EmployeeDeviceIdentityCard(
                    config = config,
                    primarySlot = primarySim,
                    telemetry = telemetry
                )

                if (config.isDeviceRetired) {
                    AlertBannerCard(
                        title = "DEVICE PERMANENTLY RETIRED (DECOMMISSIONED)",
                        body = "All kiosk locks, Home launcher overrides, and enterprise policies have been lifted by IT.",
                        isCritical = false
                    )
                } else if (config.isMaintenanceMode) {
                    AlertBannerCard(
                        title = "TEMPORARY IT MAINTENANCE MODE ACTIVE",
                        body = "Kiosk LockTask & Home enforcement are paused while IT services this device. Re-activate in IT Admin Console when finished.",
                        isCritical = true
                    )
                }

                if (uiState.crashDiagnostics?.isCrashLoopPaused == true) {
                    AlertBannerCard(
                        title = "CRASH-LOOP SAFETY BREAKER ACTIVE",
                        body = "Auto-lock paused after ${uiState.crashDiagnostics.recentCrashCountInWindow} crashes in 60s. Inspect & reset inside IT Admin Console -> Security & Exit.",
                        isCritical = true
                    )
                }

                PosLockdownBannerCard(
                    config = config,
                    posReadiness = posReadiness,
                    onSetDefaultHome = {
                        onMarkExternalIntent(25_000L)
                        runCatching {
                            systemIntentLauncher.launch(policyManager.buildRequestDefaultHomeIntent())
                        }
                    },
                    onEnableUninstallGuard = {
                        onMarkExternalIntent(25_000L)
                        runCatching {
                            systemIntentLauncher.launch(policyManager.buildActivateDeviceAdminIntent())
                        }
                    }
                )

                if (config.isRestrictedState) {
                    AlertBannerCard(
                        title = "IT RESTRICTED LOCKDOWN ACTIVE",
                        body = "Optional apps and device functions are temporarily suspended by IT.",
                        isCritical = true
                    )
                }

                activeAlerts.forEach { alert ->
                    AlertBannerCard(
                        title = "${alert.title} (IT Review)",
                        body = alert.details,
                        isCritical = alert.severity == "CRITICAL"
                    )
                }

                // ==================== 1. DAILY UTILITIES (EMERALD GREEN FAMILY) ====================
                RoleSectionHeader(
                    title = stringResource(R.string.section_daily_utilities),
                    badgeText = "UTILITIES",
                    accentColor = roles.utilityIconAndBadge
                )

                val callsSubtitle = if (config.allowInternationalCalls) {
                    "Dom & Intl Logged"
                } else {
                    "Domestic (${config.homeCountryDialCode})"
                }

                val dailyUtilities = listOf(
                    RoleTileSpec(
                        tag = "util_calls",
                        title = "Calls",
                        subtitle = callsSubtitle,
                        icon = Icons.Filled.Call,
                        allowed = config.allowPhoneCalls && !config.isRestrictedState && !config.isDeviceRetired,
                        opensExternal = false
                    ) {
                        onOpenCommunicationsHub(1) // Open Make a Call tab
                    },
                    RoleTileSpec(
                        tag = "util_messages",
                        title = "Messages",
                        subtitle = if (config.allowInternationalCalls) "SMS Logged" else "Domestic SMS",
                        icon = Icons.AutoMirrored.Filled.Message,
                        allowed = config.allowSmsMessaging && !config.isRestrictedState && !config.isDeviceRetired,
                        opensExternal = false
                    ) {
                        onOpenCommunicationsHub(2) // Open Send SMS tab
                    },
                    RoleTileSpec(
                        tag = "util_contacts",
                        title = "Contacts",
                        subtitle = "Company Directory",
                        icon = Icons.Filled.Contacts,
                        allowed = (config.allowPhoneCalls || config.allowSmsMessaging) && !config.isRestrictedState && !config.isDeviceRetired,
                        opensExternal = false
                    ) {
                        onOpenCommunicationsHub(0) // Open Company Contacts tab
                    },
                    RoleTileSpec(
                        tag = "util_calculator",
                        title = "Calculator",
                        subtitle = "Quick Math",
                        icon = Icons.Filled.Calculate,
                        allowed = config.allowCalculator && !config.isRestrictedState && !config.isDeviceRetired,
                        opensExternal = false
                    ) {
                        activeUtilityModal = BuiltInUtilityType.CALCULATOR
                    },
                    RoleTileSpec(
                        tag = "util_calendar",
                        title = "Calendar",
                        subtitle = "Month & Dates",
                        icon = Icons.Filled.CalendarMonth,
                        allowed = config.allowCalendar && !config.isRestrictedState && !config.isDeviceRetired,
                        opensExternal = false
                    ) {
                        activeUtilityModal = BuiltInUtilityType.CALENDAR
                    },
                    RoleTileSpec(
                        tag = "util_alarm",
                        title = "Alarm",
                        subtitle = "Shift Timer",
                        icon = Icons.Filled.Alarm,
                        allowed = config.allowAlarm && !config.isRestrictedState && !config.isDeviceRetired,
                        opensExternal = false
                    ) {
                        activeUtilityModal = BuiltInUtilityType.ALARM_TIMER
                    }
                )

                AdaptiveRoleGrid(
                    items = dailyUtilities,
                    containerColor = roles.utilityContainer,
                    borderColor = roles.utilityBorder,
                    accentColor = roles.utilityIconAndBadge,
                    textColor = roles.utilityOnContainer,
                    compactColumnsOnPhone = true,
                    onTileClick = { spec ->
                        onExecuteOrBlockFunction(spec.title, spec.allowed, spec.opensExternal, spec.action)
                    }
                )

                // ==================== 2. USER DEVICE FUNCTIONS (COBALT BLUE FAMILY) ====================
                RoleSectionHeader(
                    title = stringResource(R.string.section_device_functions),
                    badgeText = "USER FUNCTIONS",
                    accentColor = roles.userFuncIconAndBadge
                )

                val mobileDataSubtitle = when (config.mobileDataPolicyMode) {
                    PolicyConfigEntity.MOBILE_DATA_DISABLED_BY_POLICY -> "Disabled by IT"
                    PolicyConfigEntity.MOBILE_DATA_POLICY_RESTRICTED -> "Locked by Policy"
                    else -> telemetry?.mobileDataStatusLabel ?: "Cellular"
                }

                val userFunctions = listOf(
                    RoleTileSpec(
                        tag = "func_wifi",
                        title = "Wi-Fi",
                        subtitle = telemetry?.wifiNetworkNameLabel ?: "Network",
                        icon = Icons.Filled.Wifi,
                        allowed = config.allowWifiSettings && !config.isRestrictedState && !config.isDeviceRetired,
                        opensExternal = true
                    ) {
                        runCatching { context.startActivity(deviceStatusManager.buildWifiSettingsIntent()) }
                    },
                    RoleTileSpec(
                        tag = "func_mobile_data",
                        title = "Mobile Data",
                        subtitle = mobileDataSubtitle,
                        icon = Icons.Filled.CellTower,
                        allowed = mobileDataUserAllowed,
                        opensExternal = true
                    ) {
                        runCatching { context.startActivity(deviceStatusManager.buildMobileDataSettingsIntent()) }
                    },
                    RoleTileSpec(
                        tag = "func_bluetooth",
                        title = "Bluetooth",
                        subtitle = if (telemetry?.bluetoothEnabled == true) "Enabled" else "Disabled",
                        icon = Icons.Filled.Bluetooth,
                        allowed = config.allowBluetooth && !config.isRestrictedState && !config.isDeviceRetired,
                        opensExternal = true
                    ) {
                        runCatching { context.startActivity(deviceStatusManager.buildBluetoothSettingsIntent()) }
                    },
                    RoleTileSpec(
                        tag = "func_camera_docs",
                        title = "Camera & Docs",
                        subtitle = "${uiState.capturedDocuments.size} saved",
                        icon = Icons.Filled.CameraAlt,
                        allowed = config.allowCamera && !config.isRestrictedState && !config.isDeviceRetired,
                        opensExternal = false
                    ) {
                        onOpenDocumentWorkspace()
                    },
                    RoleTileSpec(
                        tag = "func_photo_viewer",
                        title = "Photo Viewer",
                        subtitle = "Approved Media",
                        icon = Icons.Filled.PhotoLibrary,
                        allowed = config.allowGalleryViewer && !config.isRestrictedState && !config.isDeviceRetired,
                        opensExternal = false
                    ) {
                        onOpenDocumentWorkspace()
                    },
                    RoleTileSpec(
                        tag = "func_audio_speaker",
                        title = "Mic & Speaker",
                        subtitle = "Audio Check",
                        icon = Icons.Filled.VolumeUp,
                        allowed = config.allowAudioSpeakerTest && !config.isRestrictedState && !config.isDeviceRetired,
                        opensExternal = false
                    ) {
                        onOpenDocumentWorkspace()
                    },
                    RoleTileSpec(
                        tag = "func_airplane",
                        title = "Airplane Mode",
                        subtitle = if (telemetry?.isAirplaneModeOn == true) "ON" else "OFF",
                        icon = Icons.Filled.AirplanemodeActive,
                        allowed = config.allowAirplaneModeSettings && !config.isRestrictedState && !config.isDeviceRetired,
                        opensExternal = true
                    ) {
                        runCatching { context.startActivity(deviceStatusManager.buildAirplaneSettingsIntent()) }
                    },
                    RoleTileSpec(
                        tag = "func_hotspot",
                        title = "Hotspot",
                        subtitle = if (telemetry?.isHotspotLikelyActive == true) "Active" else "Inactive",
                        icon = Icons.Filled.WifiTethering,
                        allowed = config.allowHotspotSettings && !config.isRestrictedState && !config.isDeviceRetired,
                        opensExternal = true
                    ) {
                        runCatching { context.startActivity(deviceStatusManager.buildHotspotSettingsIntent()) }
                    }
                )

                AdaptiveRoleGrid(
                    items = userFunctions,
                    containerColor = roles.userFuncContainer,
                    borderColor = roles.userFuncBorder,
                    accentColor = roles.userFuncIconAndBadge,
                    textColor = roles.userFuncOnContainer,
                    compactColumnsOnPhone = true,
                    onTileClick = { spec ->
                        onExecuteOrBlockFunction(spec.title, spec.allowed, spec.opensExternal, spec.action)
                    }
                )

                // ==================== 3. DEVICE STATUS & DATA METER ====================
                SectionHeaderTitle(stringResource(R.string.section_device_status))

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("device_status_card"),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val simSummaryText = if (uiState.liveSimSlots.isEmpty()) {
                            "Checking SIM slots..."
                        } else {
                            uiState.liveSimSlots.joinToString(" • ") { slot ->
                                if (slot.isSimPresent) {
                                    "${slot.slotLabel}: ${slot.simStateLabel} (${slot.telecomProviderCategory})"
                                } else {
                                    "${slot.slotLabel}: ${slot.slotAvailability}"
                                }
                            }
                        }
                        StatusKeyValueRow(
                            icon = Icons.Filled.SimCard,
                            label = "SIM Slots (${uiState.liveSimSlots.size.coerceAtLeast(1)})",
                            value = simSummaryText
                        )
                        StatusKeyValueRow(
                            icon = Icons.Filled.CellTower,
                            label = "Mobile Data Status & Policy",
                            value = "${telemetry?.mobileDataStatusLabel ?: "Checking..."} • Policy: ${config.mobileDataPolicyMode}"
                        )
                        StatusKeyValueRow(
                            icon = Icons.Filled.BatteryStd,
                            label = "Battery & Device",
                            value = buildString {
                                val pct = telemetry?.batteryPercent ?: -1
                                append(if (pct >= 0) "$pct%" else "Unavailable")
                                if (telemetry?.isCharging == true) append(" (Charging)")
                                append(" • ${telemetry?.manufacturerAndModel ?: ""}")
                            }
                        )

                        val usedBytes = dataEval?.monthlyBytesUsed ?: 0L
                        val limitBytes = config.monthlyDataThresholdBytes.coerceAtLeast(1L)
                        val progress = (usedBytes.toFloat() / limitBytes.toFloat()).coerceIn(0f, 1f)

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small)
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Filled.DataUsage,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("Monthly Data", style = MaterialTheme.typography.titleSmall)
                                }
                                Text(
                                    text = "${DataUsageManager.formatDecimalBytes(usedBytes)} / ${DataUsageManager.formatDecimalBytes(limitBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(7.dp)
                                    .clip(MaterialTheme.shapes.small),
                                color = when {
                                    progress >= (config.criticalDataPercent / 100f) -> StatusAlertCrimson
                                    progress >= (config.warningPercent / 100f) -> StatusWarningAmber
                                    else -> StatusVerifiedGreen
                                }
                            )
                            Text(
                                text = dataEval?.status?.displayLabel ?: "Within Threshold",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        StatusKeyValueRow(
                            icon = Icons.Filled.CloudOff,
                            label = "Local Audit Queue",
                            value = "$unsyncedAuditCount unverified / $totalAuditCount total events"
                        )

                        OutlinedButton(
                            onClick = {
                                onMarkExternalIntent(15_000L)
                                val perms = buildList {
                                    add(Manifest.permission.READ_PHONE_STATE)
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                        add(Manifest.permission.READ_PHONE_NUMBERS)
                                    }
                                    add(Manifest.permission.ACCESS_COARSE_LOCATION)
                                    add(Manifest.permission.ACCESS_FINE_LOCATION)
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                        add(Manifest.permission.BLUETOOTH_CONNECT)
                                    }
                                }.toTypedArray()
                                permissionLauncher.launch(perms)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("grant_telemetry_permissions_button")
                        ) {
                            Text("Grant SIM / Wi-Fi / Bluetooth Permissions", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }

                // ==================== 4. APPROVED EXTERNAL APPS ====================
                // Never show uninstalled or LockTask-incompatible apps as working buttons!
                val launchableApprovedApps = uiState.installedApps.filter { app ->
                    app.isApprovedByIt &&
                        app.isInstalled &&
                        app.isLaunchable &&
                        (!config.posLayer3LockTaskEnabled || app.isCompatibleWithLockTask)
                }
                val hiddenIncompatibleCount = uiState.installedApps.count { app ->
                    app.isApprovedByIt && app.isInstalled && config.posLayer3LockTaskEnabled && !app.isCompatibleWithLockTask
                }

                if (launchableApprovedApps.isNotEmpty() || hiddenIncompatibleCount > 0) {
                    var selectedAppCategory by rememberSaveable { mutableStateOf("All") }
                    val appCategories = remember(launchableApprovedApps) {
                        val cats = launchableApprovedApps.map { it.category }.filter { it.isNotBlank() }.toSet().sorted()
                        listOf("All") + cats
                    }
                    val displayedApprovedApps = launchableApprovedApps.filter { app ->
                        selectedAppCategory == "All" || app.category.equals(selectedAppCategory, ignoreCase = true)
                    }

                    SectionHeaderTitle(stringResource(R.string.section_approved_apps))
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("approved_apps_card"),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (hiddenIncompatibleCount > 0) {
                                Text(
                                    text = "$hiddenIncompatibleCount approved app(s) declare lockTaskMode=\"never\" and are hidden while Layer 3 Lock Task is ON (inspect in IT Admin -> Apps).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = StatusWarningAmber
                                )
                            }

                            if (appCategories.size > 2) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    appCategories.forEach { cat ->
                                        FilterChip(
                                            selected = selectedAppCategory == cat,
                                            onClick = { selectedAppCategory = cat },
                                            label = { Text(cat) },
                                            modifier = Modifier.testTag("app_cat_chip_$cat")
                                        )
                                    }
                                }
                            }

                            val latestCacheClearByPkg = remember(appCacheClearEvents) {
                                appCacheClearEvents.groupBy { it.packageName }
                                    .mapValues { (_, list) ->
                                        list.maxWithOrNull(
                                            compareBy<AppCacheClearEventEntity> { it.completedAtMs.coerceAtLeast(it.initiatedAtMs) }
                                                .thenBy { it.id }
                                        )
                                    }
                            }
                            displayedApprovedApps.forEach { appItem ->
                                RichApprovedAppCard(
                                    appItem = appItem,
                                    lastCacheClearEvent = latestCacheClearByPkg[appItem.packageName],
                                    onLaunch = { onLaunchApprovedApp(activity, appItem) },
                                    onOpenAppInfo = { onOpenApprovedAppInfo(activity, appItem) },
                                    onClearCache = { onClearApprovedAppCache(activity, appItem) }
                                )
                            }
                        }
                    }
                }

                // ==================== 5. IT SUPPORT & ADMIN (AMBER-GOLD AUTHORITY SCHEME) ====================
                RoleSectionHeader(
                    title = stringResource(R.string.section_it_support),
                    badgeText = "IT ADMIN ONLY",
                    accentColor = roles.adminAccent
                )

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.5.dp, roles.adminBorder, MaterialTheme.shapes.medium)
                        .testTag("it_support_card"),
                    colors = CardDefaults.cardColors(containerColor = roles.adminContainer)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                Icons.Filled.SupportAgent,
                                contentDescription = null,
                                tint = roles.adminAccent,
                                modifier = Modifier.size(26.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Station ${config.deviceId} • Theme: ${config.themeMode}",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = roles.adminOnContainer
                                )
                                Text(
                                    text = "IT Admin login required for Policy, Comms Audit, Theme, Maintenance Exit & Device Retirement.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = roles.adminOnContainer.copy(alpha = 0.85f)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = onOpenSupportDiagnostics,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("open_diagnostics_button")
                            ) {
                                Icon(Icons.Filled.Build, contentDescription = null, tint = roles.adminAccent, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.btn_diagnostics),
                                    color = roles.adminOnContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Button(
                                onClick = onRequestAdminConsole,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = roles.adminButtonBg,
                                    contentColor = roles.adminOnButton
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("open_admin_console_button")
                            ) {
                                Icon(Icons.Filled.AdminPanelSettings, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.btn_admin_console),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
            }
        }
    }

    // Managed Kiosk Call & SMS Initiation Pad (International Guard + Permanent Metadata Log)
    val commModalType = activeManagedCommType
    if (commModalType != null) {
        KioskManagedCommunicationDialog(
            communicationType = commModalType,
            config = config,
            commManager = communicationAuditManager,
            primarySimSlotLabel = primarySim?.slotLabel ?: "SIM 1",
            carrierName = primarySim?.carrierName ?: "Unavailable",
            onSubmitNumber = { rawNumber ->
                activeManagedCommType = null
                onInitiateManagedComm(rawNumber, commModalType)
            },
            onDismiss = { activeManagedCommType = null }
        )
    }

    // Built-In Daily Utility Modals (Stay safely inside the locked POS Kiosk window!)
    when (activeUtilityModal) {
        BuiltInUtilityType.CALCULATOR -> {
            KioskCalculatorDialog(
                systemCalculatorIntent = deviceStatusManager.resolveSystemCalculatorIntent(),
                onLaunchExternalApproved = { intent ->
                    onMarkExternalIntent(30_000L)
                    runCatching { context.startActivity(intent) }
                },
                onDismiss = { activeUtilityModal = null }
            )
        }

        BuiltInUtilityType.CALENDAR -> {
            KioskCalendarDialog(
                systemCalendarIntent = deviceStatusManager.resolveSystemCalendarIntent(),
                onLaunchExternalApproved = { intent ->
                    onMarkExternalIntent(30_000L)
                    runCatching { context.startActivity(intent) }
                },
                onDismiss = { activeUtilityModal = null }
            )
        }

        BuiltInUtilityType.ALARM_TIMER -> {
            KioskAlarmTimerDialog(
                systemAlarmIntent = deviceStatusManager.resolveSystemAlarmIntent(),
                onLaunchExternalApproved = { intent ->
                    onMarkExternalIntent(30_000L)
                    runCatching { context.startActivity(intent) }
                },
                onDismiss = { activeUtilityModal = null }
            )
        }

        null -> Unit
    }
}

private data class RoleTileSpec(
    val tag: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val allowed: Boolean,
    val opensExternal: Boolean,
    val action: () -> Unit
)

@Composable
private fun ColorSchemeLegendStrip() {
    val roles = LocalKioskRoleColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small)
            .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        LegendDotItem("Utilities", roles.utilityBorder)
        LegendDotItem("User Functions", roles.userFuncBorder)
        LegendDotItem("IT Admin", roles.adminBorder)
    }
}

@Composable
private fun LegendDotItem(label: String, color: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(9.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun PosLockdownBannerCard(
    config: PolicyConfigEntity,
    posReadiness: KioskPolicyManager.PosLockdownReadiness,
    onSetDefaultHome: () -> Unit,
    onEnableUninstallGuard: () -> Unit
) {
    val roles = LocalKioskRoleColors.current
    if (!posReadiness.isPosKioskEnabledByIt) return

    val needsLayer1OsSelection =
        config.posLayer1DefaultHomeEnabled && !posReadiness.isDefaultHomeSelected
    val needsLayer2OsAdmin =
        config.posLayer2AdminGuardEnabled && !posReadiness.isDeviceAdminActive && !posReadiness.isDeviceOwner
    val allConfiguredSatisfied = posReadiness.areConfiguredLayersSatisfied

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, roles.adminBorder, MaterialTheme.shapes.medium)
            .testTag("pos_lockdown_shield_card"),
        colors = CardDefaults.cardColors(containerColor = roles.adminContainer)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = if (allConfiguredSatisfied) Icons.Filled.CheckCircle else Icons.Filled.Security,
                        contentDescription = null,
                        tint = if (allConfiguredSatisfied) StatusVerifiedGreen else roles.adminAccent,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = when {
                            posReadiness.layer3ConfiguredOn && posReadiness.isScreenPinnedOrLockTask ->
                                "Enterprise LockTask Active (${posReadiness.activeLayerCount}/${posReadiness.configuredLayerCount} Layers)"
                            allConfiguredSatisfied ->
                                "POS Shield Active (${posReadiness.activeLayerCount}/${posReadiness.configuredLayerCount} Configured Layers)"
                            else ->
                                "POS Shield (${posReadiness.activeLayerCount}/${posReadiness.configuredLayerCount} Configured Layers Ready)"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = roles.adminOnContainer
                    )
                }
                Text(
                    text = "IT Managed",
                    style = MaterialTheme.typography.labelSmall,
                    color = roles.adminAccent
                )
            }

            // NOTE: Layer 3 Lock Screen is NEVER shown here on the employee dashboard!
            // It is configured exclusively inside IT Admin -> POS Shield -> Lock Task Configuration.
            if (needsLayer1OsSelection || needsLayer2OsAdmin) {
                Text(
                    text = "Complete OS setup for the IT-enabled protection layers below (optional Layer 3 Lock Task is managed exclusively inside IT Admin -> POS Shield):",
                    style = MaterialTheme.typography.bodySmall,
                    color = roles.adminOnContainer.copy(alpha = 0.88f)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (needsLayer1OsSelection) {
                        PosQuickShieldChip(
                            label = "1. Default Home",
                            icon = Icons.Filled.Home,
                            modifier = Modifier.weight(1f),
                            tag = "pos_chip_default_home",
                            onClick = onSetDefaultHome
                        )
                    }
                    if (needsLayer2OsAdmin) {
                        PosQuickShieldChip(
                            label = "2. Admin Guard",
                            icon = Icons.Filled.Security,
                            modifier = Modifier.weight(1f),
                            tag = "pos_chip_uninstall_guard",
                            onClick = onEnableUninstallGuard
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PosQuickShieldChip(
    label: String,
    icon: ImageVector,
    modifier: Modifier,
    tag: String,
    onClick: () -> Unit
) {
    val roles = LocalKioskRoleColors.current
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .background(roles.adminButtonBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(icon, contentDescription = null, tint = roles.adminOnButton, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = roles.adminOnButton,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AdaptiveRoleGrid(
    items: List<RoleTileSpec>,
    containerColor: Color,
    borderColor: Color,
    accentColor: Color,
    textColor: Color,
    compactColumnsOnPhone: Boolean,
    onTileClick: (RoleTileSpec) -> Unit
) {
    val roles = LocalKioskRoleColors.current
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val columns = when {
            maxWidth >= 660.dp -> 3
            compactColumnsOnPhone && maxWidth >= 360.dp -> 2
            else -> 1
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items.chunked(columns).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rowItems.forEach { spec ->
                        val bg = if (spec.allowed) containerColor else roles.lockedContainer
                        val border = if (spec.allowed) borderColor else roles.lockedBorder
                        val fg = if (spec.allowed) textColor else roles.lockedContent
                        val iconTint = if (spec.allowed) accentColor else roles.lockedContent

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 68.dp)
                                .wrapContentHeight()
                                .clip(MaterialTheme.shapes.medium)
                                .background(bg)
                                .border(1.2.dp, border, MaterialTheme.shapes.medium)
                                .clickable { onTileClick(spec) }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                .testTag(spec.tag)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = spec.icon,
                                        contentDescription = spec.title,
                                        tint = iconTint,
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = spec.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = fg,
                                            softWrap = true,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (spec.allowed) spec.subtitle else "Locked by IT",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = fg.copy(alpha = 0.78f),
                                            softWrap = true,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (!spec.allowed) {
                                    Spacer(Modifier.width(6.dp))
                                    Icon(
                                        imageVector = Icons.Filled.Lock,
                                        contentDescription = "Locked",
                                        tint = StatusAlertCrimson,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                    repeat(columns - rowItems.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun DashboardHeroHeader(
    config: PolicyConfigEntity,
    clockMs: Long,
    isOnline: Boolean,
    transportLabel: String,
    posReadiness: KioskPolicyManager.PosLockdownReadiness,
    onRefresh: () -> Unit
) {
    val dateText = remember(clockMs) {
        SimpleDateFormat("EEE, dd MMM yyyy • HH:mm", Locale.US).format(Date(clockMs))
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF0F2942), Color(0xFF1D4ED8))
                )
            )
            .padding(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = config.organizationName,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFFDBEAFE),
                        softWrap = true
                    )
                    Text(
                        text = "Device ${config.deviceId}",
                        style = MaterialTheme.typography.headlineMedium,
                        color = Color.White,
                        softWrap = true,
                        modifier = Modifier.testTag("dashboard_device_id_text")
                    )
                }
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("refresh_telemetry_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Refresh Device Status",
                        tint = Color.White
                    )
                }
            }

            Text(
                text = dateText,
                style = MaterialTheme.typography.labelMedium,
                color = Color(0xFFE2E8F0),
                softWrap = true
            )

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val shouldStackBadges = maxWidth < 340.dp
                if (shouldStackBadges) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(
                            modifier = Modifier
                                .background(
                                    if (isOnline) Color(0xFF064E3B) else Color(0xFF78350F),
                                    MaterialTheme.shapes.small
                                )
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = if (isOnline) "ONLINE ($transportLabel)" else "OFFLINE QUEUE",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                softWrap = true
                            )
                        }

                        Box(
                            modifier = Modifier
                                .background(Color.White.copy(alpha = 0.18f), MaterialTheme.shapes.small)
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = when {
                                    config.isDeviceRetired -> "RETIRED"
                                    config.isMaintenanceMode -> "MAINTENANCE PAUSE"
                                    posReadiness.isPosKioskEnabledByIt ->
                                        "${posReadiness.operatingState} (${posReadiness.activeLayerCount}/${posReadiness.configuredLayerCount})"
                                    else -> "KIOSK UNLOCKED"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                softWrap = true
                            )
                        }
                    }
                } else {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .background(
                                    if (isOnline) Color(0xFF064E3B) else Color(0xFF78350F),
                                    MaterialTheme.shapes.small
                                )
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = if (isOnline) "ONLINE ($transportLabel)" else "OFFLINE QUEUE",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Box(
                            modifier = Modifier
                                .background(Color.White.copy(alpha = 0.18f), MaterialTheme.shapes.small)
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = when {
                                    config.isDeviceRetired -> "RETIRED"
                                    config.isMaintenanceMode -> "MAINTENANCE PAUSE"
                                    posReadiness.isPosKioskEnabledByIt ->
                                        "${posReadiness.operatingState} (${posReadiness.activeLayerCount}/${posReadiness.configuredLayerCount})"
                                    else -> "KIOSK UNLOCKED"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoleSectionHeader(
    title: String,
    badgeText: String,
    accentColor: Color
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        if (maxWidth < 340.dp) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = accentColor,
                    softWrap = true,
                    fontWeight = FontWeight.Bold
                )
                Box(
                    modifier = Modifier
                        .border(1.dp, accentColor, MaterialTheme.shapes.small)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = accentColor,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = accentColor,
                    modifier = Modifier.weight(1f, fill = false),
                    softWrap = true,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .border(1.dp, accentColor, MaterialTheme.shapes.small)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = accentColor,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionHeaderTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.primary
    )
}

@Composable
private fun AlertBannerCard(
    title: String,
    body: String,
    isCritical: Boolean
) {
    val roles = LocalKioskRoleColors.current
    val bg = if (isCritical) roles.alertSurfaceCritical else roles.alertSurfaceWarning
    val accent = if (isCritical) roles.alertAccentCritical else roles.alertAccentWarning
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(bg)
            .border(1.2.dp, accent, MaterialTheme.shapes.medium)
            .padding(12.dp)
            .testTag("active_security_alert_banner"),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Warning, contentDescription = "Alert", tint = accent, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = accent,
                fontWeight = FontWeight.Bold
            )
        }
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun StatusKeyValueRow(
    icon: ImageVector,
    label: String,
    value: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.secondary,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(18.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun EmployeeDeviceIdentityCard(
    config: PolicyConfigEntity,
    primarySlot: com.example.telemetry.SimStatusManager.ObservedSimSlot?,
    telemetry: DeviceStatusManager.LiveDeviceTelemetry?
) {
    val roles = LocalKioskRoleColors.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, roles.utilityBorder.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .testTag("employee_device_identity_card"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val shouldStackHeader = maxWidth < 340.dp
                if (shouldStackHeader) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Filled.Security,
                                contentDescription = null,
                                tint = roles.utilityBorder,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "DEVICE IDENTITY & SIM STATUS",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                softWrap = true
                            )
                        }
                        KioskStatusBadge(
                            label = if (config.isRestrictedState) "RESTRICTED" else if (config.isMaintenanceMode) "MAINTENANCE" else "ACTIVE",
                            severity = if (config.isRestrictedState) "RED" else if (config.isMaintenanceMode) "AMBER" else "GREEN"
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f, fill = false)
                        ) {
                            Icon(
                                Icons.Filled.Security,
                                contentDescription = null,
                                tint = roles.utilityBorder,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "DEVICE IDENTITY & SIM STATUS",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                softWrap = true
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        KioskStatusBadge(
                            label = if (config.isRestrictedState) "RESTRICTED" else if (config.isMaintenanceMode) "MAINTENANCE" else "ACTIVE",
                            severity = if (config.isRestrictedState) "RED" else if (config.isMaintenanceMode) "AMBER" else "GREEN"
                        )
                    }
                }
            }

            HorizontalDivider()

            val netLabel = when {
                telemetry?.wifiConnected == true -> "Wi-Fi (${telemetry.wifiNetworkNameLabel})"
                telemetry?.mobileNetworkConnected == true -> "Cellular (${telemetry.mobileDataStatusLabel})"
                else -> "Offline"
            }
            val statusLabel = if (config.posLayer3LockTaskEnabled) "LOCKED KIOSK" else "HOMESCREEN PINNED"
            val simCarrier = primarySlot?.carrierName?.ifBlank { "No Carrier" } ?: "No SIM Card"
            val regNumber = primarySlot?.phoneNumberLabel ?: "Unregistered Line"
            val simState = primarySlot?.simStateLabel ?: "UNKNOWN"

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val isCompact = maxWidth < 380.dp
                if (isCompact) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ResponsiveLabelValueRow(label = "DEVICE ID", value = config.deviceId, isMonospaceValue = true)
                        ResponsiveLabelValueRow(label = "STATUS", value = statusLabel, valueColor = StatusVerifiedGreen)
                        ResponsiveLabelValueRow(label = "SIM SLOT 1", value = simCarrier)
                        ResponsiveLabelValueRow(label = "NETWORK", value = netLabel)
                        ResponsiveLabelValueRow(label = "REGISTERED NUMBER", value = regNumber)
                        ResponsiveLabelValueRow(
                            label = "SIM STATUS",
                            value = simState,
                            valueColor = if (primarySlot?.isSimPresent == true) StatusVerifiedGreen else StatusWarningAmber
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ResponsiveTwoColumnOrStacked(
                            contentLeft = {
                                Column {
                                    Text("DEVICE ID", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(config.deviceId, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, softWrap = true)
                                }
                            },
                            contentRight = {
                                Column {
                                    Text("STATUS", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(statusLabel, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = StatusVerifiedGreen, softWrap = true)
                                }
                            }
                        )
                        ResponsiveTwoColumnOrStacked(
                            contentLeft = {
                                Column {
                                    Text("SIM SLOT 1", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(simCarrier, style = MaterialTheme.typography.bodyMedium, softWrap = true)
                                }
                            },
                            contentRight = {
                                Column {
                                    Text("NETWORK", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(netLabel, style = MaterialTheme.typography.bodyMedium, softWrap = true)
                                }
                            }
                        )
                        ResponsiveTwoColumnOrStacked(
                            contentLeft = {
                                Column {
                                    Text("REGISTERED NUMBER", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(regNumber, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, softWrap = true)
                                }
                            },
                            contentRight = {
                                Column {
                                    Text("SIM STATUS", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(
                                        simState,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (primarySlot?.isSimPresent == true) StatusVerifiedGreen else StatusWarningAmber,
                                        softWrap = true
                                    )
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RichApprovedAppCard(
    appItem: KioskPolicyManager.InstalledAppItem,
    lastCacheClearEvent: AppCacheClearEventEntity? = null,
    onLaunch: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onClearCache: () -> Unit
) {
    val roles = LocalKioskRoleColors.current
    val haptic = LocalHapticFeedback.current
    val bmp = remember(appItem.iconDrawable) { appItem.iconDrawable?.toComposeBitmap() }
    val lastClearLabel = remember(lastCacheClearEvent) {
        lastCacheClearEvent?.let { ev ->
            AppCacheMaintenanceManager.formatCacheMaintenanceStatusLabel(
                event = ev,
                timestampFormatter = PdfReportGenerator::formatFullTimestamp
            )
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .wrapContentHeight()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
            .combinedClickable(
                onClick = onLaunch,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onOpenAppInfo()
                },
                onLongClickLabel = "Open App Info to clear cache or data"
            )
            .testTag("launch_app_${appItem.packageName}"),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            val isCompact = maxWidth < 380.dp

            if (isCompact) {
                // Vertical / Compact adaptive layout for narrow displays (Phonemax M10, Orange Model X1)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = "${appItem.label} icon",
                                    modifier = Modifier
                                        .size(42.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(42.dp)
                                        .background(roles.userFuncContainer, RoundedCornerShape(8.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Filled.Apps,
                                        contentDescription = null,
                                        tint = roles.userFuncBorder,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            }

                            Spacer(Modifier.width(10.dp))

                            Text(
                                text = appItem.label,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                softWrap = true
                            )
                        }

                        Spacer(Modifier.width(8.dp))

                        Box(
                            modifier = Modifier
                                .background(roles.adminButtonBg, RoundedCornerShape(6.dp))
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "OPEN",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = roles.adminOnButton
                            )
                        }
                    }

                    if (appItem.shortDescription.isNotBlank()) {
                        Text(
                            text = appItem.shortDescription,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            softWrap = true
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            KioskStatusBadge(
                                label = appItem.category.uppercase(),
                                severity = when (appItem.category.uppercase()) {
                                    "COMMUNICATION" -> "BLUE"
                                    "OPERATIONS" -> "AMBER"
                                    "PRODUCTIVITY" -> "GREEN"
                                    else -> "GREY"
                                }
                            )
                            Text(
                                text = "• Ready",
                                style = MaterialTheme.typography.labelSmall,
                                color = StatusVerifiedGreen,
                                fontWeight = FontWeight.SemiBold,
                                softWrap = true
                            )
                        }
                        OutlinedButton(
                            onClick = onClearCache,
                            modifier = Modifier
                                .heightIn(min = 36.dp)
                                .testTag("clear_cache_app_${appItem.packageName}")
                        ) {
                            Icon(
                                Icons.Filled.DeleteSweep,
                                contentDescription = "Clear cache for ${appItem.label}",
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Clear Cache", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                    if (lastClearLabel != null) {
                        Text(
                            text = lastClearLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            softWrap = true,
                            modifier = Modifier.testTag("last_cache_clear_${appItem.packageName}")
                        )
                    }
                }
            } else {
                // Wide layout
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "${appItem.label} icon",
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(RoundedCornerShape(10.dp))
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .background(roles.userFuncContainer, RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Filled.Apps,
                                    contentDescription = null,
                                    tint = roles.userFuncBorder,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }

                        Spacer(Modifier.width(12.dp))

                        Column(
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = appItem.label,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                softWrap = true
                            )
                            if (appItem.shortDescription.isNotBlank()) {
                                Text(
                                    text = appItem.shortDescription,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    softWrap = true
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                KioskStatusBadge(
                                    label = appItem.category.uppercase(),
                                    severity = when (appItem.category.uppercase()) {
                                        "COMMUNICATION" -> "BLUE"
                                        "OPERATIONS" -> "AMBER"
                                        "PRODUCTIVITY" -> "GREEN"
                                        else -> "GREY"
                                    }
                                )
                                Text(
                                    text = "• Ready • Hold or tap Clear Cache",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StatusVerifiedGreen,
                                    fontWeight = FontWeight.SemiBold,
                                    softWrap = true
                                )
                            }
                            if (lastClearLabel != null) {
                                Text(
                                    text = lastClearLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    softWrap = true,
                                    modifier = Modifier.testTag("last_cache_clear_${appItem.packageName}")
                                )
                            }
                        }
                    }

                    Spacer(Modifier.width(8.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = onClearCache,
                            modifier = Modifier
                                .heightIn(min = 38.dp)
                                .testTag("clear_cache_app_${appItem.packageName}")
                        ) {
                            Icon(
                                Icons.Filled.DeleteSweep,
                                contentDescription = "Clear cache for ${appItem.label}",
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Clear Cache", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                        Box(
                            modifier = Modifier
                                .background(roles.adminButtonBg, RoundedCornerShape(8.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = "OPEN",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = roles.adminOnButton
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun Drawable.toComposeBitmap(): Bitmap? {
    return try {
        if (this is BitmapDrawable && bitmap != null) {
            bitmap
        } else {
            val width = intrinsicWidth.takeIf { it > 0 } ?: 96
            val height = intrinsicHeight.takeIf { it > 0 } ?: 96
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            setBounds(0, 0, canvas.width, canvas.height)
            draw(canvas)
            bmp
        }
    } catch (e: Throwable) {
        null
    }
}
