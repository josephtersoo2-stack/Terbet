package com.terbet.feature.browser

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.terbet.app.CalibrationTestFeedback
import com.terbet.app.SpatialInspectionHint
import com.terbet.core.browser.gameui.GameControlAnchor
import com.terbet.core.browser.gameui.GameUiControlRegistry
import com.terbet.core.browser.vision.HybridLobbyNavigator
import com.terbet.core.browser.vision.LobbyNavStrategy
import com.terbet.core.browser.vision.ProviderPlaybookRegistry
import com.terbet.core.database.DomLobbyFingerprintEntity
import com.terbet.core.designsystem.PillTone
import com.terbet.core.designsystem.StatusPill
import com.terbet.core.designsystem.TerBetThemeTokens
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class CalibratorScopeMode {
    LOBBY_SPOTS,
    GAME_CONTROLS
}

private val CALIBRATOR_ACCENT_BLUE = Color(0xFF1D84FF)
private val CALIBRATOR_CYAN = Color(0xFF38BDF8)

/**
 * Native Compose Live Spatial Anchor Calibrator layered directly over GeckoView.
 *
 * Features:
 * - Top/Bottom dock flip + compact Collapse pill so no part of the webpage is ever blocked.
 * - Environment-aware per-provider playbooks (Football.com puts SEARCH_BOX & SEARCH_FIRST_RESULT
 *   first; searchless providers focus on direct game spots & category menus).
 * - Instant native tap-capture + live native Test Tap + end-to-end Test Search verification.
 */
@Composable
fun LiveSpatialCalibratorOverlay(
    providerId: String,
    providerDisplayName: String,
    currentUrl: String,
    selectedCrashGames: List<String>,
    calibratedEntries: List<DomLobbyFingerprintEntity>,
    testFeedback: CalibrationTestFeedback?,
    inspectedHint: SpatialInspectionHint?,
    onInspectPoint: (xNorm: Int, yNorm: Int, targetKey: String) -> Unit,
    onSaveSpatialCalibration: (
        providerId: String,
        targetKey: String,
        lobbyUrl: String,
        xNorm: Int,
        yNorm: Int,
        cssSelector: String,
        textMatch: String
    ) -> Unit,
    onTestSpatialTap: (xNorm: Int, yNorm: Int, targetKey: String) -> Unit,
    onTestSearchFlow: (providerId: String, targetGameId: String, lobbyUrl: String) -> Unit,
    onDeleteCalibration: (providerId: String, targetKey: String) -> Unit,
    onClearAllCalibrations: (providerId: String) -> Unit = {},
    onClose: () -> Unit,
    navOrderOverrides: Map<String, List<LobbyNavStrategy>> = emptyMap(),
    activeGameId: String = "AVIATOR",
    initialGameControlsMode: Boolean = false,
    onSelectGameForTab: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onClose)

    val ext = TerBetThemeTokens.colors
    val playbook = remember(providerId, currentUrl, navOrderOverrides) {
        ProviderPlaybookRegistry.resolvePlaybook(providerId, currentUrl, navOrderOverrides)
    }
    val initialNormalizedGameId = remember(activeGameId) {
        val norm = HybridLobbyNavigator.normalizeGameId(activeGameId)
        if (norm.isBlank() || norm == "LOBBY" || norm == "AUTO_DISCOVER" || norm == "PAPER_TEST") "AVIATOR" else norm
    }
    var calibratingGameId by remember(providerId, initialNormalizedGameId) {
        mutableStateOf(initialNormalizedGameId)
    }
    val normalizedGameId = calibratingGameId
    val gameDisplayTitle = remember(normalizedGameId) {
        ProviderPlaybookRegistry.resolveDisplayName(normalizedGameId)
    }
    var showCalibratorGamePicker by remember { mutableStateOf(false) }

    var scopeMode by remember(initialGameControlsMode) {
        mutableStateOf(if (initialGameControlsMode) CalibratorScopeMode.GAME_CONTROLS else CalibratorScopeMode.LOBBY_SPOTS)
    }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var selectedTargetKey by remember(playbook.providerId, normalizedGameId, initialGameControlsMode) {
        mutableStateOf(
            if (initialGameControlsMode || scopeMode == CalibratorScopeMode.GAME_CONTROLS) {
                GameUiControlRegistry.anchorKey(normalizedGameId, GameControlAnchor.AUTO_TAB)
            } else {
                playbook.recommendedCalibrationTargets.firstOrNull() ?: "AVIATOR"
            }
        )
    }
    var pickModeEnabled by remember { mutableStateOf(true) }
    var dockAtTop by remember { mutableStateOf(false) }
    var isCollapsed by remember { mutableStateOf(false) }
    var showCustomInput by remember { mutableStateOf(false) }
    var customTargetInput by remember { mutableStateOf("") }
    val draftCoordsByTarget = remember { mutableStateMapOf<String, Pair<Int, Int>>() }
    var rippleTrigger by remember { mutableIntStateOf(0) }
    val rippleProgress = remember { Animatable(0f) }

    LaunchedEffect(rippleTrigger) {
        if (rippleTrigger > 0) {
            rippleProgress.snapTo(0f)
            rippleProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing)
            )
        }
    }

    val savedByKey = remember(calibratedEntries) {
        val map = LinkedHashMap<String, DomLobbyFingerprintEntity>()
        calibratedEntries.forEach { entry ->
            val key = HybridLobbyNavigator.normalizeGameId(entry.gameId)
            map[key] = entry
        }
        map
    }

    val gameControlKeys = remember(normalizedGameId) {
        GameUiControlRegistry.allAnchorKeysForGame(normalizedGameId)
    }

    val allTargetKeys = remember(playbook, savedByKey, scopeMode, gameControlKeys) {
        if (scopeMode == CalibratorScopeMode.GAME_CONTROLS) {
            gameControlKeys
        } else {
            val base = playbook.recommendedCalibrationTargets
            val extras = savedByKey.keys.filterNot { it in base || GameUiControlRegistry.isGameControlAnchorKey(it) }
            base + extras
        }
    }

    LaunchedEffect(scopeMode, allTargetKeys) {
        if (selectedTargetKey !in allTargetKeys && allTargetKeys.isNotEmpty()) {
            selectedTargetKey = allTargetKeys.first()
        }
    }

    val selectedDisplayLabel = remember(selectedTargetKey) {
        if (GameUiControlRegistry.isGameControlAnchorKey(selectedTargetKey)) {
            GameUiControlRegistry.displayLabelForAnchorKey(selectedTargetKey)
        } else {
            selectedTargetKey
        }
    }

    val savedEntry = savedByKey[selectedTargetKey]
    val savedCoords = remember(savedEntry) {
        savedEntry?.let { HybridLobbyNavigator.parseEncodedCoords(it.lobbyUrlPattern) }
    }
    val draftCoords = draftCoordsByTarget[selectedTargetKey]
    val activeCoords = draftCoords ?: savedCoords
    val hasUnsavedDraft = draftCoords != null && draftCoords != savedCoords

    val searchFlowReady = remember(playbook, savedByKey, scopeMode) {
        scopeMode == CalibratorScopeMode.LOBBY_SPOTS &&
            playbook.supportsSearchFlow &&
            savedByKey[ProviderPlaybookRegistry.ANCHOR_SEARCH_BOX]?.let {
                HybridLobbyNavigator.parseEncodedCoords(it.lobbyUrlPattern)
            } != null &&
            savedByKey[ProviderPlaybookRegistry.ANCHOR_SEARCH_FIRST_RESULT]?.let {
                HybridLobbyNavigator.parseEncodedCoords(it.lobbyUrlPattern)
            } != null
    }
    val primarySearchTestGameId = remember(selectedCrashGames, selectedTargetKey) {
        val candidate = selectedTargetKey.takeIf {
            !ProviderPlaybookRegistry.isSearchAnchorKey(it) &&
                it != ProviderPlaybookRegistry.ANCHOR_CRASH_MENU &&
                !GameUiControlRegistry.isGameControlAnchorKey(it)
        }
        candidate ?: selectedCrashGames.firstOrNull() ?: "AVIATOR"
    }
    val primarySearchTestName = remember(primarySearchTestGameId) {
        ProviderPlaybookRegistry.resolveExactSearchQuery(primarySearchTestGameId)
    }

    val activeScreenPx = remember(activeCoords, viewportSize) {
        if (activeCoords != null && viewportSize.width > 0 && viewportSize.height > 0) {
            val sx = ((activeCoords.first / 1000f) * viewportSize.width).roundToInt()
            val sy = ((activeCoords.second / 1000f) * viewportSize.height).roundToInt()
            sx to sy
        } else {
            null
        }
    }

    val matchingHint = inspectedHint?.takeIf { hint ->
        hint.targetKey == selectedTargetKey &&
            activeCoords != null &&
            abs(hint.xNorm - activeCoords.first) <= 15 &&
            abs(hint.yNorm - activeCoords.second) <= 15
    }

    val activeFeedback = testFeedback?.takeIf {
        val norm = HybridLobbyNavigator.normalizeGameId(it.targetKey)
        norm == selectedTargetKey ||
            (searchFlowReady && norm == ProviderPlaybookRegistry.ANCHOR_SEARCH_FIRST_RESULT)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { viewportSize = it }
    ) {
        // 1. Native Tap-Capture & Crosshair Layer aligned 1:1 with GeckoView
        val captureModifier = if (pickModeEnabled) {
            Modifier
                .fillMaxSize()
                .pointerInput(selectedTargetKey, viewportSize) {
                    detectTapGestures { offset ->
                        if (viewportSize.width <= 0 || viewportSize.height <= 0) return@detectTapGestures
                        val xNorm = ((offset.x / viewportSize.width.toFloat()) * 1000f)
                            .roundToInt()
                            .coerceIn(0, 1000)
                        val yNorm = ((offset.y / viewportSize.height.toFloat()) * 1000f)
                            .roundToInt()
                            .coerceIn(0, 1000)
                        draftCoordsByTarget[selectedTargetKey] = xNorm to yNorm
                        onInspectPoint(xNorm, yNorm, selectedTargetKey)
                    }
                }
        } else {
            Modifier.fillMaxSize()
        }

        Canvas(
            modifier = captureModifier.testTag("spatial_calibrator_canvas")
        ) {
            val w = size.width
            val h = size.height
            if (w <= 1f || h <= 1f) return@Canvas

            if (pickModeEnabled) {
                drawRect(
                    color = CALIBRATOR_ACCENT_BLUE.copy(alpha = 0.72f),
                    topLeft = Offset(2.dp.toPx(), 2.dp.toPx()),
                    size = Size(w - 4.dp.toPx(), h - 4.dp.toPx()),
                    style = Stroke(width = 2.5.dp.toPx())
                )
            }

            // Secondary markers for other already-saved anchors in the active scope
            savedByKey.forEach { (key, entry) ->
                if (key == selectedTargetKey) return@forEach
                val belongsToScope = if (scopeMode == CalibratorScopeMode.GAME_CONTROLS) {
                    key in gameControlKeys
                } else {
                    !GameUiControlRegistry.isGameControlAnchorKey(key)
                }
                if (!belongsToScope) return@forEach
                val pt = HybridLobbyNavigator.parseEncodedCoords(entry.lobbyUrlPattern) ?: return@forEach
                val cx = (pt.first / 1000f) * w
                val cy = (pt.second / 1000f) * h
                drawCircle(
                    color = ext.profitEmerald.copy(alpha = 0.22f),
                    radius = 12.dp.toPx(),
                    center = Offset(cx, cy)
                )
                drawCircle(
                    color = ext.profitEmerald.copy(alpha = 0.85f),
                    radius = 4.dp.toPx(),
                    center = Offset(cx, cy)
                )
            }

            // Active target bullseye crosshair & animated Test Tap ripple
            if (activeCoords != null) {
                val cx = (activeCoords.first / 1000f) * w
                val cy = (activeCoords.second / 1000f) * h
                val center = Offset(cx, cy)
                val pinColor = if (hasUnsavedDraft) CALIBRATOR_ACCENT_BLUE else ext.profitEmerald

                if (rippleTrigger > 0 && rippleProgress.value < 1f) {
                    val p = rippleProgress.value
                    val rippleRadius = (16f + p * 46f).dp.toPx()
                    val rippleAlpha = (1f - p) * 0.85f
                    drawCircle(
                        color = CALIBRATOR_CYAN.copy(alpha = rippleAlpha * 0.28f),
                        radius = rippleRadius,
                        center = center
                    )
                    drawCircle(
                        color = CALIBRATOR_CYAN.copy(alpha = rippleAlpha),
                        radius = rippleRadius,
                        center = center,
                        style = Stroke(width = 3.dp.toPx())
                    )
                }

                drawCircle(
                    color = pinColor.copy(alpha = 0.20f),
                    radius = 22.dp.toPx(),
                    center = center
                )
                drawCircle(
                    color = pinColor,
                    radius = 15.dp.toPx(),
                    center = center,
                    style = Stroke(width = 2.5.dp.toPx())
                )
                val tickInner = 7.dp.toPx()
                val tickOuter = 23.dp.toPx()
                val tickStroke = 2.dp.toPx()
                drawLine(pinColor, Offset(cx - tickOuter, cy), Offset(cx - tickInner, cy), tickStroke)
                drawLine(pinColor, Offset(cx + tickInner, cy), Offset(cx + tickOuter, cy), tickStroke)
                drawLine(pinColor, Offset(cx, cy - tickOuter), Offset(cx, cy - tickInner), tickStroke)
                drawLine(pinColor, Offset(cx, cy + tickInner), Offset(cx, cy + tickOuter), tickStroke)

                drawCircle(color = Color.White, radius = 5.5.dp.toPx(), center = center)
                drawCircle(color = pinColor, radius = 3.5.dp.toPx(), center = center)
            }
        }

        // 2. Docked (Top or Bottom) or Compact Collapsed Calibrator Control Surface
        val panelAlignment = if (dockAtTop) Alignment.TopCenter else Alignment.BottomCenter

        if (isCollapsed) {
            Surface(
                modifier = Modifier
                    .align(panelAlignment)
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .pointerInput(Unit) { detectTapGestures { } }
                    .testTag("spatial_calibrator_collapsed_pill"),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                border = BorderStroke(
                    1.2.dp,
                    if (hasUnsavedDraft) CALIBRATOR_ACCENT_BLUE else ext.profitEmerald.copy(alpha = 0.65f)
                ),
                shadowElevation = 10.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.GpsFixed,
                        contentDescription = null,
                        tint = if (hasUnsavedDraft) CALIBRATOR_ACCENT_BLUE else ext.profitEmerald,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = selectedDisplayLabel,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = ext.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = activeCoords?.let { "Norm (${it.first}, ${it.second})" }
                                ?: if (pickModeEnabled) "Tap page to mark spot" else "Browse mode",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = ext.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // Pick / Browse quick switch
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (pickModeEnabled) CALIBRATOR_ACCENT_BLUE.copy(alpha = 0.16f) else ext.warningAmber.copy(alpha = 0.18f),
                        border = BorderStroke(1.dp, if (pickModeEnabled) CALIBRATOR_ACCENT_BLUE else ext.warningAmber),
                        modifier = Modifier
                            .clickable { pickModeEnabled = !pickModeEnabled }
                            .testTag("calibrator_collapsed_mode_toggle")
                    ) {
                        Text(
                            text = if (pickModeEnabled) "Pick" else "Browse",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = if (pickModeEnabled) CALIBRATOR_ACCENT_BLUE else ext.warningAmber,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                        )
                    }

                    // Quick inline Save when user tapped a new spot while collapsed
                    if (hasUnsavedDraft && activeCoords != null) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = ext.profitEmerald,
                            modifier = Modifier
                                .clickable {
                                    onSaveSpatialCalibration(
                                        providerId,
                                        selectedTargetKey,
                                        currentUrl,
                                        activeCoords.first,
                                        activeCoords.second,
                                        matchingHint?.cssSelector.orEmpty(),
                                        matchingHint?.textMatch.orEmpty()
                                    )
                                    draftCoordsByTarget.remove(selectedTargetKey)
                                }
                                .testTag("calibrator_collapsed_save_button")
                        ) {
                            Text(
                                text = "Save",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = { dockAtTop = !dockAtTop },
                        modifier = Modifier
                            .size(34.dp)
                            .testTag("calibrator_flip_dock_button")
                    ) {
                        Icon(
                            imageVector = if (dockAtTop) Icons.Filled.VerticalAlignBottom else Icons.Filled.VerticalAlignTop,
                            contentDescription = if (dockAtTop) "Move calibrator to bottom" else "Move calibrator to top",
                            tint = ext.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    IconButton(
                        onClick = { isCollapsed = false },
                        modifier = Modifier
                            .size(34.dp)
                            .testTag("calibrator_expand_button")
                    ) {
                        Icon(
                            imageVector = if (dockAtTop) Icons.Filled.ExpandMore else Icons.Filled.ExpandLess,
                            contentDescription = "Expand calibrator panel",
                            tint = ext.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        } else {
            val panelShape = if (dockAtTop) {
                RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp)
            } else {
                RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
            }

            Surface(
                modifier = Modifier
                    .align(panelAlignment)
                    .fillMaxWidth()
                    .pointerInput(Unit) { detectTapGestures { } }
                    .testTag("spatial_calibrator_sheet"),
                shape = panelShape,
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.98f),
                border = BorderStroke(1.dp, ext.borderSubtle),
                shadowElevation = 12.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    // Header Row: Icon + Title/Environment Badge + Pick/Browse + Flip Top/Bottom + Collapse + Close
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(CALIBRATOR_ACCENT_BLUE.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.GpsFixed,
                                contentDescription = "Live Spatial Anchor Calibrator",
                                tint = CALIBRATOR_ACCENT_BLUE,
                                modifier = Modifier.size(19.dp)
                            )
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Spatial Calibrator",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = ext.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = playbook.environmentBadge,
                                style = MaterialTheme.typography.labelSmall,
                                color = ext.profitEmerald,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = if (pickModeEnabled) {
                                CALIBRATOR_ACCENT_BLUE.copy(alpha = 0.16f)
                            } else {
                                ext.warningAmber.copy(alpha = 0.18f)
                            },
                            border = BorderStroke(
                                1.dp,
                                if (pickModeEnabled) CALIBRATOR_ACCENT_BLUE else ext.warningAmber
                            ),
                            modifier = Modifier
                                .clickable { pickModeEnabled = !pickModeEnabled }
                                .testTag("calibrator_mode_toggle")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = if (pickModeEnabled) Icons.Filled.TouchApp else Icons.Filled.PanTool,
                                    contentDescription = if (pickModeEnabled) "Switch to Browse mode" else "Switch to Pick mode",
                                    tint = if (pickModeEnabled) CALIBRATOR_ACCENT_BLUE else ext.warningAmber,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = if (pickModeEnabled) "Pick" else "Browse",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = if (pickModeEnabled) CALIBRATOR_ACCENT_BLUE else ext.warningAmber,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        // Flip Top / Bottom Dock Button
                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = ext.surfaceInput,
                            border = BorderStroke(1.dp, ext.borderSubtle),
                            modifier = Modifier
                                .size(34.dp)
                                .clickable { dockAtTop = !dockAtTop }
                                .testTag("calibrator_flip_dock_button")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (dockAtTop) Icons.Filled.VerticalAlignBottom else Icons.Filled.VerticalAlignTop,
                                    contentDescription = if (dockAtTop) "Dock panel at bottom" else "Flip panel to top",
                                    tint = ext.textPrimary,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }

                        // Collapse to Slim Pill Button
                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = ext.surfaceInput,
                            border = BorderStroke(1.dp, ext.borderSubtle),
                            modifier = Modifier
                                .size(34.dp)
                                .clickable { isCollapsed = true }
                                .testTag("calibrator_collapse_button")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (dockAtTop) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                    contentDescription = "Collapse calibrator into slim bar",
                                    tint = ext.textSecondary,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }

                        IconButton(
                            onClick = onClose,
                            modifier = Modifier
                                .size(32.dp)
                                .testTag("calibrator_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Close Calibrator",
                                tint = ext.textSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    // Scope Mode Switch: Lobby Spots | Game Controls (<active game>)
                    val gameControlsSavedCount = gameControlKeys.count { savedByKey.containsKey(it) }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val isLobby = scopeMode == CalibratorScopeMode.LOBBY_SPOTS
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isLobby) CALIBRATOR_ACCENT_BLUE.copy(alpha = 0.16f) else ext.surfaceInput,
                            border = BorderStroke(
                                1.dp,
                                if (isLobby) CALIBRATOR_ACCENT_BLUE else ext.borderSubtle
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    scopeMode = CalibratorScopeMode.LOBBY_SPOTS
                                    showCustomInput = false
                                }
                                .testTag("calibrator_scope_lobby")
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Lobby Spots",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = if (isLobby) CALIBRATOR_ACCENT_BLUE else ext.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        val isControls = scopeMode == CalibratorScopeMode.GAME_CONTROLS
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isControls) ext.profitEmerald.copy(alpha = 0.16f) else ext.surfaceInput,
                            border = BorderStroke(
                                1.dp,
                                if (isControls) ext.profitEmerald else ext.borderSubtle
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    scopeMode = CalibratorScopeMode.GAME_CONTROLS
                                    showCustomInput = false
                                }
                                .testTag("calibrator_scope_game_controls")
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Game Controls ($gameControlsSavedCount/5)",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = if (isControls) ext.profitEmerald else ext.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Per-Game Selector Bar in Game Controls Mode (separate calibration per provider game)
                    if (scopeMode == CalibratorScopeMode.GAME_CONTROLS) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = ext.surfaceInput,
                            border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showCalibratorGamePicker = true }
                                .testTag("calibrator_game_picker_bar")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.SportsEsports,
                                    contentDescription = "Choose game to calibrate",
                                    tint = ext.profitEmerald,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Calibrating: $gameDisplayTitle",
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                        color = ext.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "$providerDisplayName • $gameControlsSavedCount/5 controls saved • Tap to switch game",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ext.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = ext.profitEmerald.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.45f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = "Pick Game",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = ext.profitEmerald
                                        )
                                        Icon(
                                            imageVector = Icons.Filled.ExpandMore,
                                            contentDescription = null,
                                            tint = ext.profitEmerald,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Environment-Aware Target Selector Chips Strip
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        allTargetKeys.forEach { key ->
                            val isSelected = key == selectedTargetKey
                            val isSaved = savedByKey.containsKey(key)
                            val chipText = if (scopeMode == CalibratorScopeMode.GAME_CONTROLS) {
                                GameUiControlRegistry.displayLabelForAnchorKey(key)
                            } else {
                                key
                            }
                            val chipBg = when {
                                isSelected -> if (scopeMode == CalibratorScopeMode.GAME_CONTROLS) ext.profitEmerald else CALIBRATOR_ACCENT_BLUE
                                isSaved -> ext.profitEmerald.copy(alpha = 0.12f)
                                else -> ext.surfaceInput
                            }
                            val chipBorder = when {
                                isSelected -> if (scopeMode == CalibratorScopeMode.GAME_CONTROLS) ext.profitEmerald else CALIBRATOR_ACCENT_BLUE
                                isSaved -> ext.profitEmerald.copy(alpha = 0.55f)
                                else -> ext.borderSubtle
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = chipBg,
                                border = BorderStroke(1.dp, chipBorder),
                                modifier = Modifier
                                    .clickable {
                                        selectedTargetKey = key
                                        showCustomInput = false
                                    }
                                    .testTag("calibrator_chip_${key.lowercase()}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    if (isSaved) {
                                        Icon(
                                            imageVector = Icons.Filled.CheckCircle,
                                            contentDescription = "Calibrated",
                                            tint = if (isSelected) Color.White else ext.profitEmerald,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                    Text(
                                        text = chipText,
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = when {
                                            isSelected -> Color.White
                                            isSaved -> ext.profitEmerald
                                            else -> ext.textPrimary
                                        },
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }

                        if (scopeMode == CalibratorScopeMode.LOBBY_SPOTS) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (showCustomInput) ext.profitEmerald.copy(alpha = 0.16f) else ext.surfaceInput,
                                border = BorderStroke(
                                    1.dp,
                                    if (showCustomInput) ext.profitEmerald else ext.borderSubtle
                                ),
                                modifier = Modifier
                                    .clickable { showCustomInput = !showCustomInput }
                                    .testTag("calibrator_custom_chip")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Add,
                                        contentDescription = "Add custom spot",
                                        tint = ext.textPrimary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "Custom",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = ext.textPrimary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }

                        if (savedByKey.isNotEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = ext.dangerCrimson.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, ext.dangerCrimson.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .clickable {
                                        draftCoordsByTarget.clear()
                                        onClearAllCalibrations(providerId)
                                    }
                                    .testTag("calibrator_clear_all_button")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.DeleteOutline,
                                        contentDescription = "Clear all saved spots",
                                        tint = ext.dangerCrimson,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "Reset All",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = ext.dangerCrimson,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }

                    // Optional Inline Custom Target Creator
                    AnimatedVisibility(visible = showCustomInput) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = customTargetInput,
                                onValueChange = { customTargetInput = it },
                                placeholder = { Text("e.g. BET_BTN or DANFO_CRASH") },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("calibrator_custom_input")
                            )
                            Button(
                                onClick = {
                                    val clean = HybridLobbyNavigator.normalizeGameId(customTargetInput)
                                    if (clean.isNotBlank() && clean != "AUTO_DISCOVER") {
                                        selectedTargetKey = clean
                                        customTargetInput = ""
                                        showCustomInput = false
                                        pickModeEnabled = true
                                    }
                                },
                                enabled = customTargetInput.trim().length >= 2,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = CALIBRATOR_ACCENT_BLUE,
                                    contentColor = Color.White
                                ),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("calibrator_add_custom_button")
                            ) {
                                Text("Select", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
                            }
                        }
                    }

                    // Live Coordinate Readout Card
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = ext.surfaceInput,
                        border = BorderStroke(
                            1.dp,
                            when {
                                hasUnsavedDraft -> CALIBRATOR_ACCENT_BLUE.copy(alpha = 0.65f)
                                savedEntry != null -> ext.profitEmerald.copy(alpha = 0.5f)
                                else -> ext.borderSubtle
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (scopeMode == CalibratorScopeMode.GAME_CONTROLS) {
                                        "$gameDisplayTitle • $selectedDisplayLabel"
                                    } else {
                                        "Selected: $selectedDisplayLabel"
                                    },
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = ext.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    StatusPill(
                                        text = when {
                                            hasUnsavedDraft -> "READY TO SAVE"
                                            savedEntry != null -> "SAVED ✓"
                                            else -> "NOT SET"
                                        },
                                        tone = when {
                                            hasUnsavedDraft -> PillTone.AMBER
                                            savedEntry != null -> PillTone.EMERALD
                                            else -> PillTone.NEUTRAL
                                        }
                                    )
                                    if (savedEntry != null) {
                                        IconButton(
                                            onClick = {
                                                draftCoordsByTarget.remove(selectedTargetKey)
                                                onDeleteCalibration(providerId, savedEntry.gameId)
                                            },
                                            modifier = Modifier
                                                .size(28.dp)
                                                .testTag("calibrator_delete_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.DeleteOutline,
                                                contentDescription = "Clear saved spot $selectedDisplayLabel",
                                                tint = ext.dangerCrimson,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            if (activeCoords != null) {
                                val screenText = activeScreenPx?.let { "(${it.first}, ${it.second})" } ?: "—"
                                Text(
                                    text = "Screen: $screenText • Norm: (${activeCoords.first}, ${activeCoords.second})",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                    color = ext.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("calibrator_coords_readout")
                                )
                            } else {
                                val controlAnchor = GameControlAnchor.fromKey(selectedTargetKey)
                                val tip = when {
                                    controlAnchor != null -> controlAnchor.tip
                                    selectedTargetKey == ProviderPlaybookRegistry.ANCHOR_SEARCH_BOX ->
                                        "Tap the \"Search games\" box on $providerDisplayName"
                                    selectedTargetKey == ProviderPlaybookRegistry.ANCHOR_SEARCH_FIRST_RESULT ->
                                        "Switch to Browse, search a game, then Pick & tap the 1st result card"
                                    else ->
                                        "Tap $selectedDisplayLabel on $providerDisplayName (flip Top/Bottom if covered)"
                                }
                                Text(
                                    text = tip,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ext.textSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            val detailText = activeFeedback?.detail
                                ?: matchingHint?.textMatch?.takeIf { it.isNotBlank() }?.let { "Detected: \"$it\"" }
                                ?: savedEntry?.textMatch?.takeIf { it.isNotBlank() }?.let { "Saved: \"$it\"" }
                            if (!detailText.isNullOrBlank()) {
                                Text(
                                    text = detailText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = when {
                                        activeFeedback != null && activeFeedback.passed -> ext.profitEmerald
                                        activeFeedback != null && !activeFeedback.passed -> ext.dangerCrimson
                                        else -> ext.textSecondary
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Optional 1-Tap Live Test Search Bar once SEARCH_BOX & SEARCH_FIRST_RESULT are calibrated
                    if (searchFlowReady) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = ext.profitEmerald.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    rippleTrigger += 1
                                    onTestSearchFlow(providerId, primarySearchTestGameId, currentUrl)
                                }
                                .testTag("calibrator_test_search_button")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Search,
                                    contentDescription = "Test calibrated search flow",
                                    tint = ext.profitEmerald,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Test Search Flow: Type \"$primarySearchTestName\" → Tap 1st Result",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = ext.profitEmerald,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Dual Action Row: Test Tap (Outlined Blue) + Save Spot (Solid Emerald)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val pt = activeCoords ?: return@OutlinedButton
                                rippleTrigger += 1
                                onTestSpatialTap(pt.first, pt.second, selectedTargetKey)
                            },
                            enabled = activeCoords != null,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(
                                1.5.dp,
                                if (activeCoords != null) CALIBRATOR_ACCENT_BLUE else ext.borderSubtle
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = CALIBRATOR_ACCENT_BLUE,
                                disabledContentColor = ext.textSecondary.copy(alpha = 0.5f)
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("calibrator_test_tap_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.TouchApp,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Test Tap",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                softWrap = false
                            )
                        }

                        Button(
                            onClick = {
                                val pt = activeCoords ?: return@Button
                                onSaveSpatialCalibration(
                                    providerId,
                                    selectedTargetKey,
                                    currentUrl,
                                    pt.first,
                                    pt.second,
                                    matchingHint?.cssSelector.orEmpty(),
                                    matchingHint?.textMatch.orEmpty()
                                )
                                draftCoordsByTarget.remove(selectedTargetKey)
                            },
                            enabled = activeCoords != null,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ext.profitEmerald,
                                contentColor = Color.White,
                                disabledContainerColor = ext.surfaceInput,
                                disabledContentColor = ext.textSecondary.copy(alpha = 0.5f)
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("calibrator_save_button")
                        ) {
                            Icon(
                                imageVector = if (!hasUnsavedDraft && savedEntry != null) Icons.Filled.CheckCircle else Icons.Filled.Save,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (!hasUnsavedDraft && savedEntry != null) "Saved ✓" else "Save Spot",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }

        if (showCalibratorGamePicker) {
            val providerGames = remember(providerId, selectedCrashGames) {
                ProviderPlaybookRegistry.gamesForProvider(
                    providerId = providerId,
                    priorityGameIds = selectedCrashGames
                )
            }
            var searchQuery by remember { mutableStateOf("") }
            var providerFilter by remember(providerId) {
                mutableStateOf(
                    when (providerId.trim().uppercase()) {
                        "ILOTBET" -> "ILOTBET"
                        "FOOTBALL_COM" -> "FOOTBALL_COM"
                        else -> "ALL"
                    }
                )
            }
            var categoryFilter by remember { mutableStateOf("ALL") }
            var customGameName by remember { mutableStateOf("") }
            val filteredGames = remember(providerGames, searchQuery, providerFilter, categoryFilter) {
                val q = searchQuery.trim().lowercase()
                providerGames.filter { entry ->
                    val matchesProv = providerFilter == "ALL" || entry.belongsToProvider(providerFilter)
                    val matchesCat = categoryFilter == "ALL" || entry.category.equals(categoryFilter, ignoreCase = true)
                    val matchesSearch = q.isEmpty() ||
                        entry.displayName.lowercase().contains(q) ||
                        entry.category.lowercase().contains(q) ||
                        entry.gameId.lowercase().contains(q)
                    matchesProv && matchesCat && matchesSearch
                }
            }

            AlertDialog(
                onDismissRequest = { showCalibratorGamePicker = false },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SportsEsports,
                            contentDescription = null,
                            tint = ext.profitEmerald,
                            modifier = Modifier.size(20.dp)
                        )
                        Text("Calibrate Game • $providerDisplayName")
                    }
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Choose which $providerDisplayName game you are configuring. Each game keeps its own separate 5-control calibration.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.textSecondary
                        )
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Search $providerDisplayName & crash games...") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("calibrator_game_picker_search")
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf("ALL" to "All", "ILOTBET" to "iLotBet (22)", "FOOTBALL_COM" to "Football.com").forEach { (key, label) ->
                                val active = providerFilter == key
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = if (active) ext.profitEmerald else ext.surfaceInput,
                                    border = BorderStroke(1.dp, if (active) ext.profitEmerald else ext.borderSubtle),
                                    modifier = Modifier
                                        .clickable { providerFilter = key }
                                        .testTag("calibrator_provider_filter_${key.lowercase()}")
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (active) Color.White else ext.textPrimary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val catChips = listOf("ALL" to "All") +
                                ProviderPlaybookRegistry.ALL_CATEGORIES.map { it to it.substringBefore(" ") }
                            catChips.forEach { (key, label) ->
                                val active = categoryFilter == key
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f) else ext.surfaceInput,
                                    border = BorderStroke(1.dp, if (active) MaterialTheme.colorScheme.primary else ext.borderSubtle),
                                    modifier = Modifier
                                        .clickable { categoryFilter = key }
                                        .testTag("calibrator_category_filter_${key.lowercase().replace(Regex("[^a-z0-9]+"), "_")}")
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (active) MaterialTheme.colorScheme.primary else ext.textSecondary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            filteredGames.forEach { entry ->
                                val isCurrent = normalizedGameId == entry.gameId
                                val savedCount = remember(calibratedEntries, entry.gameId) {
                                    GameUiControlRegistry.extractCalibratedControls(
                                        gameId = entry.gameId,
                                        entries = calibratedEntries
                                    ).points.size
                                }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isCurrent) ext.profitEmerald.copy(alpha = 0.14f) else ext.surfaceInput,
                                    border = BorderStroke(
                                        1.dp,
                                        if (isCurrent) ext.profitEmerald else ext.borderSubtle
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            calibratingGameId = entry.gameId
                                            selectedTargetKey = GameUiControlRegistry.anchorKey(
                                                entry.gameId,
                                                GameControlAnchor.AUTO_TAB
                                            )
                                            onSelectGameForTab(entry.gameId)
                                            showCalibratorGamePicker = false
                                        }
                                        .testTag("calibrator_game_option_${entry.gameId.lowercase()}")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = entry.displayName,
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                                color = if (isCurrent) ext.profitEmerald else ext.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${entry.category} • $savedCount/5 saved",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (savedCount > 0) ext.profitEmerald else ext.textSecondary
                                            )
                                        }
                                        if (isCurrent) {
                                            Icon(
                                                imageVector = Icons.Filled.CheckCircle,
                                                contentDescription = "Selected game",
                                                tint = ext.profitEmerald,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        OutlinedTextField(
                            value = customGameName,
                            onValueChange = { customGameName = it },
                            label = { Text("Or enter custom game name") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("calibrator_game_picker_custom_input")
                        )
                    }
                },
                confirmButton = {
                    if (customGameName.isNotBlank()) {
                        Button(
                            onClick = {
                                val norm = ProviderPlaybookRegistry.normalizeGameId(customGameName)
                                calibratingGameId = norm
                                selectedTargetKey = GameUiControlRegistry.anchorKey(
                                    norm,
                                    GameControlAnchor.AUTO_TAB
                                )
                                onSelectGameForTab(norm)
                                showCalibratorGamePicker = false
                            },
                            modifier = Modifier.testTag("calibrator_game_picker_custom_confirm")
                        ) {
                            Text("Select Game")
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showCalibratorGamePicker = false }) {
                        Text("Close")
                    }
                }
            )
        }
    }
}
