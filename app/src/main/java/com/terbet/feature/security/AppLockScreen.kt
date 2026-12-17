package com.terbet.feature.security

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.terbet.core.designsystem.PillTone
import com.terbet.core.designsystem.StatusPill
import com.terbet.core.designsystem.TerBetBrandLogo
import com.terbet.core.designsystem.TerBetThemeTokens
import com.terbet.core.security.PinVerifyResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun AppLockScreen(
    activeBotCount: Int,
    pinLength: Int,
    biometricEnabled: Boolean,
    onVerifyPin: suspend (String) -> PinVerifyResult,
    onGetRemainingLockoutMs: suspend () -> Long,
    onTriggerBiometric: () -> Unit
) {
    val ext = TerBetThemeTokens.colors
    val scope = rememberCoroutineScope()

    var enteredDigits by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var lockoutRemainingMs by remember { mutableLongStateOf(0L) }
    var autoTriggeredBiometric by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        lockoutRemainingMs = onGetRemainingLockoutMs()
        if (biometricEnabled && lockoutRemainingMs <= 0L && !autoTriggeredBiometric) {
            autoTriggeredBiometric = true
            delay(250)
            onTriggerBiometric()
        }
    }

    LaunchedEffect(lockoutRemainingMs) {
        if (lockoutRemainingMs > 0L) {
            delay(1000)
            lockoutRemainingMs = onGetRemainingLockoutMs()
        }
    }

    fun submitDigit(digit: String) {
        if (lockoutRemainingMs > 0L || enteredDigits.length >= pinLength) return
        errorMessage = null
        val updated = enteredDigits + digit
        enteredDigits = updated
        if (updated.length == pinLength) {
            scope.launch {
                when (val result = onVerifyPin(updated)) {
                    PinVerifyResult.Success -> {
                        enteredDigits = ""
                        errorMessage = null
                    }
                    is PinVerifyResult.Invalid -> {
                        enteredDigits = ""
                        lockoutRemainingMs = result.remainingLockoutMs
                        errorMessage = if (result.remainingLockoutMs > 0L) {
                            "Too many attempts. Locked for ${result.remainingLockoutMs / 1000}s"
                        } else {
                            "Incorrect PIN (${result.failedAttempts}/5 attempts)"
                        }
                    }
                    is PinVerifyResult.LockedOut -> {
                        enteredDigits = ""
                        lockoutRemainingMs = result.remainingLockoutMs
                        errorMessage = "Locked out for ${(result.remainingLockoutMs / 1000) + 1}s"
                    }
                    PinVerifyResult.NotConfigured -> {
                        enteredDigits = ""
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Top live background safety pill
        StatusPill(
            text = if (activeBotCount > 0) {
                "$activeBotCount Bot${if (activeBotCount == 1) "" else "s"} Running Safely in Background"
            } else {
                "TerBet Engine Armed • Vault Encrypted"
            },
            tone = PillTone.EMERALD,
            showDot = true,
            modifier = Modifier.testTag("lock_background_status_pill")
        )

        // Center emblem + title + PIN dots
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(94.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                ext.profitEmerald.copy(alpha = 0.24f),
                                Color.Transparent
                            )
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                TerBetBrandLogo(size = 64.dp)
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = stringResource(id = R.string.lock_title),
                style = MaterialTheme.typography.headlineMedium,
                color = ext.textPrimary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(id = R.string.lock_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = ext.textSecondary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(22.dp))

            // PIN indicator dots
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                repeat(pinLength) { idx ->
                    val filled = idx < enteredDigits.length
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(if (filled) ext.profitEmerald else Color.Transparent)
                            .border(
                                width = 1.5.dp,
                                color = if (filled) ext.profitEmerald else ext.borderSubtle,
                                shape = CircleShape
                            )
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            val statusText = when {
                lockoutRemainingMs > 0L -> "Brute-force cooldown: ${(lockoutRemainingMs / 1000) + 1}s remaining"
                errorMessage != null -> errorMessage!!
                else -> ""
            }
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelLarge,
                color = ext.dangerCrimson,
                modifier = Modifier.height(20.dp)
            )
        }

        // 3x4 Circular PIN Keypad
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val rows = listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9")
            )
            rows.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    row.forEach { digit ->
                        KeypadCircleButton(
                            onClick = { submitDigit(digit) },
                            testTag = "pin_key_$digit"
                        ) {
                            Text(
                                text = digit,
                                style = MaterialTheme.typography.headlineMedium.copy(
                                    fontSize = 24.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                color = ext.textPrimary
                            )
                        }
                    }
                }
            }

            // Bottom keypad row: Fingerprint | 0 | Backspace
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                KeypadCircleButton(
                    borderColor = if (biometricEnabled) ext.profitEmerald.copy(alpha = 0.55f) else ext.borderSubtle,
                    backgroundColor = if (biometricEnabled) ext.profitPillBg else ext.surfaceInput,
                    onClick = { if (biometricEnabled) onTriggerBiometric() },
                    testTag = "pin_key_fingerprint"
                ) {
                    Icon(
                        imageVector = Icons.Filled.Fingerprint,
                        contentDescription = stringResource(id = R.string.cd_fingerprint),
                        tint = if (biometricEnabled) ext.profitEmerald else ext.textSecondary,
                        modifier = Modifier.size(28.dp)
                    )
                }

                KeypadCircleButton(
                    onClick = { submitDigit("0") },
                    testTag = "pin_key_0"
                ) {
                    Text(
                        text = "0",
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = ext.textPrimary
                    )
                }

                KeypadCircleButton(
                    onClick = {
                        if (enteredDigits.isNotEmpty()) {
                            enteredDigits = enteredDigits.dropLast(1)
                        }
                    },
                    testTag = "pin_key_backspace"
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Backspace,
                        contentDescription = stringResource(id = R.string.cd_backspace),
                        tint = ext.textSecondary,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }

        // Biometric CTA + Hardware Keystore Footer
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (biometricEnabled) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(ext.profitPillBg)
                        .border(1.5.dp, ext.profitEmerald.copy(alpha = 0.7f), RoundedCornerShape(50))
                        .clickable { onTriggerBiometric() }
                        .padding(horizontal = 24.dp, vertical = 12.dp)
                        .testTag("unlock_fingerprint_button"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Face,
                        contentDescription = null,
                        tint = ext.profitEmerald,
                        modifier = Modifier.size(19.dp)
                    )
                    Icon(
                        imageVector = Icons.Filled.Fingerprint,
                        contentDescription = null,
                        tint = ext.profitEmerald,
                        modifier = Modifier.size(19.dp)
                    )
                    Text(
                        text = stringResource(id = R.string.lock_unlock_fingerprint),
                        style = MaterialTheme.typography.titleMedium,
                        color = ext.profitEmerald
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = ext.textSecondary,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(id = R.string.lock_footer),
                    style = MaterialTheme.typography.labelMedium,
                    color = ext.textSecondary
                )
            }
        }
    }
}

@Composable
private fun KeypadCircleButton(
    onClick: () -> Unit,
    testTag: String,
    borderColor: Color = TerBetThemeTokens.colors.borderSubtle,
    backgroundColor: Color = TerBetThemeTokens.colors.surfaceInput,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .size(68.dp)
            .clip(CircleShape)
            .background(backgroundColor)
            .border(1.dp, borderColor, CircleShape)
            .clickable(onClick = onClick)
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}
