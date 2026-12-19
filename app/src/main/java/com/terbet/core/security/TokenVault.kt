package com.terbet.core.security

import android.content.Context
import android.content.SharedPreferences
import com.terbet.core.datastore.EncryptedSecretBlob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import android.util.Base64
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.UUID

sealed interface AuthState {
    data object Unauthenticated : AuthState
    data class Authenticated(val session: AuthSessionSnapshot) : AuthState
    data class DeviceLimitBlocked(val message: String) : AuthState
    data class SubscriptionExpired(
        val session: AuthSessionSnapshot,
        val message: String
    ) : AuthState
}

@Serializable
data class AuthSessionSnapshot(
    val userId: Long = 0L,
    val username: String = "",
    val userEmail: String = "",
    val planName: String = "Pro",
    val subscriptionStatus: String = "ACTIVE",
    val isEntitled: Boolean = true,
    val subscriptionExpiresAtMs: Long = 0L,
    val offlineGraceExpiresAtMs: Long = 0L,
    val aiDailyCallLimit: Int = 100,
    val remainingDailyAiQuota: Int = 100,
    val aiDailyCallsUsed: Int = 0,
    val aiDailySpendUsd: String = "0.00",
    val aiDailyCapUsd: String = "0.50",
    val isStaff: Boolean = false
)

interface TokenVaultStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
    fun clearKeys(keys: Collection<String>)
}

class SharedPrefsTokenVaultStorage(
    private val prefs: SharedPreferences
) : TokenVaultStorage {
    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).commit()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).commit()
    }

    override fun clearKeys(keys: Collection<String>) {
        prefs.edit().apply {
            keys.forEach { remove(it) }
        }.commit()
    }
}

interface TokenCipher {
    fun encrypt(plaintext: String): EncryptedSecretBlob
    fun decrypt(blob: EncryptedSecretBlob): String
}

class KeystoreTokenCipher(
    private val cryptoManager: KeystoreCryptoManager
) : TokenCipher {
    override fun encrypt(plaintext: String): EncryptedSecretBlob {
        return cryptoManager.encryptWithMasterKey(plaintext.toByteArray(StandardCharsets.UTF_8))
    }

    override fun decrypt(blob: EncryptedSecretBlob): String {
        return String(cryptoManager.decryptWithMasterKey(blob), StandardCharsets.UTF_8)
    }
}

/**
 * Hardware-Keystore-backed AES-256-GCM vault for TerBet SaaS JWT tokens,
 * 24-hour offline entitlement token, subscription metadata, and persistent device UUID.
 */
class TokenVault(
    private val storage: TokenVaultStorage,
    private val cipher: TokenCipher,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _cloudSyncNeedsReauth = MutableStateFlow(false)
    val cloudSyncNeedsReauth: StateFlow<Boolean> = _cloudSyncNeedsReauth.asStateFlow()

    private val _authState = MutableStateFlow<AuthState>(loadInitialAuthState())
    val authState: StateFlow<AuthState> = _authState.asStateFlow()

    @Synchronized
    fun getOrCreateDeviceUuid(): String {
        val existing = storage.getString(KEY_DEVICE_UUID)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString()
        storage.putString(KEY_DEVICE_UUID, created)
        return created
    }

    @Synchronized
    fun setDeviceUuidIfEmpty(uuid: String) {
        if (uuid.isNotBlank() && storage.getString(KEY_DEVICE_UUID).isNullOrBlank()) {
            storage.putString(KEY_DEVICE_UUID, uuid)
        }
    }

    @Synchronized
    fun getAccessToken(): String? = readEncrypted(KEY_ACCESS_TOKEN)

    @Synchronized
    fun getRefreshToken(): String? = readEncrypted(KEY_REFRESH_TOKEN)

    @Synchronized
    fun getOfflineEntitlementToken(): String? = readEncrypted(KEY_OFFLINE_TOKEN)

    @Synchronized
    fun getUserId(): Long? = loadSessionSnapshot()?.userId?.takeIf { it > 0L }

    @Synchronized
    fun getSessionSnapshot(): AuthSessionSnapshot? = loadSessionSnapshot()

    @Synchronized
    fun saveLoginSession(
        accessToken: String,
        refreshToken: String,
        offlineEntitlementToken: String,
        session: AuthSessionSnapshot
    ) {
        val parsedOfflineExpMs = parseOfflineTokenExpiryMs(offlineEntitlementToken)
        val mergedSession = session.copy(
            offlineGraceExpiresAtMs = parsedOfflineExpMs
                ?: session.offlineGraceExpiresAtMs.takeIf { it > 0L }
                ?: (clockMs() + DEFAULT_OFFLINE_GRACE_MS)
        )
        writeEncrypted(KEY_ACCESS_TOKEN, accessToken)
        writeEncrypted(KEY_REFRESH_TOKEN, refreshToken)
        if (offlineEntitlementToken.isNotBlank()) {
            writeEncrypted(KEY_OFFLINE_TOKEN, offlineEntitlementToken)
        }
        storage.putString(KEY_SESSION_JSON, json.encodeToString(mergedSession))
        _cloudSyncNeedsReauth.value = false
        _authState.value = resolveStateForSession(mergedSession)
    }

    @Synchronized
    fun saveTokens(
        accessToken: String,
        refreshToken: String,
        offlineEntitlementToken: String? = null
    ) {
        writeEncrypted(KEY_ACCESS_TOKEN, accessToken)
        writeEncrypted(KEY_REFRESH_TOKEN, refreshToken)
        _cloudSyncNeedsReauth.value = false
        val currentSession = loadSessionSnapshot()
        if (!offlineEntitlementToken.isNullOrBlank()) {
            writeEncrypted(KEY_OFFLINE_TOKEN, offlineEntitlementToken)
            val parsedExp = parseOfflineTokenExpiryMs(offlineEntitlementToken)
            if (currentSession != null && parsedExp != null) {
                val updated = currentSession.copy(offlineGraceExpiresAtMs = parsedExp)
                storage.putString(KEY_SESSION_JSON, json.encodeToString(updated))
                _authState.value = resolveStateForSession(updated)
                return
            }
        }
        if (currentSession != null) {
            _authState.value = resolveStateForSession(currentSession)
        }
    }

    @Synchronized
    fun updateSessionMetadata(updated: AuthSessionSnapshot) {
        val existing = loadSessionSnapshot()
        val preservedGrace = if (updated.offlineGraceExpiresAtMs > 0L) {
            updated.offlineGraceExpiresAtMs
        } else {
            existing?.offlineGraceExpiresAtMs ?: (clockMs() + DEFAULT_OFFLINE_GRACE_MS)
        }
        val merged = updated.copy(offlineGraceExpiresAtMs = preservedGrace)
        storage.putString(KEY_SESSION_JSON, json.encodeToString(merged))
        if (!getAccessToken().isNullOrBlank()) {
            _authState.value = resolveStateForSession(merged)
        }
    }

    @Synchronized
    fun updateQuotaSnapshot(
        callsUsed: Int,
        callsLimit: Int,
        remainingCalls: Int,
        spendUsd: String,
        capUsd: String
    ) {
        val current = loadSessionSnapshot() ?: return
        val updated = current.copy(
            aiDailyCallLimit = callsLimit,
            aiDailyCallsUsed = callsUsed,
            remainingDailyAiQuota = remainingCalls,
            aiDailySpendUsd = spendUsd,
            aiDailyCapUsd = capUsd
        )
        storage.putString(KEY_SESSION_JSON, json.encodeToString(updated))
        if (!getAccessToken().isNullOrBlank()) {
            _authState.value = resolveStateForSession(updated)
        }
    }

    @Synchronized
    fun markDeviceLimitBlocked(message: String) {
        _authState.value = AuthState.DeviceLimitBlocked(message)
    }

    @Synchronized
    fun markSubscriptionExpired(message: String) {
        val existing = loadSessionSnapshot() ?: AuthSessionSnapshot(
            subscriptionStatus = "EXPIRED",
            isEntitled = false
        )
        val updated = existing.copy(
            subscriptionStatus = "EXPIRED",
            isEntitled = false
        )
        storage.putString(KEY_SESSION_JSON, json.encodeToString(updated))
        _authState.value = AuthState.SubscriptionExpired(updated, message)
    }

    @Synchronized
    fun markCloudSyncNeedsReauth() {
        _cloudSyncNeedsReauth.value = true
    }

    @Synchronized
    fun clearCloudSyncNeedsReauth() {
        _cloudSyncNeedsReauth.value = false
    }

    @Synchronized
    fun clearSession() {
        storage.clearKeys(
            listOf(
                "${KEY_ACCESS_TOKEN}_ct",
                "${KEY_ACCESS_TOKEN}_iv",
                "${KEY_REFRESH_TOKEN}_ct",
                "${KEY_REFRESH_TOKEN}_iv",
                "${KEY_OFFLINE_TOKEN}_ct",
                "${KEY_OFFLINE_TOKEN}_iv",
                KEY_SESSION_JSON
            )
        )
        _cloudSyncNeedsReauth.value = false
        _authState.value = AuthState.Unauthenticated
    }

    /**
     * Verifies 24-hour offline entitlement grace window and active/grace subscription status.
     */
    @Synchronized
    fun isWithinOfflineGraceWindow(nowMs: Long = clockMs()): Boolean {
        val session = loadSessionSnapshot() ?: return false
        if (session.isStaff) return true

        val status = session.subscriptionStatus.uppercase()
        val statusEntitled = status == "ACTIVE" || status == "GRACE_PERIOD"
        if (!statusEntitled || !session.isEntitled) return false

        val tokenExpMs = getOfflineEntitlementToken()?.let { parseOfflineTokenExpiryMs(it) }
        val graceDeadline = tokenExpMs ?: session.offlineGraceExpiresAtMs
        if (graceDeadline <= 0L || nowMs > graceDeadline) return false

        if (session.subscriptionExpiresAtMs > 0L && status == "ACTIVE" && nowMs > session.subscriptionExpiresAtMs) {
            // Allow cached 24h offline grace token even right at period boundary unless grace token itself expired
            return tokenExpMs != null && nowMs <= tokenExpMs
        }
        return true
    }

    private fun loadInitialAuthState(): AuthState {
        val access = getAccessToken()
        val refresh = getRefreshToken()
        val session = loadSessionSnapshot()
        if (session == null) {
            return AuthState.Unauthenticated
        }
        // Stay signed in as long as a saved session exists (only manual Sign Out or Admin FORCE_LOGOUT wipes KEY_SESSION_JSON).
        if (access.isNullOrBlank() && refresh.isNullOrBlank()) {
            if (session.userId <= 0L && session.userEmail.isBlank()) {
                return AuthState.Unauthenticated
            }
            _cloudSyncNeedsReauth.value = true
        }
        return resolveStateForSession(session)
    }

    private fun resolveStateForSession(session: AuthSessionSnapshot): AuthState {
        val status = session.subscriptionStatus.uppercase()
        val entitled = session.isStaff || (session.isEntitled && (status == "ACTIVE" || status == "GRACE_PERIOD"))
        return if (entitled) {
            AuthState.Authenticated(session)
        } else {
            AuthState.SubscriptionExpired(
                session = session,
                message = "Your TerBet subscription is ${status.lowercase()}. Renew to re-arm automated bots."
            )
        }
    }

    private fun loadSessionSnapshot(): AuthSessionSnapshot? {
        val raw = storage.getString(KEY_SESSION_JSON) ?: return null
        return runCatching { json.decodeFromString<AuthSessionSnapshot>(raw) }.getOrNull()
    }

    private fun writeEncrypted(key: String, plaintext: String) {
        val blob = cipher.encrypt(plaintext)
        storage.putString("${key}_ct", blob.ciphertextBase64)
        storage.putString("${key}_iv", blob.ivBase64)
    }

    private fun readEncrypted(key: String): String? {
        val ct = storage.getString("${key}_ct") ?: return null
        val iv = storage.getString("${key}_iv") ?: return null
        return runCatching {
            cipher.decrypt(EncryptedSecretBlob(ciphertextBase64 = ct, ivBase64 = iv))
        }.getOrNull()
    }

    companion object {
        private const val PREFS_NAME = "terbet_auth_vault"
        private const val KEY_DEVICE_UUID = "device_uuid"
        private const val KEY_ACCESS_TOKEN = "access_token"
        private const val KEY_REFRESH_TOKEN = "refresh_token"
        private const val KEY_OFFLINE_TOKEN = "offline_entitlement_token"
        private const val KEY_SESSION_JSON = "session_snapshot_json"
        private const val DEFAULT_OFFLINE_GRACE_MS = 24L * 60L * 60L * 1000L

        fun create(context: Context, cryptoManager: KeystoreCryptoManager): TokenVault {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return TokenVault(
                storage = SharedPrefsTokenVaultStorage(prefs),
                cipher = KeystoreTokenCipher(cryptoManager)
            )
        }

        /**
         * Safely decodes the payload of Django's HMAC-signed `<base64url_json>.<signature>`
         * offline entitlement token and extracts `exp` (Unix seconds → epoch milliseconds).
         */
        fun parseOfflineTokenExpiryMs(token: String?): Long? {
            if (token.isNullOrBlank()) return null
            val payloadPart = token.substringBefore('.').trim()
            if (payloadPart.isBlank()) return null
            return runCatching {
                val decodedBytes = Base64.decode(
                    payloadPart,
                    Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
                )
                val obj = JSONObject(String(decodedBytes, StandardCharsets.UTF_8))
                val expSec = obj.optLong("exp", 0L)
                if (expSec > 0L) expSec * 1000L else null
            }.getOrNull()
        }
    }
}
