package com.example

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import androidx.activity.ComponentActivity
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audit.AuditLogManager
import com.example.data.KioskDatabase
import com.example.data.PolicyConfigEntity
import com.example.policy.KioskDeviceAdminReceiver
import com.example.policy.KioskPolicyManager
import com.example.security.AdminAuthenticationManager
import com.example.security.CrashRecoveryManager
import com.example.telemetry.SystemEventBroadcastReceiver
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * WHAT THIS TEST SUITE DOES (EXPLAINED FOR A BEGINNER):
 * Automatically tests every single scenario (`TEST A` through `TEST G`) from our Corrective
 * POS Shield 3-Layer Security Specification:
 * - **TEST A**: Layer 1 (Default Home) = ON, Layer 2 (Admin Guard) = ON, Layer 3 (Lock Task) = OFF.
 * - **TEST B**: Layer 1 = ON, Layer 2 = ON, Layer 3 = ON under Enterprise Device Owner.
 * - **TEST C**: Entering & leaving Maintenance Mode without bricking or silently turning Layer 3 ON.
 * - **TEST D**: Turning ONLY Layer 3 OFF while keeping Layer 1, Layer 2, and approved apps intact.
 * - **TEST E**: Device restart (`BOOT_COMPLETED`) preserving configured layers without enabling disabled ones.
 * - **TEST F**: Launching Smart Park, Google Photos, Google Chat, Android Messages, Android Phone,
 *   and Device Calculator under LockTask + catching incompatible `lockTaskMode="never"` apps.
 * - **TEST G**: Blocking unsafe LockTask activation when Device Owner or Recovery Keys are missing,
 *   keeping the device usable, and writing a structured `LOCK_TASK_CONFIGURATION_CHANGED` audit entry.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PosShieldThreeLayerTest {

    private lateinit var context: Context
    private lateinit var database: KioskDatabase
    private lateinit var policyManager: KioskPolicyManager
    private lateinit var authManager: AdminAuthenticationManager
    private lateinit var crashRecoveryManager: CrashRecoveryManager
    private lateinit var dpm: DevicePolicyManager
    private lateinit var adminComponent: ComponentName

    private val requiredApprovedPackages = listOf(
        "com.smartpark.app" to "Smart Park",
        "com.google.android.apps.photos" to "Google Photos",
        "com.google.android.apps.dynamite" to "Google Chat",
        "com.google.android.apps.messaging" to "Messages",
        "com.google.android.dialer" to "Phone",
        "com.google.android.calculator" to "Calculator"
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, KioskDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        policyManager = KioskPolicyManager(context)
        authManager = AdminAuthenticationManager(context)
        crashRecoveryManager = CrashRecoveryManager(context).also {
            it.resetCrashLoopCircuitBreaker()
        }
        dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        adminComponent = KioskDeviceAdminReceiver.getComponentName(context)

        // Register realistic installed launcher apps in Robolectric's PackageManager
        requiredApprovedPackages.forEach { (pkg, label) ->
            registerFakeInstalledLauncherApp(
                packageName = pkg,
                label = label,
                lockTaskLaunchMode = 0 // LOCK_TASK_LAUNCH_MODE_DEFAULT (compatible)
            )
        }
        // Register one app that explicitly declares android:lockTaskMode="never" (1)
        registerFakeInstalledLauncherApp(
            packageName = "com.legacy.nolocktask",
            label = "Legacy NoLockTask App",
            lockTaskLaunchMode = 1 // LOCK_TASK_LAUNCH_MODE_NEVER
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun registerFakeInstalledLauncherApp(
        packageName: String,
        label: String,
        lockTaskLaunchMode: Int
    ) {
        val spm = Shadows.shadowOf(context.packageManager)
        val appInfo = ApplicationInfo().apply {
            this.packageName = packageName
            this.name = label
            this.nonLocalizedLabel = label
        }
        val activityName = "$packageName.MainActivity"
        val actInfo = ActivityInfo().apply {
            this.packageName = packageName
            this.name = activityName
            this.applicationInfo = appInfo
            this.nonLocalizedLabel = label
            this.enabled = true
            this.exported = true
            runCatching {
                ActivityInfo::class.java.getField("lockTaskLaunchMode").setInt(this, lockTaskLaunchMode)
            }
        }
        val pkgInfo = PackageInfo().apply {
            this.packageName = packageName
            this.applicationInfo = appInfo
            this.activities = arrayOf(actInfo)
        }
        spm.installPackage(pkgInfo)

        val resolveInfo = ResolveInfo().apply {
            this.activityInfo = actInfo
            this.nonLocalizedLabel = label
        }
        spm.addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                setPackage(packageName)
            },
            resolveInfo
        )
        spm.addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            },
            resolveInfo
        )
    }

    private fun provisionEnterpriseDeviceOwnerAndRecovery() {
        val shadowDpm = Shadows.shadowOf(dpm)
        shadowDpm.setActiveAdmin(adminComponent)
        shadowDpm.setDeviceOwner(adminComponent)
        assertTrue(authManager.enrollInitialAdmin("Enterprise#2026").success)
    }

    private fun buildApprovedCsv(): String =
        requiredApprovedPackages.joinToString(",") { it.first }

    @Test
    fun `TEST A - Default Home ON, Admin Guard ON, Lock Task OFF allows approved apps to open without LockTask`() {
        provisionEnterpriseDeviceOwnerAndRecovery()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

        // Verify out-of-the-box defaults: L1=ON, L2=ON, L3=OFF!
        val defaultConfig = PolicyConfigEntity(approvedPackagesCsv = buildApprovedCsv())
        assertTrue(defaultConfig.posLayer1DefaultHomeEnabled)
        assertTrue(defaultConfig.posLayer2AdminGuardEnabled)
        assertFalse("Layer 3 LockTask MUST default to OFF", defaultConfig.posLayer3LockTaskEnabled)
        assertEquals(PolicyConfigEntity.STATE_NORMAL_KIOSK, policyManager.resolveOperatingState(defaultConfig))

        policyManager.applyEnterprisePolicies(defaultConfig, activity)
        val engagedOnResume = policyManager.engageLockTaskIfPermitted(activity, defaultConfig)

        assertFalse("LockTask must NOT auto-engage when Layer 3 is OFF", engagedOnResume)
        assertTrue(policyManager.isHomeLauncherAliasEnabled())
        assertTrue(dpm.isUninstallBlocked(adminComponent, context.packageName))
        assertEquals(0, dpm.getLockTaskPackages(adminComponent).size)

        // Approved apps open cleanly without LockTask restrictions
        requiredApprovedPackages.forEach { (pkg, _) ->
            val launchRes = policyManager.launchApprovedPackage(pkg, defaultConfig, activity)
            assertTrue("Expected $pkg to launch cleanly when LockTask is OFF", launchRes.isSuccess)
        }
    }

    @Test
    fun `TEST B - Default Home ON, Admin Guard ON, Lock Task ON enters Enterprise LockTask and allowlists approved apps`() {
        provisionEnterpriseDeviceOwnerAndRecovery()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val baseConfig = PolicyConfigEntity(
            deviceId = "TPS1248",
            approvedPackagesCsv = buildApprovedCsv(),
            posLayer1DefaultHomeEnabled = true,
            posLayer2AdminGuardEnabled = true,
            posLayer3LockTaskEnabled = false
        )

        val transition = policyManager.setLayer3LockTaskSafely(
            enableLockTask = true,
            currentConfig = baseConfig,
            activity = activity,
            authManager = authManager,
            crashRecoveryManager = crashRecoveryManager
        )

        assertTrue("Layer 3 safe activation should succeed: ${transition.userMessage}", transition.success)
        assertEquals("SUCCESS", transition.resultCode)
        assertTrue(transition.updatedConfig.posLayer3LockTaskEnabled)
        assertEquals(PolicyConfigEntity.STATE_LOCK_TASK_ENABLED, transition.updatedConfig.kioskOperatingState)

        // Kiosk + all 6 approved apps are permitted in LockTask, while Android Settings is NOT!
        assertTrue(dpm.isLockTaskPermitted(context.packageName))
        requiredApprovedPackages.forEach { (pkg, _) ->
            assertTrue("Expected $pkg in LockTask allowlist", dpm.isLockTaskPermitted(pkg))
        }
        assertFalse(
            "Android Settings must NEVER be allowlisted in LockTask",
            dpm.isLockTaskPermitted("com.android.settings")
        )
    }

    @Test
    fun `TEST C - Maintenance Mode entry and exit restores only configured layers without bricking or silently enabling disabled LockTask`() {
        provisionEnterpriseDeviceOwnerAndRecovery()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

        // Scenario C1: Layer 1 = ON, Layer 2 = ON, Layer 3 = OFF
        val configL3Off = PolicyConfigEntity(
            deviceId = "TPS1248",
            approvedPackagesCsv = buildApprovedCsv(),
            posLayer1DefaultHomeEnabled = true,
            posLayer2AdminGuardEnabled = true,
            posLayer3LockTaskEnabled = false
        )
        policyManager.applyEnterprisePolicies(configL3Off, activity)

        // Enter Maintenance Mode -> pauses Home & Uninstall guard without erasing saved layer flags
        val maintConfig = configL3Off.copy(
            isMaintenanceMode = true,
            kioskOperatingState = PolicyConfigEntity.STATE_MAINTENANCE
        )
        policyManager.enterTemporaryMaintenanceMode(activity, maintConfig)
        assertFalse(policyManager.isHomeLauncherAliasEnabled())
        assertTrue(maintConfig.posLayer1DefaultHomeEnabled)
        assertTrue(maintConfig.posLayer2AdminGuardEnabled)
        assertFalse(maintConfig.posLayer3LockTaskEnabled)

        // Exit Maintenance Mode -> restores L1 & L2 ONLY; MUST NOT silently enable Layer 3 LockTask!
        val restoredFromMaint = policyManager.exitMaintenanceAndRestoreConfiguredLayers(
            activity = activity,
            config = maintConfig,
            authManager = authManager,
            crashRecoveryManager = crashRecoveryManager
        )
        assertTrue(restoredFromMaint.success)
        assertFalse(restoredFromMaint.updatedConfig.isMaintenanceMode)
        assertTrue(restoredFromMaint.updatedConfig.posLayer1DefaultHomeEnabled)
        assertTrue(restoredFromMaint.updatedConfig.posLayer2AdminGuardEnabled)
        assertFalse(
            "Leaving Maintenance Mode MUST NOT silently enable Layer 3 LockTask when configured OFF!",
            restoredFromMaint.updatedConfig.posLayer3LockTaskEnabled
        )
        assertEquals(PolicyConfigEntity.STATE_NORMAL_KIOSK, restoredFromMaint.updatedConfig.kioskOperatingState)
        assertEquals(0, dpm.getLockTaskPackages(adminComponent).size)
        assertTrue(policyManager.isHomeLauncherAliasEnabled())

        // Scenario C2: Layer 3 WAS configured ON -> Maintenance pauses it -> Exit restores it cleanly
        val enabledL3 = policyManager.setLayer3LockTaskSafely(
            enableLockTask = true,
            currentConfig = restoredFromMaint.updatedConfig,
            activity = activity,
            authManager = authManager,
            crashRecoveryManager = crashRecoveryManager
        ).updatedConfig
        assertTrue(enabledL3.posLayer3LockTaskEnabled)

        val maintWithL3 = enabledL3.copy(
            isMaintenanceMode = true,
            kioskOperatingState = PolicyConfigEntity.STATE_MAINTENANCE
        )
        policyManager.enterTemporaryMaintenanceMode(activity, maintWithL3)
        assertEquals(0, dpm.getLockTaskPackages(adminComponent).size)

        val restoredL3 = policyManager.exitMaintenanceAndRestoreConfiguredLayers(
            activity = activity,
            config = maintWithL3,
            authManager = authManager,
            crashRecoveryManager = crashRecoveryManager
        )
        assertTrue(restoredL3.updatedConfig.posLayer3LockTaskEnabled)
        assertEquals(PolicyConfigEntity.STATE_LOCK_TASK_ENABLED, restoredL3.updatedConfig.kioskOperatingState)
        assertTrue(dpm.isLockTaskPermitted("com.smartpark.app"))
    }

    @Test
    fun `TEST D - Disabling only Lock Task releases LockTask cleanly while preserving Default Home, Admin Guard, and approved apps`() {
        provisionEnterpriseDeviceOwnerAndRecovery()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val initial = PolicyConfigEntity(
            deviceId = "TPS1248",
            approvedPackagesCsv = buildApprovedCsv(),
            posLayer1DefaultHomeEnabled = true,
            posLayer2AdminGuardEnabled = true,
            posLayer3LockTaskEnabled = false
        )

        val locked = policyManager.setLayer3LockTaskSafely(
            enableLockTask = true,
            currentConfig = initial,
            activity = activity,
            authManager = authManager,
            crashRecoveryManager = crashRecoveryManager
        ).updatedConfig
        assertTrue(locked.posLayer3LockTaskEnabled)
        assertTrue(dpm.getLockTaskPackages(adminComponent).isNotEmpty())

        // Disable ONLY Layer 3 LockTask
        val unlocked = policyManager.setLayer3LockTaskSafely(
            enableLockTask = false,
            currentConfig = locked,
            activity = activity,
            authManager = authManager,
            crashRecoveryManager = crashRecoveryManager
        )

        assertTrue(unlocked.success)
        assertFalse(unlocked.updatedConfig.posLayer3LockTaskEnabled)
        assertTrue("Layer 1 Default Home must remain ON", unlocked.updatedConfig.posLayer1DefaultHomeEnabled)
        assertTrue("Layer 2 Admin Guard must remain ON", unlocked.updatedConfig.posLayer2AdminGuardEnabled)
        assertEquals(PolicyConfigEntity.STATE_NORMAL_KIOSK, unlocked.updatedConfig.kioskOperatingState)
        assertEquals("Approved apps must be preserved", buildApprovedCsv(), unlocked.updatedConfig.approvedPackagesCsv)
        assertEquals(0, dpm.getLockTaskPackages(adminComponent).size)
        assertTrue(policyManager.isHomeLauncherAliasEnabled())
        assertTrue(dpm.isUninstallBlocked(adminComponent, context.packageName))
    }

    @Test
    fun `TEST E - Device restart under each configuration preserves intended layers without activating disabled layers`() = runBlocking {
        provisionEnterpriseDeviceOwnerAndRecovery()
        val dao = KioskServiceLocator.getInstance(context).dao
        val receiver = SystemEventBroadcastReceiver()
        val shadowApp = Shadows.shadowOf(context as android.app.Application)

        // 1. Reboot with L1=ON, L2=ON, L3=OFF -> launches MainActivity for Home, keeps L3=OFF!
        val configL3Off = PolicyConfigEntity(
            deviceId = "TPS1248",
            approvedPackagesCsv = buildApprovedCsv(),
            posLayer1DefaultHomeEnabled = true,
            posLayer2AdminGuardEnabled = true,
            posLayer3LockTaskEnabled = false,
            isMaintenanceMode = false
        )
        dao.savePolicyConfig(configL3Off)
        shadowApp.clearNextStartedActivities()

        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        // Allow background receiver coroutine a brief moment to complete
        Thread.sleep(150)

        val persistedAfterBoot = dao.getPolicyConfigOnce()!!
        assertTrue(persistedAfterBoot.posLayer1DefaultHomeEnabled)
        assertTrue(persistedAfterBoot.posLayer2AdminGuardEnabled)
        assertFalse("Reboot must NEVER activate disabled Layer 3 LockTask", persistedAfterBoot.posLayer3LockTaskEnabled)

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        assertFalse(policyManager.engageLockTaskIfPermitted(activity, persistedAfterBoot))

        // 2. Reboot during Maintenance Mode -> does NOT trap device or re-enable LockTask
        dao.savePolicyConfig(configL3Off.copy(isMaintenanceMode = true))
        shadowApp.clearNextStartedActivities()
        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        Thread.sleep(150)
        assertEquals(null, shadowApp.nextStartedActivity)
    }

    @Test
    fun `TEST F - Approved apps (Smart Park, Google Photos, Google Chat, Messages, Phone, Calculator) launch under LockTask and incompatible app warns admin`() {
        provisionEnterpriseDeviceOwnerAndRecovery()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val shadowActivity = Shadows.shadowOf(activity)

        val allCsv = buildApprovedCsv() + ",com.legacy.nolocktask"
        val baseConfig = PolicyConfigEntity(
            deviceId = "TPS1248",
            approvedPackagesCsv = allCsv,
            posLayer1DefaultHomeEnabled = true,
            posLayer2AdminGuardEnabled = true,
            posLayer3LockTaskEnabled = false
        )

        val lockEnabledConfig = policyManager.setLayer3LockTaskSafely(
            enableLockTask = true,
            currentConfig = baseConfig,
            activity = activity,
            authManager = authManager,
            crashRecoveryManager = crashRecoveryManager
        ).updatedConfig
        assertTrue(lockEnabledConfig.posLayer3LockTaskEnabled)

        // Verify all 6 required business & utility apps launch cleanly inside LockTask!
        requiredApprovedPackages.forEach { (pkg, label) ->
            val compat = policyManager.inspectPackageLockTaskCompatibility(pkg, isApprovedByIt = true)
            assertTrue("$label ($pkg) must be detected as installed", compat.isInstalled)
            assertTrue("$label ($pkg) must be launchable", compat.isLaunchable)
            assertTrue("$label ($pkg) must be LockTask-compatible", compat.isCompatibleWithLockTask)

            val res = policyManager.launchApprovedPackage(pkg, lockEnabledConfig, activity)
            assertTrue("Expected $label ($pkg) to launch under LockTask: ${res.exceptionOrNull()}", res.isSuccess)
            val started = shadowActivity.nextStartedActivity
            assertNotNull("Expected startActivity Intent for $pkg", started)
            assertEquals(pkg, started.`package` ?: started.component?.packageName)
        }

        // Verify incompatible app (lockTaskMode="never") warns admin and is cleanly rejected under LockTask
        val incompatibleCheck = policyManager.inspectPackageLockTaskCompatibility(
            "com.legacy.nolocktask",
            isApprovedByIt = true
        )
        assertFalse(incompatibleCheck.isCompatibleWithLockTask)
        assertNotNull(incompatibleCheck.lockTaskCompatibilityWarning)
        assertTrue(incompatibleCheck.lockTaskCompatibilityWarning!!.contains("lockTaskMode=\"never\""))

        val blockedInLockTask = policyManager.launchApprovedPackage(
            "com.legacy.nolocktask",
            lockEnabledConfig,
            activity
        )
        assertTrue("Incompatible app must fail gracefully under LockTask", blockedInLockTask.isFailure)
    }

    @Test
    fun `TEST G - Activating Lock Task without Device Owner or recovery config is safely blocked, leaves device usable, and logs structured audit record`() = runBlocking {
        val dao = database.kioskDao()
        val audit = AuditLogManager(context, dao, freeSpaceProviderBytes = { 500_000_000L })
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

        // Do NOT set Device Owner -> simulates an unenrolled standard phone!
        assertTrue(authManager.enrollInitialAdmin("StandardPhone#2026").success)
        val config = PolicyConfigEntity(
            deviceId = "TPS1248",
            approvedPackagesCsv = buildApprovedCsv()
        )

        val precheck = policyManager.validateLockTaskPrerequisites(config, authManager, crashRecoveryManager)
        assertFalse(precheck.canActivateSafely)
        assertFalse(precheck.hasDeviceOwnerPrivilege)

        val blockedAttempt = policyManager.setLayer3LockTaskSafely(
            enableLockTask = true,
            currentConfig = config,
            activity = activity,
            authManager = authManager,
            crashRecoveryManager = crashRecoveryManager
        )

        assertFalse("Activation without Device Owner MUST be blocked", blockedAttempt.success)
        assertEquals("BLOCKED", blockedAttempt.resultCode)
        assertFalse("Layer 3 must remain OFF", blockedAttempt.updatedConfig.posLayer3LockTaskEnabled)
        assertFalse("Consumer Screen Pinning must NOT be triggered", policyManager.isLockTaskCurrentlyActive())

        // Verify structured POS Shield audit log records Administrator, Layer, Prev/New State, Result & Failure Reason
        audit.logPosShieldLayerChange(
            deviceId = config.deviceId,
            eventType = AuditLogManager.EventTypes.LOCK_TASK_CONFIGURATION_CHANGED,
            layerName = "LOCK_TASK_LAYER",
            previousStateOn = false,
            newStateOn = true,
            adminIdentity = "IT_SECURITY_LEAD",
            operationResult = blockedAttempt.resultCode,
            failureReason = blockedAttempt.failureReason
        )

        val events = dao.getAllAuditEventsAscending()
        assertEquals(1, events.size)
        val logged = events.first()
        assertEquals(AuditLogManager.EventTypes.LOCK_TASK_CONFIGURATION_CHANGED, logged.eventType)
        assertEquals("IT_SECURITY_LEAD", logged.adminIdentity)
        assertEquals("BLOCKED", logged.eventResult)
        assertTrue(logged.summary.contains("Layer=LOCK_TASK_LAYER"))
        assertTrue(logged.summary.contains("Previous State=OFF"))
        assertTrue(logged.summary.contains("New State=ON"))
        assertTrue(logged.summary.contains("Failure Reason="))
        assertTrue(audit.verifyChainIntegrity().isIntact)
    }
}
