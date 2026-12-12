package com.example.telemetry

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.example.data.PolicyConfigEntity
import java.net.NetworkInterface
import java.util.Collections

/**
 * WHAT THIS CLASS DOES (EXPLAINED FOR A BEGINNER):
 * Reads live phone health indicators (Battery, Wi-Fi, **Mobile Data**, Bluetooth, Airplane Mode,
 * and Mobile Hotspot) and builds narrow, safe Android Settings intents ONLY when IT policy allows.
 *
 * VERSION 2 MOBILE DATA ENHANCEMENT (SECTION 4):
 * - Independently reads whether **Mobile Data** is currently enabled (`readMobileDataState()`) and
 *   whether cellular transport is actively carrying internet traffic (`mobileNetworkConnected`).
 * - Honest OS Limitation: Since Android 5.0+, Google forbids ordinary apps from flipping the
 *   cellular radio ON/OFF silently in code. Instead, in Device Owner mode, `KioskPolicyManager`
 *   enforces `UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS` so employees cannot alter Mobile Data,
 *   and when IT allows employee access, `buildMobileDataSettingsIntent()` opens Android 10+'s
 *   narrow Internet Connectivity slice (`Settings.Panel.ACTION_INTERNET_CONNECTIVITY`) without
 *   exposing full system Settings!
 *
 * DEPENDENCIES:
 * Standard Android `ConnectivityManager`, `TelephonyManager`, `WifiManager`, `BluetoothManager`,
 * `BatteryManager`, and `Settings`.
 */
class DeviceStatusManager(private val context: Context) {

    private val appContext = context.applicationContext

    data class LiveDeviceTelemetry(
        val manufacturerAndModel: String,
        val androidVersionLabel: String,
        val apiLevel: Int,
        val batteryPercent: Int,
        val isCharging: Boolean,
        val wifiEnabled: Boolean,
        val wifiConnected: Boolean,
        val wifiNetworkNameLabel: String,
        val mobileNetworkConnected: Boolean,
        val isMobileDataSwitchEnabled: Boolean?,
        val mobileDataStatusLabel: String,
        val bluetoothSupported: Boolean,
        val bluetoothEnabled: Boolean,
        val bluetoothConnectedSummary: String,
        val isAirplaneModeOn: Boolean,
        val hotspotStatusLabel: String,
        val isHotspotLikelyActive: Boolean
    )

    fun captureTelemetry(): LiveDeviceTelemetry {
        val batteryStatus = appContext.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )
        val level = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPct = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else -1
        val statusInt = batteryStatus?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = statusInt == BatteryManager.BATTERY_STATUS_CHARGING ||
            statusInt == BatteryManager.BATTERY_STATUS_FULL

        val (wifiEnabled, wifiConnected, ssidLabel) = readWifiDetails()
        val mobileConnected = isCellularConnected()
        val (mobileSwitchEnabled, mobileStatusLabel) = readMobileDataState(mobileConnected)
        val (btSupported, btEnabled, btSummary) = readBluetoothDetails()
        val airplaneOn = readAirplaneMode()
        val (hotspotActive, hotspotLabel) = readHotspotStatus()

        return LiveDeviceTelemetry(
            manufacturerAndModel = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}",
            androidVersionLabel = "Android ${Build.VERSION.RELEASE}",
            apiLevel = Build.VERSION.SDK_INT,
            batteryPercent = batteryPct,
            isCharging = isCharging,
            wifiEnabled = wifiEnabled,
            wifiConnected = wifiConnected,
            wifiNetworkNameLabel = ssidLabel,
            mobileNetworkConnected = mobileConnected,
            isMobileDataSwitchEnabled = mobileSwitchEnabled,
            mobileDataStatusLabel = mobileStatusLabel,
            bluetoothSupported = btSupported,
            bluetoothEnabled = btEnabled,
            bluetoothConnectedSummary = btSummary,
            isAirplaneModeOn = airplaneOn,
            hotspotStatusLabel = hotspotLabel,
            isHotspotLikelyActive = hotspotActive
        )
    }

    /**
     * Reads whether the phone's Mobile Data switch is ON/OFF where Android exposes it (`API 26+`
     * with `READ_PHONE_STATE` or active cellular transport), labeling OS restrictions honestly.
     */
    private fun readMobileDataState(isCellularActive: Boolean): Pair<Boolean?, String> {
        val tm = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            ?: return null to "No Cellular Modem"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val readable = runCatching { tm.isDataEnabled }.getOrNull()
            if (readable != null) {
                val label = when {
                    readable && isCellularActive -> "ON • Active Cellular"
                    readable -> "ON • Standby (Wi-Fi Primary)"
                    else -> "OFF"
                }
                return readable to label
            }
        }

        return if (isCellularActive) {
            true to "ON • Active Cellular"
        } else {
            null to "Standby / OS Restricted"
        }
    }

    @Suppress("DEPRECATION")
    private fun readWifiDetails(): Triple<Boolean, Boolean, String> {
        val wifiManager =
            appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return Triple(false, false, "Wi-Fi Hardware Unavailable")

        val enabled = runCatching { wifiManager.isWifiEnabled }.getOrDefault(false)
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val wifiConnected = cm?.activeNetwork?.let { net ->
            cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } ?: false

        if (!enabled) return Triple(false, false, "Wi-Fi Turned Off")
        if (!wifiConnected) return Triple(true, false, "Enabled — Not Connected")

        val hasFineLocation = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val rawSsid = runCatching { wifiManager.connectionInfo?.ssid?.trim('"') }.getOrNull()
        val cleanLabel = when {
            !rawSsid.isNullOrBlank() && rawSsid != "<unknown ssid>" && rawSsid != "0x" -> rawSsid
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && !hasFineLocation ->
                "Connected (Grant Location to view SSID)"
            else -> "Connected (SSID Masked by OS)"
        }
        return Triple(true, true, cleanLabel)
    }

    private fun isCellularConnected(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val net = cm.activeNetwork ?: return false
        return cm.getNetworkCapabilities(net)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
    }

    private fun readBluetoothDetails(): Triple<Boolean, Boolean, String> {
        val btManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter ?: return Triple(false, false, "No Bluetooth Hardware")
        val enabled = runCatching { adapter.isEnabled }.getOrDefault(false)
        if (!enabled) return Triple(true, false, "Disabled")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                return Triple(true, true, "Enabled (Bonded devices require Bluetooth permission)")
            }
        }

        val bondedNames = runCatching {
            adapter.bondedDevices?.take(3)?.mapNotNull { it.name?.ifBlank { "Paired Device" } }
        }.getOrNull().orEmpty()

        val summary = if (bondedNames.isEmpty()) {
            "Enabled (0 paired devices visible)"
        } else {
            "Enabled • Paired: ${bondedNames.joinToString(", ")}"
        }
        return Triple(true, true, summary)
    }

    private fun readAirplaneMode(): Boolean {
        return runCatching {
            Settings.Global.getInt(
                appContext.contentResolver,
                Settings.Global.AIRPLANE_MODE_ON,
                0
            ) != 0
        }.getOrDefault(false)
    }

    private fun readHotspotStatus(): Pair<Boolean, String> {
        val activeApInterface = runCatching {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            interfaces.firstOrNull { iface ->
                iface.isUp && (
                    iface.name.startsWith("ap", ignoreCase = true) ||
                        iface.name.startsWith("swlan", ignoreCase = true) ||
                        iface.name.startsWith("rndis", ignoreCase = true) ||
                        iface.name.contains("wlan1", ignoreCase = true)
                    )
            }?.name
        }.getOrNull()

        return if (activeApInterface != null) {
            true to "Active ($activeApInterface) • Per-client traffic hidden by OS"
        } else {
            false to "Inactive"
        }
    }

    // -------------------- SAFE POLICY-CONTROLLED INTENTS --------------------

    fun buildWifiSettingsIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_WIFI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Opens Android 10+'s narrow Internet Connectivity bottom-sheet slice (which lets an authorized
     * user view/toggle Mobile Data WITHOUT opening the full Android Settings app!), falling back to
     * Data Roaming / Wireless Settings on older Android 7.0–9.0 devices.
     */
    fun buildMobileDataSettingsIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Settings.ACTION_DATA_ROAMING_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun buildBluetoothSettingsIntent(): Intent =
        Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun buildAirplaneSettingsIntent(): Intent =
        Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun buildHotspotSettingsIntent(): Intent {
        val tetherIntent = Intent(Intent.ACTION_MAIN).apply {
            component = ComponentName("com.android.settings", "com.android.settings.TetherSettings")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tetherIntent.resolveActivity(appContext.packageManager) != null) {
            tetherIntent
        } else {
            Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun buildDialerIntent(phoneNumber: String = ""): Intent {
        val uri = if (phoneNumber.isBlank()) Uri.parse("tel:") else Uri.parse("tel:${Uri.encode(phoneNumber)}")
        return Intent(Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun buildSmsComposeIntent(phoneNumber: String = ""): Intent {
        val uri = Uri.parse("smsto:${Uri.encode(phoneNumber)}")
        return Intent(Intent.ACTION_SENDTO, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun resolveSystemCalculatorIntent(): Intent? {
        val calcIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_APP_CALCULATOR)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (calcIntent.resolveActivity(appContext.packageManager) != null) calcIntent else null
    }

    fun resolveSystemCalendarIntent(): Intent? {
        val calIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_APP_CALENDAR)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (calIntent.resolveActivity(appContext.packageManager) != null) calIntent else null
    }

    fun resolveSystemAlarmIntent(): Intent? {
        val alarmIntent = Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (alarmIntent.resolveActivity(appContext.packageManager) != null) alarmIntent else null
    }

    /**
     * Reads device identification, transparently labeling hardware serial as:
     * - "AUTOMATICALLY DETECTED" (if read from Android OS APIs)
     * - "IT-REGISTERED" (if registered by authenticated IT admin override)
     * - "UNVERIFIED" (if restricted on Android 10+ without IT override)
     */
    fun readHardwareIdentifiers(policyConfig: PolicyConfigEntity): HardwareIdentityInfo {
        var detectedSerial: String? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val hasPhonePerm = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.READ_PHONE_STATE
            ) == PackageManager.PERMISSION_GRANTED
            if (hasPhonePerm) {
                detectedSerial = runCatching { Build.getSerial() }.getOrNull()
            }
        }
        if (detectedSerial.isNullOrBlank() || detectedSerial == Build.UNKNOWN) {
            @Suppress("DEPRECATION")
            detectedSerial = if (Build.SERIAL != Build.UNKNOWN) Build.SERIAL else null
        }

        val hasManualOverride = policyConfig.manualDeviceSerial.isNotBlank()
        val effectiveSerial = when {
            hasManualOverride -> policyConfig.manualDeviceSerial
            !detectedSerial.isNullOrBlank() && detectedSerial != Build.UNKNOWN -> detectedSerial
            else -> "Unavailable (Restricted on Android 10+)"
        }

        val serialSource = when {
            hasManualOverride -> "IT-REGISTERED"
            !detectedSerial.isNullOrBlank() && detectedSerial != Build.UNKNOWN -> "AUTOMATICALLY DETECTED"
            else -> "UNVERIFIED"
        }

        val assetTag = policyConfig.manualAssetTag.ifBlank { "Unassigned" }
        val assetTagSource = if (policyConfig.manualAssetTag.isNotBlank()) "IT-REGISTERED" else "UNVERIFIED"

        return HardwareIdentityInfo(
            effectiveSerial = effectiveSerial,
            detectedSerial = detectedSerial,
            serialSource = serialSource,
            assetTag = assetTag,
            assetTagSource = assetTagSource,
            manufacturer = Build.MANUFACTURER.replaceFirstChar { it.uppercase() },
            model = Build.MODEL,
            hardware = Build.HARDWARE,
            fingerprint = Build.FINGERPRINT,
            androidVersion = "Android ${Build.VERSION.RELEASE}",
            sdkInt = Build.VERSION.SDK_INT
        )
    }

    data class HardwareIdentityInfo(
        val effectiveSerial: String,
        val detectedSerial: String?,
        val serialSource: String, // "AUTOMATICALLY DETECTED", "IT-REGISTERED", "UNVERIFIED"
        val assetTag: String,
        val assetTagSource: String,
        val manufacturer: String,
        val model: String,
        val hardware: String,
        val fingerprint: String,
        val androidVersion: String,
        val sdkInt: Int
    )
}
