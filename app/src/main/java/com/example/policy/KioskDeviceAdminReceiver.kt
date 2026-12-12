package com.example.policy

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * WHAT THIS CLASS DOES:
 * Acts as ShieldKiosk's official "badge receiver" (`DeviceAdminReceiver`) for Android Enterprise
 * device management.
 *
 * WHY WE NEED IT:
 * Android does not let just any app lock the Home button or block app uninstallation—otherwise
 * malicious apps could trap users! Instead, Android requires an app to declare a
 * `DeviceAdminReceiver` in `AndroidManifest.xml`, and an IT administrator must explicitly enroll
 * it on a company-owned device (using a QR code, Zero-Touch enrollment, or the ADB command:
 * `adb shell dpm set-device-owner com.aistudio.shieldkiosk.mrxkpq/com.example.policy.KioskDeviceAdminReceiver`).
 *
 * WHICH COMPONENTS USE IT:
 * Referenced by the Android OS and `KioskPolicyManager`.
 *
 * IMPORTANT LIMITATIONS:
 * Merely installing the APK does NOT automatically activate `DeviceAdminReceiver` as Device Owner.
 * Until IT provisions the device, `KioskPolicyManager` operates in transparent Standard Fallback mode.
 *
 * SENSITIVE INFORMATION:
 * Receives system lifecycle callbacks for enterprise policy activation/deactivation only.
 */
class KioskDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
    }

    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        super.onProfileProvisioningComplete(context, intent)
    }

    companion object {
        fun getComponentName(context: Context): ComponentName {
            return ComponentName(context.applicationContext, KioskDeviceAdminReceiver::class.java)
        }
    }
}
