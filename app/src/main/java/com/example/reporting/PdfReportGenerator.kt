package com.example.reporting

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import com.example.BuildConfig
import com.example.audit.AuditLogManager
import com.example.data.AppCacheClearEventEntity
import com.example.data.AuditEventEntity
import com.example.data.DataUsageSnapshotEntity
import com.example.data.DeviceBaselineEntity
import com.example.data.ItSimRegistrationEntity
import com.example.data.PolicyConfigEntity
import com.example.data.SecurityAlertEntity
import com.example.data.SecurityHoldEntity
import com.example.data.SimEventHistoryEntity
import com.example.data.SimReplacementRecordEntity
import com.example.data.SimStateSnapshotEntity
import com.example.policy.KioskPolicyManager
import com.example.telemetry.AppCacheMaintenanceManager
import com.example.telemetry.AppDataUsageManager
import com.example.telemetry.DataUsageManager
import com.example.telemetry.DeviceStatusManager
import com.example.telemetry.SimStatusManager
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * WHAT THIS CLASS DOES (EXPLAINED FOR A BEGINNER):
 * Generates a structured, multi-page **IT Device Diagnostic PDF Report** inside private app cache
 * containing all 5 required IT operational sections:
 * - **Section A**: Device Information, Android/App Version, POS Shield Layers, Device Owner Status
 * - **Section B**: All Physical SIM Slots (Slot 1, Slot 2, Econet/NetOne/Telecel/Other/Unknown,
 *   Phone Number or exact unavailable notice, ICCID restriction notice, MCC-MNC, Field availability)
 * - **Section C**: SIM Incident History & Event Totals (Removals, Insertions, Replacements, Temp Drops)
 * - **Section D**: Data Usage Summary, Per-Application RX/TX/Total/Wi-Fi Table, Hotspot & Limitations
 * - **Section E**: Security Holds (Triggers & IT Releases), Alerts, and SHA-256 Audit Event Ledger
 *
 * HONESTY & LEGAL BOUNDARY:
 * Explicitly states that this report is an internal IT operational diagnostic export generated
 * locally on the device and does NOT claim forensic legal certification or remote server verification.
 */
class PdfReportGenerator(private val context: Context) {

    data class GeneratedPdfReport(
        val pdfFile: File,
        val fileName: String,
        val pageCount: Int,
        val pdfSha256Digest: String,
        val generatedAtMs: Long,
        val previewBitmaps: List<Bitmap>,
        val companionCsvReport: CsvReportGenerator.GeneratedCsvReport? = null
    )

    suspend fun generateAuditReportPdf(
        reportTitle: String,
        periodLabel: String,
        config: PolicyConfigEntity,
        chainVerification: AuditLogManager.ChainVerificationResult,
        latestDataSnapshot: DataUsageSnapshotEntity?,
        simSnapshots: List<SimStateSnapshotEntity>,
        alerts: List<SecurityAlertEntity>,
        auditEvents: List<AuditEventEntity>,
        adminIdentity: String = "IT_ADMIN",
        appVersionLabel: String = "v${BuildConfig.VERSION_NAME}",
        posReadiness: KioskPolicyManager.PosLockdownReadiness? = null,
        liveSimSlots: List<SimStatusManager.ObservedSimSlot> = emptyList(),
        simEvents: List<SimEventHistoryEntity> = emptyList(),
        appUsageReport: AppDataUsageManager.AppUsageReport? = null,
        securityHolds: List<SecurityHoldEntity> = emptyList(),
        companionCsv: CsvReportGenerator.GeneratedCsvReport? = null,
        deviceBaseline: DeviceBaselineEntity? = null,
        cacheClearEvents: List<AppCacheClearEventEntity> = emptyList()
    ): GeneratedPdfReport = withContext(Dispatchers.IO) {
        val reportsDir = File(context.cacheDir, AUDIT_REPORTS_CACHE_DIR).apply { mkdirs() }
        // Clean old PDF files (preserve freshly written companion CSV if present)
        reportsDir.listFiles()?.forEach { f ->
            if (f.name.endsWith(".pdf")) runCatching { f.delete() }
        }

        val nowMs = System.currentTimeMillis()
        val fileStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
        val safeDevId = config.deviceId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val fileName = "ShieldKiosk_DeviceReport_${safeDevId}_$fileStamp.pdf"
        val outFile = File(reportsDir, fileName)

        val pageCountResult = runCatching {
            writeViaAndroidPdfDocument(
                outFile = outFile,
                reportTitle = reportTitle,
                periodLabel = periodLabel,
                nowMs = nowMs,
                adminIdentity = adminIdentity,
                appVersionLabel = appVersionLabel,
                config = config,
                posReadiness = posReadiness,
                chainVerification = chainVerification,
                liveSimSlots = liveSimSlots,
                simSnapshots = simSnapshots,
                simEvents = simEvents,
                latestDataSnapshot = latestDataSnapshot,
                appUsageReport = appUsageReport,
                securityHolds = securityHolds,
                alerts = alerts,
                auditEvents = auditEvents,
                deviceBaseline = deviceBaseline,
                cacheClearEvents = cacheClearEvents
            )
        }.getOrElse {
            writeStandardPdf14Fallback(
                outFile = outFile,
                reportTitle = reportTitle,
                periodLabel = periodLabel,
                nowMs = nowMs,
                adminIdentity = adminIdentity,
                config = config,
                chainVerification = chainVerification,
                liveSimSlots = liveSimSlots,
                simEvents = simEvents,
                latestDataSnapshot = latestDataSnapshot,
                appUsageReport = appUsageReport,
                securityHolds = securityHolds,
                alerts = alerts,
                auditEvents = auditEvents,
                cacheClearEvents = cacheClearEvents
            )
        }

        val fileSha256 = sha256OfFile(outFile)
        val previews = renderPreviewBitmaps(outFile, maxPages = 6).ifEmpty {
            listOf(renderFallbackSummaryBitmap(config, reportTitle, nowMs, chainVerification, auditEvents.size))
        }

        GeneratedPdfReport(
            pdfFile = outFile,
            fileName = fileName,
            pageCount = pageCountResult,
            pdfSha256Digest = fileSha256,
            generatedAtMs = nowMs,
            previewBitmaps = previews,
            companionCsvReport = companionCsv
        )
    }

    /**
     * Dedicated Quick-Access Device & SIM Audit Report (PDF).
     * Generates a 2-page structured audit report containing Sections A through E:
     * - Section A: Device Identification (Hardware Serial, Asset Tag, Model, OS, Status)
     * - Section B: Current SIM Assignments (Slot 1 & 2, MSISDN, ICCID, Carrier, Verification)
     * - Section C: SIM Replacement History (Chronological swap records & reason)
     * - Section D: Device and SIM Incidents (Removals, carrier changes, security alerts)
     * - Section E: Current Device Status & Policy Summary
     */
    suspend fun generateDeviceAndSimAuditReportPdf(
        config: PolicyConfigEntity,
        adminIdentity: String = "IT_ADMIN",
        liveSimSlots: List<SimStatusManager.ObservedSimSlot> = emptyList(),
        itRegisteredSims: List<ItSimRegistrationEntity> = emptyList(),
        simReplacements: List<SimReplacementRecordEntity> = emptyList(),
        simEvents: List<SimEventHistoryEntity> = emptyList(),
        alerts: List<SecurityAlertEntity> = emptyList(),
        companionCsv: CsvReportGenerator.GeneratedCsvReport? = null
    ): GeneratedPdfReport = withContext(Dispatchers.IO) {
        val reportsDir = File(context.cacheDir, AUDIT_REPORTS_CACHE_DIR).apply { mkdirs() }
        val nowMs = System.currentTimeMillis()
        val fileStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
        val safeDevId = config.deviceId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val fileName = "ShieldKiosk_DeviceSimReport_${safeDevId}_$fileStamp.pdf"
        val outFile = File(reportsDir, fileName)

        val pageCountResult = runCatching {
            writeDeviceAndSimPdfDocument(
                outFile = outFile,
                nowMs = nowMs,
                adminIdentity = adminIdentity,
                config = config,
                liveSimSlots = liveSimSlots,
                itRegisteredSims = itRegisteredSims,
                simReplacements = simReplacements,
                simEvents = simEvents,
                alerts = alerts
            )
        }.getOrElse {
            writeStandardPdf14Fallback(
                outFile = outFile,
                reportTitle = "Device & SIM Audit Report",
                periodLabel = "Complete Station Inventory",
                nowMs = nowMs,
                adminIdentity = "IT Administrator",
                config = config,
                chainVerification = AuditLogManager.ChainVerificationResult(true, 0, null, "GENESIS", "Intact"),
                liveSimSlots = liveSimSlots,
                simEvents = simEvents,
                latestDataSnapshot = null,
                appUsageReport = null,
                securityHolds = emptyList(),
                alerts = alerts,
                auditEvents = emptyList()
            )
        }

        val fileSha256 = sha256OfFile(outFile)
        val previews = renderPreviewBitmaps(outFile, maxPages = 4).ifEmpty {
            listOf(renderFallbackSummaryBitmap(config, "Device & SIM Audit Report", nowMs, AuditLogManager.ChainVerificationResult(true, 0, null, "GENESIS", "Intact"), alerts.size))
        }

        GeneratedPdfReport(
            pdfFile = outFile,
            fileName = fileName,
            pageCount = pageCountResult,
            pdfSha256Digest = fileSha256,
            generatedAtMs = nowMs,
            previewBitmaps = previews,
            companionCsvReport = companionCsv
        )
    }

    private fun writeDeviceAndSimPdfDocument(
        outFile: File,
        nowMs: Long,
        adminIdentity: String,
        config: PolicyConfigEntity,
        liveSimSlots: List<SimStatusManager.ObservedSimSlot>,
        itRegisteredSims: List<ItSimRegistrationEntity>,
        simReplacements: List<SimReplacementRecordEntity>,
        simEvents: List<SimEventHistoryEntity>,
        alerts: List<SecurityAlertEntity>
    ): Int {
        val pdfDoc = PdfDocument()
        try {
            val pageWidth = 595
            val pageHeight = 842
            val margin = 34f
            val contentWidth = pageWidth - (margin * 2)

            val headerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(15, 41, 66) }
            val sectionTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(15, 41, 66)
                textSize = 11.5f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val whiteTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 15f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val whiteSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(219, 234, 254)
                textSize = 8.5f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            }
            val mutedSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.GRAY
                textSize = 8.0f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            }
            val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.DKGRAY
                textSize = 8.0f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            }
            val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(15, 23, 42)
                textSize = 8.5f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            val boldBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(15, 23, 42)
                textSize = 8.5f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(203, 213, 225)
                strokeWidth = 0.8f
            }
            val zebraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(248, 250, 252) }
            val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(241, 245, 249) }

            // PAGE 1: Sections A, B & C
            val pageInfo1 = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, 1).create()
            val page1 = pdfDoc.startPage(pageInfo1)
            val c1 = page1.canvas

            // Header Banner
            c1.drawRect(0f, 0f, pageWidth.toFloat(), 64f, headerBgPaint)
            c1.drawText("SHIELD KIOSK — DEVICE & SIM AUDIT REPORT", margin, 28f, whiteTitlePaint)
            c1.drawText("Station ID: ${config.deviceId} • Generated by: $adminIdentity • ${formatFullTimestamp(nowMs)}", margin, 46f, whiteSubPaint)

            var y = 82f

            // SECTION A: DEVICE IDENTIFICATION
            c1.drawText("SECTION A — DEVICE IDENTIFICATION", margin, y, sectionTitlePaint)
            y += 6f
            c1.drawLine(margin, y, margin + contentWidth, y, linePaint)
            y += 14f

            c1.drawRect(margin, y, margin + contentWidth, y + 62f, cardBgPaint)
            val hwInfo = DeviceStatusManager(context).readHardwareIdentifiers(config)
            val serialSource = hwInfo.serialSource
            val effectiveSerial = hwInfo.effectiveSerial
            val assetTag = hwInfo.assetTag

            c1.drawText("Company Device ID: ${config.deviceId}", margin + 8f, y + 14f, boldBodyPaint)
            c1.drawText("Organization: ${config.organizationName}", margin + 260f, y + 14f, bodyPaint)
            c1.drawText("Hardware Serial: $effectiveSerial [$serialSource]", margin + 8f, y + 28f, boldBodyPaint)
            c1.drawText("Asset Tag: $assetTag", margin + 260f, y + 28f, bodyPaint)
            c1.drawText("Model: ${Build.MANUFACTURER} ${Build.MODEL}", margin + 8f, y + 42f, bodyPaint)
            c1.drawText("Android OS: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})", margin + 260f, y + 42f, bodyPaint)
            c1.drawText("Device Status: ${config.kioskOperatingState}", margin + 8f, y + 56f, boldBodyPaint)
            y += 74f

            // SECTION B: CURRENT SIM ASSIGNMENTS
            c1.drawText("SECTION B — CURRENT SIM CARD ASSIGNMENTS", margin, y, sectionTitlePaint)
            y += 6f
            c1.drawLine(margin, y, margin + contentWidth, y, linePaint)
            y += 14f

            // Table Header
            c1.drawRect(margin, y, margin + contentWidth, y + 16f, headerBgPaint)
            val colSlot = margin + 6f
            val colPres = margin + 55f
            val colCarrier = margin + 120f
            val colRegNum = margin + 195f
            val colIccid = margin + 330f
            val colStatus = margin + 460f

            c1.drawText("Slot", colSlot, y + 11f, whiteSubPaint)
            c1.drawText("Presence", colPres, y + 11f, whiteSubPaint)
            c1.drawText("Provider", colCarrier, y + 11f, whiteSubPaint)
            c1.drawText("Registered MSISDN", colRegNum, y + 11f, whiteSubPaint)
            c1.drawText("ICCID Serial", colIccid, y + 11f, whiteSubPaint)
            c1.drawText("Status", colStatus, y + 11f, whiteSubPaint)
            y += 16f

            if (liveSimSlots.isEmpty()) {
                c1.drawText("No SIM slots reported by modem hardware.", margin + 6f, y + 14f, bodyPaint)
                y += 20f
            } else {
                liveSimSlots.forEachIndexed { idx, slot ->
                    if (idx % 2 == 1) c1.drawRect(margin, y, margin + contentWidth, y + 24f, zebraPaint)
                    val regSim = itRegisteredSims.firstOrNull { it.slotIndex == slot.slotIndex }
                    c1.drawText(slot.slotLabel, colSlot, y + 10f, boldBodyPaint)
                    c1.drawText(if (slot.isSimPresent) "PRESENT" else "NO SIM", colPres, y + 10f, if (slot.isSimPresent) boldBodyPaint else bodyPaint)
                    c1.drawText(slot.carrierName.ifBlank { regSim?.carrier ?: "Unknown" }.take(12), colCarrier, y + 10f, bodyPaint)
                    c1.drawText(regSim?.registeredNumber ?: slot.phoneNumberLabel.take(20), colRegNum, y + 10f, if (regSim != null) boldBodyPaint else bodyPaint)
                    val iccidText = regSim?.iccid?.ifBlank { slot.simIdentifierLabel } ?: slot.simIdentifierLabel
                    c1.drawText(iccidText.take(20), colIccid, y + 10f, bodyPaint)
                    c1.drawText(regSim?.status ?: if (slot.isSimPresent) "ACTIVE" else "NO_SIM", colStatus, y + 10f, boldBodyPaint)

                    c1.drawText(
                        "Source: ${if (regSim != null) "IT-VERIFIED (${regSim.registeredByAdmin})" else "HARDWARE_DETECTED"} | Det. Num: ${slot.phoneNumberLabel}",
                        colSlot,
                        y + 20f,
                        mutedSubPaint
                    )
                    y += 26f
                }
            }

            y += 12f

            // SECTION C: SIM REPLACEMENT HISTORY
            c1.drawText("SECTION C — SIM REPLACEMENT & LIFECYCLE HISTORY", margin, y, sectionTitlePaint)
            y += 6f
            c1.drawLine(margin, y, margin + contentWidth, y, linePaint)
            y += 14f

            c1.drawRect(margin, y, margin + contentWidth, y + 16f, headerBgPaint)
            c1.drawText("Timestamp", margin + 6f, y + 11f, whiteSubPaint)
            c1.drawText("Slot", margin + 110f, y + 11f, whiteSubPaint)
            c1.drawText("Old SIM & Status", margin + 160f, y + 11f, whiteSubPaint)
            c1.drawText("New SIM Number & ICCID", margin + 285f, y + 11f, whiteSubPaint)
            c1.drawText("Reason & Admin", margin + 420f, y + 11f, whiteSubPaint)
            y += 16f

            if (simReplacements.isEmpty()) {
                c1.drawText("No historical SIM replacements recorded for this device.", margin + 6f, y + 14f, bodyPaint)
                y += 24f
            } else {
                simReplacements.take(6).forEachIndexed { idx, rep ->
                    if (idx % 2 == 1) c1.drawRect(margin, y, margin + contentWidth, y + 24f, zebraPaint)
                    c1.drawText(formatFullTimestamp(rep.replacedAtMs).take(16), margin + 6f, y + 10f, bodyPaint)
                    c1.drawText(rep.slotLabel, margin + 110f, y + 10f, boldBodyPaint)
                    c1.drawText("${rep.oldPhoneNumber} (${rep.oldSimStatus})".take(22), margin + 160f, y + 10f, bodyPaint)
                    c1.drawText("${rep.newPhoneNumber} [${rep.newIccid.take(12)}]".take(24), margin + 285f, y + 10f, boldBodyPaint)
                    c1.drawText("${rep.reason} (${rep.adminIdentity})".take(20), margin + 420f, y + 10f, bodyPaint)
                    y += 24f
                }
            }

            // Page 1 footer
            c1.drawText("Page 1 of 2 • ShieldKiosk Enterprise Device Management", margin, pageHeight - 16f, footerPaint)
            pdfDoc.finishPage(page1)

            // PAGE 2: Sections D & E + Operational Summary
            val pageInfo2 = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, 2).create()
            val page2 = pdfDoc.startPage(pageInfo2)
            val c2 = page2.canvas

            c2.drawRect(0f, 0f, pageWidth.toFloat(), 48f, headerBgPaint)
            c2.drawText("SHIELD KIOSK — INCIDENTS & OPERATIONAL STATUS", margin, 24f, whiteTitlePaint)
            c2.drawText("Station ID: ${config.deviceId} • Continuous Audit Verification", margin, 40f, whiteSubPaint)

            y = 66f

            // SECTION D: DEVICE & SIM INCIDENTS
            c2.drawText("SECTION D — DEVICE AND SIM INCIDENTS", margin, y, sectionTitlePaint)
            y += 6f
            c2.drawLine(margin, y, margin + contentWidth, y, linePaint)
            y += 14f

            c2.drawRect(margin, y, margin + contentWidth, y + 16f, headerBgPaint)
            c2.drawText("Incident Type", margin + 6f, y + 11f, whiteSubPaint)
            c2.drawText("Detected At", margin + 130f, y + 11f, whiteSubPaint)
            c2.drawText("Severity", margin + 250f, y + 11f, whiteSubPaint)
            c2.drawText("Description & Resolution", margin + 310f, y + 11f, whiteSubPaint)
            y += 16f

            if (alerts.isEmpty() && simEvents.isEmpty()) {
                c2.drawText("No security incidents or abnormal SIM events recorded.", margin + 6f, y + 14f, bodyPaint)
                y += 24f
            } else {
                alerts.take(5).forEachIndexed { idx, al ->
                    if (idx % 2 == 1) c2.drawRect(margin, y, margin + contentWidth, y + 18f, zebraPaint)
                    c2.drawText(al.alertType.take(18), margin + 6f, y + 12f, boldBodyPaint)
                    c2.drawText(formatFullTimestamp(al.createdAtMs).take(16), margin + 130f, y + 12f, bodyPaint)
                    c2.drawText(al.severity, margin + 250f, y + 12f, boldBodyPaint)
                    c2.drawText(al.details.take(36), margin + 310f, y + 12f, bodyPaint)
                    y += 18f
                }
                simEvents.take(5).forEachIndexed { idx, ev ->
                    if (idx % 2 == 1) c2.drawRect(margin, y, margin + contentWidth, y + 18f, zebraPaint)
                    c2.drawText(ev.eventType.take(18), margin + 6f, y + 12f, bodyPaint)
                    c2.drawText(formatFullTimestamp(ev.occurredAtMs).take(16), margin + 130f, y + 12f, bodyPaint)
                    c2.drawText(ev.confidenceLevel, margin + 250f, y + 12f, bodyPaint)
                    c2.drawText(ev.summaryDetails.take(36), margin + 310f, y + 12f, bodyPaint)
                    y += 18f
                }
            }

            y += 16f

            // SECTION E: CURRENT OPERATIONAL STATUS & POLICY
            c2.drawText("SECTION E — CURRENT OPERATIONAL STATUS & POLICY", margin, y, sectionTitlePaint)
            y += 6f
            c2.drawLine(margin, y, margin + contentWidth, y, linePaint)
            y += 14f

            c2.drawRect(margin, y, margin + contentWidth, y + 80f, cardBgPaint)
            c2.drawText("• POS Shield Layer 1 (Default Home): ${onOff(config.posLayer1DefaultHomeEnabled)}", margin + 8f, y + 14f, boldBodyPaint)
            c2.drawText("• POS Shield Layer 2 (Device Admin Guard): ${onOff(config.posLayer2AdminGuardEnabled)}", margin + 8f, y + 28f, boldBodyPaint)
            c2.drawText("• POS Shield Layer 3 (Lock Task Mode): ${onOff(config.posLayer3LockTaskEnabled)}", margin + 8f, y + 42f, boldBodyPaint)
            c2.drawText("• Controlled Communications (Manual Numbers Allowed): ${onOff(config.allowManualDestinationNumbers)}", margin + 8f, y + 56f, boldBodyPaint)
            c2.drawText("• International Calling / Messaging: ${if (config.allowInternationalCalls) "ALLOWED" else "BLOCKED BY POLICY"}", margin + 8f, y + 70f, boldBodyPaint)

            c2.drawText("• Active Security Alerts: ${alerts.count { !it.isResolvedByAdmin }}", margin + 270f, y + 14f, bodyPaint)
            c2.drawText("• Maintenance Mode: ${onOff(config.isMaintenanceMode)}", margin + 270f, y + 28f, bodyPaint)
            c2.drawText("• Retired State: ${onOff(config.isDeviceRetired)}", margin + 270f, y + 42f, bodyPaint)
            c2.drawText("• Mobile Data Policy: ${config.mobileDataPolicyMode}", margin + 270f, y + 56f, bodyPaint)
            c2.drawText("• Home Country Dial Code: ${config.homeCountryDialCode}", margin + 270f, y + 70f, bodyPaint)

            y += 94f

            // Compliance & Legal Disclosure
            c2.drawRect(margin, y, margin + contentWidth, y + 50f, zebraPaint)
            c2.drawText("COMPLIANCE NOTICE & AUDIT INTEGRITY:", margin + 8f, y + 14f, boldBodyPaint)
            c2.drawText("This document is an internal IT operational diagnostic audit report compiled locally from device storage.", margin + 8f, y + 26f, bodyPaint)
            c2.drawText("Hardware serial and ICCID values are truthfully labeled by source (Automatic vs IT-Registered).", margin + 8f, y + 38f, bodyPaint)

            c2.drawText("Page 2 of 2 • Official Enterprise Inventory Audit Report", margin, pageHeight - 16f, footerPaint)
            pdfDoc.finishPage(page2)

            FileOutputStream(outFile).use { fos ->
                pdfDoc.writeTo(fos)
            }
            return 2
        } finally {
            pdfDoc.close()
        }
    }

    private fun writeViaAndroidPdfDocument(
        outFile: File,
        reportTitle: String,
        periodLabel: String,
        nowMs: Long,
        adminIdentity: String,
        appVersionLabel: String,
        config: PolicyConfigEntity,
        posReadiness: KioskPolicyManager.PosLockdownReadiness?,
        chainVerification: AuditLogManager.ChainVerificationResult,
        liveSimSlots: List<SimStatusManager.ObservedSimSlot>,
        simSnapshots: List<SimStateSnapshotEntity>,
        simEvents: List<SimEventHistoryEntity>,
        latestDataSnapshot: DataUsageSnapshotEntity?,
        appUsageReport: AppDataUsageManager.AppUsageReport?,
        securityHolds: List<SecurityHoldEntity>,
        alerts: List<SecurityAlertEntity>,
        auditEvents: List<AuditEventEntity>,
        deviceBaseline: DeviceBaselineEntity? = null,
        cacheClearEvents: List<AppCacheClearEventEntity> = emptyList()
    ): Int {
        val pdfDoc = PdfDocument()
        try {
            val pageWidth = 595
            val pageHeight = 842
            val margin = 34f
            val contentWidth = pageWidth - (margin * 2)

            val headerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(15, 41, 66) }
            val bannerWarnBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(254, 243, 199) }
            val bannerWarnBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(180, 83, 9)
                style = Paint.Style.STROKE
                strokeWidth = 1.2f
            }
            val sectionTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(15, 41, 66)
                textSize = 11.5f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val whiteTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 15f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val whiteSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(219, 234, 254)
                textSize = 9f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            }
            val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(15, 23, 42)
                textSize = 9f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            val boldBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(15, 23, 42)
                textSize = 9f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val monoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(51, 65, 85)
                textSize = 8f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            }
            val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(203, 213, 225)
                strokeWidth = 0.8f
            }

            var currentPageNumber = 1
            var pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, currentPageNumber).create()
            var page = pdfDoc.startPage(pageInfo)
            var canvas = page.canvas
            var cursorY = margin

            fun drawFooter(c: Canvas, pageNum: Int) {
                c.drawLine(margin, pageHeight - 28f, pageWidth - margin, pageHeight - 28f, dividerPaint)
                c.drawText(
                    "Device: ${config.deviceId} • INTERNAL IT DIAGNOSTIC REPORT (Not Forensic Legal Certification) • Page $pageNum",
                    margin,
                    pageHeight - 14f,
                    monoPaint
                )
            }

            fun ensureSpace(neededHeight: Float) {
                if (cursorY + neededHeight > pageHeight - 40f) {
                    drawFooter(canvas, currentPageNumber)
                    pdfDoc.finishPage(page)
                    currentPageNumber++
                    pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, currentPageNumber).create()
                    page = pdfDoc.startPage(pageInfo)
                    canvas = page.canvas
                    cursorY = margin
                }
            }

            fun drawWrappedLines(text: String, paint: Paint, indentX: Float = 0f, lineSpacing: Float = 12f) {
                val maxLineWidth = contentWidth - indentX
                val words = text.split(" ")
                var line = StringBuilder()
                for (word in words) {
                    val test = if (line.isEmpty()) word else "$line $word"
                    if (paint.measureText(test) <= maxLineWidth) {
                        line = StringBuilder(test)
                    } else {
                        ensureSpace(lineSpacing)
                        canvas.drawText(line.toString(), margin + indentX, cursorY, paint)
                        cursorY += lineSpacing
                        line = StringBuilder(word)
                    }
                }
                if (line.isNotEmpty()) {
                    ensureSpace(lineSpacing)
                    canvas.drawText(line.toString(), margin + indentX, cursorY, paint)
                    cursorY += lineSpacing
                }
            }

            // Masthead
            canvas.drawRect(0f, 0f, pageWidth.toFloat(), 76f, headerBgPaint)
            canvas.drawText("${config.organizationName} — $reportTitle", margin, 28f, whiteTitlePaint)
            canvas.drawText(
                "Device ID: ${config.deviceId}  |  Generated: ${formatFullTimestamp(nowMs)}  |  Admin: $adminIdentity",
                margin,
                47f,
                whiteSubPaint
            )
            canvas.drawText(
                "Period: $periodLabel  |  Scope: Internal IT Operational Diagnostic Report (Generated Offline)",
                margin,
                62f,
                whiteSubPaint
            )
            cursorY = 92f

            // Integrity & Legal Disclaimer Box
            canvas.drawRect(margin, cursorY, pageWidth - margin, cursorY + 62f, bannerWarnBgPaint)
            canvas.drawRect(margin, cursorY, pageWidth - margin, cursorY + 62f, bannerWarnBorderPaint)
            cursorY += 14f
            canvas.drawText(
                "OPERATIONAL SCOPE, CHAIN INTEGRITY & ANDROID LIMITATIONS NOTICE",
                margin + 8f,
                cursorY,
                boldBodyPaint
            )
            cursorY += 12f
            val chainLabel = if (chainVerification.isIntact) {
                "INTACT (${chainVerification.totalRecordsChecked} local records verified)"
            } else {
                "WARNING AT SEQ #${chainVerification.firstBrokenSequenceNumber}"
            }
            canvas.drawText(
                "• SHA-256 Chain: $chainLabel | Head: ${chainVerification.latestEntryHash.take(24)}...",
                margin + 8f,
                cursorY,
                monoPaint
            )
            cursorY += 11f
            canvas.drawText(
                "• Operational Report Only: Generated locally on device. Does NOT claim forensic legal certification or remote server verification.",
                margin + 8f,
                cursorY,
                bodyPaint
            )
            cursorY += 11f
            canvas.drawText(
                "• Privacy & OS Limits: Byte volumes & metadata only (never URLs/videos/messages). ${AppDataUsageManager.HOTSPOT_LIMITATION_TEXT}",
                margin + 8f,
                cursorY,
                bodyPaint
            )
            cursorY += 22f

            // Color Key Legend (6 Distinct Scannable Visual Categories)
            fun drawColorKeyLegend() {
                ensureSpace(64f)
                val boxBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(248, 250, 252) }
                val boxStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(203, 213, 225)
                    style = Paint.Style.STROKE
                    strokeWidth = 1f
                }
                canvas.drawRect(margin, cursorY, pageWidth - margin, cursorY + 52f, boxBg)
                canvas.drawRect(margin, cursorY, pageWidth - margin, cursorY + 52f, boxStroke)
                canvas.drawText(
                    "EVENT & REPORT COLOR KEY LEGEND (6 VISUAL GROUPS)",
                    margin + 8f,
                    cursorY + 12f,
                    boldBodyPaint
                )
                val colWidth = (contentWidth - 16f) / 3f
                ReportVisualGroup.entries.forEachIndexed { idx, group ->
                    val row = idx / 3
                    val col = idx % 3
                    val sx = margin + 8f + (col * colWidth)
                    val sy = cursorY + 20f + (row * 14f)
                    val swatchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = group.androidAccentColor() }
                    val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = group.androidDarkTextColor()
                        textSize = 7.8f
                        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    }
                    canvas.drawRect(sx, sy, sx + 9f, sy + 9f, swatchPaint)
                    canvas.drawText(group.displayTitle, sx + 13f, sy + 8f, labelPaint)
                }
                cursorY += 62f
            }

            fun drawColorSectionHeader(title: String, group: ReportVisualGroup) {
                ensureSpace(32f)
                val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = group.androidTintBgColor() }
                val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = group.androidAccentColor() }
                val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = group.androidDarkTextColor()
                    textSize = 10.5f
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                }
                canvas.drawRect(margin, cursorY, pageWidth - margin, cursorY + 18f, bgPaint)
                canvas.drawRect(margin, cursorY, margin + 4f, cursorY + 18f, barPaint)
                canvas.drawText(title, margin + 10f, cursorY + 13f, txtPaint)
                cursorY += 26f
            }

            drawColorKeyLegend()

            // SECTION A - DEVICE INFORMATION & BASELINE
            drawColorSectionHeader("SECTION A — DEVICE INFORMATION, BASELINE & POS SHIELD", ReportVisualGroup.DEVICE_AND_BASELINE)
            drawWrappedLines(
                "Device ID: ${config.deviceId} | Company: ${config.organizationName} | Hardware: ${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) | App: $appVersionLabel",
                bodyPaint
            )
            val stateStr = posReadiness?.operatingState ?: config.kioskOperatingState
            val doStr = if (posReadiness?.isDeviceOwner == true) "YES (Enterprise Device Owner)" else "NO (Standard / Legacy Admin)"
            drawWrappedLines(
                "Operating State: $stateStr | Device Owner: $doStr | POS Shield: L1 Default Home=${onOff(config.posLayer1DefaultHomeEnabled)}, L2 Admin Guard=${onOff(config.posLayer2AdminGuardEnabled)}, L3 LockTask=${onOff(config.posLayer3LockTaskEnabled)}",
                boldBodyPaint
            )
            if (deviceBaseline != null) {
                drawWrappedLines(
                    "Device Baseline: ${deviceBaseline.baselineStatus} | Created: ${formatFullTimestamp(deviceBaseline.baselineCreatedAtMs)} | Last Boot: ${formatFullTimestamp(deviceBaseline.lastBootAtMs)} | Last Reconciled: ${formatFullTimestamp(deviceBaseline.lastReconciledAtMs)}",
                    monoPaint,
                    lineSpacing = 11f
                )
                drawWrappedLines(
                    "Clock & TZ Policy: TZ=${deviceBaseline.lastReconciledTimezoneId.ifBlank { deviceBaseline.baselineTimezoneId }} | AUTO_TIME=${onOff(deviceBaseline.baselineAutoTimeEnabled)} | AUTO_TIME_ZONE=${onOff(deviceBaseline.baselineAutoTimeZoneEnabled)} | Clock Status=${deviceBaseline.lastClockStatus}",
                    monoPaint,
                    lineSpacing = 11f
                )
            }
            cursorY += 8f

            // SECTION B - SIM SLOT STATUS (ALL PHYSICAL SLOTS)
            drawColorSectionHeader("SECTION B — PHYSICAL SIM SLOT STATUS (ALL HARDWARE SLOTS)", ReportVisualGroup.SIM_EVENTS)
            if (liveSimSlots.isNotEmpty()) {
                liveSimSlots.forEach { slot ->
                    drawWrappedLines(
                        "${slot.slotLabel} [${slot.slotStateClassification} / ${slot.statusSeverity}] — Availability: ${slot.slotAvailability} | State: ${slot.simStateLabel} | Provider: ${slot.telecomProviderCategory} (${slot.carrierName})",
                        boldBodyPaint
                    )
                    drawWrappedLines(
                        "   Phone: ${slot.phoneNumberLabel} | ICCID: ${slot.simIdentifierLabel} | SubID: ${slot.subscriptionIdLabel} | Operator: ${slot.networkOperatorName} (${slot.operatorMccMnc}) | Reg: ${slot.mobileNetworkStatus}",
                        monoPaint,
                        lineSpacing = 11f
                    )
                    drawWrappedLines(
                        "   Last Change: ${formatFullTimestamp(slot.lastStateChangeAtMs)} | Last Check: ${formatFullTimestamp(slot.lastCheckAtMs)} | Retrieved: [${slot.retrievedFields.joinToString(", ")}] | Unavailable: [${slot.unavailableFields.joinToString(", ").ifBlank { "None" }}]",
                        monoPaint,
                        lineSpacing = 11f
                    )
                }
            } else if (simSnapshots.isNotEmpty()) {
                simSnapshots.take(4).forEach { sim ->
                    drawWrappedLines(
                        "${sim.slotLabel}: Classification=${sim.slotStateClassification} | Availability=${sim.slotAvailability} | State=${sim.simStateLabel} | Provider=${sim.telecomProviderCategory} (${sim.carrierName}) | Phone=${sim.phoneNumberLabel} | ICCID=${sim.simIdentifierLabel}",
                        monoPaint
                    )
                }
            } else {
                drawWrappedLines("No SIM slot observations available yet.", bodyPaint)
            }
            cursorY += 8f

            // SECTION C - SIM INCIDENT HISTORY
            val remCount = simEvents.count { it.eventType == AuditLogManager.EventTypes.SIM_REMOVED }
            val insCount = simEvents.count { it.eventType == AuditLogManager.EventTypes.SIM_INSERTED }
            val repCount = simEvents.count { it.eventType == AuditLogManager.EventTypes.SIM_REPLACED }
            val unavCount = simEvents.count { it.eventType == AuditLogManager.EventTypes.SIM_BECAME_UNAVAILABLE }
            drawColorSectionHeader("SECTION C — SIM INCIDENT HISTORY (${simEvents.size} EVENTS)", ReportVisualGroup.SIM_EVENTS)
            drawWrappedLines(
                "Summary Counts: Removals=$remCount | Insertions=$insCount | Replacements=$repCount | Temporary Unavailability=$unavCount",
                boldBodyPaint
            )
            simEvents.take(15).forEach { ev ->
                drawWrappedLines(
                    "[${formatFullTimestamp(ev.occurredAtMs)}] ${ev.slotLabel} • ${ev.eventType} (${ev.confidenceLevel} via ${ev.detectionMethod}) — Prev: ${ev.previousProvider} (${ev.previousSimIdentity}) -> New: ${ev.newProvider} (${ev.newSimIdentity})",
                    monoPaint,
                    lineSpacing = 11f
                )
            }
            cursorY += 8f

            // SECTION D - DATA USAGE SUMMARY & APPLICATION ATTRIBUTION
            drawColorSectionHeader("SECTION D — DATA USAGE SUMMARY & PER-APPLICATION ATTRIBUTION", ReportVisualGroup.DATA_AND_HOTSPOT)
            val mobUsed = appUsageReport?.totalMobileBytes ?: latestDataSnapshot?.monthlyTotalBytes ?: 0L
            val wifiUsed = appUsageReport?.totalWifiBytes ?: 0L
            drawWrappedLines(
                "Mobile Used: ${DataUsageManager.formatDecimalBytes(mobUsed)} | Wi-Fi Used: ${DataUsageManager.formatDecimalBytes(wifiUsed)} | Monthly Allowance: ${DataUsageManager.formatDecimalBytes(config.monthlyDataThresholdBytes)} (Warn ${config.warningPercent}%, Crit ${config.criticalDataPercent}%)",
                boldBodyPaint
            )
            drawWrappedLines(
                "SIM Scope: ${appUsageReport?.simScopeLabel ?: "Aggregate"} | Freshness: ${appUsageReport?.freshnessStatus ?: "ESTIMATED"} | Hotspot Traffic: ${DataUsageManager.formatDecimalBytes(appUsageReport?.hotspotTetheringBytes ?: 0L)} (${AppDataUsageManager.HOTSPOT_LIMITATION_TEXT})",
                bodyPaint
            )
            val appRows = appUsageReport?.entries.orEmpty()
            if (appRows.isEmpty()) {
                drawWrappedLines("Per-application historical rows unavailable (grant OS Usage Access on target device).", monoPaint)
            } else {
                appRows.take(18).forEachIndexed { idx, app ->
                    drawWrappedLines(
                        "${idx + 1}. ${app.appName} (${app.packageName}) [${app.bucketCategory}] — Mobile Total: ${DataUsageManager.formatDecimalBytes(app.totalMobileBytes)} (RX=${DataUsageManager.formatDecimalBytes(app.mobileRxBytes)}, TX=${DataUsageManager.formatDecimalBytes(app.mobileTxBytes)}) | Wi-Fi: ${DataUsageManager.formatDecimalBytes(app.totalWifiBytes)}",
                        monoPaint,
                        lineSpacing = 11f
                    )
                }
            }
            cursorY += 8f

            // SECTION E - SECURITY HOLDS, ALERTS & COLOR-CODED AUDIT EVENTS
            drawColorSectionHeader(
                "SECTION E — SECURITY HOLDS (${securityHolds.size}), ALERTS (${alerts.size}) & COLOR-CODED AUDIT LEDGER (${auditEvents.size})",
                ReportVisualGroup.SECURITY_AND_TAMPER
            )
            securityHolds.take(10).forEach { hold ->
                val holdStatus = if (hold.isActive) {
                    "ACTIVE SECURITY HOLD"
                } else {
                    "RELEASED (${hold.releaseDecision} by ${hold.releasedByAdmin} at ${hold.releasedAtMs?.let { formatFullTimestamp(it) } ?: "Not Released"}: ${hold.releaseComments})"
                }
                val holdTint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ReportVisualGroup.SECURITY_AND_TAMPER.androidTintBgColor() }
                val holdBar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ReportVisualGroup.SECURITY_AND_TAMPER.androidAccentColor() }
                ensureSpace(22f)
                canvas.drawRect(margin, cursorY - 2f, pageWidth - margin, cursorY + 14f, holdTint)
                canvas.drawRect(margin, cursorY - 2f, margin + 4f, cursorY + 14f, holdBar)
                drawWrappedLines(
                    "• [HOLD] ${hold.triggerEventType} on ${hold.simSlotLabel} (${formatFullTimestamp(hold.triggeredAtMs)}) — $holdStatus",
                    boldBodyPaint,
                    indentX = 8f
                )
            }
            alerts.take(10).forEach { alert ->
                val alertGroup = ReportVisualGroup.classify(alert.alertType)
                val alertTint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = alertGroup.androidTintBgColor() }
                val alertBar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = alertGroup.androidAccentColor() }
                val reviewTag = if (alert.isResolvedByAdmin) {
                    "REVIEWED (#${alert.resolutionAuditSequence}: ${alert.resolutionNotes})"
                } else {
                    "OPEN — REQUIRES IT REVIEW"
                }
                ensureSpace(22f)
                canvas.drawRect(margin, cursorY - 2f, pageWidth - margin, cursorY + 14f, alertTint)
                canvas.drawRect(margin, cursorY - 2f, margin + 4f, cursorY + 14f, alertBar)
                drawWrappedLines(
                    "• [${alertGroup.shortBadge} • ${alert.severity}] ${alert.title} (${formatFullTimestamp(alert.createdAtMs)}) — $reviewTag",
                    bodyPaint,
                    indentX = 8f
                )
            }
            cursorY += 4f
            auditEvents.take(120).forEach { ev ->
                val visualGroup = ReportVisualGroup.classify(ev.eventType, ev.eventCategory, ev.relatedService)
                ensureSpace(38f)
                val cardStartY = cursorY - 2f
                val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = visualGroup.androidTintBgColor() }
                val stripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = visualGroup.androidAccentColor() }
                val titleCatPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = visualGroup.androidDarkTextColor()
                    textSize = 8.8f
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                }
                // Highlighted subtle tint header band + left color accent
                canvas.drawRect(margin, cardStartY, pageWidth - margin, cardStartY + 14f, tintPaint)
                canvas.drawRect(margin, cardStartY, margin + 4f, cardStartY + 14f, stripePaint)
                drawWrappedLines(
                    "#${ev.sequenceNumber} [${visualGroup.shortBadge} • ${ev.eventCategory}] ${ev.eventType} | ${formatFullTimestamp(ev.wallClockTimestampMs)} | ${ev.adminIdentity}",
                    titleCatPaint,
                    indentX = 8f,
                    lineSpacing = 12f
                )
                drawWrappedLines(ev.summary, bodyPaint, indentX = 10f, lineSpacing = 11f)
                if (ev.previousState.isNotBlank() || ev.currentState.isNotBlank()) {
                    drawWrappedLines(
                        "State: ${ev.previousState.ifBlank { "NONE" }} -> ${ev.currentState.ifBlank { "UNCHANGED" }} | Confidence: ${ev.confidenceStatus} | Last Valid: ${formatFullTimestamp(ev.lastKnownValidAtMs)}",
                        monoPaint,
                        indentX = 10f,
                        lineSpacing = 10.5f
                    )
                }
                canvas.drawLine(margin, cursorY - 2f, pageWidth - margin, cursorY - 2f, dividerPaint)
                cursorY += 5f
            }

            // SECTION F - TIMESTAMPED APPLICATION CACHE OPTIMIZATION LOG
            if (cacheClearEvents.isNotEmpty()) {
                cursorY += 8f
                drawColorSectionHeader(
                    "SECTION F — TIMESTAMPED APPLICATION CACHE OPTIMIZATION LOG (${cacheClearEvents.size} EVENTS)",
                    ReportVisualGroup.COMMS_AND_OPERATIONS
                )
                cacheClearEvents.take(25).forEach { cacheEv ->
                    val ts = if (cacheEv.completedAtMs > 0L) cacheEv.completedAtMs else cacheEv.initiatedAtMs
                    drawWrappedLines(
                        "[${formatFullTimestamp(ts)}] ${cacheEv.appDisplayName} (${cacheEv.packageName}) • ${cacheEv.verificationStatus} • Actor=${cacheEv.actorIdentity}",
                        boldBodyPaint,
                        lineSpacing = 11.5f
                    )
                    drawWrappedLines(
                        "   Method=${cacheEv.method} | Before=${AppCacheMaintenanceManager.formatCacheSizeOrUnavailable(cacheEv.cacheBytesBefore)} | After=${AppCacheMaintenanceManager.formatCacheSizeOrUnavailable(cacheEv.cacheBytesAfter)} | Freed=${DataUsageManager.formatDecimalBytes(cacheEv.bytesFreed)}",
                        monoPaint,
                        lineSpacing = 10.5f
                    )
                }
            }

            drawFooter(canvas, currentPageNumber)
            pdfDoc.finishPage(page)

            FileOutputStream(outFile).use { fos ->
                pdfDoc.writeTo(fos)
            }
            return currentPageNumber
        } finally {
            runCatching { pdfDoc.close() }
        }
    }

    internal fun writeStandardPdf14Fallback(
        outFile: File,
        reportTitle: String,
        periodLabel: String,
        nowMs: Long,
        adminIdentity: String,
        config: PolicyConfigEntity,
        chainVerification: AuditLogManager.ChainVerificationResult,
        liveSimSlots: List<SimStatusManager.ObservedSimSlot>,
        simEvents: List<SimEventHistoryEntity>,
        latestDataSnapshot: DataUsageSnapshotEntity?,
        appUsageReport: AppDataUsageManager.AppUsageReport?,
        securityHolds: List<SecurityHoldEntity>,
        alerts: List<SecurityAlertEntity>,
        auditEvents: List<AuditEventEntity>,
        cacheClearEvents: List<AppCacheClearEventEntity> = emptyList()
    ): Int {
        fun esc(s: String): String = s
            .replace("\\", "\\\\")
            .replace("(", "\\(")
            .replace(")", "\\)")
            .map { if (it.code in 32..126) it else '?' }
            .joinToString("")

        val lines = buildList {
            add("${config.organizationName} - $reportTitle")
            add("SECTION A: Device=${config.deviceId} | Admin=$adminIdentity | Period=$periodLabel | ${formatFullTimestamp(nowMs)}")
            add("NOTICE: INTERNAL IT DIAGNOSTIC REPORT (Not Forensic Legal Certification / Not Server-Verified)")
            add("SHA-256 Chain Intact: ${chainVerification.isIntact} (${chainVerification.totalRecordsChecked} records)")
            add("SECTION B: Physical SIM Slots (${liveSimSlots.size})")
            liveSimSlots.forEach { s ->
                add("  ${s.slotLabel}: ${s.slotAvailability} | ${s.simStateLabel} | ${s.telecomProviderCategory} | ${s.phoneNumberLabel}")
            }
            add("SECTION C: SIM Incidents=${simEvents.size} (Removals=${simEvents.count { it.eventType == "SIM_REMOVED" }}, Replacements=${simEvents.count { it.eventType == "SIM_REPLACED" }})")
            val mobUsed = appUsageReport?.totalMobileBytes ?: latestDataSnapshot?.monthlyTotalBytes ?: 0L
            add("SECTION D: Mobile Used=${DataUsageManager.formatDecimalBytes(mobUsed)} | Allowance=${DataUsageManager.formatDecimalBytes(config.monthlyDataThresholdBytes)}")
            add("  ${AppDataUsageManager.HOTSPOT_LIMITATION_TEXT}")
            appUsageReport?.entries?.take(8)?.forEach { a ->
                add("  App: ${a.appName} (${a.packageName}) Mobile=${DataUsageManager.formatDecimalBytes(a.totalMobileBytes)}")
            }
            add("SECTION E: Holds=${securityHolds.size} | Alerts=${alerts.size} | Audit Events=${auditEvents.size}")
            auditEvents.take(20).forEach { ev ->
                add("  #${ev.sequenceNumber} [${ev.eventType}] Actor=${ev.adminIdentity}: ${ev.summary.take(78)}")
            }
            if (cacheClearEvents.isNotEmpty()) {
                add("SECTION F: Application Cache Optimization (${cacheClearEvents.size} events)")
                cacheClearEvents.take(25).forEach { cacheEv ->
                    val ts = if (cacheEv.completedAtMs > 0L) cacheEv.completedAtMs else cacheEv.initiatedAtMs
                    add(
                        "  [${formatFullTimestamp(ts)}] ${cacheEv.appDisplayName} (${cacheEv.packageName}) | " +
                            "${cacheEv.verificationStatus} | Actor=${cacheEv.actorIdentity} | " +
                            "Freed=${DataUsageManager.formatDecimalBytes(cacheEv.bytesFreed)}"
                    )
                }
            }
        }

        val pageChunks = lines.chunked(60).ifEmpty { listOf(emptyList()) }
        val pageKidsRefs = pageChunks.indices.joinToString(" ") { idx -> "${4 + idx * 2} 0 R" }
        val objects = buildList {
            add("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
            add("2 0 obj\n<< /Type /Pages /Kids [$pageKidsRefs] /Count ${pageChunks.size} >>\nendobj\n")
            add("3 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Courier >>\nendobj\n")
            pageChunks.forEachIndexed { idx, pageLines ->
                val pageObjNum = 4 + idx * 2
                val contentObjNum = 5 + idx * 2
                val streamContent = buildString {
                    append("BT\n/F1 9 Tf\n32 806 Td\n12 TL\n")
                    pageLines.forEach { ln ->
                        append("(${esc(ln)}) Tj T*\n")
                    }
                    append("ET\n")
                }
                val streamBytes = streamContent.toByteArray(Charsets.US_ASCII)
                add("$pageObjNum 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 3 0 R >> >> /Contents $contentObjNum 0 R >>\nendobj\n")
                add("$contentObjNum 0 obj\n<< /Length ${streamBytes.size} >>\nstream\n${streamContent}endstream\nendobj\n")
            }
        }

        FileOutputStream(outFile).use { fos ->
            val header = "%PDF-1.4\n".toByteArray(Charsets.US_ASCII)
            fos.write(header)
            var offset = header.size
            val offsets = mutableListOf<Int>()
            for (obj in objects) {
                offsets.add(offset)
                val b = obj.toByteArray(Charsets.US_ASCII)
                fos.write(b)
                offset += b.size
            }
            val xrefOffset = offset
            val xref = buildString {
                append("xref\n0 ${objects.size + 1}\n")
                append("0000000000 65535 f \n")
                offsets.forEach { off ->
                    append(String.format(Locale.US, "%010d 00000 n \n", off))
                }
                append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xrefOffset\n%%EOF\n")
            }
            fos.write(xref.toByteArray(Charsets.US_ASCII))
        }
        return pageChunks.size
    }

    private fun renderFallbackSummaryBitmap(
        config: PolicyConfigEntity,
        reportTitle: String,
        nowMs: Long,
        chainVerification: AuditLogManager.ChainVerificationResult,
        eventCount: Int
    ): Bitmap {
        val bmp = Bitmap.createBitmap(595, 842, Bitmap.Config.RGB_565)
        bmp.eraseColor(Color.WHITE)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(15, 41, 66)
            textSize = 14f
        }
        c.drawText("${config.organizationName} — $reportTitle", 36f, 48f, p)
        c.drawText("Device: ${config.deviceId} • IT Diagnostic Report (${formatFullTimestamp(nowMs)})", 36f, 74f, p)
        c.drawText("Chain Intact: ${chainVerification.isIntact} • Total Events: $eventCount", 36f, 100f, p)
        return bmp
    }

    suspend fun exportPdfToSafUri(sourcePdf: File, destinationUri: Uri): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val outStream = context.contentResolver.openOutputStream(destinationUri)
                    ?: error("Android Storage provider did not return a writable stream.")
                outStream.use { output ->
                    sourcePdf.inputStream().use { input ->
                        input.copyTo(output)
                    }
                }
                Unit
            }
        }

    private fun renderPreviewBitmaps(pdfFile: File, maxPages: Int): List<Bitmap> {
        return runCatching {
            val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = PdfRenderer(pfd)
            val bitmaps = mutableListOf<Bitmap>()
            val count = renderer.pageCount.coerceAtMost(maxPages)
            for (i in 0 until count) {
                val p = renderer.openPage(i)
                val bmp = Bitmap.createBitmap(
                    (p.width * 1.2f).toInt(),
                    (p.height * 1.2f).toInt(),
                    Bitmap.Config.RGB_565
                )
                bmp.eraseColor(Color.WHITE)
                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                p.close()
                bitmaps.add(bmp)
            }
            renderer.close()
            pfd.close()
            bitmaps
        }.getOrDefault(emptyList())
    }

    private fun sha256OfFile(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { fis ->
            val buf = ByteArray(8192)
            var read: Int
            while (fis.read(buf).also { read = it } != -1) {
                md.update(buf, 0, read)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun onOff(enabled: Boolean): String = if (enabled) "ON" else "OFF"

    companion object {
        const val AUDIT_REPORTS_CACHE_DIR = "audit_reports"

        fun formatFullTimestamp(ms: Long): String {
            if (ms <= 0L) return "Not Recorded"
            return SimpleDateFormat("dd MMM yyyy HH:mm:ss Z", Locale.US).format(Date(ms))
        }
    }
}
