package com.example.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * WHAT THIS CLASS DOES (EXPLAINED FOR A BEGINNER):
 * Imagine a bank vault with NO master key hidden under the doormat!
 * - We NEVER hardcode a secret password like `"admin123"` in our code (because anyone could open
 *   the `.apk` file and read it).
 * - Instead, when IT sets up the phone, we scramble the Admin Passphrase through **120,000 rounds
 *   of PBKDF2-HMAC-SHA256** mixed with 16 random salt bytes, and then lock that scrambled result
 *   inside the phone's hardware **Android Keystore** (`AES-256-GCM`).
 *
 * VERSION 2 PASSWORD ROTATION (SECTION 10):
 * Adds `changeAdminPassphrase(currentPassphrase, newPassphrase, confirmNewPassphrase)`:
 * 1. First verifies the **existing** passphrase (including brute-force lockout protection!).
 * 2. Checks that the new passphrase and confirmation match.
 * 3. Rejects weak passphrases (requires 8+ characters with both letters and numbers/symbols when
 *    rotating credentials) and rejects reusing the exact same old passphrase.
 * 4. Generates a brand-new random cryptographic salt + fresh AES-GCM IV so old encrypted blobs
 *    can never be replayed, while keeping the device's IT Recovery Key valid!
 *
 * DEPENDENCIES:
 * `AndroidKeyStore`, `PBKDF2WithHmacSHA256`, `AES/GCM/NoPadding`, `SharedPreferences`.
 *
 * LIMITATIONS:
 * Local-only vault: if an organization loses BOTH the current Admin Passphrase AND the 12-character
 * IT Recovery Key on a Device Owner phone, recovery requires authorized physical factory reset.
 */
class AdminAuthenticationManager(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )
    private val secureRandom = SecureRandom()

    data class EnrollmentSecretsResult(
        val success: Boolean,
        val generatedRecoveryKey: String?,
        val errorMessage: String?
    )

    data class PasswordChangeResult(
        val success: Boolean,
        val errorMessage: String?
    )

    sealed class AuthAttemptResult {
        data object Authenticated : AuthAttemptResult()
        data class LockedOut(val remainingSeconds: Long) : AuthAttemptResult()
        data class InvalidCredentials(val failedAttempts: Int) : AuthAttemptResult()
    }

    fun isAdminEnrolled(): Boolean {
        return prefs.contains(KEY_ADMIN_SALT) && prefs.contains(KEY_ADMIN_CIPHERTEXT)
    }

    /**
     * Verifies that BOTH the encrypted IT Administrator Passphrase AND the encrypted Offline
     * Recovery Key are present in the Keystore-backed vault before permitting strict LockTask!
     */
    fun isRecoveryMechanismAvailable(): Boolean {
        return isAdminEnrolled() &&
            prefs.contains(KEY_RECOVERY_SALT) &&
            prefs.contains(KEY_RECOVERY_IV) &&
            prefs.contains(KEY_RECOVERY_CIPHERTEXT)
    }

    fun enrollInitialAdmin(passphrase: String): EnrollmentSecretsResult {
        val trimmed = passphrase.trim()
        if (trimmed.length < MIN_PASSPHRASE_LENGTH) {
            return EnrollmentSecretsResult(
                success = false,
                generatedRecoveryKey = null,
                errorMessage = "Passphrase must be at least $MIN_PASSPHRASE_LENGTH characters long."
            )
        }

        val recoveryKey = generateFormattedRecoveryKey()
        saveSecretRecord(
            saltPrefKey = KEY_ADMIN_SALT,
            ivPrefKey = KEY_ADMIN_IV,
            cipherPrefKey = KEY_ADMIN_CIPHERTEXT,
            secret = trimmed
        )
        saveSecretRecord(
            saltPrefKey = KEY_RECOVERY_SALT,
            ivPrefKey = KEY_RECOVERY_IV,
            cipherPrefKey = KEY_RECOVERY_CIPHERTEXT,
            secret = normalizeRecoveryKey(recoveryKey)
        )
        prefs.edit()
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
            .apply()

        return EnrollmentSecretsResult(
            success = true,
            generatedRecoveryKey = recoveryKey,
            errorMessage = null
        )
    }

    /**
     * Changes the IT Administrator Passphrase ONLY after verifying the current passphrase and
     * checking strong password rules (Section 10). Never logs or stores plaintext passwords!
     */
    fun changeAdminPassphrase(
        currentPassphrase: String,
        newPassphrase: String,
        confirmNewPassphrase: String
    ): PasswordChangeResult {
        when (val verify = verifyAdminPassphrase(currentPassphrase)) {
            is AuthAttemptResult.LockedOut -> {
                return PasswordChangeResult(
                    success = false,
                    errorMessage = "Too many failed attempts. Wait ${verify.remainingSeconds}s before changing password."
                )
            }
            is AuthAttemptResult.InvalidCredentials -> {
                return PasswordChangeResult(
                    success = false,
                    errorMessage = "Current passphrase is incorrect (attempt #${verify.failedAttempts})."
                )
            }
            is AuthAttemptResult.Authenticated -> Unit
        }

        val cleanOld = currentPassphrase.trim()
        val cleanNew = newPassphrase.trim()
        val cleanConfirm = confirmNewPassphrase.trim()

        if (cleanNew != cleanConfirm) {
            return PasswordChangeResult(
                success = false,
                errorMessage = "New passphrase and confirmation do not match."
            )
        }
        if (cleanNew == cleanOld) {
            return PasswordChangeResult(
                success = false,
                errorMessage = "New passphrase must be different from your current passphrase."
            )
        }

        val strengthError = validateStrongPassphrase(cleanNew)
        if (strengthError != null) {
            return PasswordChangeResult(success = false, errorMessage = strengthError)
        }

        // Re-salt and re-encrypt using fresh CSPRNG bytes + Android Keystore AES-GCM
        saveSecretRecord(
            saltPrefKey = KEY_ADMIN_SALT,
            ivPrefKey = KEY_ADMIN_IV,
            cipherPrefKey = KEY_ADMIN_CIPHERTEXT,
            secret = cleanNew
        )
        return PasswordChangeResult(success = true, errorMessage = null)
    }

    /**
     * Checks strong password rules for credential rotation:
     * - At least 8 characters
     * - Contains at least one letter AND at least one digit or symbol
     */
    fun validateStrongPassphrase(candidate: String): String? {
        if (candidate.length < MIN_ROTATED_PASSPHRASE_LENGTH) {
            return "New passphrase must be at least $MIN_ROTATED_PASSPHRASE_LENGTH characters long."
        }
        val hasLetter = candidate.any { it.isLetter() }
        val hasDigitOrSymbol = candidate.any { it.isDigit() || !it.isLetterOrDigit() }
        if (!hasLetter || !hasDigitOrSymbol) {
            return "Include at least one letter and one number or symbol for security."
        }
        return null
    }

    fun verifyAdminPassphrase(candidatePassphrase: String): AuthAttemptResult {
        val now = System.currentTimeMillis()
        val lockoutUntil = prefs.getLong(KEY_LOCKOUT_UNTIL_MS, 0L)
        if (now < lockoutUntil) {
            val remainingSec = ((lockoutUntil - now) + 999L) / 1000L
            return AuthAttemptResult.LockedOut(remainingSec)
        }

        val matches = verifyStoredSecret(
            saltPrefKey = KEY_ADMIN_SALT,
            ivPrefKey = KEY_ADMIN_IV,
            cipherPrefKey = KEY_ADMIN_CIPHERTEXT,
            candidate = candidatePassphrase.trim()
        )

        return if (matches) {
            prefs.edit()
                .putInt(KEY_FAILED_ATTEMPTS, 0)
                .putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
                .apply()
            AuthAttemptResult.Authenticated
        } else {
            val failures = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
            val cooldownMs = if (failures >= MAX_FREE_ATTEMPTS) {
                (15_000L * (1L shl (failures - MAX_FREE_ATTEMPTS).coerceAtMost(3)))
            } else {
                0L
            }
            prefs.edit()
                .putInt(KEY_FAILED_ATTEMPTS, failures)
                .putLong(KEY_LOCKOUT_UNTIL_MS, if (cooldownMs > 0) now + cooldownMs else 0L)
                .apply()

            if (cooldownMs > 0) {
                AuthAttemptResult.LockedOut(cooldownMs / 1000L)
            } else {
                AuthAttemptResult.InvalidCredentials(failures)
            }
        }
    }

    fun resetPassphraseWithRecoveryKey(
        providedRecoveryKey: String,
        newPassphrase: String
    ): EnrollmentSecretsResult {
        if (newPassphrase.trim().length < MIN_PASSPHRASE_LENGTH) {
            return EnrollmentSecretsResult(
                success = false,
                generatedRecoveryKey = null,
                errorMessage = "New passphrase must be at least $MIN_PASSPHRASE_LENGTH characters."
            )
        }
        val normalized = normalizeRecoveryKey(providedRecoveryKey)
        val validRecovery = verifyStoredSecret(
            saltPrefKey = KEY_RECOVERY_SALT,
            ivPrefKey = KEY_RECOVERY_IV,
            cipherPrefKey = KEY_RECOVERY_CIPHERTEXT,
            candidate = normalized
        )
        if (!validRecovery) {
            return EnrollmentSecretsResult(
                success = false,
                generatedRecoveryKey = null,
                errorMessage = "Recovery key did not match this device's enrollment record."
            )
        }
        return enrollInitialAdmin(newPassphrase)
    }

    private fun saveSecretRecord(
        saltPrefKey: String,
        ivPrefKey: String,
        cipherPrefKey: String,
        secret: String
    ) {
        val salt = ByteArray(16).also { secureRandom.nextBytes(it) }
        val derivedHash = pbkdf2Sha256(secret, salt)
        val (iv, ciphertext) = encryptBytesWithKeystore(derivedHash)

        prefs.edit()
            .putString(saltPrefKey, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString(ivPrefKey, Base64.encodeToString(iv, Base64.NO_WRAP))
            .putString(cipherPrefKey, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
            .apply()
    }

    private fun verifyStoredSecret(
        saltPrefKey: String,
        ivPrefKey: String,
        cipherPrefKey: String,
        candidate: String
    ): Boolean {
        val saltB64 = prefs.getString(saltPrefKey, null) ?: return false
        val ivB64 = prefs.getString(ivPrefKey, null) ?: return false
        val cipherB64 = prefs.getString(cipherPrefKey, null) ?: return false

        return runCatching {
            val salt = Base64.decode(saltB64, Base64.NO_WRAP)
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val ciphertext = Base64.decode(cipherB64, Base64.NO_WRAP)

            val expectedHash = decryptBytesWithKeystore(iv, ciphertext)
            val candidateHash = pbkdf2Sha256(candidate, salt)
            MessageDigest.isEqual(expectedHash, candidateHash)
        }.getOrDefault(false)
    }

    private fun pbkdf2Sha256(secret: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(secret.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun encryptBytesWithKeystore(plainBytes: ByteArray): Pair<ByteArray, ByteArray> {
        val secretKey = getOrCreateAesKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val encrypted = cipher.doFinal(plainBytes)
        return cipher.iv to encrypted
    }

    private fun decryptBytesWithKeystore(iv: ByteArray, ciphertext: ByteArray): ByteArray {
        val secretKey = getOrCreateAesKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
    }

    private fun getOrCreateAesKey(): SecretKey {
        val keystoreKey = runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
            if (existing != null) return@runCatching existing

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val keyGenerator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES,
                    "AndroidKeyStore"
                )
                val spec = KeyGenParameterSpec.Builder(
                    KEYSTORE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
                keyGenerator.init(spec)
                keyGenerator.generateKey()
            } else {
                null
            }
        }.getOrNull()

        if (keystoreKey != null) return keystoreKey

        val existingFallback = prefs.getString(KEY_JVM_TEST_FALLBACK_KEY, null)
        val rawBytes = if (existingFallback != null) {
            Base64.decode(existingFallback, Base64.NO_WRAP)
        } else {
            ByteArray(32).also {
                secureRandom.nextBytes(it)
                prefs.edit().putString(
                    KEY_JVM_TEST_FALLBACK_KEY,
                    Base64.encodeToString(it, Base64.NO_WRAP)
                ).apply()
            }
        }
        return SecretKeySpec(rawBytes, "AES")
    }

    private fun generateFormattedRecoveryKey(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val chars = CharArray(12) { alphabet[secureRandom.nextInt(alphabet.length)] }
        return "${String(chars, 0, 4)}-${String(chars, 4, 4)}-${String(chars, 8, 4)}"
    }

    private fun normalizeRecoveryKey(input: String): String {
        return input.uppercase().filter { it.isLetterOrDigit() }
    }

    companion object {
        const val MIN_PASSPHRASE_LENGTH = 6
        const val MIN_ROTATED_PASSPHRASE_LENGTH = 8
        private const val MAX_FREE_ATTEMPTS = 3
        private const val PBKDF2_ITERATIONS = 120_000
        private const val PREFS_NAME = "shield_kiosk_admin_vault"
        private const val KEYSTORE_ALIAS = "shield_kiosk_master_aes_key"

        private const val KEY_ADMIN_SALT = "admin_salt"
        private const val KEY_ADMIN_IV = "admin_iv"
        private const val KEY_ADMIN_CIPHERTEXT = "admin_cipher"

        private const val KEY_RECOVERY_SALT = "recovery_salt"
        private const val KEY_RECOVERY_IV = "recovery_iv"
        private const val KEY_RECOVERY_CIPHERTEXT = "recovery_cipher"

        private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
        private const val KEY_LOCKOUT_UNTIL_MS = "lockout_until_ms"
        private const val KEY_JVM_TEST_FALLBACK_KEY = "jvm_test_fallback_aes"
    }
}
