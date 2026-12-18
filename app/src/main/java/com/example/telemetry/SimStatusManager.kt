package com.example.telemetry

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.example.audit.AuditLogManager
import com.example.data.KioskDao
import com.example.data.SecurityAlertEntity
import com.example.data.SimEventHistoryEntity
import com.example.data.SimStateSnapshotEntity
import com.example.security.SecurityHoldManager
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * WHAT THIS CLASS DOES (EXPLAINED FOR A BEGINNER):
 * Inspects **every physical SIM card slot** supported by the phone's modem hardware (1 slot on
 * single-SIM phones; Slot 1 and Slot 2 on dual-SIM phones—even when a slot is empty!), identifies
 * telecom operators (`Econet`, `NetOne`, `Telecel`, `Other`, or `Unknown`), and distinguishes real
 * physical SIM removals/replacements from temporary radio drops or Airplane Mode!
 *
 * HONEST ANDROID OS LIMITATION DISCLOSURES (SECTIONS 1.3 & 1.4):
 * - Phone Number: If SIM/network omits MSISDN or permission is absent, displays exact string:
 *   `"Telephone number unavailable from SIM/network."` (NEVER invents fake numbers!).
 * - SIM Serial Number (ICCID): Restricted by Android 10+ (API 29+) unless special carrier/privileged
 *   access is held; displays exact string: `"SIM serial number restricted by Android."`
 */
class SimStatusManager(
    private val context: Context,
    private val dao: KioskDao,
    private val auditLogManager: AuditLogManager,
    private val securityHoldManager: SecurityHoldManager? = null,
    private val airplaneModeChecker: () -> Boolean = { isAirplaneModeEnabled(context) },
    private val elapsedRealtimeProvider: () -> Long = { SystemClock.elapsedRealtime() },
    var liveSlotObserver: (() -> List<ObservedSimSlot>)? = null
) {

    data class ObservedSimSlot(
        val slotIndex: Int,
        val slotLabel: String,
        val slotAvailability: String, // "SIM PRESENT", "NO SIM", "UNKNOWN"
        val simStateCode: Int,
        val simStateLabel: String,
        val isSimPresent: Boolean,
        val telecomProviderCategory: String, // "Econet", "NetOne", "Telecel", "Other", "Unknown"
        val carrierName: String,
        val networkOperatorName: String,
        val operatorMccMnc: String,
        val subscriptionIdLabel: String,
        val subscriptionIdInt: Int = -1,
        val phoneNumberLabel: String,
        val simIdentifierLabel: String,
        val mobileNetworkStatus: String,
        /** "GREEN" (present & ready), "GREY" (empty), "AMBER" (not ready / partial), "RED" (error / alert) */
        val statusSeverity: String = computeDefaultSeverity(isSimPresent, simStateCode),
        val retrievedFields: List<String> = emptyList(),
        val unavailableFields: List<String> = emptyList(),
        val lastStateChangeAtMs: Long = 0L,
        val lastCheckAtMs: Long = System.currentTimeMillis(),
        /** Explicit 7-value state machine: PRESENT, EMPTY, LOCKED, NOT_READY, TEMPORARILY_UNAVAILABLE, UNKNOWN, UNSUPPORTED */
        val slotStateClassification: String = classifySlotState(isSimPresent, simStateCode, false)
    ) {
        constructor(
            slotIndex: Int,
            slotLabel: String,
            simStateCode: Int,
            simStateLabel: String,
            isSimPresent: Boolean,
            carrierName: String,
            subscriptionIdLabel: String,
            phoneNumberLabel: String,
            simIdentifierLabel: String
        ) : this(
            slotIndex = slotIndex,
            slotLabel = slotLabel,
            slotAvailability = when {
                isSimPresent -> AVAILABILITY_PRESENT
                simStateCode == TelephonyManager.SIM_STATE_ABSENT -> AVAILABILITY_NO_SIM
                else -> AVAILABILITY_UNKNOWN
            },
            simStateCode = simStateCode,
            simStateLabel = simStateLabel,
            isSimPresent = isSimPresent,
            telecomProviderCategory = classifyTelecomProvider(carrierName, carrierName, ""),
            carrierName = carrierName,
            networkOperatorName = carrierName,
            operatorMccMnc = "Unavailable",
            subscriptionIdLabel = subscriptionIdLabel,
            phoneNumberLabel = phoneNumberLabel,
            simIdentifierLabel = simIdentifierLabel,
            mobileNetworkStatus = if (isSimPresent && simStateCode == TelephonyManager.SIM_STATE_READY) {
                "REGISTERED"
            } else if (!isSimPresent) {
                "NO_SIM"
            } else {
                simStateLabel
            },
            slotStateClassification = classifySlotState(isSimPresent, simStateCode, false)
        )
    }

    fun hasPhoneStatePermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasPhoneNumbersPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_PHONE_NUMBERS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            hasPhoneStatePermission()
        }
    }

    private val inspectMutex = Mutex()

    @Volatile
    private var isShuttingDownMemoryFlag: Boolean = false

    fun recordDeviceShutdown(deviceId: String) {
        isShuttingDownMemoryFlag = true
        val prefs = context.applicationContext.getSharedPreferences(PREFS_SHUTDOWN, Context.MODE_PRIVATE)
        val nowMs = System.currentTimeMillis()
        val editor = prefs.edit()
            .putBoolean(KEY_IS_SHUTTING_DOWN, true)
            .putBoolean(KEY_PENDING_BOOT_AFTER_SHUTDOWN, true)
            .putLong(KEY_SHUTDOWN_TIME_MS, nowMs)
            .putString(KEY_SHUTDOWN_DEVICE_ID, deviceId)

        runCatching {
            val slots = liveSlotObserver?.invoke() ?: readHardwareSimSlots()
            editor.putInt(KEY_SHUTDOWN_SLOT_COUNT, slots.size)
            slots.forEachIndexed { i, s ->
                editor.putBoolean("${KEY_SHUTDOWN_SIM_PREFIX}${i}_present", s.isSimPresent)
                editor.putString("${KEY_SHUTDOWN_SIM_PREFIX}${i}_carrier", s.carrierName)
                editor.putString("${KEY_SHUTDOWN_SIM_PREFIX}${i}_subId", s.subscriptionIdLabel)
                editor.putString("${KEY_SHUTDOWN_SIM_PREFIX}${i}_phone", s.phoneNumberLabel)
                editor.putString("${KEY_SHUTDOWN_SIM_PREFIX}${i}_iccid", s.simIdentifierLabel)
                editor.putString("${KEY_SHUTDOWN_SIM_PREFIX}${i}_provider", s.telecomProviderCategory)
                editor.putInt("${KEY_SHUTDOWN_SIM_PREFIX}${i}_state", s.simStateCode)
            }
        }
        editor.commit() // Must be synchronous commit during OS shutdown
    }

    fun markBootSessionStarted(graceDurationMs: Long = DEFAULT_BOOT_GRACE_WINDOW_MS) {
        val nowElapsed = runCatching { elapsedRealtimeProvider() }.getOrDefault(0L).coerceAtLeast(0L)
        val bootCount = DeviceBaselineAndClockManager.queryBootCount(context.applicationContext)
        val prefs = context.applicationContext.getSharedPreferences(PREFS_SHUTDOWN, Context.MODE_PRIVATE)
        val editor = prefs.edit()
            .putLong(KEY_BOOT_GRACE_UNTIL_ELAPSED_MS, nowElapsed + graceDurationMs)
            .putInt(KEY_BOOT_GRACE_BOOT_COUNT, bootCount)
            .putBoolean(KEY_PENDING_BOOT_RECONCILIATION, true)
        for (i in 0..3) {
            editor.putBoolean("${KEY_SLOT_VERIFIED_PRESENT_BOOT_PREFIX}$i", false)
        }
        editor.apply()
    }

    private fun absorbDirectBootSignalIfPending() {
        val dpSignalElapsed = consumeDirectBootSimSignal(context.applicationContext) ?: return
        val nowElapsed = runCatching { elapsedRealtimeProvider() }.getOrDefault(dpSignalElapsed).coerceAtLeast(0L)
        val bootCount = DeviceBaselineAndClockManager.queryBootCount(context.applicationContext)
        val prefs = context.applicationContext.getSharedPreferences(PREFS_SHUTDOWN, Context.MODE_PRIVATE)
        val existingUntil = prefs.getLong(KEY_BOOT_GRACE_UNTIL_ELAPSED_MS, 0L)
        val targetUntil = maxOf(existingUntil, maxOf(dpSignalElapsed, nowElapsed) + DEFAULT_BOOT_GRACE_WINDOW_MS)
        val editor = prefs.edit()
            .putLong(KEY_BOOT_GRACE_UNTIL_ELAPSED_MS, targetUntil)
            .putInt(KEY_BOOT_GRACE_BOOT_COUNT, bootCount)
            .putBoolean(KEY_PENDING_BOOT_RECONCILIATION, true)
        for (i in 0..3) {
            editor.putBoolean("${KEY_SLOT_VERIFIED_PRESENT_BOOT_PREFIX}$i", false)
        }
        editor.apply()
    }

    fun hasPendingBootAfterShutdown(): Boolean {
        absorbDirectBootSignalIfPending()
        val prefs = context.applicationContext.getSharedPreferences(PREFS_SHUTDOWN, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_PENDING_BOOT_AFTER_SHUTDOWN, false) ||
            prefs.getBoolean(KEY_PENDING_BOOT_RECONCILIATION, false)
    }

    fun isWithinBootSettlingGrace(): Boolean {
        absorbDirectBootSignalIfPending()
        val nowElapsed = runCatching { elapsedRealtimeProvider() }.getOrDefault(0L)
        val currentBootCount = DeviceBaselineAndClockManager.queryBootCount(context.applicationContext)
        val prefs = context.applicationContext.getSharedPreferences(PREFS_SHUTDOWN, Context.MODE_PRIVATE)
        val graceUntil = prefs.getLong(KEY_BOOT_GRACE_UNTIL_ELAPSED_MS, 0L)
        val graceBootCount = prefs.getInt(KEY_BOOT_GRACE_BOOT_COUNT, 0)
        val pendingBoot = prefs.getBoolean(KEY_PENDING_BOOT_RECONCILIATION, false)
        val bootSessionMatches = graceBootCount <= 0 || currentBootCount <= 0 || graceBootCount == currentBootCount
        if (graceUntil > 0L && bootSessionMatches && nowElapsed <= graceUntil) {
            return true
        }
        return pendingBoot && nowElapsed < DEFAULT_BOOT_GRACE_WINDOW_MS
    }

    private fun isSlotVerifiedPresentThisBoot(slotIndex: Int): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_SHUTDOWN, Context.MODE_PRIVATE)
        return prefs.getBoolean("${KEY_SLOT_VERIFIED_PRESENT_BOOT_PREFIX}$slotIndex", false)
    }

    private fun markSlotVerifiedPresentThisBoot(slotIndex: Int, verified: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_SHUTDOWN, Context.MODE_PRIVATE)
        prefs.edit().putBoolean("${KEY_SLOT_VERIFIED_PRESENT_BOOT_PREFIX}$slotIndex", verified).apply()
    }

    fun isDeviceShuttingDown(): Boolean {
        if (isShuttingDownMemoryFlag) return true
        val prefs = context.applicationContext.getSharedPreferences(PREFS_SHUTDOWN, Context.MODE_PRIVATE)
        val isShuttingDown = prefs.getBoolean(KEY_IS_SHUTTING_DOWN, false)
        val shutdownTime = prefs.getLong(KEY_SHUTDOWN_TIME_MS, 0L)
        if (isShuttingDown && shutdownTime > 0L && (System.currentTimeMillis() - shutdownTime) > 60_000L) {
            prefs.edit().putBoolean(KEY_IS_SHUTTING_DOWN, false).apply()
            return false
        }
        return isShuttingDown
    }

    fun clearShutdownFlag() {
        isShuttingDownMemoryFlag = false
        val prefs = context.applicationContext.getSharedPreferences(PREFS_SHUTDOWN, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_IS_SHUTTING_DOWN, false)
            .putBoolean(KEY_PENDING_BOOT_AFTER_SHUTDOWN, false)
            .putBoolean(KEY_PENDING_BOOT_RECONCILIATION, false)
            .apply()
    }

    fun getLastShutdownTimeMs(): Long {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_SHUTDOWN, Context.MODE_PRIVATE)
        return prefs.getLong(KEY_SHUTDOWN_TIME_MS, 0L)
    }

    /**
     * Inspects all physical SIM slots, compares each slot against both the latest snapshot AND the
     * last known occupied SIM snapshot, distinguishes real tray removal/replacement from temporary
     * radio unavailability / Airplane Mode, and logs `SimEventHistoryEntity` + optional Security Hold!
     */
    suspend fun inspectSimAndDetectChanges(
        deviceId: String,
        detectionMethod: String = METHOD_PERIODIC_RECONCILIATION
    ): List<ObservedSimSlot> = inspectMutex.withLock {
        // If device is powering down and this is an OS radio teardown broadcast, ignore to avoid false removals!
        if (isDeviceShuttingDown() && detectionMethod != METHOD_BOOT_RECONCILIATION) {
            return@withLock liveSlotObserver?.invoke() ?: readHardwareSimSlots()
        }

        var rawSlots = liveSlotObserver?.invoke() ?: readHardwareSimSlots()
        val nowMs = System.currentTimeMillis()
        val isAirplaneOn = runCatching { airplaneModeChecker() }.getOrDefault(false)
        val enrichedSlots = mutableListOf<ObservedSimSlot>()
        val isBootCheck = detectionMethod == METHOD_BOOT_RECONCILIATION
        val inBootGrace = isWithinBootSettlingGrace()

        if (isBootCheck) {
            clearShutdownFlag()
        }

        // On real hardware (when no synthetic liveSlotObserver is active), if a previously-present SIM
        // suddenly reports ABSENT during a live listener/broadcast, perform a brief confirmation read
        // after 1.5s to rule out momentary modem/RIL initialization glitches before alarming!
        if (liveSlotObserver == null && !isBootCheck && !inBootGrace) {
            val suspectedLiveRemoval = rawSlots.any { slot ->
                slot.simStateCode == TelephonyManager.SIM_STATE_ABSENT &&
                    (dao.getLatestConfirmedPresenceSnapshotForSlot(slot.slotIndex)?.isSimPresent == true)
            }
            if (suspectedLiveRemoval) {
                delay(1_500L)
                rawSlots = readHardwareSimSlots()
            }
        }

        for (rawWithDefaults in rawSlots) {
            val raw = rawWithDefaults.copy(
                slotStateClassification = classifySlotState(rawWithDefaults.isSimPresent, rawWithDefaults.simStateCode, isAirplaneOn),
                slotAvailability = when {
                    rawWithDefaults.isSimPresent -> AVAILABILITY_PRESENT
                    rawWithDefaults.simStateCode == TelephonyManager.SIM_STATE_ABSENT -> AVAILABILITY_NO_SIM
                    else -> AVAILABILITY_UNKNOWN
                }
            )
            val previous = dao.getLatestSimSnapshotForSlot(raw.slotIndex)
            val lastPresent = dao.getLastPresentSimSnapshotForSlot(raw.slotIndex)
            val lastConfirmed = dao.getLatestConfirmedPresenceSnapshotForSlot(raw.slotIndex)

            if (previous == null) {
                val baseline = raw.copy(
                    lastStateChangeAtMs = nowMs,
                    lastCheckAtMs = nowMs
                )
                saveSnapshot(baseline, nowMs, nowMs)
                auditLogManager.logEvent(
                    deviceId = deviceId,
                    eventType = AuditLogManager.EventTypes.SIM_BASELINE_OBSERVED,
                    summary = "Initial ${baseline.slotLabel} baseline (${baseline.slotStateClassification} / ${baseline.slotAvailability}): State=${baseline.simStateLabel}, Provider=${baseline.telecomProviderCategory} (${baseline.carrierName}), Sub=${baseline.subscriptionIdLabel}.",
                    simSlot = baseline.slotLabel,
                    relatedService = "SimStatusManager",
                    requiresItReview = false,
                    isCriticalSecurityEvent = false,
                    eventCategory = AuditLogManager.Categories.INFORMATIONAL,
                    previousState = "BASELINE_NOT_CREATED",
                    currentState = baseline.slotStateClassification,
                    lastKnownValidAtMs = nowMs,
                    confidenceStatus = if (baseline.slotStateClassification == SLOT_STATE_UNKNOWN) CONFIDENCE_INFERRED else CONFIDENCE_CONFIRMED
                )
                if (baseline.isSimPresent) {
                    recordSimHistoryEvent(
                        deviceId = deviceId,
                        slot = baseline,
                        eventType = AuditLogManager.EventTypes.SIM_BASELINE_ESTABLISHED,
                        prevIdentity = "NONE (Initial Baseline)",
                        newIdentity = buildSimIdentitySummary(baseline),
                        prevProvider = "None",
                        newProvider = baseline.telecomProviderCategory,
                        prevPhone = PHONE_UNAVAILABLE_TEXT,
                        newPhone = baseline.phoneNumberLabel,
                        nowMs = nowMs,
                        detectionMethod = detectionMethod,
                        confidence = CONFIDENCE_CONFIRMED,
                        summary = "Initial occupied SIM slot baseline recorded on ${baseline.slotLabel} (${baseline.telecomProviderCategory}).",
                        linkedAuditSeq = 0L
                    )
                }
                enrichedSlots.add(baseline)
                continue
            }

            val prevChangedAt = if (previous.lastStateChangeAtMs > 0L) {
                previous.lastStateChangeAtMs
            } else {
                previous.observedAtMs
            }

            // Distinguish PHYSICAL ABSENCE vs TEMPORARY UNAVAILABILITY (NOT_READY / UNKNOWN / Airplane Mode).
            // Consult the latest confirmed physical presence snapshot (READY/LOCKED vs ABSENT) so a
            // transient NOT_READY observation never masks a genuine subsequent ABSENT removal, while
            // an already-absent/empty slot transitioning NOT_READY -> ABSENT never false-alerts.
            val isExplicitlyAbsent = raw.simStateCode == TelephonyManager.SIM_STATE_ABSENT
            val isTemporarilyUnavailable = !raw.isSimPresent && !isExplicitlyAbsent
            val wasConfirmedPresentBeforeAbsence = previous.isSimPresent ||
                (previous.simStateCode != TelephonyManager.SIM_STATE_ABSENT && lastConfirmed?.isSimPresent == true)
            val confirmedPrev = if (previous.isSimPresent) previous else (lastConfirmed ?: previous)
            val confirmedPrevChangedAt = if (confirmedPrev.lastStateChangeAtMs > 0L) {
                confirmedPrev.lastStateChangeAtMs
            } else {
                confirmedPrev.observedAtMs
            }

            when {
                // CASE 1: Physical SIM Removal (or transient ABSENT during early boot settling)
                wasConfirmedPresentBeforeAbsence && isExplicitlyAbsent -> {
                    // During the post-boot settling grace window before the slot has stabilized as PRESENT,
                    // an early SIM_STATE_CHANGED / subscription callback reporting ABSENT is treated as
                    // transient modem initialization—never as a confirmed powered-on SIM_REMOVED!
                    if (!isBootCheck && inBootGrace && !isSlotVerifiedPresentThisBoot(raw.slotIndex)) {
                        val settlingSlot = raw.copy(
                            slotAvailability = AVAILABILITY_UNKNOWN,
                            slotStateClassification = SLOT_STATE_TEMPORARILY_UNAVAILABLE,
                            statusSeverity = "AMBER",
                            lastStateChangeAtMs = confirmedPrevChangedAt,
                            lastCheckAtMs = nowMs
                        )
                        enrichedSlots.add(settlingSlot)
                        continue
                    }

                    val updatedSlot = raw.copy(
                        statusSeverity = if (isBootCheck) "AMBER" else "RED",
                        lastStateChangeAtMs = nowMs,
                        lastCheckAtMs = nowMs
                    )
                    saveSnapshot(updatedSlot, nowMs, nowMs)

                    if (isBootCheck) {
                        // Phase 4: SIM absent upon device boot is classified as SECURITY_REVIEW / OFFLINE, NOT confirmed live removal!
                        val summary = "SIM STATE UNKNOWN – DEVICE WAS OFFLINE. Previous SIM (${confirmedPrev.carrierName}, ${confirmedPrev.telecomProviderCategory}) absent on ${updatedSlot.slotLabel} following boot. Physical removal during offline period requires IT verification."
                        val seq = auditLogManager.logEvent(
                            deviceId = deviceId,
                            eventType = AuditLogManager.EventTypes.SIM_STATE_UNKNOWN_OFFLINE,
                            summary = summary,
                            simSlot = updatedSlot.slotLabel,
                            relatedService = "SimStatusManager",
                            requiresItReview = true,
                            isCriticalSecurityEvent = false,
                            eventCategory = AuditLogManager.Categories.SECURITY_REVIEW,
                            previousState = SLOT_STATE_PRESENT,
                            currentState = SLOT_STATE_EMPTY,
                            lastKnownValidAtMs = confirmedPrevChangedAt,
                            confidenceStatus = CONFIDENCE_INFERRED
                        )
                        val existingOfflineForSlot = dao.getActiveAlertsByType(
                            AuditLogManager.EventTypes.SIM_STATE_UNKNOWN_OFFLINE
                        ).any { it.details.contains(updatedSlot.slotLabel) || it.title.contains(updatedSlot.slotLabel) }
                        if (!existingOfflineForSlot) {
                            dao.insertSecurityAlert(
                                SecurityAlertEntity(
                                    alertUuid = UUID.randomUUID().toString(),
                                    deviceId = deviceId,
                                    alertType = AuditLogManager.EventTypes.SIM_STATE_UNKNOWN_OFFLINE,
                                    severity = "WARNING",
                                    title = "SIM State Unknown (Offline Period) (${updatedSlot.slotLabel})",
                                    details = summary,
                                    createdAtMs = nowMs,
                                    sourceAuditSequence = seq
                                )
                            )
                        }
                        recordSimHistoryEvent(
                            deviceId = deviceId,
                            slot = updatedSlot,
                            eventType = AuditLogManager.EventTypes.SIM_STATE_UNKNOWN_OFFLINE,
                            prevIdentity = buildPreviousIdentitySummary(confirmedPrev),
                            newIdentity = "EMPTY / NO SIM PRESENT (Post-Boot)",
                            prevProvider = confirmedPrev.telecomProviderCategory,
                            newProvider = "None",
                            prevPhone = confirmedPrev.phoneNumberLabel,
                            newPhone = PHONE_UNAVAILABLE_TEXT,
                            nowMs = nowMs,
                            detectionMethod = detectionMethod,
                            confidence = CONFIDENCE_INFERRED,
                            summary = summary,
                            linkedAuditSeq = seq
                        )
                    } else {
                        // Confirmed removal while phone was operational and powered on
                        val confidence = if (isAirplaneOn) CONFIDENCE_INFERRED else CONFIDENCE_CONFIRMED
                        val reportText = buildString {
                            append("CONFIRMED SIM REMOVAL – DEVICE POWERED ON. Physical SIM removal detected on ${updatedSlot.slotLabel} via $detectionMethod ($confidence). ")
                            append("Current: ${updatedSlot.slotAvailability} (${updatedSlot.simStateLabel}). ")
                            append("Previous SIM: Provider=${confirmedPrev.telecomProviderCategory} (${confirmedPrev.carrierName}), ")
                            append("SubID=${confirmedPrev.subscriptionIdLabel}, Phone=${confirmedPrev.phoneNumberLabel}, ICCID=${confirmedPrev.simIdentifierLabel}.")
                        }
                        val seq = auditLogManager.logEvent(
                            deviceId = deviceId,
                            eventType = AuditLogManager.EventTypes.SIM_REMOVED,
                            summary = reportText,
                            simSlot = updatedSlot.slotLabel,
                            relatedService = "SimStatusManager",
                            requiresItReview = true,
                            isCriticalSecurityEvent = true,
                            eventCategory = AuditLogManager.Categories.CONFIRMED_SECURITY_EVENT,
                            previousState = SLOT_STATE_PRESENT,
                            currentState = SLOT_STATE_EMPTY,
                            lastKnownValidAtMs = confirmedPrevChangedAt,
                            confidenceStatus = confidence
                        )
                        dao.insertSecurityAlert(
                            SecurityAlertEntity(
                                alertUuid = UUID.randomUUID().toString(),
                                deviceId = deviceId,
                                alertType = AuditLogManager.EventTypes.SIM_REMOVED,
                                severity = "CRITICAL",
                                title = "SIM Removal Detected (${updatedSlot.slotLabel})",
                                details = reportText,
                                createdAtMs = nowMs,
                                sourceAuditSequence = seq
                            )
                        )
                        recordSimHistoryEvent(
                            deviceId = deviceId,
                            slot = updatedSlot,
                            eventType = AuditLogManager.EventTypes.SIM_REMOVED,
                            prevIdentity = buildPreviousIdentitySummary(confirmedPrev),
                            newIdentity = "EMPTY / NO SIM PRESENT",
                            prevProvider = confirmedPrev.telecomProviderCategory,
                            newProvider = "None",
                            prevPhone = confirmedPrev.phoneNumberLabel,
                            newPhone = PHONE_UNAVAILABLE_TEXT,
                            nowMs = nowMs,
                            detectionMethod = detectionMethod,
                            confidence = confidence,
                            summary = reportText,
                            linkedAuditSeq = seq
                        )
                        securityHoldManager?.evaluateAndTriggerHoldIfConfigured(
                            category = SecurityHoldManager.HoldTriggerCategory.SIM_REMOVAL,
                            eventType = AuditLogManager.EventTypes.SIM_REMOVED,
                            publicReasonHeadline = "An unauthorised SIM change has been detected.",
                            simSlotLabel = updatedSlot.slotLabel,
                            internalDetails = reportText,
                            sourceAuditSequence = seq
                        )
                    }
                    enrichedSlots.add(updatedSlot)
                }

                // CASE 2: Temporary Radio / Modem Unavailability or UNKNOWN state while settling
                previous.isSimPresent && isTemporarilyUnavailable -> {
                    val updatedSlot = raw.copy(
                        statusSeverity = "AMBER",
                        lastStateChangeAtMs = nowMs,
                        lastCheckAtMs = nowMs
                    )
                    saveSnapshot(updatedSlot, nowMs, nowMs)
                    val evType = AuditLogManager.EventTypes.SIM_BECAME_UNAVAILABLE
                    val summary = "${updatedSlot.slotLabel} became temporarily unavailable (${updatedSlot.slotStateClassification}: State=${updatedSlot.simStateLabel}, AirplaneMode=$isAirplaneOn). Classified as temporary radio interruption, not physical SIM removal."
                    val seq = auditLogManager.logEvent(
                        deviceId = deviceId,
                        eventType = evType,
                        summary = summary,
                        simSlot = updatedSlot.slotLabel,
                        relatedService = "SimStatusManager",
                        requiresItReview = false,
                        isCriticalSecurityEvent = false,
                        eventCategory = AuditLogManager.Categories.OPERATIONAL,
                        previousState = SLOT_STATE_PRESENT,
                        currentState = updatedSlot.slotStateClassification,
                        lastKnownValidAtMs = prevChangedAt,
                        confidenceStatus = CONFIDENCE_INFERRED
                    )
                    recordSimHistoryEvent(
                        deviceId = deviceId,
                        slot = updatedSlot,
                        eventType = evType,
                        prevIdentity = buildPreviousIdentitySummary(previous),
                        newIdentity = "${updatedSlot.slotStateClassification} (${updatedSlot.simStateLabel})",
                        prevProvider = previous.telecomProviderCategory,
                        newProvider = updatedSlot.telecomProviderCategory,
                        prevPhone = previous.phoneNumberLabel,
                        newPhone = updatedSlot.phoneNumberLabel,
                        nowMs = nowMs,
                        detectionMethod = detectionMethod,
                        confidence = CONFIDENCE_INFERRED,
                        summary = summary,
                        linkedAuditSeq = seq
                    )
                    enrichedSlots.add(updatedSlot)
                }

                // CASE 3: Normal Device Restart with SIM Identity Unchanged!
                isBootCheck && raw.isSimPresent && previous.isSimPresent && !hasSubscriptionChanged(previous, raw) -> {
                    markSlotVerifiedPresentThisBoot(raw.slotIndex, true)
                    autoResolveTransientOfflineAlertsForSlot(deviceId, raw, nowMs)
                    val updatedSlot = raw.copy(
                        statusSeverity = computeDefaultSeverity(raw.isSimPresent, raw.simStateCode),
                        lastStateChangeAtMs = prevChangedAt,
                        lastCheckAtMs = nowMs
                    )
                    saveSnapshot(updatedSlot, nowMs = nowMs, lastChangeMs = prevChangedAt)
                    val summary = "NORMAL DEVICE RESTART – SIM IDENTITY UNCHANGED. ${raw.slotLabel} (${raw.telecomProviderCategory} / ${raw.carrierName}) confirmed intact following device reboot."
                    auditLogManager.logEvent(
                        deviceId = deviceId,
                        eventType = AuditLogManager.EventTypes.NORMAL_DEVICE_RESTART_SIM_UNCHANGED,
                        summary = summary,
                        simSlot = raw.slotLabel,
                        relatedService = "SimStatusManager",
                        isCriticalSecurityEvent = false,
                        eventCategory = AuditLogManager.Categories.INFORMATIONAL,
                        previousState = SLOT_STATE_PRESENT,
                        currentState = raw.slotStateClassification,
                        lastKnownValidAtMs = prevChangedAt,
                        confidenceStatus = CONFIDENCE_CONFIRMED
                    )
                    enrichedSlots.add(updatedSlot)
                }

                // CASE 4: SIM Identity Changed / Replaced
                raw.isSimPresent && (
                    (previous.isSimPresent && hasSubscriptionChanged(previous, raw)) ||
                        (!previous.isSimPresent && lastPresent != null && hasSubscriptionChanged(lastPresent, raw))
                    ) -> {
                    val refSnap = if (previous.isSimPresent) previous else lastPresent!!
                    val updatedSlot = raw.copy(
                        statusSeverity = "RED",
                        lastStateChangeAtMs = nowMs,
                        lastCheckAtMs = nowMs
                    )
                    saveSnapshot(updatedSlot, nowMs, nowMs)
                    val confidence = determineReplacementConfidence(refSnap, updatedSlot)
                    val evType = if (isBootCheck) {
                        AuditLogManager.EventTypes.SIM_IDENTITY_CHANGED
                    } else {
                        AuditLogManager.EventTypes.SIM_REPLACED
                    }
                    val evCategory = if (isBootCheck) {
                        AuditLogManager.Categories.SECURITY_REVIEW
                    } else {
                        AuditLogManager.Categories.CONFIRMED_SECURITY_EVENT
                    }
                    val reportText = buildString {
                        if (isBootCheck) append("SIM IDENTITY CHANGED DURING OFFLINE PERIOD – REQUIRES IT REVIEW. ")
                        else append("SIM replacement detected on ${updatedSlot.slotLabel} via $detectionMethod ($confidence). ")
                        append("Previous SIM: Provider=${refSnap.telecomProviderCategory} (${refSnap.carrierName}), SubID=${refSnap.subscriptionIdLabel}, Phone=${refSnap.phoneNumberLabel}. ")
                        append("New SIM: Provider=${updatedSlot.telecomProviderCategory} (${updatedSlot.carrierName}), SubID=${updatedSlot.subscriptionIdLabel}, Phone=${updatedSlot.phoneNumberLabel}.")
                    }
                    val seq = auditLogManager.logEvent(
                        deviceId = deviceId,
                        eventType = evType,
                        summary = reportText,
                        simSlot = updatedSlot.slotLabel,
                        relatedService = "SimStatusManager",
                        requiresItReview = true,
                        isCriticalSecurityEvent = !isBootCheck,
                        eventCategory = evCategory,
                        previousState = buildPreviousIdentitySummary(refSnap),
                        currentState = buildSimIdentitySummary(updatedSlot),
                        lastKnownValidAtMs = prevChangedAt,
                        confidenceStatus = confidence
                    )
                    dao.insertSecurityAlert(
                        SecurityAlertEntity(
                            alertUuid = UUID.randomUUID().toString(),
                            deviceId = deviceId,
                            alertType = evType,
                            severity = if (isBootCheck) "WARNING" else "CRITICAL",
                            title = if (isBootCheck) "SIM Identity Changed During Offline Period (${updatedSlot.slotLabel})" else "SIM Replacement Detected (${updatedSlot.slotLabel})",
                            details = reportText,
                            createdAtMs = nowMs,
                            sourceAuditSequence = seq
                        )
                    )
                    recordSimHistoryEvent(
                        deviceId = deviceId,
                        slot = updatedSlot,
                        eventType = evType,
                        prevIdentity = buildPreviousIdentitySummary(refSnap),
                        newIdentity = buildSimIdentitySummary(updatedSlot),
                        prevProvider = refSnap.telecomProviderCategory,
                        newProvider = updatedSlot.telecomProviderCategory,
                        prevPhone = refSnap.phoneNumberLabel,
                        newPhone = updatedSlot.phoneNumberLabel,
                        nowMs = nowMs,
                        detectionMethod = detectionMethod,
                        confidence = confidence,
                        summary = reportText,
                        linkedAuditSeq = seq
                    )
                    securityHoldManager?.evaluateAndTriggerHoldIfConfigured(
                        category = SecurityHoldManager.HoldTriggerCategory.SIM_REPLACEMENT,
                        eventType = evType,
                        publicReasonHeadline = "An unauthorised SIM change has been detected.",
                        simSlotLabel = updatedSlot.slotLabel,
                        internalDetails = reportText,
                        sourceAuditSequence = seq
                    )
                    enrichedSlots.add(updatedSlot)
                }

                // CASE 5: Empty slot receives first SIM (SIM INSERTION, NOT replacement) OR temporarily unavailable / post-boot SIM recovers
                !previous.isSimPresent && raw.isSimPresent -> {
                    markSlotVerifiedPresentThisBoot(raw.slotIndex, true)
                    val openOfflineAlerts = dao.getActiveAlertsByType(AuditLogManager.EventTypes.SIM_STATE_UNKNOWN_OFFLINE)
                        .filter { it.details.contains(raw.slotLabel) || it.title.contains(raw.slotLabel) }
                    val sameSimRecovered = lastPresent != null && !hasSubscriptionChanged(lastPresent, raw)
                    val wasOnlyTemporarilyUnavailable = sameSimRecovered && (
                        previous.simStateCode != TelephonyManager.SIM_STATE_ABSENT ||
                            openOfflineAlerts.isNotEmpty() ||
                            inBootGrace ||
                            isBootCheck
                        )

                    val evType = when {
                        wasOnlyTemporarilyUnavailable && (inBootGrace || isBootCheck) ->
                            AuditLogManager.EventTypes.NORMAL_DEVICE_RESTART_SIM_UNCHANGED
                        wasOnlyTemporarilyUnavailable ->
                            AuditLogManager.EventTypes.SIM_BECAME_READY
                        else ->
                            AuditLogManager.EventTypes.SIM_INSERTED
                    }
                    val updatedSlot = raw.copy(
                        lastStateChangeAtMs = nowMs,
                        lastCheckAtMs = nowMs
                    )
                    saveSnapshot(updatedSlot, nowMs, nowMs)
                    val reportText = when {
                        evType == AuditLogManager.EventTypes.NORMAL_DEVICE_RESTART_SIM_UNCHANGED ->
                            "NORMAL DEVICE RESTART – SIM IDENTITY UNCHANGED. ${updatedSlot.slotLabel} (${updatedSlot.telecomProviderCategory} / ${updatedSlot.carrierName}) completed modem initialization with original SIM intact."
                        wasOnlyTemporarilyUnavailable ->
                            "${updatedSlot.slotLabel} radio recovered to ${updatedSlot.simStateLabel} with existing SIM (${updatedSlot.telecomProviderCategory} / ${updatedSlot.subscriptionIdLabel})."
                        else ->
                            "SIM INSERTION into previously empty ${updatedSlot.slotLabel} via $detectionMethod (not a replacement): Provider=${updatedSlot.telecomProviderCategory} (${updatedSlot.carrierName}), SubID=${updatedSlot.subscriptionIdLabel}, Phone=${updatedSlot.phoneNumberLabel}."
                    }
                    val seq = auditLogManager.logEvent(
                        deviceId = deviceId,
                        eventType = evType,
                        summary = reportText,
                        simSlot = updatedSlot.slotLabel,
                        relatedService = "SimStatusManager",
                        requiresItReview = !wasOnlyTemporarilyUnavailable,
                        isCriticalSecurityEvent = false,
                        eventCategory = when {
                            evType == AuditLogManager.EventTypes.NORMAL_DEVICE_RESTART_SIM_UNCHANGED -> AuditLogManager.Categories.INFORMATIONAL
                            wasOnlyTemporarilyUnavailable -> AuditLogManager.Categories.OPERATIONAL
                            else -> AuditLogManager.Categories.SECURITY_REVIEW
                        },
                        previousState = previous.slotStateClassification,
                        currentState = updatedSlot.slotStateClassification,
                        lastKnownValidAtMs = prevChangedAt,
                        confidenceStatus = CONFIDENCE_CONFIRMED
                    )
                    if (wasOnlyTemporarilyUnavailable && openOfflineAlerts.isNotEmpty()) {
                        openOfflineAlerts.forEach { openAlert ->
                            dao.markAlertResolvedWithAuditLink(
                                alertId = openAlert.id,
                                resolvedAtMs = nowMs,
                                notes = "Auto-reconciled: Exact same SIM (${updatedSlot.telecomProviderCategory} / ${updatedSlot.subscriptionIdLabel}) confirmed intact after modem initialization.",
                                resolutionAuditSeq = seq
                            )
                        }
                    }
                    if (!wasOnlyTemporarilyUnavailable) {
                        dao.insertSecurityAlert(
                            SecurityAlertEntity(
                                alertUuid = UUID.randomUUID().toString(),
                                deviceId = deviceId,
                                alertType = AuditLogManager.EventTypes.SIM_INSERTED,
                                severity = "WARNING",
                                title = "SIM Card Inserted Into ${updatedSlot.slotLabel}",
                                details = reportText,
                                createdAtMs = nowMs,
                                sourceAuditSequence = seq
                            )
                        )
                    }
                    recordSimHistoryEvent(
                        deviceId = deviceId,
                        slot = updatedSlot,
                        eventType = evType,
                        prevIdentity = if (lastPresent != null && wasOnlyTemporarilyUnavailable) buildPreviousIdentitySummary(lastPresent) else "EMPTY / NO SIM PRESENT",
                        newIdentity = buildSimIdentitySummary(updatedSlot),
                        prevProvider = if (wasOnlyTemporarilyUnavailable) (lastPresent?.telecomProviderCategory ?: "None") else "None",
                        newProvider = updatedSlot.telecomProviderCategory,
                        prevPhone = if (wasOnlyTemporarilyUnavailable) (lastPresent?.phoneNumberLabel ?: PHONE_UNAVAILABLE_TEXT) else PHONE_UNAVAILABLE_TEXT,
                        newPhone = updatedSlot.phoneNumberLabel,
                        nowMs = nowMs,
                        detectionMethod = detectionMethod,
                        confidence = CONFIDENCE_CONFIRMED,
                        summary = reportText,
                        linkedAuditSeq = seq
                    )
                    enrichedSlots.add(updatedSlot)
                }

                // CASE 6: Empty slot remains empty -> NO spurious alert or event!
                !previous.isSimPresent && !raw.isSimPresent && previous.slotStateClassification == raw.slotStateClassification -> {
                    enrichedSlots.add(
                        raw.copy(
                            lastStateChangeAtMs = prevChangedAt,
                            lastCheckAtMs = nowMs
                        )
                    )
                }

                // CASE 7: State or Network Operator transition on same SIM (e.g., NOT_READY -> READY or LOCKED -> READY)
                previous.simStateCode != raw.simStateCode ||
                    (raw.isSimPresent && previous.networkOperatorName != raw.networkOperatorName && raw.networkOperatorName != "Unavailable") -> {
                    val evType = when {
                        previous.simStateCode != TelephonyManager.SIM_STATE_READY &&
                            raw.simStateCode == TelephonyManager.SIM_STATE_READY ->
                            AuditLogManager.EventTypes.SIM_BECAME_READY
                        previous.networkOperatorName != raw.networkOperatorName ->
                            AuditLogManager.EventTypes.NETWORK_PROVIDER_CHANGED
                        else ->
                            AuditLogManager.EventTypes.SIM_STATE_CHANGED
                    }
                    val updatedSlot = raw.copy(
                        lastStateChangeAtMs = nowMs,
                        lastCheckAtMs = nowMs
                    )
                    saveSnapshot(updatedSlot, nowMs, nowMs)
                    val summary = "${updatedSlot.slotLabel} state/operator updated ($evType): ${previous.simStateLabel}->${updatedSlot.simStateLabel}, Operator=${updatedSlot.networkOperatorName}."
                    val seq = auditLogManager.logEvent(
                        deviceId = deviceId,
                        eventType = evType,
                        summary = summary,
                        simSlot = updatedSlot.slotLabel,
                        relatedService = "SimStatusManager",
                        isCriticalSecurityEvent = false,
                        eventCategory = AuditLogManager.Categories.OPERATIONAL,
                        previousState = previous.slotStateClassification,
                        currentState = updatedSlot.slotStateClassification,
                        lastKnownValidAtMs = prevChangedAt,
                        confidenceStatus = CONFIDENCE_CONFIRMED
                    )
                    recordSimHistoryEvent(
                        deviceId = deviceId,
                        slot = updatedSlot,
                        eventType = evType,
                        prevIdentity = buildPreviousIdentitySummary(previous),
                        newIdentity = buildSimIdentitySummary(updatedSlot),
                        prevProvider = previous.telecomProviderCategory,
                        newProvider = updatedSlot.telecomProviderCategory,
                        prevPhone = previous.phoneNumberLabel,
                        newPhone = updatedSlot.phoneNumberLabel,
                        nowMs = nowMs,
                        detectionMethod = detectionMethod,
                        confidence = CONFIDENCE_CONFIRMED,
                        summary = summary,
                        linkedAuditSeq = seq
                    )
                    enrichedSlots.add(updatedSlot)
                }

                else -> {
                    if (raw.isSimPresent) {
                        markSlotVerifiedPresentThisBoot(raw.slotIndex, true)
                        autoResolveTransientOfflineAlertsForSlot(deviceId, raw, nowMs)
                    }
                    enrichedSlots.add(
                        raw.copy(
                            lastStateChangeAtMs = prevChangedAt,
                            lastCheckAtMs = nowMs
                        )
                    )
                }
            }
        }

        return enrichedSlots
    }

    /**
     * Records a monitoring gap or process resumption event when ShieldKiosk detects that its
     * background observer was interrupted (e.g. device powered off or OS force-stop).
     */
    suspend fun recordMonitoringInterruptionOrResume(
        deviceId: String,
        gapDurationSeconds: Long,
        reasonSummary: String
    ) {
        val nowMs = System.currentTimeMillis()
        val seq = auditLogManager.logEvent(
            deviceId = deviceId,
            eventType = AuditLogManager.EventTypes.MONITORING_INTERRUPTED_OR_RESUMED,
            summary = reasonSummary,
            simSlot = "ALL_SLOTS",
            relatedService = "SimRealtimeMonitor",
            requiresItReview = false,
            isCriticalSecurityEvent = false,
            eventCategory = AuditLogManager.Categories.INFORMATIONAL,
            confidenceStatus = CONFIDENCE_CONFIRMED
        )
        dao.insertSimEventHistory(
            SimEventHistoryEntity(
                eventUuid = UUID.randomUUID().toString(),
                deviceId = deviceId,
                slotIndex = -1,
                slotLabel = "ALL SLOTS",
                eventType = AuditLogManager.EventTypes.MONITORING_INTERRUPTED_OR_RESUMED,
                previousSimIdentity = "MONITORING_GAP_${gapDurationSeconds}S",
                newSimIdentity = "MONITORING_ACTIVE",
                previousProvider = "SYSTEM",
                newProvider = "SYSTEM",
                previousPhoneNumber = "MONITORING_PAUSED",
                newPhoneNumber = "MONITORING_ACTIVE",
                occurredAtMs = nowMs,
                detectionMethod = METHOD_BOOT_RECONCILIATION,
                confidenceLevel = CONFIDENCE_CONFIRMED,
                summaryDetails = reasonSummary,
                linkedAuditSequence = seq
            )
        )
    }

    private suspend fun autoResolveTransientOfflineAlertsForSlot(
        deviceId: String,
        slot: ObservedSimSlot,
        nowMs: Long
    ) {
        val openOfflineAlerts = dao.getActiveAlertsByType(AuditLogManager.EventTypes.SIM_STATE_UNKNOWN_OFFLINE)
            .filter { it.details.contains(slot.slotLabel) || it.title.contains(slot.slotLabel) }
        if (openOfflineAlerts.isEmpty()) return
        val seq = auditLogManager.logEvent(
            deviceId = deviceId,
            eventType = AuditLogManager.EventTypes.SIM_BECAME_READY,
            summary = "${slot.slotLabel} confirmed intact (${slot.telecomProviderCategory} / ${slot.carrierName}); auto-resolved ${openOfflineAlerts.size} prior offline absence alert(s).",
            simSlot = slot.slotLabel,
            relatedService = "SimStatusManager",
            requiresItReview = false,
            isCriticalSecurityEvent = false,
            eventCategory = AuditLogManager.Categories.OPERATIONAL
        )
        openOfflineAlerts.forEach { openOfflineAlert ->
            dao.markAlertResolvedWithAuditLink(
                alertId = openOfflineAlert.id,
                resolvedAtMs = nowMs,
                notes = "Auto-reconciled: Same SIM confirmed intact on ${slot.slotLabel}.",
                resolutionAuditSeq = seq
            )
        }
    }

    internal fun hasSubscriptionChanged(
        previous: SimStateSnapshotEntity,
        current: ObservedSimSlot
    ): Boolean {
        // 1. Hardware ICCID is the strongest immutable physical SIM identity when available.
        val prevIccKnown = isFieldMeaningful(previous.simIdentifierLabel)
        val currIccKnown = isFieldMeaningful(current.simIdentifierLabel)
        if (prevIccKnown && currIccKnown) {
            return !previous.simIdentifierLabel.trim().equals(current.simIdentifierLabel.trim(), ignoreCase = true)
        }

        // 2. Android SubscriptionManager subscriptionId is keyed by ICCID in telephony.db and persists across reboots.
        // If both SubIDs match, it is the same physical SIM even if carrier display string or MSISDN formatting fluctuates during boot!
        val prevSubKnown = previous.subscriptionIdLabel.startsWith("Sub#")
        val currSubKnown = current.subscriptionIdLabel.startsWith("Sub#")
        if (prevSubKnown && currSubKnown) {
            return previous.subscriptionIdLabel != current.subscriptionIdLabel
        }

        // 3. Fallback: compare normalized MSISDN digits when neither ICCID nor SubID confirmed identity.
        val prevPhoneKnown = isFieldMeaningful(previous.phoneNumberLabel)
        val currPhoneKnown = isFieldMeaningful(current.phoneNumberLabel)
        if (prevPhoneKnown && currPhoneKnown) {
            val prevNorm = normalizePhoneForComparison(previous.phoneNumberLabel)
            val currNorm = normalizePhoneForComparison(current.phoneNumberLabel)
            if (prevNorm.isNotEmpty() && currNorm.isNotEmpty() && prevNorm != currNorm) {
                return true
            }
            if (prevNorm.isNotEmpty() && prevNorm == currNorm) {
                return false
            }
        }

        // 4. Last-resort carrier comparison: ignore transient boot/RIL placeholder strings and
        //    treat equivalent known provider categories (e.g. "Econet" vs "Econet Wireless") as identical.
        val prevCarrierKnown = isCarrierMeaningful(previous.carrierName)
        val currCarrierKnown = isCarrierMeaningful(current.carrierName)
        if (!prevCarrierKnown || !currCarrierKnown) return false

        val prevCategory = classifyTelecomProvider(
            previous.carrierName,
            previous.networkOperatorName,
            previous.operatorMccMnc
        )
        val currCategory = current.telecomProviderCategory.ifBlank {
            classifyTelecomProvider(current.carrierName, current.networkOperatorName, current.operatorMccMnc)
        }
        if (prevCategory in KNOWN_REGIONAL_PROVIDERS && prevCategory == currCategory) {
            return false
        }
        return !previous.carrierName.trim().equals(current.carrierName.trim(), ignoreCase = true)
    }

    private fun normalizePhoneForComparison(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return if (digits.length >= 9) digits.takeLast(9) else digits
    }

    private fun determineReplacementConfidence(
        previous: SimStateSnapshotEntity,
        current: ObservedSimSlot
    ): String {
        val subConfirmed = previous.subscriptionIdLabel.startsWith("Sub#") &&
            current.subscriptionIdLabel.startsWith("Sub#") &&
            previous.subscriptionIdLabel != current.subscriptionIdLabel
        val iccConfirmed = isFieldMeaningful(previous.simIdentifierLabel) &&
            isFieldMeaningful(current.simIdentifierLabel) &&
            !previous.simIdentifierLabel.trim().equals(current.simIdentifierLabel.trim(), ignoreCase = true)
        return if (subConfirmed || iccConfirmed) CONFIDENCE_CONFIRMED else CONFIDENCE_INFERRED
    }

    private fun isFieldMeaningful(value: String): Boolean {
        if (value.isBlank()) return false
        val lower = value.lowercase()
        return !lower.contains("unavailable") &&
            !lower.contains("restricted") &&
            !lower.contains("not accessible") &&
            !lower.contains("none")
    }

    private fun isCarrierMeaningful(value: String): Boolean {
        if (!isFieldMeaningful(value)) return false
        val lower = value.trim().lowercase()
        return lower != "no sim card" &&
            lower != "unknown" &&
            !lower.contains("no service") &&
            !lower.contains("emergency") &&
            !lower.contains("searching") &&
            !lower.contains("limited service") &&
            !lower.matches(Regex("^(sim|card|slot)\\s*[0-9]+$"))
    }

    private fun buildSimIdentitySummary(slot: ObservedSimSlot): String {
        return "${slot.subscriptionIdLabel} / ${slot.simIdentifierLabel}"
    }

    private fun buildPreviousIdentitySummary(snap: SimStateSnapshotEntity): String {
        return "${snap.subscriptionIdLabel} / ${snap.simIdentifierLabel}"
    }

    private suspend fun recordSimHistoryEvent(
        deviceId: String,
        slot: ObservedSimSlot,
        eventType: String,
        prevIdentity: String,
        newIdentity: String,
        prevProvider: String,
        newProvider: String,
        prevPhone: String,
        newPhone: String,
        nowMs: Long,
        detectionMethod: String,
        confidence: String,
        summary: String,
        linkedAuditSeq: Long
    ) {
        dao.insertSimEventHistory(
            SimEventHistoryEntity(
                eventUuid = UUID.randomUUID().toString(),
                deviceId = deviceId,
                slotIndex = slot.slotIndex,
                slotLabel = slot.slotLabel,
                eventType = eventType,
                previousSimIdentity = prevIdentity,
                newSimIdentity = newIdentity,
                previousProvider = prevProvider,
                newProvider = newProvider,
                previousPhoneNumber = prevPhone,
                newPhoneNumber = newPhone,
                occurredAtMs = nowMs,
                detectionMethod = detectionMethod,
                confidenceLevel = confidence,
                summaryDetails = summary,
                linkedAuditSequence = linkedAuditSeq
            )
        )
    }

    private suspend fun saveSnapshot(
        slot: ObservedSimSlot,
        nowMs: Long,
        lastChangeMs: Long
    ) {
        dao.insertSimSnapshot(
            SimStateSnapshotEntity(
                slotIndex = slot.slotIndex,
                slotLabel = slot.slotLabel,
                simStateCode = slot.simStateCode,
                simStateLabel = slot.simStateLabel,
                isSimPresent = slot.isSimPresent,
                carrierName = slot.carrierName,
                subscriptionIdLabel = slot.subscriptionIdLabel,
                phoneNumberLabel = slot.phoneNumberLabel,
                simIdentifierLabel = slot.simIdentifierLabel,
                observedAtMs = nowMs,
                slotAvailability = slot.slotAvailability,
                telecomProviderCategory = slot.telecomProviderCategory,
                networkOperatorName = slot.networkOperatorName,
                operatorMccMnc = slot.operatorMccMnc,
                networkRegistrationState = slot.mobileNetworkStatus,
                statusSeverity = slot.statusSeverity,
                retrievedFieldsCsv = slot.retrievedFields.joinToString(","),
                unavailableFieldsCsv = slot.unavailableFields.joinToString(","),
                lastStateChangeAtMs = lastChangeMs,
                slotStateClassification = slot.slotStateClassification
            )
        )
    }

    fun inspectRawHardwareSlotsSnapshot(): List<ObservedSimSlot> =
        liveSlotObserver?.invoke() ?: readHardwareSimSlots()

    /**
     * Dynamically detects **all physical SIM slots** supported by the hardware (`activeModemCount` /
     * `supportedModemCount` / `projectMax`), never hardcoding Slot 1 only and never hiding empty
     * physical slots on dual-SIM phones!
     */
    @SuppressLint("MissingPermission", "HardwareIds")
    private fun readHardwareSimSlots(): List<ObservedSimSlot> {
        val nowMs = System.currentTimeMillis()
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            ?: return listOf(
                ObservedSimSlot(
                    slotIndex = 0,
                    slotLabel = "SIM SLOT 1",
                    slotAvailability = AVAILABILITY_UNKNOWN,
                    simStateCode = TelephonyManager.SIM_STATE_UNKNOWN,
                    simStateLabel = "NO_TELEPHONY_HARDWARE",
                    isSimPresent = false,
                    telecomProviderCategory = "Unknown",
                    carrierName = "Unavailable",
                    networkOperatorName = "Unavailable",
                    operatorMccMnc = "Unavailable",
                    subscriptionIdLabel = "Unavailable",
                    phoneNumberLabel = PHONE_UNAVAILABLE_TEXT,
                    simIdentifierLabel = ICCID_RESTRICTED_TEXT,
                    mobileNetworkStatus = "NO_MODEM",
                    statusSeverity = "GREY",
                    retrievedFields = listOf("SlotCount"),
                    unavailableFields = listOf("Carrier", "PhoneNumber", "ICCID", "SubscriptionId"),
                    lastStateChangeAtMs = nowMs,
                    lastCheckAtMs = nowMs
                )
            )

        val subManager = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
        val modemCount = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                maxOf(tm.activeModemCount, tm.supportedModemCount)
            }
            else -> {
                @Suppress("DEPRECATION")
                tm.phoneCount
            }
        }
        val maxSubSlots = runCatching { subManager?.activeSubscriptionInfoCountMax ?: 0 }.getOrDefault(0)
        // Determine exact physical slot count (1 on single-SIM devices, 2 on dual-SIM devices, up to 4 on specialized multi-SIM terminals)
        val physicalSlotCount = maxOf(modemCount, maxSubSlots, 1).coerceAtMost(4)

        val hasPhonePerm = hasPhoneStatePermission()
        val hasNumberPerm = hasPhoneNumbersPermission()
        val activeSubsBySlot: Map<Int, SubscriptionInfo> = if (hasPhonePerm && subManager != null) {
            runCatching {
                subManager.activeSubscriptionInfoList?.associateBy { it.simSlotIndex }.orEmpty()
            }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }

        return (0 until physicalSlotCount).map { slotIndex ->
            val retrieved = mutableListOf("PhysicalSlotIndex")
            val unavailable = mutableListOf<String>()

            val simState = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { tm.getSimState(slotIndex) }.getOrDefault(
                    if (slotIndex == 0) tm.simState else TelephonyManager.SIM_STATE_UNKNOWN
                )
            } else {
                if (slotIndex == 0) tm.simState else TelephonyManager.SIM_STATE_UNKNOWN
            }
            retrieved.add("SimState")

            val subInfo = activeSubsBySlot[slotIndex]
            val present = isSimPhysicallyPresentState(simState, subInfo != null)

            val availability = when {
                present -> AVAILABILITY_PRESENT
                simState == TelephonyManager.SIM_STATE_ABSENT -> AVAILABILITY_NO_SIM
                else -> AVAILABILITY_UNKNOWN
            }

            // Per-subscription TelephonyManager avoids copying SIM 1's operator onto an empty/secondary SIM 2!
            val subTm = if (subInfo != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching { tm.createForSubscriptionId(subInfo.subscriptionId) }.getOrNull()
            } else if (slotIndex == 0 && physicalSlotCount == 1) {
                tm
            } else {
                null
            }

            val simCarrierRaw = subInfo?.carrierName?.toString()?.takeIf { it.isNotBlank() }
                ?: subTm?.simOperatorName?.takeIf { it.isNotBlank() }
            val netOpRaw = subTm?.networkOperatorName?.takeIf { it.isNotBlank() }
                ?: subInfo?.displayName?.toString()?.takeIf { it.isNotBlank() }
            val mccMnc = buildMccMnc(subInfo, subTm)

            val carrierDisplay = when {
                !present -> "No SIM Card"
                !simCarrierRaw.isNullOrBlank() -> {
                    retrieved.add("CarrierName")
                    simCarrierRaw
                }
                !netOpRaw.isNullOrBlank() -> {
                    retrieved.add("CarrierName")
                    netOpRaw
                }
                else -> {
                    unavailable.add("CarrierName")
                    "Unknown"
                }
            }

            val netOpDisplay = if (present && !netOpRaw.isNullOrBlank()) {
                retrieved.add("NetworkOperator")
                netOpRaw
            } else if (!present) {
                "No Network (Empty Slot)"
            } else {
                unavailable.add("NetworkOperator")
                "Unavailable"
            }

            if (present && mccMnc != "Unavailable") {
                retrieved.add("MCC_MNC")
            } else if (present) {
                unavailable.add("MCC_MNC")
            }

            val providerCategory = if (!present) {
                "Unknown"
            } else {
                classifyTelecomProvider(carrierDisplay, netOpDisplay, mccMnc)
            }

            val subIdStr = when {
                subInfo != null -> {
                    retrieved.add("SubscriptionId")
                    "Sub#${subInfo.subscriptionId}"
                }
                !present -> "None (Empty Slot)"
                !hasPhonePerm -> {
                    unavailable.add("SubscriptionId")
                    "Unavailable (Grant Phone Permission)"
                }
                else -> {
                    unavailable.add("SubscriptionId")
                    "Unavailable"
                }
            }

            val phoneStr = if (!present) {
                PHONE_UNAVAILABLE_TEXT
            } else if (!hasPhonePerm && !hasNumberPerm) {
                unavailable.add("PhoneNumber")
                PHONE_UNAVAILABLE_TEXT
            } else {
                val rawNum = runCatching {
                    when {
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && subManager != null && subInfo != null ->
                            subManager.getPhoneNumber(subInfo.subscriptionId)
                        subInfo != null -> {
                            @Suppress("DEPRECATION")
                            subInfo.number
                        }
                        subTm != null -> {
                            @Suppress("DEPRECATION")
                            subTm.line1Number
                        }
                        else -> null
                    }
                }.getOrNull()?.trim()

                if (!rawNum.isNullOrBlank()) {
                    retrieved.add("PhoneNumber")
                    rawNum
                } else {
                    unavailable.add("PhoneNumber")
                    PHONE_UNAVAILABLE_TEXT
                }
            }

            val iccIdStr = if (!present) {
                ICCID_RESTRICTED_TEXT
            } else {
                val rawIcc = if (hasPhonePerm) {
                    runCatching {
                        subInfo?.iccId?.takeIf { it.isNotBlank() }
                            ?: subTm?.simSerialNumber?.takeIf { it.isNotBlank() }
                    }.getOrNull()
                } else {
                    null
                }
                if (!rawIcc.isNullOrBlank()) {
                    retrieved.add("ICCID")
                    rawIcc
                } else {
                    unavailable.add("ICCID")
                    ICCID_RESTRICTED_TEXT
                }
            }

            val netRegState = resolveNetworkRegistrationLabel(present, simState, subTm, hasPhonePerm)
            if (present && netRegState != "UNKNOWN") {
                retrieved.add("NetworkRegistration")
            } else if (present) {
                unavailable.add("NetworkRegistration")
            }

            val severity = computeDefaultSeverity(
                isSimPresent = present,
                simStateCode = simState,
                hasUnavailableCriticalInfo = present && providerCategory == "Unknown"
            )

            ObservedSimSlot(
                slotIndex = slotIndex,
                slotLabel = "SIM SLOT ${slotIndex + 1}",
                slotAvailability = availability,
                simStateCode = simState,
                simStateLabel = mapSimStateToText(simState),
                isSimPresent = present,
                telecomProviderCategory = providerCategory,
                carrierName = carrierDisplay,
                networkOperatorName = netOpDisplay,
                operatorMccMnc = mccMnc,
                subscriptionIdLabel = subIdStr,
                subscriptionIdInt = subInfo?.subscriptionId ?: -1,
                phoneNumberLabel = phoneStr,
                simIdentifierLabel = iccIdStr,
                mobileNetworkStatus = netRegState,
                statusSeverity = severity,
                retrievedFields = retrieved,
                unavailableFields = unavailable,
                lastStateChangeAtMs = nowMs,
                lastCheckAtMs = nowMs
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun resolveNetworkRegistrationLabel(
        present: Boolean,
        simState: Int,
        subTm: TelephonyManager?,
        hasPhonePerm: Boolean
    ): String {
        if (!present) return "NO_SIM"
        if (isAirplaneModeEnabled(context)) return "AIRPLANE_MODE_RADIO_OFF"
        if (simState != TelephonyManager.SIM_STATE_READY) return mapSimStateToText(simState)
        if (subTm == null || !hasPhonePerm) return "SIM_READY"
        val dataState = runCatching { subTm.dataState }.getOrDefault(TelephonyManager.DATA_UNKNOWN)
        val netType = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) subTm.dataNetworkType else subTm.networkType
        }.getOrDefault(TelephonyManager.NETWORK_TYPE_UNKNOWN)
        val tech = mapNetworkTypeToLabel(netType)
        return when (dataState) {
            TelephonyManager.DATA_CONNECTED -> "CONNECTED ($tech)"
            TelephonyManager.DATA_CONNECTING -> "CONNECTING ($tech)"
            TelephonyManager.DATA_DISCONNECTED -> "REGISTERED_IDLE ($tech)"
            TelephonyManager.DATA_SUSPENDED -> "SUSPENDED ($tech)"
            else -> "READY ($tech)"
        }
    }

    private fun buildMccMnc(subInfo: SubscriptionInfo?, subTm: TelephonyManager?): String {
        if (subInfo != null) {
            val mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                subInfo.mccString
            } else {
                @Suppress("DEPRECATION")
                subInfo.mcc.takeIf { it > 0 }?.toString()
            }
            val mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                subInfo.mncString
            } else {
                @Suppress("DEPRECATION")
                subInfo.mnc.takeIf { it >= 0 }?.toString()
            }
            if (!mcc.isNullOrBlank() && !mnc.isNullOrBlank()) {
                return "$mcc-$mnc"
            }
        }
        val rawOp = subTm?.simOperator?.takeIf { it.length >= 5 }
            ?: subTm?.networkOperator?.takeIf { it.length >= 5 }
        return if (rawOp != null) {
            "${rawOp.substring(0, 3)}-${rawOp.substring(3)}"
        } else {
            "Unavailable"
        }
    }

    companion object {
        const val PREFS_SHUTDOWN = "shield_kiosk_shutdown_state"
        private const val PREFS_DIRECT_BOOT_SIM_SIGNAL = "shield_kiosk_dp_sim_boot"
        private const val KEY_DP_SIM_BOOT_PENDING = "dp_sim_boot_pending"
        private const val KEY_DP_SIM_BOOT_ELAPSED_MS = "dp_sim_boot_elapsed_ms"
        const val KEY_IS_SHUTTING_DOWN = "is_device_shutting_down"
        const val KEY_PENDING_BOOT_AFTER_SHUTDOWN = "pending_boot_after_shutdown"
        const val KEY_PENDING_BOOT_RECONCILIATION = "pending_boot_reconciliation"
        const val KEY_BOOT_GRACE_UNTIL_ELAPSED_MS = "boot_grace_until_elapsed_ms"
        const val KEY_BOOT_GRACE_BOOT_COUNT = "boot_grace_boot_count"
        const val KEY_SLOT_VERIFIED_PRESENT_BOOT_PREFIX = "slot_verified_present_boot_"
        const val DEFAULT_BOOT_GRACE_WINDOW_MS = DeviceBaselineAndClockManager.BOOT_SETTLING_GRACE_MS
        private val KNOWN_REGIONAL_PROVIDERS = setOf("Econet", "NetOne", "Telecel")

        /**
         * Determines whether a slot's hardware state confirms a physical SIM is present.
         * Crucially excludes transient boot states (`SIM_STATE_NOT_READY`, `SIM_STATE_UNKNOWN`)
         * when no active `SubscriptionInfo` exists, preventing empty dual-SIM slots from falsely
         * registering as present during startup and subsequently alerting as removed.
         */
        fun isSimPhysicallyPresentState(simStateCode: Int, hasSubscriptionInfo: Boolean): Boolean {
            if (hasSubscriptionInfo) return true
            return simStateCode == TelephonyManager.SIM_STATE_READY ||
                simStateCode == TelephonyManager.SIM_STATE_PIN_REQUIRED ||
                simStateCode == TelephonyManager.SIM_STATE_PUK_REQUIRED ||
                simStateCode == TelephonyManager.SIM_STATE_NETWORK_LOCKED
        }

        /**
         * Direct-Boot safe synchronous boot marker called from `SystemEventBroadcastReceiver` on
         * `LOCKED_BOOT_COMPLETED` / `BOOT_COMPLETED` before CE storage may be unlocked.
         */
        fun markDirectBootSimSignalSynchronously(
            context: Context,
            elapsedMs: Long = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
        ) {
            val storageCtx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                context.applicationContext.createDeviceProtectedStorageContext()
            } else {
                context.applicationContext
            }
            runCatching {
                storageCtx.getSharedPreferences(PREFS_DIRECT_BOOT_SIM_SIGNAL, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_DP_SIM_BOOT_PENDING, true)
                    .putLong(KEY_DP_SIM_BOOT_ELAPSED_MS, elapsedMs.coerceAtLeast(0L))
                    .commit()
            }
        }

        private fun consumeDirectBootSimSignal(context: Context): Long? {
            val storageCtx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                context.applicationContext.createDeviceProtectedStorageContext()
            } else {
                context.applicationContext
            }
            return runCatching {
                val dpPrefs = storageCtx.getSharedPreferences(PREFS_DIRECT_BOOT_SIM_SIGNAL, Context.MODE_PRIVATE)
                if (!dpPrefs.getBoolean(KEY_DP_SIM_BOOT_PENDING, false)) {
                    null
                } else {
                    val elapsed = dpPrefs.getLong(KEY_DP_SIM_BOOT_ELAPSED_MS, 0L)
                    dpPrefs.edit()
                        .putBoolean(KEY_DP_SIM_BOOT_PENDING, false)
                        .apply()
                    elapsed
                }
            }.getOrNull()
        }
        const val KEY_SHUTDOWN_TIME_MS = "shutdown_timestamp_ms"
        const val KEY_SHUTDOWN_DEVICE_ID = "shutdown_device_id"
        const val KEY_SHUTDOWN_SLOT_COUNT = "shutdown_slot_count"
        const val KEY_SHUTDOWN_SIM_PREFIX = "shutdown_sim_"

        const val PHONE_UNAVAILABLE_TEXT = "Telephone number unavailable from SIM/network."
        const val ICCID_RESTRICTED_TEXT = "SIM serial number restricted by Android."

        const val AVAILABILITY_PRESENT = "PRESENT"
        const val AVAILABILITY_NO_SIM = "EMPTY / NO SIM PRESENT"
        const val AVAILABILITY_UNKNOWN = "UNKNOWN"

        // Explicit 7-State SIM Slot Machine (Phase 3)
        const val SLOT_STATE_PRESENT = "PRESENT"
        const val SLOT_STATE_EMPTY = "EMPTY"
        const val SLOT_STATE_LOCKED = "LOCKED"
        const val SLOT_STATE_NOT_READY = "NOT_READY"
        const val SLOT_STATE_TEMPORARILY_UNAVAILABLE = "TEMPORARILY_UNAVAILABLE"
        const val SLOT_STATE_UNKNOWN = "UNKNOWN"
        const val SLOT_STATE_UNSUPPORTED = "UNSUPPORTED"

        fun classifySlotState(
            isSimPresent: Boolean,
            simStateCode: Int,
            isAirplaneOn: Boolean
        ): String {
            return when {
                simStateCode == TelephonyManager.SIM_STATE_ABSENT && !isSimPresent -> SLOT_STATE_EMPTY
                simStateCode == TelephonyManager.SIM_STATE_PIN_REQUIRED ||
                    simStateCode == TelephonyManager.SIM_STATE_PUK_REQUIRED ||
                    simStateCode == TelephonyManager.SIM_STATE_NETWORK_LOCKED -> SLOT_STATE_LOCKED
                simStateCode == TelephonyManager.SIM_STATE_NOT_READY ->
                    if (isAirplaneOn) SLOT_STATE_TEMPORARILY_UNAVAILABLE else SLOT_STATE_NOT_READY
                isSimPresent && simStateCode == TelephonyManager.SIM_STATE_READY -> SLOT_STATE_PRESENT
                isSimPresent -> SLOT_STATE_PRESENT
                isAirplaneOn -> SLOT_STATE_TEMPORARILY_UNAVAILABLE
                else -> SLOT_STATE_UNKNOWN
            }
        }

        const val CONFIDENCE_CONFIRMED = "CONFIRMED"
        const val CONFIDENCE_INFERRED = "INFERRED"

        const val METHOD_SUBSCRIPTION_LISTENER = "SUBSCRIPTION_LISTENER"
        const val METHOD_SIM_STATE_BROADCAST = "SIM_STATE_BROADCAST"
        const val METHOD_TELEPHONY_CALLBACK = "TELEPHONY_CALLBACK"
        const val METHOD_PERIODIC_RECONCILIATION = "PERIODIC_RECONCILIATION"
        const val METHOD_BOOT_RECONCILIATION = "BOOT_RECONCILIATION"

        /**
         * Classifies Zimbabwean & regional telecom providers (`Econet`, `NetOne`, `Telecel`,
         * `Other`, `Unknown`) using both carrier/operator names and ITU MCC-MNC codes (`648-04`
         * Econet, `648-01` NetOne, `648-03` Telecel).
         */
        fun classifyTelecomProvider(
            carrierName: String,
            networkOperator: String,
            mccMnc: String
        ): String {
            val combined = "$carrierName $networkOperator".lowercase()
            val cleanCode = mccMnc.replace("-", "").trim()
            return when {
                combined.contains("econet") || cleanCode == "64804" -> "Econet"
                combined.contains("netone") || combined.contains("net one") || cleanCode == "64801" -> "NetOne"
                combined.contains("telecel") || cleanCode == "64803" -> "Telecel"
                combined.contains("no sim") || combined.contains("unavailable") || combined.contains("unknown") ->
                    if (cleanCode.length >= 5) "Other" else "Unknown"
                carrierName.isNotBlank() && !carrierName.equals("Unknown", ignoreCase = true) -> "Other"
                else -> "Unknown"
            }
        }

        fun computeDefaultSeverity(
            isSimPresent: Boolean,
            simStateCode: Int,
            hasUnavailableCriticalInfo: Boolean = false
        ): String {
            return when {
                simStateCode == TelephonyManager.SIM_STATE_CARD_IO_ERROR ||
                    simStateCode == TelephonyManager.SIM_STATE_PERM_DISABLED ||
                    simStateCode == TelephonyManager.SIM_STATE_CARD_RESTRICTED -> "RED"
                !isSimPresent -> "GREY"
                simStateCode == TelephonyManager.SIM_STATE_READY && !hasUnavailableCriticalInfo -> "GREEN"
                else -> "AMBER"
            }
        }

        fun mapSimStateToText(state: Int): String = when (state) {
            TelephonyManager.SIM_STATE_ABSENT -> "ABSENT"
            TelephonyManager.SIM_STATE_READY -> "READY"
            TelephonyManager.SIM_STATE_PIN_REQUIRED -> "LOCKED (PIN_REQUIRED)"
            TelephonyManager.SIM_STATE_PUK_REQUIRED -> "LOCKED (PUK_REQUIRED)"
            TelephonyManager.SIM_STATE_NETWORK_LOCKED -> "LOCKED (NETWORK_LOCKED)"
            TelephonyManager.SIM_STATE_NOT_READY -> "NOT READY"
            TelephonyManager.SIM_STATE_PERM_DISABLED -> "ERROR (PERM_DISABLED)"
            TelephonyManager.SIM_STATE_CARD_IO_ERROR -> "ERROR (CARD_IO_ERROR)"
            TelephonyManager.SIM_STATE_CARD_RESTRICTED -> "ERROR (CARD_RESTRICTED)"
            else -> "UNKNOWN"
        }

        private fun mapNetworkTypeToLabel(type: Int): String = when (type) {
            TelephonyManager.NETWORK_TYPE_NR -> "5G NR"
            TelephonyManager.NETWORK_TYPE_LTE -> "4G LTE"
            TelephonyManager.NETWORK_TYPE_HSPAP,
            TelephonyManager.NETWORK_TYPE_HSPA,
            TelephonyManager.NETWORK_TYPE_UMTS -> "3G HSPA"
            TelephonyManager.NETWORK_TYPE_EDGE,
            TelephonyManager.NETWORK_TYPE_GPRS -> "2G EDGE"
            else -> "CELL"
        }

        fun isAirplaneModeEnabled(context: Context): Boolean {
            return runCatching {
                Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
            }.getOrDefault(false)
        }
    }
}
