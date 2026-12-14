package com.terbet.feature.browser

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.terbet.app.CalibrationTestFeedback
import com.terbet.core.browser.vision.HybridLobbyNavigator
import com.terbet.core.database.DomLobbyFingerprintEntity
import com.terbet.core.designsystem.PillTone
import com.terbet.core.designsystem.StatusPill
import com.terbet.core.designsystem.TerBetThemeTokens

private data class CalibratorPreset(
    val key: String,
    val title: String,
    val subtitle: String
)

private val DEFAULT_CALIBRATOR_PRESETS = listOf(
    CalibratorPreset("AVIATOR", "Aviator", "Primary crash game card on lobby"),
    CalibratorPreset("SUPER_HERO", "Super Hero", "Secondary crash game card"),
    CalibratorPreset("SUPER_JET", "Super Jet", "Tertiary crash game card"),
    CalibratorPreset("CRASH_MENU", "Crash Category Menu", "Category dropdown or Crash menu item"),
    CalibratorPreset("SEARCH_INPUT", "Search Games Box", "Lobby search input field")
)

@Composable
fun BrowserCalibratorDialog(
    providerId: String,
    providerDisplayName: String,
    calibratedEntries: List<DomLobbyFingerprintEntity>,
    testFeedback: CalibrationTestFeedback?,
    onStartCalibration: (targetKey: String) -> Unit,
    onTestCalibration: (providerId: String, targetKey: String) -> Unit,
    onDeleteCalibration: (providerId: String, targetKey: String) -> Unit,
    onDismissFeedback: () -> Unit,
    onDismiss: () -> Unit
) {
    val ext = TerBetThemeTokens.colors
    var customTargetName by remember { mutableStateOf("") }

    val entryByKey = remember(calibratedEntries) {
        calibratedEntries.associateBy { HybridLobbyNavigator.normalizeGameId(it.gameId) }
    }
    val presetKeys = remember { DEFAULT_CALIBRATOR_PRESETS.map { it.key }.toSet() }
    val customSavedPresets = remember(calibratedEntries) {
        calibratedEntries
            .filterNot { HybridLobbyNavigator.normalizeGameId(it.gameId) in presetKeys }
            .map { fp ->
                val norm = HybridLobbyNavigator.normalizeGameId(fp.gameId)
                CalibratorPreset(
                    key = norm,
                    title = HybridLobbyNavigator.prettyGameTitle(norm),
                    subtitle = "Custom calibrated shortcut"
                )
            }
    }
    val allTargets = remember(customSavedPresets) {
        DEFAULT_CALIBRATOR_PRESETS + customSavedPresets
    }
    val calibratedCount = calibratedEntries.size

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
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
                        imageVector = Icons.Filled.TrackChanges,
                        contentDescription = null,
                        tint = ext.profitEmerald,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = "Page Calibrator",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1
                        )
                        Text(
                            text = "$providerDisplayName • $0 Instant DOM Taps",
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                StatusPill(
                    text = "$calibratedCount Saved",
                    tone = if (calibratedCount > 0) PillTone.EMERALD else PillTone.NEUTRAL
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Text(
                    text = "Tap Calibrate on any item, then tap it once on the page. Calibrated items show a green check and can be live-tested anytime.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ext.textSecondary
                )

                if (testFeedback != null) {
                    val accent = if (testFeedback.passed) ext.profitEmerald else ext.dangerCrimson
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = accent.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("calibrator_feedback_card")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (testFeedback.passed) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                                contentDescription = if (testFeedback.passed) "Calibration passed" else "Calibration failed",
                                tint = accent,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${HybridLobbyNavigator.prettyGameTitle(testFeedback.targetKey)} • ${if (testFeedback.passed) "Verified" else "Needs Attention"}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = accent
                                )
                                Text(
                                    text = testFeedback.detail,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ext.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = onDismissFeedback,
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Dismiss feedback",
                                    tint = ext.textSecondary,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                }

                allTargets.forEach { preset ->
                    val saved = entryByKey[preset.key]
                    val isCalibrated = saved != null
                    val coords = saved?.let { HybridLobbyNavigator.parseEncodedCoords(it.lobbyUrlPattern) }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isCalibrated) ext.profitEmerald.copy(alpha = 0.08f) else ext.surfaceInput,
                        border = BorderStroke(
                            1.dp,
                            if (isCalibrated) ext.profitEmerald.copy(alpha = 0.55f) else ext.borderSubtle
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("calibrator_row_${preset.key.lowercase()}")
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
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
                                    if (isCalibrated) {
                                        Icon(
                                            imageVector = Icons.Filled.CheckCircle,
                                            contentDescription = "${preset.title} calibrated",
                                            tint = ext.profitEmerald,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    Text(
                                        text = preset.title,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                        color = ext.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                StatusPill(
                                    text = if (isCalibrated) "CALIBRATED" else "NOT SET",
                                    tone = if (isCalibrated) PillTone.EMERALD else PillTone.NEUTRAL
                                )
                            }

                            if (saved != null) {
                                val coordTag = coords?.let { "(${it.first}, ${it.second})" } ?: "DOM selector"
                                val labelSnippet = saved.textMatch.takeIf { it.isNotBlank() }?.let { "\"$it\"" }
                                    ?: saved.cssSelector.take(36)
                                Text(
                                    text = "Saved $coordTag • $labelSnippet",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ext.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Button(
                                        onClick = {
                                            onDismiss()
                                            onTestCalibration(providerId, preset.key)
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = ext.profitEmerald,
                                            contentColor = Color.White
                                        ),
                                        shape = RoundedCornerShape(9.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(36.dp)
                                            .testTag("calibrate_test_${preset.key.lowercase()}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.PlayArrow,
                                            contentDescription = "Test ${preset.title}",
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = "Test Tap",
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                            maxLines = 1
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            onDismiss()
                                            onStartCalibration(preset.key)
                                        },
                                        shape = RoundedCornerShape(9.dp),
                                        border = BorderStroke(1.dp, ext.borderSubtle),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier
                                            .height(36.dp)
                                            .testTag("calibrate_retap_${preset.key.lowercase()}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.TouchApp,
                                            contentDescription = "Re-calibrate ${preset.title}",
                                            tint = ext.textPrimary,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = "Re-tap",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = ext.textPrimary,
                                            maxLines = 1
                                        )
                                    }
                                    IconButton(
                                        onClick = { onDeleteCalibration(providerId, preset.key) },
                                        modifier = Modifier
                                            .size(36.dp)
                                            .testTag("calibrate_delete_${preset.key.lowercase()}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Delete,
                                            contentDescription = "Clear ${preset.title} calibration",
                                            tint = ext.dangerCrimson,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            } else {
                                Text(
                                    text = preset.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ext.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                OutlinedButton(
                                    onClick = {
                                        onDismiss()
                                        onStartCalibration(preset.key)
                                    },
                                    shape = RoundedCornerShape(9.dp),
                                    border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.65f)),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(36.dp)
                                        .testTag("calibrate_pick_${preset.key.lowercase()}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.TouchApp,
                                        contentDescription = null,
                                        tint = ext.profitEmerald,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = "Calibrate (Tap on Page)",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = ext.profitEmerald,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }

                // Custom Element Calibration
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = ext.surfaceInput,
                    border = BorderStroke(1.dp, ext.borderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "ADD CUSTOM ELEMENT",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = ext.textSecondary
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedTextField(
                                value = customTargetName,
                                onValueChange = { customTargetName = it },
                                placeholder = { Text("e.g. JetX, Spaceman", style = MaterialTheme.typography.bodySmall) },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("calibrate_custom_input")
                            )
                            Button(
                                onClick = {
                                    val clean = customTargetName.trim()
                                    if (clean.isNotEmpty()) {
                                        onDismiss()
                                        onStartCalibration(clean)
                                    }
                                },
                                enabled = customTargetName.trim().isNotEmpty(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ext.profitEmerald,
                                    contentColor = Color.White
                                ),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("calibrate_custom_add_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Add,
                                    contentDescription = "Calibrate custom element",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("calibrate_dialog_cancel")
            ) {
                Text("Close")
            }
        }
    )
}
