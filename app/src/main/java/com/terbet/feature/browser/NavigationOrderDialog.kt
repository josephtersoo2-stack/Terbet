package com.terbet.feature.browser

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.Web
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.terbet.core.browser.vision.LobbyNavStrategy
import com.terbet.core.browser.vision.ProviderPlaybookRegistry
import com.terbet.core.database.DomLobbyFingerprintEntity
import com.terbet.core.database.SportsbookSiteEntity
import com.terbet.core.designsystem.PillTone
import com.terbet.core.designsystem.StatusPill
import com.terbet.core.designsystem.TerBetThemeTokens

/**
 * Per-provider Navigation Mode Priority & Fallback configurator.
 * Lets users pick which strategy runs 1st (Primary) and the exact fallback order (2nd, 3rd, 4th)
 * — or disable modes like AI Vision — independently for each sportsbook provider.
 */
@Composable
fun NavigationOrderDialog(
    sportsbooks: List<SportsbookSiteEntity>,
    initialProviderId: String,
    navOrderOverrides: Map<String, List<LobbyNavStrategy>>,
    calibrations: List<DomLobbyFingerprintEntity>,
    onSaveProviderOrder: (providerId: String, orderedStrategies: List<LobbyNavStrategy>) -> Unit,
    onResetProviderOrder: (providerId: String) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = TerBetThemeTokens.colors
    val providerOptions = remember(sportsbooks) {
        val base = sportsbooks.map { it.providerId.uppercase() to it.displayName }
        val defaults = listOf(
            "FOOTBALL_COM" to "Football.com",
            "SPORTYBET" to "SportyBet",
            "BET9JA" to "Bet9ja"
        )
        (base + defaults).distinctBy { it.first }
    }
    var selectedProviderId by remember(initialProviderId) {
        val normalized = initialProviderId.trim().uppercase()
        mutableStateOf(
            providerOptions.firstOrNull { it.first == normalized }?.first
                ?: providerOptions.firstOrNull()?.first
                ?: "FOOTBALL_COM"
        )
    }

    val selectedProviderName = providerOptions.firstOrNull { it.first == selectedProviderId }?.second
        ?: selectedProviderId
    val hasCustomOverride = navOrderOverrides.containsKey(selectedProviderId)
    val activeStrategies = remember(selectedProviderId, navOrderOverrides) {
        ProviderPlaybookRegistry.resolvePlaybook(
            providerId = selectedProviderId,
            currentUrl = null,
            customOrderOverrides = navOrderOverrides
        ).orderedStrategies
    }
    val disabledStrategies = remember(activeStrategies) {
        LobbyNavStrategy.entries.filterNot { it in activeStrategies }
    }

    val providerCalKeys = remember(calibrations, selectedProviderId) {
        calibrations
            .filter { it.providerId.equals(selectedProviderId, ignoreCase = true) }
            .map { ProviderPlaybookRegistry.normalizeGameId(it.gameId) }
            .toSet()
    }
    val hasSearchBox = ProviderPlaybookRegistry.ANCHOR_SEARCH_BOX in providerCalKeys ||
        ProviderPlaybookRegistry.ANCHOR_LEGACY_SEARCH_GAMES in providerCalKeys
    val hasFirstResult = ProviderPlaybookRegistry.ANCHOR_SEARCH_FIRST_RESULT in providerCalKeys
    val searchReady = hasSearchBox && hasFirstResult

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Route,
                    contentDescription = null,
                    tint = ext.profitEmerald,
                    modifier = Modifier.size(22.dp)
                )
                Column {
                    Text(
                        text = "Navigation Priority",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Primary mode & fallbacks per sportsbook",
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.textSecondary
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Provider selector tabs
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    providerOptions.forEach { (provId, provLabel) ->
                        val isSelected = provId == selectedProviderId
                        val isCustomized = navOrderOverrides.containsKey(provId)
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (isSelected) ext.profitEmerald else ext.surfaceInput,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) ext.profitEmerald else ext.borderSubtle
                            ),
                            modifier = Modifier
                                .clickable { selectedProviderId = provId }
                                .testTag("nav_order_provider_$provId")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = provLabel + if (isCustomized) " *" else "",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (isSelected) Color.White else ext.textPrimary,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                // Live readiness summary for selected provider
                val searchEnabled = LobbyNavStrategy.CALIBRATED_SEARCH_FIRST_RESULT in activeStrategies
                if (searchEnabled) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (searchReady) ext.profitPillBg else ext.warningAmber.copy(alpha = 0.14f),
                        border = BorderStroke(
                            1.dp,
                            if (searchReady) ext.profitEmerald.copy(alpha = 0.45f) else ext.warningAmber.copy(alpha = 0.55f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (searchReady) Icons.Filled.CheckCircle else Icons.Filled.WarningAmber,
                                contentDescription = null,
                                tint = if (searchReady) ext.profitEmerald else ext.warningAmber,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (searchReady) {
                                    "$selectedProviderName Search Box & First Result are calibrated and ready."
                                } else {
                                    "Calibrate Search Box & First Result on $selectedProviderName so Search mode activates."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (searchReady) ext.profitEmerald else ext.warningAmber
                            )
                        }
                    }
                }

                // Active ordered chain
                Text(
                    text = "ACTIVE ORDER (RUNS TOP TO BOTTOM)",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = ext.textSecondary
                )

                activeStrategies.forEachIndexed { index, strategy ->
                    val isPrimary = index == 0
                    val rankLabel = when (index) {
                        0 -> "1ST • PRIMARY"
                        1 -> "2ND • FALLBACK 1"
                        2 -> "3RD • FALLBACK 2"
                        else -> "${index + 1}TH • FALLBACK $index"
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isPrimary) ext.profitPillBg else ext.surfaceInput,
                        border = BorderStroke(
                            if (isPrimary) 1.5.dp else 1.dp,
                            if (isPrimary) ext.profitEmerald else ext.borderSubtle
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("nav_order_active_${strategy.name}")
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = strategyIcon(strategy),
                                        contentDescription = null,
                                        tint = if (isPrimary) ext.profitEmerald else ext.textPrimary,
                                        modifier = Modifier.size(17.dp)
                                    )
                                    StatusPill(
                                        text = rankLabel,
                                        tone = if (isPrimary) PillTone.EMERALD else PillTone.NEUTRAL
                                    )
                                    StatusPill(
                                        text = strategy.costTag,
                                        tone = if (strategy == LobbyNavStrategy.GEMINI_VISION) PillTone.AMBER else PillTone.EMERALD
                                    )
                                }
                                Switch(
                                    checked = true,
                                    enabled = activeStrategies.size > 1,
                                    onCheckedChange = { checked ->
                                        if (!checked && activeStrategies.size > 1) {
                                            val updated = activeStrategies.filterNot { it == strategy }
                                            onSaveProviderOrder(selectedProviderId, updated)
                                        }
                                    },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = ext.profitEmerald
                                    ),
                                    modifier = Modifier.testTag("nav_order_toggle_${strategy.name}")
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = strategy.title,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                        color = ext.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = strategy.description,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ext.textSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    IconButton(
                                        onClick = {
                                            if (index > 0) {
                                                val mutable = activeStrategies.toMutableList()
                                                val item = mutable.removeAt(index)
                                                mutable.add(index - 1, item)
                                                onSaveProviderOrder(selectedProviderId, mutable)
                                            }
                                        },
                                        enabled = index > 0,
                                        modifier = Modifier
                                            .size(36.dp)
                                            .testTag("nav_order_up_${strategy.name}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.ArrowUpward,
                                            contentDescription = "Move ${strategy.shortLabel} up",
                                            tint = if (index > 0) ext.textPrimary else ext.textSecondary.copy(alpha = 0.35f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            if (index < activeStrategies.lastIndex) {
                                                val mutable = activeStrategies.toMutableList()
                                                val item = mutable.removeAt(index)
                                                mutable.add(index + 1, item)
                                                onSaveProviderOrder(selectedProviderId, mutable)
                                            }
                                        },
                                        enabled = index < activeStrategies.lastIndex,
                                        modifier = Modifier
                                            .size(36.dp)
                                            .testTag("nav_order_down_${strategy.name}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.ArrowDownward,
                                            contentDescription = "Move ${strategy.shortLabel} down",
                                            tint = if (index < activeStrategies.lastIndex) ext.textPrimary else ext.textSecondary.copy(alpha = 0.35f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Disabled modes (can be toggled back on anytime)
                if (disabledStrategies.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "DISABLED FOR $selectedProviderName",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = ext.textSecondary
                    )
                    disabledStrategies.forEach { strategy ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = ext.surfaceInput.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, ext.borderSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("nav_order_disabled_${strategy.name}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = strategyIcon(strategy),
                                        contentDescription = null,
                                        tint = ext.textSecondary,
                                        modifier = Modifier.size(17.dp)
                                    )
                                    Column {
                                        Text(
                                            text = strategy.title,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = ext.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "Turn on to add as fallback",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ext.textSecondary.copy(alpha = 0.8f)
                                        )
                                    }
                                }
                                Switch(
                                    checked = false,
                                    onCheckedChange = { checked ->
                                        if (checked) {
                                            onSaveProviderOrder(selectedProviderId, activeStrategies + strategy)
                                        }
                                    },
                                    modifier = Modifier.testTag("nav_order_enable_${strategy.name}")
                                )
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            if (hasCustomOverride) {
                TextButton(
                    onClick = { onResetProviderOrder(selectedProviderId) },
                    modifier = Modifier.testTag("nav_order_reset_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.RestartAlt,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Reset Default")
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ext.profitEmerald,
                    contentColor = Color.White
                ),
                modifier = Modifier.testTag("nav_order_done_button")
            ) {
                Text("Done")
            }
        }
    )
}

private fun strategyIcon(strategy: LobbyNavStrategy): ImageVector = when (strategy) {
    LobbyNavStrategy.CALIBRATED_SEARCH_FIRST_RESULT -> Icons.Filled.Search
    LobbyNavStrategy.CALIBRATED_DIRECT_SPOT -> Icons.Filled.TouchApp
    LobbyNavStrategy.DOM_NAVIGATOR -> Icons.Filled.Web
    LobbyNavStrategy.GEMINI_VISION -> Icons.Filled.AutoAwesome
}
