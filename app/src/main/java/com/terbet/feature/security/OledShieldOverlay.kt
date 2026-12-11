package com.terbet.feature.security

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.terbet.core.designsystem.OledEmergencyRed
import com.terbet.core.designsystem.OledMutedEmerald
import com.terbet.core.designsystem.OledMutedSlate
import com.terbet.core.designsystem.OledPureBlack
import com.terbet.core.model.MoneyMath
import kotlinx.coroutines.delay
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pure #000000 OLED Blackout Dim Shield overlay.
 * Shifts telemetry every 60s by ±12dp to prevent OLED burn-in,
 * requires a 1.5s press-and-hold to exit, and keeps Emergency Stop always reachable.
 */
@Composable
fun OledShieldOverlay(
    activeBotCount: Int,
    todayProfit: BigDecimal,
    todayTarget: BigDecimal,
    onExitDimMode: () -> Unit,
    onEmergencyStop: () -> Unit
) {
    var clockText by remember { mutableStateOf("") }
    var shiftStep by remember { mutableIntStateOf(0) }
    var holding by remember { mutableStateOf(false) }
    var holdProgress by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        val formatter = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) {
            clockText = formatter.format(Date())
            delay(1000)
            if ((System.currentTimeMillis() / 1000) % 60L == 0L) {
                shiftStep = (shiftStep + 1) % 4
            }
        }
    }

    LaunchedEffect(holding) {
        if (!holding) {
            holdProgress = 0f
            return@LaunchedEffect
        }
        val totalMs = 1500L
        val tickMs = 50L
        var elapsed = 0L
        while (holding && elapsed < totalMs) {
            delay(tickMs)
            elapsed += tickMs
            holdProgress = (elapsed.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
        }
        if (holding && elapsed >= totalMs) {
            onExitDimMode()
        }
    }

    val (offsetX, offsetY) = when (shiftStep) {
        0 -> 0.dp to 0.dp
        1 -> 12.dp to (-10).dp
        2 -> (-12).dp to 10.dp
        else -> 8.dp to 12.dp
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OledPureBlack)
            .safeDrawingPadding()
            .padding(24.dp)
            .testTag("oled_shield_overlay")
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .offset(x = offsetX, y = offsetY),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "OLED BLACKOUT SHIELD • 1% BRIGHTNESS",
                style = MaterialTheme.typography.labelMedium,
                color = OledMutedSlate
            )
            Text(
                text = clockText,
                style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum"),
                color = OledMutedSlate
            )
            Text(
                text = if (activeBotCount > 0) "$activeBotCount Active Bot Session(s)" else "Engine Standby • Screen Awake",
                style = MaterialTheme.typography.titleMedium,
                color = OledMutedEmerald
            )
            Text(
                text = "${MoneyMath.formatNaira(todayProfit)} / ${MoneyMath.formatNaira(todayTarget)}",
                style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                color = OledMutedEmerald
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .border(1.dp, OledMutedSlate.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onPress = {
                                holding = true
                                tryAwaitRelease()
                                holding = false
                            }
                        )
                    }
                    .testTag("oled_hold_to_exit"),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = if (holding) "Keep Holding to Exit..." else "Hold 1.5s to Exit Dim Mode",
                        style = MaterialTheme.typography.labelLarge,
                        color = OledMutedSlate
                    )
                    if (holdProgress > 0f) {
                        Spacer(modifier = Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { holdProgress },
                            modifier = Modifier
                                .fillMaxWidth(0.6f)
                                .height(3.dp),
                            color = OledMutedEmerald,
                            trackColor = OledMutedSlate.copy(alpha = 0.25f)
                        )
                    }
                }
            }

            Button(
                onClick = onEmergencyStop,
                colors = ButtonDefaults.buttonColors(
                    containerColor = OledEmergencyRed,
                    contentColor = Color.White.copy(alpha = 0.85f)
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("oled_emergency_stop_button")
            ) {
                Text(
                    text = "EMERGENCY STOP",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
        }
    }
}
