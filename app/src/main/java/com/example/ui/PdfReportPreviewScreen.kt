package com.example.ui

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TableChart
import com.example.R
import com.example.reporting.CsvReportGenerator
import com.example.reporting.PdfReportGenerator
import com.example.ui.theme.LocalKioskRoleColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfReportPreviewScreen(
    report: PdfReportGenerator.GeneratedPdfReport?,
    csvReport: CsvReportGenerator.GeneratedCsvReport? = report?.companionCsvReport,
    deviceId: String,
    onMarkExternalIntent: (Long) -> Unit,
    onSaveToUri: (Uri) -> Unit,
    onSaveCsvToUri: (Uri) -> Unit = {},
    onShareReport: (Activity, Boolean) -> Unit = { _, _ -> },
    onPrintToWifiPrinter: (Activity) -> Unit,
    onBackToAdmin: () -> Unit
) {
    BackHandler(onBack = onBackToAdmin)
    val roles = LocalKioskRoleColors.current
    val context = LocalContext.current
    val activity = context as? Activity

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) {
            onSaveToUri(uri)
        }
    }

    val createCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            onSaveCsvToUri(uri)
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "IT Device Report (PDF & CSV)",
                        color = roles.adminAccent
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBackToAdmin,
                        modifier = Modifier.testTag("pdf_preview_back_button")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back to IT Admin Console"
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
            if (report == null) {
                Text(
                    text = "No PDF report generated yet.",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(24.dp)
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 760.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(roles.alertSurfaceWarning, MaterialTheme.shapes.medium)
                            .border(1.dp, roles.alertAccentWarning, MaterialTheme.shapes.medium)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Filled.Warning,
                                contentDescription = null,
                                tint = roles.alertAccentWarning,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Operational Diagnostic Export — Not Forensic / Server-Certified",
                                style = MaterialTheme.typography.titleMedium,
                                color = roles.alertAccentWarning,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = buildString {
                                append("PDF: ${report.fileName} (${report.pageCount} pages) • Device: $deviceId\n")
                                if (csvReport != null) {
                                    append("CSV: ${csvReport.fileName} (${csvReport.rowCount} rows)\n")
                                }
                                append("SHA-256: ${report.pdfSha256Digest}")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = {
                                onMarkExternalIntent(20_000L)
                                createDocumentLauncher.launch(report.fileName)
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = roles.adminButtonBg,
                                contentColor = roles.adminOnButton
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 50.dp)
                                .testTag("save_pdf_saf_button")
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_save_pdf))
                        }

                        if (csvReport != null) {
                            OutlinedButton(
                                onClick = {
                                    onMarkExternalIntent(20_000L)
                                    createCsvLauncher.launch(csvReport.fileName)
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 50.dp)
                                    .testTag("preview_export_csv_button")
                            ) {
                                Icon(Icons.Filled.TableChart, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.btn_export_csv))
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (activity != null) {
                                    onShareReport(activity, false)
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 50.dp)
                                .testTag("preview_share_pdf_button")
                        ) {
                            Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Share PDF")
                        }

                        OutlinedButton(
                            onClick = {
                                if (activity != null) {
                                    onPrintToWifiPrinter(activity)
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 50.dp)
                                .testTag("print_wifi_network_button")
                        ) {
                            Icon(Icons.Filled.Print, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_print_network))
                        }
                    }

                    Text(
                        text = "Save PDF/CSV exports locally via Storage Access Framework, Share sends via FileProvider to approved enterprise apps/email, and Wi-Fi Printer opens Android's Mopria / IPP print spooler.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    report.previewBitmaps.forEachIndexed { index, bitmap ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text(
                                    text = "Page ${index + 1} of ${report.pageCount}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color(0xFF334155),
                                    modifier = Modifier.padding(bottom = 6.dp)
                                )
                                Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription = "PDF Page ${index + 1}",
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(595f / 842f)
                                        .border(1.dp, Color(0xFFCBD5E1)),
                                    contentScale = ContentScale.Fit
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
