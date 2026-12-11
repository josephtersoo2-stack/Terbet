package com.terbet.strategy.autopilot

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Phase 5 Cloud-Proxied LLM Orchestrator.
 *
 * Calls the authenticated PHP control-plane proxy (`POST /terbet-api/v1/ai/decide`) with a strict
 * 5-second timeout, parses the returned `AutopilotAction`, and validates it through [HardRiskValidator].
 * On any timeout, network failure, or malformed JSON, silently falls back to [RuleBasedOrchestrator].
 */
class LlmOrchestrator(
    private val riskValidator: HardRiskValidator,
    private val fallbackOrchestrator: RuleBasedOrchestrator,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val remoteDecide: suspend (snapshotJson: String) -> Result<String>
) : DecisionProvider {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override suspend fun evaluate(snapshot: AutopilotSnapshot): ValidatedAutopilotDecision {
        val snapshotJson = json.encodeToString(snapshot)
        val remoteResult = withTimeoutOrNull(timeoutMs) {
            runCatching { remoteDecide(snapshotJson) }.getOrElse { Result.failure(it) }
        }

        val rawResponse = remoteResult?.getOrNull()
        if (rawResponse.isNullOrBlank()) {
            val fallback = fallbackOrchestrator.evaluate(snapshot)
            return fallback.copy(
                sandboxNote = "LLM timeout/offline — silent fallback to RuleBasedOrchestrator"
            )
        }

        val parsedAction = runCatching {
            json.decodeFromString<AutopilotAction>(rawResponse)
        }.getOrNull()

        if (parsedAction == null) {
            val fallback = fallbackOrchestrator.evaluate(snapshot)
            return fallback.copy(
                sandboxNote = "Malformed LLM JSON — silent fallback to RuleBasedOrchestrator"
            )
        }

        return riskValidator.validate(parsedAction, snapshot)
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 5_000L
    }
}
