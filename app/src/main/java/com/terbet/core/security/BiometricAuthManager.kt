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
    private val allowedAuthenticators: Int =
        BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK

    fun checkAvailability(): BiometricAvailability {
        return runCatching {
            val manager = BiometricManager.from(context)
            when (manager.canAuthenticate(allowedAuthenticators)) {
                BiometricManager.BIOMETRIC_SUCCESS -> BiometricAvailability.Available
                BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricAvailability.NotEnrolled
                else -> BiometricAvailability.Unavailable
            }
        }.getOrDefault(BiometricAvailability.Unavailable)
    }

    fun authenticate(
        activity: FragmentActivity,
        onResult: (BiometricAuthOutcome) -> Unit
    ) {
        val availability = checkAvailability()
        if (availability != BiometricAvailability.Available) {
            val msg = if (availability == BiometricAvailability.NotEnrolled) {
                "No Face ID or fingerprint enrolled on device"
            } else {
                "Biometric unlock unavailable"
            }
            onResult(BiometricAuthOutcome.FailedOrCancelled(msg))
            return
        }

        runCatching {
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
                .setSubtitle("Verify Face ID or fingerprint to access trading console")
                .setNegativeButtonText("Use PIN")
                .setConfirmationRequired(false)
                .setAllowedAuthenticators(allowedAuthenticators)
                .build()

            prompt.authenticate(promptInfo)
        }.onFailure { err ->
            onResult(BiometricAuthOutcome.FailedOrCancelled(err.localizedMessage ?: "Biometric prompt failed"))
        }
    }

    fun regenerateKeyAfterPinUnlock() {
        cryptoManager.regenerateBiometricKey()
    }
}
