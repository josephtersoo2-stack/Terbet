package com.terbet.core.browser

import java.util.Base64
import com.terbet.core.browser.vision.ProviderPlaybookRegistry
import com.terbet.core.datastore.EncryptedSecretBlob
import com.terbet.core.security.AuthSessionSnapshot
import com.terbet.core.security.AuthState
import com.terbet.core.security.TokenCipher
import com.terbet.core.security.TokenVault
import com.terbet.core.security.TokenVaultStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IlotBetParityAndPersistenceTest {

    @Test
    fun ilotBetCatalogHasAll22UniqueCategorizedCrashGames() {
        val ilotGames = ProviderPlaybookRegistry.ILOTBET_CRASH_GAMES
        assertEquals(22, ilotGames.size)
        assertEquals(22, ilotGames.map { it.gameId }.toSet().size)
        assertEquals(
            ProviderPlaybookRegistry.ALL_KNOWN_CRASH_GAMES.size,
            ProviderPlaybookRegistry.ALL_KNOWN_CRASH_GAMES.map { it.gameId }.toSet().size
        )

        val requiredNames = setOf(
            "Cash Goal", "Afro Hero", "Cash Rabbit", "Cash Bandits", "Navigator",
            "Iron Front CRX", "Pilot Chicken", "Penalty from the Streets", "Unhooked!",
            "Chicken Runner", "Aero", "Beat Bank", "Quackinator", "Gold Craft",
            "Best Aviator", "Ascot Gold", "Aviator", "Skyrocket Crash",
            "Cash Galaxy", "Spaceman", "Crash X", "Best Stocks"
        )
        assertEquals(requiredNames, ilotGames.map { it.displayName }.toSet())
        assertTrue(ilotGames.all { it.category in ProviderPlaybookRegistry.ALL_CATEGORIES })

        val playbook = ProviderPlaybookRegistry.resolvePlaybook("ILOTBET", "https://www.ilotbet.com/casino")
        assertEquals("ILOTBET", playbook.providerId)
        assertEquals("iLotBet", playbook.displayName)
        assertTrue(playbook.isOnGamesLobbyUrl("https://www.ilotbet.com/casino"))
        assertFalse(playbook.isOnGamesLobbyUrl("https://www.ilotbet.com/"))
    }

    @Test
    fun bestAviatorMatchesBeforeGenericAviator() {
        val fromTitle = ProviderPlaybookRegistry.detectCrashGameFromHints(domTitle = "BEST AVIATOR")
        assertNotNull(fromTitle)
        assertEquals("BEST_AVIATOR", fromTitle?.gameId)

        val fromCompoundTitle = ProviderPlaybookRegistry.detectCrashGameFromHints(domTitle = "Best Aviator - iLotBet")
        assertEquals("BEST_AVIATOR", fromCompoundTitle?.gameId)

        val fromSlug = ProviderPlaybookRegistry.detectCrashGameFromHints(
            iframeUrl = "https://games.example.com/launch/best-aviator?currency=NGN"
        )
        assertEquals("BEST_AVIATOR", fromSlug?.gameId)

        val fromCompact = ProviderPlaybookRegistry.detectCrashGameFromHints(
            iframeUrl = "https://games.example.com/play/bestaviator"
        )
        assertEquals("BEST_AVIATOR", fromCompact?.gameId)

        val plainAviator = ProviderPlaybookRegistry.detectCrashGameFromHints(
            iframeUrl = "https://launch.spribegaming.com/aviator"
        )
        assertEquals("AVIATOR", plainAviator?.gameId)
    }

    @Test
    fun tokenVaultKeepsSignedInSessionAcrossUnreadableTokensUntilExplicitClear() {
        val backing = mutableMapOf<String, String>()
        val storage = object : TokenVaultStorage {
            override fun getString(key: String): String? = backing[key]
            override fun putString(key: String, value: String) { backing[key] = value }
            override fun remove(key: String) { backing.remove(key) }
            override fun clearKeys(keys: Collection<String>) { keys.forEach { backing.remove(it) } }
        }
        var failDecrypt = false
        val cipher = object : TokenCipher {
            override fun encrypt(plaintext: String): EncryptedSecretBlob {
                val b64 = Base64.getEncoder().encodeToString(plaintext.toByteArray())
                return EncryptedSecretBlob(ciphertextBase64 = b64, ivBase64 = "iv")
            }

            override fun decrypt(blob: EncryptedSecretBlob): String {
                if (failDecrypt) throw IllegalStateException("Transient keystore hiccup")
                return String(Base64.getDecoder().decode(blob.ciphertextBase64))
            }
        }

        val vault = TokenVault(storage, cipher)
        vault.saveLoginSession(
            accessToken = "acc",
            refreshToken = "ref",
            offlineEntitlementToken = "",
            session = AuthSessionSnapshot(userId = 42L, userEmail = "trader@terbet.app")
        )
        assertTrue(vault.authState.value is AuthState.Authenticated)

        // Simulate app restart with transient keystore decryption failure
        failDecrypt = true
        val reopenedVault = TokenVault(storage, cipher)
        assertTrue(reopenedVault.authState.value is AuthState.Authenticated)
        assertTrue(reopenedVault.cloudSyncNeedsReauth.value)

        // Explicit manual logout or Admin FORCE_LOGOUT clears everything cleanly
        reopenedVault.clearSession()
        assertEquals(AuthState.Unauthenticated, reopenedVault.authState.value)
        assertFalse(reopenedVault.cloudSyncNeedsReauth.value)
    }
}
