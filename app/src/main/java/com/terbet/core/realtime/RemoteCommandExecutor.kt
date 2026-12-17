package com.terbet.core.realtime

import android.content.Context
import android.util.Log
import com.terbet.core.background.BotEngineService
import com.terbet.core.background.NotificationFactory
import com.terbet.core.browser.TabManager
import com.terbet.core.database.TerBetDatabase
import com.terbet.core.network.CloudRepository
import com.terbet.core.security.TokenVault
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.json.JSONObject

data class RemoteCommandNotice(
    val command: String,
    val message: String,
    val timestampMs: Long = System.currentTimeMillis()
)

interface RemoteCommandHooks {
    suspend fun pauseAllTabs(reason: String)
    suspend fun pauseSingleTab(tabId: String, reason: String)
    suspend fun resetTabStep(tabId: String, reason: String)
    suspend fun emergencyStopAll(reason: String)
    suspend fun pushOtaSelectorsToAllTabs(): Int
    fun disconnectRealtime()
}

/**
 * Executes 2-way remote commands pushed over Ably (`device:<uuid>:commands`)
 * from the TerBet React Admin Dashboard (`admin.tersoo.name.ng`).
 */
class RemoteCommandExecutor(
    private val appContext: Context,
    private val database: TerBetDatabase,
    private val tabManager: TabManager,
    private val cloudRepository: CloudRepository,
    private val tokenVault: TokenVault
) {
    @Volatile
    private var hooks: RemoteCommandHooks? = null

    private val _notices = MutableSharedFlow<RemoteCommandNotice>(extraBufferCapacity = 16)
    val notices: SharedFlow<RemoteCommandNotice> = _notices.asSharedFlow()

    fun attachHooks(hooks: RemoteCommandHooks) {
        this.hooks = hooks
    }

    suspend fun handleIncomingCommand(commandName: String?, payloadJson: String) {
        val parsed = runCatching { JSONObject(payloadJson) }.getOrNull()
        val resolvedCommand = (parsed?.optString("command")?.takeIf { it.isNotBlank() }
            ?: commandName
            ?: "").uppercase()
        val reason = parsed?.optString("reason")?.takeIf { it.isNotBlank() }
            ?: "Issued remotely by Admin"

        Log.i(TAG, "Received remote command=$resolvedCommand")

        when (resolvedCommand) {
            "REMOTE_PAUSE", "FORCE_FLEET_PAUSE" -> {
                val now = System.currentTimeMillis()
                database.workspaceDao().pauseAllBots(now)
                hooks?.pauseAllTabs("Fleet paused remotely by Admin")
                BotEngineService.sendPauseAll(appContext)
                _notices.tryEmit(
                    RemoteCommandNotice(
                        command = resolvedCommand,
                        message = "Paused fleet remotely by Admin ($reason)"
                    )
                )
            }

            "PAUSE_SINGLE_TAB" -> {
                val targetTabId = parsed?.optString("tab_id")?.takeIf { it.isNotBlank() }
                    ?: return
                val now = System.currentTimeMillis()
                database.workspaceDao().disarmTabBot(targetTabId, now)
                hooks?.pauseSingleTab(targetTabId, "Paused remotely by Admin ($reason)")
                _notices.tryEmit(
                    RemoteCommandNotice(
                        command = resolvedCommand,
                        message = "Paused tab $targetTabId remotely ($reason)"
                    )
                )
            }

            "RESET_TAB_STEP" -> {
                val targetTabId = parsed?.optString("tab_id")?.takeIf { it.isNotBlank() }
                    ?: return
                hooks?.resetTabStep(targetTabId, "Reset to Step 1 remotely by Admin ($reason)")
                _notices.tryEmit(
                    RemoteCommandNotice(
                        command = resolvedCommand,
                        message = "Reset tab $targetTabId to Step 1 remotely ($reason)"
                    )
                )
            }

            "REMOTE_EMERGENCY_STOP" -> {
                val now = System.currentTimeMillis()
                // 1. Immediately dispatch Panel 1 & Panel 2 CASH_OUT across every open GeckoView tab
                val cashouts = runCatching { tabManager.broadcastEmergencyCashout() }.getOrDefault(0)
                // 2. Disarm all bots & cancel unresolved pending bets in Room
                database.workspaceDao().pauseAllBots(now)
                database.workspaceDao().cancelAllPendingBets(now)
                hooks?.emergencyStopAll("REMOTE EMERGENCY STOP • Dispatched $cashouts cashout(s)")
                BotEngineService.sendEmergencyStop(appContext)
                // 3. Fire high-priority local notification
                NotificationFactory.postEmergencyStoppedConfirmation(appContext)
                NotificationFactory.postActionRequiredNotification(
                    context = appContext,
                    title = "TerBet • Remote Emergency Stop",
                    body = "Admin halted all sessions and dispatched $cashouts cashout command(s)."
                )
                _notices.tryEmit(
                    RemoteCommandNotice(
                        command = resolvedCommand,
                        message = "Remote Emergency Stop executed ($cashouts cashout signals)"
                    )
                )
            }

            "PUSH_OTA_SELECTOR" -> {
                val updatedVersion = runCatching { cloudRepository.fetchAndVerifyOtaSelectorsForce() }.getOrNull()
                val pushedTabs = hooks?.pushOtaSelectorsToAllTabs() ?: 0
                val summary = if (updatedVersion != null) {
                    "OTA Selectors $updatedVersion applied to $pushedTabs open tab(s)"
                } else {
                    "OTA Selectors refreshed across $pushedTabs open tab(s)"
                }
                _notices.tryEmit(RemoteCommandNotice(command = resolvedCommand, message = summary))
            }

            "FORCE_LOGOUT" -> {
                val now = System.currentTimeMillis()
                database.workspaceDao().pauseAllBots(now)
                database.workspaceDao().cancelAllPendingBets(now)
                hooks?.pauseAllTabs("Signed out remotely by Admin")
                BotEngineService.sendPauseAll(appContext)
                hooks?.disconnectRealtime()
                tokenVault.clearSession()
                NotificationFactory.postActionRequiredNotification(
                    context = appContext,
                    title = "TerBet • Signed Out Remotely",
                    body = "Your device session was ended by an administrator. Please sign in again."
                )
                _notices.tryEmit(
                    RemoteCommandNotice(
                        command = resolvedCommand,
                        message = "Signed out remotely by Admin"
                    )
                )
            }

            else -> {
                Log.w(TAG, "Ignoring unknown remote command: $resolvedCommand")
            }
        }
    }

    companion object {
        private const val TAG = "TerBetRemoteCmd"
    }
}
