package com.terbet.feature.strategy

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.terbet.core.designsystem.PillTone
import com.terbet.core.designsystem.SegmentedSelector
import com.terbet.core.designsystem.StatusPill
import com.terbet.core.designsystem.TerBetCard
import com.terbet.core.designsystem.TerBetThemeTokens
import com.terbet.core.model.ColdResumeMode
import com.terbet.core.model.ColdResumeStepPolicy
import com.terbet.core.model.LiveLadderRow
import com.terbet.core.model.MaxStepLossAction
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.PanelAssignment
import com.terbet.core.model.ProgressionMode
import java.math.BigDecimal

@Composable
fun CollapsibleStudioSection(
    title: String,
    subtitle: String,
    icon: ImageVector,
    badgeText: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    testTag: String,
    content: @Composable () -> Unit
) {
    val ext = TerBetThemeTokens.colors
    TerBetCard(modifier = Modifier.testTag(testTag)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable(onClick = onToggle),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(icon, contentDescription = null, tint = ext.profitEmerald, modifier = Modifier.size(18.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.labelMedium, color = ext.profitEmerald)
                    Text(subtitle, style = MaterialTheme.typography.labelSmall, color = ext.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPill(text = badgeText, tone = PillTone.NEUTRAL)
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                    tint = ext.textSecondary
                )
            }
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                content()
            }
        }
    }
}

@Composable
fun CashoutPanelSelectorRow(
    betPanelIndex: Int,
    onSelectPanelIndex: (Int) -> Unit,
    panelAssignment: PanelAssignment,
    onSelectPanelAssignment: (PanelAssignment) -> Unit,
    isDualHedgeStrategy: Boolean
) {
    val ext = TerBetThemeTokens.colors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Bet Panel Slot (1 / 2 / 3)", style = MaterialTheme.typography.labelMedium, color = ext.textSecondary)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(1, 2, 3).forEach { idx ->
                val selected = betPanelIndex == idx && (!isDualHedgeStrategy && panelAssignment != PanelAssignment.DUAL)
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) ext.profitEmerald else ext.surfaceInput,
                    border = BorderStroke(1.dp, if (selected) ext.profitEmerald else ext.borderSubtle),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .clickable {
                            onSelectPanelIndex(idx)
                            val nextAssign = when (idx) {
                                2 -> PanelAssignment.PANEL_2
                                else -> PanelAssignment.PANEL_1
                            }
                            onSelectPanelAssignment(nextAssign)
                        }
                        .testTag("strategy_bet_panel_$idx")
                ) {
                    Text(
                        text = "Panel $idx",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) Color.White else ext.textPrimary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                    )
                }
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (isDualHedgeStrategy || panelAssignment == PanelAssignment.DUAL) ext.warningAmber else ext.surfaceInput,
                border = BorderStroke(1.dp, ext.borderSubtle),
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .clickable {
                        onSelectPanelIndex(1)
                        onSelectPanelAssignment(PanelAssignment.DUAL)
                    }
                    .testTag("strategy_bet_panel_dual")
            ) {
                Text(
                    text = "Dual",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isDualHedgeStrategy || panelAssignment == PanelAssignment.DUAL) Color.Black else ext.textPrimary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                )
            }
        }
    }
}

@Composable
fun AsymmetricBreakEvenProgressionControls(
    progressionMode: ProgressionMode,
    onSelectProgressionMode: (ProgressionMode) -> Unit,
    targetNetMarginInput: String,
    onTargetNetMarginChange: (String) -> Unit,
    pivotStepInput: String,
    onPivotStepChange: (String) -> Unit,
    tier1MultInput: String,
    onTier1MultChange: (String) -> Unit,
    tier2MultInput: String,
    onTier2MultChange: (String) -> Unit,
    roundingIncrementInput: String,
    onRoundingIncrementChange: (String) -> Unit,
    maxSingleBetCapInput: String,
    onMaxSingleBetCapChange: (String) -> Unit,
    maxSequenceRiskPctInput: String,
    onMaxSequenceRiskPctChange: (String) -> Unit,
    onMaxStepLossAction: MaxStepLossAction,
    onSelectMaxStepLossAction: (MaxStepLossAction) -> Unit
) {
    val ext = TerBetThemeTokens.colors
    HorizontalDivider(color = ext.borderSubtle)
    Text("RECOVERY PROGRESSION ENGINE", style = MaterialTheme.typography.labelSmall, color = ext.profitEmerald)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        ProgressionMode.entries.forEach { mode ->
            val selected = mode == progressionMode
            val label = when (mode) {
                ProgressionMode.UNIFORM_MULTIPLIER -> "Uniform"
                ProgressionMode.ASYMMETRIC_SPLIT -> "Asymmetric Split"
                ProgressionMode.BREAK_EVEN_EXACT -> "Exact Break-Even"
                ProgressionMode.CUSTOM_STEP_TABLE -> "Custom Step Table"
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = if (selected) ext.profitEmerald else ext.surfaceInput,
                border = BorderStroke(1.dp, if (selected) ext.profitEmerald else ext.borderSubtle),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clickable { onSelectProgressionMode(mode) }
                    .testTag("strategy_prog_mode_${mode.name}")
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) Color.White else ext.textPrimary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }
    }

    if (progressionMode == ProgressionMode.ASYMMETRIC_SPLIT) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StudioNumericInput("Pivot Step", pivotStepInput, onPivotStepChange, isInteger = true, modifier = Modifier.weight(1f), testTag = "asym_pivot_step_input")
            StudioNumericInput("Tier 1 Mult (x)", tier1MultInput, onTier1MultChange, modifier = Modifier.weight(1f), testTag = "asym_tier1_mult_input")
            StudioNumericInput("Tier 2 Mult (x)", tier2MultInput, onTier2MultChange, modifier = Modifier.weight(1f), testTag = "asym_tier2_mult_input")
        }
    }

    if (progressionMode == ProgressionMode.BREAK_EVEN_EXACT) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StudioNumericInput("Target Net Margin (₦)", targetNetMarginInput, onTargetNetMarginChange, modifier = Modifier.weight(1f), testTag = "breakeven_margin_input")
            StudioNumericInput("Stake Rounding (₦)", roundingIncrementInput, onRoundingIncrementChange, modifier = Modifier.weight(1f), testTag = "stake_rounding_input")
        }
    } else {
        StudioNumericInput("Stake Rounding Increment (₦)", roundingIncrementInput, onRoundingIncrementChange, modifier = Modifier.fillMaxWidth(), testTag = "stake_rounding_input")
    }

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StudioNumericInput("Single Bet Cap (₦)", maxSingleBetCapInput, onMaxSingleBetCapChange, modifier = Modifier.weight(1f), testTag = "strategy_single_bet_cap_input")
        StudioNumericInput("Max Sequence Risk %", maxSequenceRiskPctInput, onMaxSequenceRiskPctChange, modifier = Modifier.weight(1f), testTag = "strategy_seq_risk_pct_input")
    }

    Text("On Max Step Loss Action", style = MaterialTheme.typography.labelMedium, color = ext.textSecondary)
    SegmentedSelector(
        options = MaxStepLossAction.entries,
        selected = onMaxStepLossAction,
        labelProvider = {
            when (it) {
                MaxStepLossAction.RESET_TO_STEP_1 -> "Reset Step 1"
                MaxStepLossAction.PARK_FOR_COOLDOWN -> "Park Cooloff"
                MaxStepLossAction.STOP_AND_ALERT -> "Stop Tab"
            }
        },
        onSelect = onSelectMaxStepLossAction,
        testTagPrefix = "max_step_action"
    )
}

@Composable
fun ColdWavePauseResumeControls(
    coldPauseEnabled: Boolean,
    onColdPauseEnabledChange: (Boolean) -> Unit,
    coldPauseAfterStepInput: String,
    onColdPauseAfterStepChange: (String) -> Unit,
    clusterWindowInput: String,
    onClusterWindowChange: (String) -> Unit,
    clusterMinHitsInput: String,
    onClusterMinHitsChange: (String) -> Unit,
    coldResumeMode: ColdResumeMode,
    onSelectResumeMode: (ColdResumeMode) -> Unit,
    clearsRequiredInput: String,
    onClearsRequiredChange: (String) -> Unit,
    cooldownRoundsInput: String,
    onCooldownRoundsChange: (String) -> Unit,
    cooldownMinutesInput: String,
    onCooldownMinutesChange: (String) -> Unit,
    resumeStepPolicy: ColdResumeStepPolicy,
    onSelectResumeStepPolicy: (ColdResumeStepPolicy) -> Unit
) {
    val ext = TerBetThemeTokens.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Cold-Wave Mid-Ladder Park", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = ext.textPrimary)
            Text("Pause ladder safely during sub-odds streaks & resume when warm", style = MaterialTheme.typography.labelSmall, color = ext.textSecondary)
        }
        Switch(
            checked = coldPauseEnabled,
            onCheckedChange = onColdPauseEnabledChange,
            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = ext.profitEmerald),
            modifier = Modifier.testTag("strategy_cold_pause_switch")
        )
    }

    if (coldPauseEnabled) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StudioNumericInput("Park After Step", coldPauseAfterStepInput, onColdPauseAfterStepChange, isInteger = true, modifier = Modifier.weight(1f), testTag = "cold_pause_step_input")
            StudioNumericInput("Cluster Window", clusterWindowInput, onClusterWindowChange, isInteger = true, modifier = Modifier.weight(1f), testTag = "cold_cluster_window_input")
            StudioNumericInput("Min Low Hits", clusterMinHitsInput, onClusterMinHitsChange, isInteger = true, modifier = Modifier.weight(1f), testTag = "cold_cluster_hits_input")
        }

        Text("Resume Condition Mode", style = MaterialTheme.typography.labelMedium, color = ext.textSecondary)
        SegmentedSelector(
            options = ColdResumeMode.entries,
            selected = coldResumeMode,
            labelProvider = {
                when (it) {
                    ColdResumeMode.CONSECUTIVE_CLEARS -> "Clears"
                    ColdResumeMode.COOLDOWN_ROUNDS -> "Rounds"
                    ColdResumeMode.COOLDOWN_MINUTES -> "Minutes"
                    ColdResumeMode.MANUAL_ONLY -> "Manual"
                }
            },
            onSelect = onSelectResumeMode,
            testTagPrefix = "cold_resume_mode"
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StudioNumericInput("Clears Req.", clearsRequiredInput, onClearsRequiredChange, isInteger = true, modifier = Modifier.weight(1f), testTag = "cold_clears_req_input")
            StudioNumericInput("Cool Rounds", cooldownRoundsInput, onCooldownRoundsChange, isInteger = true, modifier = Modifier.weight(1f), testTag = "cold_cool_rounds_input")
            StudioNumericInput("Cool Mins", cooldownMinutesInput, onCooldownMinutesChange, isInteger = true, modifier = Modifier.weight(1f), testTag = "cold_cool_mins_input")
        }

        Text("Resume Step Policy", style = MaterialTheme.typography.labelMedium, color = ext.textSecondary)
        SegmentedSelector(
            options = ColdResumeStepPolicy.entries,
            selected = resumeStepPolicy,
            labelProvider = {
                when (it) {
                    ColdResumeStepPolicy.RESUME_NEXT_STEP -> "Next Step"
                    ColdResumeStepPolicy.RESET_TO_BASE -> "Step 1"
                    ColdResumeStepPolicy.DEFER_TO_AI_AGENT -> "Ask AI"
                }
            },
            onSelect = onSelectResumeStepPolicy,
            testTagPrefix = "cold_resume_policy"
        )
    }
}

@Composable
fun LiveLadderRiskCalculatorSection(
    rows: List<LiveLadderRow>,
    referenceWalletInput: String,
    onReferenceWalletChange: (String) -> Unit,
    maxExposure: BigDecimal
) {
    val ext = TerBetThemeTokens.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StudioNumericInput(
            label = "Reference Wallet Balance (₦)",
            value = referenceWalletInput,
            onValueChange = onReferenceWalletChange,
            modifier = Modifier.weight(1f),
            testTag = "ladder_calc_wallet_input"
        )
        Column(horizontalAlignment = Alignment.End) {
            Text("Total Exposure", style = MaterialTheme.typography.labelSmall, color = ext.textSecondary)
            Text(
                text = MoneyMath.formatNaira(maxExposure),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
                color = ext.profitEmerald
            )
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = ext.surfaceInput,
        border = BorderStroke(1.dp, ext.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                Text("#", style = MaterialTheme.typography.labelSmall, color = ext.textSecondary, modifier = Modifier.weight(0.55f))
                Text("Stake", style = MaterialTheme.typography.labelSmall, color = ext.textSecondary, modifier = Modifier.weight(1.1f))
                Text("Odds", style = MaterialTheme.typography.labelSmall, color = ext.textSecondary, modifier = Modifier.weight(0.85f))
                Text("Cumul.", style = MaterialTheme.typography.labelSmall, color = ext.textSecondary, modifier = Modifier.weight(1.15f))
                Text("Win Net", style = MaterialTheme.typography.labelSmall, color = ext.textSecondary, modifier = Modifier.weight(1.1f))
                Text("Risk%", style = MaterialTheme.typography.labelSmall, color = ext.textSecondary, modifier = Modifier.weight(0.85f))
            }
            HorizontalDivider(color = ext.borderSubtle)
            rows.forEach { row ->
                val isDanger = row.exceedsRiskThreshold || row.exceedsWalletBalance
                val rowColor = if (isDanger) ext.dangerCrimson else ext.textPrimary
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (isDanger) ext.dangerCrimson.copy(alpha = 0.12f) else Color.Transparent)
                        .padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${row.step}", style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"), color = rowColor, modifier = Modifier.weight(0.55f))
                    Text(MoneyMath.formatCompactNaira(row.betStake), style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"), color = rowColor, modifier = Modifier.weight(1.1f))
                    Text("${row.targetOdds.toPlainString()}x", style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"), color = rowColor, modifier = Modifier.weight(0.85f))
                    Text(MoneyMath.formatCompactNaira(row.cumulativeSpent), style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"), color = rowColor, modifier = Modifier.weight(1.15f))
                    Text(
                        MoneyMath.formatCompactNaira(row.netProfitOnWin),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = if (row.netProfitOnWin < MoneyMath.ZERO) ext.dangerCrimson else ext.profitEmerald,
                        modifier = Modifier.weight(1.1f)
                    )
                    Text("${row.percentOfWalletRisked.stripTrailingZeros().toPlainString()}%", style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"), color = rowColor, modifier = Modifier.weight(0.85f))
                }
            }
        }
    }
}

@Composable
private fun StudioNumericInput(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    isInteger: Boolean = false,
    testTag: String
) {
    val ext = TerBetThemeTokens.colors
    Column(modifier = modifier) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = ext.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(modifier = Modifier.height(4.dp))
        OutlinedTextField(
            value = value,
            onValueChange = { raw ->
                val filtered = if (isInteger) raw.filter { it.isDigit() } else raw.filter { it.isDigit() || it == '.' }
                onValueChange(filtered)
            },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            keyboardOptions = KeyboardOptions(keyboardType = if (isInteger) KeyboardType.Number else KeyboardType.Decimal),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth().testTag(testTag)
        )
    }
}
