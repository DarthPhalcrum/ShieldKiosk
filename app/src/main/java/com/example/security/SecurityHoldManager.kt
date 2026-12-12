package com.example.security

import android.content.Context
import com.example.audit.AuditLogManager
import com.example.data.KioskDao
import com.example.data.PolicyConfigEntity
import com.example.data.SecurityHoldEntity
import com.example.policy.KioskPolicyManager
import java.util.UUID
import kotlinx.coroutines.flow.Flow

/**
 * WHAT THIS CLASS DOES (EXPLAINED FOR A BEGINNER):
 * Imagine a security turnstile at a company warehouse. Normally, employees walk through freely to
 * use their approved daily work tools. However, if the IT Administrator turns ON an automatic
 * Security Hold rule (for example, *"Hold device if the company SIM card is removed"*), then the
 * instant a SIM removal is detected, `SecurityHoldManager` lowers a bright red **"DEVICE SECURITY
 * HOLD"** gate across the screen!
 *
 * CRITICAL SAFETY & POLICY RULES (SECTION 3):
 * 1. **All Triggers Default to OFF**: By default, SIM/data events create IT alerts WITHOUT locking
 *    the employee out, unless IT explicitly enables automatic holds in Security Settings.
 * 2. **Survives Restarts & Reboots**: Active holds are saved in SQLite (`security_holds`), so
 *    closing the app or restarting the phone keeps the Security Hold screen active.
 * 3. **Never Forces Disabled POS Shield Layer 3**: Activating a Security Hold applies `isRestrictedState`
 *    and supported Device Owner user restrictions, **WITHOUT** ever turning on POS Shield Layer 3
 *    (`posLayer3LockTaskEnabled`) if IT configured Layer 3 as OFF!
 * 4. **Authenticated IT Review & Release**: Only an authenticated IT Administrator (using their
 *    Passphrase or Emergency Offline Recovery Key) can acknowledge the incident and either
 *    **Release Hold to Normal Kiosk** or **Keep Restricted Mode Active**, logging the administrator's
 *    identity, timestamp, and written reason in the SHA-256 audit chain.
 */
class SecurityHoldManager(
    private val context: Context,
    private val dao: KioskDao,
    private val auditLogManager: AuditLogManager,
    private val adminAuthManager: AdminAuthenticationManager,
    private val policyManager: KioskPolicyManager
) {

    enum class HoldTriggerCategory {
        SIM_REMOVAL,
        SIM_REPLACEMENT,
        DATA_THRESHOLD,
        UNAPPROVED_APP,
        OTHER_SECURITY_EVENT
    }

    data class HoldReleaseResult(
        val success: Boolean,
        val message: String,
        val rotatedRecoveryKey: String? = null
    )

    fun observeActiveHold(): Flow<SecurityHoldEntity?> = dao.observeActiveSecurityHold()

    suspend fun getActiveHoldOnce(): SecurityHoldEntity? = dao.getActiveSecurityHoldOnce()

    /**
     * Checks whether the IT Administrator enabled automatic Security Holds for `category` in
     * `PolicyConfigEntity`. If enabled (and the device is not retired or in maintenance mode),
     * activates and persists a `SecurityHoldEntity`.
     */
    suspend fun evaluateAndTriggerHoldIfConfigured(
        category: HoldTriggerCategory,
        eventType: String,
        publicReasonHeadline: String,
        simSlotLabel: String = "SYSTEM_WIDE",
        internalDetails: String,
        sourceAuditSequence: Long
    ): SecurityHoldEntity? {
        val config = dao.getPolicyConfigOnce() ?: PolicyConfigEntity()
        if (config.isDeviceRetired || config.isMaintenanceMode) {
            return null
        }

        val shouldHold = when (category) {
            HoldTriggerCategory.SIM_REMOVAL -> config.holdOnSimRemoval
            HoldTriggerCategory.SIM_REPLACEMENT -> config.holdOnSimReplacement
            HoldTriggerCategory.DATA_THRESHOLD -> config.holdOnDataThreshold
            HoldTriggerCategory.UNAPPROVED_APP -> config.holdOnUnapprovedApp
            HoldTriggerCategory.OTHER_SECURITY_EVENT -> config.holdOnOtherSecurityEvents
        }

        if (!shouldHold) return null

        // Avoid stacking duplicate active holds; keep earliest active hold until IT reviews it
        val existingActive = dao.getActiveSecurityHoldOnce()
        if (existingActive != null) {
            return existingActive
        }

        val nowMs = System.currentTimeMillis()
        val holdSeq = auditLogManager.logEvent(
            deviceId = config.deviceId,
            eventType = AuditLogManager.EventTypes.SECURITY_HOLD_ACTIVATED,
            summary = "DEVICE SECURITY HOLD activated by policy [$eventType] on $simSlotLabel. Public reason: '$publicReasonHeadline'. Details: $internalDetails",
            eventSource = "SECURITY_HOLD_ENGINE",
            simSlot = simSlotLabel,
            relatedService = "SecurityHoldManager",
            requiresItReview = true,
            isCriticalSecurityEvent = true,
            adminIdentity = "SYSTEM_POLICY",
            eventResult = "SUCCESS"
        )

        val entity = SecurityHoldEntity(
            holdUuid = UUID.randomUUID().toString(),
            deviceId = config.deviceId,
            triggerEventType = eventType,
            publicReasonHeadline = publicReasonHeadline,
            simSlotLabel = simSlotLabel,
            internalIncidentDetails = internalDetails,
            triggeredAtMs = nowMs,
            isActive = true,
            sourceAuditSequence = if (sourceAuditSequence > 0L) sourceAuditSequence else holdSeq
        )
        val newId = dao.insertSecurityHold(entity)

        // Restrict optional employee functions while preserving POS Shield Layer 1/2/3 switches!
        val heldConfig = config.copy(
            isRestrictedState = true,
            updatedAtMs = nowMs
        )
        dao.savePolicyConfig(heldConfig)
        policyManager.applyEnterprisePolicies(heldConfig)

        return entity.copy(id = newId)
    }

    /**
     * Step-by-step IT Passphrase Release Workflow (Section 3.5):
     * 1. Verifies IT Admin Passphrase (or Emergency Recovery Key when `useRecoveryKey == true`).
     * 2. Requires explicit incident acknowledgement (`acknowledgedIncident == true`) and non-blank
     *    release reason/comments.
     * 3. Applies IT's chosen decision:
     *    - `keepRestrictedMode = false` -> Releases Security Hold AND clears `isRestrictedState`
     *      (restoring configured POS Shield layers WITHOUT enabling Layer 3 if Layer 3 is OFF!).
     *    - `keepRestrictedMode = true` -> Dismisses the blocking Hold gate while keeping the device
     *      in IT `isRestrictedState` for continued investigation.
     * 4. Appends a permanent SHA-256 audit log entry recording Admin Identity, Timestamp, and Reason.
     */
    suspend fun reviewAndReleaseHold(
        adminIdentityInput: String,
        passphraseOrRecoveryKey: String,
        newPassphraseIfRecovery: String = "",
        useRecoveryKey: Boolean = false,
        acknowledgedIncident: Boolean,
        keepRestrictedMode: Boolean,
        releaseCommentsInput: String
    ): HoldReleaseResult {
        val activeHold = dao.getActiveSecurityHoldOnce()
            ?: return HoldReleaseResult(false, "No active Security Hold found.")
        val config = dao.getPolicyConfigOnce() ?: PolicyConfigEntity()
        val cleanActor = adminIdentityInput.trim().ifBlank { "IT_ADMIN" }.take(32)
        val cleanComments = releaseCommentsInput.trim()

        if (!acknowledgedIncident) {
            return HoldReleaseResult(
                success = false,
                message = "Please check the box acknowledging the security incident details before releasing."
            )
        }
        if (cleanComments.length < 4) {
            return HoldReleaseResult(
                success = false,
                message = "Enter a brief IT release reason or investigation comment (4+ characters)."
            )
        }

        var rotatedKey: String? = null
        if (useRecoveryKey) {
            val recResult = adminAuthManager.resetPassphraseWithRecoveryKey(
                providedRecoveryKey = passphraseOrRecoveryKey,
                newPassphrase = newPassphraseIfRecovery
            )
            if (!recResult.success) {
                auditLogManager.logEvent(
                    deviceId = config.deviceId,
                    eventType = AuditLogManager.EventTypes.ADMIN_RECOVERY_REQUESTED,
                    summary = "Failed Recovery Key attempt on Security Hold screen: ${recResult.errorMessage}",
                    eventSource = "SECURITY_HOLD_SCREEN",
                    requiresItReview = true,
                    adminIdentity = cleanActor,
                    eventResult = "FAILED"
                )
                return HoldReleaseResult(
                    success = false,
                    message = recResult.errorMessage ?: "Invalid Recovery Key or new passphrase."
                )
            }
            rotatedKey = recResult.generatedRecoveryKey
        } else {
            when (val auth = adminAuthManager.verifyAdminPassphrase(passphraseOrRecoveryKey)) {
                is AdminAuthenticationManager.AuthAttemptResult.Authenticated -> Unit
                is AdminAuthenticationManager.AuthAttemptResult.InvalidCredentials -> {
                    auditLogManager.logEvent(
                        deviceId = config.deviceId,
                        eventType = "SECURITY_HOLD_AUTH_FAILED",
                        summary = "Invalid IT passphrase attempt #${auth.failedAttempts} on Security Hold screen.",
                        eventSource = "SECURITY_HOLD_SCREEN",
                        requiresItReview = true,
                        adminIdentity = cleanActor,
                        eventResult = "FAILED"
                    )
                    return HoldReleaseResult(
                        success = false,
                        message = "Incorrect IT Admin passphrase (attempt #${auth.failedAttempts})."
                    )
                }
                is AdminAuthenticationManager.AuthAttemptResult.LockedOut -> {
                    return HoldReleaseResult(
                        success = false,
                        message = "Too many failed attempts. Wait ${auth.remainingSeconds}s or use your Offline Recovery Key."
                    )
                }
            }
        }

        val nowMs = System.currentTimeMillis()
        val decisionCode = if (keepRestrictedMode) {
            "KEPT_RESTRICTED"
        } else {
            "RELEASED_TO_NORMAL_KIOSK"
        }
        val auditType = if (keepRestrictedMode) {
            AuditLogManager.EventTypes.SECURITY_HOLD_KEPT_RESTRICTED
        } else {
            AuditLogManager.EventTypes.SECURITY_HOLD_RELEASED
        }

        val releaseAuditSeq = auditLogManager.logEvent(
            deviceId = config.deviceId,
            eventType = auditType,
            summary = "Security Hold [${activeHold.triggerEventType}] reviewed by $cleanActor -> Decision=$decisionCode | Comments: $cleanComments",
            eventSource = "SECURITY_HOLD_REVIEW",
            simSlot = activeHold.simSlotLabel,
            relatedService = "SecurityHoldManager",
            requiresItReview = keepRestrictedMode,
            isCriticalSecurityEvent = true,
            adminIdentity = cleanActor,
            eventResult = "SUCCESS"
        )

        dao.releaseActiveSecurityHolds(
            releasedAtMs = nowMs,
            releasedByAdmin = cleanActor,
            decision = decisionCode,
            comments = cleanComments,
            releaseAuditSeq = releaseAuditSeq
        )

        val updatedConfig = config.copy(
            isRestrictedState = keepRestrictedMode,
            kioskOperatingState = policyManager.resolveOperatingState(
                config.copy(isRestrictedState = keepRestrictedMode)
            ),
            updatedAtMs = nowMs
        )
        dao.savePolicyConfig(updatedConfig)
        policyManager.applyEnterprisePolicies(updatedConfig)

        val msg = if (keepRestrictedMode) {
            "Hold acknowledged by $cleanActor. Device kept in IT Restricted Mode."
        } else {
            "Security Hold released by $cleanActor. Restored normal configured kiosk access."
        }
        return HoldReleaseResult(
            success = true,
            message = msg,
            rotatedRecoveryKey = rotatedKey
        )
    }
}
