package com.terbet.core.browser

import com.terbet.core.database.BrowserTabEntity
import com.terbet.core.datastore.AppPreferences

/**
 * Pure helper for deciding whether the optional Auto-Switch to Active Game timer
 * should count down and which tab it targets.
 */
object AutoSwitchPolicy {
    const val COUNTDOWN_SECONDS: Int = 10

    data class TargetResolution(
        val tabId: String,
        val tabTitle: String
    )

    fun resolveTarget(
        prefs: AppPreferences,
        tabs: List<BrowserTabEntity>,
        activeRunningTabIds: Set<String>
    ): TargetResolution? {
        if (!prefs.autoSwitchToActiveGameEnabled || tabs.isEmpty()) return null
        val explicit = prefs.autoSwitchTargetTabId
            .takeIf { it.isNotBlank() }
            ?.let { id -> tabs.firstOrNull { it.tabId == id } }
        val fallbackRunning = tabs.firstOrNull { it.tabId in activeRunningTabIds }
        val fallbackActive = tabs.firstOrNull { it.isActiveTab == 1 }
        val chosen = explicit ?: fallbackRunning ?: fallbackActive ?: return null
        return TargetResolution(
            tabId = chosen.tabId,
            tabTitle = chosen.title.ifBlank { chosen.gameId.ifBlank { "Active Game" } }
        )
    }

    fun isAwayFromTarget(
        isBrowserVisible: Boolean,
        activeTabId: String?,
        targetTabId: String,
        isLocked: Boolean,
        isOledDim: Boolean
    ): Boolean {
        if (isLocked || isOledDim) return false
        return !isBrowserVisible || activeTabId != targetTabId
    }
}
