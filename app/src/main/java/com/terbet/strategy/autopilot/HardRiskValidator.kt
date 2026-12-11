package com.terbet.strategy.autopilot

/**
 * Non-bypassable local Kotlin Risk Sandbox for Phase 5 Autopilot Orchestration.
 *
 * Guarantees:
 * - Rule 1: Strictly allows ONLY high-level commands (`KEEP_CURRENT`, `SWITCH_TAB`,
 *   `PAUSE_GAME`, `RESUME_GAME`). Any unknown command or parameter mutation attempt
 *   (`baseStake`, `maxSteps`, `lossMultiplier`, `globalDailyStopLoss`) is rejected.
 * - Rule 2: Blocks `SWITCH_TAB` while any `in_flight_bet_journal` row is `PENDING`
 *   on the active tab OR while the active tab is mid-recovery (`activeCurrentStep > 1`).
 *   Also ensures `targetTabId` exists in `openGames` and is not already `COMPLETED`/`LOCKED`.
 */
class HardRiskValidator {

    fun validate(
        candidate: AutopilotAction,
        snapshot: AutopilotSnapshot
    ): ValidatedAutopilotDecision {
        val normalizedCmd = candidate.command.trim().uppercase()

        // Rule 1: Strict command allowlist
        if (normalizedCmd !in ALLOWED_COMMANDS) {
            return ValidatedAutopilotDecision(
                action = AutopilotAction(
                    command = CMD_KEEP_CURRENT,
                    targetTabId = snapshot.activeTabId,
                    reason = "Blocked unauthorized autopilot command '$normalizedCmd'"
                ),
                wasModifiedBySandbox = true,
                sandboxNote = "Rule 1 violation: command '$normalizedCmd' not in allowlist"
            )
        }

        if (normalizedCmd == CMD_SWITCH_TAB) {
            val activeGame = snapshot.openGames.firstOrNull { it.tabId == snapshot.activeTabId }
            val hasPending = snapshot.activeHasPendingBet || (activeGame?.hasPendingBet == true)
            val currentStep = maxOf(snapshot.activeCurrentStep, activeGame?.currentStep ?: 1)

            // Rule 2a: Never interrupt an in-flight PENDING bet
            if (hasPending) {
                return ValidatedAutopilotDecision(
                    action = AutopilotAction(
                        command = CMD_KEEP_CURRENT,
                        targetTabId = snapshot.activeTabId,
                        reason = "Blocked SWITCH_TAB while active tab has a PENDING in-flight bet"
                    ),
                    wasModifiedBySandbox = true,
                    sandboxNote = "Rule 2 violation: active tab has PENDING bet"
                )
            }

            // Rule 2b: Never interrupt mid-recovery progression (step > 1)
            if (currentStep > 1) {
                return ValidatedAutopilotDecision(
                    action = AutopilotAction(
                        command = CMD_KEEP_CURRENT,
                        targetTabId = snapshot.activeTabId,
                        reason = "Blocked SWITCH_TAB mid-recovery (Step $currentStep > 1)"
                    ),
                    wasModifiedBySandbox = true,
                    sandboxNote = "Rule 2 violation: active tab mid-recovery at step $currentStep"
                )
            }

            // Rule 2c: Target tab must exist and be eligible (not COMPLETED/LOCKED)
            val targetId = candidate.targetTabId?.trim()
            val targetGame = snapshot.openGames.firstOrNull { it.tabId == targetId }
            if (targetId.isNullOrBlank() || targetGame == null) {
                return ValidatedAutopilotDecision(
                    action = AutopilotAction(
                        command = CMD_KEEP_CURRENT,
                        targetTabId = snapshot.activeTabId,
                        reason = "Blocked SWITCH_TAB to unknown tab '$targetId'"
                    ),
                    wasModifiedBySandbox = true,
                    sandboxNote = "Rule 2 violation: invalid targetTabId '$targetId'"
                )
            }

            if (targetGame.splitStatus.equals("COMPLETED", true) || targetGame.splitStatus.equals("LOCKED", true)) {
                return ValidatedAutopilotDecision(
                    action = AutopilotAction(
                        command = CMD_KEEP_CURRENT,
                        targetTabId = snapshot.activeTabId,
                        reason = "Blocked SWITCH_TAB to already ${targetGame.splitStatus} split"
                    ),
                    wasModifiedBySandbox = true,
                    sandboxNote = "Rule 2 violation: target split is ${targetGame.splitStatus}"
                )
            }

            return ValidatedAutopilotDecision(
                action = AutopilotAction(
                    command = CMD_SWITCH_TAB,
                    targetTabId = targetGame.tabId,
                    reason = candidate.reason.ifBlank { "Switching to ${targetGame.gameId}" }
                ),
                wasModifiedBySandbox = false
            )
        }

        // KEEP_CURRENT, PAUSE_GAME, RESUME_GAME
        val safeTarget = candidate.targetTabId?.takeIf { id ->
            snapshot.openGames.any { it.tabId == id }
        } ?: snapshot.activeTabId

        return ValidatedAutopilotDecision(
            action = AutopilotAction(
                command = normalizedCmd,
                targetTabId = safeTarget,
                reason = candidate.reason.ifBlank { "Validated $normalizedCmd" }
            ),
            wasModifiedBySandbox = false
        )
    }

    companion object {
        const val CMD_KEEP_CURRENT = "KEEP_CURRENT"
        const val CMD_SWITCH_TAB = "SWITCH_TAB"
        const val CMD_PAUSE_GAME = "PAUSE_GAME"
        const val CMD_RESUME_GAME = "RESUME_GAME"

        val ALLOWED_COMMANDS = setOf(
            CMD_KEEP_CURRENT,
            CMD_SWITCH_TAB,
            CMD_PAUSE_GAME,
            CMD_RESUME_GAME
        )
    }
}
