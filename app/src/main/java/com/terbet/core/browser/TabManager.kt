package com.terbet.core.browser

import android.net.Uri
import android.util.Log
import com.terbet.core.model.browser.GameCommand
import com.terbet.core.model.browser.TabNavigationSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension
import java.util.concurrent.ConcurrentHashMap

/**
 * Persistent multi-tab Mozilla GeckoSession coordinator.
 * Keeps sportsbook login cookies alive (`usePrivateMode = false`), attaches per-tab
 * WebExtension native messaging delegates, validates navigation schemes safely, and
 * emits real-time URL/progress/title snapshots for the Browser UI.
 */
class TabManager(
    private val runtimeProvider: GeckoRuntimeProvider,
    private val bridgeManager: GeckoBridgeManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sessions = ConcurrentHashMap<String, GeckoSession>()
    private val delegatesAttached = ConcurrentHashMap<String, Boolean>()
    private val sessionLastGoodUrl = ConcurrentHashMap<String, String>()

    private val _navigationStates = MutableStateFlow<Map<String, TabNavigationSnapshot>>(emptyMap())
    val navigationStates: StateFlow<Map<String, TabNavigationSnapshot>> = _navigationStates.asStateFlow()

    private val _activeStakingTabId = MutableStateFlow<String?>(null)
    val activeStakingTabId: StateFlow<String?> = _activeStakingTabId.asStateFlow()

    private val _passiveScoutTabIds = MutableStateFlow<List<String>>(emptyList())
    val passiveScoutTabIds: StateFlow<List<String>> = _passiveScoutTabIds.asStateFlow()

    @Volatile
    private var locationChangeListener: ((tabId: String, newUrl: String) -> Unit)? = null

    @Volatile
    private var crashRecoveryListener: ((tabId: String, reloadUrl: String) -> Unit)? = null

    init {
        // Attach the per-tab WebExtension MessageDelegate to any sessions created before extension init completes
        scope.launch {
            runtimeProvider.installedExtension.collect { extension ->
                if (extension != null) {
                    sessions.forEach { (tabId, session) ->
                        attachExtensionDelegateIfNeeded(tabId, session, extension)
                    }
                }
            }
        }
    }

    fun setOnLocationChanged(listener: (tabId: String, newUrl: String) -> Unit) {
        locationChangeListener = listener
    }

    fun setOnSessionCrashRecovered(listener: (tabId: String, reloadUrl: String) -> Unit) {
        crashRecoveryListener = listener
    }

    /**
     * Designates [tabId] as the primary active staking tab, keeps up to [MAX_PASSIVE_SCOUT_TABS] (3)
     * other open tabs in passive telemetry-only scouting mode, and keeps all open GeckoSessions
     * active (`setActive(true)`) so background JS timers, MutationObservers, and WebSockets stay alive.
     */
    fun updateActiveAndScoutTabs(activeTabId: String?, allOpenTabIds: List<String>) {
        _activeStakingTabId.value = activeTabId
        _passiveScoutTabIds.value = allOpenTabIds
            .filter { it != activeTabId }
            .take(MAX_PASSIVE_SCOUT_TABS)
        sessions.forEach { (id, session) ->
            if (session.isOpen()) {
                runCatching { session.setActive(true) }
            } else {
                recoverOrOpenSession(id, session, forceReload = false)
            }
        }
    }

    fun getOpenTabIds(): Set<String> = sessions.keys.toSet()

    fun getOrCreateSession(tabId: String, initialUrl: String): GeckoSession {
        sessions[tabId]?.let { existing ->
            if (!existing.isOpen()) {
                recoverOrOpenSession(tabId, existing, fallbackUrl = initialUrl, forceReload = true)
            } else {
                runCatching { existing.setActive(true) }
                runtimeProvider.installedExtension.value?.let { ext ->
                    attachExtensionDelegateIfNeeded(tabId, existing, ext)
                }
            }
            return existing
        }

        val runtime = runtimeProvider.getOrCreateRuntime()
        val settings = GeckoSessionSettings.Builder()
            .usePrivateMode(false)
            .useTrackingProtection(false)
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
            .build()

        val session = GeckoSession(settings)
        attachSessionDelegates(tabId, session)
        session.open(runtime)
        session.setActive(true)
        sessions[tabId] = session

        runtimeProvider.installedExtension.value?.let { ext ->
            attachExtensionDelegateIfNeeded(tabId, session, ext)
        }

        val safeInitialUrl = sanitizeHttpUrl(initialUrl)
        if (safeInitialUrl != null) {
            sessionLastGoodUrl[tabId] = safeInitialUrl
        }
        _navigationStates.update { current ->
            current + (tabId to TabNavigationSnapshot(
                tabId = tabId,
                currentUrl = safeInitialUrl ?: initialUrl,
                isLoading = safeInitialUrl != null
            ))
        }
        if (safeInitialUrl != null) {
            session.loadUri(safeInitialUrl)
        }
        return session
    }

    fun reactivateSession(tabId: String) {
        val fallbackUrl = _navigationStates.value[tabId]?.currentUrl ?: sessionLastGoodUrl[tabId]
        sessions[tabId]?.let { session ->
            val recovered = recoverOrOpenSession(
                tabId = tabId,
                session = session,
                fallbackUrl = fallbackUrl,
                forceReload = false
            )
            runCatching {
                session.setActive(true)
                session.setFocused(true)
            }
            if (!recovered) {
                runtimeProvider.installedExtension.value?.let { ext ->
                    attachExtensionDelegateIfNeeded(tabId, session, ext)
                }
            }
        }
    }

    private fun recoverOrOpenSession(
        tabId: String,
        session: GeckoSession,
        fallbackUrl: String? = null,
        forceReload: Boolean = false
    ): Boolean {
        val wasClosed = !session.isOpen()
        attachSessionDelegates(tabId, session)
        if (wasClosed) {
            val runtime = runtimeProvider.getOrCreateRuntime()
            session.open(runtime)
            delegatesAttached.remove(tabId)
        }
        runCatching { session.setActive(true) }
        runtimeProvider.installedExtension.value?.let { ext ->
            attachExtensionDelegateIfNeeded(tabId, session, ext)
        }

        if (wasClosed || forceReload) {
            val recoveryUrl = sessionLastGoodUrl[tabId]
                ?: sanitizeHttpUrl(_navigationStates.value[tabId]?.currentUrl.orEmpty())
                ?: fallbackUrl?.let { sanitizeHttpUrl(it) }
            Log.w(TAG, "Recovering GeckoSession tab=$tabId wasClosed=$wasClosed url=$recoveryUrl")
            crashRecoveryListener?.invoke(tabId, recoveryUrl.orEmpty())
            if (recoveryUrl != null) {
                session.loadUri(recoveryUrl)
                _navigationStates.update { current ->
                    val prev = current[tabId] ?: TabNavigationSnapshot(tabId)
                    current + (tabId to prev.copy(currentUrl = recoveryUrl, isLoading = true, loadingProgress = 15))
                }
            }
        }
        return wasClosed || forceReload
    }

    fun loadUrl(tabId: String, rawInput: String): String? {
        val safeUrl = sanitizeHttpUrl(rawInput) ?: return null
        val session = sessions[tabId] ?: getOrCreateSession(tabId, safeUrl)
        if (!session.isOpen()) {
            attachSessionDelegates(tabId, session)
            session.open(runtimeProvider.getOrCreateRuntime())
            delegatesAttached.remove(tabId)
            runtimeProvider.installedExtension.value?.let { ext ->
                attachExtensionDelegateIfNeeded(tabId, session, ext)
            }
        }
        sessionLastGoodUrl[tabId] = safeUrl
        runCatching {
            session.setActive(true)
            session.setFocused(true)
        }
        session.loadUri(safeUrl)
        _navigationStates.update { current ->
            val prev = current[tabId] ?: TabNavigationSnapshot(tabId)
            current + (tabId to prev.copy(currentUrl = safeUrl, isLoading = true, loadingProgress = 15))
        }
        return safeUrl
    }

    fun reload(tabId: String, fallbackUrl: String? = null) {
        val existing = sessions[tabId]
        val currentUrl = _navigationStates.value[tabId]?.currentUrl.orEmpty()
        val safeFallback = fallbackUrl?.let { sanitizeHttpUrl(it) } ?: sessionLastGoodUrl[tabId]
        if (existing == null) {
            if (safeFallback != null) {
                getOrCreateSession(tabId, safeFallback)
            }
            return
        }
        if (!existing.isOpen()) {
            recoverOrOpenSession(tabId, existing, fallbackUrl = safeFallback, forceReload = true)
            runCatching { existing.setFocused(true) }
            return
        }
        runCatching {
            existing.setActive(true)
            existing.setFocused(true)
        }
        val cleanCurrent = currentUrl.trim().lowercase()
        if ((cleanCurrent.isBlank() || cleanCurrent == "about:blank") && safeFallback != null) {
            loadUrl(tabId, safeFallback)
        } else {
            existing.reload()
            _navigationStates.update { current ->
                val prev = current[tabId] ?: TabNavigationSnapshot(tabId, currentUrl = currentUrl)
                current + (tabId to prev.copy(isLoading = true, loadingProgress = 15))
            }
        }
    }

    fun goBack(tabId: String) {
        sessions[tabId]?.takeIf { it.isOpen() }?.goBack()
    }

    fun goForward(tabId: String) {
        sessions[tabId]?.takeIf { it.isOpen() }?.goForward()
    }

    fun closeTab(tabId: String) {
        bridgeManager.removeTabPorts(tabId)
        delegatesAttached.remove(tabId)
        sessionLastGoodUrl.remove(tabId)
        sessions.remove(tabId)?.close()
        _navigationStates.update { it - tabId }
        if (_activeStakingTabId.value == tabId) {
            _activeStakingTabId.value = null
        }
        _passiveScoutTabIds.update { list -> list.filterNot { it == tabId } }
    }

    fun executeAutomation(command: GameCommand): Boolean {
        return bridgeManager.sendCommand(command)
    }

    fun pushOtaSelectors(tabId: String, selectorsJson: String): Boolean {
        return bridgeManager.sendCommand(
            GameCommand(
                tabId = tabId,
                command = "APPLY_OTA_SELECTORS",
                selectorsJson = selectorsJson
            )
        )
    }

    fun runDomSelfTest(tabId: String): Boolean {
        return bridgeManager.sendCommand(
            GameCommand(
                tabId = tabId,
                command = "RUN_DOM_SELF_TEST"
            )
        )
    }

    fun broadcastEmergencyCashout(): Int {
        return bridgeManager.broadcastEmergencyCashout()
    }

    private fun attachExtensionDelegateIfNeeded(
        tabId: String,
        session: GeckoSession,
        extension: WebExtension
    ) {
        if (delegatesAttached.putIfAbsent(tabId, true) != null) return
        try {
            session.webExtensionController.setMessageDelegate(
                extension,
                bridgeManager.createSessionDelegate(tabId),
                GeckoBridgeManager.NATIVE_APP_BRIDGE
            )
            Log.d(TAG, "Bound terbet_bridge WebExtension delegate to tab=$tabId")
        } catch (err: Exception) {
            delegatesAttached.remove(tabId)
            Log.e(TAG, "Failed binding WebExtension delegate to tab=$tabId", err)
        }
    }

    private fun attachSessionDelegates(tabId: String, session: GeckoSession) {
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (url.isNullOrBlank()) return
                sanitizeHttpUrl(url)?.takeIf { !it.equals("about:blank", ignoreCase = true) }?.let {
                    sessionLastGoodUrl[tabId] = it
                }
                _navigationStates.update { current ->
                    val prev = current[tabId] ?: TabNavigationSnapshot(tabId)
                    current + (tabId to prev.copy(currentUrl = url))
                }
                locationChangeListener?.invoke(tabId, url)
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                _navigationStates.update { current ->
                    val prev = current[tabId] ?: TabNavigationSnapshot(tabId)
                    current + (tabId to prev.copy(canGoBack = canGoBack))
                }
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                _navigationStates.update { current ->
                    val prev = current[tabId] ?: TabNavigationSnapshot(tabId)
                    current + (tabId to prev.copy(canGoForward = canGoForward))
                }
            }

            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny> {
                val uri = request.uri
                val scheme = runCatching { Uri.parse(uri).scheme?.lowercase() }.getOrNull()
                val allowed = scheme == "https" ||
                    scheme == "http" ||
                    scheme == "wss" ||
                    scheme == "ws" ||
                    scheme == "about" ||
                    scheme == "blob"
                return GeckoResult.fromValue(if (allowed) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
            }

            override fun onNewSession(
                session: GeckoSession,
                uri: String
            ): GeckoResult<GeckoSession> {
                // Keep game launches inside the active sportsbook tab instead of dropping popups
                sanitizeHttpUrl(uri)?.let { safe -> session.loadUri(safe) }
                return GeckoResult.fromValue(null)
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onProgressChange(session: GeckoSession, progress: Int) {
                _navigationStates.update { current ->
                    val prev = current[tabId] ?: TabNavigationSnapshot(tabId)
                    current + (tabId to prev.copy(loadingProgress = progress, isLoading = progress in 1..99))
                }
            }

            override fun onPageStart(session: GeckoSession, url: String) {
                sanitizeHttpUrl(url)?.takeIf { !it.equals("about:blank", ignoreCase = true) }?.let {
                    sessionLastGoodUrl[tabId] = it
                }
                _navigationStates.update { current ->
                    val prev = current[tabId] ?: TabNavigationSnapshot(tabId)
                    current + (tabId to prev.copy(currentUrl = url, isLoading = true, loadingProgress = 10))
                }
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                _navigationStates.update { current ->
                    val prev = current[tabId] ?: TabNavigationSnapshot(tabId)
                    current + (tabId to prev.copy(isLoading = false, loadingProgress = if (success) 100 else 0))
                }
            }
        }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                if (title.isNullOrBlank()) return
                _navigationStates.update { current ->
                    val prev = current[tabId] ?: TabNavigationSnapshot(tabId)
                    current + (tabId to prev.copy(pageTitle = title))
                }
            }

            override fun onCrash(session: GeckoSession) {
                Log.w(TAG, "Gecko content process crashed for tab=$tabId — reopening session")
                scope.launch {
                    recoverOrOpenSession(tabId, session, forceReload = true)
                }
            }

            override fun onKill(session: GeckoSession) {
                Log.w(TAG, "Gecko content process killed by OS for tab=$tabId — reopening session")
                scope.launch {
                    recoverOrOpenSession(tabId, session, forceReload = true)
                }
            }
        }
    }

    companion object {
        const val MAX_PASSIVE_SCOUT_TABS = 3
        private const val TAG = "TerBetTabManager"

        /**
         * Validates and normalizes user-entered URLs so only HTTPS/HTTP sportsbook domains load
         * and dangerous schemes (javascript:, file:, content:, data:) are strictly rejected.
         */
        fun sanitizeHttpUrl(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) return null
            val lower = trimmed.lowercase()
            if (lower.startsWith("javascript:") ||
                lower.startsWith("file:") ||
                lower.startsWith("content:") ||
                lower.startsWith("data:")
            ) {
                return null
            }
            val normalized = when {
                lower.startsWith("https://") || lower.startsWith("http://") -> trimmed
                trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
                else -> return null
            }
            return normalized
        }
    }
}
