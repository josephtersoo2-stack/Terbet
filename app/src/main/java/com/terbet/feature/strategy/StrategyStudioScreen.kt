package com.terbet.feature.strategy

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.terbet.app.TerBetUiState
import com.terbet.core.designsystem.PillTone
import com.terbet.core.designsystem.SegmentedSelector
import com.terbet.core.designsystem.StatusPill
import com.terbet.core.designsystem.TerBetCard
import com.terbet.core.designsystem.TerBetThemeTokens
import com.terbet.core.model.ColdResumeMode
import com.terbet.core.model.ColdResumeStepPolicy
import com.terbet.core.model.MaxStepLossAction
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.PanelAssignment
import com.terbet.core.model.ProgressionMode
import com.terbet.core.model.StrategyConfig
import com.terbet.core.model.StrategyType
import com.terbet.strategy.PaperSimulationSummary
import com.terbet.strategy.engine.ProgressionCalculator
import com.terbet.strategy.model.CustomLadderStep
import com.terbet.strategy.model.ExtraStrategyConfig

private enum class TriggerDirectionOption(val code: String, val label: String) {
    BELOW("BELOW", "Below X"),
    ABOVE("ABOVE", "Momentum ≥ X")
}

private data class EditableLadderRow(
    val step: Int,
    val stakeText: String,
    val oddsText: String
)

@Composable
fun StrategyStudioScreen(
    state: TerBetUiState,
    progressionCalculator: ProgressionCalculator,
    initialStrategyId: String? = null,
    onConsumeInitialStrategyId: () -> Unit = {},
    onSaveAndSync: (StrategyConfig) -> Unit,
    onCreateNewStrategy: (String, StrategyType) -> Unit,
    onAssignToTarget: (targetId: String, strategyId: String) -> Unit = { _, _ -> },
    onOpenTargets: () -> Unit = {},
    onLaunchPaperTest: (StrategyConfig) -> Unit,
    onRunBacktest: (StrategyConfig) -> Unit,
    onDismissSimulation: () -> Unit
) {
    val ext = TerBetThemeTokens.colors
    var selectedStrategyId by remember { mutableStateOf(initialStrategyId ?: state.strategies.firstOrNull()?.id ?: "") }
    LaunchedEffect(initialStrategyId) {
        if (!initialStrategyId.isNullOrBlank()) {
            selectedStrategyId = initialStrategyId
            onConsumeInitialStrategyId()
        }
    }
    val activeStrategy = state.strategies.firstOrNull { it.id == selectedStrategyId }
        ?: state.strategies.firstOrNull()

    // Core editable fields
    var targetOddsInput by remember { mutableStateOf("1.50") }
    var waitBelowInput by remember { mutableStateOf("1.50") }
    var consecutiveRoundsInput by remember { mutableStateOf("3") }
    var lossCooldownInput by remember { mutableStateOf("1") }
    var skipInstantCrash by remember { mutableStateOf(true) }
    var triggerDirection by remember { mutableStateOf(TriggerDirectionOption.BELOW) }

    var baseStakeInput by remember { mutableStateOf("100") }
    var lossMultiplierInput by remember { mutableStateOf("2.20") }
    var maxStepsInput by remember { mutableStateOf("6") }
    var panelAssignment by remember { mutableStateOf(PanelAssignment.PANEL_1) }

    // Strategy-specific editable fields
    var panel2StakeInput by remember { mutableStateOf("100") }
    var panel2OddsInput by remember { mutableStateOf("3.00") }
    var paroliWinMultInput by remember { mutableStateOf("2.00") }
    var paroliTargetStreakInput by remember { mutableStateOf("3") }
    var dAlembertLossUnitInput by remember { mutableStateOf("50") }
    var dAlembertWinUnitInput by remember { mutableStateOf("50") }
    var dAlembertCeilingInput by remember { mutableStateOf("2000") }
    var enableVolatilityFilter by remember { mutableStateOf(false) }
    var volatilityLookbackInput by remember { mutableStateOf("20") }
    var volatilityMinHitRateInput by remember { mutableStateOf("45") }
    val ladderRows = remember { mutableStateListOf<EditableLadderRow>() }

    // Pass 2 Progression, Panel Slot, Cold-Wave & Risk Calculator fields
    var progressionMode by remember { mutableStateOf(ProgressionMode.UNIFORM_MULTIPLIER) }
    var betPanelIndex by remember { mutableStateOf(1) }
    var targetNetMarginInput by remember { mutableStateOf("0") }
    var pivotStepInput by remember { mutableStateOf("3") }
    var tier1MultInput by remember { mutableStateOf("2.20") }
    var tier2MultInput by remember { mutableStateOf("2.50") }
    var roundingIncrementInput by remember { mutableStateOf("10") }
    var maxSingleBetCapInput by remember { mutableStateOf("15000") }
    var maxSequenceRiskPctInput by remember { mutableStateOf("40") }
    var onMaxStepLossAction by remember { mutableStateOf(MaxStepLossAction.STOP_AND_ALERT) }

    var coldPauseEnabled by remember { mutableStateOf(true) }
    var coldPauseAfterStepInput by remember { mutableStateOf("3") }
    var clusterWindowInput by remember { mutableStateOf("6") }
    var clusterMinHitsInput by remember { mutableStateOf("5") }
    var coldResumeMode by remember { mutableStateOf(ColdResumeMode.CONSECUTIVE_CLEARS) }
    var clearsRequiredInput by remember { mutableStateOf("2") }
    var cooldownRoundsInput by remember { mutableStateOf("4") }
    var cooldownMinutesInput by remember { mutableStateOf("5") }
    var resumeStepPolicy by remember { mutableStateOf(ColdResumeStepPolicy.RESUME_NEXT_STEP) }
    var referenceWalletInput by remember { mutableStateOf("50000") }

    // Collapsible Section states (2 open + 2 collapsed initially for zero cognitive overload)
    var triggerSectionExpanded by remember { mutableStateOf(true) }
    var progressionSectionExpanded by remember { mutableStateOf(true) }
    var coldWaveSectionExpanded by remember { mutableStateOf(false) }
    var riskSectionExpanded by remember { mutableStateOf(false) }

    // Exit & Safety limits
    var takeProfitInput by remember { mutableStateOf("4000") }
    var stopLossInput by remember { mutableStateOf("3000") }
    var showNewDialog by remember { mutableStateOf(false) }

    LaunchedEffect(activeStrategy?.id, activeStrategy?.updatedAt) {
        activeStrategy?.let { s ->
            selectedStrategyId = s.id
            targetOddsInput = s.targetOdds.toPlainString()
            waitBelowInput = s.waitBelowOdds.toPlainString()
            consecutiveRoundsInput = s.consecutiveRounds.toString()
            lossCooldownInput = s.lossCooldownRounds.toString()
            skipInstantCrash = s.skipInstantCrash
            baseStakeInput = s.baseStake.stripTrailingZeros().toPlainString()
            lossMultiplierInput = s.lossMultiplier.toPlainString()
            maxStepsInput = s.maxSteps.toString()
            panelAssignment = s.panelAssignment
            progressionMode = s.progressionMode
            betPanelIndex = s.betPanelIndex.coerceIn(1, 3)
            coldPauseEnabled = s.coldPauseEnabled
            coldPauseAfterStepInput = s.coldPauseAfterStep.toString()
            maxSingleBetCapInput = s.maxSingleBetCap.stripTrailingZeros().toPlainString()
            maxSequenceRiskPctInput = s.maxSequenceRiskPctWallet.stripTrailingZeros().toPlainString()
            onMaxStepLossAction = s.onMaxStepLossAction
            takeProfitInput = s.takeProfit.stripTrailingZeros().toPlainString()
            stopLossInput = s.stopLoss.stripTrailingZeros().toPlainString()

            val extra = progressionCalculator.parseExtra(s.extraConfigJson)
            triggerDirection = if (extra.triggerDirection.equals("ABOVE", true)) {
                TriggerDirectionOption.ABOVE
            } else {
                TriggerDirectionOption.BELOW
            }
            panel2StakeInput = MoneyMath.ngn(extra.panel2Stake).stripTrailingZeros().toPlainString()
            panel2OddsInput = MoneyMath.ngn(extra.panel2TargetOdds).toPlainString()
            paroliWinMultInput = MoneyMath.ngn(extra.paroliWinMultiplier).toPlainString()
            paroliTargetStreakInput = extra.paroliTargetStreak.toString()
            dAlembertLossUnitInput = MoneyMath.ngn(extra.dAlembertLossUnit).stripTrailingZeros().toPlainString()
            dAlembertWinUnitInput = MoneyMath.ngn(extra.dAlembertWinUnit).stripTrailingZeros().toPlainString()
            dAlembertCeilingInput = MoneyMath.ngn(extra.dAlembertMaxCeiling).stripTrailingZeros().toPlainString()
            enableVolatilityFilter = s.type == StrategyType.VOLATILITY_PAUSE || extra.enableVolatilityFilter
            volatilityLookbackInput = extra.volatilityLookbackRounds.toString()
            volatilityMinHitRateInput = extra.volatilityMinHitRatePercent.toString()
            tier1MultInput = extra.progressionTier1Multiplier
            tier2MultInput = extra.progressionTier2Multiplier
            pivotStepInput = extra.progressionPivotStep.toString()
            targetNetMarginInput = extra.targetNetMarginPerWin
            roundingIncrementInput = extra.stakeRoundingIncrement
            clusterWindowInput = extra.coldClusterWindowRounds.toString()
            clusterMinHitsInput = extra.coldClusterMinLowHits.toString()
            coldResumeMode = runCatching { ColdResumeMode.valueOf(extra.coldResumeMode) }.getOrDefault(ColdResumeMode.CONSECUTIVE_CLEARS)
            clearsRequiredInput = extra.coldConsecutiveClearsRequired.toString()
            cooldownRoundsInput = extra.coldCooldownRounds.toString()
            cooldownMinutesInput = extra.coldCooldownMinutes.toString()
            resumeStepPolicy = runCatching { ColdResumeStepPolicy.valueOf(extra.coldResumeStepPolicy) }.getOrDefault(ColdResumeStepPolicy.RESUME_NEXT_STEP)

            ladderRows.clear()
            val parsedLadder = progressionCalculator.parseLadder(s.customLadderJson).ifEmpty {
                progressionCalculator.defaultRecoveryLadder(s.baseStake, s.targetOdds)
            }
            parsedLadder.forEachIndexed { idx, step ->
                ladderRows.add(
                    EditableLadderRow(
                        step = idx + 1,
                        stakeText = MoneyMath.ngn(step.stake).stripTrailingZeros().toPlainString(),
                        oddsText = MoneyMath.ngn(step.targetOdds).toPlainString()
                    )
                )
            }
        }
    }

    fun buildEditedStrategy(): StrategyConfig? {
        val base = activeStrategy ?: return null
        val prevExtra = progressionCalculator.parseExtra(base.extraConfigJson)
        val extra = ExtraStrategyConfig(
            panel2Stake = MoneyMath.safeParseNgn(panel2StakeInput, MoneyMath.ngn(100)).toDouble(),
            panel2TargetOdds = MoneyMath.safeParseNgn(panel2OddsInput, MoneyMath.ngn("3.00")).max(MoneyMath.MIN_ODDS).toDouble(),
            paroliWinMultiplier = MoneyMath.safeParseNgn(paroliWinMultInput, MoneyMath.ngn("2.00")).max(MoneyMath.ONE).toDouble(),
            paroliTargetStreak = (paroliTargetStreakInput.toIntOrNull() ?: 3).coerceIn(1, 10),
            dAlembertLossUnit = MoneyMath.safeParseNgn(dAlembertLossUnitInput, MoneyMath.ngn(50)).toDouble(),
            dAlembertWinUnit = MoneyMath.safeParseNgn(dAlembertWinUnitInput, MoneyMath.ngn(50)).toDouble(),
            dAlembertMaxCeiling = MoneyMath.safeParseNgn(dAlembertCeilingInput, MoneyMath.ngn(2000)).toDouble(),
            volatilityLookbackRounds = (volatilityLookbackInput.toIntOrNull() ?: 20).coerceIn(5, 40),
            volatilityMinHitRatePercent = (volatilityMinHitRateInput.toIntOrNull() ?: 45).coerceIn(10, 95),
            enableVolatilityFilter = base.type == StrategyType.VOLATILITY_PAUSE || enableVolatilityFilter,
            triggerDirection = triggerDirection.code,
            progressionTier1Multiplier = MoneyMath.safeParseNgn(tier1MultInput, MoneyMath.ngn("2.20")).max(MoneyMath.ONE).toPlainString(),
            progressionTier2Multiplier = MoneyMath.safeParseNgn(tier2MultInput, MoneyMath.ngn("2.50")).max(MoneyMath.ONE).toPlainString(),
            progressionPivotStep = (pivotStepInput.toIntOrNull() ?: 3).coerceIn(1, 10),
            targetNetMarginPerWin = MoneyMath.safeParseNgn(targetNetMarginInput, MoneyMath.ZERO).max(MoneyMath.ZERO).toPlainString(),
            stakeRoundingIncrement = MoneyMath.safeParseNgn(roundingIncrementInput, MoneyMath.ngn(10)).max(MoneyMath.ZERO).toPlainString(),
            coldClusterWindowRounds = (clusterWindowInput.toIntOrNull() ?: 6).coerceIn(2, 30),
            coldClusterMinLowHits = (clusterMinHitsInput.toIntOrNull() ?: 5).coerceIn(1, 30),
            coldResumeMode = coldResumeMode.name,
            coldConsecutiveClearsRequired = (clearsRequiredInput.toIntOrNull() ?: 2).coerceIn(1, 10),
            coldCooldownRounds = (cooldownRoundsInput.toIntOrNull() ?: 4).coerceIn(1, 50),
            coldCooldownMinutes = (cooldownMinutesInput.toIntOrNull() ?: 5).coerceIn(1, 120),
            coldResumeStepPolicy = resumeStepPolicy.name,
            providerOverridesJson = prevExtra.providerOverridesJson
        )
        val ladderJson = if (base.type == StrategyType.RECOVERY_LADDER || progressionMode == ProgressionMode.CUSTOM_STEP_TABLE) {
            val steps = ladderRows.mapIndexed { idx, row ->
                CustomLadderStep(
                    step = idx + 1,
                    stake = MoneyMath.clampStake(MoneyMath.safeParseNgn(row.stakeText, base.baseStake)).toDouble(),
                    targetOdds = MoneyMath.safeParseNgn(row.oddsText, base.targetOdds).max(MoneyMath.MIN_ODDS).toDouble()
                )
            }
            progressionCalculator.encodeLadder(steps)
        } else {
            base.customLadderJson
        }
        val effectiveMaxSteps = if ((base.type == StrategyType.RECOVERY_LADDER || progressionMode == ProgressionMode.CUSTOM_STEP_TABLE) && ladderRows.isNotEmpty()) {
            ladderRows.size
        } else {
            (maxStepsInput.toIntOrNull() ?: base.maxSteps).coerceIn(1, 20)
        }
        return base.copy(
            targetOdds = MoneyMath.safeParseNgn(targetOddsInput, base.targetOdds).max(MoneyMath.MIN_ODDS),
            waitBelowOdds = MoneyMath.safeParseNgn(waitBelowInput, base.waitBelowOdds).max(MoneyMath.MIN_ODDS),
            consecutiveRounds = (consecutiveRoundsInput.toIntOrNull() ?: base.consecutiveRounds).coerceIn(0, 20),
            lossCooldownRounds = (lossCooldownInput.toIntOrNull() ?: base.lossCooldownRounds).coerceIn(0, 10),
            skipInstantCrash = skipInstantCrash,
            baseStake = MoneyMath.clampStake(MoneyMath.safeParseNgn(baseStakeInput, base.baseStake)),
            lossMultiplier = MoneyMath.safeParseNgn(lossMultiplierInput, base.lossMultiplier).max(MoneyMath.ONE),
            maxSteps = effectiveMaxSteps,
            panelAssignment = if (base.type == StrategyType.DUAL_HEDGE) PanelAssignment.DUAL else panelAssignment,
            progressionMode = progressionMode,
            betPanelIndex = betPanelIndex.coerceIn(1, 3),
            coldPauseEnabled = coldPauseEnabled,
            coldPauseAfterStep = (coldPauseAfterStepInput.toIntOrNull() ?: base.coldPauseAfterStep).coerceIn(1, 10),
            maxSingleBetCap = MoneyMath.clampStake(MoneyMath.safeParseNgn(maxSingleBetCapInput, base.maxSingleBetCap)),
            maxSequenceRiskPctWallet = MoneyMath.safeParseNgn(maxSequenceRiskPctInput, base.maxSequenceRiskPctWallet)
                .max(MoneyMath.ngn(1)).min(MoneyMath.ngn(100)),
            onMaxStepLossAction = onMaxStepLossAction,
            takeProfit = MoneyMath.safeParseNgn(takeProfitInput, base.takeProfit),
            stopLoss = MoneyMath.safeParseNgn(stopLossInput, base.stopLoss),
            customLadderJson = ladderJson,
            extraConfigJson = progressionCalculator.encodeExtra(extra)
        )
    }

    val liveDraft = buildEditedStrategy()
    val refWalletAmount = remember(referenceWalletInput) {
        MoneyMath.safeParseNgn(referenceWalletInput, MoneyMath.ngn(50000)).max(MoneyMath.ngn(100))
    }
    val liveLadderRows = remember(
        activeStrategy?.id,
        activeStrategy?.type,
        targetOddsInput,
        baseStakeInput,
        lossMultiplierInput,
        maxStepsInput,
        panelAssignment,
        betPanelIndex,
        progressionMode,
        targetNetMarginInput,
        pivotStepInput,
        tier1MultInput,
        tier2MultInput,
        roundingIncrementInput,
        maxSingleBetCapInput,
        maxSequenceRiskPctInput,
        panel2StakeInput,
        dAlembertLossUnitInput,
        dAlembertCeilingInput,
        ladderRows.toList(),
        refWalletAmount
    ) {
        liveDraft?.let { progressionCalculator.generateLadderPreview(it, refWalletAmount) } ?: emptyList()
    }
    val maxExposure = remember(liveLadderRows, liveDraft) {
        liveLadderRows.lastOrNull()?.cumulativeSpent
            ?: liveDraft?.let { progressionCalculator.computeMaxExposure(it) }
            ?: MoneyMath.ZERO
    }
    val parsedStopLoss = MoneyMath.safeParseNgn(stopLossInput, MoneyMath.ngn(3000))
    val exposureExceedsStopLoss = maxExposure > parsedStopLoss && parsedStopLoss > MoneyMath.ZERO
    val netProfitMultiplierHint = MoneyMath.safeParseNgn(targetOddsInput, MoneyMath.ngn("1.50"))
        .subtract(MoneyMath.ONE)
        .max(MoneyMath.ZERO)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 0. Active Target Link Strip (connects Strategy Studio <-> Targets workflow)
            val dailyTarget = state.targets.firstOrNull { it.timeframe == com.terbet.core.model.TargetTimeframe.DAILY }
                ?: state.targets.firstOrNull()
            if (dailyTarget != null && activeStrategy != null) {
                val isLinkedToDaily = dailyTarget.strategyId == activeStrategy.id
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isLinkedToDaily) ext.profitPillBg else ext.surfaceInput,
                    border = BorderStroke(
                        1.dp,
                        if (isLinkedToDaily) ext.profitEmerald.copy(alpha = 0.5f) else ext.borderSubtle
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("strategy_target_link_bar")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .clickable { onOpenTargets() }
                        ) {
                            Icon(
                                imageVector = Icons.Filled.TrackChanges,
                                contentDescription = null,
                                tint = if (isLinkedToDaily) ext.profitEmerald else ext.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (isLinkedToDaily) {
                                    "Linked to '${dailyTarget.title.ifBlank { dailyTarget.timeframe.label }}'"
                                } else {
                                    "Target: ${dailyTarget.title.ifBlank { dailyTarget.timeframe.label }}"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = ext.textPrimary,
                                maxLines = 1
                            )
                        }
                        if (!isLinkedToDaily) {
                            TextButton(
                                onClick = { onAssignToTarget(dailyTarget.id, activeStrategy.id) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.testTag("strategy_link_to_target_button")
                            ) {
                                Text("Use for Target", style = MaterialTheme.typography.labelLarge, color = ext.profitEmerald)
                            }
                        } else {
                            StatusPill(text = "Active", tone = PillTone.EMERALD)
                        }
                    }
                }
            }

            // 1. Header + Backtest + New
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = null,
                        tint = ext.textPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = stringResource(id = R.string.strategy_studio_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = ext.textPrimary
                    )
                    StatusPill(
                        text = if (activeStrategy?.syncedToCloud == true) "Synced" else "Draft",
                        tone = if (activeStrategy?.syncedToCloud == true) PillTone.EMERALD else PillTone.AMBER,
                        leadingIcon = Icons.Filled.CloudDone
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { buildEditedStrategy()?.let(onRunBacktest) },
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, ext.borderSubtle),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("strategy_backtest_button")
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(2.dp))
                        Text("Sim", style = MaterialTheme.typography.labelMedium)
                    }
                    Button(
                        onClick = { showNewDialog = true },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ext.profitEmerald,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("strategy_new_button")
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(3.dp))
                        Text("New", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            // 2. Horizontal Strategy Chips (All 8 Built-In + Custom)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                state.strategies.forEach { strat ->
                    val selected = strat.id == activeStrategy?.id
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (selected) ext.profitEmerald else MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            1.dp,
                            if (selected) ext.profitEmerald else ext.borderSubtle
                        ),
                        modifier = Modifier
                            .clickable { selectedStrategyId = strat.id }
                            .testTag("strategy_chip_${strat.id}")
                    ) {
                        Text(
                            text = strat.name,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) Color.White else ext.textSecondary,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                        )
                    }
                }
            }

            // 3. Collapsible Section 1 — ENTRY TRIGGER RULES
            CollapsibleStudioSection(
                title = "ENTRY TRIGGER RULES",
                subtitle = "${consecutiveRoundsInput}x ${if (triggerDirection == TriggerDirectionOption.ABOVE) "≥" else "<"} ${waitBelowInput}x -> Target ${targetOddsInput}x",
                icon = Icons.Filled.TrackChanges,
                badgeText = "+${netProfitMultiplierHint.toPlainString()}x net",
                expanded = triggerSectionExpanded,
                onToggle = { triggerSectionExpanded = !triggerSectionExpanded },
                testTag = "studio_section_triggers"
            ) {

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StrategyNumericField(
                        label = "Target Odds (x)",
                        value = targetOddsInput,
                        onValueChange = { targetOddsInput = it },
                        testTag = "strategy_target_odds_input",
                        modifier = Modifier.weight(1f)
                    )
                    StrategyNumericField(
                        label = if (triggerDirection == TriggerDirectionOption.ABOVE) "Wait ≥ Odds (x)" else "Wait < Odds (x)",
                        value = waitBelowInput,
                        onValueChange = { waitBelowInput = it },
                        testTag = "strategy_wait_odds_input",
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StrategyNumericField(
                        label = "Wait Rounds",
                        value = consecutiveRoundsInput,
                        onValueChange = { consecutiveRoundsInput = it },
                        isInteger = true,
                        testTag = "strategy_wait_rounds_input",
                        modifier = Modifier.weight(1f)
                    )
                    StrategyNumericField(
                        label = "Loss Cooldown",
                        value = lossCooldownInput,
                        onValueChange = { lossCooldownInput = it },
                        isInteger = true,
                        testTag = "strategy_cooldown_input",
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1.15f)) {
                        Text(
                            text = "Trigger Direction",
                            style = MaterialTheme.typography.labelMedium,
                            color = ext.textSecondary
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        SegmentedSelector(
                            options = TriggerDirectionOption.entries,
                            selected = triggerDirection,
                            labelProvider = { it.label },
                            onSelect = { triggerDirection = it },
                            testTagPrefix = "trigger_dir"
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(0.85f)
                            .padding(top = 14.dp),
                        horizontalAlignment = Alignment.End
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Skip 1.00x",
                                style = MaterialTheme.typography.bodyMedium,
                                color = ext.textPrimary
                            )
                            Switch(
                                checked = skipInstantCrash,
                                onCheckedChange = { skipInstantCrash = it },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = ext.profitEmerald
                                ),
                                modifier = Modifier.testTag("strategy_skip_instant_switch")
                            )
                        }
                    }
                }
            }

            // 4. Collapsible Section 2 — PROGRESSION, PANEL SLOTS & BREAK-EVEN
            CollapsibleStudioSection(
                title = "PROGRESSION & PANEL SLOTS",
                subtitle = "Base ₦$baseStakeInput • ${progressionMode.label} • Panel $betPanelIndex",
                icon = Icons.Filled.TrendingUp,
                badgeText = activeStrategy?.type?.label ?: "Martingale",
                expanded = progressionSectionExpanded,
                onToggle = { progressionSectionExpanded = !progressionSectionExpanded },
                testTag = "studio_section_progression"
            ) {

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StrategyNumericField(
                        label = if (activeStrategy?.type == StrategyType.DUAL_HEDGE) "Panel 1 Stake (₦)" else "Base Stake (₦)",
                        value = baseStakeInput,
                        onValueChange = { baseStakeInput = it },
                        testTag = "strategy_base_stake_input",
                        modifier = Modifier.weight(1f)
                    )
                    if (activeStrategy?.type != StrategyType.FLAT &&
                        activeStrategy?.type != StrategyType.PAROLI &&
                        activeStrategy?.type != StrategyType.D_ALEMBERT &&
                        activeStrategy?.type != StrategyType.FIBONACCI
                    ) {
                        StrategyNumericField(
                            label = "Loss Multiplier (x)",
                            value = lossMultiplierInput,
                            onValueChange = { lossMultiplierInput = it },
                            testTag = "strategy_loss_multiplier_input",
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        StrategyNumericField(
                            label = "Max Steps",
                            value = maxStepsInput,
                            onValueChange = { maxStepsInput = it },
                            isInteger = true,
                            testTag = "strategy_max_steps_input",
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                if (activeStrategy?.type != StrategyType.FLAT &&
                    activeStrategy?.type != StrategyType.PAROLI &&
                    activeStrategy?.type != StrategyType.D_ALEMBERT &&
                    activeStrategy?.type != StrategyType.FIBONACCI &&
                    activeStrategy?.type != StrategyType.RECOVERY_LADDER
                ) {
                    StrategyNumericField(
                        label = "Max Steps",
                        value = maxStepsInput,
                        onValueChange = { maxStepsInput = it },
                        isInteger = true,
                        testTag = "strategy_max_steps_input",
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                CashoutPanelSelectorRow(
                    betPanelIndex = betPanelIndex,
                    onSelectPanelIndex = { betPanelIndex = it },
                    panelAssignment = if (activeStrategy?.type == StrategyType.DUAL_HEDGE) PanelAssignment.DUAL else panelAssignment,
                    onSelectPanelAssignment = { panelAssignment = it },
                    isDualHedgeStrategy = activeStrategy?.type == StrategyType.DUAL_HEDGE
                )

                // Dynamic Strategy-Specific Parameter Editors
                when (activeStrategy?.type) {
                    StrategyType.RECOVERY_LADDER -> {
                        Spacer(modifier = Modifier.height(14.dp))
                        HorizontalDivider(color = ext.borderSubtle)
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "CUSTOM RECOVERY LADDER (${ladderRows.size} STEPS)",
                                style = MaterialTheme.typography.labelSmall,
                                color = ext.profitEmerald
                            )
                            TextButton(
                                onClick = {
                                    val last = ladderRows.lastOrNull()
                                    val nextStake = last?.let {
                                        MoneyMath.clampStake(MoneyMath.safeParseNgn(it.stakeText, MoneyMath.ngn(100)).multiply(MoneyMath.ngn("2.00")))
                                    } ?: MoneyMath.ngn(100)
                                    val nextOdds = last?.oddsText ?: targetOddsInput
                                    ladderRows.add(
                                        EditableLadderRow(
                                            step = ladderRows.size + 1,
                                            stakeText = nextStake.stripTrailingZeros().toPlainString(),
                                            oddsText = nextOdds
                                        )
                                    )
                                },
                                modifier = Modifier.testTag("ladder_add_step_button")
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text("Add Step")
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ladderRows.forEachIndexed { idx, row ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "#${idx + 1}",
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = FontWeight.Bold,
                                            fontFeatureSettings = "tnum"
                                        ),
                                        color = ext.profitEmerald,
                                        modifier = Modifier.width(26.dp)
                                    )
                                    OutlinedTextField(
                                        value = row.stakeText,
                                        onValueChange = { input ->
                                            val clean = input.filter { it.isDigit() || it == '.' }
                                            ladderRows[idx] = row.copy(stakeText = clean)
                                        },
                                        label = { Text("Stake ₦") },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.weight(1f).testTag("ladder_stake_${idx + 1}")
                                    )
                                    OutlinedTextField(
                                        value = row.oddsText,
                                        onValueChange = { input ->
                                            val clean = input.filter { it.isDigit() || it == '.' }
                                            ladderRows[idx] = row.copy(oddsText = clean)
                                        },
                                        label = { Text("Odds x") },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.weight(0.85f).testTag("ladder_odds_${idx + 1}")
                                    )
                                    if (ladderRows.size > 1) {
                                        IconButton(
                                            onClick = { ladderRows.removeAt(idx) },
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Delete,
                                                contentDescription = "Remove step ${idx + 1}",
                                                tint = ext.dangerCrimson,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    StrategyType.PAROLI -> {
                        Spacer(modifier = Modifier.height(14.dp))
                        HorizontalDivider(color = ext.borderSubtle)
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "PAROLI WIN-STREAK PROGRESSION",
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.profitEmerald
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            StrategyNumericField(
                                label = "Win Multiplier (x)",
                                value = paroliWinMultInput,
                                onValueChange = { paroliWinMultInput = it },
                                testTag = "paroli_win_mult_input",
                                modifier = Modifier.weight(1f)
                            )
                            StrategyNumericField(
                                label = "Target Win Streak",
                                value = paroliTargetStreakInput,
                                onValueChange = { paroliTargetStreakInput = it },
                                isInteger = true,
                                testTag = "paroli_target_streak_input",
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    StrategyType.D_ALEMBERT -> {
                        Spacer(modifier = Modifier.height(14.dp))
                        HorizontalDivider(color = ext.borderSubtle)
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "D'ALEMBERT LINEAR UNIT PROGRESSION",
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.profitEmerald
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StrategyNumericField(
                                label = "Loss +₦",
                                value = dAlembertLossUnitInput,
                                onValueChange = { dAlembertLossUnitInput = it },
                                testTag = "dalembert_loss_unit_input",
                                modifier = Modifier.weight(1f)
                            )
                            StrategyNumericField(
                                label = "Win -₦",
                                value = dAlembertWinUnitInput,
                                onValueChange = { dAlembertWinUnitInput = it },
                                testTag = "dalembert_win_unit_input",
                                modifier = Modifier.weight(1f)
                            )
                            StrategyNumericField(
                                label = "Max Ceiling ₦",
                                value = dAlembertCeilingInput,
                                onValueChange = { dAlembertCeilingInput = it },
                                testTag = "dalembert_ceiling_input",
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    StrategyType.FIBONACCI -> {
                        Spacer(modifier = Modifier.height(10.dp))
                        val seqPreview = (1..(maxStepsInput.toIntOrNull()?.coerceIn(1, 10) ?: 7))
                            .joinToString(", ") { step -> "${progressionCalculator.fibonacci(step)}x" }
                        Text(
                            text = "Fibonacci sequence (+1 on loss, -2 on win): $seqPreview",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = ext.textSecondary
                        )
                    }

                    else -> Unit
                }

                // Dual-Panel Hedge secondary panel inputs (shown for DUAL_HEDGE or whenever PanelAssignment.DUAL is chosen)
                if (activeStrategy?.type == StrategyType.DUAL_HEDGE || panelAssignment == PanelAssignment.DUAL) {
                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(color = ext.borderSubtle)
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "PANEL 2 HEDGE / MOONSHOT LEG",
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.warningAmber
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        StrategyNumericField(
                            label = "Panel 2 Stake (₦)",
                            value = panel2StakeInput,
                            onValueChange = { panel2StakeInput = it },
                            testTag = "dual_panel2_stake_input",
                            modifier = Modifier.weight(1f)
                        )
                        StrategyNumericField(
                            label = "Panel 2 Target Odds (x)",
                            value = panel2OddsInput,
                            onValueChange = { panel2OddsInput = it },
                            testTag = "dual_panel2_odds_input",
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                AsymmetricBreakEvenProgressionControls(
                    progressionMode = progressionMode,
                    onSelectProgressionMode = { progressionMode = it },
                    targetNetMarginInput = targetNetMarginInput,
                    onTargetNetMarginChange = { targetNetMarginInput = it },
                    pivotStepInput = pivotStepInput,
                    onPivotStepChange = { pivotStepInput = it },
                    tier1MultInput = tier1MultInput,
                    onTier1MultChange = { tier1MultInput = it },
                    tier2MultInput = tier2MultInput,
                    onTier2MultChange = { tier2MultInput = it },
                    roundingIncrementInput = roundingIncrementInput,
                    onRoundingIncrementChange = { roundingIncrementInput = it },
                    maxSingleBetCapInput = maxSingleBetCapInput,
                    onMaxSingleBetCapChange = { maxSingleBetCapInput = it },
                    maxSequenceRiskPctInput = maxSequenceRiskPctInput,
                    onMaxSequenceRiskPctChange = { maxSequenceRiskPctInput = it },
                    onMaxStepLossAction = onMaxStepLossAction,
                    onSelectMaxStepLossAction = { onMaxStepLossAction = it }
                )

                // Volatility Meta-Filter (always shown for VOLATILITY_PAUSE, toggleable for all others)
                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = ext.borderSubtle)
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Volatility Meta-Filter",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = ext.textPrimary
                        )
                        Text(
                            text = "Pause automatically when rolling hit-rate drops during cold streaks",
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.textSecondary
                        )
                    }
                    Switch(
                        checked = activeStrategy?.type == StrategyType.VOLATILITY_PAUSE || enableVolatilityFilter,
                        onCheckedChange = { enableVolatilityFilter = it },
                        enabled = activeStrategy?.type != StrategyType.VOLATILITY_PAUSE,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = ext.profitEmerald
                        ),
                        modifier = Modifier.testTag("strategy_volatility_switch")
                    )
                }

                if (activeStrategy?.type == StrategyType.VOLATILITY_PAUSE || enableVolatilityFilter) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        StrategyNumericField(
                            label = "Lookback (rounds)",
                            value = volatilityLookbackInput,
                            onValueChange = { volatilityLookbackInput = it },
                            isInteger = true,
                            testTag = "volatility_lookback_input",
                            modifier = Modifier.weight(1f)
                        )
                        StrategyNumericField(
                            label = "Min Hit Rate (%)",
                            value = volatilityMinHitRateInput,
                            onValueChange = { volatilityMinHitRateInput = it },
                            isInteger = true,
                            testTag = "volatility_min_hitrate_input",
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // 5. Collapsible Section 3 — COLD-WAVE PAUSE & RESUME
            CollapsibleStudioSection(
                title = "COLD-WAVE PAUSE & RESUME",
                subtitle = if (coldPauseEnabled) "Park after Step $coldPauseAfterStepInput • ${coldResumeMode.label}" else "Disabled",
                icon = Icons.Filled.Pause,
                badgeText = if (coldPauseEnabled) "ON" else "OFF",
                expanded = coldWaveSectionExpanded,
                onToggle = { coldWaveSectionExpanded = !coldWaveSectionExpanded },
                testTag = "studio_section_cold_wave"
            ) {
                ColdWavePauseResumeControls(
                    coldPauseEnabled = coldPauseEnabled,
                    onColdPauseEnabledChange = { coldPauseEnabled = it },
                    coldPauseAfterStepInput = coldPauseAfterStepInput,
                    onColdPauseAfterStepChange = { coldPauseAfterStepInput = it },
                    clusterWindowInput = clusterWindowInput,
                    onClusterWindowChange = { clusterWindowInput = it },
                    clusterMinHitsInput = clusterMinHitsInput,
                    onClusterMinHitsChange = { clusterMinHitsInput = it },
                    coldResumeMode = coldResumeMode,
                    onSelectResumeMode = { coldResumeMode = it },
                    clearsRequiredInput = clearsRequiredInput,
                    onClearsRequiredChange = { clearsRequiredInput = it },
                    cooldownRoundsInput = cooldownRoundsInput,
                    onCooldownRoundsChange = { cooldownRoundsInput = it },
                    cooldownMinutesInput = cooldownMinutesInput,
                    onCooldownMinutesChange = { cooldownMinutesInput = it },
                    resumeStepPolicy = resumeStepPolicy,
                    onSelectResumeStepPolicy = { resumeStepPolicy = it }
                )
            }

            // 6. Collapsible Section 4 — LIVE RISK CALCULATOR & EXIT LIMITS
            CollapsibleStudioSection(
                title = "LIVE RISK CALCULATOR & EXIT LIMITS",
                subtitle = "Max Exposure ${MoneyMath.formatNaira(maxExposure)} • TP ₦$takeProfitInput / SL ₦$stopLossInput",
                icon = Icons.Filled.Shield,
                badgeText = MoneyMath.formatCompactNaira(maxExposure),
                expanded = riskSectionExpanded,
                onToggle = { riskSectionExpanded = !riskSectionExpanded },
                testTag = "studio_section_risk_calculator"
            ) {
                LiveLadderRiskCalculatorSection(
                    rows = liveLadderRows,
                    referenceWalletInput = referenceWalletInput,
                    onReferenceWalletChange = { referenceWalletInput = it },
                    maxExposure = maxExposure
                )

                val riskBg = if (exposureExceedsStopLoss) ext.dangerCrimson.copy(alpha = 0.14f) else ext.profitPillBg
                val riskBorder = if (exposureExceedsStopLoss) ext.dangerCrimson.copy(alpha = 0.45f) else ext.profitEmerald.copy(alpha = 0.35f)
                val riskAccent = if (exposureExceedsStopLoss) ext.dangerCrimson else ext.profitEmerald
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = riskBg,
                    border = BorderStroke(1.dp, riskBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("strategy_max_exposure_strip")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (exposureExceedsStopLoss) {
                                Icon(
                                    imageVector = Icons.Filled.Warning,
                                    contentDescription = "Exposure exceeds stop loss",
                                    tint = ext.dangerCrimson,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Text(
                                text = "Worst-Case Max Exposure",
                                style = MaterialTheme.typography.labelMedium,
                                color = ext.textPrimary
                            )
                        }
                        Text(
                            text = MoneyMath.formatNaira(maxExposure, showDecimals = true),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum"
                            ),
                            color = riskAccent
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StrategyNumericField(
                        label = "Take Profit (₦)",
                        value = takeProfitInput,
                        onValueChange = { takeProfitInput = it },
                        testTag = "strategy_take_profit_input",
                        modifier = Modifier.weight(1f)
                    )
                    StrategyNumericField(
                        label = "Stop Loss (₦)",
                        value = stopLossInput,
                        onValueChange = { stopLossInput = it },
                        testTag = "strategy_stop_loss_input",
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Sticky Bottom Action Row: Paper Test (Arms Live Browser in PAPER mode) | Save & Sync
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, ext.borderSubtle)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(
                onClick = { buildEditedStrategy()?.let(onLaunchPaperTest) },
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.6f)),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("strategy_paper_test_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Science,
                    contentDescription = null,
                    tint = ext.profitEmerald,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Paper Test", style = MaterialTheme.typography.labelLarge, color = ext.profitEmerald)
            }

            Button(
                onClick = { buildEditedStrategy()?.let(onSaveAndSync) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = ext.profitEmerald,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("strategy_save_sync_button")
            ) {
                Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Save & Sync", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
            }
        }
    }

    if (showNewDialog) {
        NewStrategyDialog(
            onDismiss = { showNewDialog = false },
            onCreate = { name, type ->
                onCreateNewStrategy(name, type)
                showNewDialog = false
            }
        )
    }

    state.paperSimulation?.let { summary ->
        PaperTestResultDialog(
            summary = summary,
            onDismiss = onDismissSimulation
        )
    }
}

@Composable
private fun StrategyNumericField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
    isInteger: Boolean = false
) {
    val ext = TerBetThemeTokens.colors
    Column(modifier = modifier) {
        Text(text = label, style = MaterialTheme.typography.labelMedium, color = ext.textSecondary)
        Spacer(modifier = Modifier.height(6.dp))
        OutlinedTextField(
            value = value,
            onValueChange = { input ->
                val filtered = if (isInteger) input.filter { it.isDigit() } else input.filter { it.isDigit() || it == '.' }
                onValueChange(filtered)
            },
            singleLine = true,
            textStyle = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (isInteger) KeyboardType.Number else KeyboardType.Decimal
            ),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(testTag)
        )
    }
}

@Composable
private fun NewStrategyDialog(
    onDismiss: () -> Unit,
    onCreate: (String, StrategyType) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf(StrategyType.MARTINGALE) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create New Strategy") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Strategy Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Rule Template", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StrategyType.entries.forEach { type ->
                        val selected = type == selectedType
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (selected) TerBetThemeTokens.colors.profitEmerald else TerBetThemeTokens.colors.surfaceInput,
                            modifier = Modifier.clickable { selectedType = type }
                        ) {
                            Text(
                                text = type.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) Color.White else TerBetThemeTokens.colors.textSecondary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onCreate(name, selectedType) }) { Text("Create") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun PaperTestResultDialog(
    summary: PaperSimulationSummary,
    onDismiss: () -> Unit
) {
    val ext = TerBetThemeTokens.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("50-Round Backtest Preview") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Net PnL: ${MoneyMath.formatNaira(summary.finalNetPnl, includePlusSign = true)}",
                    style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                    color = if (summary.finalNetPnl >= MoneyMath.ZERO) ext.profitEmerald else ext.dangerCrimson
                )
                Text(
                    text = "Bets: ${summary.betsPlaced} (${summary.wins}W / ${summary.losses}L) • Deepest Step: ${summary.deepestStep} • Max DD: ${MoneyMath.formatNaira(summary.maxDrawdown)}",
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = ext.textSecondary
                )
                Spacer(modifier = Modifier.height(4.dp))
                summary.log.take(12).forEach { round ->
                    Text(
                        text = "#${round.roundNumber} (${MoneyMath.formatMultiplier(round.crashMultiplier)}) — ${round.note}",
                        style = MaterialTheme.typography.labelMedium,
                        color = when (round.won) {
                            true -> ext.profitEmerald
                            false -> ext.dangerCrimson
                            null -> ext.textSecondary
                        }
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Close") }
        }
    )
}
