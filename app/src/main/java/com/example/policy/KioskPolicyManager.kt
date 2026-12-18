package com.example.policy

import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.admin.DevicePolicyManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.UserManager
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import com.example.data.PolicyConfigEntity
import com.example.media.KioskMediaManager
import com.example.security.AdminAuthenticationManager
import com.example.security.CrashRecoveryManager

/**
 * WHAT THIS CLASS DOES (EXPLAINED FOR A BEGINNER):
 * Imagine a building with **three separate security switches** on the wall in the manager's office,
 * instead of one giant switch that locks every door at once:
 *
 * - **Layer 1: Default Home Application (`posLayer1DefaultHomeEnabled`, Default = ON)**
 *   Makes ShieldKiosk the phone's main Home launcher. Pressing the Home button or restarting the
 *   phone brings the employee back to ShieldKiosk, while still letting approved apps open normally!
 *
 * - **Layer 2: Device Administrator / Enterprise Guard (`posLayer2AdminGuardEnabled`, Default = ON)**
 *   Protects ShieldKiosk from unauthorized uninstall or tampering. Automatically uses modern
 *   **Android Enterprise Device Owner** policies when enrolled, or legacy **Device Administrator**
 *   uninstall protection on standard phones—without confusing the two!
 *
 * - **Layer 3: Enterprise Lock Task / Screen Lock (`posLayer3LockTaskEnabled`, Default = OFF!)**
 *   Optional strict multi-app kiosk lock. It is **OFF by default** and NEVER uses consumer
 *   single-app Screen Pinning (which trapped phones and blocked Smart Park, Google Photos, Google
 *   Chat, Messages, Phone, and Calculator!). Before turning Layer 3 ON, `KioskPolicyManager` runs
 *   a **10-step safety check** (Device Owner privilege, recovery key ready, installed & compatible
 *   approved apps verified, known-good backup saved) and automatically rolls back if anything fails!
 *
 * MAINTENANCE MODE FIX:
 * Entering Maintenance Mode pauses active OS restrictions without erasing your 3 layer switches.
 * Leaving Maintenance Mode checks each switch independently—so if Layer 3 was OFF, leaving
 * Maintenance Mode NEVER turns LockTask back on behind your back!
 */
class KioskPolicyManager(private val context: Context) {

    private val appContext = context.applicationContext
    private val dpm =
        appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
    private val adminComponent = KioskDeviceAdminReceiver.getComponentName(appContext)
    private val homeAliasComponent = ComponentName(appContext, "com.example.KioskHomeLauncherAlias")

    enum class EnrollmentMode(val title: String, val summary: String) {
        DEVICE_OWNER(
            title = "Enterprise Device Owner",
            summary = "Modern Android Enterprise management active: supports all 3 POS Shield layers including multi-app Lock Task allowlisting."
        ),
        DEVICE_ADMIN_ONLY(
            title = "Legacy Device Administrator",
            summary = "Legacy Device Admin active (Uninstall Guard). Supports Layer 1 & Layer 2; Layer 3 Enterprise Lock Task requires Device Owner provisioning."
        ),
        STANDARD_FALLBACK(
            title = "Unenrolled Standard Mode",
            summary = "Standard Android mode. Enable Layer 1 Default Home & Layer 2 Device Admin Guard, or provision Device Owner via ADB/QR for Layer 3 Lock Task."
        )
    }

    enum class LauncherStatus(val label: String, val severity: String) {
        ENABLED_AND_ACTIVE("ENABLED AND ACTIVE", "GREEN"),
        ENABLED_BUT_NOT_DEFAULT("ENABLED BUT NOT DEFAULT", "AMBER"),
        WAITING_FOR_CONFIRMATION("WAITING FOR ANDROID CONFIRMATION", "AMBER"),
        MANAGEMENT_PRIVILEGES_MISSING("DEVICE MANAGEMENT PRIVILEGES MISSING", "AMBER"),
        DISABLED("DISABLED", "GREY")
    }

    /**
     * Live snapshot of all 3 independent POS Shield layers + approved app counts + recovery health
     * displayed on the Safe Administrator POS Shield Configuration Screen (Section 7).
     */
    data class PosLockdownReadiness(
        val operatingState: String,
        val layer1ConfiguredOn: Boolean,
        val layer2ConfiguredOn: Boolean,
        val layer3ConfiguredOn: Boolean,
        val isMaintenanceMode: Boolean,
        val isDeviceRetired: Boolean,
        val isHomeAliasEnabled: Boolean,
        val isDefaultHomeSelected: Boolean,
        val isDeviceAdminActive: Boolean,
        val isDeviceOwner: Boolean,
        val isScreenPinnedOrLockTask: Boolean,
        val isConsumerSingleAppPinned: Boolean,
        val approvedRegistryCount: Int = 0,
        val installedApprovedCount: Int = 0,
        val lockTaskCompatibleApprovedCount: Int = 0,
        val isAdminRecoveryAvailable: Boolean = false,
        val lastPolicyAppliedAtMs: Long = 0L,
        val launcherStatus: LauncherStatus = LauncherStatus.DISABLED,
        val defaultHomePackage: String? = null
    ) {
        val isPosKioskEnabledByIt: Boolean
            get() = (layer1ConfiguredOn || layer2ConfiguredOn || layer3ConfiguredOn) &&
                !isMaintenanceMode && !isDeviceRetired

        val configuredLayerCount: Int
            get() = listOf(layer1ConfiguredOn, layer2ConfiguredOn, layer3ConfiguredOn).count { it }

        val activeLayerCount: Int
            get() = listOf(
                layer1ConfiguredOn && isDefaultHomeSelected,
                layer2ConfiguredOn && (isDeviceAdminActive || isDeviceOwner),
                layer3ConfiguredOn && isScreenPinnedOrLockTask && !isConsumerSingleAppPinned
            ).count { it }

        val areConfiguredLayersSatisfied: Boolean
            get() {
                if (isMaintenanceMode || isDeviceRetired) return false
                val l1Ok = !layer1ConfiguredOn || isDefaultHomeSelected
                val l2Ok = !layer2ConfiguredOn || isDeviceAdminActive || isDeviceOwner
                val l3Ok = !layer3ConfiguredOn || (isDeviceOwner && isScreenPinnedOrLockTask && !isConsumerSingleAppPinned)
                return l1Ok && l2Ok && l3Ok
            }
    }

    /**
     * Represents an application discovered on the device (or present in IT's approved registry),
     * including whether it is installed, launchable, and compatible with Enterprise Lock Task Mode!
     */
    data class InstalledAppItem(
        val packageName: String,
        val label: String,
        val isApprovedByIt: Boolean,
        val isInstalled: Boolean = true,
        val isLaunchable: Boolean = true,
        val isCompatibleWithLockTask: Boolean = true,
        val lockTaskCompatibilityWarning: String? = null,
        val category: String = "Productivity",
        val shortDescription: String = "",
        val iconDrawable: android.graphics.drawable.Drawable? = null
    )

    /**
     * Detailed result of the 10-step pre-flight verification before enabling Layer 3 LockTask.
     */
    data class LockTaskPrerequisiteCheck(
        val canActivateSafely: Boolean,
        val hasDeviceOwnerPrivilege: Boolean,
        val isKioskHealthyNoCrashLoop: Boolean,
        val hasApprovedAppsInRegistry: Boolean,
        val hasInstalledCompatibleApprovedApps: Boolean,
        val isRecoveryMechanismReady: Boolean,
        val isManagementStateValid: Boolean,
        val approvedRegistryCount: Int,
        val installedApprovedCount: Int,
        val compatibleApprovedCount: Int,
        val blockingReasons: List<String>
    )

    data class LayerTransitionResult(
        val success: Boolean,
        val updatedConfig: PolicyConfigEntity,
        val resultCode: String, // "SUCCESS", "BLOCKED", "FAILED_ROLLED_BACK"
        val userMessage: String,
        val failureReason: String? = null
    )

    fun getEnrollmentMode(): EnrollmentMode {
        val manager = dpm ?: return EnrollmentMode.STANDARD_FALLBACK
        return when {
            runCatching { manager.isDeviceOwnerApp(appContext.packageName) }.getOrDefault(false) ->
                EnrollmentMode.DEVICE_OWNER
            runCatching { manager.isAdminActive(adminComponent) }.getOrDefault(false) ->
                EnrollmentMode.DEVICE_ADMIN_ONLY
            else ->
                EnrollmentMode.STANDARD_FALLBACK
        }
    }

    fun isDeviceAdminActive(): Boolean {
        val manager = dpm ?: return false
        return runCatching {
            manager.isAdminActive(adminComponent) || manager.isDeviceOwnerApp(appContext.packageName)
        }.getOrDefault(false)
    }

    fun isSelectedAsDefaultHomeApp(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = appContext.getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_HOME)) {
                if (roleManager.isRoleHeld(RoleManager.ROLE_HOME)) {
                    return true
                }
            }
        }
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.packageManager.resolveActivity(
                homeIntent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            appContext.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        return resolved?.activityInfo?.packageName == appContext.packageName
    }

    fun getCurrentDefaultHomePackage(): String? {
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.packageManager.resolveActivity(
                homeIntent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            appContext.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        return resolved?.activityInfo?.packageName
    }

    fun setPersistentPreferredHomeActivity(enabled: Boolean): Pair<Boolean, String> {
        enableHomeLauncherAlias(enabled = enabled)
        val manager = dpm
        val mode = getEnrollmentMode()

        if (mode != EnrollmentMode.DEVICE_OWNER || manager == null) {
            return if (enabled) {
                Pair(
                    false,
                    "Device Owner privileges not active. Standard Android mode requires administrator confirmation via RoleManager / Android Settings."
                )
            } else {
                Pair(true, "Kiosk Home Alias disabled. Standard Android mode.")
            }
        }

        return runCatching {
            manager.clearPackagePersistentPreferredActivities(adminComponent, appContext.packageName)
            if (enabled) {
                val homeFilter = IntentFilter(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addCategory(Intent.CATEGORY_DEFAULT)
                }
                manager.addPersistentPreferredActivity(adminComponent, homeFilter, homeAliasComponent)
                val isDefault = isSelectedAsDefaultHomeApp()
                if (isDefault) {
                    Pair(true, "ShieldKiosk established and verified as Android persistent preferred HOME activity.")
                } else {
                    Pair(true, "Persistent preferred HOME activity registered in DevicePolicyManager. Awaiting OS confirmation.")
                }
            } else {
                Pair(true, "Persistent preferred HOME activity cleared from DevicePolicyManager. Standard launcher restored.")
            }
        }.getOrElse { e ->
            Pair(false, "Failed to apply persistent preferred activity: ${e.message}")
        }
    }

    fun isHomeLauncherAliasEnabled(): Boolean {
        val state = appContext.packageManager.getComponentEnabledSetting(homeAliasComponent)
        return state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
            state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
    }

    fun getLockTaskModeState(): Int {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return ActivityManager.LOCK_TASK_MODE_NONE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.lockTaskModeState
        } else {
            @Suppress("DEPRECATION")
            if (am.isInLockTaskMode) ActivityManager.LOCK_TASK_MODE_LOCKED else ActivityManager.LOCK_TASK_MODE_NONE
        }
    }

    fun isLockTaskCurrentlyActive(): Boolean {
        return getLockTaskModeState() != ActivityManager.LOCK_TASK_MODE_NONE
    }

    fun getLockTaskStateLabel(): String {
        return when (getLockTaskModeState()) {
            ActivityManager.LOCK_TASK_MODE_LOCKED -> "ENTERPRISE_LOCK_TASK_ACTIVE"
            ActivityManager.LOCK_TASK_MODE_PINNED -> "CONSUMER_SCREEN_PINNED_WARNING"
            else -> "LOCK_TASK_INACTIVE"
        }
    }

    /**
     * Computes the deterministic 6-state Kiosk Operating State (Section 6) so Maintenance,
     * Recovery, Retirement, Normal Kiosk, LockTask Enabled, and LockTask Disabled are NEVER confused.
     */
    fun resolveOperatingState(config: PolicyConfigEntity): String {
        return when {
            config.isDeviceRetired -> PolicyConfigEntity.STATE_DEVICE_RETIREMENT
            config.isMaintenanceMode -> PolicyConfigEntity.STATE_MAINTENANCE
            config.kioskOperatingState == PolicyConfigEntity.STATE_ADMIN_RECOVERY ->
                PolicyConfigEntity.STATE_ADMIN_RECOVERY
            config.posLayer3LockTaskEnabled -> PolicyConfigEntity.STATE_LOCK_TASK_ENABLED
            config.posLayer1DefaultHomeEnabled || config.posLayer2AdminGuardEnabled ->
                PolicyConfigEntity.STATE_NORMAL_KIOSK
            else -> PolicyConfigEntity.STATE_LOCK_TASK_DISABLED
        }
    }

    fun evaluatePosLockdownReadiness(
        config: PolicyConfigEntity,
        isRecoveryAvailable: Boolean = true
    ): PosLockdownReadiness {
        val mode = getEnrollmentMode()
        val lockState = getLockTaskModeState()
        val registryPackages = parseApprovedPackages(config.approvedPackagesCsv)
        val inspectedApproved = registryPackages.map { inspectPackageLockTaskCompatibility(it, true) }
        val installedCount = inspectedApproved.count { it.isInstalled && it.isLaunchable }
        val compatibleCount = inspectedApproved.count {
            it.isInstalled && it.isLaunchable && it.isCompatibleWithLockTask
        }
        val isDefault = isSelectedAsDefaultHomeApp()
        val currentHomePkg = getCurrentDefaultHomePackage()
        val lStatus = when {
            !config.posLayer1DefaultHomeEnabled -> LauncherStatus.DISABLED
            isDefault -> LauncherStatus.ENABLED_AND_ACTIVE
            mode == EnrollmentMode.DEVICE_OWNER -> LauncherStatus.ENABLED_BUT_NOT_DEFAULT
            else -> LauncherStatus.MANAGEMENT_PRIVILEGES_MISSING
        }

        return PosLockdownReadiness(
            operatingState = resolveOperatingState(config),
            layer1ConfiguredOn = config.posLayer1DefaultHomeEnabled,
            layer2ConfiguredOn = config.posLayer2AdminGuardEnabled,
            layer3ConfiguredOn = config.posLayer3LockTaskEnabled,
            isMaintenanceMode = config.isMaintenanceMode,
            isDeviceRetired = config.isDeviceRetired,
            isHomeAliasEnabled = isHomeLauncherAliasEnabled(),
            isDefaultHomeSelected = isDefault,
            isDeviceAdminActive = isDeviceAdminActive(),
            isDeviceOwner = mode == EnrollmentMode.DEVICE_OWNER,
            isScreenPinnedOrLockTask = lockState != ActivityManager.LOCK_TASK_MODE_NONE,
            isConsumerSingleAppPinned = lockState == ActivityManager.LOCK_TASK_MODE_PINNED,
            approvedRegistryCount = registryPackages.size,
            installedApprovedCount = installedCount,
            lockTaskCompatibleApprovedCount = compatibleCount,
            isAdminRecoveryAvailable = isRecoveryAvailable,
            lastPolicyAppliedAtMs = config.lastPolicyAppliedAtMs,
            launcherStatus = lStatus,
            defaultHomePackage = currentHomePkg
        )
    }

    fun buildRequestDefaultHomeIntent(): Intent {
        enableHomeLauncherAlias(enabled = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = appContext.getSystemService(RoleManager::class.java)
            if (roleManager != null &&
                roleManager.isRoleAvailable(RoleManager.ROLE_HOME) &&
                !roleManager.isRoleHeld(RoleManager.ROLE_HOME)
            ) {
                return roleManager.createRequestRoleIntent(RoleManager.ROLE_HOME)
            }
        }
        return Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun buildActivateDeviceAdminIntent(): Intent {
        return Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
            putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent)
            putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "POS Shield Layer 2 (Device Admin Guard): Protects ShieldKiosk from unauthorized uninstall."
            )
        }
    }

    // ==================== SECTION 3: PACKAGE DISCOVERY & LOCKTASK COMPATIBILITY ====================

    /**
     * Inspects any package by its real installed identifier to verify:
     * 1. Whether it is installed on this specific phone
     * 2. Whether it exposes a launchable screen
     * 3. Whether its manifest forbids LockTask (`android:lockTaskMode="never"`)
     */
    fun inspectPackageLockTaskCompatibility(
        packageName: String,
        isApprovedByIt: Boolean
    ): InstalledAppItem {
        val pm = appContext.packageManager
        val appInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
        }.getOrNull()

        if (appInfo == null) {
            val (cat, desc) = categorizeApplication(packageName, packageName)
            return InstalledAppItem(
                packageName = packageName,
                label = packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() } + " ($packageName)",
                isApprovedByIt = isApprovedByIt,
                isInstalled = false,
                isLaunchable = false,
                isCompatibleWithLockTask = false,
                lockTaskCompatibilityWarning = "Not installed on this device.",
                category = cat,
                shortDescription = desc
            )
        }

        val appLabel = runCatching { pm.getApplicationLabel(appInfo).toString() }
            .getOrNull()?.ifBlank { packageName } ?: packageName
        val appIcon = runCatching { pm.getApplicationIcon(appInfo) }.getOrNull()
        val (category, shortDesc) = categorizeApplication(packageName, appLabel)

        val resolvedActivityInfo = resolveLauncherActivityInfo(packageName)
        if (resolvedActivityInfo == null && pm.getLaunchIntentForPackage(packageName) == null) {
            return InstalledAppItem(
                packageName = packageName,
                label = appLabel,
                isApprovedByIt = isApprovedByIt,
                isInstalled = true,
                isLaunchable = false,
                isCompatibleWithLockTask = false,
                lockTaskCompatibilityWarning = "Installed, but exposes no launchable app screen.",
                category = category,
                shortDescription = shortDesc,
                iconDrawable = appIcon
            )
        }

        // ActivityInfo.LOCK_TASK_LAUNCH_MODE_NEVER == 1 in Android framework: app explicitly refuses LockTask
        val lockTaskLaunchMode = resolvedActivityInfo?.let { info ->
            runCatching {
                val field = ActivityInfo::class.java.getField("lockTaskLaunchMode")
                field.getInt(info)
            }.getOrDefault(0)
        } ?: 0

        val refusesLockTask = (lockTaskLaunchMode == LOCK_TASK_LAUNCH_MODE_NEVER_CONST)
        return InstalledAppItem(
            packageName = packageName,
            label = appLabel,
            isApprovedByIt = isApprovedByIt,
            isInstalled = true,
            isLaunchable = true,
            isCompatibleWithLockTask = !refusesLockTask,
            lockTaskCompatibilityWarning = if (refusesLockTask) {
                "App manifest declares lockTaskMode=\"never\" and cannot run when Layer 3 Lock Task is ON."
            } else {
                null
            },
            category = category,
            shortDescription = shortDesc,
            iconDrawable = appIcon
        )
    }

    fun categorizeApplication(packageName: String, label: String): Pair<String, String> {
        val lower = (packageName + " " + label).lowercase()
        return when {
            lower.contains("dialer") || lower.contains("phone") || lower.contains("call") ||
                lower.contains("message") || lower.contains("sms") || lower.contains("chat") ||
                lower.contains("whatsapp") || lower.contains("meet") || lower.contains("telegram") ||
                lower.contains("teams") -> {
                "Communication" to "Team messaging, voice calls & dispatch communications"
            }
            lower.contains("park") || lower.contains("fleet") || lower.contains("pos") ||
                lower.contains("inventory") || lower.contains("transit") || lower.contains("logistics") ||
                lower.contains("operation") || lower.contains("driver") -> {
                "Operations" to "Field operations, parking management & logistics"
            }
            lower.contains("photo") || lower.contains("camera") || lower.contains("gallery") ||
                lower.contains("document") || lower.contains("scan") || lower.contains("pdf") -> {
                "Documents/Photos" to "Secure image capture & corporate file storage"
            }
            lower.contains("calc") || lower.contains("calendar") || lower.contains("clock") ||
                lower.contains("alarm") || lower.contains("timer") || lower.contains("tool") -> {
                "Utilities" to "Station calculation, scheduling & shift timers"
            }
            else -> {
                "Productivity" to "Approved enterprise productivity & business tool"
            }
        }
    }

    private fun resolveLauncherActivityInfo(packageName: String): ActivityInfo? {
        val pm = appContext.packageManager
        val intent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setPackage(packageName)
        }
        val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        return list.firstOrNull()?.activityInfo
    }

    /**
     * Discovers all launchable applications installed on this device (Smart Park, Google Photos,
     * Google Chat, Messages, Phone, Calculator, etc.) using their real installed package names,
     * and appends any pre-configured approved registry entries with clear installation/compatibility
     * status so IT never sees fake "working" apps!
     */
    fun getInstalledLauncherApps(approvedCsv: String): List<InstalledAppItem> {
        val pm = appContext.packageManager
        val approvedPackages = parseApprovedPackages(approvedCsv)
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveList = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(mainIntent, 0)
        }

        val discoveredMap = LinkedHashMap<String, InstalledAppItem>()
        for (info in resolveList) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (pkg == appContext.packageName) continue
            if (!discoveredMap.containsKey(pkg)) {
                discoveredMap[pkg] = inspectPackageLockTaskCompatibility(
                    packageName = pkg,
                    isApprovedByIt = pkg in approvedPackages
                )
            }
        }

        // Also inspect any package in approvedPackages that didn't show up in CATEGORY_LAUNCHER
        for (approvedPkg in approvedPackages) {
            if (approvedPkg != appContext.packageName && !discoveredMap.containsKey(approvedPkg)) {
                val inspected = inspectPackageLockTaskCompatibility(approvedPkg, isApprovedByIt = true)
                // Only keep installed apps in main list; uninstalled default OEM aliases stay hidden
                // unless we want to avoid cluttering with non-existent vendor dialers
                if (inspected.isInstalled) {
                    discoveredMap[approvedPkg] = inspected
                }
            }
        }

        return discoveredMap.values
            .sortedWith(
                compareByDescending<InstalledAppItem> { it.isApprovedByIt }
                    .thenByDescending { it.isCompatibleWithLockTask }
                    .thenBy { it.label.lowercase() }
            )
    }

    /**
     * Builds the complete, verified Enterprise LockTask package allowlist:
     * 1. `ShieldKiosk` (`appContext.packageName`) so Dashboard + Home Launcher Alias always work
     * 2. Every installed & LockTask-compatible package approved by IT (Smart Park, Google Photos,
     *    Google Chat, Messages, Phone, Calculator, etc.)
     * 3. Dynamically resolved system handler packages for enabled Daily Utilities (Dialer, Telecom
     *    In-Call UI, SMS, Calculator, Calendar, Alarm, Camera) on this specific phone manufacturer,
     *    while NEVER allowlisting `com.android.settings`!
     */
    fun buildEffectiveLockTaskAllowlist(config: PolicyConfigEntity): Set<String> {
        val result = LinkedHashSet<String>()
        result.add(appContext.packageName)

        val approvedSet = parseApprovedPackages(config.approvedPackagesCsv)
        for (pkg in approvedSet) {
            val check = inspectPackageLockTaskCompatibility(pkg, isApprovedByIt = true)
            if (check.isInstalled && check.isLaunchable && check.isCompatibleWithLockTask &&
                pkg != ANDROID_SETTINGS_PACKAGE
            ) {
                result.add(pkg)
            }
        }

        // Dynamically include actual system handler packages for IT-enabled utilities on this OEM
        if (config.allowPhoneCalls && !config.isRestrictedState) {
            resolveHandlerPackage(Intent(Intent.ACTION_DIAL, Uri.parse("tel:")))?.let { result.add(it) }
            resolveHandlerPackage(Intent(Intent.ACTION_CALL, Uri.parse("tel:")))?.let { result.add(it) }
            listOf(
                "com.android.server.telecom",
                "com.android.incallui",
                "com.samsung.android.incallui",
                "com.google.android.dialer",
                "com.android.phone",
                "com.android.dialer",
                "com.google.android.apps.googlevoice"
            ).forEach { telecomPkg ->
                if (isPackageInstalled(telecomPkg)) result.add(telecomPkg)
            }
        }
        if (config.allowSmsMessaging && !config.isRestrictedState) {
            resolveHandlerPackage(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")))?.let { result.add(it) }
        }
        if (config.allowCalculator && !config.isRestrictedState) {
            resolveHandlerPackage(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR)
            )?.let { result.add(it) }
        }
        if (config.allowCalendar && !config.isRestrictedState) {
            resolveHandlerPackage(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR)
            )?.let { result.add(it) }
        }
        if (config.allowAlarm && !config.isRestrictedState) {
            resolveHandlerPackage(Intent(AlarmClock.ACTION_SHOW_ALARMS))?.let { result.add(it) }
        }
        if (config.allowCamera && !config.isRestrictedState) {
            resolveHandlerPackage(Intent(MediaStore.ACTION_IMAGE_CAPTURE))?.let { result.add(it) }
        }

        result.remove(ANDROID_SETTINGS_PACKAGE)
        return result
    }

    private fun resolveHandlerPackage(intent: Intent): String? {
        val pm = appContext.packageManager
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.resolveActivity(intent, 0)
        }
        val pkg = resolved?.activityInfo?.packageName
        return if (!pkg.isNullOrBlank() && pkg != "android" && pkg != ANDROID_SETTINGS_PACKAGE) pkg else null
    }

    private fun isPackageInstalled(packageName: String): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageInfo(packageName, 0)
            }
            true
        }.getOrDefault(false)
    }

    // ==================== SECTION 5: 10-STEP PRE-FLIGHT & SAFE ROLLBACK ====================

    /**
     * Runs steps 1–6 of Section 5's safe LockTask verification before allowing Layer 3 activation.
     * Prevents consumer Screen Pinning traps and blocks activation if Device Owner, recovery keys,
     * or installed approved apps are missing!
     */
    fun validateLockTaskPrerequisites(
        config: PolicyConfigEntity,
        authManager: AdminAuthenticationManager,
        crashRecoveryManager: CrashRecoveryManager
    ): LockTaskPrerequisiteCheck {
        val mode = getEnrollmentMode()
        val hasDeviceOwner = mode == EnrollmentMode.DEVICE_OWNER
        val noCrashLoop = !crashRecoveryManager.isCrashLoopDetected()
        val adminActive = isDeviceAdminActive()
        val isKioskHealthy = adminActive && noCrashLoop

        val registrySet = parseApprovedPackages(config.approvedPackagesCsv)
        val hasRegistryEntries = registrySet.isNotEmpty()

        val inspected = registrySet.map { inspectPackageLockTaskCompatibility(it, isApprovedByIt = true) }
        val installedCount = inspected.count { it.isInstalled && it.isLaunchable }
        val compatibleCount = inspected.count {
            it.isInstalled && it.isLaunchable && it.isCompatibleWithLockTask
        }
        val hasInstalledCompatible = compatibleCount > 0

        val recoveryReady = authManager.isRecoveryMechanismAvailable()
        val managementStateValid = !config.isDeviceRetired && !config.isMaintenanceMode

        val reasons = mutableListOf<String>()
        if (!hasDeviceOwner) {
            reasons.add(
                "Enterprise Device Owner privilege is required for multi-app Lock Task Mode (current mode: ${mode.title}). Consumer Screen Pinning is disabled because it blocks approved external apps."
            )
        }
        if (!isKioskHealthy) {
            reasons.add("Kiosk Device Admin receiver is inactive or Crash-Loop safety breaker is currently tripped.")
        }
        if (!hasRegistryEntries) {
            reasons.add("Approved Application list is empty. Approve at least one installed business or utility app first.")
        } else if (!hasInstalledCompatible) {
            reasons.add("None of the currently approved packages are installed and LockTask-compatible on this device. Open the 'Apps' tab and approve at least one installed app.")
        }
        if (!recoveryReady) {
            reasons.add("Administrator Passphrase + Offline Recovery Key vault is incomplete. Re-verify admin credentials before enabling Lock Task.")
        }
        if (!managementStateValid) {
            reasons.add("Device is currently in Maintenance Mode or Permanently Retired. Return to Normal Kiosk Mode first.")
        }

        return LockTaskPrerequisiteCheck(
            canActivateSafely = reasons.isEmpty(),
            hasDeviceOwnerPrivilege = hasDeviceOwner,
            isKioskHealthyNoCrashLoop = isKioskHealthy,
            hasApprovedAppsInRegistry = hasRegistryEntries,
            hasInstalledCompatibleApprovedApps = hasInstalledCompatible,
            isRecoveryMechanismReady = recoveryReady,
            isManagementStateValid = managementStateValid,
            approvedRegistryCount = registrySet.size,
            installedApprovedCount = installedCount,
            compatibleApprovedCount = compatibleCount,
            blockingReasons = reasons
        )
    }

    /**
     * Executes the complete 10-step Safe Activation OR Clean Deactivation for POS Shield Layer 3
     * (`posLayer3LockTaskEnabled`), automatically rolling back to the saved known-good configuration
     * if OS LockTask application fails so the phone is NEVER left half-locked!
     */
    fun setLayer3LockTaskSafely(
        enableLockTask: Boolean,
        currentConfig: PolicyConfigEntity,
        activity: Activity?,
        authManager: AdminAuthenticationManager,
        crashRecoveryManager: CrashRecoveryManager
    ): LayerTransitionResult {
        val nowMs = System.currentTimeMillis()
        val knownGoodSnapshot = encodeLayersCsv(
            currentConfig.posLayer1DefaultHomeEnabled,
            currentConfig.posLayer2AdminGuardEnabled,
            currentConfig.posLayer3LockTaskEnabled
        )

        if (!enableLockTask) {
            // SAFE DEACTIVATION: Release LockTask cleanly while preserving Layer 1 & Layer 2!
            releaseLockTaskCleanly(activity)
            val updated = currentConfig.copy(
                posLayer3LockTaskEnabled = false,
                isKioskLockActive = currentConfig.posLayer1DefaultHomeEnabled || currentConfig.posLayer2AdminGuardEnabled,
                kioskOperatingState = if (currentConfig.posLayer1DefaultHomeEnabled || currentConfig.posLayer2AdminGuardEnabled) {
                    PolicyConfigEntity.STATE_NORMAL_KIOSK
                } else {
                    PolicyConfigEntity.STATE_LOCK_TASK_DISABLED
                },
                lastPolicyAppliedAtMs = nowMs,
                lastKnownGoodLayersCsv = encodeLayersCsv(
                    currentConfig.posLayer1DefaultHomeEnabled,
                    currentConfig.posLayer2AdminGuardEnabled,
                    false
                ),
                updatedAtMs = nowMs
            )
            val note = applyEnterprisePolicies(updated, activity)
            return LayerTransitionResult(
                success = true,
                updatedConfig = updated,
                resultCode = "SUCCESS",
                userMessage = "Layer 3 Lock Task deactivated cleanly. Layer 1 (${onOff(updated.posLayer1DefaultHomeEnabled)}) & Layer 2 (${onOff(updated.posLayer2AdminGuardEnabled)}) preserved. ($note)"
            )
        }

        // STEPS 1–6: Pre-Flight Verification
        val check = validateLockTaskPrerequisites(currentConfig, authManager, crashRecoveryManager)
        if (!check.canActivateSafely) {
            val primaryReason = check.blockingReasons.joinToString(" ")
            return LayerTransitionResult(
                success = false,
                updatedConfig = currentConfig,
                resultCode = "BLOCKED",
                userMessage = "Lock Task activation blocked for safety: $primaryReason",
                failureReason = primaryReason
            )
        }

        // STEP 7: Save previous known-good configuration before touching OS LockTask APIs
        val candidateConfig = currentConfig.copy(
            posLayer3LockTaskEnabled = true,
            isKioskLockActive = true,
            isMaintenanceMode = false,
            kioskOperatingState = PolicyConfigEntity.STATE_LOCK_TASK_ENABLED,
            lastKnownGoodLayersCsv = knownGoodSnapshot,
            lastPolicyAppliedAtMs = nowMs,
            updatedAtMs = nowMs
        )

        // STEP 8 & 9: Apply new LockTask policy and verify OS allowlist acceptance
        return try {
            applyEnterprisePolicies(candidateConfig, activity)
            val manager = dpm ?: throw IllegalStateException("DevicePolicyManager unavailable.")
            val isSelfPermitted = manager.isLockTaskPermitted(appContext.packageName)
            if (!isSelfPermitted) {
                throw IllegalStateException("OS rejected ShieldKiosk LockTask allowlist verification.")
            }

            if (activity != null && !isLockTaskCurrentlyActive()) {
                activity.startLockTask()
            }
            if (getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_PINNED) {
                throw IllegalStateException("OS entered consumer Screen Pinning instead of Enterprise LockTask; aborting.")
            }

            val allowlistCount = buildEffectiveLockTaskAllowlist(candidateConfig).size
            LayerTransitionResult(
                success = true,
                updatedConfig = candidateConfig.copy(
                    lastKnownGoodLayersCsv = encodeLayersCsv(
                        candidateConfig.posLayer1DefaultHomeEnabled,
                        candidateConfig.posLayer2AdminGuardEnabled,
                        true
                    )
                ),
                resultCode = "SUCCESS",
                userMessage = "Layer 3 Enterprise Lock Task enabled & verified ($allowlistCount packages allowlisted, including approved apps & enabled utilities)."
            )
        } catch (err: Throwable) {
            // AUTOMATIC ROLLBACK TO KNOWN-GOOD STATE (Never leave device half-locked!)
            releaseLockTaskCleanly(activity)
            val restored = restoreLayersFromCsv(currentConfig, knownGoodSnapshot).copy(
                posLayer3LockTaskEnabled = false,
                kioskOperatingState = resolveOperatingState(currentConfig.copy(posLayer3LockTaskEnabled = false)),
                updatedAtMs = nowMs
            )
            runCatching { applyEnterprisePolicies(restored, activity) }
            val reason = err.localizedMessage ?: err.javaClass.simpleName
            LayerTransitionResult(
                success = false,
                updatedConfig = restored,
                resultCode = "FAILED_ROLLED_BACK",
                userMessage = "Lock Task activation failed ($reason). Automatically rolled back to previous working configuration.",
                failureReason = reason
            )
        }
    }

    /**
     * Releases OS LockTask / Screen Pinning and clears `setLockTaskPackages` without touching
     * Layer 1 (Default Home) or Layer 2 (Device Admin Guard).
     */
    fun releaseLockTaskCleanly(activity: Activity?) {
        runCatching {
            if (isLockTaskCurrentlyActive()) {
                activity?.stopLockTask()
            }
        }
        val manager = dpm
        if (getEnrollmentMode() == EnrollmentMode.DEVICE_OWNER && manager != null) {
            runCatching {
                manager.setLockTaskPackages(adminComponent, emptyArray())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    manager.setLockTaskFeatures(adminComponent, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
                }
            }
        }
    }

    // ==================== SECTION 2: INDEPENDENT 3-LAYER POLICY ENGINE ====================

    /**
     * Applies each of the 3 POS Shield layers **independently** based on `config`:
     * - Layer 1 (`posLayer1DefaultHomeEnabled`): Home Launcher Alias + `addPersistentPreferredActivity`
     * - Layer 2 (`posLayer2AdminGuardEnabled`): Uninstall block + user/connectivity restrictions
     * - Layer 3 (`posLayer3LockTaskEnabled`): Enterprise `setLockTaskPackages` + `setLockTaskFeatures`
     *   (ONLY when Layer 3 is ON; explicitly cleared when Layer 3 is OFF!)
     */
    fun applyEnterprisePolicies(config: PolicyConfigEntity, activity: Activity? = null): String {
        val activeNormalKiosk = !config.isMaintenanceMode && !config.isDeviceRetired
        val layer1On = activeNormalKiosk && config.posLayer1DefaultHomeEnabled
        val layer2On = activeNormalKiosk && config.posLayer2AdminGuardEnabled
        val layer3On = activeNormalKiosk && config.posLayer3LockTaskEnabled

        // Layer 1 (Standard + Enterprise): Enable or disable KioskHomeLauncherAlias independently
        enableHomeLauncherAlias(enabled = layer1On)

        // If Layer 3 is OFF (or in Maintenance/Retired), ensure no stale LockTask session stays stuck!
        if (!layer3On) {
            runCatching {
                if (isLockTaskCurrentlyActive()) {
                    activity?.stopLockTask()
                }
            }
        }

        val mode = getEnrollmentMode()
        val manager = dpm
        if (mode != EnrollmentMode.DEVICE_OWNER || manager == null) {
            return when {
                config.isDeviceRetired -> "Device is permanently retired. All POS Shield layers OFF."
                config.isMaintenanceMode -> "Maintenance Mode active: Kiosk Home & restrictions paused."
                else -> "Applied POS Shield [${mode.title}]: L1 Home=${onOff(layer1On)}, L2 Guard=${onOff(layer2On)}, L3 LockTask=OFF (Requires Device Owner)."
            }
        }

        return runCatching {
            // --- LAYER 1 (Enterprise Device Owner): Persistent Preferred Home Activity ---
            manager.clearPackagePersistentPreferredActivities(adminComponent, appContext.packageName)
            if (layer1On) {
                val homeFilter = IntentFilter(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addCategory(Intent.CATEGORY_DEFAULT)
                }
                manager.addPersistentPreferredActivity(adminComponent, homeFilter, homeAliasComponent)
            }

            // --- LAYER 2 (Enterprise Device Owner): Device Admin Guard & Policy Restrictions ---
            manager.setUninstallBlocked(adminComponent, appContext.packageName, layer2On)
            setRestriction(UserManager.DISALLOW_UNINSTALL_APPS, layer2On)
            // Keep DISALLOW_APPS_CONTROL = false so operators can use App Info -> Clear cache / Clear data
            // on authorized apps daily without requiring IT login, while uninstall remains strictly blocked.
            setRestriction(UserManager.DISALLOW_APPS_CONTROL, false)
            setRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES, layer2On)
            setRestriction(UserManager.DISALLOW_CONFIG_DATE_TIME, layer2On)
            setRestriction(UserManager.DISALLOW_SAFE_BOOT, layer2On)
            // Only restrict floating windows when Layer 3 LockTask is active so normal app overlays work when L3=OFF
            setRestriction(UserManager.DISALLOW_CREATE_WINDOWS, layer3On)

            val restricted = activeNormalKiosk && config.isRestrictedState
            if (layer2On) {
                val disallowMobileConfig = restricted ||
                    config.mobileDataPolicyMode != PolicyConfigEntity.MOBILE_DATA_ENABLED ||
                    !config.allowMobileDataSettings
                setRestriction(UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS, disallowMobileConfig)
                setRestriction(UserManager.DISALLOW_CONFIG_WIFI, restricted || !config.allowWifiSettings)
                setRestriction(UserManager.DISALLOW_BLUETOOTH, restricted || !config.allowBluetooth)
                setRestriction(UserManager.DISALLOW_CONFIG_BLUETOOTH, restricted || !config.allowBluetooth)
                setRestriction(UserManager.DISALLOW_CONFIG_TETHERING, restricted || !config.allowHotspotSettings)
                manager.setCameraDisabled(adminComponent, restricted || !config.allowCamera)
                // NEVER mute microphone during normal kiosk or when phone calls / comms are allowed
                val disallowMicUnmute = restricted && !config.allowPhoneCalls && !config.allowAudioSpeakerTest
                setRestriction(UserManager.DISALLOW_UNMUTE_MICROPHONE, disallowMicUnmute)
                setRestriction(UserManager.DISALLOW_ADJUST_VOLUME, false)
                setRestriction(UserManager.DISALLOW_OUTGOING_CALLS, restricted || !config.allowPhoneCalls)
                setRestriction(UserManager.DISALLOW_SMS, restricted || !config.allowSmsMessaging)
                setRestriction(UserManager.DISALLOW_INSTALL_APPS, restricted || !config.allowAppInstallWorkflows)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    setRestriction(UserManager.DISALLOW_AIRPLANE_MODE, restricted || !config.allowAirplaneModeSettings)
                }
            } else {
                // Layer 2 is OFF (or Maintenance/Retired): Lift guard & connectivity restrictions cleanly
                setRestriction(UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS, false)
                setRestriction(UserManager.DISALLOW_CONFIG_WIFI, false)
                setRestriction(UserManager.DISALLOW_BLUETOOTH, false)
                setRestriction(UserManager.DISALLOW_CONFIG_BLUETOOTH, false)
                setRestriction(UserManager.DISALLOW_CONFIG_TETHERING, false)
                manager.setCameraDisabled(adminComponent, false)
                setRestriction(UserManager.DISALLOW_UNMUTE_MICROPHONE, false)
                setRestriction(UserManager.DISALLOW_OUTGOING_CALLS, false)
                setRestriction(UserManager.DISALLOW_SMS, false)
                setRestriction(UserManager.DISALLOW_INSTALL_APPS, false)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    setRestriction(UserManager.DISALLOW_AIRPLANE_MODE, false)
                }
            }

            // --- LAYER 3 (Enterprise Device Owner): LockTask Allowlist & System UI ---
            if (layer3On) {
                // Keep statusBarDisabled(false) while LockTask features govern the shade so the
                // Android Home button stays visible for returning from approved apps to ShieldKiosk!
                manager.setStatusBarDisabled(adminComponent, false)

                val effectiveAllowlist = buildEffectiveLockTaskAllowlist(config).toTypedArray()
                manager.setLockTaskPackages(adminComponent, effectiveAllowlist)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val lockTaskFlags = if (config.allowNotificationShade) {
                        DevicePolicyManager.LOCK_TASK_FEATURE_HOME or
                            DevicePolicyManager.LOCK_TASK_FEATURE_NOTIFICATIONS or
                            DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO
                    } else {
                        // Blocks Quick Settings, Notification Shade & Recent Apps while keeping
                        // Home button & status icons active so users can return from approved apps!
                        DevicePolicyManager.LOCK_TASK_FEATURE_HOME or
                            DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO
                    }
                    manager.setLockTaskFeatures(adminComponent, lockTaskFlags)
                }
            } else {
                manager.setLockTaskPackages(adminComponent, emptyArray())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    manager.setLockTaskFeatures(adminComponent, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
                }
                val disableShadeOutsideLockTask = activeNormalKiosk && layer2On && !config.allowNotificationShade
                manager.setStatusBarDisabled(adminComponent, disableShadeOutsideLockTask)
            }

            "Applied Enterprise POS Shield: L1 Home=${onOff(layer1On)}, L2 Guard=${onOff(layer2On)}, L3 LockTask=${onOff(layer3On)}."
        }.getOrElse { error ->
            "Applied POS Shield with DPC warning: ${error.localizedMessage}"
        }
    }

    /**
     * Called on `MainActivity` resume:
     * - If Layer 3 (`posLayer3LockTaskEnabled`) is **OFF** (or Maintenance / Retired / non-Device-Owner),
     *   NEVER starts LockTask—and if an old LockTask or consumer Screen Pin is still active, stops it!
     * - Only starts Enterprise LockTask when `posLayer3LockTaskEnabled == true` AND enrolled as
     *   **Enterprise Device Owner**!
     */
    fun engageLockTaskIfPermitted(activity: Activity, config: PolicyConfigEntity): Boolean {
        val shouldEngageLayer3 = config.posLayer3LockTaskEnabled &&
            !config.isMaintenanceMode &&
            !config.isDeviceRetired &&
            getEnrollmentMode() == EnrollmentMode.DEVICE_OWNER

        if (!shouldEngageLayer3) {
            if (isLockTaskCurrentlyActive()) {
                runCatching { activity.stopLockTask() }
            }
            return false
        }

        val manager = dpm ?: return false
        return runCatching {
            val allowlist = buildEffectiveLockTaskAllowlist(config).toTypedArray()
            manager.setLockTaskPackages(adminComponent, allowlist)
            if (manager.isLockTaskPermitted(appContext.packageName)) {
                if (!isLockTaskCurrentlyActive()) {
                    activity.startLockTask()
                }
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    fun bringKioskTaskToFront(taskId: Int): Boolean {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        return runCatching {
            am.moveTaskToFront(taskId, ActivityManager.MOVE_TASK_WITH_HOME)
            true
        }.getOrDefault(false)
    }

    // ==================== SECTION 6: MAINTENANCE MODE RECOVERY STATE MACHINE ====================

    /**
     * Enters `MAINTENANCE_MODE` predictably:
     * - Releases LockTask (`stopLockTask()` + empty `setLockTaskPackages`),
     * - Temporarily pauses Default Home & User Restrictions so IT can open Android Settings, install
     *   apps, or troubleshoot connectivity freely,
     * - **NEVER overwrites `posLayer1DefaultHomeEnabled`, `posLayer2AdminGuardEnabled`, or
     *   `posLayer3LockTaskEnabled`** and NEVER calls `activity.finish()`, so the device never gets
     *   stuck in an unusable half-locked state!
     */
    fun enterTemporaryMaintenanceMode(activity: Activity?, config: PolicyConfigEntity): String {
        releaseLockTaskCleanly(activity)
        val maintConfig = config.copy(
            isMaintenanceMode = true,
            kioskOperatingState = PolicyConfigEntity.STATE_MAINTENANCE
        )
        val note = applyEnterprisePolicies(maintConfig, activity)
        return "MAINTENANCE_MODE active: LockTask, Home trap & restrictions temporarily paused while preserving your saved POS Shield layer settings. ($note)"
    }

    /**
     * Leaves `MAINTENANCE_MODE` safely (Section 6 steps 1–7):
     * 1. Revalidates current administrator policies.
     * 2. Checks the 3 POS Shield layers **independently**.
     * 3. Restores ONLY the security layers configured as ON (if Layer 3 was OFF, LockTask stays OFF!).
     * 4. Preserves the approved application list.
     * 5. Verifies that if Layer 3 WAS configured ON, prerequisites still pass (otherwise safely
     *    leaves Layer 3 OFF with a clear admin message instead of bricking the device!).
     */
    fun exitMaintenanceAndRestoreConfiguredLayers(
        activity: Activity?,
        config: PolicyConfigEntity,
        authManager: AdminAuthenticationManager,
        crashRecoveryManager: CrashRecoveryManager
    ): LayerTransitionResult {
        val nowMs = System.currentTimeMillis()
        var targetLayer3 = config.posLayer3LockTaskEnabled
        var warningSuffix = ""

        if (targetLayer3) {
            val precheck = validateLockTaskPrerequisites(
                config.copy(isMaintenanceMode = false),
                authManager,
                crashRecoveryManager
            )
            if (!precheck.canActivateSafely) {
                targetLayer3 = false
                warningSuffix = " Note: Layer 3 LockTask was kept OFF because prerequisites changed (${precheck.blockingReasons.firstOrNull()})."
            }
        }

        val restoredConfig = config.copy(
            isMaintenanceMode = false,
            isDeviceRetired = false,
            posLayer3LockTaskEnabled = targetLayer3,
            isKioskLockActive = config.posLayer1DefaultHomeEnabled || config.posLayer2AdminGuardEnabled || targetLayer3,
            kioskOperatingState = when {
                targetLayer3 -> PolicyConfigEntity.STATE_LOCK_TASK_ENABLED
                config.posLayer1DefaultHomeEnabled || config.posLayer2AdminGuardEnabled ->
                    PolicyConfigEntity.STATE_NORMAL_KIOSK
                else -> PolicyConfigEntity.STATE_LOCK_TASK_DISABLED
            },
            lastPolicyAppliedAtMs = nowMs,
            updatedAtMs = nowMs
        )

        val dpcNote = applyEnterprisePolicies(restoredConfig, activity)
        if (targetLayer3 && activity != null) {
            engageLockTaskIfPermitted(activity, restoredConfig)
        } else {
            releaseLockTaskCleanly(activity)
        }

        return LayerTransitionResult(
            success = true,
            updatedConfig = restoredConfig,
            resultCode = "SUCCESS",
            userMessage = "Exited Maintenance Mode -> ${restoredConfig.kioskOperatingState} (L1=${onOff(restoredConfig.posLayer1DefaultHomeEnabled)}, L2=${onOff(restoredConfig.posLayer2AdminGuardEnabled)}, L3=${onOff(restoredConfig.posLayer3LockTaskEnabled)}). $dpcNote$warningSuffix"
        )
    }

    /**
     * Kept for backward-compatible callers/tests: restores configured POS Shield layers cleanly
     * (defaulting Layer 1 & Layer 2 ON if all layers were previously disabled on Admin Logout,
     * while NEVER forcing Layer 3 LockTask ON unless `config.posLayer3LockTaskEnabled` is true!).
     */
    fun reactivatePosKioskMode(activity: Activity?, config: PolicyConfigEntity): String {
        val restoreL1 = if (!config.posLayer1DefaultHomeEnabled && !config.posLayer2AdminGuardEnabled) {
            true
        } else {
            config.posLayer1DefaultHomeEnabled
        }
        val activeCfg = config.copy(
            isKioskLockActive = true,
            posLayer1DefaultHomeEnabled = restoreL1,
            isMaintenanceMode = false,
            isDeviceRetired = false,
            kioskOperatingState = if (config.posLayer3LockTaskEnabled) {
                PolicyConfigEntity.STATE_LOCK_TASK_ENABLED
            } else {
                PolicyConfigEntity.STATE_NORMAL_KIOSK
            }
        )
        val note = applyEnterprisePolicies(activeCfg, activity)
        if (activeCfg.posLayer3LockTaskEnabled && activity != null) {
            engageLockTaskIfPermitted(activity, activeCfg)
        } else {
            releaseLockTaskCleanly(activity)
        }
        return "Kiosk Mode restored (L1=${onOff(activeCfg.posLayer1DefaultHomeEnabled)}, L2=${onOff(activeCfg.posLayer2AdminGuardEnabled)}, L3=${onOff(activeCfg.posLayer3LockTaskEnabled)}). $note"
    }

    /**
     * Authenticated IT Admin Logout & Exit to Android's normal OS Home Launcher:
     * Releases LockTask and disables Home alias cleanly WITHOUT destroying `MainActivity` or wiping
     * approved apps so reopening ShieldKiosk always works smoothly!
     */
    fun deactivatePosKioskOnAdminLogout(activity: Activity?): String {
        releaseLockTaskCleanly(activity)
        enableHomeLauncherAlias(enabled = false)

        val manager = dpm
        if (getEnrollmentMode() == EnrollmentMode.DEVICE_OWNER && manager != null) {
            runCatching {
                manager.setStatusBarDisabled(adminComponent, false)
                manager.clearPackagePersistentPreferredActivities(adminComponent, appContext.packageName)
                setRestriction(UserManager.DISALLOW_APPS_CONTROL, false)
                setRestriction(UserManager.DISALLOW_CREATE_WINDOWS, false)
            }
        }

        // Open normal Android Home chooser/launcher without finishing MainActivity so recovery is effortless
        runCatching {
            val normalHomeIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            appContext.startActivity(normalHomeIntent)
        }

        return "IT Admin Logout complete: Entered Maintenance Mode and opened Android Home launcher."
    }

    /**
     * Permanent Device Retirement (`DEVICE_RETIREMENT_MODE`):
     * Lifts all 3 POS Shield layers, clears workspace photos, and relinquishes Device Owner / Admin.
     */
    fun retireDevicePermanently(
        activity: Activity?,
        mediaManager: KioskMediaManager? = null
    ): String {
        releaseLockTaskCleanly(activity)
        enableHomeLauncherAlias(enabled = false)
        val cleanedFiles = mediaManager?.clearWorkspaceMediaOnRetirement() ?: 0

        val manager = dpm
        val mode = getEnrollmentMode()
        if (manager != null) {
            runCatching {
                if (mode == EnrollmentMode.DEVICE_OWNER) {
                    manager.setStatusBarDisabled(adminComponent, false)
                    manager.setUninstallBlocked(adminComponent, appContext.packageName, false)
                    manager.setCameraDisabled(adminComponent, false)
                    manager.setLockTaskPackages(adminComponent, emptyArray())
                    manager.clearPackagePersistentPreferredActivities(adminComponent, appContext.packageName)

                    val restrictionsToClear = buildList {
                        add(UserManager.DISALLOW_APPS_CONTROL)
                        add(UserManager.DISALLOW_UNINSTALL_APPS)
                        add(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)
                        add(UserManager.DISALLOW_CONFIG_DATE_TIME)
                        add(UserManager.DISALLOW_CREATE_WINDOWS)
                        add(UserManager.DISALLOW_SAFE_BOOT)
                        add(UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS)
                        add(UserManager.DISALLOW_CONFIG_WIFI)
                        add(UserManager.DISALLOW_BLUETOOTH)
                        add(UserManager.DISALLOW_CONFIG_BLUETOOTH)
                        add(UserManager.DISALLOW_CONFIG_TETHERING)
                        add(UserManager.DISALLOW_UNMUTE_MICROPHONE)
                        add(UserManager.DISALLOW_OUTGOING_CALLS)
                        add(UserManager.DISALLOW_SMS)
                        add(UserManager.DISALLOW_INSTALL_APPS)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            add(UserManager.DISALLOW_AIRPLANE_MODE)
                        }
                    }
                    restrictionsToClear.forEach { key ->
                        runCatching { manager.clearUserRestriction(adminComponent, key) }
                    }

                    @Suppress("DEPRECATION")
                    runCatching { manager.clearDeviceOwnerApp(appContext.packageName) }
                }
                if (manager.isAdminActive(adminComponent)) {
                    runCatching { manager.removeActiveAdmin(adminComponent) }
                }
            }
        }

        return "Device permanently retired: All 3 POS Shield layers removed, Device Owner/Admin released, and $cleanedFiles workspace media files cleared."
    }

    // ==================== SECTION 3: LAUNCHING APPROVED APPLICATIONS ====================

    /**
     * Launches an IT-approved application (Smart Park, Google Photos, Google Chat, Messages, Phone,
     * Calculator, etc.) both when Layer 3 LockTask is OFF and when Layer 3 LockTask is ON:
     * 1. Verifies the package is in `approvedPackagesCsv`, installed, and launchable.
     * 2. If LockTask is currently active, verifies the app is LockTask-compatible (`lockTaskMode != "never"`),
     *    immediately syncs `dpm.setLockTaskPackages(buildEffectiveLockTaskAllowlist(config))`, and
     *    checks `dpm.isLockTaskPermitted(packageName)` BEFORE launching!
     * 3. Resolves explicit `ComponentName` fallback if `getLaunchIntentForPackage` is null.
     * 4. Launches from foreground `Activity` context (passing Android 14–16 BAL rules), requesting
     *    LockTask continuation on API 28+ when in Enterprise `LOCK_TASK_MODE_LOCKED`.
     */
    fun launchApprovedPackage(
        packageName: String,
        config: PolicyConfigEntity,
        callerContext: Context = appContext
    ): Result<Unit> {
        if (config.isDeviceRetired) {
            return Result.failure(IllegalStateException("Device has been permanently retired by IT."))
        }
        if (config.isRestrictedState && !config.isMaintenanceMode) {
            return Result.failure(IllegalStateException("Device is currently in IT Emergency Restricted State."))
        }
        val approvedSet = parseApprovedPackages(config.approvedPackagesCsv)
        if (packageName !in approvedSet) {
            return Result.failure(SecurityException("Application '$packageName' is blocked by IT policy."))
        }

        val compatibility = inspectPackageLockTaskCompatibility(packageName, isApprovedByIt = true)
        if (!compatibility.isInstalled || !compatibility.isLaunchable) {
            return Result.failure(
                IllegalArgumentException(
                    compatibility.lockTaskCompatibilityWarning
                        ?: "Application '$packageName' is not installed or has no launchable screen."
                )
            )
        }

        val lockState = getLockTaskModeState()
        if (lockState == ActivityManager.LOCK_TASK_MODE_PINNED &&
            getEnrollmentMode() != EnrollmentMode.DEVICE_OWNER
        ) {
            if (callerContext is Activity && !config.posLayer3LockTaskEnabled) {
                runCatching { callerContext.stopLockTask() }
            } else {
                return Result.failure(
                    IllegalStateException(
                        "Consumer single-app Screen Pinning is active on Android. Unpin screen first so external app '${compatibility.label}' can open."
                    )
                )
            }
        }

        val isEnterpriseLockTaskActive =
            config.posLayer3LockTaskEnabled || lockState == ActivityManager.LOCK_TASK_MODE_LOCKED

        if (isEnterpriseLockTaskActive && !compatibility.isCompatibleWithLockTask) {
            return Result.failure(
                IllegalStateException(
                    compatibility.lockTaskCompatibilityWarning
                        ?: "Application '${compatibility.label}' refuses to run under Lock Task Mode."
                )
            )
        }

        val manager = dpm
        if (getEnrollmentMode() == EnrollmentMode.DEVICE_OWNER && manager != null && config.posLayer3LockTaskEnabled) {
            val allowlist = buildEffectiveLockTaskAllowlist(config).toTypedArray()
            runCatching { manager.setLockTaskPackages(adminComponent, allowlist) }
            val permittedByOs = runCatching { manager.isLockTaskPermitted(packageName) }.getOrDefault(false)
            if (!permittedByOs) {
                return Result.failure(
                    IllegalStateException(
                        "Android DevicePolicyManager reported '$packageName' is not permitted in Lock Task Mode."
                    )
                )
            }
        }

        val launchIntent = buildResolvedLaunchIntent(packageName)
            ?: return Result.failure(
                IllegalArgumentException("Unable to build launch intent for '${compatibility.label}' ($packageName).")
            )

        return runCatching {
            if (callerContext is Activity) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_LOCKED
                ) {
                    val opts = ActivityOptions.makeBasic().setLockTaskEnabled(true).toBundle()
                    callerContext.startActivity(launchIntent, opts)
                } else {
                    callerContext.startActivity(launchIntent)
                }
            } else {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                appContext.startActivity(launchIntent)
            }
        }
    }

    /**
     * Builds the Android System **App Info** intent (`Settings.ACTION_APPLICATION_DETAILS_SETTINGS`)
     * for an approved package so terminal operators can clear cache or app data without IT login.
     */
    fun buildApprovedAppInfoIntent(packageName: String): Intent {
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Opens Android **App Info** for an IT-approved installed package after verifying kiosk state.
     * Note: If strict Layer 3 Enterprise LockTask is active, Android Settings cannot open inside
     * LockTask by design; Layer 1+2 normal kiosk mode opens App Info immediately.
     */
    fun prepareApprovedAppInfoIntent(
        packageName: String,
        config: PolicyConfigEntity,
        callerContext: Context = appContext
    ): Result<Intent> {
        if (config.isDeviceRetired) {
            return Result.failure(IllegalStateException("Device has been permanently retired by IT."))
        }
        if (config.isRestrictedState && !config.isMaintenanceMode) {
            return Result.failure(IllegalStateException("Device is currently in IT Emergency Restricted State."))
        }
        val approvedSet = parseApprovedPackages(config.approvedPackagesCsv)
        if (packageName !in approvedSet) {
            return Result.failure(SecurityException("Application '$packageName' is not approved by IT policy."))
        }
        if (!isPackageInstalled(packageName)) {
            return Result.failure(IllegalArgumentException("Application '$packageName' is not installed on this device."))
        }

        val lockState = getLockTaskModeState()
        if (lockState == ActivityManager.LOCK_TASK_MODE_LOCKED &&
            config.posLayer3LockTaskEnabled &&
            !config.isMaintenanceMode
        ) {
            return Result.failure(
                IllegalStateException("App Info is blocked while strict Layer 3 Lock Task Mode is active. Ask IT to disable Layer 3 or use Maintenance Mode.")
            )
        }
        if (lockState == ActivityManager.LOCK_TASK_MODE_PINNED &&
            callerContext is Activity &&
            !config.posLayer3LockTaskEnabled
        ) {
            runCatching { callerContext.stopLockTask() }
        }

        return Result.success(buildApprovedAppInfoIntent(packageName))
    }

    fun openApprovedAppInfo(
        packageName: String,
        config: PolicyConfigEntity,
        callerContext: Context = appContext
    ): Result<Unit> {
        val intentResult = prepareApprovedAppInfoIntent(packageName, config, callerContext)
        val appInfoIntent = intentResult.getOrElse { return Result.failure(it) }
        return runCatching {
            if (callerContext is Activity) {
                callerContext.startActivity(appInfoIntent)
            } else {
                appContext.startActivity(appInfoIntent)
            }
        }
    }

    private fun buildResolvedLaunchIntent(packageName: String): Intent? {
        val pm = appContext.packageManager
        pm.getLaunchIntentForPackage(packageName)?.let { return it }

        val activityInfo = resolveLauncherActivityInfo(packageName) ?: return null
        return Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            component = ComponentName(packageName, activityInfo.name)
        }
    }

    fun parseApprovedPackages(csv: String): Set<String> {
        return csv.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    fun encodeLayersCsv(l1: Boolean, l2: Boolean, l3: Boolean): String =
        "${if (l1) 1 else 0},${if (l2) 1 else 0},${if (l3) 1 else 0}"

    fun restoreLayersFromCsv(base: PolicyConfigEntity, csv: String): PolicyConfigEntity {
        val parts = csv.split(",")
        val l1 = parts.getOrNull(0)?.trim() != "0"
        val l2 = parts.getOrNull(1)?.trim() != "0"
        val l3 = parts.getOrNull(2)?.trim() == "1"
        return base.copy(
            posLayer1DefaultHomeEnabled = l1,
            posLayer2AdminGuardEnabled = l2,
            posLayer3LockTaskEnabled = l3,
            isKioskLockActive = l1 || l2 || l3
        )
    }

    private fun onOff(enabled: Boolean): String = if (enabled) "ON" else "OFF"

    private fun setRestriction(restrictionKey: String, disallow: Boolean) {
        val manager = dpm ?: return
        runCatching {
            if (disallow) {
                manager.addUserRestriction(adminComponent, restrictionKey)
            } else {
                manager.clearUserRestriction(adminComponent, restrictionKey)
            }
        }
    }

    fun enableHomeLauncherAlias(enabled: Boolean) {
        val newState = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        runCatching {
            appContext.packageManager.setComponentEnabledSetting(
                homeAliasComponent,
                newState,
                PackageManager.DONT_KILL_APP
            )
        }
    }

    companion object {
        private const val ANDROID_SETTINGS_PACKAGE = "com.android.settings"
        private const val LOCK_TASK_LAUNCH_MODE_NEVER_CONST = 1
    }
}
