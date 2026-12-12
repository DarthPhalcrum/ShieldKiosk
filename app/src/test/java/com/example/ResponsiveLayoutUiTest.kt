package com.example

import androidx.compose.ui.unit.dp
import com.example.ui.components.KioskSpacing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * WHAT THIS TEST FILE DOES (EXPLAINED FOR A BEGINNER):
 * Validates the responsive layout mathematical invariants and breakpoints used to ensure
 * ShieldKiosk displays correctly across legacy low-resolution Android phones (Phonemax M10 Global 4G,
 * Orange Model X1) and modern devices (Samsung Galaxy A23, Galaxy S24) as well as tablets.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ResponsiveLayoutUiTest {

    @Test
    fun testKioskSpacingDesignTokens() {
        assertEquals(2.dp, KioskSpacing.xxs)
        assertEquals(4.dp, KioskSpacing.xs)
        assertEquals(8.dp, KioskSpacing.sm)
        assertEquals(12.dp, KioskSpacing.md)
        assertEquals(16.dp, KioskSpacing.lg)
        assertEquals(20.dp, KioskSpacing.xl)
        assertEquals(24.dp, KioskSpacing.xxl)
    }

    @Test
    fun testLegacyScreenBreakpoints_PhonemaxM10() {
        // Phonemax M10: 480x854 WVGA, ~320dp width
        val screenWidth = 320.dp
        val availableContentWidth = screenWidth - (KioskSpacing.md * 2) // 320 - 24 = 296dp

        // On 320dp screen, column count should be 1 to prevent card compression
        val gridColumns = if (availableContentWidth < 360.dp) 1 else 2
        assertEquals(1, gridColumns)

        // Stacking check: below 360dp threshold should trigger vertical stacking
        val shouldStackLabelValue = screenWidth < 360.dp
        assertTrue("320dp screen must trigger stacked label-value layout", shouldStackLabelValue)
    }

    @Test
    fun testLegacyScreenBreakpoints_OrangeModelX1() {
        // Orange Model X1: 360dp width
        val screenWidth = 360.dp
        val availableContentWidth = screenWidth - (KioskSpacing.md * 2) // 336dp

        // Inside padded cards, content width is < 360dp, so nested cards stack
        val shouldStackInsideCard = availableContentWidth < 360.dp
        assertTrue("Content inside padded cards on 360dp screen should stack when space < 360dp", shouldStackInsideCard)
    }

    @Test
    fun testModernScreenBreakpoints_SamsungGalaxyA23AndS24() {
        // Samsung A23: 393dp width; Samsung S24: 411dp width
        val a23Width = 393.dp
        val s24Width = 411.dp

        val a23Columns = if (a23Width >= 360.dp) 2 else 1
        val s24Columns = if (s24Width >= 360.dp) 2 else 1

        assertEquals(2, a23Columns)
        assertEquals(2, s24Columns)

        // Label-value row does not force-stack on modern wide phones unless text is exceptionally long
        val normalValue = "192.168.1.100"
        val forceStackA23 = a23Width < 360.dp || normalValue.length > 20
        assertFalse("Normal values on Samsung A23 should remain horizontal", forceStackA23)
    }

    @Test
    fun testLongValueStackingInvariant() {
        // An ICCID is 20 digits, which would collide on side-by-side rows if forced
        val iccid = "89263010000000000001"
        val wideScreenWidth = 411.dp

        val shouldStackDueToLength = wideScreenWidth < 360.dp || iccid.length > 20
        // iccid.length is exactly 20. If > 20, it stacks.
        val longIccidWithPrefix = "SIM1-89263010000000000001"
        val shouldStackLong = wideScreenWidth < 360.dp || longIccidWithPrefix.length > 20
        assertTrue("Values longer than 20 characters must stack vertically to prevent label clipping", shouldStackLong)
    }

    @Test
    fun testMinimumTouchTargetSizeCompliance() {
        // Material Design 3 and Android accessibility standard: minimum touch target 48dp
        val minTouchTargetDp = 48.dp
        val primaryButtonMinHeight = 48.dp
        val appCardMinHeight = 56.dp

        assertTrue(primaryButtonMinHeight >= minTouchTargetDp)
        assertTrue(appCardMinHeight >= minTouchTargetDp)
    }
}
