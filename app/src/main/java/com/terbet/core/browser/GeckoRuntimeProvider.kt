package com.terbet.core.browser

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.WebExtension

/**
 * Thread-safe singleton provider for Mozilla GeckoRuntime and TerBet's built-in WebExtension.
 * Uses `ensureBuiltIn("resource://android/assets/extension/", EXTENSION_ID)` so the bundled
 * cross-origin iframe reader & automation bridge is installed automatically on startup.
 */
class GeckoRuntimeProvider(
    private val appContext: Context,
    private val bridgeManager: GeckoBridgeManager
) {
    @Volatile
    private var runtime: GeckoRuntime? = null

    private val _installedExtension = MutableStateFlow<WebExtension?>(null)
    val installedExtension: StateFlow<WebExtension?> = _installedExtension.asStateFlow()

    private val _runtimeError = MutableStateFlow<String?>(null)
    val runtimeError: StateFlow<String?> = _runtimeError.asStateFlow()

    fun getOrCreateRuntime(): GeckoRuntime {
        runtime?.let { return it }
        return synchronized(this) {
            runtime?.let { return it }
            // Disable Enhanced Tracking Protection & cookie partitioning so cross-origin
            // crash-game iframes and sportsbook WebSocket subdomains authenticate cleanly.
            val contentBlocking = ContentBlocking.Settings.Builder()
                .antiTracking(ContentBlocking.AntiTracking.NONE)
                .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_ALL)
                .build()

            val settings = GeckoRuntimeSettings.Builder()
                .javaScriptEnabled(true)
                // Keep consoleOutput false so third-party website JS errors do not flood Android logcat
                .consoleOutput(false)
                .automaticFontSizeAdjustment(true)
                .contentBlocking(contentBlocking)
                .allowInsecureConnections(GeckoRuntimeSettings.ALLOW_ALL)
                .build()

            val created = GeckoRuntime.create(appContext.applicationContext, settings)
            runtime = created
            installBuiltInWebExtension(created)
            created
        }
    }

    private fun installBuiltInWebExtension(geckoRuntime: GeckoRuntime) {
        geckoRuntime.webExtensionController
            .ensureBuiltIn(EXTENSION_URI, EXTENSION_ID)
            .accept(
                { extension ->
                    if (extension != null) {
                        Log.i(TAG, "TerBet built-in WebExtension ready: ${extension.id}")
                        extension.setMessageDelegate(
                            bridgeManager.createBackgroundDelegate(),
                            GeckoBridgeManager.NATIVE_APP_BACKGROUND
                        )
                        _installedExtension.value = extension
                        _runtimeError.value = null
                    }
                },
                { error ->
                    Log.e(TAG, "Failed to install TerBet built-in WebExtension", error)
                    _runtimeError.value = error?.message ?: "Failed to load WebExtension"
                }
            )
    }

    companion object {
        const val EXTENSION_URI = "resource://android/assets/extension/"
        const val EXTENSION_ID = "terbet-engine@terbet.app"
        private const val TAG = "TerBetGeckoRuntime"
    }
}
