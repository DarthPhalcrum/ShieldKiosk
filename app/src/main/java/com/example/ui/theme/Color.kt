package com.example.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * WHAT THIS FILE DOES:
 * Defines ShieldKiosk's color palette AND our 3 distinct **Feature Role Color Families**:
 * 1. **Daily Utilities (Emerald/Teal Family)**: Messages, Calls, Calculator, Calendar, Alarm —
 *    grouped with the exact same unmistakable green-teal color scheme so any employee can spot
 *    everyday communication & time/math tools immediately.
 * 2. **User Device Functions (Cobalt/Sky Blue Family)**: Wi-Fi, Bluetooth, Camera & Docs,
 *    Photo Viewer, Speaker/Mic, Airplane Status, Hotspot — grouped in clean cobalt blue.
 * 3. **IT Administrator & Lockdown Controls (Amber/Gold Authority Family)**: IT Admin Login,
 *    POS Lockdown Shield, Admin Console Settings, PDF Audit Reports, and IT Logout/Exit —
 *    uniquely styled in warm Amber-Gold so restricted IT controls never look like ordinary user buttons!
 */

// Base Dark Enterprise Palette (Default Mode)
val DarkNavyPrimary = Color(0xFF93C5FD)
val DarkOnNavyPrimary = Color(0xFF06182C)
val DarkNavyContainer = Color(0xFF162C46)
val DarkOnNavyContainer = Color(0xFFDBEAFE)

val DarkCobaltSecondary = Color(0xFF60A5FA)
val DarkOnCobaltSecondary = Color(0xFF082042)
val DarkCobaltContainer = Color(0xFF17345F)
val DarkOnCobaltContainer = Color(0xFFDBEAFE)

val DarkSlateTertiary = Color(0xFF34D399)
val DarkOnSlateTertiary = Color(0xFF042F24)
val DarkSlateTertiaryContainer = Color(0xFF0D3B2E)
val DarkOnSlateTertiaryContainer = Color(0xFFD1FAE5)

val DarkKioskBackground = Color(0xFF0A101A)
val DarkKioskSurface = Color(0xFF121C2B)
val DarkKioskSurfaceVariant = Color(0xFF1A273B)
val DarkOnSurface = Color(0xFFF1F5F9)
val DarkOnSurfaceVariant = Color(0xFF94A3B8)
val DarkOutline = Color(0xFF2D3F59)

// Base Light Enterprise Palette (Toggleable in IT Admin Settings)
val NavyPrimary = Color(0xFF0F2942)
val OnNavyPrimary = Color(0xFFFFFFFF)
val NavyContainer = Color(0xFFD8E6F5)
val OnNavyContainer = Color(0xFF081A2C)

val CobaltSecondary = Color(0xFF1D4ED8)
val OnCobaltSecondary = Color(0xFFFFFFFF)
val CobaltContainer = Color(0xFFDBEAFE)
val OnCobaltContainer = Color(0xFF1E3A8A)

val SlateTertiary = Color(0xFF047857)
val OnSlateTertiary = Color(0xFFFFFFFF)
val SlateTertiaryContainer = Color(0xFFD1FAE5)
val OnSlateTertiaryContainer = Color(0xFF064E3B)

val LightKioskBackground = Color(0xFFF1F5F9)
val LightKioskSurface = Color(0xFFFFFFFF)
val LightKioskSurfaceVariant = Color(0xFFE2E8F0)
val LightOnSurface = Color(0xFF0F172A)
val LightOnSurfaceVariant = Color(0xFF475569)
val LightOutline = Color(0xFFCBD5E1)

// Semantic Status Accents
val StatusVerifiedGreen = Color(0xFF10B981)
val StatusVerifiedBgDark = Color(0xFF093126)
val StatusVerifiedBgLight = Color(0xFFDCFCE7)

val StatusWarningAmber = Color(0xFFF59E0B)
val StatusWarningBgDark = Color(0xFF362407)
val StatusWarningBgLight = Color(0xFFFEF3C7)

val StatusAlertCrimson = Color(0xFFEF4444)
val StatusAlertCrimsonLight = Color(0xFFB91C1C)
val StatusAlertBgDark = Color(0xFF3B1219)
val StatusAlertBgLight = Color(0xFFFEE2E2)

// Legacy aliases kept for compatibility
val StatusVerifiedBg = StatusVerifiedBgLight
val StatusWarningBg = StatusWarningBgLight
val StatusAlertBg = StatusAlertBgLight

/**
 * Distinct 3-Category Role Palette provided via `LocalKioskRoleColors` so Daily Utilities,
 * User Device Functions, and IT Admin Controls each have an unmistakable visual identity
 * in BOTH Dark Mode and Light Mode.
 */
@Immutable
data class KioskRoleColors(
    val isDark: Boolean,
    // 1. Daily Utilities (Calls, Messages, Calculator, Calendar, Alarm) — Emerald Family
    val utilityContainer: Color,
    val utilityBorder: Color,
    val utilityIconAndBadge: Color,
    val utilityOnContainer: Color,
    // 2. User Device Functions (Wi-Fi, Bluetooth, Camera, Audio, Hotspot) — Cobalt Blue Family
    val userFuncContainer: Color,
    val userFuncBorder: Color,
    val userFuncIconAndBadge: Color,
    val userFuncOnContainer: Color,
    // 3. IT Admin & POS Lockdown Controls — Royal Amber/Gold Family
    val adminContainer: Color,
    val adminHeaderGradientStart: Color,
    val adminHeaderGradientEnd: Color,
    val adminBorder: Color,
    val adminAccent: Color,
    val adminButtonBg: Color,
    val adminOnButton: Color,
    val adminOnContainer: Color,
    // Locked / Disabled Tile Styling
    val lockedContainer: Color,
    val lockedBorder: Color,
    val lockedContent: Color,
    // Adaptive Alert Surfaces
    val alertSurfaceCritical: Color,
    val alertAccentCritical: Color,
    val alertOnSurface: Color,
    val alertSurfaceWarning: Color,
    val alertAccentWarning: Color
)

val DarkKioskRoleColors = KioskRoleColors(
    isDark = true,
    utilityContainer = Color(0xFF0D2E26),
    utilityBorder = Color(0xFF10B981),
    utilityIconAndBadge = Color(0xFF34D399),
    utilityOnContainer = Color(0xFFECFDF5),

    userFuncContainer = Color(0xFF102644),
    userFuncBorder = Color(0xFF3B82F6),
    userFuncIconAndBadge = Color(0xFF60A5FA),
    userFuncOnContainer = Color(0xFFEFF6FF),

    adminContainer = Color(0xFF2D1E08),
    adminHeaderGradientStart = Color(0xFF3B2306),
    adminHeaderGradientEnd = Color(0xFF5C3409),
    adminBorder = Color(0xFFF59E0B),
    adminAccent = Color(0xFFFBBF24),
    adminButtonBg = Color(0xFFD97706),
    adminOnButton = Color(0xFFFFFFFF),
    adminOnContainer = Color(0xFFFEF3C7),

    lockedContainer = Color(0xFF151E2C),
    lockedBorder = Color(0xFF293548),
    lockedContent = Color(0xFF64748B),

    alertSurfaceCritical = StatusAlertBgDark,
    alertAccentCritical = Color(0xFFF87171),
    alertOnSurface = Color(0xFFFEE2E2),
    alertSurfaceWarning = StatusWarningBgDark,
    alertAccentWarning = Color(0xFFFBBF24)
)

val LightKioskRoleColors = KioskRoleColors(
    isDark = false,
    utilityContainer = Color(0xFFECFDF5),
    utilityBorder = Color(0xFF059669),
    utilityIconAndBadge = Color(0xFF047857),
    utilityOnContainer = Color(0xFF064E3B),

    userFuncContainer = Color(0xFFEFF6FF),
    userFuncBorder = Color(0xFF2563EB),
    userFuncIconAndBadge = Color(0xFF1D4ED8),
    userFuncOnContainer = Color(0xFF1E3A8A),

    adminContainer = Color(0xFFFFFBEB),
    adminHeaderGradientStart = Color(0xFF78350F),
    adminHeaderGradientEnd = Color(0xFFB45309),
    adminBorder = Color(0xFFD97706),
    adminAccent = Color(0xFFB45309),
    adminButtonBg = Color(0xFFB45309),
    adminOnButton = Color(0xFFFFFFFF),
    adminOnContainer = Color(0xFF451A03),

    lockedContainer = Color(0xFFF1F5F9),
    lockedBorder = Color(0xFFCBD5E1),
    lockedContent = Color(0xFF64748B),

    alertSurfaceCritical = StatusAlertBgLight,
    alertAccentCritical = StatusAlertCrimsonLight,
    alertOnSurface = Color(0xFF1E293B),
    alertSurfaceWarning = StatusWarningBgLight,
    alertAccentWarning = Color(0xFFB45309)
)

val LocalKioskRoleColors = staticCompositionLocalOf { DarkKioskRoleColors }
