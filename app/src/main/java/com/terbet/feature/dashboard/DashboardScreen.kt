package com.terbet.feature.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import android.net.Uri
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.terbet.app.TerBetUiState
import com.terbet.core.database.SportsbookSiteEntity
import com.terbet.core.designsystem.NairaText
import com.terbet.core.designsystem.PillTone
import com.terbet.core.designsystem.StatusPill
import com.terbet.core.designsystem.TerBetBrandLogo
import com.terbet.core.designsystem.TerBetCard
import com.terbet.core.designsystem.TerBetThemeTokens
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.TargetTimeframe
import com.terbet.core.realtime.RealtimeConnectionState
import com.terbet.core.security.AuthState

@Composable
fun DashboardScreen(
    state: TerBetUiState,
    onToggleTheme: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAgentConsole: () -> Unit = {},
    onOpenAntiKillWizard: () -> Unit,
    onOpenTargets: () -> Unit = {},
    onResumeSession: (String) -> Unit,
    onOpenSportsbook: (SportsbookSiteEntity) -> Unit,
    onAddCustomSite: (String, String) -> String?,
    onOpenBrowserTab: (String) -> Unit,
    onDownloadAndInstallUpdate: () -> Unit = {},
    onOpenHomepage: (() -> Unit)? = null
) {
    val ext = TerBetThemeTokens.colors
    val dailyTarget = state.targets.firstOrNull { it.timeframe == TargetTimeframe.DAILY }
    val interruptedRuntime = state.runtimeStates.firstOrNull { it.needsResumeConfirmation == 1 }
    val activeBotCount = state.runtimeStates.count { it.isRunning == 1 }

    var showAddSiteDialog by remember { mutableStateOf(false) }
    var nowTickMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(1000L)
            nowTickMs = System.currentTimeMillis()
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Header Bar
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = if (onOpenHomepage != null) {
                        Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onOpenHomepage)
                            .padding(end = 6.dp)
                            .testTag("dashboard_open_homepage_button")
                    } else {
                        Modifier
                    }
                ) {
                    TerBetBrandLogo(size = 34.dp)
                    Column {
                        Text(
                            text = stringResource(id = R.string.dashboard_title),
                            style = MaterialTheme.typography.headlineSmall,
                            color = ext.textPrimary
                        )
                        if (onOpenHomepage != null) {
                            Text(
                                text = stringResource(id = R.string.dashboard_view_homepage_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = ext.profitEmerald
                            )
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    StatusPill(
                        text = if (activeBotCount > 0) "$activeBotCount Bots Running" else "Standby",
                        tone = if (activeBotCount > 0) PillTone.EMERALD else PillTone.NEUTRAL,
                        showDot = true,
                        modifier = Modifier.testTag("dashboard_bot_status_pill")
                    )
                    IconButton(
                        onClick = onToggleTheme,
                        modifier = Modifier.testTag("dashboard_theme_toggle")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Contrast,
                            contentDescription = stringResource(id = R.string.cd_toggle_theme),
                            tint = ext.textSecondary
                        )
                    }
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag("dashboard_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = stringResource(id = R.string.cd_open_settings),
                            tint = ext.textSecondary
                        )
                    }
                }
            }
        }

        // 1a. Subscription Expired Renewal Banner (blocks bot arming until renewed)
        val expiredAuth = state.authState as? AuthState.SubscriptionExpired
        if (expiredAuth != null) {
            item {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dashboard_subscription_expired_banner"),
                    shape = RoundedCornerShape(14.dp),
                    color = ext.dangerCrimson.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, ext.dangerCrimson.copy(alpha = 0.65f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.WarningAmber,
                            contentDescription = "Subscription expired warning",
                            tint = ext.dangerCrimson,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Subscription Renewal Required",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = ext.dangerCrimson
                            )
                            Text(
                                text = expiredAuth.message.ifBlank {
                                    "Your TerBet subscription has expired. Bot arming is paused until renewed."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = ext.textPrimary
                            )
                        }
                    }
                }
            }
        }

        // 1a-ii. Subscription, AI Quota & Ably Live Status Strip + 1-Tap AI Agent Console
        item {
            val session = when (val auth = state.authState) {
                is AuthState.Authenticated -> auth.session
                is AuthState.SubscriptionExpired -> auth.session
                else -> null
            }
            val planBadge = session?.planName?.uppercase()?.takeIf { it.isNotBlank() } ?: "PRO"
            val remainingCalls = state.agentQuota?.remainingCalls ?: session?.remainingDailyAiQuota
            val dailyLimit = state.agentQuota?.dailyCallLimit ?: session?.aiDailyCallLimit
            val quotaLabel = if (remainingCalls != null && dailyLimit != null) {
                "AI $remainingCalls/$dailyLimit"
            } else {
                "AI Ready"
            }
            val ablyConnected = state.realtimeState is RealtimeConnectionState.Connected
            val ablyConnecting = state.realtimeState is RealtimeConnectionState.Connecting

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("dashboard_saas_status_strip"),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, ext.borderSubtle)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        StatusPill(
                            text = planBadge,
                            tone = if (expiredAuth != null) PillTone.CRIMSON else PillTone.EMERALD
                        )
                        StatusPill(
                            text = quotaLabel,
                            tone = PillTone.NEUTRAL
                        )
                        StatusPill(
                            text = when {
                                ablyConnected -> "LIVE"
                                ablyConnecting -> "SYNC"
                                else -> "OFFLINE"
                            },
                            tone = when {
                                ablyConnected -> PillTone.EMERALD
                                ablyConnecting -> PillTone.AMBER
                                else -> PillTone.NEUTRAL
                            },
                            showDot = true
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onOpenAgentConsole,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ext.profitEmerald,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .height(36.dp)
                            .testTag("dashboard_open_agent_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = "Open AI Agent Console",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "AI Agent",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }
        }

        // 1b. Self-Hosted APK Update Available Banner (non-intrusive unless mandatory)
        val availableVersion = state.preferences.latestAvailableVersionName
        val hasApkUpdate = !availableVersion.isNullOrBlank() && !state.preferences.latestApkDownloadUrl.isNullOrBlank()
        if (hasApkUpdate) {
            item {
                val downloadingPct = state.updateDownloadProgress
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dashboard_update_banner"),
                    shape = RoundedCornerShape(14.dp),
                    color = ext.warningPillBg,
                    border = BorderStroke(1.dp, ext.warningAmber.copy(alpha = 0.65f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.SystemUpdate,
                                    contentDescription = null,
                                    tint = ext.warningAmber,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column {
                                    Text(
                                        text = "TerBet v$availableVersion Available",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = ext.textPrimary
                                    )
                                    Text(
                                        text = state.preferences.latestApkChangelog?.takeIf { it.isNotBlank() }
                                            ?: "SHA-256 verified self-hosted APK release",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ext.textSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                onClick = onDownloadAndInstallUpdate,
                                enabled = downloadingPct == null,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ext.warningAmber,
                                    contentColor = Color.Black
                                ),
                                shape = RoundedCornerShape(50),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("dashboard_install_update_button")
                            ) {
                                Text(
                                    text = if (downloadingPct != null) "$downloadingPct%" else "Update",
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                        if (downloadingPct != null) {
                            LinearProgressIndicator(
                                progress = { (downloadingPct / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(50)),
                                color = ext.warningAmber,
                                trackColor = ext.surfaceInput
                            )
                        }
                    }
                }
            }
        }

        // 2. Conditional Session Recovery Banner
        if (interruptedRuntime != null) {
            item {
                val gameLabel = interruptedRuntime.gameId.replace("_", " ").lowercase()
                    .split(" ").joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
                val interruptedMaxSteps = state.strategies
                    .firstOrNull { it.id == interruptedRuntime.strategyId }?.maxSteps ?: 6
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dashboard_recovery_banner"),
                    shape = RoundedCornerShape(14.dp),
                    color = ext.profitPillBg,
                    border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Session Restored • $gameLabel Step ${interruptedRuntime.currentStep}/$interruptedMaxSteps • Verified",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = ext.textPrimary,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = { onResumeSession(interruptedRuntime.tabId) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ext.profitEmerald.copy(alpha = 0.22f),
                                contentColor = ext.profitEmerald
                            ),
                            border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.55f)),
                            shape = RoundedCornerShape(50),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("dashboard_resume_button")
                        ) {
                            Text("Resume", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }

        // 3. Today's Target Hero Card
        item {
            val current = dailyTarget?.currentAmount ?: MoneyMath.ZERO
            val target = dailyTarget?.targetAmount ?: MoneyMath.ngn(10000)
            val pct = dailyTarget?.progressPercent ?: 0f
            val remaining = dailyTarget?.remainingAmount ?: target

            val linkedTargetStrat = dailyTarget?.strategyId?.let { sid ->
                state.strategies.firstOrNull { it.id == sid }
            }
            TerBetCard(
                onClick = onOpenTargets,
                modifier = Modifier.testTag("dashboard_today_target_card")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = dailyTarget?.title?.takeIf { it.isNotBlank() }?.uppercase()
                            ?: stringResource(id = R.string.dashboard_todays_target),
                        style = MaterialTheme.typography.labelMedium,
                        color = ext.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    StatusPill(
                        text = "${String.format("%.1f", pct)}%",
                        tone = PillTone.EMERALD
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(verticalAlignment = Alignment.Bottom) {
                    NairaText(
                        amount = current,
                        style = MaterialTheme.typography.displayLarge.copy(fontWeight = FontWeight.Bold),
                        color = ext.textPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "/ ${MoneyMath.formatNaira(target)}",
                        style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                        color = ext.textSecondary,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                LinearProgressIndicator(
                    progress = { (pct / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(10.dp)
                        .clip(RoundedCornerShape(50)),
                    color = ext.profitEmerald,
                    trackColor = ext.surfaceInput
                )

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${MoneyMath.formatNaira(remaining)} remaining today",
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        color = ext.textSecondary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (linkedTargetStrat != null) {
                        Spacer(modifier = Modifier.width(8.dp))
                        StatusPill(
                            text = linkedTargetStrat.name,
                            tone = PillTone.NEUTRAL
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // 3-Column Metrics Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, ext.borderSubtle.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                        .padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    val hasBets = state.metrics.totalBets > 0
                    TargetMiniMetric(
                        label = "Win Rate",
                        value = if (hasBets) "${state.metrics.winRatePercent}%" else "—",
                        valueColor = if (hasBets) ext.profitEmerald else ext.textSecondary
                    )
                    TargetMiniMetric(
                        label = "Deepest Step",
                        value = if (hasBets) "${state.metrics.deepestStep}" else "—",
                        valueColor = if (hasBets) ext.textPrimary else ext.textSecondary
                    )
                    TargetMiniMetric(
                        label = "Net ROI",
                        value = if (hasBets) "${if (state.metrics.netRoiPercent >= MoneyMath.ZERO) "+" else ""}${state.metrics.netRoiPercent.toPlainString()}%" else "—",
                        valueColor = when {
                            !hasBets -> ext.textSecondary
                            state.metrics.netRoiPercent >= MoneyMath.ZERO -> ext.profitEmerald
                            else -> ext.dangerCrimson
                        }
                    )
                }
            }
        }

        // 4. System Health Status Strip
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatusPill(
                    text = if (state.preferences.keepScreenAwake) "Awake ON" else "Awake OFF",
                    tone = if (state.preferences.keepScreenAwake) PillTone.EMERALD else PillTone.AMBER,
                    leadingIcon = Icons.Filled.CheckBox,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenSettings
                )
                StatusPill(
                    text = if (state.health.isAntiKillHealthy) "Anti-Kill OK" else "Anti-Kill Fix",
                    tone = if (state.health.isAntiKillHealthy) PillTone.EMERALD else PillTone.AMBER,
                    leadingIcon = if (state.health.isAntiKillHealthy) Icons.Filled.CheckBox else Icons.Filled.WarningAmber,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("dashboard_antikill_pill"),
                    onClick = onOpenAntiKillWizard
                )
                StatusPill(
                    text = if (state.unsyncedCount == 0) "Cloud Synced" else "${state.unsyncedCount} Pending",
                    tone = if (state.unsyncedCount == 0) PillTone.EMERALD else PillTone.AMBER,
                    leadingIcon = Icons.Filled.CheckBox,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenSettings
                )
            }
        }

        // 5. Sportsbook Launcher (2-column Grid)
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(id = R.string.dashboard_sportsbook_launcher),
                    style = MaterialTheme.typography.titleLarge,
                    color = ext.textPrimary
                )
                Text(
                    text = "${state.sportsbooks.size} Platforms",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.textSecondary
                )
            }
        }

        item {
            val allCards: List<SportsbookSiteEntity?> = state.sportsbooks + listOf(null)
            val rows = allCards.chunked(2)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowItems.forEach { site ->
                            if (site != null) {
                                val isActive = state.tabs.any { it.providerId == site.providerId }
                                SportsbookGridTile(
                                    site = site,
                                    isActive = isActive,
                                    onClick = { onOpenSportsbook(site) },
                                    modifier = Modifier.weight(1f)
                                )
                            } else {
                                AddSiteTile(
                                    onClick = { showAddSiteDialog = true },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        if (rowItems.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        // 6. Live Sessions (Strictly real user-configured / active sessions)
        val liveSessions = state.runtimeStates.filter { rt ->
            val hasTab = state.tabs.any { it.tabId == rt.tabId }
            val tel = state.tabTelemetry[rt.tabId]
            hasTab && (
                rt.isRunning == 1 ||
                    rt.needsResumeConfirmation == 1 ||
                    rt.targetSplitId != null ||
                    rt.sessionProfit.compareTo(MoneyMath.ZERO) != 0 ||
                    rt.deepestStepReached > 0 ||
                    tel?.iframeConnected == true
                )
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(id = R.string.dashboard_live_sessions),
                    style = MaterialTheme.typography.labelMedium,
                    color = ext.textSecondary
                )
                StatusPill(
                    text = when {
                        activeBotCount > 0 -> "LIVE"
                        liveSessions.isNotEmpty() -> "LINKED"
                        else -> "NONE"
                    },
                    tone = when {
                        activeBotCount > 0 -> PillTone.EMERALD
                        liveSessions.isNotEmpty() -> PillTone.AMBER
                        else -> PillTone.NEUTRAL
                    },
                    showDot = true
                )
            }
        }

        item {
            if (liveSessions.isEmpty()) {
                TerBetCard(modifier = Modifier.testTag("dashboard_empty_live_sessions")) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "No live sessions yet",
                            style = MaterialTheme.typography.titleMedium,
                            color = ext.textPrimary
                        )
                        Text(
                            text = "Start by setting your profit target and strategy in Targets, or open a sportsbook above to begin a real session.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = ext.textSecondary
                        )
                        Button(
                            onClick = onOpenTargets,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ext.profitEmerald,
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("dashboard_start_from_targets_button")
                        ) {
                            Text("Set Target & Launch Session", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    liveSessions.forEach { rt ->
                        val tab = state.tabs.firstOrNull { it.tabId == rt.tabId }
                        val strat = state.strategies.firstOrNull { it.id == rt.strategyId }
                        val linkedGoalAndSplit = rt.targetSplitId?.let { splitId ->
                            state.targets.firstNotNullOfOrNull { goal ->
                                goal.splits.firstOrNull { it.id == splitId }?.let { sp -> goal to sp }
                            }
                        }
                        val elapsedSec = ((nowTickMs - rt.updatedAt) / 1000L).coerceAtLeast(0L)
                        val ageLabel = when {
                            elapsedSec < 60L -> "${elapsedSec}s ago"
                            elapsedSec < 3600L -> "${elapsedSec / 60L}m ago"
                            else -> "${elapsedSec / 3600L}h ago"
                        }
                        val tel = state.tabTelemetry[rt.tabId]
                        val statusTag = when {
                            !state.hasActivatedBrowserThisRun -> "Tap to Resume"
                            rt.isRunning == 1 -> "Running"
                            rt.needsResumeConfirmation == 1 -> "Needs Recovery"
                            tel?.iframeConnected == true -> "Iframe Ready"
                            linkedGoalAndSplit != null -> "Target Linked"
                            else -> "Paused"
                        }
                        TerBetCard(
                            onClick = { onOpenBrowserTab(rt.tabId) },
                            modifier = Modifier.testTag("live_session_${rt.tabId}")
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${tab?.title ?: rt.gameId} • ${strat?.name ?: "Strategy"}",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = ext.textPrimary,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                NairaText(
                                    amount = rt.sessionProfit,
                                    includePlusSign = true,
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = if (rt.sessionProfit >= MoneyMath.ZERO) ext.profitEmerald else ext.dangerCrimson
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            val targetPrefix = linkedGoalAndSplit?.let { (goal, _) ->
                                "${goal.title.ifBlank { goal.timeframe.label }} • "
                            }.orEmpty()
                            Text(
                                text = "$targetPrefix$statusTag • Updated $ageLabel • Step ${rt.currentStep}/${strat?.maxSteps ?: 6} • Target ${MoneyMath.formatMultiplier(strat?.targetOdds ?: MoneyMath.ngn("1.50"))}",
                                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                color = ext.textSecondary
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddSiteDialog) {
        AddSportsbookDialog(
            onDismiss = { showAddSiteDialog = false },
            onConfirm = { name, url ->
                val error = onAddCustomSite(name, url)
                if (error == null) showAddSiteDialog = false
                error
            }
        )
    }

    // Blocking Mandatory Update Modal when server flags is_mandatory = true
    if (state.preferences.latestApkMandatory &&
        !state.preferences.latestAvailableVersionName.isNullOrBlank() &&
        !state.preferences.latestApkDownloadUrl.isNullOrBlank()
    ) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Mandatory Update — TerBet v${state.preferences.latestAvailableVersionName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = state.preferences.latestApkChangelog?.takeIf { it.isNotBlank() }
                            ?: "A critical security or site-adapter update is required before continuing.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    state.updateDownloadProgress?.let { pct ->
                        LinearProgressIndicator(
                            progress = { (pct / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = onDownloadAndInstallUpdate,
                    enabled = state.updateDownloadProgress == null,
                    modifier = Modifier.testTag("mandatory_update_install_button")
                ) {
                    Text(if (state.updateDownloadProgress != null) "Downloading ${state.updateDownloadProgress}%..." else "Download & Install")
                }
            }
        )
    }
}

@Composable
private fun TargetMiniMetric(label: String, value: String, valueColor: Color) {
    val ext = TerBetThemeTokens.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = label, style = MaterialTheme.typography.labelMedium, color = ext.textSecondary)
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge.copy(
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum"
            ),
            color = valueColor
        )
    }
}

@Composable
private fun SportsbookGridTile(
    site: SportsbookSiteEntity,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = TerBetThemeTokens.colors
    val context = LocalContext.current
    val fallbackLogoRes = remember(site.providerId) {
        when (site.providerId.uppercase()) {
            "FOOTBALL_COM" -> R.drawable.ic_logo_football_com
            "SPORTYBET" -> R.drawable.ic_logo_sportybet
            "BET9JA" -> R.drawable.ic_logo_bet9ja
            else -> null
        }
    }
    val logoUrl = remember(site.providerId, site.baseUrl) {
        val rawHost = runCatching { Uri.parse(site.baseUrl).host.orEmpty() }.getOrDefault("")
        val cleanDomain = when (site.providerId.uppercase()) {
            "FOOTBALL_COM" -> "football.com"
            "SPORTYBET" -> "sportybet.com"
            "BET9JA" -> "bet9ja.com"
            else -> rawHost.removePrefix("www.")
        }
        if (cleanDomain.isNotBlank()) {
            "https://www.google.com/s2/favicons?domain=$cleanDomain&sz=128"
        } else {
            null
        }
    }
    var imageFailed by remember(site.providerId, logoUrl) { mutableStateOf(false) }

    TerBetCard(
        modifier = modifier.testTag("sportsbook_tile_${site.providerId.lowercase()}"),
        contentPadding = PaddingValues(12.dp),
        onClick = onClick
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(ext.surfaceInput)
                    .border(1.dp, ext.borderSubtle, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (logoUrl != null && !imageFailed) {
                    val fallbackPainter = fallbackLogoRes?.let { painterResource(id = it) }
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(logoUrl)
                            .crossfade(true)
                            .build(),
                        contentDescription = "${site.displayName} logo",
                        placeholder = fallbackPainter,
                        error = fallbackPainter,
                        contentScale = ContentScale.Crop,
                        onError = {
                            if (fallbackLogoRes == null) {
                                imageFailed = true
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (fallbackLogoRes != null) {
                    androidx.compose.foundation.Image(
                        painter = painterResource(id = fallbackLogoRes),
                        contentDescription = "${site.displayName} logo",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text(
                        text = site.logoKey.take(2),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = ext.textPrimary
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = site.displayName,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = ext.textPrimary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                StatusPill(
                    text = if (isActive) "Active" else "Ready",
                    tone = if (isActive) PillTone.EMERALD else PillTone.AMBER
                )
            }
        }
    }
}

@Composable
private fun AddSiteTile(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val ext = TerBetThemeTokens.colors
    Surface(
        modifier = modifier
            .height(76.dp)
            .clickable(onClick = onClick)
            .testTag("dashboard_add_site_button"),
        shape = RoundedCornerShape(16.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, ext.borderSubtle)
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = null,
                tint = ext.textSecondary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Add Site",
                style = MaterialTheme.typography.titleMedium,
                color = ext.textSecondary
            )
        }
    }
}

@Composable
private fun AddSportsbookDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> String?
) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("https://") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Custom Sportsbook") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; error = null },
                    label = { Text("Platform Name (e.g. BetKing)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("add_site_name_input")
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it; error = null },
                    label = { Text("HTTPS Games URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("add_site_url_input")
                )
                if (error != null) {
                    Text(
                        text = error!!,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { error = onConfirm(name, url) },
                modifier = Modifier.testTag("add_site_confirm_button")
            ) {
                Text("Save Site")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
