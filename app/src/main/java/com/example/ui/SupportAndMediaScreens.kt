package com.example.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import android.graphics.Bitmap
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.data.PolicyConfigEntity
import com.example.media.KioskMediaManager
import com.example.telemetry.DataUsageManager
import com.example.ui.theme.LocalKioskRoleColors
import com.example.viewmodel.KioskViewModel
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * WHAT THIS FILE DOES:
 * Provides two secondary screens accessible from the POS Kiosk Dashboard:
 * 1. `SupportDiagnosticsScreen`: Shows live POS Lockdown layer readiness, storage space, local
 *    SHA-256 chain status, and Device Owner ADB provisioning commands.
 * 2. `DocumentCameraAndAudioScreen`: Provides Cobalt-Blue User Function tools for foreground
 *    Document Camera capture, zero-permission Photo Picker viewing, and Mic/Speaker testing.
 *
 * WHICH COMPONENTS USE IT:
 * Navigated to from `KioskDashboardScreen` via `KioskViewModel`.
 *
 * IMPORTANT LIMITATIONS:
 * Both screens include `BackHandler` to return cleanly to the main Kiosk Dashboard.
 *
 * SENSITIVE INFORMATION:
 * Displays zero passwords or keys; camera and audio files stay inside internal app storage.
 */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SupportDiagnosticsScreen(
    config: PolicyConfigEntity,
    uiState: KioskViewModel.UiTransientState,
    isOnline: Boolean,
    transportLabel: String,
    totalAuditCount: Int,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    val roles = LocalKioskRoleColors.current
    val pos = uiState.posReadiness

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("POS Lockdown & IT Diagnostics") },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("diagnostics_back_button")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back to Kiosk Dashboard"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 760.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "POS Lockdown & System Health",
                            style = MaterialTheme.typography.titleLarge,
                            color = roles.adminAccent
                        )
                        DiagLine("Device Identifier", config.deviceId)
                        DiagLine("Enrollment Tier", uiState.enrollmentMode.title)
                        DiagLine("Display Theme Mode", config.themeMode)
                        DiagLine("Kiosk Operating State", pos.operatingState)
                        DiagLine(
                            "Mobile Data & Shade Policy",
                            "MobileData=${config.mobileDataPolicyMode} (${uiState.liveTelemetry?.mobileDataStatusLabel ?: "Checking"}) • AllowShade=${config.allowNotificationShade}"
                        )
                        DiagLine(
                            "POS Shield Independent Layers",
                            "L1 Home=${if (pos.layer1ConfiguredOn) "ON" else "OFF"} (OS=${pos.isDefaultHomeSelected || pos.isDeviceOwner}) • " +
                                "L2 Guard=${if (pos.layer2ConfiguredOn) "ON" else "OFF"} (OS=${pos.isDeviceAdminActive || pos.isDeviceOwner}) • " +
                                "L3 LockTask=${if (pos.layer3ConfiguredOn) "ON" else "OFF"} (${uiState.osLockTaskStateLabel})"
                        )
                        DiagLine(
                            "Approved Apps Readiness",
                            "${pos.installedApprovedCount} installed (${pos.lockTaskCompatibleApprovedCount} LockTask-ready) / ${pos.approvedRegistryCount} in registry"
                        )
                        DiagLine(
                            "Crash-Loop Circuit Breaker",
                            if (uiState.crashDiagnostics?.isCrashLoopPaused == true) {
                                "PAUSED (${uiState.crashDiagnostics.recentCrashCountInWindow} recent crashes)"
                            } else {
                                "HEALTHY (Last: ${uiState.crashDiagnostics?.lastCrashSummary ?: "None"})"
                            }
                        )
                        DiagLine("Connectivity", if (isOnline) "ONLINE ($transportLabel)" else "OFFLINE (Local Queue)")
                        DiagLine(
                            "Free Internal Storage",
                            DataUsageManager.formatDecimalBytes(uiState.storageHealth?.freeBytes ?: 0L)
                        )
                        DiagLine("Local Audit Records", "$totalAuditCount events")
                        DiagLine(
                            "SHA-256 Chain Status",
                            uiState.chainVerification?.explanation ?: "Checking..."
                        )
                    }
                }

                // Complete SIM Hardware & Retrieved/Unavailable Field Availability Card (Section 1.6)
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("diagnostics_sim_hardware_card"),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "SIM Hardware & Field Availability (${uiState.liveSimSlots.size} Slot(s))",
                            style = MaterialTheme.typography.titleLarge,
                            color = roles.adminAccent
                        )
                        if (uiState.liveSimSlots.isEmpty()) {
                            Text(
                                text = "SIM slot inspection pending...",
                                style = MaterialTheme.typography.bodySmall
                            )
                        } else {
                            uiState.liveSimSlots.forEach { slot ->
                                DiagLine(
                                    "${slot.slotLabel} (${slot.slotAvailability})",
                                    "State=${slot.simStateLabel} • Provider=${slot.telecomProviderCategory} (${slot.carrierName}) • " +
                                        "Net=${slot.networkOperatorName} (${slot.operatorMccMnc}) • Status=${slot.mobileNetworkStatus}\n" +
                                        "Retrieved Fields: ${slot.retrievedFields.joinToString(", ").ifBlank { "None" }}\n" +
                                        "Restricted/Unavailable Fields: ${slot.unavailableFields.joinToString(", ").ifBlank { "None" }}"
                                )
                            }
                        }
                    }
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Enterprise Device Owner Provisioning (Required for Optional Layer 3 LockTask)",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "By default, Layer 1 (Default Home) and Layer 2 (Device Admin Guard) are ON while Layer 3 (Lock Task) is OFF so approved apps always work freely. To enable optional multi-app Enterprise Lock Task Mode, provision Device Owner once on a clean company phone via USB ADB:",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small)
                                .padding(10.dp)
                        ) {
                            Text(
                                text = "adb shell dpm set-device-owner com.aistudio.shieldkiosk.mrxkpq/com.example.policy.KioskDeviceAdminReceiver",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        Text(
                            text = "Safe Recovery: Open IT Admin -> POS Shield to toggle any individual security layer ON/OFF cleanly without reinstalling the app.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagLine(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.secondary
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        HorizontalDivider(modifier = Modifier.padding(top = 4.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentCameraAndAudioScreen(
    config: PolicyConfigEntity,
    capturedDocs: List<KioskMediaManager.CapturedDocumentItem>,
    mediaManager: KioskMediaManager,
    onMarkExternalIntent: (Long) -> Unit,
    onPrepareCapture: () -> Pair<File, Uri>,
    onCaptureCompleted: (File, Boolean) -> Unit,
    onPostStatus: (String, Boolean) -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val roles = LocalKioskRoleColors.current

    var pendingPhotoFile by remember { mutableStateOf<File?>(null) }
    var selectedPickedUri by remember { mutableStateOf<Uri?>(null) }
    var isRecordingAudio by remember { mutableStateOf(false) }
    var audioStatusText by remember { mutableStateOf("Ready for foreground speaker or mic check.") }

    DisposableEffect(Unit) {
        onDispose {
            mediaManager.stopAudioOperations()
        }
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val f = pendingPhotoFile
        if (f != null) {
            onCaptureCompleted(f, success)
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val (file, uri) = onPrepareCapture()
            pendingPhotoFile = file
            takePictureLauncher.launch(uri)
        } else {
            onPostStatus("Camera permission denied.", true)
        }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            mediaManager.startForegroundAudioClip()
                .onSuccess {
                    isRecordingAudio = true
                    audioStatusText = "Recording voice check..."
                }
                .onFailure {
                    audioStatusText = "Mic unavailable: ${it.localizedMessage}"
                }
        } else {
            audioStatusText = "Microphone permission denied."
        }
    }

    val pickVisualMediaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            selectedPickedUri = uri
            onPostStatus("Opened approved photo: ${uri.lastPathSegment}", false)
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Camera, Viewer & Audio") },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("media_screen_back_button")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back to Kiosk Dashboard"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 700.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Document Camera & Viewer",
                            style = MaterialTheme.typography.titleLarge,
                            color = roles.userFuncIconAndBadge
                        )
                        Text(
                            text = "Stores captured document images inside ShieldKiosk's private workspace (`kiosk_documents/`).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    onMarkExternalIntent(25_000L)
                                    val hasCam = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.CAMERA
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (hasCam) {
                                        val (file, uri) = onPrepareCapture()
                                        pendingPhotoFile = file
                                        takePictureLauncher.launch(uri)
                                    } else {
                                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                    }
                                },
                                enabled = config.allowCamera && !config.isRestrictedState,
                                colors = ButtonDefaults.buttonColors(containerColor = roles.userFuncBorder),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("capture_document_photo_button")
                            ) {
                                Icon(Icons.Filled.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Camera")
                            }

                            OutlinedButton(
                                onClick = {
                                    onMarkExternalIntent(25_000L)
                                    pickVisualMediaLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                enabled = config.allowGalleryViewer && !config.isRestrictedState,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("open_photo_picker_button")
                            ) {
                                Icon(Icons.Filled.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Photos")
                            }
                        }

                        if (selectedPickedUri != null) {
                            Text(
                                text = "Selected Photo: $selectedPickedUri",
                                style = MaterialTheme.typography.labelSmall,
                                color = roles.userFuncIconAndBadge
                            )
                        }

                        if (capturedDocs.isEmpty()) {
                            Text(
                                text = "No internal document photos captured yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            capturedDocs.take(4).forEach { doc ->
                                val bmp by produceState<Bitmap?>(
                                    initialValue = null,
                                    key1 = doc.file.absolutePath
                                ) {
                                    value = withContext(Dispatchers.IO) {
                                        mediaManager.decodeSampledBitmap(doc.file, maxDimensionPx = 640)
                                    }
                                }
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small)
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "${doc.name} (${doc.sizeBytes / 1024} KB)",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                    val currentBmp = bmp
                                    if (currentBmp != null) {
                                        Image(
                                            bitmap = currentBmp.asImageBitmap(),
                                            contentDescription = "Captured document ${doc.name}",
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(170.dp),
                                            contentScale = ContentScale.Crop
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Mic & Speaker Check",
                            style = MaterialTheme.typography.titleLarge,
                            color = roles.userFuncIconAndBadge
                        )
                        Text(
                            text = audioStatusText,
                            style = MaterialTheme.typography.bodySmall
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    mediaManager.playSpeakerVerificationTone()
                                        .onSuccess { audioStatusText = it }
                                        .onFailure { audioStatusText = "Tone error: ${it.localizedMessage}" }
                                },
                                enabled = config.allowAudioSpeakerTest && !config.isRestrictedState,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("test_speaker_tone_button")
                            ) {
                                Icon(Icons.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Tone")
                            }

                            Button(
                                onClick = {
                                    if (isRecordingAudio) {
                                        audioStatusText = mediaManager.stopForegroundAudioClip()
                                        isRecordingAudio = false
                                    } else {
                                        onMarkExternalIntent(15_000L)
                                        val hasMic = ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.RECORD_AUDIO
                                        ) == PackageManager.PERMISSION_GRANTED
                                        if (hasMic) {
                                            mediaManager.startForegroundAudioClip()
                                                .onSuccess {
                                                    isRecordingAudio = true
                                                    audioStatusText = "Recording voice check..."
                                                }
                                                .onFailure {
                                                    audioStatusText = "Mic error: ${it.localizedMessage}"
                                                }
                                        } else {
                                            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    }
                                },
                                enabled = config.allowAudioSpeakerTest && !config.isRestrictedState,
                                colors = ButtonDefaults.buttonColors(containerColor = roles.userFuncBorder),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("record_audio_check_button")
                            ) {
                                Icon(
                                    if (isRecordingAudio) Icons.Filled.Stop else Icons.Filled.Mic,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(if (isRecordingAudio) "Stop" else "Record")
                            }

                            OutlinedButton(
                                onClick = {
                                    mediaManager.playLastAudioClip {
                                        audioStatusText = "Playback finished."
                                    }.onSuccess { audioStatusText = it }
                                        .onFailure { audioStatusText = it.localizedMessage ?: "No clip" }
                                },
                                enabled = !isRecordingAudio && config.allowAudioSpeakerTest && !config.isRestrictedState,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("play_audio_check_button")
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Play")
                            }
                        }
                    }
                }
            }
        }
    }
}
