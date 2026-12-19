package com.terbet.feature.browser

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SportsEsports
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
import com.terbet.core.browser.vision.CrashGameEntry
import com.terbet.core.browser.vision.ProviderPlaybookRegistry
import com.terbet.core.designsystem.PillTone
import com.terbet.core.designsystem.StatusPill
import com.terbet.core.designsystem.TerBetThemeTokens

/**
 * Searchable, provider-filtered, categorized multi-select roster of all Football.com (66)
 * and iLotBet (22) Crash Games, plus custom titles.
 */
@Composable
fun CrashGameRosterDialog(
    selectedGameIds: List<String>,
    onToggleGame: (String) -> Unit,
    onSetSelectedGames: (List<String>) -> Unit,
    initialProviderFilter: String = "ALL",
    onLaunchGame: ((String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val ext = TerBetThemeTokens.colors
    var searchQuery by remember { mutableStateOf("") }
    var selectedProvider by remember(initialProviderFilter) {
        mutableStateOf(
            when (initialProviderFilter.trim().uppercase()) {
                "FOOTBALL_COM" -> "FOOTBALL_COM"
                "ILOTBET" -> "ILOTBET"
                else -> "ALL"
            }
        )
    }
    var selectedFilter by remember { mutableStateOf("All") }
    var customGameInput by remember { mutableStateOf("") }
    var showCustomRow by remember { mutableStateOf(false) }

    val selectedSet = remember(selectedGameIds) {
        selectedGameIds.map { ProviderPlaybookRegistry.normalizeGameId(it) }.toSet()
    }

    val fullRoster = remember(selectedGameIds) {
        val knownIds = ProviderPlaybookRegistry.ALL_KNOWN_CRASH_GAMES.map { it.gameId }.toSet()
        val customEntries = selectedGameIds
            .map { ProviderPlaybookRegistry.normalizeGameId(it) }
            .filterNot { it in knownIds }
            .distinct()
            .map { id ->
                CrashGameEntry(
                    gameId = id,
                    displayName = ProviderPlaybookRegistry.resolveDisplayName(id),
                    exactSearchQuery = ProviderPlaybookRegistry.resolveExactSearchQuery(id),
                    group = "Custom",
                    category = "Custom",
                    providers = setOf("FOOTBALL_COM", "ILOTBET")
                )
            }
        customEntries + ProviderPlaybookRegistry.ALL_KNOWN_CRASH_GAMES
    }

    val providerScopedRoster = remember(fullRoster, selectedProvider) {
        when (selectedProvider) {
            "FOOTBALL_COM" -> fullRoster.filter { it.belongsToProvider("FOOTBALL_COM") }
            "ILOTBET" -> fullRoster.filter { it.belongsToProvider("ILOTBET") }
            else -> fullRoster
        }
    }

    val filteredGames = remember(providerScopedRoster, searchQuery, selectedFilter, selectedSet) {
        val q = searchQuery.trim().lowercase()
        providerScopedRoster.filter { entry ->
            val matchesGroup = when (selectedFilter) {
                "All" -> true
                "Selected" -> entry.gameId in selectedSet
                else -> entry.category.equals(selectedFilter, ignoreCase = true) ||
                    entry.group.equals(selectedFilter, ignoreCase = true)
            }
            val matchesQuery = q.isEmpty() ||
                entry.displayName.lowercase().contains(q) ||
                entry.exactSearchQuery.lowercase().contains(q) ||
                entry.category.lowercase().contains(q) ||
                entry.gameId.lowercase().contains(q)
            matchesGroup && matchesQuery
        }.sortedWith(
            compareBy<CrashGameEntry> {
                val idx = ProviderPlaybookRegistry.ALL_CATEGORIES.indexOf(it.category)
                if (idx >= 0) idx else 99
            }.thenBy { it.displayName }
        )
    }

    val providerOptions = listOf(
        "ALL" to "All (${fullRoster.size})",
        "FOOTBALL_COM" to "Football.com (${ProviderPlaybookRegistry.FOOTBALL_COM_CRASH_GAMES.size})",
        "ILOTBET" to "iLotBet (${ProviderPlaybookRegistry.ILOTBET_CRASH_GAMES.size})"
    )

    val filterOptions = listOf(
        "All" to "All (${providerScopedRoster.size})",
        "Selected" to "Selected (${providerScopedRoster.count { it.gameId in selectedSet }})",
        ProviderPlaybookRegistry.CATEGORY_AVIATION_SPACE to "Aviation",
        ProviderPlaybookRegistry.CATEGORY_CHICKEN_ANIMAL to "Animal",
        ProviderPlaybookRegistry.CATEGORY_ACTION_ROBBERY to "Action",
        ProviderPlaybookRegistry.CATEGORY_SPORTS_SPECIALTY to "Sports"
    )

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
                        imageVector = Icons.Filled.SportsEsports,
                        contentDescription = null,
                        tint = ext.profitEmerald,
                        modifier = Modifier.size(22.dp)
                    )
                    Column {
                        Text(
                            text = "Crash Games Roster",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = ext.textPrimary
                        )
                        Text(
                            text = "Football.com & iLotBet • Categorized (${selectedSet.size} active)",
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.textSecondary
                        )
                    }
                }
                StatusPill(
                    text = "${selectedSet.size}/${fullRoster.size}",
                    tone = PillTone.EMERALD
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search ${fullRoster.size} crash games...") },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = "Search crash games",
                            tint = ext.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Clear search",
                                    tint = ext.textSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("roster_search_input")
                )

                // Provider Filter Strip (All / Football.com / iLotBet)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    providerOptions.forEach { (key, label) ->
                        val active = selectedProvider == key
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f) else ext.surfaceInput,
                            border = BorderStroke(
                                1.dp,
                                if (active) MaterialTheme.colorScheme.primary else ext.borderSubtle
                            ),
                            modifier = Modifier
                                .clickable { selectedProvider = key }
                                .testTag("roster_provider_${key.lowercase()}")
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = if (active) MaterialTheme.colorScheme.primary else ext.textSecondary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                            )
                        }
                    }
                }

                // Category & Selected Filter Strip
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    filterOptions.forEach { (key, label) ->
                        val active = selectedFilter == key
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (active) ext.profitEmerald else ext.surfaceInput,
                            border = BorderStroke(
                                1.dp,
                                if (active) ext.profitEmerald else ext.borderSubtle
                            ),
                            modifier = Modifier
                                .clickable { selectedFilter = key }
                                .testTag("roster_filter_${key.lowercase().replace(Regex("[^a-z0-9]+"), "_")}")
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

                // Quick Preset Actions Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = { onSetSelectedGames(ProviderPlaybookRegistry.DEFAULT_SELECTED_CRASH_GAMES) },
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, ext.borderSubtle),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp).testTag("roster_preset_top3")
                    ) {
                        Text("Top 3", style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = { onSetSelectedGames(listOf("BEST_AVIATOR", "AVIATOR", "AERO", "CRASH_X")) },
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, ext.borderSubtle),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp).testTag("roster_preset_ilotbet_top")
                    ) {
                        Text("iLotBet Top", style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = { onSetSelectedGames(listOf("AVIATOR")) },
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, ext.borderSubtle),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp).testTag("roster_preset_aviator_only")
                    ) {
                        Text("Aviator Only", style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = { showCustomRow = !showCustomRow },
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, ext.borderSubtle),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp).testTag("roster_add_custom_toggle")
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(3.dp))
                        Text("Custom Game", style = MaterialTheme.typography.labelSmall)
                    }
                }

                if (showCustomRow) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = customGameInput,
                            onValueChange = { customGameInput = it },
                            placeholder = { Text("Exact game title...") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("roster_custom_input")
                        )
                        Button(
                            onClick = {
                                val clean = customGameInput.trim()
                                if (clean.length >= 2) {
                                    val newId = ProviderPlaybookRegistry.normalizeGameId(clean)
                                    if (newId !in selectedSet) {
                                        onToggleGame(clean)
                                    }
                                    customGameInput = ""
                                    showCustomRow = false
                                }
                            },
                            enabled = customGameInput.trim().length >= 2,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ext.profitEmerald,
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.height(48.dp).testTag("roster_custom_add_button")
                        ) {
                            Text("Add")
                        }
                    }
                }

                // Scrollable Crash Games List
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 330.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filteredGames, key = { it.gameId }) { game ->
                        val isSelected = game.gameId in selectedSet
                        val rankIndex = selectedGameIds
                            .map { ProviderPlaybookRegistry.normalizeGameId(it) }
                            .indexOf(game.gameId)
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSelected) ext.profitEmerald.copy(alpha = 0.12f) else ext.surfaceInput,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) ext.profitEmerald.copy(alpha = 0.65f) else ext.borderSubtle
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleGame(game.gameId) }
                                .testTag("roster_game_${game.gameId.lowercase()}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (isSelected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                                    contentDescription = if (isSelected) "Selected for bot" else "Not selected",
                                    tint = if (isSelected) ext.profitEmerald else ext.textSecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = game.displayName,
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = if (isSelected) ext.profitEmerald else ext.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (rankIndex >= 0) {
                                            Text(
                                                text = "#${rankIndex + 1}",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontWeight = FontWeight.Bold,
                                                    fontFeatureSettings = "tnum"
                                                ),
                                                color = ext.profitEmerald
                                            )
                                        }
                                    }
                                    val providerBadge = buildList {
                                        if ("FOOTBALL_COM" in game.providers) add("Football.com")
                                        if ("ILOTBET" in game.providers) add("iLotBet")
                                    }.joinToString(" • ").ifBlank { game.group }
                                    Text(
                                        text = "${game.category} • $providerBadge",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ext.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                if (onLaunchGame != null) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = ext.profitEmerald.copy(alpha = 0.16f),
                                        border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.55f)),
                                        modifier = Modifier
                                            .clickable {
                                                onDismiss()
                                                onLaunchGame(game.gameId)
                                            }
                                            .testTag("roster_launch_${game.gameId.lowercase()}")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.PlayArrow,
                                                contentDescription = "Launch ${game.displayName}",
                                                tint = ext.profitEmerald,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Text(
                                                text = "Play",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                color = ext.profitEmerald
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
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
                modifier = Modifier.testTag("roster_done_button")
            ) {
                Text("Done")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}
