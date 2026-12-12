package com.terbet.feature.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.terbet.core.designsystem.TerBetThemeTokens
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Immutable
internal data class HomepagePalette(
    val canvasBg: Color,
    val gridLine: Color,
    val plateBg: Color,
    val plateInsetBg: Color,
    val hairline: Color,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val signalEmerald: Color,
    val signalAmber: Color,
    val signalCrimson: Color,
    val isDark: Boolean
)

@Composable
internal fun rememberHomepagePalette(): HomepagePalette {
    val ext = TerBetThemeTokens.colors
    val scheme = MaterialTheme.colorScheme
    return remember(ext.isDark, scheme.background) {
        if (ext.isDark) {
            HomepagePalette(
                canvasBg = scheme.background,
                gridLine = ext.borderSubtle.copy(alpha = 0.28f),
                plateBg = scheme.surface,
                plateInsetBg = ext.surfaceInput,
                hairline = ext.borderSubtle,
                inkPrimary = ext.textPrimary,
                inkSecondary = ext.textSecondary,
                signalEmerald = ext.profitEmerald,
                signalAmber = ext.warningAmber,
                signalCrimson = ext.dangerCrimson,
                isDark = true
            )
        } else {
            // Swiss Archival Paper — warm drafting stock with high-contrast graphite rules
            HomepagePalette(
                canvasBg = Color(0xFFF4F3EE),
                gridLine = Color(0xFFD5D2C8).copy(alpha = 0.55f),
                plateBg = Color(0xFFFFFFFF),
                plateInsetBg = Color(0xFFEDEBE4),
                hairline = Color(0xFFD5D2C8),
                inkPrimary = ext.textPrimary,
                inkSecondary = ext.textSecondary,
                signalEmerald = ext.profitEmerald,
                signalAmber = ext.warningAmber,
                signalCrimson = ext.dangerCrimson,
                isDark = false
            )
        }
    }
}

internal fun Modifier.draftingGridBackdrop(palette: HomepagePalette): Modifier = this.drawBehind {
    drawRect(color = palette.canvasBg)
    val cellPx = 28.dp.toPx()
    var x = 0f
    while (x <= size.width) {
        drawLine(
            color = palette.gridLine,
            start = Offset(x, 0f),
            end = Offset(x, size.height),
            strokeWidth = 1f
        )
        x += cellPx
    }
    var y = 0f
    while (y <= size.height) {
        drawLine(
            color = palette.gridLine,
            start = Offset(0f, y),
            end = Offset(size.width, y),
            strokeWidth = 1f
        )
        y += cellPx
    }
}

@Composable
internal fun ThemeMechanicalSwitch(
    palette: HomepagePalette,
    onToggleTheme: () -> Unit,
    modifier: Modifier = Modifier
) {
    val rotation by animateFloatAsState(
        targetValue = if (palette.isDark) 0f else 180f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "theme_icon_spin"
    )
    val bgColor by animateColorAsState(
        targetValue = palette.plateBg,
        animationSpec = tween(220),
        label = "theme_switch_bg"
    )

    Surface(
        onClick = onToggleTheme,
        shape = RoundedCornerShape(8.dp),
        color = bgColor,
        border = BorderStroke(1.dp, palette.hairline),
        modifier = modifier
            .height(48.dp)
            .testTag("homepage_theme_toggle")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = if (palette.isDark) Icons.Filled.DarkMode else Icons.Filled.LightMode,
                contentDescription = stringResource(id = R.string.cd_toggle_theme),
                tint = if (palette.isDark) palette.signalAmber else palette.signalEmerald,
                modifier = Modifier
                    .size(16.dp)
                    .rotate(rotation)
            )
            Text(
                text = stringResource(
                    id = if (palette.isDark) R.string.homepage_theme_dark_label else R.string.homepage_theme_light_label
                ),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = palette.inkPrimary
            )
        }
    }
}

internal enum class InstrumentMode(val code: String, val caption: String) {
    PULSE("PULSE", "LIVE MULTIPLIER CURVE"),
    MATRIX("MATRIX", "VOLATILITY SPECTRUM"),
    ORBIT("ORBIT", "TARGET LOCK RADAR")
}

@Composable
internal fun KineticInstrumentDeck(
    palette: HomepagePalette,
    isAuthenticated: Boolean,
    liveStatusBadge: String,
    modifier: Modifier = Modifier
) {
    var mode by remember { mutableStateOf(InstrumentMode.PULSE) }
    val infinite = rememberInfiniteTransition(label = "kinetic_instrument")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "instrument_phase"
    )
    val sweep by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "radar_sweep"
    )

    // Derived live synthetic telemetry readout (deterministic wave, 60fps tabular numbers)
    val liveMultiplier = 1.65f + 0.95f * ((sin(phase.toDouble()) + 1.0) / 2.0).toFloat()
    val readoutText = String.format("%.2fx", liveMultiplier)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("homepage_kinetic_instrument"),
        shape = RoundedCornerShape(14.dp),
        color = palette.plateBg,
        border = BorderStroke(1.dp, palette.hairline)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Top Instrument Telemetry Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(palette.signalEmerald)
                    )
                    Column {
                        Text(
                            text = mode.caption,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = palette.inkPrimary
                        )
                        Text(
                            text = liveStatusBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.inkSecondary
                        )
                    }
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = if (mode == InstrumentMode.ORBIT) "LOCK 98%" else readoutText,
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum"
                        ),
                        color = palette.signalEmerald
                    )
                    Text(
                        text = if (isAuthenticated) "DESK TELEMETRY" else "SIMULATION FEED",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkSecondary
                    )
                }
            }

            // Custom Vector Instrument Canvas (No Gradients — Pure Architectural Vector Strokes)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(152.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.plateInsetBg)
                    .border(1.dp, palette.hairline, RoundedCornerShape(10.dp))
            ) {
                Canvas(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                    val w = size.width
                    val h = size.height
                    val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)

                    // Subtle instrument guide rules
                    for (i in 1..3) {
                        val yPos = h * (i / 4f)
                        drawLine(
                            color = palette.hairline.copy(alpha = 0.7f),
                            start = Offset(0f, yPos),
                            end = Offset(w, yPos),
                            strokeWidth = 1f,
                            pathEffect = dashEffect
                        )
                    }

                    when (mode) {
                        InstrumentMode.PULSE -> {
                            // Target cashout threshold horizontal line
                            val thresholdY = h * 0.36f
                            drawLine(
                                color = palette.signalAmber.copy(alpha = 0.8f),
                                start = Offset(0f, thresholdY),
                                end = Offset(w, thresholdY),
                                strokeWidth = 2f,
                                pathEffect = dashEffect
                            )

                            // Secondary harmonic wave (muted)
                            val secondaryPath = Path()
                            val steps = 48
                            for (i in 0..steps) {
                                val t = i.toFloat() / steps
                                val x = t * w
                                val y = h * 0.54f - sin((t * 4.5 * PI) - phase * 0.7).toFloat() * (h * 0.18f)
                                if (i == 0) secondaryPath.moveTo(x, y) else secondaryPath.lineTo(x, y)
                            }
                            drawPath(
                                path = secondaryPath,
                                color = palette.inkSecondary.copy(alpha = 0.35f),
                                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                            )

                            // Primary active probability signal wave
                            val primaryPath = Path()
                            var headX = w * 0.82f
                            var headY = h * 0.5f
                            for (i in 0..steps) {
                                val t = i.toFloat() / steps
                                val x = t * w
                                val wave = sin((t * 3.5 * PI) + phase).toFloat() * 0.65f +
                                    cos((t * 7.0 * PI) - phase * 1.3f).toFloat() * 0.35f
                                val y = (h * 0.52f - wave * (h * 0.34f)).coerceIn(6f, h - 6f)
                                if (i == 0) primaryPath.moveTo(x, y) else primaryPath.lineTo(x, y)
                                if (i == (steps * 0.82f).toInt()) {
                                    headX = x
                                    headY = y
                                }
                            }
                            drawPath(
                                path = primaryPath,
                                color = palette.signalEmerald,
                                style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                            )

                            // Reticle crosshair locked onto live sample point
                            drawLine(
                                color = palette.signalEmerald.copy(alpha = 0.45f),
                                start = Offset(headX, 0f),
                                end = Offset(headX, h),
                                strokeWidth = 1.5f
                            )
                            drawCircle(
                                color = palette.plateBg,
                                radius = 7.dp.toPx(),
                                center = Offset(headX, headY)
                            )
                            drawCircle(
                                color = palette.signalEmerald,
                                radius = 4.5.dp.toPx(),
                                center = Offset(headX, headY)
                            )
                        }

                        InstrumentMode.MATRIX -> {
                            val columns = 10
                            val gap = 8.dp.toPx()
                            val barWidth = (w - gap * (columns - 1)) / columns
                            for (c in 0 until columns) {
                                val norm = ((sin(phase + c * 0.65f) + 1f) / 2f) * 0.72f + 0.16f
                                val barHeight = h * norm
                                val left = c * (barWidth + gap)
                                val top = h - barHeight
                                val barColor = when {
                                    norm > 0.72f -> palette.signalEmerald
                                    norm < 0.34f -> palette.signalAmber
                                    else -> palette.inkPrimary.copy(alpha = 0.78f)
                                }
                                drawRoundRect(
                                    color = barColor,
                                    topLeft = Offset(left, top),
                                    size = Size(barWidth, barHeight),
                                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                                )
                                // Floating peak-hold tick cap
                                val capY = (top - 8.dp.toPx()).coerceAtLeast(2f)
                                drawLine(
                                    color = palette.signalEmerald,
                                    start = Offset(left, capY),
                                    end = Offset(left + barWidth, capY),
                                    strokeWidth = 2.dp.toPx(),
                                    cap = StrokeCap.Round
                                )
                            }
                        }

                        InstrumentMode.ORBIT -> {
                            val cx = w / 2f
                            val cy = h / 2f
                            val maxR = minOf(w, h) * 0.45f

                            // Concentric precision calibration rings
                            listOf(1f, 0.68f, 0.36f).forEach { ratio ->
                                drawCircle(
                                    color = palette.hairline,
                                    radius = maxR * ratio,
                                    center = Offset(cx, cy),
                                    style = Stroke(width = 1.5f)
                                )
                            }

                            // Crosshairs
                            drawLine(palette.hairline, Offset(cx - maxR, cy), Offset(cx + maxR, cy), 1f)
                            drawLine(palette.hairline, Offset(cx, cy - maxR), Offset(cx, cy + maxR), 1f)

                            // Rotating radar sweep vector
                            val rad = sweep * (PI / 180.0)
                            val tipX = cx + (cos(rad) * maxR).toFloat()
                            val tipY = cy + (sin(rad) * maxR).toFloat()
                            drawLine(
                                color = palette.signalEmerald,
                                start = Offset(cx, cy),
                                end = Offset(tipX, tipY),
                                strokeWidth = 2.5.dp.toPx(),
                                cap = StrokeCap.Round
                            )

                            // Orbiting target pips
                            val pips = listOf(
                                Triple(0.68f, 0.6f, palette.signalEmerald),
                                Triple(0.36f, 2.5f, palette.signalAmber),
                                Triple(0.84f, 4.1f, palette.signalEmerald)
                            )
                            pips.forEach { (rRatio, angleOffset, color) ->
                                val px = cx + (cos(phase * 0.35 + angleOffset) * maxR * rRatio).toFloat()
                                val py = cy + (sin(phase * 0.35 + angleOffset) * maxR * rRatio).toFloat()
                                drawCircle(color = color, radius = 4.dp.toPx(), center = Offset(px, py))
                                drawCircle(
                                    color = color.copy(alpha = 0.35f),
                                    radius = 9.dp.toPx(),
                                    center = Offset(px, py),
                                    style = Stroke(width = 1.5f)
                                )
                            }

                            drawCircle(color = palette.inkPrimary, radius = 3.5.dp.toPx(), center = Offset(cx, cy))
                        }
                    }
                }
            }

            // Interactive Instrument Mode Selector
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                InstrumentMode.entries.forEach { candidate ->
                    val selected = candidate == mode
                    Surface(
                        onClick = { mode = candidate },
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) palette.inkPrimary else palette.plateInsetBg,
                        border = BorderStroke(
                            1.dp,
                            if (selected) palette.inkPrimary else palette.hairline
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("homepage_mode_${candidate.code.lowercase()}")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = candidate.code,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = if (selected) palette.plateBg else palette.inkSecondary
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ExchangeTickerTape(
    palette: HomepagePalette,
    segments: List<String>,
    modifier: Modifier = Modifier
) {
    val lineText = remember(segments) {
        segments.filter { it.isNotBlank() }.joinToString(separator = "   ///   ")
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("homepage_ticker_tape"),
        shape = RoundedCornerShape(8.dp),
        color = palette.plateBg,
        border = BorderStroke(1.dp, palette.hairline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(palette.signalEmerald)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "LIVE",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = Color.White
                )
            }
            Text(
                text = lineText,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = palette.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Visible,
                modifier = Modifier
                    .weight(1f)
                    .basicMarquee(iterations = Int.MAX_VALUE, velocity = 40.dp)
            )
        }
    }
}

internal enum class RiskPosture(
    val label: String,
    val walletRiskPct: Int,
    val stopLossMultiple: String,
    val dwellRounds: Int,
    val summary: String
) {
    CONSERVATIVE("DEFENSIVE", 12, "2.5x BASE", 14, "Prioritizes capital preservation with strict 12% wallet cap and early cold-streak pause."),
    BALANCED("BALANCED", 22, "4.0x BASE", 10, "Standard TerBet guardrail envelope balancing steady daily targets with drawdown shields."),
    AGGRESSIVE("PRECISION+", 30, "6.0x BASE", 6, "Upper hard-validator limit (30% ceiling) with rapid tab rotation on hot temperature spikes.")
}

@Composable
internal fun RiskCalibrationSandbox(
    palette: HomepagePalette,
    isAuthenticated: Boolean,
    onActionClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var posture by remember { mutableStateOf(RiskPosture.BALANCED) }
    val fillRatio by animateFloatAsState(
        targetValue = posture.walletRiskPct / 35f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "risk_gauge_fill"
    )

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("homepage_risk_sandbox"),
        shape = RoundedCornerShape(14.dp),
        color = palette.plateBg,
        border = BorderStroke(1.dp, palette.hairline)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "05 // INTERACTIVE RISK CALIBRATION",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = palette.signalAmber
                    )
                    Text(
                        text = "Deterministic Hard-Risk Envelope",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = palette.inkPrimary
                    )
                }
                Text(
                    text = "${posture.walletRiskPct}% CAP",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontFeatureSettings = "tnum"
                    ),
                    color = palette.signalEmerald
                )
            }

            // Segmented animated Canvas gauge
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp)
            ) {
                val segments = 20
                val gap = 4.dp.toPx()
                val segW = (size.width - gap * (segments - 1)) / segments
                val litCount = (segments * fillRatio).toInt().coerceIn(1, segments)
                for (i in 0 until segments) {
                    val left = i * (segW + gap)
                    val color = when {
                        i >= litCount -> palette.plateInsetBg
                        i >= 14 -> palette.signalAmber
                        else -> palette.signalEmerald
                    }
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(left, 0f),
                        size = Size(segW, size.height),
                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                    )
                }
            }

            // Posture selector row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RiskPosture.entries.forEach { option ->
                    val selected = option == posture
                    Surface(
                        onClick = { posture = option },
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) palette.signalEmerald else palette.plateInsetBg,
                        border = BorderStroke(1.dp, if (selected) palette.signalEmerald else palette.hairline),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("homepage_risk_${option.name.lowercase()}")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = option.label,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = if (selected) Color.White else palette.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MetricMiniCell(
                    label = "STOP-LOSS",
                    value = posture.stopLossMultiple,
                    palette = palette,
                    modifier = Modifier.weight(1f)
                )
                MetricMiniCell(
                    label = "MIN DWELL",
                    value = "${posture.dwellRounds} RDS",
                    palette = palette,
                    modifier = Modifier.weight(1f)
                )
                MetricMiniCell(
                    label = "DESYNC GUARD",
                    value = "LOCKED ON",
                    palette = palette,
                    modifier = Modifier.weight(1f)
                )
            }

            Text(
                text = posture.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkSecondary
            )

            Button(
                onClick = onActionClick,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.inkPrimary,
                    contentColor = palette.plateBg
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag(if (isAuthenticated) "homepage_sandbox_open_studio" else "homepage_sandbox_start_trial")
            ) {
                Text(
                    text = stringResource(
                        id = if (isAuthenticated) R.string.homepage_open_studio else R.string.homepage_start_trial
                    ),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun MetricMiniCell(
    label: String,
    value: String,
    palette: HomepagePalette,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(palette.plateInsetBg)
            .border(1.dp, palette.hairline, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = palette.inkSecondary,
            maxLines = 1
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum"
            ),
            color = palette.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
