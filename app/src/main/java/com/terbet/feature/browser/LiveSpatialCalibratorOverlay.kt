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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import com.terbet.core.browser.vision.HybridLobbyNavigator
import com.terbet.core.database.DomLobbyFingerprintEntity
import com.terbet.core.designsystem.PillTone
import com.terbet.core.designsystem.StatusPill
import com.terbet.core.designsystem.TerBetThemeTokens
import kotlin.math.abs
import kotlin.math.roundToInt

private val DEFAULT_SPATIAL_TARGETS = listOf(
    "AVIATOR",
    "SUPER_HERO",
    "SUPER_JET",
    "CRASH_MENU",
    "SEARCH_GAMES"
)

private val CALIBRATOR_ACCENT_BLUE = Color(0xFF1D84FF)
private val CALIBRATOR_CYAN = Color(0xFF38BDF8)

/**
 * Native Compose Live Spatial Anchor Calibrator layered directly over GeckoView.
 *
 * Captures taps natively in screen & normalized (0..1000) coordinates so cross-origin iframes,
 * canvas games, and Football.com SPA cards never drop taps. Supports instant live native Test Tap
 * dispatch directly onto GeckoView, 1-tap Save Spot into Room, and a Browse/Pick toggle for
 * scrolling or expanding dropdown menus without closing the calibrator.
 */
@Composable
fun LiveSpatialCalibratorOverlay(
    providerId: String,
    providerDisplayName: String,
    currentUrl: String,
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
    onDeleteCalibration: (providerId: String, targetKey: String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onClose)

    val ext = TerBetThemeTokens.colors
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var selectedTargetKey by remember { mutableStateOf(DEFAULT_SPATIAL_TARGETS.first()) }
    var pickModeEnabled by remember { mutableStateOf(true) }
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
        calibratedEntries.associateBy { HybridLobbyNavigator.normalizeGameId(it.gameId) }
    }

    val allTargetKeys = remember(savedByKey) {
        val extras = savedByKey.keys.filterNot { it in DEFAULT_SPATIAL_TARGETS }
        DEFAULT_SPATIAL_TARGETS + extras
    }

    val savedEntry = savedByKey[selectedTargetKey]
    val savedCoords = remember(savedEntry) {
        savedEntry?.let { HybridLobbyNavigator.parseEncodedCoords(it.lobbyUrlPattern) }
    }
    val draftCoords = draftCoordsByTarget[selectedTargetKey]
    val activeCoords = draftCoords ?: savedCoords
    val hasUnsavedDraft = draftCoords != null && draftCoords != savedCoords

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
        HybridLobbyNavigator.normalizeGameId(it.targetKey) == selectedTargetKey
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

            // Subtle viewport frame indicating active tap-capture mode
            if (pickModeEnabled) {
                drawRect(
                    color = CALIBRATOR_ACCENT_BLUE.copy(alpha = 0.72f),
                    topLeft = Offset(2.dp.toPx(), 2.dp.toPx()),
                    size = Size(w - 4.dp.toPx(), h - 4.dp.toPx()),
                    style = Stroke(width = 2.5.dp.toPx())
                )
            }

            // Secondary markers for other already-saved anchors
            savedByKey.forEach { (key, entry) ->
                if (key == selectedTargetKey) return@forEach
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

                // Animated expanding ripple on Test Tap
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

                // Soft outer halo
                drawCircle(
                    color = pinColor.copy(alpha = 0.20f),
                    radius = 22.dp.toPx(),
                    center = center
                )
                // Crisp outer target ring
                drawCircle(
                    color = pinColor,
                    radius = 15.dp.toPx(),
                    center = center,
                    style = Stroke(width = 2.5.dp.toPx())
                )
                // Crosshair ticks
                val tickInner = 7.dp.toPx()
                val tickOuter = 23.dp.toPx()
                val tickStroke = 2.dp.toPx()
                drawLine(pinColor, Offset(cx - tickOuter, cy), Offset(cx - tickInner, cy), tickStroke)
                drawLine(pinColor, Offset(cx + tickInner, cy), Offset(cx + tickOuter, cy), tickStroke)
                drawLine(pinColor, Offset(cx, cy - tickOuter), Offset(cx, cy - tickInner), tickStroke)
                drawLine(pinColor, Offset(cx, cy + tickInner), Offset(cx, cy + tickOuter), tickStroke)

                // White outline + solid center pinpoint
                drawCircle(color = Color.White, radius = 5.5.dp.toPx(), center = center)
                drawCircle(color = pinColor, radius = 3.5.dp.toPx(), center = center)
            }
        }

        // 2. Docked Live Spatial Anchor Calibrator Sheet (does NOT block webpage above)
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .pointerInput(Unit) {
                    // Absorb touches on the docked panel so taps on controls never alter webpage coordinates
                    detectTapGestures { }
                }
                .testTag("spatial_calibrator_sheet"),
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.98f),
            border = BorderStroke(1.dp, ext.borderSubtle),
            shadowElevation = 12.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Header Row: Target Badge + Title + Pick/Browse Toggle + Close
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(CALIBRATOR_ACCENT_BLUE.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.GpsFixed,
                            contentDescription = "Live Spatial Anchor Calibrator",
                            tint = CALIBRATOR_ACCENT_BLUE,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Live Spatial Anchor Calibrator",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = ext.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (pickModeEnabled) {
                                "Tap exact element on $providerDisplayName to mark spot"
                            } else {
                                "Browse mode — scroll or open menus, then tap Pick"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(10.dp),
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
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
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
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = if (pickModeEnabled) CALIBRATOR_ACCENT_BLUE else ext.warningAmber,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    IconButton(
                        onClick = onClose,
                        modifier = Modifier
                            .size(36.dp)
                            .testTag("calibrator_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Close Calibrator",
                            tint = ext.textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                // Target Selector Chips Strip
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
                        val chipBg = when {
                            isSelected -> CALIBRATOR_ACCENT_BLUE
                            isSaved -> ext.profitEmerald.copy(alpha = 0.12f)
                            else -> ext.surfaceInput
                        }
                        val chipBorder = when {
                            isSelected -> CALIBRATOR_ACCENT_BLUE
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
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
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
                                    text = key,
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

                    // + Custom Target Chip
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
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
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
                            placeholder = { Text("e.g. SPACE_XY or BET_BTN") },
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

                // Live Coordinate Readout Card (modeled on reference screenshot)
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
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Selected: $selectedTargetKey",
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
                                            onDeleteCalibration(providerId, selectedTargetKey)
                                        },
                                        modifier = Modifier
                                            .size(28.dp)
                                            .testTag("calibrator_delete_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.DeleteOutline,
                                            contentDescription = "Clear saved spot $selectedTargetKey",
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
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFeatureSettings = "tnum"
                                ),
                                color = ext.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("calibrator_coords_readout")
                            )
                        } else {
                            Text(
                                text = "Tap anywhere on the webpage above to mark $selectedTargetKey",
                                style = MaterialTheme.typography.bodySmall,
                                color = ext.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        val detailText = activeFeedback?.detail
                            ?: matchingHint?.textMatch?.takeIf { it.isNotBlank() }?.let { "Detected element: \"$it\"" }
                            ?: savedEntry?.textMatch?.takeIf { it.isNotBlank() }?.let { "Saved element: \"$it\"" }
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
}
