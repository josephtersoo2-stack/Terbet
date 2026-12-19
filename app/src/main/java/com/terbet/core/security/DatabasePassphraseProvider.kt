package com.terbet.core.security

import com.terbet.core.datastore.AppPreferencesRepository
import java.security.SecureRandom
import java.util.Arrays

class DatabasePassphraseProvider(
    private val preferencesRepository: AppPreferencesRepository,
    private val cryptoManager: KeystoreCryptoManager
) {
    /**
     * Returns the 32-byte SQLCipher passphrase wrapped by terbet_db_master_key.
     * Caller should zero out the returned array after SupportOpenHelperFactory initialization.
     */
    suspend fun getOrCreatePassphrase(): ByteArray {
        val existing = runCatching { preferencesRepository.getEncryptedDbPassphrase() }.getOrNull()
        if (existing != null) {
            return runCatching { cryptoManager.decryptWithMasterKey(existing) }
                .getOrElse { generateAndStoreNewPassphrase() }
        }
        return generateAndStoreNewPassphrase()
    }

    private suspend fun generateAndStoreNewPassphrase(): ByteArray {
        val raw = ByteArray(32)
        SecureRandom().nextBytes(raw)
        runCatching {
            val encrypted = cryptoManager.encryptWithMasterKey(raw)
            preferencesRepository.saveEncryptedDbPassphrase(encrypted)
        }
        return raw
    }

    fun zeroOut(bytes: ByteArray) {
        Arrays.fill(bytes, 0.toByte())
    }
}
