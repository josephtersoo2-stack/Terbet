package com.terbet.core.security

import com.terbet.core.datastore.BruteForceState
import com.terbet.core.datastore.PinCredentialRecord
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinSecurityManagerTest {

    private class FakeClock(
        var epochMs: Long = 1_700_000_000_000L,
        var elapsedMs: Long = 50_000L
    ) : PinClock {
        override fun currentEpochMs(): Long = epochMs
        override fun elapsedRealtimeMs(): Long = elapsedMs

        fun advance(ms: Long) {
            epochMs += ms
            elapsedMs += ms
        }
    }

    private class InMemoryPinStorage : PinStorage {
        var credential: PinCredentialRecord? = null
        var bruteForce = BruteForceState()

        override suspend fun getPinCredential(): PinCredentialRecord? = credential
        override suspend fun savePinCredential(record: PinCredentialRecord) {
            credential = record
        }
        override suspend fun clearPinCredential() {
            credential = null
        }
        override suspend fun getBruteForceState(): BruteForceState = bruteForce
        override suspend fun saveBruteForceState(state: BruteForceState) {
            bruteForce = state
        }
    }

    @Test
    fun saltedPbkdf2HashesDifferAndVerifyCorrectly() = runTest {
        val storageA = InMemoryPinStorage()
        val storageB = InMemoryPinStorage()
        val mgrA = PinSecurityManager(storageA, FakeClock())
        val mgrB = PinSecurityManager(storageB, FakeClock())

        assertTrue(mgrA.setPin("4829").isSuccess)
        assertTrue(mgrB.setPin("4829").isSuccess)

        // Unique 16-byte salt ensures identical PINs yield different hashes
        assertNotEquals(storageA.credential!!.saltBase64, storageB.credential!!.saltBase64)
        assertNotEquals(storageA.credential!!.hashBase64, storageB.credential!!.hashBase64)

        assertEquals(PinVerifyResult.Success, mgrA.verifyPin("4829"))
        assertTrue(mgrA.verifyPin("0000") is PinVerifyResult.Invalid)
    }

    @Test
    fun bruteForceEscalates30sTo2mTo5mAndPersistsAcrossReinstantiation() = runTest {
        val storage = InMemoryPinStorage()
        val clock = FakeClock()
        val manager = PinSecurityManager(storage, clock)
        manager.setPin("1357")

        // 4 failures: no lockout yet
        repeat(4) {
            val res = manager.verifyPin("9999") as PinVerifyResult.Invalid
            assertEquals(0L, res.remainingLockoutMs)
        }

        // 5th failure: 30s lockout
        val fail5 = manager.verifyPin("9999") as PinVerifyResult.Invalid
        assertEquals(PinSecurityManager.LOCKOUT_5_FAILS_MS, fail5.remainingLockoutMs)

        // Simulate app kill + relaunch (new PinSecurityManager reading same persisted storage)
        val relaunched = PinSecurityManager(storage, clock)
        clock.advance(10_000L)
        val stillLocked = relaunched.verifyPin("1357") as PinVerifyResult.LockedOut
        assertEquals(20_000L, stillLocked.remainingLockoutMs)

        // Advance past 30s lockout, then trigger 6th failure -> 2m lockout
        clock.advance(25_000L)
        val fail6 = relaunched.verifyPin("8888") as PinVerifyResult.Invalid
        assertEquals(PinSecurityManager.LOCKOUT_6_FAILS_MS, fail6.remainingLockoutMs)

        // Advance past 2m lockout, then trigger 7th failure -> 5m lockout
        clock.advance(125_000L)
        val fail7 = relaunched.verifyPin("7777") as PinVerifyResult.Invalid
        assertEquals(PinSecurityManager.LOCKOUT_7_PLUS_FAILS_MS, fail7.remainingLockoutMs)

        // Advance past 5m lockout and unlock with valid PIN -> counter resets
        clock.advance(305_000L)
        assertEquals(PinVerifyResult.Success, relaunched.verifyPin("1357"))
        assertEquals(0, storage.bruteForce.failedAttempts)
    }
}
