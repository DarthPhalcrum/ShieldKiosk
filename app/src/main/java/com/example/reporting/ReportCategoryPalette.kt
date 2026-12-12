package com.example.reporting

import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.Color as ComposeColor
import com.example.audit.AuditLogManager

/**
 * Defines 6 unmistakable, accessible **Visual Category Color Groups** shared identically between
 * the Jetpack Compose Reports & Diagnostics UI and the exported Android PDF Diagnostic Reports so
 * IT Administrators can scan events by eye in seconds:
 * 1. Phone / Device Details & Baseline (Indigo)
 * 2. Tampering Errors / Security Holds / Critical Alerts (Crimson)
 * 3. Timestamps / Clock, Boot & Timezone Sync Events (Teal/Cyan)
 * 4. SIM Card Issues, Insertions & Slot Transitions (Amber/Orange)
 * 5. Data Usage & Hotspot Activity (Violet/Purple)
 * 6. Approved Communications & Operational Activity (Emerald/Green)
 */
enum class ReportVisualGroup(
    val keyCode: String,
    val displayTitle: String,
    val shortBadge: String,
    val accentHex: Int,
    val lightBgHex: Int,
    val darkBgHex: Int,
    val darkTextHex: Int
) {
    DEVICE_AND_BASELINE(
        keyCode = "DEVICE_BASELINE",
        displayTitle = "Phone Details & Baseline",
        shortBadge = "DEVICE / BASELINE",
        accentHex = 0xFF3730A3.toInt(),
        lightBgHex = 0xFFEEF2FF.toInt(),
        darkBgHex = 0xFF1E2547.toInt(),
        darkTextHex = 0xFF1E1B4B.toInt()
    ),
    SECURITY_AND_TAMPER(
        keyCode = "SECURITY_TAMPER",
        displayTitle = "Tamper Errors, Holds & Alerts",
        shortBadge = "SECURITY / HOLD",
        accentHex = 0xFFB91C1C.toInt(),
        lightBgHex = 0xFFFEF2F2.toInt(),
        darkBgHex = 0xFF42181E.toInt(),
        darkTextHex = 0xFF7F1D1D.toInt()
    ),
    CLOCK_AND_TIMESTAMPS(
        keyCode = "CLOCK_TIME",
        displayTitle = "Timestamps, Clock & Boot",
        shortBadge = "CLOCK / BOOT",
        accentHex = 0xFF0E7490.toInt(),
        lightBgHex = 0xFFECFEFF.toInt(),
        darkBgHex = 0xFF10323D.toInt(),
        darkTextHex = 0xFF164E63.toInt()
    ),
    SIM_EVENTS(
        keyCode = "SIM_ACTIVITY",
        displayTitle = "SIM Cards & Slot Issues",
        shortBadge = "SIM CARD",
        accentHex = 0xFFB45309.toInt(),
        lightBgHex = 0xFFFFFBEB.toInt(),
        darkBgHex = 0xFF3B280D.toInt(),
        darkTextHex = 0xFF78350F.toInt()
    ),
    DATA_AND_HOTSPOT(
        keyCode = "DATA_HOTSPOT",
        displayTitle = "Data Usage & Hotspot",
        shortBadge = "DATA / HOTSPOT",
        accentHex = 0xFF6D28D9.toInt(),
        lightBgHex = 0xFFF5F3FF.toInt(),
        darkBgHex = 0xFF2A1D4D.toInt(),
        darkTextHex = 0xFF4C1D95.toInt()
    ),
    COMMS_AND_OPERATIONS(
        keyCode = "COMMS_OPS",
        displayTitle = "Comms & Normal Operations",
        shortBadge = "COMMS / OPS",
        accentHex = 0xFF047857.toInt(),
        lightBgHex = 0xFFECFDF5.toInt(),
        darkBgHex = 0xFF0D3327.toInt(),
        darkTextHex = 0xFF064E3B.toInt()
    );

    fun composeAccentColor(): ComposeColor = ComposeColor(accentHex)
    fun composeLightBg(): ComposeColor = ComposeColor(lightBgHex)
    fun composeDarkBg(): ComposeColor = ComposeColor(darkBgHex)
    fun androidAccentColor(): Int = accentHex
    fun androidTintBgColor(): Int = lightBgHex
    fun androidDarkTextColor(): Int = darkTextHex

    companion object {
        fun classify(eventType: String, eventCategory: String = "", relatedService: String = ""): ReportVisualGroup {
            val type = eventType.uppercase()
            val cat = eventCategory.uppercase()
            val service = relatedService.uppercase()

            return when {
                // 1. Confirmed tampering / security holds / blocked & failed security attempts
                cat == AuditLogManager.Categories.CONFIRMED_SECURITY_EVENT ||
                    type.contains("SECURITY_HOLD") ||
                    type.contains("TAMPER") ||
                    type.contains("LOCKOUT") ||
                    type.contains("AUTH_FAILED") ||
                    type.contains("LOGIN_FAILED") ||
                    type.contains("POLICY_BLOCKED") ||
                    type.contains("APPLICATION_LAUNCH_FAILED") ||
                    type.contains("MANUAL_TIME_CHANGE") ||
                    type.contains("CLOCK_CHANGE_SOURCE_UNKNOWN") -> SECURITY_AND_TAMPER

                // 2. SIM events (after severe tamper/hold check or when SIM review)
                type.contains("SIM_") ||
                    type.contains("NETWORK_PROVIDER") ||
                    type.contains("TELEPHONY") ||
                    type.contains("NORMAL_DEVICE_RESTART_SIM") ||
                    service.contains("SIM") -> SIM_EVENTS

                // 3. Timestamps, Clock sync, Timezone, Boot & Shutdown events
                type.contains("CLOCK") ||
                    type.contains("TIME") ||
                    type.contains("BOOT") ||
                    type.contains("SHUTDOWN") ||
                    type.contains("RESTART") -> CLOCK_AND_TIMESTAMPS

                // 4. Data Usage & Hotspot
                type.contains("DATA_") ||
                    type.contains("HOTSPOT") ||
                    type.contains("APPLICATION_USAGE") ||
                    type.contains("NETWORK_TYPE") -> DATA_AND_HOTSPOT

                // 5. Phone / Device Baseline & Enrollment / Shield Configuration
                type.contains("BASELINE") ||
                    type.contains("DEVICE_") ||
                    type.contains("POS_SHIELD") ||
                    type.contains("LOCK_TASK") ||
                    type.contains("POLICY") -> DEVICE_AND_BASELINE

                // 6. Communications & Operational Events
                else -> COMMS_AND_OPERATIONS
            }
        }
    }
}
