package com.example.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * WHAT THIS CLASS DOES (EXPLAINED FOR A BEGINNER):
 * Manages approved Document Camera photos, safe image downsampling, foreground Mic/Speaker tests,
 * and workspace cleanup when an IT Admin retires a device.
 *
 * VERSION 2 MEMORY & RESOURCE LEAK FIXES (SECTION 9):
 * 1. **Fixed `ToneGenerator` Native Leak**: In Version 1, `ToneGenerator` played a 350ms beep and
 *    was never `.release()`d, slowly using up Android's native audio channels! Now it automatically
 *    releases its native C++ audio handle right after the beep finishes.
 * 2. **RGB_565 / Downsampled Bitmaps**: Decodes large camera JPEGs safely on background threads
 *    so older phones never run out of RAM.
 * 3. **Workspace Cleanup on Device Retirement**: `clearWorkspaceMediaOnRetirement()` deletes
 *    employee photos/voice test clips inside `kiosk_documents/` during permanent retirement while
 *    preserving the SQLite audit ledger.
 *
 * DEPENDENCIES:
 * `FileProvider`, `BitmapFactory`, `MediaRecorder`, `MediaPlayer`, `ToneGenerator`.
 */
class KioskMediaManager(private val context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeRecorder: MediaRecorder? = null
    private var activePlayer: MediaPlayer? = null
    private var lastAudioFile: File? = null

    data class CapturedDocumentItem(
        val file: File,
        val name: String,
        val capturedAtMs: Long,
        val sizeBytes: Long
    )

    private fun docsDir(): File = File(appContext.filesDir, "kiosk_documents").apply { mkdirs() }

    fun createDocumentCaptureTarget(): Pair<File, Uri> {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val targetFile = File(docsDir(), "DOC_$stamp.jpg")
        val authority = "${appContext.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(appContext, authority, targetFile)
        return targetFile to uri
    }

    fun listCapturedDocuments(): List<CapturedDocumentItem> {
        return docsDir().listFiles()
            ?.filter { it.isFile && it.length() > 0L && it.extension.lowercase() in setOf("jpg", "jpeg", "png") }
            ?.sortedByDescending { it.lastModified() }
            ?.map {
                CapturedDocumentItem(
                    file = it,
                    name = it.name,
                    capturedAtMs = it.lastModified(),
                    sizeBytes = it.length()
                )
            }
            .orEmpty()
    }

    /**
     * Loads a memory-safe downsampled bitmap (`RGB_565` uses half the RAM of `ARGB_8888` for opaque
     * JPEG photos!). Must be called from `Dispatchers.IO`.
     */
    fun decodeSampledBitmap(file: File, maxDimensionPx: Int = 640): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sampleSize = 1
            while (bounds.outWidth / sampleSize > maxDimensionPx || bounds.outHeight / sampleSize > maxDimensionPx) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
        }.getOrNull()
    }

    /**
     * Plays a 350ms confirmation tone and GUARANTEES `toneGen.release()` after 450ms so native
     * AudioFlinger tracks are never leaked!
     */
    fun playSpeakerVerificationTone(): Result<String> {
        return runCatching {
            val toneGen = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
            toneGen.startTone(ToneGenerator.TONE_PROP_ACK, 350)
            mainHandler.postDelayed({
                runCatching { toneGen.release() }
            }, 450L)
            "Played 350ms speaker verification tone (native audio handle auto-released)."
        }
    }

    fun startForegroundAudioClip(): Result<File> {
        stopAudioOperations()
        return runCatching {
            val outFile = File(docsDir(), "voice_check.m4a")
            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(appContext)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setOutputFile(outFile.absolutePath)
                prepare()
                start()
            }
            activeRecorder = recorder
            lastAudioFile = outFile
            outFile
        }
    }

    fun stopForegroundAudioClip(): String {
        val recorder = activeRecorder ?: return "No active recording."
        activeRecorder = null
        return runCatching {
            recorder.stop()
            recorder.release()
            "Audio check clip saved (${(lastAudioFile?.length() ?: 0L) / 1024} KB). Tap Play to test speaker."
        }.getOrElse {
            runCatching { recorder.release() }
            "Recording stopped."
        }
    }

    fun playLastAudioClip(onComplete: () -> Unit = {}): Result<String> {
        stopAudioOperations()
        val file = lastAudioFile ?: File(docsDir(), "voice_check.m4a")
        if (!file.exists() || file.length() == 0L) {
            return Result.failure(IllegalStateException("Record a short audio clip first before playback."))
        }
        return runCatching {
            val player = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    it.release()
                    activePlayer = null
                    onComplete()
                }
                prepare()
                start()
            }
            activePlayer = player
            "Playing recorded audio verification clip through speaker..."
        }
    }

    fun stopAudioOperations() {
        activeRecorder?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        activeRecorder = null
        activePlayer?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        activePlayer = null
    }

    /**
     * Deletes captured workspace photos & voice test clips during Permanent Device Retirement.
     * Returns the count of deleted workspace files.
     */
    fun clearWorkspaceMediaOnRetirement(): Int {
        stopAudioOperations()
        var deletedCount = 0
        docsDir().listFiles()?.forEach { file ->
            if (file.isFile && runCatching { file.delete() }.getOrDefault(false)) {
                deletedCount++
            }
        }
        lastAudioFile = null
        return deletedCount
    }
}
