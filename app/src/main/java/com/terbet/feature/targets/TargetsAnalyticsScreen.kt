package com.terbet.feature.targets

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.terbet.app.TerBetUiState
import com.terbet.core.browser.vision.ProviderPlaybookRegistry
import com.terbet.core.database.BetLedgerEntity
import com.terbet.core.designsystem.NairaText
import com.terbet.core.designsystem.PillTone
import com.terbet.core.designsystem.SegmentedSelector
import com.terbet.core.designsystem.StatusPill
import com.terbet.core.designsystem.TerBetCard
import com.terbet.core.designsystem.TerBetThemeTokens
import com.terbet.core.model.ExecutionMode
import com.terbet.core.model.HeatmapDay
import com.terbet.core.model.HeatmapOutcome
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.PortfolioMetrics
import com.terbet.core.model.SplitStatus
import com.terbet.core.model.StrategyConfig
import com.terbet.core.model.TargetSplit
import com.terbet.core.model.TargetStatus
import com.terbet.core.model.TargetTimeframe
import com.terbet.feature.targets.export.LedgerExporter
import com.terbet.strategy.target.SplitAllocationInput
import com.terbet.strategy.target.TargetTimeframeHelper
import java.math.BigDecimal
import java.util.Calendar

@Composable
fun TargetsAnalyticsScreen(
    state: TerBetUiState,
    onExportCsv: () -> Unit,
    onBackupCsvToCloud: () -> Unit = {},
    onUpdateTargetGoal: (targetId: String, title: String, amount: BigDecimal, strategyId: String?) -> Unit,
    onDeleteTarget: (targetId: String) -> Unit,
    onCreateTargetWithSplits: (
        title: String,
        timeframe: TargetTimeframe,
        targetAmount: BigDecimal,
        globalStopLoss: BigDecimal,
        strategyId: String?,
        splits: List<SplitAllocationInput>,
        onCreated: (String) -> Unit
    ) -> Unit,
    onUpdateSplit: (splitId: String, allocated: BigDecimal, status: SplitStatus, strategyId: String?) -> Unit,
    onDeleteSplit: (String) -> Unit,
    onAddSplit: (targetId: String, providerId: String, gameName: String, allocatedAmount: BigDecimal, strategyId: String) -> Unit,
    onLaunchTarget: (targetId: String, gameId: String?) -> Unit,
    onLaunchSplit: (splitId: String) -> Unit,
    onOpenStrategy: (strategyId: String) -> Unit
) {
    val ext = TerBetThemeTokens.colors
    var selectedTimeframe by remember { mutableStateOf(TargetTimeframe.DAILY) }
    var selectedTargetId by remember { mutableStateOf<String?>(null) }
    var selectedMetricsMode by remember { mutableStateOf(ExecutionMode.REAL) }
    var editingTargetId by remember { mutableStateOf<String?>(null) }
    var editingSplit by remember { mutableStateOf<TargetSplit?>(null) }
    var showAddSplitDialog by remember { mutableStateOf(false) }
    var showNewTargetDialog by remember { mutableStateOf(false) }
    var launchingTargetId by remember { mutableStateOf<String?>(null) }
    var inspectedHeatmapDay by remember { mutableStateOf<HeatmapDay?>(null) }

    val timeframeTargets = state.targets.filter { it.timeframe == selectedTimeframe }
    val activeTarget = timeframeTargets.firstOrNull { it.id == selectedTargetId }
        ?: timeframeTargets.firstOrNull()
        ?: state.targets.firstOrNull()
    val weeklyTarget = state.targets.firstOrNull { it.timeframe == TargetTimeframe.WEEKLY }
    val monthlyTarget = state.targets.firstOrNull { it.timeframe == TargetTimeframe.MONTHLY }

    val filteredMetrics = remember(state.ledger, selectedMetricsMode) {
        computeModeMetrics(state.ledger.filter { it.executionMode == selectedMetricsMode.name })
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Header + Export CSV (Zero-Permission Android SAF)
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.TrackChanges,
                        contentDescription = null,
                        tint = ext.profitEmerald,
                        modifier = Modifier.size(24.dp)
                    )
                    Text(
                        text = stringResource(id = R.string.targets_analytics_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = ext.textPrimary
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = onBackupCsvToCloud,
                        enabled = !state.uploadingCloudCsv,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, ext.borderSubtle),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("targets_backup_cloud_csv_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CloudUpload,
                            contentDescription = "Backup CSV to Cloud",
                            tint = ext.textPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (state.uploadingCloudCsv) "..." else "Cloud",
                            style = MaterialTheme.typography.labelLarge,
                            color = ext.textPrimary
                        )
                    }
                    OutlinedButton(
                        onClick = onExportCsv,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.55f)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("targets_export_csv_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Download,
                            contentDescription = null,
                            tint = ext.profitEmerald,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "CSV",
                            style = MaterialTheme.typography.labelLarge,
                            color = ext.profitEmerald
                        )
                    }
                }
            }
        }

        // 2. Daily / Weekly / Monthly Segmented Selector + New Target Action
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    SegmentedSelector(
                        options = TargetTimeframe.entries,
                        selected = selectedTimeframe,
                        labelProvider = { it.label },
                        onSelect = {
                            selectedTimeframe = it
                            selectedTargetId = null
                        },
                        testTagPrefix = "timeframe"
                    )
                }
                OutlinedButton(
                    onClick = { showNewTargetDialog = true },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.5f)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                        .height(44.dp)
                        .testTag("targets_new_target_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = "New Target",
                        tint = ext.profitEmerald,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("New", style = MaterialTheme.typography.labelLarge, color = ext.profitEmerald)
                }
            }
        }

        // 2b. Switchable Targets Strip (shows every target created for this timeframe)
        if (timeframeTargets.size > 1) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    timeframeTargets.forEach { goal ->
                        val isSelected = goal.id == activeTarget?.id
                        val chipTitle = goal.title.ifBlank { "${goal.timeframe.label} Target" }
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (isSelected) ext.profitPillBg else ext.surfaceInput,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) ext.profitEmerald else ext.borderSubtle
                            ),
                            modifier = Modifier
                                .clickable { selectedTargetId = goal.id }
                                .testTag("target_chip_${goal.id}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = chipTitle,
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                    ),
                                    color = if (isSelected) ext.profitEmerald else ext.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = MoneyMath.formatCompactNaira(goal.targetAmount),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = ext.textSecondary
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. Active Profit Target Hero Card
        if (activeTarget != null) {
            item {
                val displayTitle = activeTarget.title.ifBlank { "${selectedTimeframe.label} Profit Target" }
                val targetPillText = when (activeTarget.status) {
                    TargetStatus.COMPLETED -> "Completed"
                    TargetStatus.FAILED -> "Stop-Loss Hit"
                    else -> "${String.format("%.1f", activeTarget.progressPercent)}%"
                }
                val targetPillTone = when (activeTarget.status) {
                    TargetStatus.FAILED -> PillTone.CRIMSON
                    else -> PillTone.EMERALD
                }
                val targetPillIcon = when (activeTarget.status) {
                    TargetStatus.COMPLETED -> Icons.Filled.Check
                    TargetStatus.FAILED -> Icons.Filled.Close
                    else -> null
                }

                TerBetCard(
                    onClick = { editingTargetId = activeTarget.id },
                    modifier = Modifier.testTag("targets_hero_card")
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = displayTitle.uppercase(),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = ext.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(
                                imageVector = Icons.Filled.Edit,
                                contentDescription = "Edit target title and goal",
                                tint = ext.textSecondary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        StatusPill(
                            text = targetPillText,
                            tone = targetPillTone,
                            leadingIcon = targetPillIcon
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(verticalAlignment = Alignment.Bottom) {
                        NairaText(
                            amount = activeTarget.currentAmount,
                            style = MaterialTheme.typography.displayLarge.copy(fontWeight = FontWeight.Bold),
                            color = if (activeTarget.currentAmount < MoneyMath.ZERO) ext.dangerCrimson else ext.textPrimary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "/ ${MoneyMath.formatNaira(activeTarget.targetAmount)}",
                            style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                            color = ext.textSecondary,
                            modifier = Modifier.padding(bottom = 4.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    LinearProgressIndicator(
                        progress = { (activeTarget.progressPercent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(10.dp)
                            .clip(RoundedCornerShape(50)),
                        color = if (activeTarget.status == TargetStatus.FAILED) ext.dangerCrimson else ext.profitEmerald,
                        trackColor = ext.surfaceInput
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = when (activeTarget.status) {
                            TargetStatus.COMPLETED -> "${selectedTimeframe.label} profit goal achieved • All sessions auto-locked"
                            TargetStatus.FAILED -> "Global Daily Stop-Loss (${MoneyMath.formatNaira(activeTarget.globalStopLoss)}) tripped"
                            else -> "${MoneyMath.formatNaira(activeTarget.remainingAmount)} remaining to ${selectedTimeframe.label.lowercase()} goal"
                        },
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        color = if (activeTarget.status == TargetStatus.FAILED) ext.dangerCrimson else ext.textSecondary
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = ext.borderSubtle.copy(alpha = 0.7f))
                    Spacer(modifier = Modifier.height(10.dp))

                    // Linked Strategy Pill -> jump to Strategy Studio to tune rules
                    val linkedStrategy = state.strategies.firstOrNull { it.id == activeTarget.strategyId }
                        ?: state.strategies.firstOrNull()
                    if (linkedStrategy != null) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = ext.surfaceInput,
                            border = BorderStroke(1.dp, ext.borderSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenStrategy(linkedStrategy.id) }
                                .testTag("targets_linked_strategy_row")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Tune,
                                        contentDescription = null,
                                        tint = ext.profitEmerald,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Strategy: ${linkedStrategy.name} (${MoneyMath.formatMultiplier(linkedStrategy.targetOdds)})",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = ext.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Tune ›",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = ext.profitEmerald
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val wCur = weeklyTarget?.currentAmount ?: MoneyMath.ZERO
                        val wGoal = weeklyTarget?.targetAmount ?: MoneyMath.ngn(50000)
                        val mCur = monthlyTarget?.currentAmount ?: MoneyMath.ZERO
                        val mGoal = monthlyTarget?.targetAmount ?: MoneyMath.ngn(200000)
                        Text(
                            text = "Weekly: ${MoneyMath.formatCompactNaira(wCur)} / ${MoneyMath.formatCompactNaira(wGoal)}",
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            color = ext.textSecondary
                        )
                        Text(
                            text = "Monthly: ${MoneyMath.formatCompactNaira(mCur)} / ${MoneyMath.formatCompactNaira(mGoal)}",
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            color = ext.textSecondary
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = {
                            if (activeTarget.splits.isNotEmpty()) {
                                onLaunchTarget(activeTarget.id, null)
                            } else {
                                launchingTargetId = activeTarget.id
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ext.profitEmerald,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .testTag("targets_launch_session_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Launch Target Session",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }
        }

        // 4. Multi-Game Target Splits
        val splits = activeTarget?.splits.orEmpty()
        item {
            TerBetCard(modifier = Modifier.testTag("targets_splits_card")) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "MULTI-GAME TARGET SPLITS",
                        style = MaterialTheme.typography.labelMedium,
                        color = ext.textSecondary
                    )
                    TextButton(
                        onClick = { showAddSplitDialog = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.testTag("targets_add_split_button")
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp), tint = ext.profitEmerald)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Add Split", style = MaterialTheme.typography.labelLarge, color = ext.profitEmerald)
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))

                if (splits.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(ext.surfaceInput.copy(alpha = 0.6f))
                            .border(1.dp, ext.borderSubtle.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No multi-game splits added yet. Tap + Add Split to assign profit slices to specific games.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.textSecondary
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        splits.forEach { split ->
                            val siteName = state.sportsbooks.firstOrNull { it.providerId == split.providerId }?.displayName
                                ?: split.providerId
                            val gameName = split.gameId.replace("_", " ").lowercase()
                                .split(" ").joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
                            val barColor = when (split.status) {
                                SplitStatus.COMPLETED, SplitStatus.RUNNING -> ext.profitEmerald
                                SplitStatus.FAILED -> ext.dangerCrimson
                                SplitStatus.WAITING, SplitStatus.PAUSED -> ext.warningAmber
                            }
                            val pillTone = when (split.status) {
                                SplitStatus.COMPLETED, SplitStatus.RUNNING -> PillTone.EMERALD
                                SplitStatus.FAILED -> PillTone.CRIMSON
                                SplitStatus.WAITING, SplitStatus.PAUSED -> PillTone.AMBER
                            }
                            val pillIcon = when (split.status) {
                                SplitStatus.COMPLETED -> Icons.Filled.Check
                                SplitStatus.FAILED -> Icons.Filled.Close
                                else -> null
                            }

                            val splitStrategyName = state.strategies.firstOrNull { it.id == split.strategyId }?.name
                                ?: state.strategies.firstOrNull { it.id == activeTarget?.strategyId }?.name
                                ?: "Default Strategy"

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { editingSplit = split }
                                    .testTag("target_split_${split.id}")
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "$siteName • $gameName",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = ext.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "Rule: $splitStrategyName",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ext.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "${MoneyMath.formatNaira(split.currentAmount)} / ${MoneyMath.formatNaira(split.allocatedAmount)}",
                                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                                        color = ext.textPrimary
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    LinearProgressIndicator(
                                        progress = { split.progressFraction.coerceIn(0f, 1f) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(7.dp)
                                            .clip(RoundedCornerShape(50)),
                                        color = barColor,
                                        trackColor = ext.surfaceInput
                                    )
                                    StatusPill(
                                        text = split.status.label,
                                        tone = pillTone,
                                        showDot = pillIcon == null,
                                        leadingIcon = pillIcon
                                    )
                                    IconButton(
                                        onClick = { onLaunchSplit(split.id) },
                                        modifier = Modifier
                                            .size(36.dp)
                                            .testTag("launch_split_${split.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.PlayArrow,
                                            contentDescription = "Launch $gameName split session",
                                            tint = ext.profitEmerald,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = { onDeleteSplit(split.id) },
                                        modifier = Modifier
                                            .size(36.dp)
                                            .testTag("delete_split_${split.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.DeleteOutline,
                                            contentDescription = "Delete $gameName split",
                                            tint = ext.dangerCrimson,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. Deep Performance Metrics Filter (REAL vs PAPER) + 2x2 Grid
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "PERFORMANCE METRICS",
                        style = MaterialTheme.typography.labelMedium,
                        color = ext.textSecondary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ExecutionMode.entries.forEach { mode ->
                            val selected = selectedMetricsMode == mode
                            StatusPill(
                                text = mode.label,
                                tone = when {
                                    selected && mode == ExecutionMode.REAL -> PillTone.EMERALD
                                    selected && mode == ExecutionMode.PAPER -> PillTone.AMBER
                                    else -> PillTone.NEUTRAL
                                },
                                showDot = selected,
                                onClick = { selectedMetricsMode = mode },
                                modifier = Modifier.testTag("metrics_filter_${mode.name.lowercase()}")
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    RiskMetricCard(
                        label = "Total Bets (${selectedMetricsMode.label})",
                        value = "${filteredMetrics.totalBets}",
                        valueColor = ext.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    RiskMetricCard(
                        label = "Max Drawdown",
                        value = MoneyMath.formatNaira(filteredMetrics.maxDrawdown),
                        valueColor = if (filteredMetrics.maxDrawdown < MoneyMath.ZERO) ext.dangerCrimson else ext.textSecondary,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    RiskMetricCard(
                        label = "Avg Cashout",
                        value = if (filteredMetrics.wins > 0) MoneyMath.formatMultiplier(filteredMetrics.avgCashout) else "—",
                        valueColor = if (filteredMetrics.wins > 0) ext.textPrimary else ext.textSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    RiskMetricCard(
                        label = "Turnover",
                        value = MoneyMath.formatNaira(filteredMetrics.turnover),
                        valueColor = ext.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 6. Interactive Monthly Target Heatmap (Tap any past day for Ledger Breakdown)
        item {
            TerBetCard(modifier = Modifier.testTag("targets_heatmap_card")) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "MONTHLY TARGET HEATMAP",
                            style = MaterialTheme.typography.labelMedium,
                            color = ext.textSecondary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "${state.currentMonthLabel.ifBlank { "Current Month" }} • Tap day for breakdown",
                            style = MaterialTheme.typography.bodyMedium,
                            color = ext.textSecondary
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))

                val weeks = state.monthlyHeatmap.chunked(7)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    weeks.forEach { week ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            week.forEach { day ->
                                val cellColor = when (day.outcome) {
                                    HeatmapOutcome.HIT -> ext.profitEmerald
                                    HeatmapOutcome.MISS -> ext.dangerCrimson
                                    HeatmapOutcome.NO_DATA -> ext.borderSubtle.copy(alpha = 0.7f)
                                    HeatmapOutcome.UPCOMING -> ext.surfaceInput
                                }
                                val dayTextColor = when (day.outcome) {
                                    HeatmapOutcome.HIT, HeatmapOutcome.MISS -> Color.White
                                    else -> ext.textSecondary
                                }
                                val isClickable = day.outcome != HeatmapOutcome.UPCOMING
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(34.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(cellColor)
                                        .then(
                                            if (isClickable) {
                                                Modifier.clickable { inspectedHeatmapDay = day }
                                            } else {
                                                Modifier
                                            }
                                        )
                                        .testTag("heatmap_day_${day.dayOfMonth}"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "${day.dayOfMonth}",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontFeatureSettings = "tnum",
                                            fontWeight = if (day.outcome == HeatmapOutcome.HIT || day.outcome == HeatmapOutcome.MISS) {
                                                FontWeight.Bold
                                            } else {
                                                FontWeight.Normal
                                            }
                                        ),
                                        color = dayTextColor
                                    )
                                }
                            }
                            repeat(7 - week.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    HeatmapLegendItem("Hit", ext.profitEmerald)
                    HeatmapLegendItem("Miss", ext.dangerCrimson)
                    HeatmapLegendItem("No Bets", ext.borderSubtle.copy(alpha = 0.7f))
                    HeatmapLegendItem("Upcoming", ext.surfaceInput)
                }
            }
        }
    }

    // Dialog: Inspect tapped Heatmap Day Ledger Breakdown
    inspectedHeatmapDay?.let { day ->
        val dayEntries = remember(state.ledger, day.dayOfMonth) {
            filterLedgerForCurrentMonthDayWat(state.ledger, day.dayOfMonth)
        }
        val dayNetPnl = dayEntries.fold(MoneyMath.ZERO) { acc, r -> acc.add(r.pnl) }
        val dayWins = dayEntries.count { it.result == "WIN" }
        val dayLosses = dayEntries.size - dayWins

        AlertDialog(
            onDismissRequest = { inspectedHeatmapDay = null },
            title = { Text("Day ${day.dayOfMonth} • ${state.currentMonthLabel}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, ext.borderSubtle, RoundedCornerShape(10.dp))
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("Net P&L", style = MaterialTheme.typography.labelMedium, color = ext.textSecondary)
                            NairaText(
                                amount = dayNetPnl,
                                includePlusSign = true,
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                color = if (dayNetPnl >= MoneyMath.ZERO) ext.profitEmerald else ext.dangerCrimson
                            )
                        }
                        StatusPill(
                            text = "${dayWins}W / ${dayLosses}L",
                            tone = if (dayNetPnl >= MoneyMath.ZERO) PillTone.EMERALD else PillTone.CRIMSON
                        )
                    }

                    if (dayEntries.isEmpty()) {
                        Text(
                            text = "No settled bets recorded on Day ${day.dayOfMonth} (WAT).",
                            style = MaterialTheme.typography.bodyMedium,
                            color = ext.textSecondary
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            dayEntries.take(8).forEach { row ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(ext.surfaceInput)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${row.gameId} • ${row.executionMode}",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = ext.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${LedgerExporter.formatWatTimestamp(row.timestamp).takeLast(12)} • Step ${row.martingaleStep} @ ${MoneyMath.formatMultiplier(row.crashMultiplier)}",
                                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                            color = ext.textSecondary
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    NairaText(
                                        amount = row.pnl,
                                        includePlusSign = true,
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                        color = if (row.pnl >= MoneyMath.ZERO) ext.profitEmerald else ext.dangerCrimson
                                    )
                                }
                            }
                            if (dayEntries.size > 8) {
                                Text(
                                    text = "+ ${dayEntries.size - 8} more bet(s) — use Export CSV for full log",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ext.textSecondary
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { inspectedHeatmapDay = null }) { Text("Close") }
            }
        )
    }

    // Dialog: Select Game Type before launching a Target into the Browser Lobby
    launchingTargetId?.let { targetIdToLaunch ->
        val activeProviderId = state.tabs.firstOrNull { it.isActiveTab == 1 }?.providerId
            ?: state.sportsbooks.firstOrNull()?.providerId
            ?: "FOOTBALL_COM"
        val providerLabel = state.sportsbooks.firstOrNull { it.providerId == activeProviderId }?.displayName
            ?: activeProviderId
        val allGames = remember(activeProviderId, state.preferences.selectedCrashGames) {
            ProviderPlaybookRegistry.gamesForProvider(
                providerId = activeProviderId,
                priorityGameIds = state.preferences.selectedCrashGames
            )
        }
        var searchQuery by remember { mutableStateOf("") }
        val filteredGames = remember(allGames, searchQuery) {
            val q = searchQuery.trim().lowercase()
            if (q.isEmpty()) allGames.take(18)
            else allGames.filter { it.displayName.lowercase().contains(q) }.take(24)
        }
        AlertDialog(
            onDismissRequest = { launchingTargetId = null },
            title = { Text("Choose Game • $providerLabel") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Pick the crash game you are entering so TerBet loads the right game profile and calibrated controls.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ext.textSecondary
                    )
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search $providerLabel games...") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("launch_target_game_search")
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        filteredGames.forEach { entry ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = ext.surfaceInput,
                                border = BorderStroke(1.dp, ext.borderSubtle),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onLaunchTarget(targetIdToLaunch, entry.gameId)
                                        launchingTargetId = null
                                    }
                                    .testTag("launch_target_game_${entry.gameId.lowercase()}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = entry.displayName,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = ext.textPrimary
                                    )
                                    Text(
                                        text = entry.group,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ext.textSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onLaunchTarget(targetIdToLaunch, null)
                        launchingTargetId = null
                    },
                    modifier = Modifier.testTag("launch_target_lobby_auto_button")
                ) {
                    Text("Lobby (Auto-detect)", color = ext.profitEmerald)
                }
            },
            dismissButton = {
                TextButton(onClick = { launchingTargetId = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Dialog: Create New Target Goal (with Strategy selector & zero default splits)
    if (showNewTargetDialog) {
        val defaultGoal = when (selectedTimeframe) {
            TargetTimeframe.DAILY -> "10000"
            TargetTimeframe.WEEKLY -> "50000"
            TargetTimeframe.MONTHLY -> "200000"
        }
        val suggestedTitle = "${selectedTimeframe.label} Target ${timeframeTargets.size + 1}"

        var titleInput by remember(selectedTimeframe, timeframeTargets.size) { mutableStateOf("") }
        var goalInput by remember(selectedTimeframe) { mutableStateOf(defaultGoal) }
        var stopLossInput by remember(selectedTimeframe) {
            mutableStateOf(state.preferences.globalDailyStopLossNgn.stripTrailingZeros().toPlainString())
        }
        var selectedStrategyId by remember(state.strategies) {
            mutableStateOf(state.strategies.firstOrNull()?.id)
        }

        AlertDialog(
            onDismissRequest = { showNewTargetDialog = false },
            title = { Text("New ${selectedTimeframe.label} Target") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = titleInput,
                        onValueChange = { titleInput = it },
                        label = { Text("Target Title") },
                        placeholder = { Text(suggestedTitle) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("new_target_title_input")
                    )
                    OutlinedTextField(
                        value = goalInput,
                        onValueChange = { goalInput = it.filter { c -> c.isDigit() || c == '.' } },
                        label = { Text("Total ${selectedTimeframe.label} Profit Goal (₦)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("new_target_goal_input")
                    )
                    OutlinedTextField(
                        value = stopLossInput,
                        onValueChange = { stopLossInput = it.filter { c -> c.isDigit() || c == '.' } },
                        label = { Text("Global Stop-Loss Cap (₦)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("new_target_stoploss_input")
                    )
                    StrategyDropdownPicker(
                        strategies = state.strategies,
                        selectedStrategyId = selectedStrategyId,
                        onSelect = { selectedStrategyId = it },
                        label = "Linked Strategy",
                        testTag = "new_target_strategy_picker"
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val finalTitle = titleInput.trim().ifBlank { suggestedTitle }
                        val goal = MoneyMath.safeParseNgn(goalInput, MoneyMath.ngn(10000))
                        val stopLoss = MoneyMath.safeParseNgn(stopLossInput, state.preferences.globalDailyStopLossNgn)

                        onCreateTargetWithSplits(
                            finalTitle,
                            selectedTimeframe,
                            goal,
                            stopLoss,
                            selectedStrategyId,
                            emptyList()
                        ) { createdId ->
                            selectedTargetId = createdId
                        }
                        showNewTargetDialog = false
                    },
                    modifier = Modifier.testTag("new_target_confirm_button")
                ) { Text("Create Target") }
            },
            dismissButton = {
                TextButton(onClick = { showNewTargetDialog = false }) { Text("Cancel") }
            }
        )
    }

    editingTargetId?.let { tid ->
        val currentGoal = state.targets.firstOrNull { it.id == tid }
        if (currentGoal != null) {
            var titleInput by remember(tid) {
                mutableStateOf(currentGoal.title.ifBlank { "${currentGoal.timeframe.label} Profit Target" })
            }
            var amountInput by remember(tid) {
                mutableStateOf(currentGoal.targetAmount.stripTrailingZeros().toPlainString())
            }
            var selectedStrategyId by remember(tid) {
                mutableStateOf(currentGoal.strategyId ?: state.strategies.firstOrNull()?.id)
            }
            val canDeleteTarget = state.targets.count { it.timeframe == currentGoal.timeframe } > 1
            AlertDialog(
                onDismissRequest = { editingTargetId = null },
                title = { Text("Edit ${currentGoal.timeframe.label} Target") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = titleInput,
                            onValueChange = { titleInput = it },
                            label = { Text("Target Title") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("edit_target_title_input")
                        )
                        OutlinedTextField(
                            value = amountInput,
                            onValueChange = { amountInput = it.filter { c -> c.isDigit() || c == '.' } },
                            label = { Text("Target Amount (₦)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("edit_target_amount_input")
                        )
                        StrategyDropdownPicker(
                            strategies = state.strategies,
                            selectedStrategyId = selectedStrategyId,
                            onSelect = { selectedStrategyId = it },
                            label = "Linked Strategy",
                            testTag = "edit_target_strategy_picker"
                        )
                        if (canDeleteTarget) {
                            TextButton(
                                onClick = {
                                    onDeleteTarget(tid)
                                    if (selectedTargetId == tid) selectedTargetId = null
                                    editingTargetId = null
                                },
                                modifier = Modifier.testTag("edit_target_delete_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.DeleteOutline,
                                    contentDescription = null,
                                    tint = ext.dangerCrimson,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Delete Target", color = ext.dangerCrimson)
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            onUpdateTargetGoal(
                                tid,
                                titleInput,
                                MoneyMath.safeParseNgn(amountInput, currentGoal.targetAmount),
                                selectedStrategyId
                            )
                            editingTargetId = null
                        },
                        modifier = Modifier.testTag("edit_target_save_button")
                    ) { Text("Save") }
                },
                dismissButton = {
                    TextButton(onClick = { editingTargetId = null }) { Text("Cancel") }
                }
            )
        }
    }

    editingSplit?.let { sp ->
        var allocInput by remember(sp.id) {
            mutableStateOf(sp.allocatedAmount.stripTrailingZeros().toPlainString())
        }
        var status by remember(sp.id) { mutableStateOf(sp.status) }
        var selectedStrategyId by remember(sp.id) {
            mutableStateOf(sp.strategyId.ifBlank { state.strategies.firstOrNull()?.id })
        }
        AlertDialog(
            onDismissRequest = { editingSplit = null },
            title = { Text("Edit Target Split") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = allocInput,
                        onValueChange = { allocInput = it.filter { c -> c.isDigit() || c == '.' } },
                        label = { Text("Allocated Profit Slice (₦)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    StrategyDropdownPicker(
                        strategies = state.strategies,
                        selectedStrategyId = selectedStrategyId,
                        onSelect = { selectedStrategyId = it },
                        label = "Split Strategy",
                        testTag = "edit_split_strategy_picker"
                    )
                    SegmentedSelector(
                        options = listOf(SplitStatus.RUNNING, SplitStatus.WAITING, SplitStatus.PAUSED),
                        selected = if (status in listOf(SplitStatus.RUNNING, SplitStatus.WAITING, SplitStatus.PAUSED)) status else SplitStatus.WAITING,
                        labelProvider = { it.label },
                        onSelect = { status = it },
                        testTagPrefix = "split_status"
                    )
                    TextButton(
                        onClick = {
                            onDeleteSplit(sp.id)
                            editingSplit = null
                        },
                        modifier = Modifier.testTag("edit_split_delete_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = null,
                            tint = ext.dangerCrimson,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Delete Split", color = ext.dangerCrimson)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    onUpdateSplit(
                        sp.id,
                        MoneyMath.safeParseNgn(allocInput, sp.allocatedAmount),
                        status,
                        selectedStrategyId
                    )
                    editingSplit = null
                }) { Text("Update") }
            },
            dismissButton = {
                TextButton(onClick = { editingSplit = null }) { Text("Cancel") }
            }
        )
    }

    if (showAddSplitDialog) {
        val firstSite = state.sportsbooks.firstOrNull()?.providerId ?: "FOOTBALL_COM"
        val firstStrat = activeTarget?.strategyId
            ?: state.strategies.firstOrNull()?.id
            ?: "strat_triggered_martingale"
        var selectedProvider by remember { mutableStateOf(firstSite) }
        var gameInput by remember { mutableStateOf("") }
        var allocInput by remember { mutableStateOf("2500") }
        var selectedStrategyId by remember(activeTarget?.id, state.strategies) {
            mutableStateOf<String?>(firstStrat)
        }
        AlertDialog(
            onDismissRequest = { showAddSplitDialog = false },
            title = { Text("Add Multi-Game Target Split") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (state.sportsbooks.isNotEmpty()) {
                        SegmentedSelector(
                            options = state.sportsbooks.take(3).map { it.providerId },
                            selected = selectedProvider,
                            labelProvider = { pid ->
                                state.sportsbooks.firstOrNull { it.providerId == pid }?.displayName ?: pid
                            },
                            onSelect = { selectedProvider = it },
                            testTagPrefix = "add_split_provider"
                        )
                    }
                    OutlinedTextField(
                        value = gameInput,
                        onValueChange = { gameInput = it },
                        label = { Text("Crash Game Name") },
                        placeholder = { Text("e.g. Aviator, Super Hero, Danfo Crash") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("add_split_game_input")
                    )
                    val quickGames = remember(state.preferences.selectedCrashGames) {
                        val picked = state.preferences.selectedCrashGames.map {
                            ProviderPlaybookRegistry.resolveDisplayName(it)
                        }
                        val extras = ProviderPlaybookRegistry.FOOTBALL_COM_CRASH_GAMES
                            .map { it.displayName }
                            .filterNot { it in picked }
                            .take(12)
                        (picked + extras).distinct()
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        quickGames.forEach { name ->
                            val isChosen = gameInput.equals(name, ignoreCase = true)
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = if (isChosen) ext.profitEmerald else ext.surfaceInput,
                                border = BorderStroke(
                                    1.dp,
                                    if (isChosen) ext.profitEmerald else ext.borderSubtle
                                ),
                                modifier = Modifier.clickable { gameInput = name }
                            ) {
                                Text(
                                    text = name,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isChosen) Color.White else ext.textPrimary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = allocInput,
                        onValueChange = { allocInput = it.filter { c -> c.isDigit() || c == '.' } },
                        label = { Text("Allocated Profit Slice (₦)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("add_split_amount_input")
                    )
                    StrategyDropdownPicker(
                        strategies = state.strategies,
                        selectedStrategyId = selectedStrategyId,
                        onSelect = { selectedStrategyId = it },
                        label = "Split Strategy",
                        testTag = "add_split_strategy_picker"
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onAddSplit(
                            activeTarget?.id.orEmpty(),
                            selectedProvider,
                            gameInput.trim().ifBlank { "Crash Game" },
                            MoneyMath.safeParseNgn(allocInput, MoneyMath.ngn(2500)),
                            selectedStrategyId ?: firstStrat
                        )
                        showAddSplitDialog = false
                    },
                    modifier = Modifier.testTag("add_split_confirm_button")
                ) { Text("Add Split") }
            },
            dismissButton = {
                TextButton(onClick = { showAddSplitDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun StrategyDropdownPicker(
    strategies: List<StrategyConfig>,
    selectedStrategyId: String?,
    onSelect: (String) -> Unit,
    label: String,
    testTag: String
) {
    val ext = TerBetThemeTokens.colors
    var expanded by remember { mutableStateOf(false) }
    val selectedStrategy = strategies.firstOrNull { it.id == selectedStrategyId } ?: strategies.firstOrNull()

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = ext.textSecondary
        )
        Box(modifier = Modifier.fillMaxWidth()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = ext.surfaceInput,
                border = BorderStroke(1.dp, ext.borderSubtle),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = true }
                    .testTag(testTag)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = selectedStrategy?.let {
                            "${it.name} (${MoneyMath.formatMultiplier(it.targetOdds)})"
                        } ?: "Select Strategy",
                        style = MaterialTheme.typography.bodyMedium,
                        color = ext.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "▾",
                        style = MaterialTheme.typography.labelMedium,
                        color = ext.textSecondary
                    )
                }
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false }
            ) {
                strategies.forEach { strat ->
                    DropdownMenuItem(
                        text = { Text("${strat.name} (${MoneyMath.formatMultiplier(strat.targetOdds)})") },
                        onClick = {
                            expanded = false
                            onSelect(strat.id)
                        }
                    )
                }
            }
        }
    }
}

private fun computeModeMetrics(ledger: List<BetLedgerEntity>): PortfolioMetrics {
    if (ledger.isEmpty()) {
        return PortfolioMetrics(
            totalBets = 0,
            wins = 0,
            winRatePercent = 0,
            maxDrawdown = MoneyMath.ZERO,
            avgCashout = MoneyMath.ZERO,
            turnover = MoneyMath.ZERO,
            netPnl = MoneyMath.ZERO,
            netRoiPercent = MoneyMath.ZERO,
            deepestStep = 0
        )
    }
    var wins = 0
    var turnover = MoneyMath.ZERO
    var netPnl = MoneyMath.ZERO
    var runningPnl = MoneyMath.ZERO
    var peakPnl = MoneyMath.ZERO
    var maxDrawdown = MoneyMath.ZERO
    var winningOddsSum = MoneyMath.ZERO
    var deepestStep = 0

    for (entry in ledger.asReversed()) {
        turnover = turnover.add(entry.stake)
        netPnl = netPnl.add(entry.pnl)
        runningPnl = runningPnl.add(entry.pnl)
        if (runningPnl > peakPnl) peakPnl = runningPnl
        val dd = runningPnl.subtract(peakPnl)
        if (dd < maxDrawdown) maxDrawdown = dd
        deepestStep = maxOf(deepestStep, entry.martingaleStep)
        if (entry.result == "WIN") {
            wins += 1
            winningOddsSum = winningOddsSum.add(entry.targetOdds)
        }
    }
    val winRate = ((wins.toDouble() / ledger.size.toDouble()) * 100.0).toInt()
    val avgCashout = if (wins > 0) {
        winningOddsSum.divide(BigDecimal(wins), 2, MoneyMath.ROUNDING)
    } else {
        MoneyMath.ZERO
    }
    return PortfolioMetrics(
        totalBets = ledger.size,
        wins = wins,
        winRatePercent = winRate,
        maxDrawdown = maxDrawdown,
        avgCashout = avgCashout,
        turnover = turnover,
        netPnl = netPnl,
        netRoiPercent = MoneyMath.computeRoiPercent(netPnl, turnover),
        deepestStep = deepestStep
    )
}

private fun filterLedgerForCurrentMonthDayWat(
    ledger: List<BetLedgerEntity>,
    dayOfMonth: Int
): List<BetLedgerEntity> {
    val nowCal = Calendar.getInstance(TargetTimeframeHelper.WAT_TIME_ZONE)
    val bounds = TargetTimeframeHelper.dayBoundsWat(
        year = nowCal.get(Calendar.YEAR),
        monthZeroBased = nowCal.get(Calendar.MONTH),
        dayOfMonth = dayOfMonth
    )
    return ledger.filter { it.timestamp in bounds.startMs..bounds.endMs }
}

@Composable
private fun RiskMetricCard(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    val ext = TerBetThemeTokens.colors
    TerBetCard(modifier = modifier, contentPadding = PaddingValues(14.dp)) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = ext.textSecondary)
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmall.copy(
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum"
            ),
            color = valueColor
        )
    }
}

@Composable
private fun HeatmapLegendItem(label: String, color: Color) {
    val ext = TerBetThemeTokens.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(text = label, style = MaterialTheme.typography.labelMedium, color = ext.textSecondary)
    }
}
