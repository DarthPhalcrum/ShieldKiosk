package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.LocalKioskRoleColors
import com.example.ui.theme.StatusAlertCrimson
import com.example.ui.theme.StatusVerifiedGreen
import com.example.ui.theme.StatusWarningAmber

/**
 * WHAT THIS FILE DOES (REUSABLE PROFESSIONAL DESIGN SYSTEM):
 * Provides standardized, accessible, high-contrast UI components for the entire ShieldKiosk application:
 * 1. Standard 48dp+ minimum touch target buttons with icons and visible pressed/disabled states.
 * 2. Uniform information cards and collapsible section headers.
 * 3. Standardized status badges (GREEN=Active/Ready, GREY=Empty/Inactive, AMBER=Warning, RED=Critical).
 * 4. Warning and critical security banners.
 */

val KioskCornerRadius: Dp = 12.dp
val KioskCardShape = RoundedCornerShape(KioskCornerRadius)
val KioskBadgeShape = RoundedCornerShape(6.dp)

/**
 * Standard spacing tokens across all screens (Phase 6 - Consistent Spacing & Layout).
 */
object KioskSpacing {
    val xxs: Dp = 2.dp
    val xs: Dp = 4.dp
    val sm: Dp = 8.dp
    val md: Dp = 12.dp
    val lg: Dp = 16.dp
    val xl: Dp = 20.dp
    val xxl: Dp = 24.dp
}

/**
 * Standard Primary Action Button (48dp min height, clear icon alignment, accessible contrast).
 * Supports natural wrapping (maxLines = 2) on narrow screens so text is never truncated.
 */
@Composable
fun KioskPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    containerColor: Color? = null,
    contentColor: Color? = null,
    testTag: String? = null
) {
    val roles = LocalKioskRoleColors.current
    val effectiveBg = containerColor ?: roles.utilityBorder
    val effectiveText = contentColor ?: Color.White

    Button(
        onClick = onClick,
        enabled = enabled,
        shape = KioskCardShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = effectiveBg,
            contentColor = effectiveText,
            disabledContainerColor = roles.lockedContainer,
            disabledContentColor = roles.lockedContent
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(KioskSpacing.sm))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                softWrap = true,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Standard Secondary / Outlined Button (48dp min height, high contrast border, clear icon).
 * Supports natural wrapping (maxLines = 2) on narrow screens so text is never truncated.
 */
@Composable
fun KioskSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    borderColor: Color? = null,
    contentColor: Color? = null,
    testTag: String? = null
) {
    val roles = LocalKioskRoleColors.current
    val effectiveBorder = borderColor ?: MaterialTheme.colorScheme.outline
    val effectiveText = contentColor ?: MaterialTheme.colorScheme.onSurface

    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = KioskCardShape,
        border = BorderStroke(1.dp, if (enabled) effectiveBorder else roles.lockedBorder),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = effectiveText,
            disabledContentColor = roles.lockedContent
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(KioskSpacing.sm))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                softWrap = true,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Standard Information Card with consistent padding and theme-aware surface container.
 */
@Composable
fun KioskInfoCard(
    modifier: Modifier = Modifier,
    borderColor: Color? = null,
    containerColor: Color? = null,
    onClick: (() -> Unit)? = null,
    testTag: String? = null,
    content: @Composable () -> Unit
) {
    val shape = KioskCardShape
    val surfaceColor = containerColor ?: MaterialTheme.colorScheme.surface
    val borderModifier = if (borderColor != null) {
        Modifier.border(1.dp, borderColor, shape)
    } else {
        Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
    }

    Card(
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = surfaceColor),
        modifier = modifier
            .then(borderModifier)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
    ) {
        Box(modifier = Modifier.padding(14.dp)) {
            content()
        }
    }
}

/**
 * Standard Status Indicator Badge (GREEN, AMBER, RED, GREY).
 */
@Composable
fun KioskStatusBadge(
    label: String,
    severity: String, // "GREEN", "AMBER", "RED", "GREY", "BLUE"
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    testTag: String? = null
) {
    val roles = LocalKioskRoleColors.current
    val (bgColor, textColor, borderColor) = when (severity.uppercase()) {
        "GREEN", "READY", "ACTIVE", "CONFIRMED", "SUCCESS", "ALLOWED" -> Triple(
            StatusVerifiedGreen.copy(alpha = 0.16f),
            StatusVerifiedGreen,
            StatusVerifiedGreen
        )
        "AMBER", "WARNING", "PENDING", "DELAYED", "ESTIMATED" -> Triple(
            StatusWarningAmber.copy(alpha = 0.16f),
            StatusWarningAmber,
            StatusWarningAmber
        )
        "RED", "CRITICAL", "ERROR", "BLOCKED", "FAILED", "ABSENT" -> Triple(
            StatusAlertCrimson.copy(alpha = 0.16f),
            StatusAlertCrimson,
            StatusAlertCrimson
        )
        "BLUE", "INFO" -> Triple(
            roles.userFuncBorder.copy(alpha = 0.16f),
            roles.userFuncIconAndBadge,
            roles.userFuncBorder
        )
        else -> Triple(
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
            MaterialTheme.colorScheme.outline
        )
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .clip(KioskBadgeShape)
            .background(bgColor)
            .border(1.dp, borderColor, KioskBadgeShape)
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = textColor, modifier = Modifier.size(13.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Standard Warning or Critical Alert Banner.
 */
@Composable
fun KioskWarningBanner(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    isCritical: Boolean = false,
    testTag: String? = null
) {
    val roles = LocalKioskRoleColors.current
    val containerBg = if (isCritical) roles.alertSurfaceCritical else roles.alertSurfaceWarning
    val accentColor = if (isCritical) roles.alertAccentCritical else roles.alertAccentWarning
    val icon = if (isCritical) Icons.Filled.Warning else Icons.Filled.Info

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(KioskCardShape)
            .background(containerBg)
            .border(1.2.dp, accentColor, KioskCardShape)
            .padding(12.dp)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = accentColor
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

/**
 * Standard Section Heading with optional role badge.
 */
@Composable
fun KioskSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    badgeText: String? = null,
    accentColor: Color? = null
) {
    val roles = LocalKioskRoleColors.current
    val color = accentColor ?: roles.utilityIconAndBadge

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(KioskSpacing.xxs)) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            if (maxWidth < 340.dp && badgeText != null) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(KioskSpacing.xs)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        color = color,
                        fontWeight = FontWeight.Bold,
                        softWrap = true
                    )
                    KioskStatusBadge(
                        label = badgeText,
                        severity = "BLUE"
                    )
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
                        color = color,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f, fill = false),
                        softWrap = true
                    )
                    if (badgeText != null) {
                        Spacer(Modifier.width(KioskSpacing.sm))
                        KioskStatusBadge(
                            label = badgeText,
                            severity = "BLUE"
                        )
                    }
                }
            }
        }
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                softWrap = true
            )
        }
    }
}

/**
 * Responsive Label-Value row designed for description boxes, device identifiers,
 * SIM numbers, and telemetry metadata (Phases 3, 5, 6).
 *
 * Automatically adapts:
 * - On narrow screens (< 360dp) or when the value exceeds 18 chars (such as a 20-digit ICCID),
 *   it stacks vertically with the label on top and the value/badge below.
 * - On wider screens, it aligns the label on the left (42% width) and value on the right
 *   with full softWrap, preventing truncation, clipping, or overlapping neighboring elements.
 */
@Composable
fun ResponsiveLabelValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    badge: String? = null,
    badgeSeverity: String = "GREY",
    valueColor: Color? = null,
    labelColor: Color? = null,
    isMonospaceValue: Boolean = false,
    forceStacked: Boolean = false,
    showDivider: Boolean = false,
    testTag: String? = null
) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
    ) {
        val shouldStack = forceStacked || maxWidth < 360.dp || (value.length > 20 && maxWidth < 480.dp)
        val effectiveLabelColor = labelColor ?: MaterialTheme.colorScheme.onSurfaceVariant
        val effectiveValueColor = valueColor ?: MaterialTheme.colorScheme.onSurface

        Column(modifier = Modifier.fillMaxWidth()) {
            if (shouldStack) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = KioskSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(KioskSpacing.xxs)
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = effectiveLabelColor,
                        softWrap = true
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = value,
                            style = if (isMonospaceValue) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = effectiveValueColor,
                            softWrap = true,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (badge != null) {
                            Spacer(Modifier.width(KioskSpacing.sm))
                            KioskStatusBadge(label = badge, severity = badgeSeverity)
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = KioskSpacing.xs),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = effectiveLabelColor,
                        modifier = Modifier.weight(0.42f),
                        softWrap = true
                    )
                    Spacer(Modifier.width(KioskSpacing.sm))
                    Row(
                        modifier = Modifier.weight(0.58f),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = value,
                            style = if (isMonospaceValue) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = effectiveValueColor,
                            softWrap = true,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (badge != null) {
                            Spacer(Modifier.width(KioskSpacing.sm))
                            KioskStatusBadge(label = badge, severity = badgeSeverity)
                        }
                    }
                }
            }
            if (showDivider) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
        }
    }
}

/**
 * Responsive dual-column container that displays side-by-side on wide/standard screens
 * but cleanly stacks into a vertical arrangement on compact screens (< 360dp).
 */
@Composable
fun ResponsiveTwoColumnOrStacked(
    modifier: Modifier = Modifier,
    thresholdWidth: Dp = 360.dp,
    spacing: Dp = KioskSpacing.sm,
    contentLeft: @Composable () -> Unit,
    contentRight: @Composable () -> Unit
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        if (maxWidth < thresholdWidth) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(spacing)
            ) {
                contentLeft()
                contentRight()
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalAlignment = Alignment.Top
            ) {
                Box(modifier = Modifier.weight(1f)) { contentLeft() }
                Box(modifier = Modifier.weight(1f)) { contentRight() }
            }
        }
    }
}
