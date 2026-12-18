package com.example.telemetry

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import com.example.audit.AuditLogManager
import com.example.data.DeviceBaselineEntity
import com.example.data.KioskDao
import com.example.data.SecurityAlertEntity
import java.util.TimeZone
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Establishes and maintains an initial Device & Clock Baseline before security monitoring triggers
 * change alerts, preventing false `CLOCK_CHANGE_OBSERVED` or false SIM removal incidents across
 * first installation, normal Android restarts, empty dual-SIM slots, and automatic NITZ/NTP network
 * time synchronization.
 */
class DeviceBaselineAndClockManager(
    context: Context,
    private val dao: KioskDao,
    private val auditLogManager: AuditLogManager,
    private val simStatusManager: SimStatusManager,
    private val wallTimeProvider: () -> Long = { System.currentTimeMillis() },
    private val elapsedRealtimeProvider: () -> Long = { SystemClock.elapsedRealtime() },
    private val timezoneIdProvider: () -> String = { TimeZone.getDefault().id },
    private val autoTimeProvider: () -> Boolean = { queryAutoTimeEnabled(context) },
    private val autoTimeZoneProvider: () -> Boolean = { queryAutoTimeZoneEnabled(context) },
    private val bootCountProvider: () -> Int = { queryBootCount(context) }
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mutex = Mutex()

    data class ClockEvaluationResult(
        val classification: String,
        val eventCategory: String,
        val requiresItReview: Boolean,
        val alertCreated: Boolean,
        val deduplicated: Boolean = false,
        val wallDeltaMs: Long = 0L,
        val elapsedDeltaMs: Long = 0L,
        val driftMs: Long = 0L
    )

    data class StartupReconciliationResult(
        val baseline: DeviceBaselineEntity,
        val slots: List<SimStatusManager.ObservedSimSlot>,
        val clockResult: ClockEvaluationResult?
    )

    suspend fun getBaselineOnce(): DeviceBaselineEntity? = withContext(Dispatchers.IO) {
        dao.getDeviceBaselineOnce()
    }

    /**
     * Phase 1: Captures and persists the device's hardware, OS clock, timezone, and SIM slot
     * baseline when installed or first enrolled. Never generates tampering alerts during baseline creation.
     */
    suspend fun ensureBaselineEstablished(
        deviceId: String,
        simSlotsSnapshot: List<SimStatusManager.ObservedSimSlot>? = null
    ): DeviceBaselineEntity = withContext(Dispatchers.IO) {
        mutex.withLock {
            val existing = dao.getDeviceBaselineOnce()
            if (existing != null && existing.baselineStatus == DeviceBaselineEntity.STATUS_ESTABLISHED) {
                if (existing.deviceId != deviceId && deviceId.isNotBlank()) {
                    val updatedId = existing.copy(deviceId = deviceId)
                    dao.saveDeviceBaseline(updatedId)
                    return@withLock updatedId
                }
                return@withLock existing
            }

            val cleanDeviceId = deviceId.ifBlank { "TPS1248" }
            val nowWallMs = wallTimeProvider()
            val nowElapsedMs = elapsedRealtimeProvider()
            val nowTzId = timezoneIdProvider()
            val autoTimeOn = autoTimeProvider()
            val autoTzOn = autoTimeZoneProvider()
            val bootCount = bootCountProvider()

            // Stage 1: mark BASELINE_INITIALISING synchronously in Room
            val initialising = DeviceBaselineEntity(
                id = 1,
                baselineStatus = DeviceBaselineEntity.STATUS_INITIALISING,
                deviceId = cleanDeviceId,
                manufacturer = Build.MANUFACTURER.orEmpty(),
                model = Build.MODEL.orEmpty(),
                androidVersion = Build.VERSION.RELEASE.orEmpty(),
                sdkInt = Build.VERSION.SDK_INT,
                baselineCreatedAtMs = nowWallMs,
                baselineWallTimeMs = nowWallMs,
                baselineElapsedRealtimeMs = nowElapsedMs,
                baselineTimezoneId = nowTzId,
                baselineAutoTimeEnabled = autoTimeOn,
                baselineAutoTimeZoneEnabled = autoTzOn,
                lastBootCount = bootCount,
                lastBootAtMs = nowWallMs,
                lastReconciledAtMs = nowWallMs,
                lastReconciledElapsedMs = nowElapsedMs,
                lastReconciledTimezoneId = nowTzId,
                lastClockStatus = AuditLogManager.EventTypes.INITIAL_CLOCK_BASELINE
            )
            dao.saveDeviceBaseline(initialising)

            val slots = simSlotsSnapshot ?: simStatusManager.inspectRawHardwareSlotsSnapshot()
            val slotSummary = slots.joinToString(" | ") { slot ->
                "${slot.slotLabel}: ${slot.slotStateClassification} (${slot.telecomProviderCategory})"
            }.ifBlank { "SIM SLOT 1: EMPTY / NO SIM PRESENT" }

            // Stage 2: establish baseline
            val established = initialising.copy(
                baselineStatus = DeviceBaselineEntity.STATUS_ESTABLISHED,
                expectedSimSlotCount = slots.size.coerceAtLeast(1),
                simSlotsBaselineSummary = slotSummary
            )
            dao.saveDeviceBaseline(established)
            saveClockAnchors(
                wallMs = nowWallMs,
                elapsedMs = nowElapsedMs,
                tzId = nowTzId,
                bootCount = bootCount
            )

            auditLogManager.logEvent(
                deviceId = cleanDeviceId,
                eventType = AuditLogManager.EventTypes.DEVICE_BASELINE_ESTABLISHED,
                summary = "Initial device baseline established (${established.manufacturer} ${established.model}, Android ${established.androidVersion}). Slots=${established.expectedSimSlotCount} [$slotSummary], TZ=$nowTzId, AutoTime=$autoTimeOn, AutoTZ=$autoTzOn.",
                eventSource = "DEVICE_BASELINE_ENGINE",
                simSlot = "SYSTEM",
                relatedService = "DeviceBaselineManager",
                requiresItReview = false,
                isCriticalSecurityEvent = false,
                eventCategory = AuditLogManager.Categories.INFORMATIONAL,
                previousState = existing?.baselineStatus ?: DeviceBaselineEntity.STATUS_NOT_CREATED,
                currentState = DeviceBaselineEntity.STATUS_ESTABLISHED,
                lastKnownValidAtMs = nowWallMs,
                confidenceStatus = SimStatusManager.CONFIDENCE_CONFIRMED
            )

            auditLogManager.logEvent(
                deviceId = cleanDeviceId,
                eventType = AuditLogManager.EventTypes.INITIAL_CLOCK_BASELINE,
                summary = "Initial clock baseline recorded at ${PdfTimestampHelper.format(nowWallMs)} (TZ=$nowTzId, AUTO_TIME=$autoTimeOn, AUTO_TIME_ZONE=$autoTzOn).",
                eventSource = "DEVICE_BASELINE_ENGINE",
                simSlot = "SYSTEM",
                relatedService = "ClockMonitor",
                requiresItReview = false,
                isCriticalSecurityEvent = false,
                eventCategory = AuditLogManager.Categories.INFORMATIONAL,
                previousState = DeviceBaselineEntity.STATUS_NOT_CREATED,
                currentState = "TZ=$nowTzId,AUTO_TIME=$autoTimeOn",
                lastKnownValidAtMs = nowWallMs,
                confidenceStatus = SimStatusManager.CONFIDENCE_CONFIRMED
            )

            established
        }
    }

    /**
     * Called by SystemEventBroadcastReceiver when Android delivers BOOT_COMPLETED / LOCKED_BOOT_COMPLETED
     * so delayed NITZ/timezone broadcasts and ViewModel telemetry refreshes know a real restart occurred.
     */
    fun markSystemBootBroadcastReceived() {
        val nowElapsed = runCatching { elapsedRealtimeProvider() }.getOrDefault(0L).coerceAtLeast(0L)
        val bootCount = runCatching { bootCountProvider() }.getOrDefault(0)
        prefs.edit()
            .putBoolean(KEY_PENDING_BOOT_SIGNAL, true)
            .putLong(KEY_BOOT_GRACE_UNTIL_ELAPSED_MS, nowElapsed + BOOT_SETTLING_GRACE_MS)
            .putInt(KEY_BOOT_GRACE_BOOT_COUNT, bootCount)
            .apply()
        simStatusManager.markBootSessionStarted()
    }

    private fun absorbDirectBootClockSignalIfPending() {
        val dpSignalElapsed = consumeDirectBootClockSignal(appContext) ?: return
        val nowElapsed = runCatching { elapsedRealtimeProvider() }.getOrDefault(dpSignalElapsed).coerceAtLeast(0L)
        val bootCount = runCatching { bootCountProvider() }.getOrDefault(0)
        val existingUntil = prefs.getLong(KEY_BOOT_GRACE_UNTIL_ELAPSED_MS, 0L)
        val targetUntil = maxOf(existingUntil, maxOf(dpSignalElapsed, nowElapsed) + BOOT_SETTLING_GRACE_MS)
        prefs.edit()
            .putBoolean(KEY_PENDING_BOOT_SIGNAL, true)
            .putLong(KEY_BOOT_GRACE_UNTIL_ELAPSED_MS, targetUntil)
            .putInt(KEY_BOOT_GRACE_BOOT_COUNT, bootCount)
            .apply()
    }

    /**
     * Phase 4: Controlled startup / boot reconciliation sequence:
     * 1. Ensure baseline exists before evaluating changes.
     * 2. Perform bounded telephony readiness retry if slots read UNKNOWN/NOT_READY/settling.
     * 3. Reconcile clock/timezone accurately (ignoring normal boot RTC initialization / NITZ / timezone settling).
     * 4. Run SIM reconciliation and update DeviceBaseline reconciliation timestamps.
     */
    suspend fun performControlledStartupReconciliation(
        deviceId: String,
        isBootEvent: Boolean
    ): StartupReconciliationResult = withContext(Dispatchers.IO) {
        val cleanDeviceId = deviceId.ifBlank { "TPS1248" }
        absorbDirectBootClockSignalIfPending()
        val preExisting = dao.getDeviceBaselineOnce()
        val nowElapsedPre = elapsedRealtimeProvider()
        val nowBootPre = bootCountProvider()
        val prevElapsedPre = prefs.getLong(KEY_LAST_ELAPSED_MS, preExisting?.lastReconciledElapsedMs ?: nowElapsedPre)
        val prevBootPre = prefs.getInt(KEY_LAST_BOOT_COUNT, preExisting?.lastBootCount ?: nowBootPre)
        val effectiveBootEvent = isBootEvent ||
            prefs.getBoolean(KEY_PENDING_BOOT_SIGNAL, false) ||
            simStatusManager.hasPendingBootAfterShutdown() ||
            (nowBootPre > prevBootPre && prevBootPre > 0) ||
            (nowElapsedPre + 2_000L < prevElapsedPre)

        if (effectiveBootEvent) {
            prefs.edit()
                .putBoolean(KEY_PENDING_BOOT_SIGNAL, false)
                .putLong(KEY_BOOT_GRACE_UNTIL_ELAPSED_MS, nowElapsedPre.coerceAtLeast(0L) + BOOT_SETTLING_GRACE_MS)
                .putInt(KEY_BOOT_GRACE_BOOT_COUNT, nowBootPre)
                .apply()
            if (!simStatusManager.isWithinBootSettlingGrace()) {
                simStatusManager.markBootSessionStarted()
            }
        }

        if (preExisting == null || preExisting.baselineStatus != DeviceBaselineEntity.STATUS_ESTABLISHED) {
            // Mark initializing while waiting briefly for telephony if needed
            val initialSlots = readSlotsWithBoundedReadinessWait(effectiveBootEvent)
            val baseline = ensureBaselineEstablished(cleanDeviceId, initialSlots)
            val reconciledSlots = simStatusManager.inspectSimAndDetectChanges(
                deviceId = cleanDeviceId,
                detectionMethod = if (effectiveBootEvent) {
                    SimStatusManager.METHOD_BOOT_RECONCILIATION
                } else {
                    SimStatusManager.METHOD_PERIODIC_RECONCILIATION
                }
            )
            return@withContext StartupReconciliationResult(
                baseline = baseline,
                slots = reconciledSlots,
                clockResult = ClockEvaluationResult(
                    classification = AuditLogManager.EventTypes.INITIAL_CLOCK_BASELINE,
                    eventCategory = AuditLogManager.Categories.INFORMATIONAL,
                    requiresItReview = false,
                    alertCreated = false
                )
            )
        }

        val clockResult = evaluateClockOnStartupLocked(cleanDeviceId, effectiveBootEvent)
        autoResolveLegacyClockObservedAlertIfPresent(cleanDeviceId)

        val settledSlots = readSlotsWithBoundedReadinessWait(effectiveBootEvent)
        val detectionMethod = if (effectiveBootEvent || clockResult.classification == AuditLogManager.EventTypes.NORMAL_REBOOT_CLOCK_RECONCILIATION) {
            SimStatusManager.METHOD_BOOT_RECONCILIATION
        } else {
            SimStatusManager.METHOD_PERIODIC_RECONCILIATION
        }
        val reconciledSlots = simStatusManager.inspectSimAndDetectChanges(
            deviceId = cleanDeviceId,
            detectionMethod = detectionMethod
        )

        val nowWall = wallTimeProvider()
        val nowElapsed = elapsedRealtimeProvider()
        val nowTz = timezoneIdProvider()
        val nowBoot = bootCountProvider()
        val slotSummary = (if (reconciledSlots.isNotEmpty()) reconciledSlots else settledSlots)
            .joinToString(" | ") { slot ->
                "${slot.slotLabel}: ${slot.slotStateClassification} (${slot.telecomProviderCategory})"
            }.ifBlank { preExisting.simSlotsBaselineSummary }

        mutex.withLock {
            val latest = dao.getDeviceBaselineOnce() ?: preExisting
            val updated = latest.copy(
                baselineStatus = DeviceBaselineEntity.STATUS_ESTABLISHED,
                expectedSimSlotCount = reconciledSlots.size.coerceAtLeast(latest.expectedSimSlotCount),
                simSlotsBaselineSummary = slotSummary,
                lastBootCount = if (nowBoot > 0) nowBoot else latest.lastBootCount,
                lastBootAtMs = if (effectiveBootEvent) nowWall else latest.lastBootAtMs,
                lastReconciledAtMs = nowWall,
                lastReconciledElapsedMs = nowElapsed,
                lastReconciledTimezoneId = nowTz,
                baselineAutoTimeEnabled = autoTimeProvider(),
                baselineAutoTimeZoneEnabled = autoTimeZoneProvider(),
                lastClockStatus = clockResult.classification
            )
            dao.saveDeviceBaseline(updated)
            saveClockAnchors(nowWall, nowElapsed, nowTz, nowBoot)
            StartupReconciliationResult(
                baseline = updated,
                slots = reconciledSlots,
                clockResult = clockResult
            )
        }
    }

    /**
     * Phase 2: Classifies Android `TIME_SET`, `DATE_CHANGED`, and `TIMEZONE_CHANGED` broadcasts
     * cleanly using baseline evidence, `AUTO_TIME`, `AUTO_TIME_ZONE`, and monotonic elapsed time.
     *
     * Guarantees:
     * - Never produces false `CLOCK_CHANGE_OBSERVED` during boot or automatic NTP/NITZ sync.
     * - Never auto-converts `CLOCK_CHANGE_SOURCE_UNKNOWN` into a confirmed tampering event or
     *   triggers a Security Hold on uncertain/automatic clock adjustments.
     */
    suspend fun evaluateClockOrTimezoneEvent(
        deviceId: String,
        action: String
    ): ClockEvaluationResult = withContext(Dispatchers.IO) {
        val cleanDeviceId = deviceId.ifBlank { "TPS1248" }
        val existing = dao.getDeviceBaselineOnce()
        if (existing == null || existing.baselineStatus != DeviceBaselineEntity.STATUS_ESTABLISHED) {
            ensureBaselineEstablished(cleanDeviceId)
            return@withContext ClockEvaluationResult(
                classification = AuditLogManager.EventTypes.INITIAL_CLOCK_BASELINE,
                eventCategory = AuditLogManager.Categories.INFORMATIONAL,
                requiresItReview = false,
                alertCreated = false
            )
        }

        mutex.withLock {
            absorbDirectBootClockSignalIfPending()
            val nowWallMs = wallTimeProvider()
            val nowElapsedMs = elapsedRealtimeProvider()
            val nowTzId = timezoneIdProvider()
            val autoTimeOn = autoTimeProvider()
            val autoTzOn = autoTimeZoneProvider()
            val bootCount = bootCountProvider()

            val prevWallMs = prefs.getLong(KEY_LAST_WALL_MS, existing.lastReconciledAtMs.takeIf { it > 0L } ?: existing.baselineWallTimeMs)
            val prevElapsedMs = prefs.getLong(KEY_LAST_ELAPSED_MS, existing.lastReconciledElapsedMs)
            val prevTzId = prefs.getString(KEY_LAST_TZ_ID, existing.lastReconciledTimezoneId) ?: existing.baselineTimezoneId
            val prevBootCount = prefs.getInt(KEY_LAST_BOOT_COUNT, existing.lastBootCount)

            // Idempotent broadcast deduplication (Android often fires DATE_CHANGED + TIME_SET together)
            val lastAction = prefs.getString(KEY_LAST_BROADCAST_ACTION, "")
            val lastActionElapsed = prefs.getLong(KEY_LAST_BROADCAST_ELAPSED_MS, -100_000L)
            val lastActionWall = prefs.getLong(KEY_LAST_BROADCAST_WALL_MS, 0L)
            if (lastActionElapsed >= 0L &&
                abs(nowElapsedMs - lastActionElapsed) < 8_000L &&
                abs(nowWallMs - lastActionWall) < 2_000L &&
                (lastAction == action || action == Intent.ACTION_DATE_CHANGED)
            ) {
                return@withLock ClockEvaluationResult(
                    classification = existing.lastClockStatus,
                    eventCategory = AuditLogManager.Categories.INFORMATIONAL,
                    requiresItReview = false,
                    alertCreated = false,
                    deduplicated = true
                )
            }

            prefs.edit()
                .putString(KEY_LAST_BROADCAST_ACTION, action)
                .putLong(KEY_LAST_BROADCAST_ELAPSED_MS, nowElapsedMs)
                .putLong(KEY_LAST_BROADCAST_WALL_MS, nowWallMs)
                .apply()

            val wallDelta = nowWallMs - prevWallMs
            val elapsedDelta = if (nowElapsedMs >= prevElapsedMs) nowElapsedMs - prevElapsedMs else 0L
            val driftMs = abs(wallDelta - elapsedDelta)
            val bootGraceUntil = prefs.getLong(KEY_BOOT_GRACE_UNTIL_ELAPSED_MS, 0L)
            val bootGraceBootCount = prefs.getInt(KEY_BOOT_GRACE_BOOT_COUNT, 0)
            val pendingBootSignal = prefs.getBoolean(KEY_PENDING_BOOT_SIGNAL, false)
            val graceSessionMatches = bootGraceBootCount <= 0 || bootCount <= 0 || bootGraceBootCount == bootCount
            val inPostBootGrace = bootGraceUntil > 0L &&
                graceSessionMatches &&
                nowElapsedMs <= bootGraceUntil
            val rebootOccurred = pendingBootSignal ||
                simStatusManager.hasPendingBootAfterShutdown() ||
                (bootCount > prevBootCount && prevBootCount > 0) ||
                (nowElapsedMs + 2_000L < prevElapsedMs) ||
                nowElapsedMs < 120_000L
            val isRebootOrSettling = rebootOccurred || inPostBootGrace

            // Anchor post-boot settling grace whenever a reboot is detected so subsequent
            // boot-window broadcasts (e.g., TIME_SET followed by delayed NITZ TIMEZONE_CHANGED)
            // remain protected even after prevElapsedMs / prevBootCount are updated!
            if (rebootOccurred) {
                val anchoredGraceUntil = if (graceSessionMatches) {
                    maxOf(bootGraceUntil, nowElapsedMs.coerceAtLeast(0L) + BOOT_SETTLING_GRACE_MS)
                } else {
                    nowElapsedMs.coerceAtLeast(0L) + BOOT_SETTLING_GRACE_MS
                }
                prefs.edit()
                    .putBoolean(KEY_PENDING_BOOT_SIGNAL, false)
                    .putLong(KEY_BOOT_GRACE_UNTIL_ELAPSED_MS, anchoredGraceUntil)
                    .putInt(KEY_BOOT_GRACE_BOOT_COUNT, bootCount)
                    .apply()
            }

            val equivalentTimezone = areTimezonesEquivalent(prevTzId, nowTzId, nowWallMs)
            val settledBackToBaseline = isRebootOrSettling &&
                isUtcOrGmtTimezone(prevTzId) &&
                existing.baselineTimezoneId.isNotBlank() &&
                areTimezonesEquivalent(nowTzId, existing.baselineTimezoneId, nowWallMs)

            val result: ClockEvaluationResult = when {
                action == Intent.ACTION_TIMEZONE_CHANGED -> {
                    when {
                        (isRebootOrSettling || settledBackToBaseline) && !autoTzOn && !equivalentTimezone -> {
                            auditLogManager.logEvent(
                                deviceId = cleanDeviceId,
                                eventType = AuditLogManager.EventTypes.NORMAL_REBOOT_CLOCK_RECONCILIATION,
                                summary = "Post-reboot timezone initialization settled ($prevTzId -> $nowTzId, AUTO_TIME_ZONE=$autoTzOn). No tampering indicated.",
                                eventSource = "SystemClockObserver",
                                simSlot = "SYSTEM",
                                relatedService = "ClockMonitor",
                                requiresItReview = false,
                                isCriticalSecurityEvent = false,
                                eventCategory = AuditLogManager.Categories.INFORMATIONAL,
                                previousState = prevTzId,
                                currentState = nowTzId,
                                lastKnownValidAtMs = prevWallMs,
                                confidenceStatus = SimStatusManager.CONFIDENCE_CONFIRMED
                            )
                            ClockEvaluationResult(
                                classification = AuditLogManager.EventTypes.NORMAL_REBOOT_CLOCK_RECONCILIATION,
                                eventCategory = AuditLogManager.Categories.INFORMATIONAL,
                                requiresItReview = false,
                                alertCreated = false,
                                wallDeltaMs = wallDelta,
                                elapsedDeltaMs = elapsedDelta,
                                driftMs = driftMs
                            )
                        }

                        autoTzOn || equivalentTimezone || isRebootOrSettling || settledBackToBaseline -> {
                            auditLogManager.logEvent(
                                deviceId = cleanDeviceId,
                                eventType = AuditLogManager.EventTypes.AUTOMATIC_TIMEZONE_ADJUSTMENT,
                                summary = "Automatic or equivalent-offset timezone update ($prevTzId -> $nowTzId, AUTO_TIME_ZONE=$autoTzOn, equivalentOffset=$equivalentTimezone).",
                                eventSource = "SystemClockObserver",
                                simSlot = "SYSTEM",
                                relatedService = "ClockMonitor",
                                requiresItReview = false,
                                isCriticalSecurityEvent = false,
                                eventCategory = AuditLogManager.Categories.INFORMATIONAL,
                                previousState = prevTzId,
                                currentState = nowTzId,
                                lastKnownValidAtMs = prevWallMs,
                                confidenceStatus = SimStatusManager.CONFIDENCE_CONFIRMED
                            )
                            ClockEvaluationResult(
                                classification = AuditLogManager.EventTypes.AUTOMATIC_TIMEZONE_ADJUSTMENT,
                                eventCategory = AuditLogManager.Categories.INFORMATIONAL,
                                requiresItReview = false,
                                alertCreated = false,
                                wallDeltaMs = wallDelta,
                                elapsedDeltaMs = elapsedDelta,
                                driftMs = driftMs
                            )
                        }

                        else -> {
                            auditLogManager.logEvent(
                                deviceId = cleanDeviceId,
                                eventType = AuditLogManager.EventTypes.CLOCK_CHANGE_SOURCE_UNKNOWN,
                                summary = "Manual timezone change detected while AUTO_TIME_ZONE is OFF ($prevTzId -> $nowTzId). Recorded for IT review without triggering a hold.",
                                eventSource = "SystemClockObserver",
                                simSlot = "SYSTEM",
                                relatedService = "ClockMonitor",
                                requiresItReview = true,
                                isCriticalSecurityEvent = false,
                                eventCategory = AuditLogManager.Categories.SECURITY_REVIEW,
                                previousState = prevTzId,
                                currentState = nowTzId,
                                lastKnownValidAtMs = prevWallMs,
                                confidenceStatus = SimStatusManager.CONFIDENCE_INFERRED
                            )
                            ClockEvaluationResult(
                                classification = AuditLogManager.EventTypes.CLOCK_CHANGE_SOURCE_UNKNOWN,
                                eventCategory = AuditLogManager.Categories.SECURITY_REVIEW,
                                requiresItReview = true,
                                alertCreated = false,
                                wallDeltaMs = wallDelta,
                                elapsedDeltaMs = elapsedDelta,
                                driftMs = driftMs
                            )
                        }
                    }
                }

                // Normal boot clock settling / RTC sync (including boot-time NITZ/RTC sync after restart)
                isRebootOrSettling -> {
                    auditLogManager.logEvent(
                        deviceId = cleanDeviceId,
                        eventType = AuditLogManager.EventTypes.NORMAL_REBOOT_CLOCK_RECONCILIATION,
                        summary = "Normal device reboot clock initialization & reconciliation ($action). Wall=${PdfTimestampHelper.format(nowWallMs)}, TZ=$nowTzId, AutoTime=$autoTimeOn.",
                        eventSource = "SystemClockObserver",
                        simSlot = "SYSTEM",
                        relatedService = "ClockMonitor",
                        requiresItReview = false,
                        isCriticalSecurityEvent = false,
                        eventCategory = AuditLogManager.Categories.INFORMATIONAL,
                        previousState = PdfTimestampHelper.format(prevWallMs),
                        currentState = PdfTimestampHelper.format(nowWallMs),
                        lastKnownValidAtMs = prevWallMs,
                        confidenceStatus = SimStatusManager.CONFIDENCE_CONFIRMED
                    )
                    ClockEvaluationResult(
                        classification = AuditLogManager.EventTypes.NORMAL_REBOOT_CLOCK_RECONCILIATION,
                        eventCategory = AuditLogManager.Categories.INFORMATIONAL,
                        requiresItReview = false,
                        alertCreated = false,
                        wallDeltaMs = wallDelta,
                        elapsedDeltaMs = elapsedDelta,
                        driftMs = driftMs
                    )
                }

                // Automatic NITZ / NTP sync or normal midnight DATE_CHANGED rollover
                autoTimeOn || (action == Intent.ACTION_DATE_CHANGED && driftMs < 120_000L) -> {
                    auditLogManager.logEvent(
                        deviceId = cleanDeviceId,
                        eventType = AuditLogManager.EventTypes.AUTOMATIC_TIME_SYNCHRONISATION,
                        summary = "Automatic system time synchronization ($action, drift=${driftMs / 1000L}s, AUTO_TIME=$autoTimeOn, TZ=$nowTzId).",
                        eventSource = "SystemClockObserver",
                        simSlot = "SYSTEM",
                        relatedService = "ClockMonitor",
                        requiresItReview = false,
                        isCriticalSecurityEvent = false,
                        eventCategory = AuditLogManager.Categories.INFORMATIONAL,
                        previousState = PdfTimestampHelper.format(prevWallMs),
                        currentState = PdfTimestampHelper.format(nowWallMs),
                        lastKnownValidAtMs = prevWallMs,
                        confidenceStatus = SimStatusManager.CONFIDENCE_CONFIRMED
                    )
                    ClockEvaluationResult(
                        classification = AuditLogManager.EventTypes.AUTOMATIC_TIME_SYNCHRONISATION,
                        eventCategory = AuditLogManager.Categories.INFORMATIONAL,
                        requiresItReview = false,
                        alertCreated = false,
                        wallDeltaMs = wallDelta,
                        elapsedDeltaMs = elapsedDelta,
                        driftMs = driftMs
                    )
                }

                // Manual clock shift suspected: AUTO_TIME is OFF and live clock jumped >= 2 minutes or backwards!
                !autoTimeOn && !isRebootOrSettling && (driftMs >= SIGNIFICANT_MANUAL_DRIFT_MS || wallDelta < -5_000L) -> {
                    val seq = auditLogManager.logEvent(
                        deviceId = cleanDeviceId,
                        eventType = AuditLogManager.EventTypes.MANUAL_TIME_CHANGE_CONFIRMED,
                        summary = "System time changed with AUTO_TIME=OFF ($action): wallDelta=${wallDelta / 1000L}s, monotonicDelta=${elapsedDelta / 1000L}s, drift=${driftMs / 1000L}s.",
                        eventSource = "SystemClockObserver",
                        simSlot = "SYSTEM",
                        relatedService = "ClockMonitor",
                        requiresItReview = true,
                        isCriticalSecurityEvent = true,
                        eventCategory = AuditLogManager.Categories.SECURITY_REVIEW,
                        previousState = "${PdfTimestampHelper.format(prevWallMs)} (AUTO_TIME=OFF)",
                        currentState = PdfTimestampHelper.format(nowWallMs),
                        lastKnownValidAtMs = prevWallMs,
                        confidenceStatus = SimStatusManager.CONFIDENCE_INFERRED
                    )
                    val existingAlert = dao.getActiveAlertByType(AuditLogManager.EventTypes.MANUAL_TIME_CHANGE_CONFIRMED)
                    if (existingAlert == null) {
                        dao.insertSecurityAlert(
                            SecurityAlertEntity(
                                alertUuid = UUID.randomUUID().toString(),
                                deviceId = cleanDeviceId,
                                alertType = AuditLogManager.EventTypes.MANUAL_TIME_CHANGE_CONFIRMED,
                                severity = "WARNING",
                                title = "Manual Clock Adjustment Requires Review",
                                details = "Device clock shifted by ${driftMs / 1000L}s while Automatic Time was disabled (last valid: ${PdfTimestampHelper.format(prevWallMs)}).",
                                createdAtMs = nowWallMs,
                                sourceAuditSequence = seq
                            )
                        )
                    }
                    ClockEvaluationResult(
                        classification = AuditLogManager.EventTypes.MANUAL_TIME_CHANGE_CONFIRMED,
                        eventCategory = AuditLogManager.Categories.SECURITY_REVIEW,
                        requiresItReview = true,
                        alertCreated = existingAlert == null,
                        wallDeltaMs = wallDelta,
                        elapsedDeltaMs = elapsedDelta,
                        driftMs = driftMs
                    )
                }

                else -> {
                    auditLogManager.logEvent(
                        deviceId = cleanDeviceId,
                        eventType = AuditLogManager.EventTypes.CLOCK_CHANGE_SOURCE_UNKNOWN,
                        summary = "Clock adjustment observed with undetermined origin ($action, drift=${driftMs / 1000L}s, AutoTime=$autoTimeOn). Marked for IT review; no Security Hold triggered.",
                        eventSource = "SystemClockObserver",
                        simSlot = "SYSTEM",
                        relatedService = "ClockMonitor",
                        requiresItReview = true,
                        isCriticalSecurityEvent = false,
                        eventCategory = AuditLogManager.Categories.SECURITY_REVIEW,
                        previousState = PdfTimestampHelper.format(prevWallMs),
                        currentState = PdfTimestampHelper.format(nowWallMs),
                        lastKnownValidAtMs = prevWallMs,
                        confidenceStatus = SimStatusManager.CONFIDENCE_INFERRED
                    )
                    ClockEvaluationResult(
                        classification = AuditLogManager.EventTypes.CLOCK_CHANGE_SOURCE_UNKNOWN,
                        eventCategory = AuditLogManager.Categories.SECURITY_REVIEW,
                        requiresItReview = true,
                        alertCreated = false,
                        wallDeltaMs = wallDelta,
                        elapsedDeltaMs = elapsedDelta,
                        driftMs = driftMs
                    )
                }
            }

            val latestBaseline = dao.getDeviceBaselineOnce() ?: existing
            dao.saveDeviceBaseline(
                latestBaseline.copy(
                    lastReconciledAtMs = nowWallMs,
                    lastReconciledElapsedMs = nowElapsedMs,
                    lastReconciledTimezoneId = nowTzId,
                    baselineAutoTimeEnabled = autoTimeOn,
                    baselineAutoTimeZoneEnabled = autoTzOn,
                    lastBootCount = if (bootCount > 0) bootCount else latestBaseline.lastBootCount,
                    lastClockStatus = result.classification
                )
            )
            saveClockAnchors(nowWallMs, nowElapsedMs, nowTzId, bootCount)
            result
        }
    }

    suspend fun recordDeviceShutdownTimestamp(deviceId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val nowWallMs = wallTimeProvider()
            val nowElapsedMs = elapsedRealtimeProvider()
            val existing = dao.getDeviceBaselineOnce()
            if (existing != null) {
                dao.saveDeviceBaseline(
                    existing.copy(
                        deviceId = deviceId.ifBlank { existing.deviceId },
                        lastShutdownAtMs = nowWallMs,
                        lastReconciledAtMs = nowWallMs,
                        lastReconciledElapsedMs = nowElapsedMs
                    )
                )
            }
            saveClockAnchors(
                wallMs = nowWallMs,
                elapsedMs = nowElapsedMs,
                tzId = timezoneIdProvider(),
                bootCount = bootCountProvider()
            )
        }
    }

    private suspend fun evaluateClockOnStartupLocked(
        deviceId: String,
        isBootEvent: Boolean
    ): ClockEvaluationResult = mutex.withLock {
        val nowWallMs = wallTimeProvider()
        val nowElapsedMs = elapsedRealtimeProvider()
        val nowTzId = timezoneIdProvider()
        val autoTimeOn = autoTimeProvider()
        val bootCount = bootCountProvider()

        val existing = dao.getDeviceBaselineOnce()
        val prevElapsed = prefs.getLong(KEY_LAST_ELAPSED_MS, existing?.lastReconciledElapsedMs ?: nowElapsedMs)
        val prevBoot = prefs.getInt(KEY_LAST_BOOT_COUNT, existing?.lastBootCount ?: bootCount)
        val lastReconciledBoot = prefs.getInt(KEY_LAST_BOOT_RECONCILED_COUNT, -1)

        val rebootDetected = isBootEvent ||
            (bootCount > prevBoot && prevBoot > 0) ||
            (nowElapsedMs + 2_000L < prevElapsed)

        if (!rebootDetected) {
            return@withLock ClockEvaluationResult(
                classification = existing?.lastClockStatus ?: AuditLogManager.EventTypes.INITIAL_CLOCK_BASELINE,
                eventCategory = AuditLogManager.Categories.INFORMATIONAL,
                requiresItReview = false,
                alertCreated = false
            )
        }

        // Log once per boot count (or once within an elapsed-time session if bootCount == 0 in Robolectric)
        val alreadyReconciledThisBoot = if (bootCount > 0) {
            lastReconciledBoot == bootCount
        } else {
            val lastRecElapsed = prefs.getLong(KEY_LAST_BOOT_RECONCILED_ELAPSED_MS, -100_000L)
            lastRecElapsed >= 0L && nowElapsedMs >= lastRecElapsed && (nowElapsedMs - lastRecElapsed) < 60_000L
        }

        if (!alreadyReconciledThisBoot) {
            auditLogManager.logEvent(
                deviceId = deviceId,
                eventType = AuditLogManager.EventTypes.NORMAL_REBOOT_CLOCK_RECONCILIATION,
                summary = "Startup clock & timezone reconciliation completed (TZ=$nowTzId, AUTO_TIME=$autoTimeOn, BootCount=$bootCount). No tampering indicated.",
                eventSource = "StartupReconciliation",
                simSlot = "SYSTEM",
                relatedService = "ClockMonitor",
                requiresItReview = false,
                isCriticalSecurityEvent = false,
                eventCategory = AuditLogManager.Categories.INFORMATIONAL,
                previousState = existing?.lastReconciledTimezoneId.orEmpty(),
                currentState = nowTzId,
                lastKnownValidAtMs = existing?.lastReconciledAtMs ?: nowWallMs,
                confidenceStatus = SimStatusManager.CONFIDENCE_CONFIRMED
            )
            prefs.edit()
                .putInt(KEY_LAST_BOOT_RECONCILED_COUNT, bootCount)
                .putLong(KEY_LAST_BOOT_RECONCILED_ELAPSED_MS, nowElapsedMs)
                .apply()
        }

        ClockEvaluationResult(
            classification = AuditLogManager.EventTypes.NORMAL_REBOOT_CLOCK_RECONCILIATION,
            eventCategory = AuditLogManager.Categories.INFORMATIONAL,
            requiresItReview = false,
            alertCreated = false
        )
    }

    private suspend fun autoResolveLegacyClockObservedAlertIfPresent(deviceId: String) {
        val legacyAlert = dao.getActiveAlertByType("CLOCK_CHANGE_OBSERVED") ?: return
        val seq = auditLogManager.logEvent(
            deviceId = deviceId,
            eventType = AuditLogManager.EventTypes.NORMAL_REBOOT_CLOCK_RECONCILIATION,
            summary = "Auto-resolved legacy CLOCK_CHANGE_OBSERVED alert under baseline-aware clock reconciliation.",
            eventSource = "StartupReconciliation",
            simSlot = "SYSTEM",
            relatedService = "ClockMonitor",
            requiresItReview = false,
            isCriticalSecurityEvent = false,
            eventCategory = AuditLogManager.Categories.INFORMATIONAL
        )
        dao.markAlertResolvedWithAuditLink(
            alertId = legacyAlert.id,
            resolvedAtMs = wallTimeProvider(),
            notes = "Superseded by baseline-aware reboot clock reconciliation.",
            resolutionAuditSeq = seq
        )
    }

    private suspend fun readSlotsWithBoundedReadinessWait(
        isBootOrStartup: Boolean
    ): List<SimStatusManager.ObservedSimSlot> {
        var slots = simStatusManager.inspectRawHardwareSlotsSnapshot()
        if (simStatusManager.liveSlotObserver != null) {
            return slots
        }
        // On real hardware (dual-SIM or older MediaTek/Unisoc chipsets), wait up to 15s on boot
        // (or 3.6s outside boot) if ANY slot is still UNKNOWN/NOT_READY OR if a previously present
        // SIM has not yet completed modem initialization.
        val maxAttempts = if (isBootOrStartup) 20 else 6
        val stepDelayMs = if (isBootOrStartup) 750L else 600L
        var attempts = 0
        while (attempts < maxAttempts && slots.isNotEmpty()) {
            val modemStillInitializing = slots.any {
                it.slotStateClassification == SimStatusManager.SLOT_STATE_UNKNOWN ||
                    it.slotStateClassification == SimStatusManager.SLOT_STATE_NOT_READY
            }
            val previouslyPresentMissingOnBoot = if (isBootOrStartup) {
                slots.any { slot ->
                    !slot.isSimPresent &&
                        (dao.getLatestSimSnapshotForSlot(slot.slotIndex)?.isSimPresent == true)
                }
            } else {
                false
            }
            if (!modemStillInitializing && !previouslyPresentMissingOnBoot) {
                break
            }
            delay(stepDelayMs)
            slots = simStatusManager.inspectRawHardwareSlotsSnapshot()
            attempts++
        }
        return slots
    }

    private fun saveClockAnchors(wallMs: Long, elapsedMs: Long, tzId: String, bootCount: Int) {
        prefs.edit()
            .putLong(KEY_LAST_WALL_MS, wallMs)
            .putLong(KEY_LAST_ELAPSED_MS, elapsedMs)
            .putString(KEY_LAST_TZ_ID, tzId)
            .putInt(KEY_LAST_BOOT_COUNT, bootCount)
            .apply()
    }

    private object PdfTimestampHelper {
        fun format(ms: Long): String {
            if (ms <= 0L) return "Not Recorded"
            return java.text.SimpleDateFormat("dd MMM yyyy HH:mm:ss Z", java.util.Locale.US)
                .format(java.util.Date(ms))
        }
    }

    companion object {
        private const val PREFS_NAME = "shield_baseline_clock_prefs"
        private const val PREFS_DIRECT_BOOT_CLOCK_SIGNAL = "shield_baseline_dp_clock_boot"
        private const val KEY_DP_CLOCK_BOOT_PENDING = "dp_clock_boot_pending"
        private const val KEY_DP_CLOCK_BOOT_ELAPSED_MS = "dp_clock_boot_elapsed_ms"
        private const val KEY_LAST_WALL_MS = "last_wall_ms"
        private const val KEY_LAST_ELAPSED_MS = "last_elapsed_ms"
        private const val KEY_LAST_TZ_ID = "last_tz_id"
        private const val KEY_LAST_BOOT_COUNT = "last_boot_count"
        private const val KEY_LAST_BROADCAST_ACTION = "last_broadcast_action"
        private const val KEY_LAST_BROADCAST_ELAPSED_MS = "last_broadcast_elapsed_ms"
        private const val KEY_LAST_BROADCAST_WALL_MS = "last_broadcast_wall_ms"
        private const val KEY_LAST_BOOT_RECONCILED_COUNT = "last_boot_reconciled_count"
        private const val KEY_LAST_BOOT_RECONCILED_ELAPSED_MS = "last_boot_reconciled_elapsed_ms"
        private const val KEY_PENDING_BOOT_SIGNAL = "pending_boot_signal"
        private const val KEY_BOOT_GRACE_UNTIL_ELAPSED_MS = "boot_grace_until_elapsed_ms"
        private const val KEY_BOOT_GRACE_BOOT_COUNT = "boot_grace_boot_count"

        const val SIGNIFICANT_MANUAL_DRIFT_MS = 120_000L // 2 minutes
        const val BOOT_SETTLING_GRACE_MS = 180_000L // 3-minute post-reboot RTC/NITZ/timezone settling window

        /**
         * Direct-Boot safe synchronous boot marker called from `SystemEventBroadcastReceiver` on
         * `LOCKED_BOOT_COMPLETED` / `BOOT_COMPLETED` before CE storage may be unlocked.
         */
        fun markDirectBootClockSignalSynchronously(
            context: Context,
            elapsedMs: Long = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
        ) {
            val storageCtx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                context.applicationContext.createDeviceProtectedStorageContext()
            } else {
                context.applicationContext
            }
            runCatching {
                storageCtx.getSharedPreferences(PREFS_DIRECT_BOOT_CLOCK_SIGNAL, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_DP_CLOCK_BOOT_PENDING, true)
                    .putLong(KEY_DP_CLOCK_BOOT_ELAPSED_MS, elapsedMs.coerceAtLeast(0L))
                    .commit()
            }
        }

        private fun consumeDirectBootClockSignal(context: Context): Long? {
            val storageCtx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                context.applicationContext.createDeviceProtectedStorageContext()
            } else {
                context.applicationContext
            }
            return runCatching {
                val dpPrefs = storageCtx.getSharedPreferences(PREFS_DIRECT_BOOT_CLOCK_SIGNAL, Context.MODE_PRIVATE)
                if (!dpPrefs.getBoolean(KEY_DP_CLOCK_BOOT_PENDING, false)) {
                    null
                } else {
                    val elapsed = dpPrefs.getLong(KEY_DP_CLOCK_BOOT_ELAPSED_MS, 0L)
                    dpPrefs.edit()
                        .putBoolean(KEY_DP_CLOCK_BOOT_PENDING, false)
                        .apply()
                    elapsed
                }
            }.getOrNull()
        }

        /**
         * Returns true when two timezone IDs produce identical UTC offsets and DST rules at the
         * given instant (e.g., `Africa/Harare`, `Africa/Maputo`, `Africa/Johannesburg`, `GMT+02:00`),
         * preventing false timezone tamper errors when NITZ/OS alternates regional aliases.
         */
        fun areTimezonesEquivalent(tzIdA: String, tzIdB: String, atWallMs: Long): Boolean {
            val cleanA = tzIdA.trim()
            val cleanB = tzIdB.trim()
            if (cleanA.equals(cleanB, ignoreCase = true)) return true
            if (cleanA.isEmpty() || cleanB.isEmpty()) return false
            val tzA = TimeZone.getTimeZone(cleanA)
            val tzB = TimeZone.getTimeZone(cleanB)
            return tzA.getOffset(atWallMs) == tzB.getOffset(atWallMs) &&
                tzA.rawOffset == tzB.rawOffset &&
                tzA.useDaylightTime() == tzB.useDaylightTime()
        }

        fun isUtcOrGmtTimezone(tzId: String): Boolean {
            val upper = tzId.trim().uppercase()
            return upper == "UTC" || upper == "GMT" || upper == "ETC/UTC" || upper == "ETC/GMT" || upper == "GMT+00:00" || upper == "GMT+0"
        }

        fun queryAutoTimeEnabled(context: Context): Boolean {
            return runCatching {
                Settings.Global.getInt(context.contentResolver, Settings.Global.AUTO_TIME, 1) != 0
            }.getOrDefault(true)
        }

        fun queryAutoTimeZoneEnabled(context: Context): Boolean {
            return runCatching {
                Settings.Global.getInt(context.contentResolver, Settings.Global.AUTO_TIME_ZONE, 1) != 0
            }.getOrDefault(true)
        }

        fun queryBootCount(context: Context): Int {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching {
                    Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
                }.getOrDefault(0)
            } else {
                0
            }
        }
    }
}
