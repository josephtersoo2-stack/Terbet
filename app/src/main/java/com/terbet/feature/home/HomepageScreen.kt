package com.terbet.feature.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.terbet.app.TerBetUiState
import com.terbet.core.designsystem.NairaText
import com.terbet.core.designsystem.TerBetBrandLogo
import com.terbet.core.realtime.RealtimeConnectionState
import com.terbet.core.security.AuthSessionSnapshot
import com.terbet.core.security.AuthState
import kotlinx.coroutines.delay

@Composable
fun HomepageScreen(
    state: TerBetUiState,
    onToggleTheme: () -> Unit,
    onOpenSignIn: () -> Unit,
    onOpenRegister: () -> Unit,
    onEnterWorkspace: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenStrategies: () -> Unit,
    onOpenTargets: () -> Unit,
    onOpenAgentConsole: () -> Unit,
    onSignOut: () -> Unit
) {
    val palette = rememberHomepagePalette()

    val session: AuthSessionSnapshot? = when (val auth = state.authState) {
        is AuthState.Authenticated -> auth.session
        is AuthState.SubscriptionExpired -> auth.session
        else -> null
    }
    val isLoggedIn = session != null
    val isSubscriptionExpired = state.authState is AuthState.SubscriptionExpired
    val activeBotCount = state.runtimeStates.count { it.isRunning == 1 }
    val remainingAiCalls = state.agentQuota?.remainingCalls ?: session?.remainingDailyAiQuota ?: 0
    val dailyAiLimit = state.agentQuota?.dailyCallLimit ?: session?.aiDailyCallLimit ?: 0
    val relayLabel = when (state.realtimeState) {
        is RealtimeConnectionState.Connected -> "ABLY LIVE"
        is RealtimeConnectionState.Connecting -> "SYNCING"
        else -> "STANDBY"
    }

    var heroRevealed by remember { mutableStateOf(false) }
    var sectionsRevealed by remember { mutableStateOf(false) }
    var expandedSpecId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        heroRevealed = true
        delay(120L)
        sectionsRevealed = true
    }

    val tickerSegments = remember(
        isLoggedIn,
        session,
        activeBotCount,
        state.tabs.size,
        remainingAiCalls,
        dailyAiLimit,
        relayLabel,
        state.preferences.homepageAnnouncement
    ) {
        buildList {
            if (state.preferences.homepageAnnouncement.isNotBlank()) {
                add(state.preferences.homepageAnnouncement.uppercase())
            }
            if (isLoggedIn && session != null) {
                add("OPERATOR @${session.username.uppercase()}")
                add("PLAN ${session.planName.uppercase()}")
                add("RELAY $relayLabel")
                add("$activeBotCount ACTIVE BOTS")
                add("${state.tabs.size} BROWSER TABS")
                add("AI QUOTA $remainingAiCalls/$dailyAiLimit")
            } else {
                add("MULTI-TAB GECKO AUTOMATION")
                add("HARDWARE KEYSTORE AES-256")
                add("DETERMINISTIC STOP-LOSS GUARD")
                add("AUTONOMOUS AI CO-PILOT")
                add("WAT LEDGER CLOUD SYNC")
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .draftingGridBackdrop(palette)
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
                .testTag("homepage_root_list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. Sticky-style Architectural Top Bar (Auth-Aware + Theme Flip)
            item {
                HomepageTopBar(
                    palette = palette,
                    session = session,
                    isSubscriptionExpired = isSubscriptionExpired,
                    onToggleTheme = onToggleTheme,
                    onOpenSignIn = onOpenSignIn,
                    onSignOut = onSignOut
                )
            }

            // 2. Editorial Hero Block (Staggered Spring Reveal, Zero Gradients)
            item {
                AnimatedVisibility(
                    visible = heroRevealed,
                    enter = fadeIn() + slideInVertically(
                        initialOffsetY = { it / 8 },
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioLowBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    )
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        // Index Kicker Stamp
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isSubscriptionExpired) palette.signalCrimson else palette.signalEmerald
                                    )
                            )
                            Text(
                                text = stringResource(
                                    id = if (isLoggedIn) R.string.homepage_kicker_member else R.string.homepage_kicker_guest
                                ),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = palette.inkSecondary
                            )
                        }

                        // Oversized Editorial Display Headline (Controlled from Backend!)
                        Text(
                            text = state.preferences.homepageHeadline,
                            style = MaterialTheme.typography.displayLarge.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = palette.inkPrimary,
                            modifier = Modifier.testTag("homepage_headline")
                        )

                        Text(
                            text = stringResource(
                                id = if (isLoggedIn) R.string.homepage_subheadline_member else R.string.homepage_subheadline_guest
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = palette.inkSecondary
                        )

                        // Subscription Expired Warning (ONLY when logged in & expired)
                        if (isSubscriptionExpired) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = palette.signalCrimson.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, palette.signalCrimson.copy(alpha = 0.6f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("homepage_expired_banner")
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.WarningAmber,
                                        contentDescription = null,
                                        tint = palette.signalCrimson,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        text = stringResource(id = R.string.subscription_renewal_body),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = palette.inkPrimary
                                    )
                                }
                            }
                        }

                        // Auth-Aware Hero Action Buttons (STRICT separation: Sign In/Register ONLY when logged out)
                        if (!isLoggedIn) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = onOpenSignIn,
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = palette.signalEmerald,
                                        contentColor = Color.White
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(52.dp)
                                        .testTag("homepage_hero_sign_in")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Login,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = stringResource(id = R.string.login_cta),
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                }

                                OutlinedButton(
                                    onClick = onOpenRegister,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, palette.inkPrimary),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(52.dp)
                                        .testTag("homepage_hero_register")
                                ) {
                                    Text(
                                        text = stringResource(id = R.string.register_cta),
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                        color = palette.inkPrimary
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = onEnterWorkspace,
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = palette.signalEmerald,
                                        contentColor = Color.White
                                    ),
                                    modifier = Modifier
                                        .weight(1.15f)
                                        .height(52.dp)
                                        .testTag("homepage_hero_enter_workspace")
                                ) {
                                    Text(
                                        text = stringResource(id = R.string.homepage_enter_workspace),
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }

                                OutlinedButton(
                                    onClick = onOpenAgentConsole,
                                    enabled = !isSubscriptionExpired,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(
                                        1.dp,
                                        if (isSubscriptionExpired) palette.hairline else palette.inkPrimary
                                    ),
                                    modifier = Modifier
                                        .weight(0.85f)
                                        .height(52.dp)
                                        .testTag("homepage_hero_ai_copilot")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.AutoAwesome,
                                        contentDescription = null,
                                        tint = if (isSubscriptionExpired) palette.inkSecondary else palette.signalEmerald,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(id = R.string.homepage_open_ai_copilot),
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                        color = if (isSubscriptionExpired) palette.inkSecondary else palette.inkPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 3. Interactive Kinetic Instrument Canvas (PULSE / MATRIX / ORBIT)
            item {
                KineticInstrumentDeck(
                    palette = palette,
                    isAuthenticated = isLoggedIn,
                    liveStatusBadge = if (isLoggedIn) {
                        "$relayLabel • $activeBotCount BOTS • ${state.tabs.size} TABS"
                    } else {
                        "INTERACTIVE ENGINE PREVIEW • TAP MODES BELOW"
                    }
                )
            }

            // 4. Infinite Horizontal Exchange Telemetry Tape
            item {
                ExchangeTickerTape(
                    palette = palette,
                    segments = tickerSegments
                )
            }

            // 5. Live Operator Telemetry Strip (ONLY rendered when Logged In!)
            if (isLoggedIn && session != null) {
                item {
                    OperatorTelemetryStrip(
                        palette = palette,
                        state = state,
                        activeBotCount = activeBotCount,
                        remainingAiCalls = remainingAiCalls,
                        dailyAiLimit = dailyAiLimit,
                        relayLabel = relayLabel
                    )
                }
            }

            // 6. Asymmetric Swiss Editorial Bento Grid (01..04)
            item {
                AnimatedVisibility(
                    visible = sectionsRevealed,
                    enter = fadeIn() + slideInVertically(
                        initialOffsetY = { it / 10 },
                        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy)
                    )
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        // Plate 01 — Full-width featured module
                        EditorialBentoPlate(
                            index = "01",
                            title = "Multi-Tab Gecko Execution",
                            subtitle = if (isLoggedIn) {
                                "${state.tabs.size} tab(s) tracked • Direct browser engine bridge"
                            } else {
                                "Run isolated crash game sessions with passive temperature scouts."
                            },
                            expandedSpec = "Real GeckoView rendering engine with WebExtension DOM telemetry, OTA selector verification, and automatic crash-round recovery.",
                            icon = Icons.Filled.Explore,
                            accent = palette.signalEmerald,
                            palette = palette,
                            isLoggedIn = isLoggedIn,
                            isExpanded = !isLoggedIn && expandedSpecId == "01",
                            onClick = {
                                if (isLoggedIn) onOpenBrowser()
                                else expandedSpecId = if (expandedSpecId == "01") null else "01"
                            },
                            testTag = "homepage_bento_01"
                        )

                        // Plates 02 & 03 — Asymmetric side-by-side split
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            EditorialBentoPlate(
                                index = "02",
                                title = "Strategy Studio",
                                subtitle = if (isLoggedIn) {
                                    "${state.strategies.size} saved config(s)"
                                } else {
                                    "Martingale & custom caps."
                                },
                                expandedSpec = "Design deterministic progression curves, cold-streak volatility pauses, and mandatory local risk validation before any stake fires.",
                                icon = Icons.Filled.Tune,
                                accent = palette.signalAmber,
                                palette = palette,
                                isLoggedIn = isLoggedIn,
                                isExpanded = !isLoggedIn && expandedSpecId == "02",
                                onClick = {
                                    if (isLoggedIn) onOpenStrategies()
                                    else expandedSpecId = if (expandedSpecId == "02") null else "02"
                                },
                                testTag = "homepage_bento_02",
                                modifier = Modifier.weight(1f)
                            )

                            EditorialBentoPlate(
                                index = "03",
                                title = "AI Co-Pilot",
                                subtitle = if (isLoggedIn) {
                                    "$remainingAiCalls/$dailyAiLimit calls left"
                                } else {
                                    "Multi-provider AI router."
                                },
                                expandedSpec = "Autonomous mid-game orchestrator and visual lobby navigator backed by hard server-side USD caps and episodic memory.",
                                icon = Icons.Filled.SmartToy,
                                accent = palette.signalEmerald,
                                palette = palette,
                                isLoggedIn = isLoggedIn,
                                isExpanded = !isLoggedIn && expandedSpecId == "03",
                                onClick = {
                                    if (isLoggedIn) onOpenAgentConsole()
                                    else expandedSpecId = if (expandedSpecId == "03") null else "03"
                                },
                                testTag = "homepage_bento_03",
                                modifier = Modifier.weight(1f)
                            )
                        }

                        // Plate 04 — Full-width Targets & WAT Ledger module
                        EditorialBentoPlate(
                            index = "04",
                            title = "Targets, Heatmaps & WAT Ledger",
                            subtitle = if (isLoggedIn) {
                                "${state.targets.size} active goal(s) • ${state.ledger.size} recorded rounds"
                            } else {
                                "Daily/weekly profit splits, drawdown analytics, and encrypted cloud CSV backups."
                            },
                            expandedSpec = "Track net Naira P&L across sportsbooks in West Africa Time, export audited CSV ledgers, and auto-lock targets the instant goals hit.",
                            icon = Icons.Filled.TrackChanges,
                            accent = palette.signalAmber,
                            palette = palette,
                            isLoggedIn = isLoggedIn,
                            isExpanded = !isLoggedIn && expandedSpecId == "04",
                            onClick = {
                                if (isLoggedIn) onOpenTargets()
                                else expandedSpecId = if (expandedSpecId == "04") null else "04"
                            },
                            testTag = "homepage_bento_04"
                        )
                    }
                }
            }

            // 7. Interactive Risk Calibration Sandbox (Auth-aware CTA)
            item {
                RiskCalibrationSandbox(
                    palette = palette,
                    isAuthenticated = isLoggedIn,
                    onActionClick = {
                        if (isLoggedIn) onOpenStrategies() else onOpenRegister()
                    }
                )
            }

            // 8. Architectural Footer Plate (Auth-Aware — NO Login button when Logged In!)
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.plateBg,
                    border = BorderStroke(1.dp, palette.hairline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("homepage_footer_plate")
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Shield,
                                contentDescription = null,
                                tint = palette.signalEmerald,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = if (isLoggedIn && session != null) {
                                    "SIGNED IN AS @${session.username.uppercase()} • KEYSTORE PROTECTED"
                                } else {
                                    "DEVICE-BOUND LICENSE • 7-DAY TRIAL ON REGISTRATION"
                                },
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = palette.inkPrimary
                            )
                        }

                        HorizontalDivider(color = palette.hairline)

                        if (!isLoggedIn) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = onOpenRegister,
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = palette.signalEmerald,
                                        contentColor = Color.White
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("homepage_footer_register")
                                ) {
                                    Text(
                                        text = stringResource(id = R.string.register_cta),
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                    )
                                }
                                OutlinedButton(
                                    onClick = onOpenSignIn,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, palette.hairline),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("homepage_footer_sign_in")
                                ) {
                                    Text(
                                        text = stringResource(id = R.string.login_cta),
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                        color = palette.inkPrimary
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = onEnterWorkspace,
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = palette.signalEmerald,
                                        contentColor = Color.White
                                    ),
                                    modifier = Modifier
                                        .weight(1.2f)
                                        .height(48.dp)
                                        .testTag("homepage_footer_workspace")
                                ) {
                                    Text(
                                        text = stringResource(id = R.string.homepage_enter_workspace),
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                    )
                                }
                                OutlinedButton(
                                    onClick = onSignOut,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, palette.signalCrimson.copy(alpha = 0.55f)),
                                    modifier = Modifier
                                        .weight(0.8f)
                                        .height(48.dp)
                                        .testTag("homepage_footer_sign_out")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Logout,
                                        contentDescription = null,
                                        tint = palette.signalCrimson,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(id = R.string.homepage_sign_out),
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                        color = palette.signalCrimson
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun HomepageTopBar(
    palette: HomepagePalette,
    session: AuthSessionSnapshot?,
    isSubscriptionExpired: Boolean,
    onToggleTheme: () -> Unit,
    onOpenSignIn: () -> Unit,
    onSignOut: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("homepage_top_bar"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            TerBetBrandLogo(size = 38.dp)
            Column {
                Text(
                    text = "TERBET",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold
                    ),
                    color = palette.inkPrimary
                )
                if (session != null) {
                    val badge = if (isSubscriptionExpired) {
                        "EXPIRED"
                    } else if (session.isStaff) {
                        "ADMIN"
                    } else {
                        session.planName.uppercase().ifBlank { "PRO" }
                    }
                    Text(
                        text = "@${session.username} • $badge",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = if (isSubscriptionExpired) palette.signalCrimson else palette.signalEmerald,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("homepage_user_identity")
                    )
                } else {
                    Text(
                        text = "QUANT ENGINE",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkSecondary
                    )
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ThemeMechanicalSwitch(
                palette = palette,
                onToggleTheme = onToggleTheme
            )

            if (session == null) {
                Surface(
                    onClick = onOpenSignIn,
                    shape = RoundedCornerShape(8.dp),
                    color = palette.signalEmerald,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("homepage_header_sign_in")
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(id = R.string.login_cta),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = Color.White
                        )
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = palette.plateBg,
                    border = BorderStroke(1.dp, palette.hairline),
                    modifier = Modifier.size(48.dp)
                ) {
                    IconButton(
                        onClick = onSignOut,
                        modifier = Modifier.testTag("homepage_header_sign_out")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Logout,
                            contentDescription = stringResource(id = R.string.cd_homepage_sign_out),
                            tint = palette.signalCrimson,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OperatorTelemetryStrip(
    palette: HomepagePalette,
    state: TerBetUiState,
    activeBotCount: Int,
    remainingAiCalls: Int,
    dailyAiLimit: Int,
    relayLabel: String
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.plateBg,
        border = BorderStroke(1.dp, palette.hairline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("homepage_operator_telemetry")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "LIVE OPERATOR SNAPSHOT",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = palette.inkSecondary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.plateInsetBg)
                        .padding(10.dp)
                ) {
                    Text("NET P&L", style = MaterialTheme.typography.labelSmall, color = palette.inkSecondary)
                    NairaText(
                        amount = state.metrics.netPnl,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (state.metrics.netPnl.signum() >= 0) palette.signalEmerald else palette.signalCrimson,
                        includePlusSign = true
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.plateInsetBg)
                        .padding(10.dp)
                ) {
                    Text("ACTIVE BOTS", style = MaterialTheme.typography.labelSmall, color = palette.inkSecondary)
                    Text(
                        text = "$activeBotCount Running • ${state.tabs.size} Tabs",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum"
                        ),
                        color = palette.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.plateInsetBg)
                        .padding(10.dp)
                ) {
                    Text("DAILY AI QUOTA", style = MaterialTheme.typography.labelSmall, color = palette.inkSecondary)
                    Text(
                        text = "$remainingAiCalls / $dailyAiLimit Calls",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum"
                        ),
                        color = palette.inkPrimary
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.plateInsetBg)
                        .padding(10.dp)
                ) {
                    Text("CLOUD RELAY", style = MaterialTheme.typography.labelSmall, color = palette.inkSecondary)
                    Text(
                        text = relayLabel,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (relayLabel == "ABLY LIVE") palette.signalEmerald else palette.signalAmber
                    )
                }
            }
        }
    }
}

@Composable
private fun EditorialBentoPlate(
    index: String,
    title: String,
    subtitle: String,
    expandedSpec: String,
    icon: ImageVector,
    accent: Color,
    palette: HomepagePalette,
    isLoggedIn: Boolean,
    isExpanded: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMedium
                )
            )
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
        shape = RoundedCornerShape(14.dp),
        color = palette.plateBg,
        border = BorderStroke(1.dp, if (isExpanded) accent else palette.hairline)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = index,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum"
                        ),
                        color = accent
                    )
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Icon(
                    imageVector = when {
                        isLoggedIn -> Icons.AutoMirrored.Filled.ArrowForward
                        isExpanded -> Icons.Filled.ExpandLess
                        else -> Icons.Filled.ExpandMore
                    },
                    contentDescription = null,
                    tint = palette.inkSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }

            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = palette.inkPrimary
            )

            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkSecondary
            )

            if (isExpanded) {
                HorizontalDivider(color = palette.hairline)
                Text(
                    text = expandedSpec,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.inkPrimary
                )
            }
        }
    }
}
