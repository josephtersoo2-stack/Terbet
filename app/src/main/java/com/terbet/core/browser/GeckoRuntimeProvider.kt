package com.terbet.core.browser

import android.content.Context
import android.os.Looper
import android.util.Log
import com.terbet.core.diagnostics.AppCrashReporter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.StorageController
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

    fun clearRuntimeError() {
        _runtimeError.value = null
    }

    /**
     * Clears GeckoView HTTP/disk/image caches while preserving sportsbook login cookies
     * and persistent site sessions so users stay signed in.
     */
    fun clearBrowserCache(onComplete: (Boolean) -> Unit) {
        val activeRuntime = runtime
        if (activeRuntime == null) {
            onComplete(true)
            return
        }
        runCatching {
            activeRuntime.storageController
                .clearData(StorageController.ClearFlags.ALL_CACHES)
                .accept(
                    { onComplete(true) },
                    { err ->
                        Log.w(TAG, "Failed clearing browser cache", err)
                        onComplete(false)
                    }
                )
        }.onFailure { err ->
            Log.w(TAG, "Browser cache clear threw unexpectedly", err)
            onComplete(false)
        }
    }

    /**
     * Safely obtains or initializes the singleton [GeckoRuntime], catching any Java, Kotlin,
     * threading, or native-library loading error (`Throwable`) and recording a copyable report.
     */
    fun getOrCreateRuntimeSafe(): Result<GeckoRuntime> {
        runtime?.let { return Result.success(it) }
        return synchronized(this) {
            runtime?.let { return@synchronized Result.success(it) }
            if (Looper.myLooper() != Looper.getMainLooper()) {
                val threadErr = IllegalStateException(
                    "GeckoRuntime must be created on the main thread (called from ${Thread.currentThread().name})"
                )
                AppCrashReporter.recordThrowable(
                    origin = AppCrashReporter.ORIGIN_GECKO_RUNTIME,
                    throwable = threadErr,
                    summaryPrefix = "Off-thread GeckoRuntime initialization blocked",
                    context = appContext
                )
                _runtimeError.value = threadErr.message
                return@synchronized Result.failure(threadErr)
            }
            try {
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
                _runtimeError.value = null
                installBuiltInWebExtension(created)
                Result.success(created)
            } catch (err: Throwable) {
                val summary = "Embedded browser engine failed to start"
                AppCrashReporter.recordThrowable(
                    origin = AppCrashReporter.ORIGIN_GECKO_RUNTIME,
                    throwable = err,
                    summaryPrefix = summary,
                    context = appContext
                )
                _runtimeError.value = "$summary: ${err::class.java.simpleName}: ${err.message ?: "Unknown error"}"
                Log.e(TAG, summary, err)
                Result.failure(err)
            }
        }
    }

    fun getOrCreateRuntime(): GeckoRuntime = getOrCreateRuntimeSafe().getOrThrow()

    private fun installBuiltInWebExtension(geckoRuntime: GeckoRuntime) {
        runCatching {
            geckoRuntime.webExtensionController
                .ensureBuiltIn(EXTENSION_URI, EXTENSION_ID)
                .accept(
                    { extension ->
                        if (extension != null) {
                            Log.i(TAG, "TerBet built-in WebExtension ready: ${extension.id}")
                            runCatching {
                                extension.setMessageDelegate(
                                    bridgeManager.createBackgroundDelegate(),
                                    GeckoBridgeManager.NATIVE_APP_BACKGROUND
                                )
                            }.onFailure { delegateErr ->
                                AppCrashReporter.recordThrowable(
                                    origin = AppCrashReporter.ORIGIN_WEBEXTENSION,
                                    throwable = delegateErr,
                                    summaryPrefix = "Failed attaching background WebExtension delegate",
                                    context = appContext
                                )
                            }
                            _installedExtension.value = extension
                        }
                    },
                    { error ->
                        val msg = error?.message ?: "Failed to load WebExtension"
                        Log.e(TAG, "Failed to install TerBet built-in WebExtension", error)
                        if (error != null) {
                            AppCrashReporter.recordThrowable(
                                origin = AppCrashReporter.ORIGIN_WEBEXTENSION,
                                throwable = error,
                                summaryPrefix = "Failed installing built-in WebExtension",
                                context = appContext
                            )
                        } else {
                            AppCrashReporter.recordMessage(
                                origin = AppCrashReporter.ORIGIN_WEBEXTENSION,
                                exceptionClass = "WebExtensionInstallError",
                                message = msg,
                                context = appContext
                            )
                        }
                        _runtimeError.value = msg
                    }
                )
        }.onFailure { err ->
            AppCrashReporter.recordThrowable(
                origin = AppCrashReporter.ORIGIN_WEBEXTENSION,
                throwable = err,
                summaryPrefix = "Unexpected error starting WebExtension controller",
                context = appContext
            )
            _runtimeError.value = err.message ?: "Failed to initialize WebExtension controller"
        }
    }

    companion object {
        const val EXTENSION_URI = "resource://android/assets/extension/"
        const val EXTENSION_ID = "terbet-engine@terbet.app"
        private const val TAG = "TerBetGeckoRuntime"
    }
}
