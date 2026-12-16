package com.terbet.core.security

import com.terbet.core.database.SavedLoginDao
import com.terbet.core.database.SavedLoginEntity
import com.terbet.core.datastore.EncryptedSecretBlob
import kotlinx.coroutines.flow.Flow
import java.util.UUID

interface SavedLoginStore {
    fun observeAll(): Flow<List<SavedLoginEntity>>
    suspend fun getById(id: String): SavedLoginEntity?
    suspend fun findByDomainAndUsername(domain: String, username: String): SavedLoginEntity?
    suspend fun listForDomain(domain: String): List<SavedLoginEntity>
    suspend fun upsert(entry: SavedLoginEntity)
    suspend fun deleteById(id: String)
}

class RoomSavedLoginStore(
    private val dao: SavedLoginDao
) : SavedLoginStore {
    override fun observeAll(): Flow<List<SavedLoginEntity>> = dao.observeAll()
    override suspend fun getById(id: String): SavedLoginEntity? = dao.getById(id)
    override suspend fun findByDomainAndUsername(domain: String, username: String): SavedLoginEntity? =
        dao.findByDomainAndUsername(domain, username)
    override suspend fun listForDomain(domain: String): List<SavedLoginEntity> = dao.listForDomain(domain)
    override suspend fun upsert(entry: SavedLoginEntity) = dao.upsert(entry)
    override suspend fun deleteById(id: String) = dao.deleteById(id)
}

data class DecryptedSavedLogin(
    val id: String,
    val providerId: String,
    val domain: String,
    val label: String,
    val username: String,
    val password: String
)

/**
 * Hardware-Keystore AES-256-GCM encrypted vault for per-sportsbook login credentials.
 * Never logs raw passwords or exposes plaintext passwords in observable UI lists.
 */
class SavedLoginVault(
    private val store: SavedLoginStore,
    private val cipher: TokenCipher,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    fun observeAll(): Flow<List<SavedLoginEntity>> = store.observeAll()

    suspend fun saveOrUpdate(
        providerId: String,
        urlOrDomain: String,
        label: String,
        username: String,
        rawPassword: String
    ): SavedLoginEntity? {
        val normalizedDomain = normalizeDomain(urlOrDomain)
        val cleanUser = username.trim()
        if (normalizedDomain.isBlank() || cleanUser.isBlank() || rawPassword.isEmpty()) {
            return null
        }
        val cleanLabel = label.trim().ifBlank { normalizedDomain }
        val existing = store.findByDomainAndUsername(normalizedDomain, cleanUser)
        val encrypted = cipher.encrypt(rawPassword)
        val entry = SavedLoginEntity(
            id = existing?.id ?: "login_${UUID.randomUUID().toString().take(10)}",
            providerId = providerId.ifBlank { existing?.providerId ?: normalizedDomain.uppercase() },
            domain = normalizedDomain,
            label = cleanLabel,
            username = cleanUser,
            passwordCt = encrypted.ciphertextBase64,
            passwordIv = encrypted.ivBase64,
            updatedAt = clockMs()
        )
        store.upsert(entry)
        return entry
    }

    suspend fun isExactCredentialAlreadySaved(urlOrDomain: String, username: String, rawPassword: String): Boolean {
        val domain = normalizeDomain(urlOrDomain)
        val cleanUser = username.trim()
        if (domain.isBlank() || cleanUser.isBlank() || rawPassword.isEmpty()) return false
        val existing = store.findByDomainAndUsername(domain, cleanUser) ?: return false
        val decrypted = decryptEntity(existing)?.password ?: return false
        return decrypted == rawPassword
    }

    suspend fun decryptById(id: String): DecryptedSavedLogin? {
        val entity = store.getById(id) ?: return null
        return decryptEntity(entity)
    }

    suspend fun listMatchingDomain(urlOrDomain: String): List<SavedLoginEntity> {
        val target = normalizeDomain(urlOrDomain)
        if (target.isBlank()) return emptyList()
        return store.listForDomain(target)
    }

    suspend fun deleteById(id: String) {
        store.deleteById(id)
    }

    private fun decryptEntity(entity: SavedLoginEntity): DecryptedSavedLogin? {
        val password = runCatching {
            cipher.decrypt(
                EncryptedSecretBlob(
                    ciphertextBase64 = entity.passwordCt,
                    ivBase64 = entity.passwordIv
                )
            )
        }.getOrNull() ?: return null
        return DecryptedSavedLogin(
            id = entity.id,
            providerId = entity.providerId,
            domain = entity.domain,
            label = entity.label,
            username = entity.username,
            password = password
        )
    }

    companion object {
        fun normalizeDomain(rawUrlOrHost: String): String {
            val trimmed = rawUrlOrHost.trim().lowercase()
            if (trimmed.isBlank()) return ""
            val withoutScheme = trimmed
                .removePrefix("https://")
                .removePrefix("http://")
                .removePrefix("wss://")
                .removePrefix("ws://")
            val hostAndPort = withoutScheme
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
                .substringAfter('@')
            val hostOnly = hostAndPort.substringBefore(':').trim('.')
            return when {
                hostOnly.startsWith("www.") -> hostOnly.removePrefix("www.")
                hostOnly.startsWith("m.") -> hostOnly.removePrefix("m.")
                hostOnly.startsWith("mobile.") -> hostOnly.removePrefix("mobile.")
                else -> hostOnly
            }
        }

        fun domainsMatch(savedDomainOrUrl: String, currentDomainOrUrl: String): Boolean {
            val a = normalizeDomain(savedDomainOrUrl)
            val b = normalizeDomain(currentDomainOrUrl)
            if (a.isBlank() || b.isBlank()) return false
            return a == b || a.endsWith(".$b") || b.endsWith(".$a")
        }
    }
}
