package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * WHAT THIS FILE DOES:
 * Wraps ShieldKiosk in Material Design 3 theming AND provides `LocalKioskRoleColors` so Utilities,
 * User Functions, and IT Admin features automatically adapt when an IT Admin toggles between
 * **Dark Mode (Default)** and **Light Mode**.
 */
private val ColorTokensErrorDark = Color(0xFFFCA5A5)

private val LightEnterpriseColorScheme = lightColorScheme(
    primary = NavyPrimary,
    onPrimary = OnNavyPrimary,
    primaryContainer = NavyContainer,
    onPrimaryContainer = OnNavyContainer,
    secondary = CobaltSecondary,
    onSecondary = OnCobaltSecondary,
    secondaryContainer = CobaltContainer,
    onSecondaryContainer = OnCobaltContainer,
    tertiary = SlateTertiary,
    onTertiary = OnSlateTertiary,
    tertiaryContainer = SlateTertiaryContainer,
    onTertiaryContainer = OnSlateTertiaryContainer,
    background = LightKioskBackground,
    onBackground = LightOnSurface,
    surface = LightKioskSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightKioskSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    outline = LightOutline,
    error = StatusAlertCrimsonLight,
    errorContainer = StatusAlertBgLight,
    onErrorContainer = StatusAlertCrimsonLight
)

private val DarkEnterpriseColorScheme = darkColorScheme(
    primary = DarkNavyPrimary,
    onPrimary = DarkOnNavyPrimary,
    primaryContainer = DarkNavyContainer,
    onPrimaryContainer = DarkOnNavyContainer,
    secondary = DarkCobaltSecondary,
    onSecondary = DarkOnCobaltSecondary,
    secondaryContainer = DarkCobaltContainer,
    onSecondaryContainer = DarkOnCobaltContainer,
    tertiary = DarkSlateTertiary,
    onTertiary = DarkOnSlateTertiary,
    tertiaryContainer = DarkSlateTertiaryContainer,
    onTertiaryContainer = DarkOnSlateTertiaryContainer,
    background = DarkKioskBackground,
    onBackground = DarkOnSurface,
    surface = DarkKioskSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkKioskSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    outline = DarkOutline,
    error = ColorTokensErrorDark,
    errorContainer = StatusAlertBgDark,
    onErrorContainer = Color(0xFFFEE2E2)
)

private val KioskShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp)
)

/**
 * Defaults to `darkTheme = true` as requested, and updates dynamically whenever IT toggles
 * Dark / Light mode in the IT Admin Settings!
 */
@Composable
fun ShieldKioskTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkEnterpriseColorScheme else LightEnterpriseColorScheme
    val roleColors = if (darkTheme) DarkKioskRoleColors else LightKioskRoleColors

    CompositionLocalProvider(LocalKioskRoleColors provides roleColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = KioskShapes,
            content = content
        )
    }
}

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    ShieldKioskTheme(darkTheme = darkTheme, content = content)
}
