package com.terbet.strategy

import android.app.Application
import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.terbet.core.database.OrchestratorConfigEntity
import com.terbet.core.datastore.EncryptedSecretBlob
import com.terbet.core.model.MoneyMath
import com.terbet.core.security.AuthSessionSnapshot
import com.terbet.core.security.AuthState
import com.terbet.core.security.SharedPrefsTokenVaultStorage
import com.terbet.core.security.TokenCipher
import com.terbet.core.security.TokenVault
import com.terbet.strategy.autopilot.LocalHardRiskValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LocalHardRiskCeilingAndTokenVaultTest {

    private val validator = LocalHardRiskValidator()

    @Test
    fun checkOrchestratorCeilings_blocksExceedingBaseStakeAndStepsAndStops_untilApproved() {
        val cfg = OrchestratorConfigEntity(
            maxStepsCeiling = 6,
            maxBaseStake = MoneyMath.ngn(200),
            maxAccountDailyStopLoss = MoneyMath.ngn(18500),
            maxFleetDailyStopLoss = MoneyMath.ngn(37000),
            maxSingleBetCap = MoneyMath.ngn(15000)
        )

        // Safe proposal within all ceilings returns null
        assertNull(
            validator.checkOrchestratorCeilings(
                config = cfg,
                proposedMaxSteps = 6,
                proposedBaseStake = MoneyMath.ngn(200),
                proposedAccountStopLoss = MoneyMath.ngn(18000),
                proposedFleetStopLoss = MoneyMath.ngn(37000)
            )
        )

        // Proposal exceeding base stake (₦350 > ₦200) and steps (8 > 6) triggers Co-Pilot proposal
        val proposal = validator.checkOrchestratorCeilings(
            config = cfg,
            proposedMaxSteps = 8,
            proposedBaseStake = MoneyMath.ngn(350),
            proposedAccountStopLoss = MoneyMath.ngn(25000)
        )
        assertNotNull(proposal)
        assertEquals(3, proposal!!.violations.size)
        assertEquals(8, proposal.proposedMaxSteps)
        assertEquals(MoneyMath.ngn(350), proposal.proposedMaxBaseStake)
        assertEquals(MoneyMath.ngn(25000), proposal.proposedAccountStopLoss)
    }

    @Test
    fun tokenVault_commitsSessionSynchronouslyAndSurvivesFreshVaultReload() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("test_token_vault_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val testCipher = object : TokenCipher {
            override fun encrypt(plaintext: String): EncryptedSecretBlob {
                val b64 = Base64.encodeToString(plaintext.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
                return EncryptedSecretBlob(ciphertextBase64 = b64, ivBase64 = "dGVzdF9pdg==")
            }

            override fun decrypt(blob: EncryptedSecretBlob): String {
                val raw = Base64.decode(blob.ciphertextBase64, Base64.NO_WRAP)
                return String(raw, StandardCharsets.UTF_8)
            }
        }

        val storage = SharedPrefsTokenVaultStorage(prefs)
        val firstVault = TokenVault(storage, testCipher, clockMs = { 1_700_000_000_000L })
        firstVault.saveLoginSession(
            accessToken = "jwt_access_abc",
            refreshToken = "jwt_refresh_xyz",
            offlineEntitlementToken = "ent_offline_123",
            session = AuthSessionSnapshot(
                userId = 42L,
                username = "trader_pro",
                userEmail = "pro@terbet.app",
                planName = "Pro",
                subscriptionStatus = "ACTIVE",
                isEntitled = true,
                subscriptionExpiresAtMs = 1_800_000_000_000L,
                aiDailyCallLimit = 200,
                remainingDailyAiQuota = 195
            )
        )
        assertTrue(firstVault.authState.value is AuthState.Authenticated)

        // Simulate cold process restart with new TokenVault instance reading persisted SharedPreferences
        val reloadedVault = TokenVault(SharedPrefsTokenVaultStorage(prefs), testCipher, clockMs = { 1_700_000_001_000L })
        val auth = reloadedVault.authState.value
        assertTrue(auth is AuthState.Authenticated)
        assertEquals("trader_pro", (auth as AuthState.Authenticated).session.username)
        assertEquals("jwt_access_abc", reloadedVault.getAccessToken())
        assertEquals("jwt_refresh_xyz", reloadedVault.getRefreshToken())
    }
}
