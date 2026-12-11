package com.terbet.core.security

import android.os.SystemClock
import com.terbet.core.datastore.AppPreferencesRepository
import com.terbet.core.datastore.BruteForceState
import com.terbet.core.datastore.PinCredentialRecord
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

interface PinClock {
    fun currentEpochMs(): Long
    fun elapsedRealtimeMs(): Long
}

object SystemPinClock : PinClock {
    override fun currentEpochMs(): Long = System.currentTimeMillis()
    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
}

interface PinStorage {
    suspend fun getPinCredential(): PinCredentialRecord?
    suspend fun savePinCredential(record: PinCredentialRecord)
    suspend fun clearPinCredential()
    suspend fun getBruteForceState(): BruteForceState
    suspend fun saveBruteForceState(state: BruteForceState)
}

class DataStorePinStorage(
    private val repo: AppPreferencesRepository
) : PinStorage {
    override suspend fun getPinCredential(): PinCredentialRecord? = repo.getPinCredential()
    override suspend fun savePinCredential(record: PinCredentialRecord) = repo.savePinCredential(record)
    override suspend fun clearPinCredential() = repo.clearPinCredential()
    override suspend fun getBruteForceState(): BruteForceState = repo.getBruteForceState()
    override suspend fun saveBruteForceState(state: BruteForceState) = repo.saveBruteForceState(state)
}

sealed interface PinVerifyResult {
    data object Success : PinVerifyResult
    data class Invalid(val failedAttempts: Int, val remainingLockoutMs: Long) : PinVerifyResult
    data class LockedOut(val remainingLockoutMs: Long, val failedAttempts: Int) : PinVerifyResult
    data object NotConfigured : PinVerifyResult
}

/**
 * Cryptographic PIN hashing (PBKDF2WithHmacSHA256, 120,000 iterations, 16-byte salt)
 * with constant-time verification and reboot/force-close resistant exponential brute-force guard.
 */
class PinSecurityManager(
    private val storage: PinStorage,
    private val clock: PinClock = SystemPinClock
) {
    companion object {
        const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
        const val ITERATIONS = 120_000
        const val KEY_LENGTH_BITS = 256
        const val SALT_BYTES = 16

        const val LOCKOUT_5_FAILS_MS = 30_000L       // 30s
        const val LOCKOUT_6_FAILS_MS = 120_000L      // 2m
        const val LOCKOUT_7_PLUS_FAILS_MS = 300_000L // 5m
    }

    suspend fun setPin(pin: String): Result<Unit> {
        if (pin.length !in setOf(4, 6) || !pin.all { it.isDigit() }) {
            return Result.failure(IllegalArgumentException("PIN must be 4 or 6 numeric digits"))
        }
        val salt = ByteArray(SALT_BYTES)
        SecureRandom().nextBytes(salt)
        val derived = deriveHash(pin, salt)
        storage.savePinCredential(
            PinCredentialRecord(
                saltBase64 = Base64.getEncoder().encodeToString(salt),
                hashBase64 = Base64.getEncoder().encodeToString(derived),
                pinLength = pin.length
            )
        )
        resetBruteForceCounter()
        return Result.success(Unit)
    }

    suspend fun clearPin() {
        storage.clearPinCredential()
        resetBruteForceCounter()
    }

    suspend fun getRemainingLockoutMs(): Long {
        val state = storage.getBruteForceState()
        val nowEpoch = clock.currentEpochMs()
        val nowElapsed = clock.elapsedRealtimeMs()
        val byEpoch = (state.lockoutUntilEpochMs - nowEpoch).coerceAtLeast(0L)
        val byElapsed = if (state.lockoutUntilElapsedMs > 0L && state.lockoutUntilElapsedMs >= nowElapsed) {
            (state.lockoutUntilElapsedMs - nowElapsed).coerceAtLeast(0L)
        } else {
            0L
        }
        return maxOf(byEpoch, byElapsed)
    }

    suspend fun verifyPin(candidatePin: String): PinVerifyResult {
        val record = storage.getPinCredential() ?: return PinVerifyResult.NotConfigured
        val currentState = storage.getBruteForceState()
        val activeLockout = getRemainingLockoutMs()
        if (activeLockout > 0L) {
            return PinVerifyResult.LockedOut(
                remainingLockoutMs = activeLockout,
                failedAttempts = currentState.failedAttempts
            )
        }

        val salt = Base64.getDecoder().decode(record.saltBase64)
        val expectedHash = Base64.getDecoder().decode(record.hashBase64)
        val candidateHash = deriveHash(candidatePin, salt)

        return if (MessageDigest.isEqual(expectedHash, candidateHash)) {
            resetBruteForceCounter()
            PinVerifyResult.Success
        } else {
            val newFailures = currentState.failedAttempts + 1
            val penaltyMs = lockoutDurationForFailures(newFailures)
            val nowEpoch = clock.currentEpochMs()
            val nowElapsed = clock.elapsedRealtimeMs()
            storage.saveBruteForceState(
                BruteForceState(
                    failedAttempts = newFailures,
                    lockoutUntilEpochMs = if (penaltyMs > 0L) nowEpoch + penaltyMs else 0L,
                    lockoutUntilElapsedMs = if (penaltyMs > 0L) nowElapsed + penaltyMs else 0L
                )
            )
            PinVerifyResult.Invalid(
                failedAttempts = newFailures,
                remainingLockoutMs = penaltyMs
            )
        }
    }

    suspend fun resetBruteForceCounter() {
        storage.saveBruteForceState(BruteForceState(0, 0L, 0L))
    }

    fun lockoutDurationForFailures(failedAttempts: Int): Long = when {
        failedAttempts >= 7 -> LOCKOUT_7_PLUS_FAILS_MS
        failedAttempts == 6 -> LOCKOUT_6_FAILS_MS
        failedAttempts == 5 -> LOCKOUT_5_FAILS_MS
        else -> 0L
    }

    private fun deriveHash(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, KEY_LENGTH_BITS)
        return try {
            SecretKeyFactory.getInstance(PBKDF2_ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
