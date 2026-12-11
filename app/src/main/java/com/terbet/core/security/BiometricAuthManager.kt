package com.terbet.core.security

import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

sealed interface BiometricAvailability {
    data object Available : BiometricAvailability
    data object NotEnrolled : BiometricAvailability
    data object Unavailable : BiometricAvailability
}

sealed interface BiometricAuthOutcome {
    data object Succeeded : BiometricAuthOutcome
    data object KeyInvalidatedRequirePin : BiometricAuthOutcome
    data class FailedOrCancelled(val message: String) : BiometricAuthOutcome
}

class BiometricAuthManager(
    private val context: Context,
    private val cryptoManager: KeystoreCryptoManager
) {
    fun checkAvailability(): BiometricAvailability {
        val manager = BiometricManager.from(context)
        return when (manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)) {
            BiometricManager.BIOMETRIC_SUCCESS -> BiometricAvailability.Available
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricAvailability.NotEnrolled
            else -> BiometricAvailability.Unavailable
        }
    }

    fun authenticate(
        activity: FragmentActivity,
        onResult: (BiometricAuthOutcome) -> Unit
    ) {
        val cipher = try {
            cryptoManager.initBiometricEncryptCipher()
        } catch (_: KeyPermanentlyInvalidatedException) {
            onResult(BiometricAuthOutcome.KeyInvalidatedRequirePin)
            return
        } catch (e: Exception) {
            onResult(BiometricAuthOutcome.FailedOrCancelled(e.localizedMessage ?: "Biometric unavailable"))
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onResult(BiometricAuthOutcome.Succeeded)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onResult(BiometricAuthOutcome.FailedOrCancelled(errString.toString()))
                }

                override fun onAuthenticationFailed() {
                    // Handled inline by OS dialog; keep prompt open until cancelled or succeeded.
                }
            }
        )

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock TerBet")
            .setSubtitle("Verify fingerprint to access trading console")
            .setNegativeButtonText("Use PIN")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()

        prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(cipher))
    }

    fun regenerateKeyAfterPinUnlock() {
        cryptoManager.regenerateBiometricKey()
    }
}
