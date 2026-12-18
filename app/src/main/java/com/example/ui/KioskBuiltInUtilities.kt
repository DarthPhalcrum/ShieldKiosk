package com.example.ui

import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.LocalKioskRoleColors
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * WHAT THIS FILE DOES:
 * Provides built-in Kiosk **Daily Utility Modals** (Calculator, Calendar, and Shift Alarm/Timer)
 * styled in the **Emerald Utility Color Scheme**, plus the **IT Admin Authentication Dialog**
 * styled in the **Amber-Gold IT Authority Color Scheme**.
 *
 * WHY WE NEED IT:
 * 1. Keeping Calculator, Calendar, and Alarm right inside ShieldKiosk ensures they work even on
 *    stripped POS phones/emulators that don't have Google Calculator or Calendar installed—AND
 *    keeps employees inside the pinned Kiosk window so they can't escape through external app menus!
 * 2. Giving IT Admin authentication its own Amber-Gold color identity ensures anyone looking at
 *    the screen immediately distinguishes IT Admin actions from green Daily Utilities and blue
 *    User Device Functions.
 *
 * WHICH COMPONENTS USE IT:
 * Opened from `KioskDashboardScreen` and `MainActivity`.
 *
 * IMPORTANT LIMITATIONS:
 * Built-in Shift Timer runs while the kiosk foreground window is active; if a system Clock app is
 * installed and approved, an optional shortcut lets the user open the OS Alarm screen too.
 *
 * SENSITIVE INFORMATION:
 * Passphrase inputs stay in transient UI memory only until verified by `AdminAuthenticationManager`.
 */

enum class BuiltInUtilityType {
    CALCULATOR,
    CALENDAR,
    ALARM_TIMER
}

@Composable
fun KioskCalculatorDialog(
    systemCalculatorIntent: Intent?,
    onLaunchExternalApproved: (Intent) -> Unit,
    onDismiss: () -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var display by rememberSaveable { mutableStateOf("0") }
    var firstOperand by rememberSaveable { mutableStateOf<Double?>(null) }
    var pendingOp by rememberSaveable { mutableStateOf<String?>(null) }
    var resetNext by rememberSaveable { mutableStateOf(false) }

    fun onDigit(d: String) {
        if (resetNext || display == "0") {
            display = if (d == ".") "0." else d
            resetNext = false
        } else if (!(d == "." && display.contains("."))) {
            if (display.length < 14) display += d
        }
    }

    fun evaluate(nextOp: String?) {
        val current = display.toDoubleOrNull() ?: 0.0
        val prev = firstOperand
        val op = pendingOp
        val computed = if (prev != null && op != null) {
            when (op) {
                "+" -> prev + current
                "−" -> prev - current
                "×" -> prev * current
                "÷" -> if (current == 0.0) Double.NaN else prev / current
                else -> current
            }
        } else {
            current
        }
        display = if (computed.isNaN() || computed.isInfinite()) {
            "Error"
        } else if (computed % 1.0 == 0.0) {
            computed.toLong().toString()
        } else {
            String.format(Locale.US, "%.4f", computed).trimEnd('0').trimEnd('.')
        }
        firstOperand = if (nextOp != null && !computed.isNaN()) computed else null
        pendingOp = nextOp
        resetNext = true
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(Icons.Filled.Calculate, contentDescription = null, tint = roles.utilityIconAndBadge)
        },
        title = { Text("Kiosk Calculator") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .background(roles.utilityContainer)
                        .border(1.dp, roles.utilityBorder, MaterialTheme.shapes.small)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = display,
                        style = MaterialTheme.typography.headlineMedium,
                        color = roles.utilityOnContainer,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("kiosk_calc_display")
                    )
                }

                val rows = listOf(
                    listOf("7", "8", "9", "÷"),
                    listOf("4", "5", "6", "×"),
                    listOf("1", "2", "3", "−"),
                    listOf("C", "0", ".", "+")
                )
                rows.forEach { rowKeys ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        rowKeys.forEach { key ->
                            val isOp = key in listOf("÷", "×", "−", "+", "C")
                            OutlinedButton(
                                onClick = {
                                    when (key) {
                                        "C" -> {
                                            display = "0"
                                            firstOperand = null
                                            pendingOp = null
                                            resetNext = false
                                        }
                                        "÷", "×", "−", "+" -> evaluate(key)
                                        else -> onDigit(key)
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("calc_key_$key")
                            ) {
                                Text(
                                    text = key,
                                    color = if (isOp) roles.utilityIconAndBadge else MaterialTheme.colorScheme.onSurface,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                Button(
                    onClick = { evaluate(null) },
                    colors = ButtonDefaults.buttonColors(containerColor = roles.utilityBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("calc_key_equals")
                ) {
                    Text("=", style = MaterialTheme.typography.titleLarge)
                }

                if (systemCalculatorIntent != null) {
                    TextButton(
                        onClick = {
                            onDismiss()
                            onLaunchExternalApproved(systemCalculatorIntent)
                        },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("System App")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Close")
            }
        }
    )
}

@Composable
fun KioskCalendarDialog(
    systemCalendarIntent: Intent?,
    onLaunchExternalApproved: (Intent) -> Unit,
    onDismiss: () -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var monthOffset by rememberSaveable { mutableIntStateOf(0) }

    val cal = remember(monthOffset) {
        Calendar.getInstance().apply {
            add(Calendar.MONTH, monthOffset)
            set(Calendar.DAY_OF_MONTH, 1)
        }
    }
    val todayCal = remember { Calendar.getInstance() }
    val monthHeader = remember(monthOffset) {
        SimpleDateFormat("MMMM yyyy", Locale.US).format(cal.time)
    }
    val startDayOffset = cal.get(Calendar.DAY_OF_WEEK) - 1
    val daysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH)

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(Icons.Filled.CalendarMonth, contentDescription = null, tint = roles.utilityIconAndBadge)
        },
        title = { Text("Kiosk Calendar") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = { monthOffset -= 1 },
                        modifier = Modifier.heightIn(min = 44.dp)
                    ) { Text("Prev") }
                    Text(
                        text = monthHeader,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = roles.utilityIconAndBadge
                    )
                    OutlinedButton(
                        onClick = { monthOffset += 1 },
                        modifier = Modifier.heightIn(min = 44.dp)
                    ) { Text("Next") }
                }

                Row(modifier = Modifier.fillMaxWidth()) {
                    listOf("Su", "Mo", "Tu", "We", "Th", "Fr", "Sa").forEach { dayName ->
                        Text(
                            text = dayName,
                            style = MaterialTheme.typography.labelSmall,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                val cells = buildList {
                    repeat(startDayOffset) { add(0) }
                    for (d in 1..daysInMonth) add(d)
                    while (size % 7 != 0) add(0)
                }

                cells.chunked(7).forEach { week ->
                    Row(modifier = Modifier.fillMaxWidth()) {
                        week.forEach { dayNum ->
                            val isToday = monthOffset == 0 &&
                                dayNum == todayCal.get(Calendar.DAY_OF_MONTH)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(2.dp)
                                    .clip(MaterialTheme.shapes.small)
                                    .background(
                                        if (isToday) roles.utilityBorder else roles.utilityContainer.copy(alpha = 0.45f)
                                    )
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (dayNum > 0) dayNum.toString() else "",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isToday) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }

                if (systemCalendarIntent != null) {
                    TextButton(
                        onClick = {
                            onDismiss()
                            onLaunchExternalApproved(systemCalendarIntent)
                        },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("System Calendar")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Close")
            }
        }
    )
}

@Composable
fun KioskAlarmTimerDialog(
    systemAlarmIntent: Intent?,
    onLaunchExternalApproved: (Intent) -> Unit,
    onDismiss: () -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var remainingSeconds by rememberSaveable { mutableIntStateOf(300) }
    var isRunning by rememberSaveable { mutableStateOf(false) }
    var alarmTriggered by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(isRunning, remainingSeconds) {
        if (isRunning && remainingSeconds > 0) {
            delay(1_000L)
            remainingSeconds -= 1
            if (remainingSeconds == 0) {
                isRunning = false
                alarmTriggered = true
            }
        }
    }

    // Play the completion alert tone in a dedicated effect keyed by `alarmTriggered` so flipping
    // `isRunning = false` above does NOT cancel the coroutine before ToneGenerator finishes playing!
    LaunchedEffect(alarmTriggered) {
        if (alarmTriggered) {
            var tg: ToneGenerator? = null
            try {
                tg = ToneGenerator(AudioManager.STREAM_ALARM, 90)
                tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 900)
                delay(950L)
            } catch (_: Throwable) {
                // Audio hardware unavailable on headless or muted device
            } finally {
                runCatching { tg?.release() }
            }
        }
    }

    val mins = remainingSeconds / 60
    val secs = remainingSeconds % 60

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(Icons.Filled.Alarm, contentDescription = null, tint = roles.utilityIconAndBadge)
        },
        title = { Text("Shift Alarm & Timer") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .background(roles.utilityContainer)
                        .border(1.dp, roles.utilityBorder, MaterialTheme.shapes.medium)
                        .padding(14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (alarmTriggered) "TIME UP!" else String.format(Locale.US, "%02d:%02d", mins, secs),
                        style = MaterialTheme.typography.headlineMedium,
                        color = roles.utilityOnContainer,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(1 to "1m", 5 to "5m", 15 to "15m", 30 to "30m").forEach { (m, label) ->
                        OutlinedButton(
                            onClick = {
                                isRunning = false
                                alarmTriggered = false
                                remainingSeconds = m * 60
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                        ) {
                            Text(label, maxLines = 1)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            alarmTriggered = false
                            if (remainingSeconds == 0) remainingSeconds = 60
                            isRunning = !isRunning
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = roles.utilityBorder),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    ) {
                        Text(if (isRunning) "Pause" else "Start")
                    }
                    OutlinedButton(
                        onClick = {
                            isRunning = false
                            alarmTriggered = false
                            remainingSeconds = 300
                        },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    ) {
                        Text("Reset")
                    }
                }

                if (systemAlarmIntent != null) {
                    TextButton(
                        onClick = {
                            onDismiss()
                            onLaunchExternalApproved(systemAlarmIntent)
                        },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("System Clock / Alarms")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Close")
            }
        }
    )
}

@Composable
fun AdminAuthenticationDialog(
    onDismiss: () -> Unit,
    onAuthenticatePassphrase: (passphrase: String, adminIdentity: String) -> Unit,
    onRecoverWithKey: (recoveryKey: String, newPassphrase: String) -> Unit
) {
    val roles = LocalKioskRoleColors.current
    var recoveryMode by rememberSaveable { mutableStateOf(false) }
    var adminBadgeId by rememberSaveable { mutableStateOf("IT_ADMIN") }
    var passphrase by rememberSaveable { mutableStateOf("") }
    var recoveryKeyInput by rememberSaveable { mutableStateOf("") }
    var newPassphraseInput by rememberSaveable { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        icon = {
            Icon(
                Icons.Filled.AdminPanelSettings,
                contentDescription = null,
                tint = roles.adminAccent,
                modifier = Modifier.size(30.dp)
            )
        },
        title = {
            Text(
                text = if (recoveryMode) "IT Recovery Reset" else stringResource(R.string.admin_auth_title),
                color = roles.adminAccent
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!recoveryMode) {
                    Text(
                        "Enter your Admin ID badge and encrypted IT Admin passphrase:",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedTextField(
                        value = adminBadgeId,
                        onValueChange = { adminBadgeId = it },
                        label = { Text("Admin ID / Badge (logged in audit)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("admin_login_identity_input")
                    )
                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { passphrase = it },
                        label = { Text("IT Admin Passphrase") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("admin_login_passphrase_input")
                    )
                    TextButton(
                        onClick = { recoveryMode = true },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("switch_to_recovery_mode_button")
                    ) {
                        Text(
                            "Forgot passphrase? Use Recovery Key",
                            color = roles.adminAccent
                        )
                    }
                } else {
                    Text(
                        "Enter your 12-character IT Recovery Key and set a new passphrase:",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedTextField(
                        value = recoveryKeyInput,
                        onValueChange = { recoveryKeyInput = it },
                        label = { Text("Recovery Key") },
                        placeholder = { Text("XXXX-XXXX-XXXX") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("admin_recovery_key_input")
                    )
                    OutlinedTextField(
                        value = newPassphraseInput,
                        onValueChange = { newPassphraseInput = it },
                        label = { Text("New Passphrase (6+ chars)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("admin_recovery_new_passphrase_input")
                    )
                    TextButton(
                        onClick = { recoveryMode = false },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("Back to passphrase login")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (recoveryMode) {
                        onRecoverWithKey(recoveryKeyInput, newPassphraseInput)
                    } else {
                        onAuthenticatePassphrase(passphrase, adminBadgeId)
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = roles.adminButtonBg,
                    contentColor = roles.adminOnButton
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("submit_admin_auth_button")
            ) {
                Text(if (recoveryMode) "Reset & Unlock" else stringResource(R.string.btn_unlock_admin))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Cancel")
            }
        }
    )
}
