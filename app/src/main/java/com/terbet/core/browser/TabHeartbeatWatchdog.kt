package com.terbet.core.browser

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Phase 5 Tab Heartbeat Watchdog:
 * Monitors armed GeckoView tabs for silent WebSocket/iframe freezes (> 15 seconds without telemetry).
 * When a stall is detected:
 *   1. Immediately pauses new bet entries on the stalled tab (`onTabStalled`).
 *   2. Checks `ConnectivityManager` — if offline, waits cleanly for `onAvailable()`.
 *   3. Triggers a clean reload (`onReloadTab`) so `CrashRecoveryReconciler.reconcileTabOnLoad()`
 *      reconciles any interrupted bet before automation resumes.
 */
class TabHeartbeatWatchdog(
    private val stallThresholdMs: Long = DEFAULT_STALL_THRESHOLD_MS,
    private val checkIntervalMs: Long = DEFAULT_CHECK_INTERVAL_MS,
    private val maxConsecutiveReloads: Int = DEFAULT_MAX_CONSECUTIVE_RELOADS,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val isNetworkOnline: () -> Boolean = { true },
    private val awaitNetworkAvailable: suspend () -> Unit = {},
    private val canReloadTab: (tabId: String) -> Boolean = { true }
) {
    private val armedTabsLastHeartbeat = ConcurrentHashMap<String, Long>()
    private val recoveringTabs = ConcurrentHashMap<String, Boolean>()
    private val consecutiveReloadsByTab = ConcurrentHashMap<String, Int>()
    private var monitorJob: Job? = null

    fun registerArmedTab(tabId: String) {
        armedTabsLastHeartbeat[tabId] = nowProvider()
        recoveringTabs.remove(tabId)
        consecutiveReloadsByTab.remove(tabId)
    }

    fun recordTelemetryHeartbeat(tabId: String) {
        if (armedTabsLastHeartbeat.containsKey(tabId)) {
            armedTabsLastHeartbeat[tabId] = nowProvider()
            recoveringTabs.remove(tabId)
            consecutiveReloadsByTab.remove(tabId)
        }
    }

    fun unregisterTab(tabId: String) {
        armedTabsLastHeartbeat.remove(tabId)
        recoveringTabs.remove(tabId)
        consecutiveReloadsByTab.remove(tabId)
    }

    fun clearAll() {
        armedTabsLastHeartbeat.clear()
        recoveringTabs.clear()
        consecutiveReloadsByTab.clear()
    }

    fun isTabTracked(tabId: String): Boolean = armedTabsLastHeartbeat.containsKey(tabId)

    /**
     * Starts periodic background monitoring on [scope]. Safe to call multiple times (idempotent).
     */
    fun start(
        scope: CoroutineScope,
        onTabStalled: suspend (tabId: String, stalledForMs: Long) -> Unit,
        onReloadTab: suspend (tabId: String) -> Unit
    ) {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch {
            while (isActive) {
                delay(checkIntervalMs)
                evaluateOnce(scope, onTabStalled, onReloadTab)
            }
        }
    }

    fun stop() {
        monitorJob?.cancel()
        monitorJob = null
    }

    /**
     * Runs a single stall-detection pass across all armed tabs. Exposed for deterministic unit tests.
     */
    suspend fun evaluateOnce(
        recoveryScope: CoroutineScope,
        onTabStalled: suspend (tabId: String, stalledForMs: Long) -> Unit,
        onReloadTab: suspend (tabId: String) -> Unit
    ): List<String> {
        val now = nowProvider()
        val stalledTabIds = mutableListOf<String>()

        for ((tabId, lastSeen) in armedTabsLastHeartbeat.entries) {
            val elapsed = now - lastSeen
            val priorReloads = consecutiveReloadsByTab[tabId] ?: 0
            if (elapsed > stallThresholdMs &&
                priorReloads < maxConsecutiveReloads &&
                canReloadTab(tabId) &&
                recoveringTabs.putIfAbsent(tabId, true) == null
            ) {
                stalledTabIds.add(tabId)
                consecutiveReloadsByTab[tabId] = priorReloads + 1
                onTabStalled(tabId, elapsed)
                recoveryScope.launch {
                    try {
                        if (!isNetworkOnline()) {
                            awaitNetworkAvailable()
                        }
                        if (armedTabsLastHeartbeat.containsKey(tabId) && canReloadTab(tabId)) {
                            armedTabsLastHeartbeat[tabId] = nowProvider()
                            onReloadTab(tabId)
                        }
                    } finally {
                        recoveringTabs.remove(tabId)
                    }
                }
            }
        }
        return stalledTabIds
    }

    companion object {
        const val DEFAULT_STALL_THRESHOLD_MS = 45_000L
        const val DEFAULT_CHECK_INTERVAL_MS = 3_000L
        const val DEFAULT_MAX_CONSECUTIVE_RELOADS = 1

        fun createForAndroid(context: Context): TabHeartbeatWatchdog {
            val appContext = context.applicationContext
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            return TabHeartbeatWatchdog(
                isNetworkOnline = { isInternetAvailable(cm) },
                awaitNetworkAvailable = { waitForDefaultNetwork(cm) }
            )
        }

        private fun isInternetAvailable(cm: ConnectivityManager?): Boolean {
            if (cm == null) return true
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }

        private suspend fun waitForDefaultNetwork(cm: ConnectivityManager?) {
            if (cm == null || isInternetAvailable(cm)) return
            suspendCancellableCoroutine { cont ->
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        runCatching { cm.unregisterNetworkCallback(this) }
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
                val registered = runCatching {
                    cm.registerDefaultNetworkCallback(callback)
                }.isSuccess
                if (!registered) {
                    if (cont.isActive) cont.resume(Unit)
                    return@suspendCancellableCoroutine
                }
                cont.invokeOnCancellation {
                    runCatching { cm.unregisterNetworkCallback(callback) }
                }
            }
        }
    }
}
