package com.example.telemetry

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.telephony.PhoneStateListener
import android.telephony.SmsManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.example.audit.AuditLogManager
import com.example.data.CommunicationAuditEntity
import com.example.data.CompanyContactEntity
import com.example.data.ItSimRegistrationEntity
import com.example.data.KioskDao
import com.example.data.PolicyConfigEntity
import com.example.data.SecurityAlertEntity
import com.example.data.SimReplacementRecordEntity
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * WHAT THIS CLASS DOES (MANAGED COMMUNICATIONS ENGINE - BEGINNER FRIENDLY):
 * Like a company PBX switchboard operator, this manager controls all outbound calls and SMS:
 * 1. **Multi-Entry Guarantee**: Every single call or SMS attempt creates a brand-new, uniquely
 *    indexed row in `communication_logs` (using `UUID.randomUUID()` and auto-increment primary key).
 *    Entering "077 123 3456", then "077 456 7890", then "077 111 2222" generates THREE distinct,
 *    permanent audit records—never overwriting or replacing earlier numbers!
 * 2. **Controlled Direct Calling**: Validates destination against domestic/international policy,
 *    attaches company contact identity if selected from directory, creates the audit record,
 *    initiates the call intent (`ACTION_CALL` when permission is granted, falling back to `ACTION_DIAL`),
 *    and monitors radio state (`OFFHOOK` -> `CONNECTED`, `IDLE` -> `ENDED` / `DURATION`).
 * 3. **Controlled Direct SMS & Delivery Reports**: Sends SMS directly via Android `SmsManager`
 *    when `SEND_SMS` permission is granted (or prepares pre-populated `ACTION_SENDTO`), listening
 *    for both Sent PendingIntent (submission result) and Delivery PendingIntent (carrier delivery confirmation).
 * 4. **IT-Managed Contact Directory**: Links calls and SMS to approved company contacts.
 * 5. **SIM Identity vs Destination Distinction**: Keeps manually dialed or contact destination numbers
 *    strictly separate from the hardware SIM's registered number.
 */
class CommunicationAuditManager(
    private val context: Context,
    private val dao: KioskDao,
    private val auditLogManager: AuditLogManager,
    private val ioScope: CoroutineScope,
    private val preDialStartTimeoutMs: Long = DEFAULT_PRE_DIAL_START_TIMEOUT_MS,
    private val maxCallObserveMs: Long = MAX_CALL_OBSERVE_MS
) {
    private val appContext = context.applicationContext
    private val activeCallTimeoutJobs = ConcurrentHashMap<Long, Job>()
    private val activePreDialTimeoutJobs = ConcurrentHashMap<Long, Job>()
    private val activeCallUnregisters = ConcurrentHashMap<Long, () -> Unit>()

    // Track active call listeners by communication log ID
    private val activeCalls = ConcurrentHashMap<Long, CallStateTracker>()

    enum class NumberClassification(val label: String) {
        EMERGENCY("EMERGENCY"),
        DOMESTIC("DOMESTIC"),
        INTERNATIONAL("INTERNATIONAL")
    }

    data class CommunicationAttemptOutcome(
        val allowedToLaunch: Boolean,
        val sanitizedNumber: String,
        val classification: NumberClassification,
        val communicationLogId: Long,
        val userMessage: String,
        val contactName: String = "",
        val directActionTaken: Boolean = false,
        val launchIntent: Intent? = null
    )

    data class CallStateTracker(
        val logId: Long,
        val destinationNumber: String,
        val initiatedAtMs: Long,
        val isDirectCall: Boolean = false,
        var offhookStartMs: Long = 0L,
        var isConnected: Boolean = false,
        var hasSeenNonIdleState: Boolean = false
    )

    // Flow observations
    fun observeRecentLogs(limit: Int = 100): Flow<List<CommunicationAuditEntity>> =
        dao.observeRecentCommunicationLogs(limit)

    fun observeActiveContacts(): Flow<List<CompanyContactEntity>> =
        dao.observeActiveCompanyContacts()

    fun observeAllContacts(): Flow<List<CompanyContactEntity>> =
        dao.observeAllCompanyContacts()

    fun observeContactCategories(): Flow<List<String>> =
        dao.observeContactCategories()

    fun observeItRegisteredSims(): Flow<List<ItSimRegistrationEntity>> =
        dao.observeItRegisteredSims()

    fun observeSimReplacementHistory(): Flow<List<SimReplacementRecordEntity>> =
        dao.observeSimReplacementHistory()

    fun observeTotalCommunicationLogCount(): Flow<Int> =
        dao.observeTotalCommunicationLogCount()

    init {
        registerSmsStatusReceivers()
    }

    // =========================================================================
    // SECTION 1: DESTINATION NUMBER CLASSIFICATION & SANITIZATION
    // =========================================================================

    fun classifyDestinationNumber(
        rawNumber: String,
        homeCountryDialCode: String
    ): NumberClassification {
        val cleaned = sanitizePhoneNumber(rawNumber)
        if (cleaned in EMERGENCY_NUMBERS) {
            return NumberClassification.EMERGENCY
        }

        val cleanHome = sanitizePhoneNumber(homeCountryDialCode).let {
            if (it.startsWith("+")) it else "+$it"
        }

        val normalizedE164 = when {
            cleaned.startsWith("+") -> cleaned
            cleaned.startsWith("00") && cleaned.length > 4 -> "+" + cleaned.removePrefix("00")
            cleaned.startsWith("011") && cleanHome == "+1" && cleaned.length > 5 ->
                "+" + cleaned.removePrefix("011")
            else -> null
        }

        return if (normalizedE164 != null && !normalizedE164.startsWith(cleanHome)) {
            NumberClassification.INTERNATIONAL
        } else {
            NumberClassification.DOMESTIC
        }
    }

    fun sanitizePhoneNumber(raw: String): String {
        val trimmed = raw.trim()
        val hasLeadingPlus = trimmed.startsWith("+")
        val digitsOnly = trimmed.filter { it.isDigit() || it == '*' || it == '#' }
        return if (hasLeadingPlus) "+$digitsOnly" else digitsOnly
    }

    // =========================================================================
    // SECTION 2: MULTI-ENTRY OUTBOUND CALL WORKFLOW
    // =========================================================================

    /**
     * Executes an outbound call attempt. Guarantees that EVERY individual invocation creates
     * its own distinct, non-overwriting audit record in `communication_logs` and SHA-256 chain.
     */
    suspend fun executeOutboundCall(
        rawDestination: String,
        config: PolicyConfigEntity,
        simSlotLabel: String,
        associatedLineLabel: String,
        carrierName: String,
        contactName: String = ""
    ): CommunicationAttemptOutcome {
        val sanitized = sanitizePhoneNumber(rawDestination)
        if (sanitized.length < 3) {
            return CommunicationAttemptOutcome(
                allowedToLaunch = false,
                sanitizedNumber = sanitized,
                classification = NumberClassification.DOMESTIC,
                communicationLogId = -1L,
                userMessage = "Enter a valid phone number (at least 3 digits)."
            )
        }

        val classification = classifyDestinationNumber(sanitized, config.homeCountryDialCode)
        val isEmergency = classification == NumberClassification.EMERGENCY
        val matchedContact = if (contactName.isNotBlank()) null else dao.findContactByNumber(sanitized)
        val effectiveContact = if (contactName.isNotBlank()) contactName else (matchedContact?.displayName ?: "")
        val blockedByFeature = !isEmergency && (config.isRestrictedState || !config.allowPhoneCalls)
        val blockedByInternationalRule = !isEmergency &&
            classification == NumberClassification.INTERNATIONAL &&
            !config.allowInternationalCalls
        val blockedByManualDestination = !isEmergency &&
            !config.allowManualDestinationNumbers &&
            effectiveContact.isBlank()

        val policyOutcome = when {
            blockedByFeature -> "BLOCKED_POLICY"
            blockedByInternationalRule -> "BLOCKED_INTERNATIONAL"
            blockedByManualDestination -> "BLOCKED_MANUAL_NUMBER"
            else -> "ALLOWED"
        }

        val nowMs = System.currentTimeMillis()
        val displayNameTag = if (effectiveContact.isNotBlank()) " ($effectiveContact)" else ""
        val auditSummary = "Outbound CALL to $sanitized$displayNameTag [${classification.label}] on $simSlotLabel ($carrierName) -> $policyOutcome."

        val auditSeq = auditLogManager.logEvent(
            deviceId = config.deviceId,
            eventType = if (policyOutcome == "ALLOWED") AuditLogManager.EventTypes.CALL_INITIATED else AuditLogManager.EventTypes.APPLICATION_LAUNCH_FAILED,
            summary = auditSummary,
            eventSource = "COMMUNICATIONS_HUB",
            simSlot = simSlotLabel,
            relatedService = "CALL",
            requiresItReview = classification == NumberClassification.INTERNATIONAL || blockedByManualDestination,
            isCriticalSecurityEvent = classification == NumberClassification.INTERNATIONAL || policyOutcome != "ALLOWED",
            adminIdentity = "EMPLOYEE_USER",
            eventResult = if (policyOutcome == "ALLOWED") "SUCCESS" else "BLOCKED"
        )

        // GUARANTEED NEW RECORD: UUID + auto-increment primary key
        val logId = dao.insertCommunicationLog(
            CommunicationAuditEntity(
                eventUuid = UUID.randomUUID().toString(),
                deviceId = config.deviceId,
                simSlot = simSlotLabel,
                associatedLineNumber = associatedLineLabel.ifBlank { "Unavailable (Restricted by Carrier/OS)" },
                destinationNumber = sanitized,
                contactName = effectiveContact,
                communicationType = "CALL",
                direction = "OUTGOING",
                classification = classification.label,
                initiatedAtMs = nowMs,
                terminatedAtMs = if (policyOutcome != "ALLOWED") nowMs else null,
                durationSeconds = 0L,
                carrierName = carrierName.ifBlank { "Unavailable" },
                policyOutcome = policyOutcome,
                initiationResult = if (policyOutcome == "ALLOWED") "INITIATED" else "BLOCKED",
                callOutcome = "UNKNOWN",
                submissionResult = "NOT_APPLICABLE_CALL",
                deliveryResult = "NOT_APPLICABLE_CALL",
                failureReason = if (policyOutcome != "ALLOWED") policyOutcome else "",
                syncStatus = AuditLogManager.SYNC_LOCAL_UNVERIFIED,
                linkedAuditSequence = auditSeq
            )
        )

        if (blockedByManualDestination) {
            return CommunicationAttemptOutcome(
                allowedToLaunch = false,
                sanitizedNumber = sanitized,
                classification = classification,
                communicationLogId = logId,
                contactName = effectiveContact,
                userMessage = "Blocked by IT policy: Direct dialling of unverified destination numbers is disabled. Only approved company contacts may be called."
            )
        }

        if (blockedByInternationalRule) {
            val existingAlert = dao.getActiveAlertByType("INTERNATIONAL_CALL_ATTEMPT")
            if (existingAlert == null) {
                dao.insertSecurityAlert(
                    SecurityAlertEntity(
                        alertUuid = UUID.randomUUID().toString(),
                        deviceId = config.deviceId,
                        alertType = "INTERNATIONAL_CALL_ATTEMPT",
                        severity = "CRITICAL",
                        title = "Blocked International Call ($sanitized)",
                        details = "Outbound call to international number $sanitized on $simSlotLabel was blocked by IT policy.",
                        createdAtMs = nowMs,
                        sourceAuditSequence = auditSeq
                    )
                )
            }
            return CommunicationAttemptOutcome(
                allowedToLaunch = false,
                sanitizedNumber = sanitized,
                classification = classification,
                communicationLogId = logId,
                contactName = effectiveContact,
                userMessage = "Blocked by IT policy: International calls are disabled on this device."
            )
        }

        if (blockedByFeature) {
            return CommunicationAttemptOutcome(
                allowedToLaunch = false,
                sanitizedNumber = sanitized,
                classification = classification,
                communicationLogId = logId,
                contactName = effectiveContact,
                userMessage = "Blocked by IT policy: Calling is currently disabled on this station."
            )
        }

        // Build appropriate calling Intent: ACTION_CALL if CALL_PHONE is granted, else ACTION_DIAL
        val hasCallPhone = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        // Start call duration & outcome state listener (with bounded pre-dial timeout for unstarted dials)
        observeCallProgressIfPermitted(
            logId = logId,
            destinationNumber = sanitized,
            initiatedAtMs = nowMs,
            isDirectCall = hasCallPhone
        )

        val callIntent = if (hasCallPhone) {
            Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(sanitized)}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(sanitized)}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return CommunicationAttemptOutcome(
            allowedToLaunch = true,
            sanitizedNumber = sanitized,
            classification = classification,
            communicationLogId = logId,
            contactName = effectiveContact,
            directActionTaken = hasCallPhone,
            launchIntent = callIntent,
            userMessage = "Calling $sanitized$displayNameTag (#$auditSeq)..."
        )
    }

    internal fun activeTrackedCallIds(): Set<Long> = activeCalls.keys.toSet()

    /**
     * Closes any outbound call/dial tracker that never left `CALL_STATE_IDLE` (for example when
     * `ACTION_DIAL` opened the dialer and the operator returned to ShieldKiosk without dialing).
     * Prevents abandoned dial trackers from staying registered and corrupting later unrelated calls.
     */
    fun cancelUnstartedDialTrackersOnReturn() {
        val tm = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val hasPhonePerm = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        @Suppress("DEPRECATION")
        val modemIdle = if (tm != null && hasPhonePerm) {
            runCatching { tm.callState == TelephonyManager.CALL_STATE_IDLE }.getOrDefault(true)
        } else {
            true
        }

        activeCalls.values.toList().forEach { tracker ->
            val shouldClose = synchronized(tracker) {
                !tracker.hasSeenNonIdleState && (!tracker.isDirectCall || modemIdle)
            }
            if (shouldClose) {
                closeUnstartedTracker(tracker.logId, reasonOutcome = "CANCELLED_BEFORE_DIAL")
            }
        }
    }

    /**
     * Watches radio call state (`OFFHOOK` -> `CONNECTED`, `IDLE` -> `ENDED` with duration)
     * without recording audio, updating the specific `logId` row in SQLite.
     */
    private fun observeCallProgressIfPermitted(
        logId: Long,
        destinationNumber: String,
        initiatedAtMs: Long,
        isDirectCall: Boolean
    ) {
        val hasPhonePerm = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPhonePerm) return

        val tm = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
        val tracker = CallStateTracker(
            logId = logId,
            destinationNumber = destinationNumber,
            initiatedAtMs = initiatedAtMs,
            isDirectCall = isDirectCall
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) {
                    handleCallStateTransition(tracker, state) {
                        runCatching { tm.unregisterTelephonyCallback(this) }
                    }
                }
            }
            runCatching {
                tm.registerTelephonyCallback(appContext.mainExecutor, callback)
                registerTrackerAndScheduleTimeouts(tracker) {
                    runCatching { tm.unregisterTelephonyCallback(callback) }
                }
            }
        } else {
            @Suppress("DEPRECATION")
            val listener = object : PhoneStateListener() {
                @Deprecated("Deprecated in API 31")
                override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                    handleCallStateTransition(tracker, state) {
                        @Suppress("DEPRECATION")
                        runCatching { tm.listen(this, LISTEN_NONE) }
                    }
                }
            }
            runCatching {
                @Suppress("DEPRECATION")
                tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
                registerTrackerAndScheduleTimeouts(tracker) {
                    @Suppress("DEPRECATION")
                    runCatching { tm.listen(listener, PhoneStateListener.LISTEN_NONE) }
                }
            }
        }
    }

    internal fun registerTrackerAndScheduleTimeouts(
        tracker: CallStateTracker,
        unregister: () -> Unit
    ) {
        // Close any lingering unstarted dial tracker before registering a new call so an
        // abandoned ACTION_DIAL attempt can never absorb a later call's OFFHOOK/IDLE events.
        activeCalls.values.toList().forEach { existing ->
            val unstarted = synchronized(existing) { !existing.hasSeenNonIdleState }
            if (existing.logId != tracker.logId && unstarted) {
                closeUnstartedTracker(existing.logId, reasonOutcome = "SUPERSEDED_UNSTARTED")
            }
        }

        val logId = tracker.logId
        activeCalls[logId] = tracker
        activeCallUnregisters[logId] = unregister

        activePreDialTimeoutJobs.remove(logId)?.cancel()
        activePreDialTimeoutJobs[logId] = ioScope.launch {
            delay(preDialStartTimeoutMs)
            val stillUnstarted = synchronized(tracker) { !tracker.hasSeenNonIdleState }
            if (stillUnstarted) {
                closeUnstartedTracker(logId, reasonOutcome = "NOT_STARTED", cancelPreDialJob = false)
            }
        }

        activeCallTimeoutJobs.remove(logId)?.cancel()
        activeCallTimeoutJobs[logId] = ioScope.launch {
            delay(maxCallObserveMs)
            cleanupTrackerResources(logId, cancelMaxObserveJob = false)
        }
    }

    private fun closeUnstartedTracker(
        logId: Long,
        reasonOutcome: String,
        cancelPreDialJob: Boolean = true
    ) {
        val tracker = activeCalls[logId] ?: return
        val removed = synchronized(tracker) {
            if (tracker.hasSeenNonIdleState) return
            activeCalls.remove(logId)
        } ?: return

        cleanupTrackerResources(removed.logId, cancelPreDialJob = cancelPreDialJob)
        val endMs = System.currentTimeMillis()
        ioScope.launch {
            dao.updateCallCompletionMetadata(
                id = removed.logId,
                terminatedAtMs = endMs,
                durationSeconds = 0L,
                initiationResult = "CANCELLED_BEFORE_DIAL",
                callOutcome = reasonOutcome
            )
        }
    }

    private fun cleanupTrackerResources(
        logId: Long,
        cancelPreDialJob: Boolean = true,
        cancelMaxObserveJob: Boolean = true
    ) {
        activeCalls.remove(logId)
        val preDialJob = activePreDialTimeoutJobs.remove(logId)
        if (cancelPreDialJob) preDialJob?.cancel()
        val maxJob = activeCallTimeoutJobs.remove(logId)
        if (cancelMaxObserveJob) maxJob?.cancel()
        activeCallUnregisters.remove(logId)?.invoke()
    }

    internal fun handleCallStateTransition(
        tracker: CallStateTracker,
        state: Int,
        onComplete: () -> Unit
    ) {
        when (state) {
            TelephonyManager.CALL_STATE_RINGING -> {
                synchronized(tracker) {
                    tracker.hasSeenNonIdleState = true
                }
                activePreDialTimeoutJobs.remove(tracker.logId)?.cancel()
            }
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                val shouldMarkConnected = synchronized(tracker) {
                    tracker.hasSeenNonIdleState = true
                    if (tracker.offhookStartMs == 0L) {
                        tracker.offhookStartMs = System.currentTimeMillis()
                        tracker.isConnected = true
                        true
                    } else {
                        false
                    }
                }
                activePreDialTimeoutJobs.remove(tracker.logId)?.cancel()
                if (shouldMarkConnected) {
                    ioScope.launch {
                        dao.updateCallCompletionMetadata(
                            id = tracker.logId,
                            terminatedAtMs = null,
                            durationSeconds = 0L,
                            initiationResult = "CONNECTED",
                            callOutcome = "ANSWERED"
                        )
                    }
                }
            }
            TelephonyManager.CALL_STATE_IDLE -> {
                // Android delivers an initial sticky CALL_STATE_IDLE immediately upon registering
                // a TelephonyCallback / PhoneStateListener before the call even begins dialing!
                // Ignore that initial IDLE until the modem has entered RINGING or OFFHOOK.
                val completionSnapshot = synchronized(tracker) {
                    if (!tracker.hasSeenNonIdleState) {
                        return
                    }
                    Pair(tracker.offhookStartMs, tracker.isConnected)
                }
                val endMs = System.currentTimeMillis()
                val durSec = if (completionSnapshot.first > 0L) {
                    ((endMs - completionSnapshot.first) / 1000L).coerceAtLeast(1L)
                } else 0L

                val outcome = if (completionSnapshot.second) "ANSWERED" else "UNANSWERED_OR_CANCELLED"
                ioScope.launch {
                    dao.updateCallCompletionMetadata(
                        id = tracker.logId,
                        terminatedAtMs = endMs,
                        durationSeconds = durSec,
                        initiationResult = "ENDED",
                        callOutcome = outcome
                    )
                }
                activeCalls.remove(tracker.logId)
                activePreDialTimeoutJobs.remove(tracker.logId)?.cancel()
                activeCallTimeoutJobs.remove(tracker.logId)?.cancel()
                activeCallUnregisters.remove(tracker.logId)
                onComplete()
            }
        }
    }

    // =========================================================================
    // SECTION 3: MULTI-ENTRY OUTBOUND SMS WORKFLOW & DELIVERY TRACKING
    // =========================================================================

    /**
     * Executes an outbound SMS attempt. Guarantees that EVERY individual invocation creates
     * its own distinct, non-overwriting audit record in `communication_logs`.
     */
    suspend fun executeOutboundSms(
        rawDestination: String,
        messageBody: String,
        config: PolicyConfigEntity,
        simSlotLabel: String,
        associatedLineLabel: String,
        carrierName: String,
        contactName: String = ""
    ): CommunicationAttemptOutcome {
        val sanitized = sanitizePhoneNumber(rawDestination)
        if (sanitized.length < 3) {
            return CommunicationAttemptOutcome(
                allowedToLaunch = false,
                sanitizedNumber = sanitized,
                classification = NumberClassification.DOMESTIC,
                communicationLogId = -1L,
                userMessage = "Enter a valid recipient phone number."
            )
        }

        if (messageBody.isBlank()) {
            return CommunicationAttemptOutcome(
                allowedToLaunch = false,
                sanitizedNumber = sanitized,
                classification = NumberClassification.DOMESTIC,
                communicationLogId = -1L,
                userMessage = "Enter a message before sending."
            )
        }

        val classification = classifyDestinationNumber(sanitized, config.homeCountryDialCode)
        val isEmergency = classification == NumberClassification.EMERGENCY
        val matchedContact = if (contactName.isNotBlank()) null else dao.findContactByNumber(sanitized)
        val effectiveContact = if (contactName.isNotBlank()) contactName else (matchedContact?.displayName ?: "")
        val blockedByFeature = !isEmergency && (config.isRestrictedState || !config.allowSmsMessaging)
        val blockedByInternationalRule = !isEmergency &&
            classification == NumberClassification.INTERNATIONAL &&
            !config.allowInternationalCalls
        val blockedByManualDestination = !isEmergency &&
            !config.allowManualDestinationNumbers &&
            effectiveContact.isBlank()

        val policyOutcome = when {
            blockedByFeature -> "BLOCKED_POLICY"
            blockedByInternationalRule -> "BLOCKED_INTERNATIONAL"
            blockedByManualDestination -> "BLOCKED_MANUAL_NUMBER"
            else -> "ALLOWED"
        }

        val nowMs = System.currentTimeMillis()
        val displayNameTag = if (effectiveContact.isNotBlank()) " ($effectiveContact)" else ""
        val auditSummary = "Outbound SMS to $sanitized$displayNameTag [${classification.label}] on $simSlotLabel ($carrierName) -> $policyOutcome."

        val auditSeq = auditLogManager.logEvent(
            deviceId = config.deviceId,
            eventType = if (policyOutcome == "ALLOWED") AuditLogManager.EventTypes.SMS_SUBMITTED else AuditLogManager.EventTypes.APPLICATION_LAUNCH_FAILED,
            summary = auditSummary,
            eventSource = "COMMUNICATIONS_HUB",
            simSlot = simSlotLabel,
            relatedService = "SMS",
            requiresItReview = classification == NumberClassification.INTERNATIONAL || blockedByManualDestination,
            isCriticalSecurityEvent = classification == NumberClassification.INTERNATIONAL || policyOutcome != "ALLOWED",
            adminIdentity = "EMPLOYEE_USER",
            eventResult = if (policyOutcome == "ALLOWED") "SUCCESS" else "BLOCKED"
        )

        val logId = dao.insertCommunicationLog(
            CommunicationAuditEntity(
                eventUuid = UUID.randomUUID().toString(),
                deviceId = config.deviceId,
                simSlot = simSlotLabel,
                associatedLineNumber = associatedLineLabel.ifBlank { "Unavailable" },
                destinationNumber = sanitized,
                contactName = effectiveContact,
                communicationType = "SMS",
                direction = "OUTGOING",
                classification = classification.label,
                initiatedAtMs = nowMs,
                terminatedAtMs = nowMs,
                durationSeconds = 0L,
                carrierName = carrierName.ifBlank { "Unavailable" },
                policyOutcome = policyOutcome,
                initiationResult = if (policyOutcome == "ALLOWED") "SENDING" else "BLOCKED",
                callOutcome = "NOT_APPLICABLE_SMS",
                submissionResult = if (policyOutcome == "ALLOWED") "SENDING" else "BLOCKED",
                deliveryResult = "DELIVERY_PENDING",
                failureReason = if (policyOutcome != "ALLOWED") policyOutcome else "",
                syncStatus = AuditLogManager.SYNC_LOCAL_UNVERIFIED,
                linkedAuditSequence = auditSeq
            )
        )

        if (blockedByManualDestination) {
            return CommunicationAttemptOutcome(
                allowedToLaunch = false,
                sanitizedNumber = sanitized,
                classification = classification,
                communicationLogId = logId,
                contactName = effectiveContact,
                userMessage = "Blocked by IT policy: Messaging unverified destination numbers is disabled. Only approved company contacts may be messaged."
            )
        }

        if (blockedByInternationalRule || blockedByFeature) {
            val msg = if (blockedByInternationalRule) {
                "Blocked by IT policy: International SMS is disabled."
            } else {
                "Blocked by IT policy: Messaging is currently disabled on this station."
            }
            return CommunicationAttemptOutcome(
                allowedToLaunch = false,
                sanitizedNumber = sanitized,
                classification = classification,
                communicationLogId = logId,
                contactName = effectiveContact,
                userMessage = msg
            )
        }

        // Direct SMS Sending if SEND_SMS permission is granted
        val hasSendSms = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED

        return if (hasSendSms) {
            dispatchDirectSms(logId, sanitized, messageBody)
            CommunicationAttemptOutcome(
                allowedToLaunch = true,
                sanitizedNumber = sanitized,
                classification = classification,
                communicationLogId = logId,
                contactName = effectiveContact,
                directActionTaken = true,
                launchIntent = null,
                userMessage = "Submitting SMS to $sanitized$displayNameTag..."
            )
        } else {
            // Fallback: Compose Intent to default SMS handler
            val composeIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(sanitized)}"))
                .putExtra("sms_body", messageBody)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            CommunicationAttemptOutcome(
                allowedToLaunch = true,
                sanitizedNumber = sanitized,
                classification = classification,
                communicationLogId = logId,
                contactName = effectiveContact,
                directActionTaken = false,
                launchIntent = composeIntent,
                userMessage = "Opening managed SMS composer for $sanitized..."
            )
        }
    }

    private fun dispatchDirectSms(logId: Long, destinationNumber: String, messageBody: String) {
        val sentIntent = PendingIntent.getBroadcast(
            appContext,
            logId.toInt(),
            Intent(ACTION_SMS_SENT).apply {
                putExtra(EXTRA_LOG_ID, logId)
                putExtra(EXTRA_DESTINATION, destinationNumber)
                setPackage(appContext.packageName)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val deliveryIntent = PendingIntent.getBroadcast(
            appContext,
            logId.toInt(),
            Intent(ACTION_SMS_DELIVERED).apply {
                putExtra(EXTRA_LOG_ID, logId)
                putExtra(EXTRA_DESTINATION, destinationNumber)
                setPackage(appContext.packageName)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContext.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }

        runCatching {
            val parts = smsManager.divideMessage(messageBody)
            if (parts.size > 1) {
                val sentList = ArrayList<PendingIntent>().apply { repeat(parts.size) { add(sentIntent) } }
                val delList = ArrayList<PendingIntent>().apply { repeat(parts.size) { add(deliveryIntent) } }
                smsManager.sendMultipartTextMessage(destinationNumber, null, parts, sentList, delList)
            } else {
                smsManager.sendTextMessage(destinationNumber, null, messageBody, sentIntent, deliveryIntent)
            }
        }.onFailure { err ->
            ioScope.launch {
                dao.updateSmsStatusMetadata(
                    id = logId,
                    submissionResult = "FAILED",
                    deliveryResult = "DELIVERY_UNAVAILABLE",
                    failureReason = err.message ?: "SmsManager exception",
                    confirmationAtMs = System.currentTimeMillis()
                )
            }
        }
    }

    private fun registerSmsStatusReceivers() {
        val sentReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val logId = intent?.getLongExtra(EXTRA_LOG_ID, -1L) ?: return
                if (logId <= 0L) return
                val now = System.currentTimeMillis()
                val rc = resultCode
                val pending = goAsync()

                val (submissionResult, failure) = when (rc) {
                    Activity.RESULT_OK -> "SUBMITTED" to ""
                    SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "FAILED" to "Generic carrier/radio failure"
                    SmsManager.RESULT_ERROR_NO_SERVICE -> "FAILED" to "No cellular service"
                    SmsManager.RESULT_ERROR_NULL_PDU -> "FAILED" to "Null PDU"
                    SmsManager.RESULT_ERROR_RADIO_OFF -> "FAILED" to "Radio off (Airplane mode)"
                    else -> "FAILED" to "Result code: $rc"
                }

                ioScope.launch {
                    try {
                        dao.updateSmsStatusMetadata(
                            id = logId,
                            submissionResult = submissionResult,
                            deliveryResult = if (submissionResult == "SUBMITTED") "DELIVERY_PENDING" else "DELIVERY_FAILED",
                            failureReason = failure,
                            confirmationAtMs = now
                        )
                    } finally {
                        runCatching { pending?.finish() }
                    }
                }
            }
        }

        val deliveryReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val logId = intent?.getLongExtra(EXTRA_LOG_ID, -1L) ?: return
                if (logId <= 0L) return
                val now = System.currentTimeMillis()
                val rc = resultCode
                val pending = goAsync()

                val deliveryStatus = if (rc == Activity.RESULT_OK) {
                    "DELIVERY_CONFIRMED"
                } else {
                    "DELIVERY_FAILED"
                }

                ioScope.launch {
                    try {
                        dao.updateSmsStatusMetadata(
                            id = logId,
                            submissionResult = "SUBMITTED",
                            deliveryResult = deliveryStatus,
                            failureReason = if (rc == Activity.RESULT_OK) "" else "Carrier reported delivery failed",
                            confirmationAtMs = now
                        )
                    } finally {
                        runCatching { pending?.finish() }
                    }
                }
            }
        }

        ContextCompat.registerReceiver(
            appContext,
            sentReceiver,
            IntentFilter(ACTION_SMS_SENT),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            appContext,
            deliveryReceiver,
            IntentFilter(ACTION_SMS_DELIVERED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    // =========================================================================
    // SECTION 4: IT-MANAGED COMPANY CONTACT DIRECTORY CRUD
    // =========================================================================

    suspend fun addCompanyContact(
        displayName: String,
        primaryNumber: String,
        secondaryNumber: String = "",
        category: String = "General",
        departmentOrRole: String = "",
        notes: String = "",
        adminIdentity: String,
        deviceId: String
    ): Result<Long> {
        val cleanName = displayName.trim()
        val cleanPrimary = sanitizePhoneNumber(primaryNumber)
        if (cleanName.isBlank() || cleanPrimary.length < 3) {
            return Result.failure(IllegalArgumentException("Provide a valid contact name and phone number."))
        }

        val now = System.currentTimeMillis()
        val contact = CompanyContactEntity(
            contactUuid = UUID.randomUUID().toString(),
            displayName = cleanName,
            primaryNumber = cleanPrimary,
            secondaryNumber = sanitizePhoneNumber(secondaryNumber),
            category = category.trim().ifBlank { "General" },
            departmentOrRole = departmentOrRole.trim(),
            notes = notes.trim(),
            isActive = true,
            createdAtMs = now,
            updatedAtMs = now,
            createdByAdmin = adminIdentity,
            updatedByAdmin = adminIdentity
        )
        val id = dao.insertCompanyContact(contact)

        auditLogManager.logEvent(
            deviceId = deviceId,
            eventType = AuditLogManager.EventTypes.CONTACT_ADDED,
            summary = "Contact added: $cleanName ($cleanPrimary, Category: ${contact.category}) by $adminIdentity.",
            eventSource = "ADMIN_CONSOLE",
            adminIdentity = adminIdentity,
            eventResult = "SUCCESS"
        )
        return Result.success(id)
    }

    suspend fun updateCompanyContact(
        contact: CompanyContactEntity,
        adminIdentity: String,
        deviceId: String
    ): Result<Unit> {
        val cleanName = contact.displayName.trim()
        val cleanPrimary = sanitizePhoneNumber(contact.primaryNumber)
        if (cleanName.isBlank() || cleanPrimary.length < 3) {
            return Result.failure(IllegalArgumentException("Contact name and phone number cannot be blank."))
        }

        val updated = contact.copy(
            displayName = cleanName,
            primaryNumber = cleanPrimary,
            secondaryNumber = sanitizePhoneNumber(contact.secondaryNumber),
            category = contact.category.trim().ifBlank { "General" },
            departmentOrRole = contact.departmentOrRole.trim(),
            notes = contact.notes.trim(),
            updatedAtMs = System.currentTimeMillis(),
            updatedByAdmin = adminIdentity
        )
        dao.updateCompanyContact(updated)

        auditLogManager.logEvent(
            deviceId = deviceId,
            eventType = AuditLogManager.EventTypes.CONTACT_EDITED,
            summary = "Contact updated: $cleanName ($cleanPrimary) by $adminIdentity.",
            eventSource = "ADMIN_CONSOLE",
            adminIdentity = adminIdentity,
            eventResult = "SUCCESS"
        )
        return Result.success(Unit)
    }

    suspend fun setContactActiveStatus(
        contactId: Long,
        isActive: Boolean,
        adminIdentity: String,
        deviceId: String
    ): Result<Unit> {
        val contact = dao.getCompanyContactById(contactId) ?: return Result.failure(NoSuchElementException("Contact not found."))
        val now = System.currentTimeMillis()
        dao.setContactActiveStatus(contactId, isActive, now, adminIdentity)

        val actionTag = if (isActive) "Activated" else "Deactivated"
        auditLogManager.logEvent(
            deviceId = deviceId,
            eventType = AuditLogManager.EventTypes.CONTACT_STATUS_CHANGED,
            summary = "Contact $actionTag: ${contact.displayName} (${contact.primaryNumber}) by $adminIdentity.",
            eventSource = "ADMIN_CONSOLE",
            adminIdentity = adminIdentity,
            eventResult = "SUCCESS"
        )
        return Result.success(Unit)
    }

    suspend fun deleteContactHard(
        contactId: Long,
        adminIdentity: String,
        deviceId: String
    ): Result<Unit> {
        val contact = dao.getCompanyContactById(contactId) ?: return Result.failure(NoSuchElementException("Contact not found."))
        dao.deleteCompanyContactHard(contactId)

        auditLogManager.logEvent(
            deviceId = deviceId,
            eventType = AuditLogManager.EventTypes.CONTACT_DELETED,
            summary = "Contact permanently deleted: ${contact.displayName} (${contact.primaryNumber}) by $adminIdentity.",
            eventSource = "ADMIN_CONSOLE",
            adminIdentity = adminIdentity,
            eventResult = "SUCCESS"
        )
        return Result.success(Unit)
    }

    // =========================================================================
    // SECTION 5: AUTHENTICATED IT SIM REGISTRATION (DISTINGUISH FROM DIALED)
    // =========================================================================

    suspend fun registerItCompanySimNumber(
        slotIndex: Int,
        slotLabel: String,
        registeredNumber: String,
        adminIdentity: String,
        notes: String = "",
        deviceId: String,
        iccid: String = "",
        carrier: String = "",
        status: String = "ACTIVE",
        replacementReason: String = "",
        oldSimStatus: String = ""
    ): Result<Long> {
        val cleanNumber = sanitizePhoneNumber(registeredNumber)
        if (cleanNumber.length < 3) {
            return Result.failure(IllegalArgumentException("Enter a valid registered company phone number."))
        }

        val now = System.currentTimeMillis()
        val previousSim = dao.getItRegisteredSimBySlot(slotIndex)
        val cleanIccid = iccid.trim()
        val cleanCarrier = carrier.trim()
        val cleanReason = replacementReason.trim()

        // Decide whether this save is a physical SIM replacement based on actual SIM identity
        // changes or an explicit replacement reason/status—never on `oldSimStatus` alone (which
        // is metadata used only after replacement is confirmed).
        val isReplacement = previousSim != null && (
            previousSim.registeredNumber != cleanNumber ||
            (cleanIccid.isNotBlank() && previousSim.iccid.isNotBlank() && previousSim.iccid != cleanIccid) ||
            cleanReason.isNotBlank() ||
            status == "REPLACED"
        )

        if (isReplacement) {
            val resolvedOldStatus = oldSimStatus.trim().ifBlank {
                if (status == "REPLACED") "REPLACED" else previousSim.status
            }
            val replacementRecord = SimReplacementRecordEntity(
                replacementUuid = UUID.randomUUID().toString(),
                deviceId = deviceId,
                slotIndex = slotIndex,
                slotLabel = slotLabel,
                oldPhoneNumber = previousSim.registeredNumber,
                oldIccid = previousSim.iccid,
                oldCarrier = previousSim.carrier,
                oldSimStatus = resolvedOldStatus,
                newPhoneNumber = cleanNumber,
                newIccid = cleanIccid,
                newCarrier = cleanCarrier,
                reason = cleanReason.ifBlank { "SIM card replacement by IT" },
                adminIdentity = adminIdentity,
                replacedAtMs = now,
                notes = notes.trim()
            )
            dao.insertSimReplacementRecord(replacementRecord)
        }

        val entry = ItSimRegistrationEntity(
            id = previousSim?.id ?: 0L,
            slotIndex = slotIndex,
            slotLabel = slotLabel,
            registeredNumber = cleanNumber,
            registeredByAdmin = adminIdentity,
            registeredAtMs = previousSim?.registeredAtMs ?: now,
            verificationStatus = "VERIFIED_BY_IT",
            lastVerifiedAtMs = now,
            notes = notes.trim(),
            iccid = iccid.trim(),
            carrier = carrier.trim(),
            status = status
        )
        val id = dao.saveItRegisteredSim(entry)

        val eventType = if (isReplacement) "SIM_REPLACEMENT_RECORDED" else AuditLogManager.EventTypes.IT_SIM_REGISTERED
        val summaryText = if (isReplacement) {
            "IT recorded SIM replacement on $slotLabel: Old [${previousSim?.registeredNumber}], New [$cleanNumber, ICCID: $iccid] (Reason: ${replacementReason.ifBlank { "Replaced" }}, Admin: $adminIdentity)."
        } else {
            "IT registered company SIM on $slotLabel: $cleanNumber, ICCID: $iccid (Status: $status, Verified by $adminIdentity)."
        }

        auditLogManager.logEvent(
            deviceId = deviceId,
            eventType = eventType,
            summary = summaryText,
            eventSource = "ADMIN_CONSOLE",
            simSlot = slotLabel,
            adminIdentity = adminIdentity,
            eventResult = "SUCCESS"
        )
        return Result.success(id)
    }

    companion object {
        const val DEFAULT_PRE_DIAL_START_TIMEOUT_MS = 45_000L // 45s bounded pre-dial timeout for unstarted dials
        private const val MAX_CALL_OBSERVE_MS = 2 * 60 * 60 * 1000L // 2h auto-unregister safety
        private val EMERGENCY_NUMBERS = setOf("911", "112", "999", "000", "10111", "10177")

        private const val ACTION_SMS_SENT = "com.example.shieldkiosk.SMS_SENT"
        private const val ACTION_SMS_DELIVERED = "com.example.shieldkiosk.SMS_DELIVERED"
        private const val EXTRA_LOG_ID = "extra_log_id"
        private const val EXTRA_DESTINATION = "extra_destination"

        const val DELETED_RECORDS_TECHNICAL_DISCLOSURE =
            "Why Deleted System Call/SMS Logs Cannot Be Detected Directly: Android OS sandboxes the system Call Log and SMS database and does not emit tamper-proof 'row deleted' events to enterprise kiosk apps (and Google Play restricts READ_CALL_LOG / READ_SMS). Instead, ShieldKiosk records outbound numbers, SIM slot, and Domestic/International classification BEFORE opening the Dialer/SMS app—so deleting a call inside Android's Phone app CANNOT erase ShieldKiosk's ledger! To audit unexpected charges (e.g., a $300 international bill), compare this ledger's SIM slot and timestamps with your carrier's official monthly Call Detail Record (CDR) bill."
    }
}
