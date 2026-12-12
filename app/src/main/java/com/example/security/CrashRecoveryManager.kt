package com.example.security

import android.content.Context
import android.os.Build
import android.os.StrictMode

/**
 * WHAT THIS CLASS DOES (EXPLAINED FOR A BEGINNER):
 * Imagine a safety circuit breaker in your house: if a toaster shorts out 3 times in a row, the
 * breaker flips OFF so the wires don't overheat!
 *
 * Because ShieldKiosk launches automatically when the phone boots up and locks itself onto the
 * screen, what would happen if a bug ever made ShieldKiosk crash 3 times in 60 seconds? Without a
 * circuit breaker, the phone would get stuck in an endless "crash -> restart -> crash" loop!
 *
 * `CrashRecoveryManager` protects the phone in three ways:
 * 1. **Direct-Boot Safe Storage**: Saves crash timestamps in Android's special "Device-Protected
 *    Storage" (`createDeviceProtectedStorageContext`), which works even BEFORE a user enters a
 *    lock-screen PIN after restarting the phone.
 * 2. **Crash-Loop Circuit Breaker**: If 3 or more crashes happen within 60 seconds,
 *    `isCrashLoopDetected()` returns `true` so automatic boot/lock-task relaunch pauses safely
 *    and lets an IT Administrator inspect or update the device.
 * 3. **Crash Diagnostics & Optional StrictMode**: Records the crash time and top error line
 *    (without any passwords or private user data) so IT can see why a crash happened, and provides
 *    an optional `StrictMode` check to catch slow disk reads on the screen thread during testing.
 *
 * DEPENDENCIES:
 * Uses only standard Android SDK APIs (`Context`, `SharedPreferences`, `StrictMode`, `Thread`).
 *
 * LIMITATIONS:
 * Cannot catch native OS kernel panics or battery hardware cutoffs (no app runs when powered off).
 */
class CrashRecoveryManager(context: Context) {

    private val storageContext: Context = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        context.applicationContext.createDeviceProtectedStorageContext()
    } else {
        context.applicationContext
    }

    private val prefs = storageContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    data class CrashDiagnosticsSnapshot(
        val isCrashLoopPaused: Boolean,
        val recentCrashCountInWindow: Int,
        val lastCrashTimestampMs: Long,
        val lastCrashSummary: String,
        val isStrictModeDiagnosticsEnabled: Boolean
    )

    /**
     * Installs a safe uncaught-exception observer once per app launch.
     * It writes a tiny diagnostic note synchronously (`commit()`) and then hands control back to
     * Android's normal crash handler so we never freeze a dying process.
     */
    fun installSafeUncaughtExceptionHandler() {
        synchronized(LOCK) {
            if (handlerInstalled) return
            val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    recordUncaughtCrash(throwable)
                }
                previousHandler?.uncaughtException(thread, throwable)
            }
            handlerInstalled = true
        }
    }

    /**
     * Records a crash timestamp and a safe one-line summary (exception type + top class/line).
     */
    fun recordUncaughtCrash(throwable: Throwable, nowMs: Long = System.currentTimeMillis()) {
        val recent = readRecentTimestamps(nowMs) + nowMs
        val topFrame = throwable.stackTrace.firstOrNull()?.let {
            "${it.fileName ?: it.className}:${it.lineNumber}"
        } ?: "UnknownSource"
        val safeSummary = "${throwable.javaClass.simpleName} at $topFrame"

        prefs.edit()
            .putString(KEY_RECENT_CRASH_TIMESTAMPS, recent.takeLast(6).joinToString(","))
            .putLong(KEY_LAST_CRASH_AT_MS, nowMs)
            .putString(KEY_LAST_CRASH_SUMMARY, safeSummary.take(180))
            .commit()
    }

    /**
     * Returns `true` if 3 or more crashes occurred inside the last 60 seconds, telling
     * `SystemEventBroadcastReceiver` and `MainActivity` to pause aggressive auto-lock/relaunch.
     */
    fun isCrashLoopDetected(nowMs: Long = System.currentTimeMillis()): Boolean {
        return readRecentTimestamps(nowMs).size >= MAX_CRASHES_IN_WINDOW
    }

    /**
     * Reads a snapshot of crash health so IT Administrators can inspect stability inside the app.
     */
    fun getDiagnosticsSnapshot(nowMs: Long = System.currentTimeMillis()): CrashDiagnosticsSnapshot {
        val recent = readRecentTimestamps(nowMs)
        return CrashDiagnosticsSnapshot(
            isCrashLoopPaused = recent.size >= MAX_CRASHES_IN_WINDOW,
            recentCrashCountInWindow = recent.size,
            lastCrashTimestampMs = prefs.getLong(KEY_LAST_CRASH_AT_MS, 0L),
            lastCrashSummary = prefs.getString(KEY_LAST_CRASH_SUMMARY, "No crashes recorded")
                ?: "No crashes recorded",
            isStrictModeDiagnosticsEnabled = prefs.getBoolean(KEY_STRICT_MODE_ENABLED, false)
        )
    }

    /**
     * Allows an authenticated IT Administrator to reset the crash-loop circuit breaker after
     * inspecting diagnostics.
     */
    fun resetCrashLoopCircuitBreaker() {
        prefs.edit()
            .remove(KEY_RECENT_CRASH_TIMESTAMPS)
            .apply()
    }

    /**
     * Enables or disables Android `StrictMode` log warnings (never `penaltyDeath()`, which would
     * crash a production kiosk!) to detect accidental disk reads or unclosed resources.
     */
    fun setStrictModeDiagnostics(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_STRICT_MODE_ENABLED, enabled).apply()
        applyConfiguredStrictMode(enabled)
    }

    fun applySavedStrictModeIfEnabled() {
        if (prefs.getBoolean(KEY_STRICT_MODE_ENABLED, false)) {
            applyConfiguredStrictMode(true)
        }
    }

    private fun applyConfiguredStrictMode(enabled: Boolean) {
        runCatching {
            if (enabled) {
                StrictMode.setThreadPolicy(
                    StrictMode.ThreadPolicy.Builder()
                        .detectDiskReads()
                        .detectDiskWrites()
                        .detectNetwork()
                        .penaltyLog()
                        .build()
                )
                StrictMode.setVmPolicy(
                    StrictMode.VmPolicy.Builder()
                        .detectLeakedClosableObjects()
                        .detectLeakedSqlLiteObjects()
                        .penaltyLog()
                        .build()
                )
            } else {
                StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.LAX)
                StrictMode.setVmPolicy(StrictMode.VmPolicy.LAX)
            }
        }
    }

    private fun readRecentTimestamps(nowMs: Long): List<Long> {
        val raw = prefs.getString(KEY_RECENT_CRASH_TIMESTAMPS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split(",")
            .mapNotNull { it.trim().toLongOrNull() }
            .filter { ts -> ts in (nowMs - CRASH_WINDOW_MS)..(nowMs + 5_000L) }
    }

    companion object {
        private val LOCK = Any()

        @Volatile
        private var handlerInstalled = false

        const val CRASH_WINDOW_MS = 60_000L
        const val MAX_CRASHES_IN_WINDOW = 3

        private const val PREFS_NAME = "shield_kiosk_crash_guard_dp"
        private const val KEY_RECENT_CRASH_TIMESTAMPS = "recent_crash_timestamps_csv"
        private const val KEY_LAST_CRASH_AT_MS = "last_crash_at_ms"
        private const val KEY_LAST_CRASH_SUMMARY = "last_crash_summary"
        private const val KEY_STRICT_MODE_ENABLED = "strict_mode_enabled"
    }
}
