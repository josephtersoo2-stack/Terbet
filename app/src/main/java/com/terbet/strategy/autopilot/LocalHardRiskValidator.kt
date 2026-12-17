package com.terbet.strategy.autopilot

import com.terbet.core.network.MidGameActionDto

enum class AutonomyMode {
    COPILOT,
    SUPERVISED,
    FULL_AUTOPILOT;

    companion object {
        fun fromRaw(raw: String?): AutonomyMode {
            return entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SUPERVISED
        }
    }
}

data class LocalRiskValidationContext(
    val autonomyMode: AutonomyMode,
    val martingaleSwitchPolicy: String, // "FINISH_RECOVERY", "PARK_STEP", "CUT_LOSS"
    val fromTabHasInFlightBet: Boolean = false,
    val fromTabCurrentStep: Int = 1,
    val knownOpenTabIds: Set<String> = emptySet(),
    val knownStrategyIds: Set<String> = emptySet(),
    val isTargetPlanProposal: Boolean = false
)

sealed interface LocalRiskVerdict {
    data class ExecuteAuto(
        val sanitizedAction: MidGameActionDto,
        val wasClamped: Boolean = false,
        val note: String = ""
    ) : LocalRiskVerdict

    data class RequireUserApproval(
        val sanitizedAction: MidGameActionDto,
        val reason: String
    ) : LocalRiskVerdict

    data class Rejected(
        val reason: String
    ) : LocalRiskVerdict
}

/**
 * Independent On-Device Final Safety Gate (Task 6D.6).
 *
 * Every mid-game action returned by the backend PydanticAI agent (`POST /terbet-api/v1/agent/decide/`
 * or `/agent/chat/`) MUST pass through [LocalHardRiskValidator] before Android executes anything.
 *
 * Hard Non-Negotiable Rules:
 * 1. Never switch tabs while an in-flight bet is active on `from_tab_id`.
 * 2. Never switch tabs mid-Martingale recovery (`currentStep > 1`) when policy is `FINISH_RECOVERY`.
 * 3. `ADJUST_PARAMS` may only tune safe bounded parameters (`targetOdds` in `[1.05, 10.0]`,
 *    `waitBelowRounds` in `[0, 10]`, `lossCooldownRounds` in `[0, 5]`) and NEVER mutates
 *    `baseStake`, `maxSteps`, `lossMultiplier`, or `globalDailyStopLoss`.
 * 4. Respects Autonomy Mode (`COPILOT` -> `RequireUserApproval`; `SUPERVISED` -> auto-executes
 *    mid-game actions, requires approval for target plans; `FULL_AUTOPILOT` -> auto-executes).
 */
class LocalHardRiskValidator {

    fun validate(
        action: MidGameActionDto,
        context: LocalRiskValidationContext
    ): LocalRiskVerdict {
        val cmd = action.command.trim().uppercase()

        if (cmd == "HOLD") {
            return LocalRiskVerdict.ExecuteAuto(
                sanitizedAction = action.copy(command = "HOLD"),
                note = "Hold confirmed by local validator"
            )
        }

        // Rule 1 & 2: Tab-switching invariants
        if (cmd == "SWITCH_TAB") {
            if (context.fromTabHasInFlightBet) {
                return LocalRiskVerdict.Rejected(
                    "Blocked SWITCH_TAB: active tab has an unresolved in-flight bet."
                )
            }
            if (context.fromTabCurrentStep > 1 &&
                context.martingaleSwitchPolicy.equals("FINISH_RECOVERY", ignoreCase = true)
            ) {
                return LocalRiskVerdict.Rejected(
                    "Blocked SWITCH_TAB: active tab is mid-recovery (Step ${context.fromTabCurrentStep}) under FINISH_RECOVERY policy."
                )
            }
            val destTab = action.toTabId?.trim()
            if (destTab.isNullOrBlank()) {
                return LocalRiskVerdict.Rejected("Blocked SWITCH_TAB: destination to_tab_id is missing.")
            }
            if (context.knownOpenTabIds.isNotEmpty() && destTab !in context.knownOpenTabIds) {
                return LocalRiskVerdict.Rejected("Blocked SWITCH_TAB: destination tab '$destTab' is not open.")
            }
        }

        // Strategy assignment integrity
        if (cmd == "ASSIGN_STRATEGY") {
            val strategyId = action.strategyId?.trim()
            if (strategyId.isNullOrBlank()) {
                return LocalRiskVerdict.Rejected("Blocked ASSIGN_STRATEGY: strategy_id is missing.")
            }
            if (context.knownStrategyIds.isNotEmpty() && strategyId !in context.knownStrategyIds) {
                return LocalRiskVerdict.Rejected("Blocked ASSIGN_STRATEGY: unknown strategy '$strategyId'.")
            }
        }

        // Rule 3: Clamp ADJUST_PARAMS strictly within safe bounds (stake/maxSteps/stopLoss are never present or mutable)
        var sanitized = action.copy(command = cmd)
        var wasClamped = false
        if (cmd == "ADJUST_PARAMS") {
            val rawOdds = action.targetOdds
            val clampedOdds = rawOdds?.coerceIn(MIN_TARGET_ODDS, MAX_TARGET_ODDS)
            if (rawOdds != null && clampedOdds != rawOdds) wasClamped = true

            val rawWait = action.waitBelowRounds
            val clampedWait = rawWait?.coerceIn(MIN_WAIT_ROUNDS, MAX_WAIT_ROUNDS)
            if (rawWait != null && clampedWait != rawWait) wasClamped = true

            val rawCooldown = action.lossCooldownRounds ?: action.cooldownRounds
            val clampedCooldown = rawCooldown?.coerceIn(MIN_COOLDOWN_ROUNDS, MAX_COOLDOWN_ROUNDS)
            if (rawCooldown != null && clampedCooldown != rawCooldown) wasClamped = true

            if (clampedOdds == null && clampedWait == null && clampedCooldown == null) {
                return LocalRiskVerdict.Rejected("Blocked ADJUST_PARAMS: no valid bounded parameters supplied.")
            }

            sanitized = sanitized.copy(
                targetOdds = clampedOdds,
                waitBelowRounds = clampedWait,
                lossCooldownRounds = clampedCooldown,
                cooldownRounds = clampedCooldown
            )
        }

        if (cmd !in SUPPORTED_COMMANDS) {
            return LocalRiskVerdict.Rejected("Blocked unsupported AI command '$cmd'.")
        }

        // Rule 4: Autonomy Mode Gate
        return when (context.autonomyMode) {
            AutonomyMode.COPILOT -> LocalRiskVerdict.RequireUserApproval(
                sanitizedAction = sanitized,
                reason = "Co-Pilot Mode requires 1-tap approval before executing $cmd."
            )

            AutonomyMode.SUPERVISED -> {
                if (context.isTargetPlanProposal) {
                    LocalRiskVerdict.RequireUserApproval(
                        sanitizedAction = sanitized,
                        reason = "Supervised Mode requires 1-tap approval for new Target Plans."
                    )
                } else {
                    LocalRiskVerdict.ExecuteAuto(
                        sanitizedAction = sanitized,
                        wasClamped = wasClamped,
                        note = if (wasClamped) "Clamped parameters to local hard safety limits." else ""
                    )
                }
            }

            AutonomyMode.FULL_AUTOPILOT -> LocalRiskVerdict.ExecuteAuto(
                sanitizedAction = sanitized,
                wasClamped = wasClamped,
                note = if (wasClamped) "Full Autopilot executed with local hard-limit clamping." else "Full Autopilot executed."
            )
        }
    }

    companion object {
        const val MIN_TARGET_ODDS = 1.05
        const val MAX_TARGET_ODDS = 10.0
        const val MIN_WAIT_ROUNDS = 0
        const val MAX_WAIT_ROUNDS = 10
        const val MIN_COOLDOWN_ROUNDS = 0
        const val MAX_COOLDOWN_ROUNDS = 5

        private val SUPPORTED_COMMANDS = setOf(
            "SWITCH_TAB",
            "ASSIGN_STRATEGY",
            "ADJUST_PARAMS",
            "PAUSE_TAB",
            "RESUME_TAB",
            "UPDATE_ORCHESTRATOR_CONFIG",
            "UPDATE_TAB_STRATEGY_OVERRIDE",
            "UPDATE_ACCOUNT_SLICE",
            "CONTROL_TAB_LIFECYCLE",
            "HOLD"
        )
    }

    /**
     * Checks an AI-proposed mutation against user-configured hard ceilings (`UserOrchestratorConfig`).
     * Never allows autonomous silent override of `maxStepsCeiling`, `maxBaseStake`,
     * `maxAccountDailyStopLoss`, or `maxFleetDailyStopLoss` — instead returns a structured
     * [com.terbet.core.model.CeilingOverrideProposal] to trigger the Android Co-Pilot Confirmation Sheet.
     */
    fun checkOrchestratorCeilings(
        config: com.terbet.core.database.OrchestratorConfigEntity,
        proposedMaxSteps: Int? = null,
        proposedBaseStake: java.math.BigDecimal? = null,
        proposedAccountStopLoss: java.math.BigDecimal? = null,
        proposedFleetStopLoss: java.math.BigDecimal? = null,
        proposedSingleBetCap: java.math.BigDecimal? = null,
        proposalSummary: String = "AI Agent proposed raising a configured risk ceiling"
    ): com.terbet.core.model.CeilingOverrideProposal? {
        val violations = mutableListOf<com.terbet.core.model.CeilingViolationItem>()

        if (proposedMaxSteps != null && proposedMaxSteps > config.maxStepsCeiling) {
            violations.add(
                com.terbet.core.model.CeilingViolationItem(
                    field = "max_steps",
                    label = "Max Progression Steps",
                    currentCeiling = java.math.BigDecimal.valueOf(config.maxStepsCeiling.toLong()),
                    proposedValue = java.math.BigDecimal.valueOf(proposedMaxSteps.toLong())
                )
            )
        }
        if (proposedBaseStake != null && proposedBaseStake > config.maxBaseStake) {
            violations.add(
                com.terbet.core.model.CeilingViolationItem(
                    field = "max_base_stake",
                    label = "Base Stake Ceiling",
                    currentCeiling = config.maxBaseStake,
                    proposedValue = proposedBaseStake
                )
            )
        }
        if (proposedAccountStopLoss != null && proposedAccountStopLoss > config.maxAccountDailyStopLoss) {
            violations.add(
                com.terbet.core.model.CeilingViolationItem(
                    field = "account_daily_stop_loss",
                    label = "Account Daily Stop-Loss",
                    currentCeiling = config.maxAccountDailyStopLoss,
                    proposedValue = proposedAccountStopLoss
                )
            )
        }
        if (proposedFleetStopLoss != null && proposedFleetStopLoss > config.maxFleetDailyStopLoss) {
            violations.add(
                com.terbet.core.model.CeilingViolationItem(
                    field = "fleet_daily_stop_loss",
                    label = "Fleet Daily Stop-Loss",
                    currentCeiling = config.maxFleetDailyStopLoss,
                    proposedValue = proposedFleetStopLoss
                )
            )
        }
        val capCeiling = config.maxSingleBetCap
        if (proposedSingleBetCap != null && capCeiling != null && proposedSingleBetCap > capCeiling) {
            violations.add(
                com.terbet.core.model.CeilingViolationItem(
                    field = "max_single_bet_cap",
                    label = "Single Bet Cap",
                    currentCeiling = capCeiling,
                    proposedValue = proposedSingleBetCap
                )
            )
        }

        if (violations.isEmpty()) return null
        return com.terbet.core.model.CeilingOverrideProposal(
            proposalId = "cop_${System.currentTimeMillis()}",
            title = "Co-Pilot Risk Ceiling Approval",
            summary = proposalSummary,
            violations = violations,
            proposedMaxSteps = proposedMaxSteps?.takeIf { it > config.maxStepsCeiling },
            proposedMaxBaseStake = proposedBaseStake?.takeIf { it > config.maxBaseStake },
            proposedAccountStopLoss = proposedAccountStopLoss?.takeIf { it > config.maxAccountDailyStopLoss },
            proposedFleetStopLoss = proposedFleetStopLoss?.takeIf { it > config.maxFleetDailyStopLoss },
            proposedSingleBetCap = proposedSingleBetCap?.takeIf { capCeiling != null && it > capCeiling }
        )
    }
}

