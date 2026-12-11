package com.terbet.adapter

import com.terbet.core.security.Sha256Util
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

@Serializable
data class PanelDomSelectors(
    val stakeInput: String = "",
    val betBtn: String = "",
    val cashoutBtn: String = "",
    val autoCashoutToggle: String = "",
    val autoCashoutInput: String = ""
)

@Serializable
data class GameDomSelectors(
    val balance: String = "",
    val multiplier: String = "",
    val waitingIndicator: String = "",
    val crashedIndicator: String = "",
    val historyStrip: String = "",
    val oneTapModal: String = "",
    val oneTapConfirmBtn: String = "",
    val p1: PanelDomSelectors = PanelDomSelectors(),
    val p2: PanelDomSelectors = PanelDomSelectors()
)

@Serializable
data class ProviderSelectorBundle(
    val balance: String = "",
    val multiplier: String = "",
    val betInput: String = "",
    val cashoutButton: String = ""
)

@Serializable
data class OtaSelectorPayload(
    val version: String,
    val providers: Map<String, ProviderSelectorBundle> = emptyMap(),
    val providerGames: Map<String, Map<String, GameDomSelectors>> = emptyMap()
) {
    /**
     * Resolves selectors for a specific (providerId, gameId) pair, falling back to the
     * first game under that provider or the legacy flat provider bundle when needed.
     */
    fun resolveGameSelectors(providerId: String, gameId: String): GameDomSelectors? {
        val normalizedProvider = providerId.uppercase()
        val normalizedGame = gameId.uppercase()

        val gamesForProvider = providerGames[providerId]
            ?: providerGames.entries.firstOrNull { it.key.equals(normalizedProvider, ignoreCase = true) }?.value

        if (!gamesForProvider.isNullOrEmpty()) {
            gamesForProvider[gameId]?.let { return it }
            gamesForProvider.entries.firstOrNull { it.key.equals(normalizedGame, ignoreCase = true) }?.value?.let {
                return it
            }
            gamesForProvider.values.firstOrNull()?.let { return it }
        }

        val legacy = providers[providerId]
            ?: providers.entries.firstOrNull { it.key.equals(normalizedProvider, ignoreCase = true) }?.value
            ?: return null

        return GameDomSelectors(
            balance = legacy.balance,
            multiplier = legacy.multiplier,
            p1 = PanelDomSelectors(
                stakeInput = legacy.betInput,
                cashoutBtn = legacy.cashoutButton
            )
        )
    }
}

sealed interface OtaVerificationResult {
    data class Valid(val parsed: OtaSelectorPayload, val rawJson: String, val sha256: String) : OtaVerificationResult
    data class Rejected(val reason: String) : OtaVerificationResult
}

/**
 * Verifies constant-time SHA-256 integrity of OTA site selector JSON before caching into ota_selector_cache.
 * Supports both canonical nested (`providers[providerId][gameId]`) and legacy flat provider schemas.
 */
object OtaSelectorVerifier {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun verifyAndParse(rawPayloadJson: String, expectedSha256: String): OtaVerificationResult {
        if (rawPayloadJson.isBlank()) {
            return OtaVerificationResult.Rejected("Empty OTA selector payload")
        }
        val normalizedHash = expectedSha256.trim().lowercase()
        if (normalizedHash.length != 64 || !normalizedHash.all { it in '0'..'9' || it in 'a'..'f' }) {
            return OtaVerificationResult.Rejected("Invalid SHA-256 digest format")
        }
        if (!Sha256Util.verifyHex(rawPayloadJson, normalizedHash)) {
            return OtaVerificationResult.Rejected("SHA-256 integrity mismatch — tampered or corrupted payload")
        }
        return try {
            val parsed = parsePayloadUnchecked(rawPayloadJson)
            OtaVerificationResult.Valid(
                parsed = parsed,
                rawJson = rawPayloadJson,
                sha256 = normalizedHash
            )
        } catch (e: Exception) {
            OtaVerificationResult.Rejected("Malformed selector JSON: ${e.message}")
        }
    }

    fun parsePayloadUnchecked(rawPayloadJson: String): OtaSelectorPayload {
        val root = json.parseToJsonElement(rawPayloadJson).jsonObject
        val version = root.stringField("config_version")
            ?: root.stringField("version")
            ?: error("Missing version/config_version field")

        val providersObj = root["providers"]?.jsonObject ?: JsonObject(emptyMap())
        val legacyProviders = linkedMapOf<String, ProviderSelectorBundle>()
        val nestedProviderGames = linkedMapOf<String, Map<String, GameDomSelectors>>()

        for ((providerId, providerElem) in providersObj) {
            val pObj = providerElem as? JsonObject ?: continue
            val isFlatLegacy = pObj.containsKey("balance") ||
                pObj.containsKey("multiplier") ||
                pObj.containsKey("betInput") ||
                pObj.containsKey("cashoutButton")

            if (isFlatLegacy) {
                val bundle = ProviderSelectorBundle(
                    balance = pObj.stringField("balance").orEmpty(),
                    multiplier = pObj.stringField("multiplier").orEmpty(),
                    betInput = pObj.stringField("betInput").orEmpty(),
                    cashoutButton = pObj.stringField("cashoutButton").orEmpty()
                )
                legacyProviders[providerId] = bundle
            } else {
                val gameMap = linkedMapOf<String, GameDomSelectors>()
                for ((gameId, gameElem) in pObj) {
                    val gObj = gameElem as? JsonObject ?: continue
                    val gameSelectors = parseGameSelectors(gObj)
                    gameMap[gameId] = gameSelectors
                    // Also populate legacy summary for first game so older callers still work seamlessly
                    if (!legacyProviders.containsKey(providerId)) {
                        legacyProviders[providerId] = ProviderSelectorBundle(
                            balance = gameSelectors.balance,
                            multiplier = gameSelectors.multiplier,
                            betInput = gameSelectors.p1.stakeInput,
                            cashoutButton = gameSelectors.p1.cashoutBtn
                        )
                    }
                }
                if (gameMap.isNotEmpty()) {
                    nestedProviderGames[providerId] = gameMap
                }
            }
        }

        return OtaSelectorPayload(
            version = version,
            providers = legacyProviders,
            providerGames = nestedProviderGames
        )
    }

    fun encodeGameSelectorsJson(selectors: GameDomSelectors): String =
        json.encodeToString(selectors)

    private fun parseGameSelectors(obj: JsonObject): GameDomSelectors {
        val p1Obj = obj["p1"] as? JsonObject
        val p2Obj = obj["p2"] as? JsonObject
        return GameDomSelectors(
            balance = obj.stringField("balance").orEmpty(),
            multiplier = obj.stringField("multiplier").orEmpty(),
            waitingIndicator = obj.stringField("waitingIndicator").orEmpty(),
            crashedIndicator = obj.stringField("crashedIndicator").orEmpty(),
            historyStrip = obj.stringField("historyStrip").orEmpty(),
            oneTapModal = obj.stringField("oneTapModal").orEmpty(),
            oneTapConfirmBtn = obj.stringField("oneTapConfirmBtn").orEmpty(),
            p1 = parsePanelSelectors(p1Obj),
            p2 = parsePanelSelectors(p2Obj)
        )
    }

    private fun parsePanelSelectors(obj: JsonObject?): PanelDomSelectors {
        if (obj == null) return PanelDomSelectors()
        return PanelDomSelectors(
            stakeInput = obj.stringField("stakeInput").orEmpty(),
            betBtn = obj.stringField("betBtn").orEmpty(),
            cashoutBtn = obj.stringField("cashoutBtn").orEmpty(),
            autoCashoutToggle = obj.stringField("autoCashoutToggle").orEmpty(),
            autoCashoutInput = obj.stringField("autoCashoutInput").orEmpty()
        )
    }

    private fun JsonObject.stringField(key: String): String? {
        val elem: JsonElement = this[key] ?: return null
        return (elem as? JsonPrimitive)?.contentOrNull
    }
}
