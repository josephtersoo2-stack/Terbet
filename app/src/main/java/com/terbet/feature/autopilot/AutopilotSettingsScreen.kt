package com.terbet.feature.autopilot

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.terbet.app.TerBetUiState
import com.terbet.core.designsystem.PillTone
import com.terbet.core.designsystem.SegmentedSelector
import com.terbet.core.designsystem.StatusPill
import com.terbet.core.designsystem.TerBetCard
import com.terbet.core.designsystem.TerBetThemeTokens
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.OrchestratorMode
import com.terbet.core.model.ThemeMode
import com.terbet.core.browser.vision.LobbyNavStrategy
import com.terbet.core.browser.vision.ProviderPlaybookRegistry
import com.terbet.core.realtime.RealtimeConnectionState
import com.terbet.core.security.AuthState
import com.terbet.core.security.BiometricAvailability
import com.terbet.feature.browser.CrashGameRosterDialog
import com.terbet.feature.browser.NavigationOrderDialog
import com.terbet.feature.targets.export.LedgerExporter
import kotlinx.coroutines.launch
import java.math.BigDecimal

@Composable
fun AutopilotSettingsScreen(
    state: TerBetUiState,
    openAntiKillDialogInitially: Boolean = false,
    onConsumeInitialAntiKillDialog: () -> Unit = {},
    onOpenAgentConsole: () -> Unit = {},
    onSignOut: () -> Unit = {},
    onSetOrchestratorMode: (OrchestratorMode) -> Unit,
    onSetAutoRotate: (Boolean) -> Unit,
    onSetVolatilityPause: (Boolean) -> Unit,
    onSetKeepScreenAwake: (Boolean) -> Unit,
    onSetOledDimEnabled: (Boolean) -> Unit,
    onLaunchOledDimNow: () -> Unit,
    onStartForegroundService: () -> Unit,
    onRequestBatteryWhitelist: () -> Unit,
    onOpenOemAutoStart: () -> Unit,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetPin: suspend (String) -> Result<Unit>,
    onDisablePin: () -> Unit,
    onSetBiometricEnabled: (Boolean) -> Unit,
    onSetAutoLockTimeoutMs: (Long) -> Unit,
    onSetHideInRecents: (Boolean) -> Unit,
    onSetShowLiveProfitOnLockScreen: (Boolean) -> Unit,
    onLockNow: () -> Unit,
    onSetGlobalStopLoss: (BigDecimal) -> Unit,
    onSetBalanceDesyncGuard: (Boolean) -> Unit,
    onSetAutoResumeOnCleanRecovery: (Boolean) -> Unit,
    onSetNaturalBreakEnabled: (Boolean) -> Unit = {},
    onRunAutopilotCheck: () -> Unit = {},
    onCheckAppUpdate: () -> Unit = {},
    onToggleCrashGame: (String) -> Unit = {},
    onSetSelectedCrashGames: (List<String>) -> Unit = {},
    onToggleAutoUiPanel: (Int) -> Unit = {},
    onClearBrowserCache: () -> Unit = {},
    onSetAutoSwitchEnabled: (Boolean) -> Unit = {},
    onSetAutoSwitchIdleSeconds: (Int) -> Unit = {},
    onSetAutoSwitchTargetTabId: (String) -> Unit = {},
    onSaveProviderNavOrder: (String, List<LobbyNavStrategy>) -> Unit = { _, _ -> },
    onResetProviderNavOrder: (String) -> Unit = {},
    onSaveCloudConfig: (String, String) -> Unit,
    onSyncNow: () -> Unit,
    onRestoreFromCloud: () -> Unit
) {
    val ext = TerBetThemeTokens.colors
    val prefs = state.preferences
    val scope = rememberCoroutineScope()

    var showAntiKillWizard by remember(openAntiKillDialogInitially) {
        mutableStateOf(openAntiKillDialogInitially)
    }
    var showPinSetupDialog by remember { mutableStateOf(false) }
    var pendingEnableBiometricAfterPin by remember { mutableStateOf(false) }
    var showStopLossDialog by remember { mutableStateOf(false) }
    var showCloudConfigDialog by remember { mutableStateOf(false) }
    var showCrashRosterDialog by remember { mutableStateOf(false) }
    var navOrderProviderTarget by remember { mutableStateOf<String?>(null) }

    if (openAntiKillDialogInitially) {
        onConsumeInitialAntiKillDialog()
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Header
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
                        imageVector = Icons.Filled.SmartToy,
                        contentDescription = null,
                        tint = ext.profitEmerald,
                        modifier = Modifier.size(24.dp)
                    )
                    Text(
                        text = stringResource(id = R.string.autopilot_system_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = ext.textPrimary
                    )
                }

                StatusPill(
                    text = if (state.serviceSnapshot.isRunning) "Engine ON" else if (state.extensionConnected) "Bridge Ready" else "Standby",
                    tone = if (state.serviceSnapshot.isRunning) PillTone.EMERALD else if (state.extensionConnected) PillTone.AMBER else PillTone.NEUTRAL,
                    showDot = true,
                    onClick = onStartForegroundService,
                    modifier = Modifier.testTag("autopilot_engine_pill")
                )
            }
        }

        // 2. Autopilot Orchestrator Card
        item {
            TerBetCard {
                Text(
                    text = "AUTOPILOT ORCHESTRATOR",
                    style = MaterialTheme.typography.labelMedium,
                    color = ext.textSecondary
                )
                Spacer(modifier = Modifier.height(10.dp))

                SegmentedSelector(
                    options = OrchestratorMode.entries,
                    selected = prefs.orchestratorMode,
                    labelProvider = {
                        if (it == OrchestratorMode.LLM_AGENT) "LLM AI (API Ready)" else it.label
                    },
                    onSelect = onSetOrchestratorMode,
                    testTagPrefix = "orchestrator"
                )

                Spacer(modifier = Modifier.height(12.dp))

                SettingToggleRow(
                    title = "Auto-Rotate Games on Target Hit",
                    subtitle = "Automatically switch to next game when target slice is reached",
                    checked = prefs.autoRotateOnTargetHit,
                    onCheckedChange = onSetAutoRotate,
                    testTag = "toggle_auto_rotate"
                )
                HorizontalDivider(color = ext.borderSubtle.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 8.dp))
                SettingToggleRow(
                    title = "Cold-Streak Volatility Pause",
                    subtitle = "Pause betting if rolling crash average drops below threshold",
                    checked = prefs.coldStreakVolatilityPause,
                    onCheckedChange = onSetVolatilityPause,
                    testTag = "toggle_volatility_pause"
                )
                HorizontalDivider(color = ext.borderSubtle.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 8.dp))
                SettingToggleRow(
                    title = "Natural Break Rule (Anti-Detection)",
                    subtitle = "Pause 2–4 minutes automatically after every ${prefs.naturalBreakEveryRounds} played rounds",
                    checked = prefs.naturalBreakEnabled,
                    onCheckedChange = onSetNaturalBreakEnabled,
                    testTag = "toggle_natural_break"
                )
                HorizontalDivider(color = ext.borderSubtle.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 8.dp))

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
                            imageVector = Icons.Filled.Security,
                            contentDescription = null,
                            tint = ext.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Hard Risk Validator",
                            style = MaterialTheme.typography.titleMedium,
                            color = ext.textPrimary
                        )
                    }
                    StatusPill(
                        text = "Enforced",
                        tone = PillTone.EMERALD,
                        leadingIcon = Icons.Filled.CheckCircle
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = onOpenAgentConsole,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ext.profitEmerald,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_open_agent_console_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Open AI Agent Console")
                }

                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onRunAutopilotCheck,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_run_autopilot_check_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.SmartToy,
                        contentDescription = null,
                        tint = ext.profitEmerald,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Run Autopilot Evaluation Now", color = ext.profitEmerald)
                }
            }
        }

        // 2b. Crash Games Roster (Football.com + iLotBet Categorized Catalog)
        item {
            val activeGames = prefs.selectedCrashGames
            val totalCatalogSize = ProviderPlaybookRegistry.ALL_KNOWN_CRASH_GAMES.size
            TerBetCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "CRASH GAMES ROSTER",
                        style = MaterialTheme.typography.labelMedium,
                        color = ext.textSecondary
                    )
                    StatusPill(
                        text = "${activeGames.size} / $totalCatalogSize",
                        tone = PillTone.EMERALD
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Choose Football.com (66) and iLotBet (22) crash games organized by category for Autopilot and calibrated Search.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ext.textSecondary
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    activeGames.forEachIndexed { idx, id ->
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = ext.profitEmerald.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.55f))
                        ) {
                            Text(
                                text = "#${idx + 1} ${ProviderPlaybookRegistry.resolveDisplayName(id)}",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = ext.profitEmerald,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { showCrashRosterDialog = true },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_select_crash_games_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.SportsEsports,
                        contentDescription = null,
                        tint = ext.profitEmerald,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Browse Crash Games (${activeGames.size} Active)",
                        color = ext.profitEmerald
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "AUTO UI SETUP PANELS (3-PANEL GAMES)",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = ext.textSecondary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Default is Panel 1. Enable extra panels for games like iLotBet Best Aviator that show 3 bet panels.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ext.textSecondary
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(1, 2, 3).forEach { panelNum ->
                        val active = panelNum in prefs.autoUiTargetPanels
                        OutlinedButton(
                            onClick = { onToggleAutoUiPanel(panelNum) },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            border = BorderStroke(
                                1.dp,
                                if (active) ext.profitEmerald else ext.borderSubtle
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("settings_auto_ui_panel_$panelNum")
                        ) {
                            Text(
                                text = if (active) "Panel $panelNum ✓" else "Panel $panelNum",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = if (active) ext.profitEmerald else ext.textSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(color = ext.borderSubtle)
                Spacer(modifier = Modifier.height(12.dp))

                // Auto-Switch Back to Active Game Tab
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SwapHoriz,
                            contentDescription = null,
                            tint = ext.profitEmerald,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "AUTO-SWITCH TO ACTIVE GAME",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = ext.textSecondary
                        )
                    }
                    StatusPill(
                        text = if (prefs.autoSwitchToActiveGameEnabled) "${prefs.autoSwitchIdleSeconds}s" else "OFF",
                        tone = if (prefs.autoSwitchToActiveGameEnabled) PillTone.EMERALD else PillTone.NEUTRAL
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                SettingToggleRow(
                    title = "Auto-Return After Idle",
                    subtitle = "Shows a 10s countdown banner with Abort before switching back to your active game tab.",
                    checked = prefs.autoSwitchToActiveGameEnabled,
                    onCheckedChange = onSetAutoSwitchEnabled,
                    testTag = "settings_auto_switch_toggle"
                )
                if (prefs.autoSwitchToActiveGameEnabled) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Idle timeout before countdown:",
                        style = MaterialTheme.typography.bodySmall,
                        color = ext.textSecondary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(30, 60, 120, 180).forEach { seconds ->
                            val selected = prefs.autoSwitchIdleSeconds == seconds
                            OutlinedButton(
                                onClick = { onSetAutoSwitchIdleSeconds(seconds) },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                border = BorderStroke(1.dp, if (selected) ext.profitEmerald else ext.borderSubtle),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("settings_auto_switch_timeout_$seconds")
                            ) {
                                Text(
                                    text = "${seconds}s",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (selected) ext.profitEmerald else ext.textSecondary,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                    if (state.tabs.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Target tab:",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.textSecondary
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            state.tabs.forEach { tab ->
                                val selected = prefs.autoSwitchTargetTabId == tab.tabId ||
                                    (prefs.autoSwitchTargetTabId.isBlank() && tab.isActiveTab == 1)
                                OutlinedButton(
                                    onClick = { onSetAutoSwitchTargetTabId(tab.tabId) },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                    border = BorderStroke(1.dp, if (selected) ext.profitEmerald else ext.borderSubtle),
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("settings_auto_switch_tab_${tab.tabId}")
                                ) {
                                    Text(
                                        text = tab.title.ifBlank { tab.gameId },
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (selected) ext.profitEmerald else ext.textSecondary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                OutlinedButton(
                    onClick = onClearBrowserCache,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.borderSubtle),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_clear_browser_cache_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteSweep,
                        contentDescription = null,
                        tint = ext.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Clear Browser Cache (Keep Logins)",
                        color = ext.textPrimary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        // 2c. Per-Provider Navigation Priority & Fallback Order
        item {
            val providerList = remember(state.sportsbooks) {
                val base = state.sportsbooks.map { it.providerId.uppercase() to it.displayName }
                val defaults = listOf(
                    "FOOTBALL_COM" to "Football.com",
                    "ILOTBET" to "iLotBet",
                    "SPORTYBET" to "SportyBet",
                    "BET9JA" to "Bet9ja"
                )
                (base + defaults).distinctBy { it.first }
            }
            TerBetCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "NAVIGATION PRIORITY PER PROVIDER",
                        style = MaterialTheme.typography.labelMedium,
                        color = ext.textSecondary
                    )
                    StatusPill(
                        text = "${prefs.providerNavOrderOverrides.size} Custom",
                        tone = if (prefs.providerNavOrderOverrides.isNotEmpty()) PillTone.EMERALD else PillTone.NEUTRAL
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Choose which navigation mode runs 1st and the fallback chain (or disable AI Vision) for each sportsbook.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ext.textSecondary
                )
                Spacer(modifier = Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    providerList.forEach { (provId, provName) ->
                        val pb = ProviderPlaybookRegistry.resolvePlaybook(
                            providerId = provId,
                            currentUrl = null,
                            customOrderOverrides = prefs.providerNavOrderOverrides
                        )
                        val chainText = pb.orderedStrategies.mapIndexed { idx, strat ->
                            "${idx + 1}. ${strat.shortLabel}"
                        }.joinToString(" → ")
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = ext.surfaceInput,
                            border = BorderStroke(1.dp, ext.borderSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { navOrderProviderTarget = provId }
                                .testTag("settings_nav_order_row_$provId")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        text = provName,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                        color = ext.textPrimary
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = chainText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ext.profitEmerald
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Filled.Edit,
                                    contentDescription = "Edit $provName navigation order",
                                    tint = ext.textSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { navOrderProviderTarget = providerList.firstOrNull()?.first ?: "FOOTBALL_COM" },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_configure_nav_order_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Route,
                        contentDescription = null,
                        tint = ext.profitEmerald,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Configure Primary & Fallback Modes",
                        color = ext.profitEmerald
                    )
                }
            }
        }

        // 3. Always-Awake & Anti-Kill Card
        item {
            TerBetCard {
                Text(
                    text = "ALWAYS-AWAKE & ANTI-KILL",
                    style = MaterialTheme.typography.labelMedium,
                    color = ext.textSecondary
                )
                Spacer(modifier = Modifier.height(10.dp))

                SettingToggleRow(
                    title = "Keep Screen Awake Always",
                    subtitle = "Prevents device display from sleeping during active sessions",
                    checked = prefs.keepScreenAwake,
                    onCheckedChange = onSetKeepScreenAwake,
                    testTag = "toggle_keep_awake"
                )
                HorizontalDivider(color = ext.borderSubtle.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 8.dp))
                SettingToggleRow(
                    title = "Blackout Dim Mode (OLED Shield)",
                    subtitle = "1% brightness telemetry overlay for battery & burn-in protection",
                    checked = prefs.oledDimEnabled,
                    onCheckedChange = onSetOledDimEnabled,
                    testTag = "toggle_oled_dim"
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StatusPill(
                        text = if (state.serviceSnapshot.isRunning) "FGS Active" else "Start FGS",
                        tone = if (state.serviceSnapshot.isRunning) PillTone.EMERALD else PillTone.AMBER,
                        leadingIcon = Icons.Filled.CheckCircle,
                        onClick = onStartForegroundService,
                        modifier = Modifier.weight(1f).testTag("chip_start_fgs")
                    )
                    StatusPill(
                        text = if (state.health.isIgnoringBatteryOptimizations) "Battery OK" else "Fix Battery",
                        tone = if (state.health.isIgnoringBatteryOptimizations) PillTone.EMERALD else PillTone.AMBER,
                        leadingIcon = if (state.health.isIgnoringBatteryOptimizations) Icons.Filled.CheckCircle else Icons.Filled.WarningAmber,
                        onClick = { showAntiKillWizard = true },
                        modifier = Modifier.weight(1f).testTag("chip_battery_wizard")
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onLaunchOledDimNow,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, ext.borderSubtle),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("settings_launch_oled_button")
                    ) {
                        Icon(Icons.Filled.Bedtime, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("OLED Dim Now", style = MaterialTheme.typography.labelLarge)
                    }

                    OutlinedButton(
                        onClick = { showAntiKillWizard = true },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("settings_oem_wizard_button")
                    ) {
                        Text("OEM Wizard", style = MaterialTheme.typography.labelLarge, color = ext.profitEmerald)
                    }
                }
            }
        }

        // 4. Security, Privacy & Appearance Card
        item {
            TerBetCard {
                Text(
                    text = "SECURITY, PRIVACY & THEME",
                    style = MaterialTheme.typography.labelMedium,
                    color = ext.textSecondary
                )
                Spacer(modifier = Modifier.height(10.dp))

                SegmentedSelector(
                    options = ThemeMode.entries,
                    selected = prefs.themeMode,
                    labelProvider = {
                        when (it) {
                            ThemeMode.DARK -> "Obsidian"
                            ThemeMode.LIGHT -> "Daylight"
                            ThemeMode.SYSTEM -> "System"
                        }
                    },
                    onSelect = onSetThemeMode,
                    testTagPrefix = "theme_mode"
                )

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { showPinSetupDialog = true },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ext.profitEmerald,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("settings_setup_pin_button")
                    ) {
                        Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (prefs.pinEnabled) "Change PIN" else "Set App PIN")
                    }

                    OutlinedButton(
                        onClick = onLockNow,
                        enabled = prefs.pinEnabled,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, ext.borderSubtle),
                        modifier = Modifier
                            .weight(0.8f)
                            .height(48.dp)
                            .testTag("settings_lock_now_button")
                    ) {
                        Text("Lock Now")
                    }
                }

                if (prefs.pinEnabled) {
                    Spacer(modifier = Modifier.height(8.dp))
                    TextButton(
                        onClick = onDisablePin,
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text("Disable PIN Lock", color = ext.dangerCrimson)
                    }
                }

                HorizontalDivider(color = ext.borderSubtle.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 8.dp))

                SettingToggleRow(
                    title = "Face ID & Fingerprint Unlock",
                    subtitle = when (state.biometricAvailability) {
                        BiometricAvailability.Available ->
                            if (!prefs.pinEnabled) "Tap to set a backup PIN & enable Face ID / Fingerprint"
                            else "Face ID & fingerprint ready for quick unlock"
                        BiometricAvailability.NotEnrolled -> "Enroll Face ID or fingerprint in Android Settings first"
                        BiometricAvailability.Unavailable -> "Biometric unlock hardware not detected on device"
                    },
                    checked = prefs.biometricEnabled,
                    onCheckedChange = { enabled ->
                        if (enabled && !prefs.pinEnabled) {
                            pendingEnableBiometricAfterPin = true
                            showPinSetupDialog = true
                        } else {
                            onSetBiometricEnabled(enabled)
                        }
                    },
                    testTag = "toggle_biometric"
                )

                HorizontalDivider(color = ext.borderSubtle.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 8.dp))

                Text(
                    text = "Auto-Lock Background Timeout",
                    style = MaterialTheme.typography.titleMedium,
                    color = ext.textPrimary
                )
                Spacer(modifier = Modifier.height(6.dp))
                val timeouts = listOf(0L to "Immediate", 60_000L to "1 min", 300_000L to "5 min")
                SegmentedSelector(
                    options = timeouts.map { it.first },
                    selected = prefs.autoLockTimeoutMs,
                    labelProvider = { ms -> timeouts.firstOrNull { it.first == ms }?.second ?: "1 min" },
                    onSelect = onSetAutoLockTimeoutMs,
                    testTagPrefix = "autolock"
                )

                HorizontalDivider(color = ext.borderSubtle.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 8.dp))

                SettingToggleRow(
                    title = "Privacy Shield (FLAG_SECURE)",
                    subtitle = "Blocks screenshots, screen capture & Recents preview (enable on physical phones)",
                    checked = prefs.hideInRecents,
                    onCheckedChange = onSetHideInRecents,
                    testTag = "toggle_flag_secure"
                )
                HorizontalDivider(color = ext.borderSubtle.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 8.dp))
                SettingToggleRow(
                    title = "Show Live Profit on Lock Screen",
                    subtitle = "Privacy default OFF: shows generic 'TerBet • Active Session' when locked",
                    checked = prefs.showLiveProfitOnLockScreen,
                    onCheckedChange = onSetShowLiveProfitOnLockScreen,
                    testTag = "toggle_lockscreen_profit"
                )
            }
        }

        // 5. Global Circuit Breakers & Shared Hosting Control Plane
        item {
            TerBetCard {
                Text(
                    text = "GLOBAL CIRCUIT BREAKERS & CLOUD",
                    style = MaterialTheme.typography.labelMedium,
                    color = ext.textSecondary
                )
                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Global Daily Stop-Loss",
                        style = MaterialTheme.typography.titleMedium,
                        color = ext.textPrimary
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = ext.surfaceInput,
                        border = BorderStroke(1.dp, ext.borderSubtle),
                        modifier = Modifier
                            .clickable { showStopLossDialog = true }
                            .testTag("settings_global_stop_loss_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = MoneyMath.formatNaira(prefs.globalDailyStopLossNgn),
                                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                                color = ext.dangerCrimson
                            )
                            Icon(
                                imageVector = Icons.Filled.Edit,
                                contentDescription = "Edit Global Stop Loss",
                                tint = ext.textSecondary,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }

                HorizontalDivider(color = ext.borderSubtle.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 10.dp))

                SettingToggleRow(
                    title = "Balance Desync Guard",
                    subtitle = "Halt bot immediately if wallet balance disagrees with round telemetry",
                    checked = prefs.balanceDesyncGuard,
                    onCheckedChange = onSetBalanceDesyncGuard,
                    testTag = "toggle_desync_guard"
                )

                HorizontalDivider(color = ext.borderSubtle.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 10.dp))

                SettingToggleRow(
                    title = "Auto-Resume on Clean Recovery",
                    subtitle = "Resume automatically after crash/kill when in-flight bet reconciles cleanly",
                    checked = prefs.autoResumeOnCleanRecovery,
                    onCheckedChange = onSetAutoResumeOnCleanRecovery,
                    testTag = "toggle_auto_resume_clean_recovery"
                )

                HorizontalDivider(color = ext.borderSubtle.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "OTA Site Selectors ${state.otaSelectorVersion}",
                            style = MaterialTheme.typography.titleMedium,
                            color = ext.textPrimary
                        )
                        Text(
                            text = if (prefs.lastSyncEpochMs > 0L) {
                                "Last synced ${LedgerExporter.formatWatTimestamp(prefs.lastSyncEpochMs)}"
                            } else {
                                prefs.cloudBaseUrl
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = ext.textSecondary,
                            maxLines = 1
                        )
                    }
                    StatusPill(
                        text = if (state.unsyncedCount == 0) "Synced" else "${state.unsyncedCount} Pending",
                        tone = if (state.unsyncedCount == 0) PillTone.EMERALD else PillTone.AMBER
                    )
                }

                if (state.cloudSyncNeedsReauth) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = ext.warningAmber.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, ext.warningAmber.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_cloud_sync_reauth_notice")
                    ) {
                        Text(
                            text = "Cloud sync paused — your session stays signed in behind PIN/Biometric lock. Tap Sign Out & back in whenever you want to reconnect cloud sync.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.textPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { showCloudConfigDialog = true },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, ext.borderSubtle),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("settings_cloud_config_button")
                    ) {
                        Text("Server URL")
                    }

                    Button(
                        onClick = onSyncNow,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ext.profitEmerald,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("settings_sync_now_button")
                    ) {
                        Icon(Icons.Filled.CloudSync, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Sync Now")
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedButton(
                    onClick = onRestoreFromCloud,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_restore_cloud_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.CloudDownload,
                        contentDescription = null,
                        tint = ext.profitEmerald,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Restore Strategies & Targets from Cloud", color = ext.profitEmerald)
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedButton(
                    onClick = onCheckAppUpdate,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.borderSubtle),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_check_app_update_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.SystemUpdate,
                        contentDescription = null,
                        tint = ext.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Check for Self-Hosted APK Update", color = ext.textPrimary)
                }
            }
        }

        // 6. Account & Subscription Card
        item {
            val session = when (val auth = state.authState) {
                is AuthState.Authenticated -> auth.session
                is AuthState.SubscriptionExpired -> auth.session
                else -> null
            }
            val isExpired = state.authState is AuthState.SubscriptionExpired
            val ablyConnected = state.realtimeState is RealtimeConnectionState.Connected

            TerBetCard(modifier = Modifier.testTag("settings_account_card")) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "TERBET SAAS ACCOUNT",
                        style = MaterialTheme.typography.labelMedium,
                        color = ext.textSecondary
                    )
                    StatusPill(
                        text = if (ablyConnected) "Ably Live" else "Ably Standby",
                        tone = if (ablyConnected) PillTone.EMERALD else PillTone.NEUTRAL,
                        showDot = true
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = session?.username?.ifBlank { session.userEmail } ?: "Signed-In Subscriber",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = ext.textPrimary
                        )
                        if (!session?.userEmail.isNullOrBlank()) {
                            Text(
                                text = session!!.userEmail,
                                style = MaterialTheme.typography.bodySmall,
                                color = ext.textSecondary
                            )
                        }
                    }
                    StatusPill(
                        text = "${session?.planName?.uppercase() ?: "PRO"} • ${session?.subscriptionStatus ?: "ACTIVE"}",
                        tone = if (isExpired) PillTone.CRIMSON else PillTone.EMERALD
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedButton(
                    onClick = onSignOut,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ext.dangerCrimson.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("settings_sign_out_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Logout,
                        contentDescription = "Sign Out",
                        tint = ext.dangerCrimson,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Sign Out & Revoke Device Seat", color = ext.dangerCrimson)
                }
            }
        }
    }

    if (showAntiKillWizard) {
        AlertDialog(
            onDismissRequest = { showAntiKillWizard = false },
            title = { Text("OEM Anti-Kill Wizard") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = state.health.oemGuidanceTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = ext.profitEmerald
                    )
                    state.health.oemGuidanceSteps.forEachIndexed { idx, step ->
                        Text(
                            text = "${idx + 1}. $step",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    onRequestBatteryWhitelist()
                    showAntiKillWizard = false
                }) {
                    Text("Battery Whitelist")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    onOpenOemAutoStart()
                    showAntiKillWizard = false
                }) {
                    Text("OEM Settings")
                }
            }
        )
    }

    if (showPinSetupDialog) {
        PinSetupDialog(
            onDismiss = {
                pendingEnableBiometricAfterPin = false
                showPinSetupDialog = false
            },
            onConfirm = { newPin ->
                scope.launch {
                    val res = onSetPin(newPin)
                    if (res.isSuccess) {
                        if (pendingEnableBiometricAfterPin) {
                            onSetBiometricEnabled(true)
                            pendingEnableBiometricAfterPin = false
                        }
                        showPinSetupDialog = false
                    }
                }
            }
        )
    }

    if (showStopLossDialog) {
        var input by remember {
            mutableStateOf(prefs.globalDailyStopLossNgn.stripTrailingZeros().toPlainString())
        }
        AlertDialog(
            onDismissRequest = { showStopLossDialog = false },
            title = { Text("Global Daily Stop-Loss") },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.filter { c -> c.isDigit() || c == '.' } },
                    label = { Text("Hard Daily Loss Cap (₦)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    onSetGlobalStopLoss(MoneyMath.safeParseNgn(input, prefs.globalDailyStopLossNgn))
                    showStopLossDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showStopLossDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showCloudConfigDialog) {
        var urlInput by remember { mutableStateOf(prefs.cloudBaseUrl) }
        var keyInput by remember { mutableStateOf(prefs.provisioningKey) }
        AlertDialog(
            onDismissRequest = { showCloudConfigDialog = false },
            title = { Text("TerBet cPanel Control Plane") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = { Text("HTTPS API Base URL (/terbet-api/v1/)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = { keyInput = it },
                        label = { Text("Provisioning Key (from env.php)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    onSaveCloudConfig(urlInput, keyInput)
                    showCloudConfigDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showCloudConfigDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showCrashRosterDialog) {
        CrashGameRosterDialog(
            selectedGameIds = prefs.selectedCrashGames,
            onToggleGame = onToggleCrashGame,
            onSetSelectedGames = onSetSelectedCrashGames,
            onLaunchGame = null,
            onDismiss = { showCrashRosterDialog = false }
        )
    }

    val activeNavOrderProvider = navOrderProviderTarget
    if (activeNavOrderProvider != null) {
        NavigationOrderDialog(
            sportsbooks = state.sportsbooks,
            initialProviderId = activeNavOrderProvider,
            navOrderOverrides = prefs.providerNavOrderOverrides,
            calibrations = state.calibratedFingerprints,
            onSaveProviderOrder = onSaveProviderNavOrder,
            onResetProviderOrder = onResetProviderNavOrder,
            onDismiss = { navOrderProviderTarget = null }
        )
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    val ext = TerBetThemeTokens.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.titleMedium, color = ext.textPrimary)
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = subtitle, style = MaterialTheme.typography.bodyMedium, color = ext.textSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = ext.profitEmerald
            ),
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun PinSetupDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var pinLength by remember { mutableStateOf(4) }
    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Set TerBet Security PIN") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SegmentedSelector(
                    options = listOf(4, 6),
                    selected = pinLength,
                    labelProvider = { "$it Digits" },
                    onSelect = { pinLength = it; pin = ""; confirmPin = ""; error = null },
                    testTagPrefix = "pin_length"
                )
                OutlinedTextField(
                    value = pin,
                    onValueChange = { if (it.length <= pinLength && it.all(Char::isDigit)) pin = it; error = null },
                    label = { Text("Enter $pinLength-digit PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("pin_setup_input")
                )
                OutlinedTextField(
                    value = confirmPin,
                    onValueChange = { if (it.length <= pinLength && it.all(Char::isDigit)) confirmPin = it; error = null },
                    label = { Text("Confirm PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("pin_setup_confirm_input")
                )
                if (error != null) {
                    Text(text = error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    when {
                        pin.length != pinLength -> error = "Enter exactly $pinLength digits"
                        pin != confirmPin -> error = "PIN confirmation does not match"
                        else -> onConfirm(pin)
                    }
                },
                modifier = Modifier.testTag("pin_setup_save_button")
            ) { Text("Save PIN") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
