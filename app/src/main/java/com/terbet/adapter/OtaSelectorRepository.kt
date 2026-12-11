package com.terbet.adapter

import com.terbet.core.database.OtaSelectorCacheEntity
import com.terbet.core.database.OtaSelectorDao

/**
 * Coordinates SHA-256 verified OTA selector storage and per-(providerId, gameId) selector lookup.
 * Rejects tampered payloads silently and retains the last verified cache in SQLCipher Room.
 */
class OtaSelectorRepository(
    private val otaSelectorDao: OtaSelectorDao
) {
    /**
     * Verifies [rawPayloadJson] against [expectedSha256] in constant time and atomically
     * activates it in `ota_selector_cache` if valid.
     */
    suspend fun verifyAndCache(
        configVersion: String,
        rawPayloadJson: String,
        expectedSha256: String,
        nowMs: Long = System.currentTimeMillis()
    ): OtaVerificationResult {
        val result = OtaSelectorVerifier.verifyAndParse(rawPayloadJson, expectedSha256)
        if (result is OtaVerificationResult.Valid) {
            otaSelectorDao.activateSelectorCache(
                OtaSelectorCacheEntity(
                    configVersion = configVersion.ifBlank { result.parsed.version },
                    sha256Hash = result.sha256,
                    payloadJson = result.rawJson,
                    fetchedAt = nowMs,
                    isActive = 1
                )
            )
        }
        return result
    }

    /**
     * Loads the active cached OTA selector payload and resolves the JSON selector bundle
     * specifically tailored for ([providerId], [gameId]) to push into GeckoView `content_script.js`.
     */
    suspend fun getSelectorsJsonForGame(providerId: String, gameId: String): String? {
        val active = otaSelectorDao.getActiveSelectors() ?: return null
        val parsed = runCatching {
            OtaSelectorVerifier.parsePayloadUnchecked(active.payloadJson)
        }.getOrNull() ?: return null

        val resolved = parsed.resolveGameSelectors(providerId, gameId) ?: return null
        return OtaSelectorVerifier.encodeGameSelectorsJson(resolved)
    }

    suspend fun getActiveVersion(): String {
        return otaSelectorDao.getActiveSelectors()?.configVersion ?: "v2.4"
    }
}
