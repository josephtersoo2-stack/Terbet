package com.terbet.core.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import com.terbet.core.datastore.EncryptedSecretBlob
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class KeystoreCryptoManager {

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_LENGTH_BITS = 128

        const val DB_MASTER_KEY_ALIAS = "terbet_db_master_key"
        const val BIOMETRIC_KEY_ALIAS = "terbet_biometric_key"
    }

    fun getOrCreateMasterKey(forceRegenerate: Boolean = false): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (forceRegenerate) {
            runCatching {
                if (keyStore.containsAlias(DB_MASTER_KEY_ALIAS)) {
                    keyStore.deleteEntry(DB_MASTER_KEY_ALIAS)
                }
            }
        } else {
            val existing = runCatching {
                keyStore.getKey(DB_MASTER_KEY_ALIAS, null) as? SecretKey
            }.getOrNull()
            if (existing != null) return existing
            runCatching {
                if (keyStore.containsAlias(DB_MASTER_KEY_ALIAS)) {
                    keyStore.deleteEntry(DB_MASTER_KEY_ALIAS)
                }
            }
        }

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            DB_MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            // Must remain accessible while UI is locked so BotEngineService can checkpoint atomically.
            .setUserAuthenticationRequired(false)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    fun encryptWithMasterKey(plaintext: ByteArray): EncryptedSecretBlob {
        return runCatching {
            performMasterEncrypt(plaintext, forceRegenerateKey = false)
        }.getOrElse {
            performMasterEncrypt(plaintext, forceRegenerateKey = true)
        }
    }

    private fun performMasterEncrypt(
        plaintext: ByteArray,
        forceRegenerateKey: Boolean
    ): EncryptedSecretBlob {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey(forceRegenerate = forceRegenerateKey))
        val ciphertext = cipher.doFinal(plaintext)
        return EncryptedSecretBlob(
            ciphertextBase64 = Base64.encodeToString(ciphertext, Base64.NO_WRAP),
            ivBase64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        )
    }

    fun decryptWithMasterKey(blob: EncryptedSecretBlob): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val iv = Base64.decode(blob.ivBase64, Base64.NO_WRAP)
        val ct = Base64.decode(blob.ciphertextBase64, Base64.NO_WRAP)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        return cipher.doFinal(ct)
    }

    /**
     * Creates or retrieves the hardware-backed biometric AES-256-GCM key invalidated upon new enrollment.
     */
    fun getOrCreateBiometricKey(forceRegenerate: Boolean = false): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (forceRegenerate && keyStore.containsAlias(BIOMETRIC_KEY_ALIAS)) {
            keyStore.deleteEntry(BIOMETRIC_KEY_ALIAS)
        }
        if (!forceRegenerate) {
            (keyStore.getKey(BIOMETRIC_KEY_ALIAS, null) as? SecretKey)?.let { return it }
        }

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            BIOMETRIC_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    @Throws(KeyPermanentlyInvalidatedException::class)
    fun initBiometricEncryptCipher(): Cipher {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val key = getOrCreateBiometricKey(forceRegenerate = false)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return cipher
    }

    fun regenerateBiometricKey(): Result<Unit> = runCatching {
        getOrCreateBiometricKey(forceRegenerate = true)
    }
}
