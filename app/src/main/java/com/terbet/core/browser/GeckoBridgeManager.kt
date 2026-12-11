package com.terbet.core.browser

import android.util.Log
import com.terbet.core.model.browser.BrowserBridgeCodec
import com.terbet.core.model.browser.GameCommand
import com.terbet.core.model.browser.GameEvent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Bidirectional Kotlin <-> GeckoView WebExtension native messaging bridge.
 *
 * Each GeckoSession binds its own MessageDelegate tagged with its Room `tabId`,
 * guaranteeing exact per-tab telemetry routing and multi-frame command delivery
 * across Football.com, SportyBet, Bet9ja, and custom sportsbook tabs.
 */
class GeckoBridgeManager {

    private val _incomingEvents = MutableSharedFlow<GameEvent>(
        replay = 0,
        extraBufferCapacity = 128,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val incomingEvents: SharedFlow<GameEvent> = _incomingEvents.asSharedFlow()

    private val _extensionConnected = MutableStateFlow(false)
    val extensionConnected: StateFlow<Boolean> = _extensionConnected.asStateFlow()

    private val _connectedTabs = MutableStateFlow<Set<String>>(emptySet())
    val connectedTabs: StateFlow<Set<String>> = _connectedTabs.asStateFlow()

    private val portsByTab = ConcurrentHashMap<String, CopyOnWriteArrayList<WebExtension.Port>>()
    @Volatile
    private var backgroundPort: WebExtension.Port? = null

    fun createBackgroundDelegate(): WebExtension.MessageDelegate {
        return object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                backgroundPort = port
                _extensionConnected.value = true
                Log.i(TAG, "WebExtension background port connected")
                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        val raw = message.toString()
                        if (raw.contains("EXTENSION_READY")) {
                            _extensionConnected.value = true
                        }
                    }

                    override fun onDisconnect(port: WebExtension.Port) {
                        if (backgroundPort === port) {
                            backgroundPort = null
                            _extensionConnected.value = portsByTab.isNotEmpty()
                        }
                        Log.w(TAG, "WebExtension background port disconnected")
                    }
                })
            }

            override fun onMessage(
                nativeApp: String,
                message: Any,
                sender: WebExtension.MessageSender
            ): GeckoResult<Any>? {
                handleIncomingRawMessage(message, forcedTabId = null)
                return null
            }
        }
    }

    fun createSessionDelegate(tabId: String): WebExtension.MessageDelegate {
        return object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                val list = portsByTab.getOrPut(tabId) { CopyOnWriteArrayList() }
                list.add(port)
                _extensionConnected.value = true
                refreshConnectedTabs()
                Log.d(TAG, "Content script port connected for tab=$tabId (frames=${list.size})")

                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        handleIncomingRawMessage(message, forcedTabId = tabId)
                    }

                    override fun onDisconnect(port: WebExtension.Port) {
                        portsByTab[tabId]?.remove(port)
                        if (portsByTab[tabId]?.isEmpty() == true) {
                            portsByTab.remove(tabId)
                        }
                        refreshConnectedTabs()
                    }
                })
            }

            override fun onMessage(
                nativeApp: String,
                message: Any,
                sender: WebExtension.MessageSender
            ): GeckoResult<Any>? {
                handleIncomingRawMessage(message, forcedTabId = tabId)
                return null
            }
        }
    }

    fun removeTabPorts(tabId: String) {
        val removed = portsByTab.remove(tabId)
        removed?.forEach { port ->
            runCatching { port.disconnect() }
        }
        refreshConnectedTabs()
    }

    fun handleIncomingRawMessage(message: Any, forcedTabId: String?): Boolean {
        val jsonString = when (message) {
            is JSONObject -> message.toString()
            is String -> message
            else -> message.toString()
        }
        return parseAndEmit(jsonString, forcedTabId)
    }

    /**
     * Pure JVM-testable parser that decodes incoming JSON telemetry/events and emits onto [incomingEvents].
     */
    fun parseAndEmit(jsonString: String, forcedTabId: String? = null): Boolean {
        val event = BrowserBridgeCodec.decodeEvent(jsonString, overrideTabId = forcedTabId) ?: return false
        return _incomingEvents.tryEmit(event)
    }

    /**
     * Dispatches a structured [GameCommand] to all connected frames inside [GameCommand.tabId].
     */
    fun sendCommand(command: GameCommand): Boolean {
        val ports = portsByTab[command.tabId]
        if (ports.isNullOrEmpty()) {
            Log.w(TAG, "No active WebExtension port for tab=${command.tabId}, command=${command.command}")
            return false
        }
        val payloadObj = runCatching {
            JSONObject(BrowserBridgeCodec.encodeCommand(command))
        }.getOrNull() ?: return false

        var delivered = 0
        ports.forEach { port ->
            val ok = runCatching {
                port.postMessage(payloadObj)
                true
            }.getOrDefault(false)
            if (ok) delivered++
        }
        return delivered > 0
    }

    /**
     * Immediately sends CASH_OUT commands for both Panel 1 and Panel 2 across every connected tab.
     */
    fun broadcastEmergencyCashout(): Int {
        var count = 0
        portsByTab.keys.forEach { tabId ->
            if (sendCommand(GameCommand(tabId = tabId, command = "CASH_OUT", panel = 1))) count++
            if (sendCommand(GameCommand(tabId = tabId, command = "CASH_OUT", panel = 2))) count++
        }
        return count
    }

    private fun refreshConnectedTabs() {
        _connectedTabs.value = portsByTab.keys.toSet()
    }

    companion object {
        const val NATIVE_APP_BRIDGE = "terbet_bridge"
        const val NATIVE_APP_BACKGROUND = "terbet_background"
        private const val TAG = "TerBetBridge"
    }
}
