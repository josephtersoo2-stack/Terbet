package com.terbet.core.security

import com.terbet.core.database.SavedLoginEntity
import com.terbet.core.datastore.EncryptedSecretBlob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedLoginVaultTest {

    private class FakeSavedLoginStore : SavedLoginStore {
        private val items = linkedMapOf<String, SavedLoginEntity>()
        private val flow = MutableStateFlow<List<SavedLoginEntity>>(emptyList())

        override fun observeAll(): Flow<List<SavedLoginEntity>> = flow

        override suspend fun getById(id: String): SavedLoginEntity? = items[id]

        override suspend fun findByDomainAndUsername(domain: String, username: String): SavedLoginEntity? =
            items.values.firstOrNull { it.domain == domain && it.username == username }

        override suspend fun listForDomain(domain: String): List<SavedLoginEntity> =
            items.values.filter { it.domain == domain }.sortedByDescending { it.updatedAt }

        override suspend fun upsert(entry: SavedLoginEntity) {
            items[entry.id] = entry
            flow.value = items.values.sortedByDescending { it.updatedAt }
        }

        override suspend fun deleteById(id: String) {
            items.remove(id)
            flow.value = items.values.sortedByDescending { it.updatedAt }
        }
    }

    private class ReversingTestCipher : TokenCipher {
        override fun encrypt(plaintext: String): EncryptedSecretBlob = EncryptedSecretBlob(
            ciphertextBase64 = "enc:" + plaintext.reversed(),
            ivBase64 = "iv-1"
        )

        override fun decrypt(blob: EncryptedSecretBlob): String =
            blob.ciphertextBase64.removePrefix("enc:").reversed()
    }

    @Test
    fun normalizeAndMatchDomain_handlesWwwMobileAndUrls() {
        assertEquals("football.com", SavedLoginVault.normalizeDomain("https://www.football.com/ng/games"))
        assertEquals("football.com", SavedLoginVault.normalizeDomain("m.football.com"))
        assertEquals("sportybet.com", SavedLoginVault.normalizeDomain("https://mobile.sportybet.com:443/ng/"))

        assertTrue(
            SavedLoginVault.domainsMatch(
                "football.com",
                "https://www.football.com/ng/games"
            )
        )
        assertTrue(
            SavedLoginVault.domainsMatch(
                "football.com",
                "games.football.com"
            )
        )
        assertFalse(
            SavedLoginVault.domainsMatch(
                "football.com",
                "sportybet.com"
            )
        )
    }

    @Test
    fun saveUpsertDecryptAndDelete_roundTripsEncryptedCredentials() = runTest {
        val store = FakeSavedLoginStore()
        var now = 1000L
        val vault = SavedLoginVault(
            store = store,
            cipher = ReversingTestCipher(),
            clockMs = { now }
        )

        val saved = vault.saveOrUpdate(
            providerId = "FOOTBALL_COM",
            urlOrDomain = "https://www.football.com/ng/games",
            label = "Football.com",
            username = "08012345678",
            rawPassword = "MyPassword!123"
        )
        assertNotNull(saved)
        assertEquals("football.com", saved!!.domain)
        assertNotEquals("MyPassword!123", saved.passwordCt)
        assertTrue(vault.isExactCredentialAlreadySaved("www.football.com", "08012345678", "MyPassword!123"))
        assertFalse(vault.isExactCredentialAlreadySaved("www.football.com", "08012345678", "WrongPass"))

        val decrypted = vault.decryptById(saved.id)
        assertNotNull(decrypted)
        assertEquals("08012345678", decrypted!!.username)
        assertEquals("MyPassword!123", decrypted.password)

        // Updating same domain + username preserves entry ID cleanly
        now = 2000L
        val updated = vault.saveOrUpdate(
            providerId = "FOOTBALL_COM",
            urlOrDomain = "m.football.com",
            label = "Football.com",
            username = "08012345678",
            rawPassword = "UpdatedPassword#99"
        )
        assertEquals(saved.id, updated!!.id)
        assertEquals(1, vault.observeAll().first().size)
        assertEquals("UpdatedPassword#99", vault.decryptById(saved.id)!!.password)

        vault.deleteById(saved.id)
        assertNull(vault.decryptById(saved.id))
        assertTrue(vault.observeAll().first().isEmpty())
    }
}
