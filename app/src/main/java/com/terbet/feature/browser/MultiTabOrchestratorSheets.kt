package com.terbet.feature.browser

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.terbet.app.TerBetUiState
import com.terbet.core.designsystem.PillTone
import com.terbet.core.designsystem.SegmentedSelector
import com.terbet.core.designsystem.StatusPill
import com.terbet.core.designsystem.TerBetThemeTokens
import com.terbet.core.model.ArbitrationMode
import com.terbet.core.model.CeilingOverrideProposal
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.OrchestratorConfig
import com.terbet.core.model.ProgressionMode
import com.terbet.core.model.TabExecutionState
import com.terbet.core.model.TabFleetSummary
import java.math.BigDecimal

@Composable
fun FleetStatusStrip(
    state: TerBetUiState,
    onOpenTabControl: (String) -> Unit,
    onOpenFleetSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = TerBetThemeTokens.colors
    val cfg = state.orchestratorConfig
    val summaries = state.fleetTabSummaries
    val fleetPnl = remember(summaries, state.runtimeStates) {
        if (summaries.isNotEmpty()) {
            summaries.fold(MoneyMath.ZERO) { acc, s -> acc.add(s.slicePnl) }
        } else {
            state.runtimeStates.fold(MoneyMath.ZERO) { acc, rt -> acc.add(rt.sessionProfit) }
        }
    }
    val fleetSlRemaining = remember(fleetPnl, cfg.fleetDailyStopLoss) {
        val loss = if (fleetPnl < MoneyMath.ZERO) fleetPnl.abs() else MoneyMath.ZERO
        cfg.fleetDailyStopLoss.subtract(loss).max(MoneyMath.ZERO)
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, ext.borderSubtle),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 2.dp)
            .testTag("browser_fleet_status_strip")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, top = 4.dp, bottom = 4.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusPill(
                text = when (cfg.arbitrationMode) {
                    ArbitrationMode.PARALLEL_PER_WALLET -> "PARALLEL"
                    ArbitrationMode.HYBRID_STEP_HANDOVER -> "HYBRID"
                    ArbitrationMode.STRICT_SINGLE_MUTEX -> "SINGLE"
                },
                tone = PillTone.EMERALD,
                onClick = onOpenFleetSettings,
                modifier = Modifier.testTag("fleet_arbitration_pill")
            )

            Text(
                text = "${MoneyMath.formatNaira(fleetPnl, includePlusSign = true)} / ${MoneyMath.formatCompactNaira(cfg.fleetDailyProfitTarget)} • SL ${MoneyMath.formatCompactNaira(fleetSlRemaining)}",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum"
                ),
                color = if (fleetPnl < MoneyMath.ZERO) ext.dangerCrimson else ext.textPrimary,
                maxLines = 1
            )

            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (summaries.isNotEmpty()) {
                    summaries.forEach { summary ->
                        FleetTabMiniChip(
                            summary = summary,
                            onClick = { onOpenTabControl(summary.tabId) }
                        )
                    }
                } else {
                    state.tabs.forEach { tab ->
                        val rt = state.runtimeStates.firstOrNull { it.tabId == tab.tabId }
                        val tabState = rt?.tabState?.let {
                            runCatching { TabExecutionState.valueOf(it) }.getOrNull()
                        } ?: if (rt?.isRunning == 1) TabExecutionState.ACTIVE_CYCLE else TabExecutionState.IDLE
                        FleetTabMiniChip(
                            summary = TabFleetSummary(
                                tabId = tab.tabId,
                                providerId = tab.providerId,
                                gameId = tab.gameId,
                                tabState = tabState,
                                martingaleStep = rt?.currentStep ?: 1,
                                maxSteps = 6,
                                currentStake = rt?.currentStake ?: MoneyMath.ngn(100),
                                slicePnl = rt?.sessionProfit ?: MoneyMath.ZERO,
                                sliceTarget = MoneyMath.ngn(1700),
                                cooloffProgress = "",
                                liveBalance = rt?.lastKnownBalance ?: MoneyMath.ZERO
                            ),
                            onClick = { onOpenTabControl(tab.tabId) }
                        )
                    }
                }
            }

            IconButton(
                onClick = onOpenFleetSettings,
                modifier = Modifier.testTag("fleet_settings_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = "Open Multi-Tab Fleet Orchestrator Settings",
                    tint = ext.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun FleetTabMiniChip(
    summary: TabFleetSummary,
    onClick: () -> Unit
) {
    val ext = TerBetThemeTokens.colors
    val dotColor = when (summary.tabState) {
        TabExecutionState.ACTIVE_CYCLE, TabExecutionState.SCOUTING -> ext.profitEmerald
        TabExecutionState.PARKED_COOLOFF, TabExecutionState.READY_TO_RESUME -> ext.warningAmber
        TabExecutionState.STOP_LOSS_HALTED, TabExecutionState.DOM_ERROR -> ext.dangerCrimson
        TabExecutionState.SLICE_LOCKED -> ext.profitEmerald
        TabExecutionState.IDLE -> ext.textSecondary
    }
    val stateCode = when (summary.tabState) {
        TabExecutionState.IDLE -> "IDLE"
        TabExecutionState.SCOUTING -> "SCT"
        TabExecutionState.ACTIVE_CYCLE -> "ACT"
        TabExecutionState.PARKED_COOLOFF -> "PRK"
        TabExecutionState.READY_TO_RESUME -> "RDY"
        TabExecutionState.SLICE_LOCKED -> "SLK"
        TabExecutionState.STOP_LOSS_HALTED -> "STOP"
        TabExecutionState.DOM_ERROR -> "ERR"
    }
    val shortProvider = when {
        summary.providerId.contains("FOOTBALL", ignoreCase = true) -> "FB"
        summary.providerId.contains("BC", ignoreCase = true) -> "BC"
        summary.providerId.contains("ILOT", ignoreCase = true) -> "IL"
        summary.providerId.contains("SPORTY", ignoreCase = true) -> "SB"
        else -> summary.providerId.take(3)
    }
    val cooloffSuffix = if (summary.cooloffProgress.isNotBlank()) " • ${summary.cooloffProgress}" else ""

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = ext.surfaceInput,
        border = BorderStroke(1.dp, dotColor.copy(alpha = 0.55f)),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clickable(onClick = onClick)
            .testTag("fleet_tab_chip_${summary.tabId}")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = "$shortProvider $stateCode S${summary.martingaleStep}/${summary.maxSteps}$cooloffSuffix",
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = ext.textPrimary,
                maxLines = 1
            )
        }
    }
}

@Composable
fun LiveTabControlSheet(
    state: TerBetUiState,
    tabId: String,
    onDismiss: () -> Unit,
    onControlLifecycle: (tabId: String, action: String) -> Unit,
    onAssignStrategy: (tabId: String, strategyId: String) -> Unit,
    onApplyLiveEdit: (
        tabId: String,
        baseStake: BigDecimal?,
        progressionMode: ProgressionMode?,
        targetOdds: BigDecimal?,
        maxSteps: Int?,
        coldPauseEnabled: Boolean?,
        sliceTarget: BigDecimal?,
        betPanelIndex: Int?
    ) -> Unit
) {
    val ext = TerBetThemeTokens.colors
    val tab = state.tabs.firstOrNull { it.tabId == tabId } ?: return
    val rt = state.runtimeStates.firstOrNull { it.tabId == tabId }
    val snap = state.engineSnapshots[tabId]
    val strat = state.strategies.firstOrNull { it.id == rt?.strategyId } ?: state.strategies.firstOrNull()
    val linkedSplit = rt?.targetSplitId?.let { sid ->
        state.targets.flatMap { it.splits }.firstOrNull { it.id == sid }
    }

    val currentStep = snap?.currentStep ?: rt?.currentStep ?: 1
    val isInMidCycle = currentStep > 1
    val isRunning = snap?.isRunning ?: (rt?.isRunning == 1)
    val tabState = rt?.tabState ?: TabExecutionState.IDLE.name

    var baseStakeInput by remember(tabId, strat?.id) {
        mutableStateOf(strat?.baseStake?.stripTrailingZeros()?.toPlainString() ?: "100")
    }
    var targetOddsInput by remember(tabId, strat?.id) {
        mutableStateOf(strat?.targetOdds?.toPlainString() ?: "1.50")
    }
    var maxStepsInput by remember(tabId, strat?.id) {
        mutableStateOf((strat?.maxSteps ?: 6).toString())
    }
    var progressionMode by remember(tabId, strat?.id) {
        mutableStateOf(strat?.progressionMode ?: ProgressionMode.UNIFORM_MULTIPLIER)
    }
    var betPanelIndex by remember(tabId, strat?.id) {
        mutableStateOf(strat?.betPanelIndex ?: 1)
    }
    var coldPauseEnabled by remember(tabId, strat?.id) {
        mutableStateOf(strat?.coldPauseEnabled ?: true)
    }
    var sliceTargetInput by remember(tabId, linkedSplit?.id) {
        mutableStateOf(linkedSplit?.allocatedAmount?.stripTrailingZeros()?.toPlainString() ?: "1700")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("${tab.title} • Live Tab Control")
                Text(
                    text = "State: $tabState • Step $currentStep/${strat?.maxSteps ?: 6}" +
                        if (snap?.hasQueuedEdits == true) " • Queued for Step 1" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = ext.profitEmerald
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onControlLifecycle(tabId, if (isRunning) "PAUSE" else "RESUME") },
                        modifier = Modifier.weight(1f).testTag("live_tab_pause_resume_button")
                    ) {
                        Icon(
                            imageVector = if (isRunning) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (isRunning) "Pause" else "Resume")
                    }
                    OutlinedButton(
                        onClick = { onControlLifecycle(tabId, "RESET_STEP_1") },
                        modifier = Modifier.weight(1f).testTag("live_tab_reset_step_button")
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Step 1")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = { onControlLifecycle(tabId, "STEP_DEC") },
                        modifier = Modifier.weight(1f).testTag("live_tab_step_dec_button")
                    ) { Text("Step -1") }
                    OutlinedButton(
                        onClick = { onControlLifecycle(tabId, "STEP_INC") },
                        modifier = Modifier.weight(1f).testTag("live_tab_step_inc_button")
                    ) { Text("Step +1") }
                    if (tabState == TabExecutionState.SLICE_LOCKED.name) {
                        OutlinedButton(
                            onClick = { onControlLifecycle(tabId, "UNLOCK_SLICE") },
                            modifier = Modifier.weight(1.2f).testTag("live_tab_unlock_slice_button")
                        ) {
                            Icon(Icons.Filled.LockOpen, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Unlock")
                        }
                    }
                }

                HorizontalDivider(color = ext.borderSubtle)

                Text("Assign Strategy", style = MaterialTheme.typography.labelMedium, color = ext.textSecondary)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    state.strategies.forEach { candidate ->
                        val selected = candidate.id == strat?.id
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (selected) ext.profitEmerald else ext.surfaceInput,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clickable { onAssignStrategy(tabId, candidate.id) }
                                .testTag("live_tab_assign_strategy_${candidate.id}")
                        ) {
                            Text(
                                text = candidate.name,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) Color.White else ext.textPrimary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }

                if (isInMidCycle) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = ext.warningAmber.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, ext.warningAmber.copy(alpha = 0.5f))
                    ) {
                        Text(
                            text = "Mid-cycle (Step $currentStep): Stake, Mode & Odds edits queue safely until next Step 1.",
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.warningAmber,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = baseStakeInput,
                        onValueChange = { baseStakeInput = it.filter { c -> c.isDigit() || c == '.' } },
                        label = { Text("Base ₦") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f).testTag("live_tab_base_stake_input")
                    )
                    OutlinedTextField(
                        value = targetOddsInput,
                        onValueChange = { targetOddsInput = it.filter { c -> c.isDigit() || c == '.' } },
                        label = { Text("Odds x") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f).testTag("live_tab_target_odds_input")
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = maxStepsInput,
                        onValueChange = { maxStepsInput = it.filter { c -> c.isDigit() } },
                        label = { Text("Max Steps") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).testTag("live_tab_max_steps_input")
                    )
                    OutlinedTextField(
                        value = sliceTargetInput,
                        onValueChange = { sliceTargetInput = it.filter { c -> c.isDigit() || c == '.' } },
                        label = { Text("Slice ₦") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f).testTag("live_tab_slice_target_input")
                    )
                }

                Text("Progression Mode", style = MaterialTheme.typography.labelSmall, color = ext.textSecondary)
                SegmentedSelector(
                    options = ProgressionMode.entries,
                    selected = progressionMode,
                    labelProvider = {
                        when (it) {
                            ProgressionMode.UNIFORM_MULTIPLIER -> "Uniform"
                            ProgressionMode.ASYMMETRIC_SPLIT -> "Asym"
                            ProgressionMode.BREAK_EVEN_EXACT -> "BreakEven"
                            ProgressionMode.CUSTOM_STEP_TABLE -> "Custom"
                        }
                    },
                    onSelect = { progressionMode = it },
                    testTagPrefix = "live_tab_prog"
                )

                Text("Bet Panel Slot (1 / 2 / 3)", style = MaterialTheme.typography.labelSmall, color = ext.textSecondary)
                SegmentedSelector(
                    options = listOf(1, 2, 3),
                    selected = betPanelIndex,
                    labelProvider = { "Panel $it" },
                    onSelect = { betPanelIndex = it },
                    testTagPrefix = "live_tab_panel"
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Cold-Wave Pause", style = MaterialTheme.typography.bodyMedium, color = ext.textPrimary)
                    Switch(
                        checked = coldPauseEnabled,
                        onCheckedChange = { coldPauseEnabled = it },
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = ext.profitEmerald),
                        modifier = Modifier.testTag("live_tab_cold_pause_switch")
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onApplyLiveEdit(
                        tabId,
                        MoneyMath.safeParseNgn(baseStakeInput, strat?.baseStake ?: MoneyMath.ngn(100)),
                        progressionMode,
                        MoneyMath.safeParseNgn(targetOddsInput, strat?.targetOdds ?: MoneyMath.ngn("1.50")),
                        maxStepsInput.toIntOrNull()?.coerceIn(1, 10),
                        coldPauseEnabled,
                        sliceTargetInput.toBigDecimalOrNull(),
                        betPanelIndex
                    )
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = ext.profitEmerald, contentColor = Color.White),
                modifier = Modifier.testTag("live_tab_save_button")
            ) {
                Text(if (isInMidCycle) "Queue / Apply" else "Apply Live")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
fun OrchestratorFleetSettingsSheet(
    config: OrchestratorConfig,
    onDismiss: () -> Unit,
    onSaveConfig: (OrchestratorConfig) -> Unit
) {
    val ext = TerBetThemeTokens.colors
    var arbitrationMode by remember(config) { mutableStateOf(config.arbitrationMode) }
    var maxConcurrentTabsInput by remember(config) { mutableStateOf(config.maxConcurrentActiveTabs.toString()) }
    var deepLadderEnabled by remember(config) { mutableStateOf(config.deepLadderSafetyEnabled) }
    var maxDeepLaddersInput by remember(config) { mutableStateOf(config.maxConcurrentDeepLadders.toString()) }
    var deepThresholdInput by remember(config) { mutableStateOf(config.deepLadderStepThreshold.toString()) }
    var jitterMinInput by remember(config) { mutableStateOf(config.dispatchJitterMinMs.toString()) }
    var jitterMaxInput by remember(config) { mutableStateOf(config.dispatchJitterMaxMs.toString()) }
    var signalExpiryInput by remember(config) { mutableStateOf(config.signalExpiryRounds.toString()) }
    var fleetTargetInput by remember(config) { mutableStateOf(config.fleetDailyProfitTarget.stripTrailingZeros().toPlainString()) }
    var fleetStopLossInput by remember(config) { mutableStateOf(config.fleetDailyStopLoss.stripTrailingZeros().toPlainString()) }
    var sliceLockEnabled by remember(config) { mutableStateOf(config.sliceLockEnabled) }
    var rebalanceOnStop by remember(config) { mutableStateOf(config.rebalanceOnAccountStop) }
    var sessionPacingEnabled by remember(config) { mutableStateOf(config.sessionPacingEnabled) }
    var cooldownMinsInput by remember(config) { mutableStateOf(config.interSessionCooldownMinutes.toString()) }
    var maxStepsCeilingInput by remember(config) { mutableStateOf(config.maxStepsCeiling.toString()) }
    var maxBaseStakeInput by remember(config) { mutableStateOf(config.maxBaseStake.stripTrailingZeros().toPlainString()) }
    var maxAccountSlInput by remember(config) { mutableStateOf(config.maxAccountDailyStopLoss.stripTrailingZeros().toPlainString()) }
    var maxFleetSlInput by remember(config) { mutableStateOf(config.maxFleetDailyStopLoss.stripTrailingZeros().toPlainString()) }
    var maxSingleBetInput by remember(config) { mutableStateOf(config.maxSingleBetCap?.stripTrailingZeros()?.toPlainString() ?: "") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.Shield, contentDescription = null, tint = ext.profitEmerald)
                Text("Multi-Tab Fleet Orchestrator")
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Arbitration Mode", style = MaterialTheme.typography.labelMedium, color = ext.profitEmerald)
                SegmentedSelector(
                    options = ArbitrationMode.entries,
                    selected = arbitrationMode,
                    labelProvider = {
                        when (it) {
                            ArbitrationMode.PARALLEL_PER_WALLET -> "Parallel"
                            ArbitrationMode.HYBRID_STEP_HANDOVER -> "Hybrid"
                            ArbitrationMode.STRICT_SINGLE_MUTEX -> "Single"
                        }
                    },
                    onSelect = { arbitrationMode = it },
                    testTagPrefix = "fleet_arb"
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = maxConcurrentTabsInput,
                        onValueChange = { maxConcurrentTabsInput = it.filter { c -> c.isDigit() } },
                        label = { Text("Max Active Tabs") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).testTag("fleet_max_concurrent_input")
                    )
                    OutlinedTextField(
                        value = signalExpiryInput,
                        onValueChange = { signalExpiryInput = it.filter { c -> c.isDigit() } },
                        label = { Text("Signal Expiry (r)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).testTag("fleet_signal_expiry_input")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Deep-Ladder Safety Valve", style = MaterialTheme.typography.bodyMedium, color = ext.textPrimary)
                    Switch(
                        checked = deepLadderEnabled,
                        onCheckedChange = { deepLadderEnabled = it },
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = ext.profitEmerald),
                        modifier = Modifier.testTag("fleet_deep_valve_switch")
                    )
                }

                if (deepLadderEnabled) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = maxDeepLaddersInput,
                            onValueChange = { maxDeepLaddersInput = it.filter { c -> c.isDigit() } },
                            label = { Text("Max Deep Tabs") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = deepThresholdInput,
                            onValueChange = { deepThresholdInput = it.filter { c -> c.isDigit() } },
                            label = { Text("Deep Step ≥") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = jitterMinInput,
                        onValueChange = { jitterMinInput = it.filter { c -> c.isDigit() } },
                        label = { Text("Jitter Min ms") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = jitterMaxInput,
                        onValueChange = { jitterMaxInput = it.filter { c -> c.isDigit() } },
                        label = { Text("Jitter Max ms") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                }

                HorizontalDivider(color = ext.borderSubtle)
                Text("Fleet Targets & Account Slices", style = MaterialTheme.typography.labelMedium, color = ext.profitEmerald)

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = fleetTargetInput,
                        onValueChange = { fleetTargetInput = it.filter { c -> c.isDigit() || c == '.' } },
                        label = { Text("Fleet Target ₦") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f).testTag("fleet_daily_target_input")
                    )
                    OutlinedTextField(
                        value = fleetStopLossInput,
                        onValueChange = { fleetStopLossInput = it.filter { c -> c.isDigit() || c == '.' } },
                        label = { Text("Fleet Stop-Loss ₦") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f).testTag("fleet_daily_sl_input")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Per-Account Slice Lock", style = MaterialTheme.typography.bodyMedium, color = ext.textPrimary)
                    Switch(
                        checked = sliceLockEnabled,
                        onCheckedChange = { sliceLockEnabled = it },
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = ext.profitEmerald)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Rebalance on Account Stop", style = MaterialTheme.typography.bodyMedium, color = ext.textPrimary)
                    Switch(
                        checked = rebalanceOnStop,
                        onCheckedChange = { rebalanceOnStop = it },
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = ext.profitEmerald)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Session Pacing Split", style = MaterialTheme.typography.bodyMedium, color = ext.textPrimary)
                    Switch(
                        checked = sessionPacingEnabled,
                        onCheckedChange = { sessionPacingEnabled = it },
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = ext.profitEmerald)
                    )
                }
                if (sessionPacingEnabled) {
                    OutlinedTextField(
                        value = cooldownMinsInput,
                        onValueChange = { cooldownMinsInput = it.filter { c -> c.isDigit() } },
                        label = { Text("Inter-Session Cooldown (min)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                HorizontalDivider(color = ext.borderSubtle)
                Text("Hard AI Guardrail Ceilings", style = MaterialTheme.typography.labelMedium, color = ext.warningAmber)

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = maxStepsCeilingInput,
                        onValueChange = { maxStepsCeilingInput = it.filter { c -> c.isDigit() } },
                        label = { Text("Max Steps Ceiling") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).testTag("fleet_max_steps_ceiling_input")
                    )
                    OutlinedTextField(
                        value = maxBaseStakeInput,
                        onValueChange = { maxBaseStakeInput = it.filter { c -> c.isDigit() || c == '.' } },
                        label = { Text("Max Base Stake ₦") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f).testTag("fleet_max_base_stake_input")
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = maxAccountSlInput,
                        onValueChange = { maxAccountSlInput = it.filter { c -> c.isDigit() || c == '.' } },
                        label = { Text("Max Acct SL ₦") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = maxFleetSlInput,
                        onValueChange = { maxFleetSlInput = it.filter { c -> c.isDigit() || c == '.' } },
                        label = { Text("Max Fleet SL ₦") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = maxSingleBetInput,
                    onValueChange = { maxSingleBetInput = it.filter { c -> c.isDigit() || c == '.' } },
                    label = { Text("Single Bet Cap Ceiling (₦, optional)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val minJ = (jitterMinInput.toIntOrNull() ?: config.dispatchJitterMinMs).coerceIn(0, 500)
                    val maxJ = (jitterMaxInput.toIntOrNull() ?: config.dispatchJitterMaxMs).coerceIn(minJ.coerceAtLeast(50), 1500)
                    onSaveConfig(
                        config.copy(
                            arbitrationMode = arbitrationMode,
                            maxConcurrentActiveTabs = (maxConcurrentTabsInput.toIntOrNull() ?: config.maxConcurrentActiveTabs).coerceIn(1, 6),
                            deepLadderSafetyEnabled = deepLadderEnabled,
                            maxConcurrentDeepLadders = (maxDeepLaddersInput.toIntOrNull() ?: config.maxConcurrentDeepLadders).coerceIn(1, 6),
                            deepLadderStepThreshold = (deepThresholdInput.toIntOrNull() ?: config.deepLadderStepThreshold).coerceIn(2, 10),
                            dispatchJitterMinMs = minJ,
                            dispatchJitterMaxMs = maxJ,
                            signalExpiryRounds = (signalExpiryInput.toIntOrNull() ?: config.signalExpiryRounds).coerceIn(1, 3),
                            fleetDailyProfitTarget = MoneyMath.safeParseNgn(fleetTargetInput, config.fleetDailyProfitTarget).max(MoneyMath.ngn(100)),
                            fleetDailyStopLoss = MoneyMath.safeParseNgn(fleetStopLossInput, config.fleetDailyStopLoss).max(MoneyMath.ngn(100)),
                            sliceLockEnabled = sliceLockEnabled,
                            rebalanceOnAccountStop = rebalanceOnStop,
                            sessionPacingEnabled = sessionPacingEnabled,
                            interSessionCooldownMinutes = (cooldownMinsInput.toIntOrNull() ?: config.interSessionCooldownMinutes).coerceIn(1, 720),
                            maxStepsCeiling = (maxStepsCeilingInput.toIntOrNull() ?: config.maxStepsCeiling).coerceIn(1, 10),
                            maxBaseStake = MoneyMath.clampStake(MoneyMath.safeParseNgn(maxBaseStakeInput, config.maxBaseStake)),
                            maxAccountDailyStopLoss = MoneyMath.safeParseNgn(maxAccountSlInput, config.maxAccountDailyStopLoss).max(MoneyMath.ngn(100)),
                            maxFleetDailyStopLoss = MoneyMath.safeParseNgn(maxFleetSlInput, config.maxFleetDailyStopLoss).max(MoneyMath.ngn(100)),
                            maxSingleBetCap = maxSingleBetInput.toBigDecimalOrNull()?.let { MoneyMath.clampStake(it) }
                        )
                    )
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = ext.profitEmerald, contentColor = Color.White),
                modifier = Modifier.testTag("fleet_settings_save_button")
            ) {
                Text("Save Fleet Rules")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun CopilotCeilingApprovalSheet(
    proposal: CeilingOverrideProposal,
    onApprove: () -> Unit,
    onReject: () -> Unit
) {
    val ext = TerBetThemeTokens.colors
    AlertDialog(
        onDismissRequest = onReject,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.Warning, contentDescription = null, tint = ext.warningAmber)
                Text(proposal.title)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = proposal.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.textPrimary
                )
                proposal.violations.forEach { item ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = ext.dangerCrimson.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, ext.dangerCrimson.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Filled.Security, contentDescription = null, tint = ext.dangerCrimson, modifier = Modifier.size(16.dp))
                                Text(
                                    text = item.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ext.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = "${item.currentCeiling.stripTrailingZeros().toPlainString()} -> ${item.proposedValue.stripTrailingZeros().toPlainString()}",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontFeatureSettings = "tnum"
                                ),
                                color = ext.dangerCrimson
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onApprove,
                colors = ButtonDefaults.buttonColors(containerColor = ext.warningAmber, contentColor = Color.Black),
                modifier = Modifier.testTag("copilot_ceiling_approve_button")
            ) {
                Text("Raise Ceiling & Allow")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onReject,
                modifier = Modifier.testTag("copilot_ceiling_reject_button")
            ) {
                Text("Reject")
            }
        }
    )
}
