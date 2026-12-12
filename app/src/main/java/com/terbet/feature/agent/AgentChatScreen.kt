package com.terbet.feature.agent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.terbet.app.TerBetUiState
import com.terbet.core.designsystem.PillTone
import com.terbet.core.designsystem.SegmentedSelector
import com.terbet.core.designsystem.StatusPill
import com.terbet.core.designsystem.TerBetBrandLogo
import com.terbet.core.designsystem.TerBetCard
import com.terbet.core.designsystem.TerBetThemeTokens
import com.terbet.core.model.MoneyMath
import com.terbet.core.network.AgentQuotaDto
import com.terbet.core.security.AuthState
import com.terbet.strategy.autopilot.AutonomousMissionExecutor
import com.terbet.strategy.autopilot.AutonomousMissionState
import com.terbet.strategy.autopilot.AutonomyMode
import com.terbet.strategy.autopilot.MissionStepStatus

private val QUICK_GOAL_CHIPS = listOf(
    "Profit ₦500 today on Football.com",
    "Make ₦5,000 in 3 days safely",
    "Scan crash games & start",
    "Pause all bots"
)

@Composable
fun AgentChatScreen(
    state: TerBetUiState,
    onBack: () -> Unit,
    onSetAutonomyMode: (AutonomyMode) -> Unit,
    onSendPrompt: (String) -> Unit,
    onApproveTargetPlan: (String) -> Unit,
    onRejectTargetPlan: (String) -> Unit,
    onApproveCoPilotAction: (String) -> Unit,
    onDismissCoPilotAction: (String) -> Unit,
    onApproveMission: (String) -> Unit = {},
    onRejectMission: (String) -> Unit = {},
    onResumeMission: () -> Unit = {},
    onCancelMission: () -> Unit = {},
    onWatchInBrowser: () -> Unit = {}
) {
    val ext = TerBetThemeTokens.colors
    var promptInput by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    val currentMode = remember(state.preferences.autonomyMode) {
        AutonomyMode.fromRaw(state.preferences.autonomyMode)
    }
    val quotaText = remember(state.agentQuota, state.authState) {
        formatQuotaSummary(state.agentQuota, state.authState)
    }

    LaunchedEffect(state.agentFeed.size) {
        if (state.agentFeed.isNotEmpty()) {
            listState.animateScrollToItem(state.agentFeed.lastIndex)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .imePadding()
    ) {
        // 1. Header with Back, TB emblem, Title & Live Quota Pill
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, ext.borderSubtle.copy(alpha = 0.6f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("agent_chat_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.cd_navigate_back),
                                tint = ext.textPrimary
                            )
                        }
                        TerBetBrandLogo(size = 30.dp)
                        Column {
                            Text(
                                text = stringResource(R.string.agent_console_title),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = ext.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(R.string.agent_console_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = ext.textSecondary,
                                maxLines = 1
                            )
                        }
                    }

                    StatusPill(
                        text = quotaText,
                        tone = if (state.agentQuota?.isExhausted == true) PillTone.CRIMSON else PillTone.EMERALD,
                        showDot = true,
                        modifier = Modifier.testTag("agent_quota_pill")
                    )
                }

                // 2. Autonomy Mode Segmented Pill
                SegmentedSelector(
                    options = AutonomyMode.entries,
                    selected = currentMode,
                    labelProvider = { mode ->
                        when (mode) {
                            AutonomyMode.COPILOT -> "Co-Pilot"
                            AutonomyMode.SUPERVISED -> "Supervised"
                            AutonomyMode.FULL_AUTOPILOT -> "Full"
                        }
                    },
                    onSelect = onSetAutonomyMode,
                    testTagPrefix = "autonomy_mode"
                )
            }
        }

        // 3. Quick Goal Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            QUICK_GOAL_CHIPS.forEachIndexed { idx, chip ->
                Surface(
                    shape = RoundedCornerShape(50),
                    color = ext.surfaceInput,
                    border = BorderStroke(1.dp, ext.borderSubtle),
                    modifier = Modifier
                        .clickable(enabled = !state.agentSending) { onSendPrompt(chip) }
                        .testTag("agent_quick_chip_$idx")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = null,
                            tint = ext.profitEmerald,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = chip,
                            style = MaterialTheme.typography.labelMedium,
                            color = ext.textPrimary
                        )
                    }
                }
            }
        }

        // 4. Mission Feed
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (state.agentFeed.isEmpty()) {
                item {
                    TerBetCard(modifier = Modifier.testTag("agent_welcome_card")) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Security,
                                contentDescription = null,
                                tint = ext.profitEmerald,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Autonomous Goal Planner & Scout",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = ext.textPrimary
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Tell the AI Agent your profit target (e.g., \"Make ₦10,000 in 3 days\") or steer active scouting tabs. Every action is independently verified by the on-device Hard Risk Validator before execution.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = ext.textSecondary
                        )
                    }
                }
            } else {
                items(state.agentFeed, key = { it.id }) { item ->
                    when (item) {
                        is AgentFeedItem.UserMessage -> UserPromptBubble(item)
                        is AgentFeedItem.AgentMessage -> AgentReasoningCard(item)
                        is AgentFeedItem.TargetPlanCard -> TargetPlanProposalCard(
                            item = item,
                            onApprove = { onApproveTargetPlan(item.id) },
                            onReject = { onRejectTargetPlan(item.id) }
                        )
                        is AgentFeedItem.CoPilotActionCard -> CoPilotDecisionCard(
                            item = item,
                            onApprove = { onApproveCoPilotAction(item.id) },
                            onDismiss = { onDismissCoPilotAction(item.id) }
                        )
                        is AgentFeedItem.AutonomousMissionCard -> AutonomousMissionProposalCard(
                            item = item,
                            liveMission = state.activeMission?.takeIf { it.missionId == item.missionId },
                            onApprove = { onApproveMission(item.id) },
                            onReject = { onRejectMission(item.id) },
                            onResume = onResumeMission,
                            onCancel = onCancelMission,
                            onWatchInBrowser = onWatchInBrowser
                        )
                    }
                }
            }

            if (state.agentSending) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = ext.profitEmerald
                        )
                        Text(
                            text = "TerBet AI Agent is analyzing portfolio & risk rules...",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.textSecondary
                        )
                    }
                }
            }
        }

        // 5. Bottom Prompt Composer
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, ext.borderSubtle.copy(alpha = 0.7f))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = promptInput,
                    onValueChange = { promptInput = it },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.agent_prompt_placeholder),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = true,
                    enabled = !state.agentSending,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            val trimmed = promptInput.trim()
                            if (trimmed.isNotEmpty() && !state.agentSending) {
                                promptInput = ""
                                onSendPrompt(trimmed)
                            }
                        }
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("agent_prompt_input")
                )

                Button(
                    onClick = {
                        val trimmed = promptInput.trim()
                        if (trimmed.isNotEmpty()) {
                            promptInput = ""
                            onSendPrompt(trimmed)
                        }
                    },
                    enabled = promptInput.isNotBlank() && !state.agentSending,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ext.profitEmerald,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier
                        .size(52.dp)
                        .testTag("agent_send_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = stringResource(R.string.cd_send_agent_prompt),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun UserPromptBubble(item: AgentFeedItem.UserMessage) {
    val ext = TerBetThemeTokens.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp),
            color = ext.profitEmerald.copy(alpha = 0.18f),
            border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth(0.84f)
        ) {
            Text(
                text = item.text,
                style = MaterialTheme.typography.bodyMedium,
                color = ext.textPrimary,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun AgentReasoningCard(item: AgentFeedItem.AgentMessage) {
    val ext = TerBetThemeTokens.colors
    TerBetCard(
        borderColor = if (item.isError) ext.dangerCrimson.copy(alpha = 0.6f) else ext.borderSubtle,
        contentPadding = PaddingValues(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = item.modelUsed.ifBlank { "TerBet Agent" },
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = ext.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (!item.actionBadge.isNullOrBlank()) {
                Spacer(modifier = Modifier.width(8.dp))
                StatusPill(
                    text = item.actionBadge,
                    tone = if (item.isError) PillTone.CRIMSON else PillTone.EMERALD
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = item.text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (item.isError) ext.dangerCrimson else ext.textPrimary
        )
    }
}

@Composable
private fun TargetPlanProposalCard(
    item: AgentFeedItem.TargetPlanCard,
    onApprove: () -> Unit,
    onReject: () -> Unit
) {
    val ext = TerBetThemeTokens.colors
    val plan = item.proposal

    TerBetCard(
        borderColor = ext.profitEmerald.copy(alpha = 0.55f),
        contentPadding = PaddingValues(14.dp),
        modifier = Modifier.testTag("agent_plan_proposal_card")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "PROPOSED TARGET PLAN",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = ext.profitEmerald
            )
            StatusPill(
                text = when (item.status) {
                    ProposalDecisionStatus.PENDING -> "Pending Approval"
                    ProposalDecisionStatus.APPROVED -> "Launched"
                    ProposalDecisionStatus.REJECTED -> "Rejected"
                },
                tone = when (item.status) {
                    ProposalDecisionStatus.PENDING -> PillTone.AMBER
                    ProposalDecisionStatus.APPROVED -> PillTone.EMERALD
                    ProposalDecisionStatus.REJECTED -> PillTone.NEUTRAL
                }
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "${MoneyMath.formatNaira(MoneyMath.ngn(plan.totalTargetNgn))} over ${plan.days} day(s)",
            style = MaterialTheme.typography.titleLarge.copy(
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum"
            ),
            color = ext.textPrimary
        )
        Text(
            text = "Daily Goal: ${MoneyMath.formatNaira(MoneyMath.ngn(plan.dailyTargetNgn))} • Stop-Loss: ${MoneyMath.formatNaira(MoneyMath.ngn(plan.recommendedDailyStopLossNgn))}",
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            color = ext.textSecondary
        )

        if (plan.summaryMessage.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = plan.summaryMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = ext.textPrimary
            )
        }

        if (item.wasAdjustedByRisk && item.riskAdjustmentReason.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Risk Guard Note: ${item.riskAdjustmentReason}",
                style = MaterialTheme.typography.labelSmall,
                color = ext.warningAmber
            )
        }

        if (plan.splits.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = ext.borderSubtle.copy(alpha = 0.6f))
            Spacer(modifier = Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                plan.splits.forEach { split ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${split.providerId} • ${split.gameId}",
                                style = MaterialTheme.typography.labelLarge,
                                color = ext.textPrimary
                            )
                            Text(
                                text = split.rationale.ifBlank { split.strategyId },
                                style = MaterialTheme.typography.labelSmall,
                                color = ext.textSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = MoneyMath.formatNaira(MoneyMath.ngn(split.allocatedAmountNgn)),
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum"
                            ),
                            color = ext.profitEmerald
                        )
                    }
                }
            }
        }

        if (item.status == ProposalDecisionStatus.PENDING) {
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onReject,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.borderSubtle),
                    modifier = Modifier
                        .weight(0.4f)
                        .height(48.dp)
                        .testTag("agent_reject_plan_button")
                ) {
                    Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Reject")
                }
                Button(
                    onClick = onApprove,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ext.profitEmerald,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(0.6f)
                        .height(48.dp)
                        .testTag("agent_approve_plan_button")
                ) {
                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Approve & Launch", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun CoPilotDecisionCard(
    item: AgentFeedItem.CoPilotActionCard,
    onApprove: () -> Unit,
    onDismiss: () -> Unit
) {
    val ext = TerBetThemeTokens.colors
    val act = item.action

    TerBetCard(
        borderColor = ext.warningAmber.copy(alpha = 0.6f),
        contentPadding = PaddingValues(14.dp),
        modifier = Modifier.testTag("agent_copilot_action_card")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatusPill(text = act.command, tone = PillTone.AMBER)
            Text(
                text = when (item.status) {
                    ProposalDecisionStatus.PENDING -> "Co-Pilot Approval"
                    ProposalDecisionStatus.APPROVED -> "Executed"
                    ProposalDecisionStatus.REJECTED -> "Dismissed"
                },
                style = MaterialTheme.typography.labelSmall,
                color = ext.textSecondary
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = act.reason.ifBlank { item.gateReason.ifBlank { "Suggested mid-game optimization" } },
            style = MaterialTheme.typography.bodyMedium,
            color = ext.textPrimary
        )

        if (item.status == ProposalDecisionStatus.PENDING) {
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.borderSubtle),
                    modifier = Modifier
                        .weight(0.45f)
                        .height(48.dp)
                        .testTag("agent_dismiss_action_button")
                ) {
                    Text("Dismiss")
                }
                Button(
                    onClick = onApprove,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ext.profitEmerald,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(0.55f)
                        .height(48.dp)
                        .testTag("agent_approve_action_button")
                ) {
                    Text("Approve", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun AutonomousMissionProposalCard(
    item: AgentFeedItem.AutonomousMissionCard,
    liveMission: AutonomousMissionState?,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onWatchInBrowser: () -> Unit
) {
    val ext = TerBetThemeTokens.colors
    val isRunning = liveMission?.isRunning == true
    val isPausedForUser = liveMission?.isPausedForUser == true
    val hasFailed = liveMission?.steps?.any { it.status == MissionStepStatus.FAILED } == true
    val isCompleted = liveMission != null && liveMission.isFinished && !hasFailed && !isPausedForUser

    val pillText = when {
        item.status == ProposalDecisionStatus.REJECTED -> "Dismissed"
        item.status == ProposalDecisionStatus.PENDING -> "Ready to Execute"
        isPausedForUser -> "Needs Login"
        isRunning -> "Executing Live"
        hasFailed -> "Halted"
        isCompleted -> "Completed"
        else -> "Launched"
    }
    val pillTone = when {
        item.status == ProposalDecisionStatus.REJECTED -> PillTone.NEUTRAL
        item.status == ProposalDecisionStatus.PENDING -> PillTone.AMBER
        isPausedForUser || hasFailed -> PillTone.CRIMSON
        else -> PillTone.EMERALD
    }

    TerBetCard(
        borderColor = if (isPausedForUser || hasFailed) {
            ext.dangerCrimson.copy(alpha = 0.65f)
        } else {
            ext.profitEmerald.copy(alpha = 0.6f)
        },
        contentPadding = PaddingValues(14.dp),
        modifier = Modifier.testTag("agent_autonomous_mission_card")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "AUTONOMOUS EXECUTION PLAN",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = ext.profitEmerald
            )
            StatusPill(text = pillText, tone = pillTone, showDot = isRunning)
        }

        if (item.wasAdjustedByRisk && item.riskAdjustmentReason.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Risk Guard: ${item.riskAdjustmentReason}",
                style = MaterialTheme.typography.labelSmall,
                color = ext.warningAmber
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(color = ext.borderSubtle.copy(alpha = 0.55f))
        Spacer(modifier = Modifier.height(8.dp))

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item.steps.forEachIndexed { idx, step ->
                val progress = liveMission?.steps?.getOrNull(idx)
                val stepStatus = progress?.status ?: MissionStepStatus.PENDING
                val label = progress?.label ?: AutonomousMissionExecutor.formatStepLabel(step)
                val detail = progress?.detail?.ifBlank { step.reason } ?: step.reason

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        when (stepStatus) {
                            MissionStepStatus.RUNNING -> CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = ext.profitEmerald
                            )
                            MissionStepStatus.COMPLETED -> Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "Completed",
                                tint = ext.profitEmerald,
                                modifier = Modifier.size(16.dp)
                            )
                            MissionStepStatus.PAUSED_NEEDS_USER,
                            MissionStepStatus.FAILED -> Icon(
                                imageVector = Icons.Filled.Warning,
                                contentDescription = "Attention required",
                                tint = ext.dangerCrimson,
                                modifier = Modifier.size(16.dp)
                            )
                            else -> Text(
                                text = "${idx + 1}.",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = ext.textSecondary
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = ext.textPrimary
                        )
                        if (detail.isNotBlank()) {
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (stepStatus == MissionStepStatus.FAILED || stepStatus == MissionStepStatus.PAUSED_NEEDS_USER) {
                                    ext.dangerCrimson
                                } else {
                                    ext.textSecondary
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        if (item.status == ProposalDecisionStatus.PENDING) {
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onReject,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.borderSubtle),
                    modifier = Modifier
                        .weight(0.38f)
                        .height(48.dp)
                        .testTag("agent_reject_mission_button")
                ) {
                    Text("Dismiss")
                }
                Button(
                    onClick = onApprove,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ext.profitEmerald,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(0.62f)
                        .height(48.dp)
                        .testTag("agent_execute_mission_button")
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Execute Mission", fontWeight = FontWeight.Bold)
                }
            }
        } else if (item.status == ProposalDecisionStatus.APPROVED) {
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isPausedForUser) {
                    Button(
                        onClick = onResume,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ext.profitEmerald,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("agent_resume_mission_button")
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Resume Mission", fontWeight = FontWeight.Bold)
                    }
                } else if (isRunning) {
                    OutlinedButton(
                        onClick = onCancel,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, ext.dangerCrimson.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .weight(0.45f)
                            .height(48.dp)
                            .testTag("agent_cancel_mission_button")
                    ) {
                        Icon(
                            Icons.Filled.StopCircle,
                            contentDescription = null,
                            tint = ext.dangerCrimson,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Stop", color = ext.dangerCrimson)
                    }
                }
                OutlinedButton(
                    onClick = onWatchInBrowser,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .weight(0.55f)
                        .height(48.dp)
                        .testTag("agent_watch_browser_button")
                ) {
                    Text("Open Browser", color = ext.profitEmerald, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

private fun formatQuotaSummary(quota: AgentQuotaDto?, authState: AuthState): String {
    if (quota != null) {
        val spent = quota.spendUsdToday.toDoubleOrNull()?.let { String.format(java.util.Locale.US, "$%.2f", it) } ?: "$0.00"
        val cap = quota.dailySpendCapUsd.toDoubleOrNull()?.let { String.format(java.util.Locale.US, "$%.2f", it) } ?: "$0.50"
        return "${quota.callsUsedToday}/${quota.dailyCallLimit} • $spent/$cap"
    }
    if (authState is AuthState.Authenticated) {
        val used = (authState.session.aiDailyCallLimit - authState.session.remainingDailyAiQuota).coerceAtLeast(0)
        return "AI $used/${authState.session.aiDailyCallLimit}"
    }
    return "AI Quota"
}
