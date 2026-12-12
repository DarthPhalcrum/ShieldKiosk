package com.example.reporting

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * WHAT THIS CLASS DOES:
 * Connects ShieldKiosk's generated PDF Audit Reports to Android's built-in **System Print Spooler**
 * (`PrintManager`), allowing authorized users to select any **Wi-Fi, Mopria, or IPP Network Printer**
 * on the company network, view print status, receive failure notifications, and record the print
 * action in the audit log.
 *
 * WHY WE NEED IT:
 * Different offices use different printer brands (HP, Brother, Canon, Epson, Zebra, etc.), and
 * `TPS1248` is a configurable **Device ID**, NOT a hardcoded printer model! Using Android's
 * standard `PrintManager` works out-of-the-box with all Mopria/IPP Wi-Fi network printers on
 * Android 7.0+ without bundling bloated vendor-specific printer drivers.
 *
 * WHICH COMPONENTS USE IT:
 * Invoked from `ReportPreviewScreen` via `KioskViewModel`.
 *
 * IMPORTANT LIMITATIONS:
 * Requires an Activity context (`Activity`) so Android can open the native Printer Selection sheet.
 * If no Wi-Fi network printer is reachable offline, the user can always save the PDF file locally.
 *
 * SENSITIVE INFORMATION:
 * Streams the authorized PDF file directly to the OS Print Spooler only when initiated by the user.
 */
class NetworkPrintController {

    fun printPdfToNetworkPrinter(
        activity: Activity,
        pdfFile: File,
        jobDisplayName: String,
        onPrintOutcome: (success: Boolean, statusMessage: String) -> Unit
    ) {
        if (!pdfFile.exists()) {
            onPrintOutcome(false, "Cannot print: PDF file was not found in report cache.")
            return
        }

        val printManager = activity.getSystemService(Context.PRINT_SERVICE) as? PrintManager
        if (printManager == null) {
            onPrintOutcome(false, "Android Print Service is unavailable on this device. Export as PDF instead.")
            return
        }

        val adapter = object : PrintDocumentAdapter() {
            override fun onLayout(
                oldAttributes: PrintAttributes?,
                newAttributes: PrintAttributes,
                cancellationSignal: CancellationSignal?,
                callback: LayoutResultCallback,
                extras: Bundle?
            ) {
                if (cancellationSignal?.isCanceled == true) {
                    callback.onLayoutCancelled()
                    return
                }
                val docInfo = PrintDocumentInfo.Builder(pdfFile.name)
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(PrintDocumentInfo.PAGE_COUNT_UNKNOWN)
                    .build()
                callback.onLayoutFinished(docInfo, true)
            }

            override fun onWrite(
                pages: Array<out PageRange>?,
                destination: ParcelFileDescriptor,
                cancellationSignal: CancellationSignal?,
                callback: WriteResultCallback
            ) {
                try {
                    FileInputStream(pdfFile).use { input ->
                        FileOutputStream(destination.fileDescriptor).use { output ->
                            val buffer = ByteArray(8192)
                            var bytesRead: Int
                            while (input.read(buffer).also { bytesRead = it } != -1) {
                                if (cancellationSignal?.isCanceled == true) {
                                    callback.onWriteCancelled()
                                    return
                                }
                                output.write(buffer, 0, bytesRead)
                            }
                        }
                    }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: Exception) {
                    callback.onWriteFailed(e.localizedMessage ?: "Failed writing PDF to network print spooler.")
                    onPrintOutcome(false, "Print write error: ${e.localizedMessage}")
                }
            }

            override fun onFinish() {
                super.onFinish()
                onPrintOutcome(
                    true,
                    "Print dialog completed for '$jobDisplayName'. Verify physical output at selected Wi-Fi/Network printer."
                )
            }
        }

        runCatching {
            val attributes = PrintAttributes.Builder()
                .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
                .build()
            printManager.print(jobDisplayName, adapter, attributes)
        }.onFailure { error ->
            onPrintOutcome(
                false,
                "Unable to open Wi-Fi/Network Printer spooler (${error.localizedMessage}). Export as PDF instead."
            )
        }
    }
}
