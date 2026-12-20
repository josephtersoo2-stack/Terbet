package com.terbet.core.browser

import android.net.Uri
import android.os.Looper
import android.util.Log
import com.terbet.core.diagnostics.AppCrashReporter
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
 * WebExtension native messaging delegates, validates navigation schemes safely, enforces
 * main-thread GeckoSession calls, and surfaces structured runtime/session errors instead
 * of crashing the app process.
 */
class TabManager(
    private val runtimeProvider: GeckoRuntimeProvider,
    private val bridgeManager: GeckoBridgeManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sessions = ConcurrentHashMap<String, GeckoSession>()
    private val offscreenDisplayKeeper = OffscreenDisplayKeeper()
    private val delegatesAttached = ConcurrentHashMap<String, Boolean>()
    private val sessionLastGoodUrl = ConcurrentHashMap<String, String>()

    private val _navigationStates = MutableStateFlow<Map<String, TabNavigationSnapshot>>(emptyMap())
    val navigationStates: StateFlow<Map<String, TabNavigationSnapshot>> = _navigationStates.asStateFlow()

    private val _activeStakingTabId = MutableStateFlow<String?>(null)
    val activeStakingTabId: StateFlow<String?> = _activeStakingTabId.asStateFlow()

    private val _passiveScoutTabIds = MutableStateFlow<List<String>>(emptyList())
    val passiveScoutTabIds: StateFlow<List<String>> = _passiveScoutTabIds.asStateFlow()

    private val _sessionError = MutableStateFlow<String?>(null)
    private val _browserError = MutableStateFlow<String?>(null)
    val browserError: StateFlow<String?> = _browserError.asStateFlow()

    @Volatile
    private var locationChangeListener: ((tabId: String, newUrl: String) -> Unit)? = null

    @Volatile
    private var crashRecoveryListener: ((tabId: String, reloadUrl: String) -> Unit)? = null

    init {
        // Keep browserError synchronized with runtime-level errors (e.g., WebExtension install errors)
        scope.launch {
            runtimeProvider.runtimeError.collect { rtErr ->
                _browserError.value = _sessionError.value ?: rtErr
            }
        }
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

    private fun setSessionError(message: String?) {
        _sessionError.value = message
        _browserError.value = message ?: runtimeProvider.runtimeError.value
    }

    fun clearRuntimeError() {
        runtimeProvider.clearRuntimeError()
        _sessionError.value = null
        _browserError.value = null
    }

    fun setOnLocationChanged(listener: (tabId: String, newUrl: String) -> Unit) {
        locationChangeListener = listener
    }

    fun setOnSessionCrashRecovered(listener: (tabId: String, reloadUrl: String) -> Unit) {
        crashRecoveryListener = listener
    }

    /**
     * Designates [tabId] as the primary active staking tab, keeps up to [MAX_PASSIVE_SCOUT_TABS] (3)
     * other open tabs in passive telemetry-only scouting mode, and keeps already-open GeckoSessions
     * active (`setActive(true)`) strictly on the main thread. Never eagerly initializes GeckoRuntime
     * for tabs that have not been opened yet in this app run.
     */
    fun updateActiveAndScoutTabs(activeTabId: String?, allOpenTabIds: List<String>) {
        _activeStakingTabId.value = activeTabId
        _passiveScoutTabIds.value = allOpenTabIds
            .filter { it != activeTabId }
            .take(MAX_PASSIVE_SCOUT_TABS)

        if (sessions.isEmpty()) return

        val runOnMain = {
            val openSet = allOpenTabIds.toSet()
            sessions.forEach { (id, session) ->
                if (id !in openSet) return@forEach
                runCatching {
                    if (session.isOpen()) {
                        enforceHighPriorityActive(session)
                    } else {
                        recoverOrOpenSession(id, session, forceReload = false)
                    }
                }.onFailure { err ->
                    recordSessionError(id, "Failed updating active tab session", err)
                }
            }
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            runOnMain()
        } else {
            scope.launch { runOnMain() }
        }
    }

    fun getOpenTabIds(): Set<String> = sessions.keys.toSet()

    /**
     * Safe variant of [getOrCreateSession] that catches all Java, Kotlin, threading, and native
     * GeckoView errors, logs a diagnostic report, publishes [browserError], and returns `null`
     * instead of crashing the app.
     */
    fun getOrCreateSessionSafe(tabId: String, initialUrl: String): GeckoSession? {
        return try {
            val existing = sessions[tabId]
            if (existing != null) {
                if (!existing.isOpen()) {
                    recoverOrOpenSession(tabId, existing, fallbackUrl = initialUrl, forceReload = true)
                } else {
                    runCatching { enforceHighPriorityActive(existing) }
                    runtimeProvider.installedExtension.value?.let { ext ->
                        attachExtensionDelegateIfNeeded(tabId, existing, ext)
                    }
                }
                setSessionError(null)
                return existing
            }

            if (Looper.myLooper() != Looper.getMainLooper()) {
                val err = IllegalStateException(
                    "GeckoSession must be created on the main thread (called from ${Thread.currentThread().name})"
                )
                recordSessionError(tabId, "Off-thread browser session creation blocked", err)
                return null
            }

            val runtime = runtimeProvider.getOrCreateRuntimeSafe().getOrElse { err ->
                setSessionError(
                    runtimeProvider.runtimeError.value
                        ?: "Browser engine failed to start: ${err.message ?: err::class.java.simpleName}"
                )
                return null
            }

            val settings = GeckoSessionSettings.Builder()
                .usePrivateMode(false)
                .useTrackingProtection(false)
                .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                .build()

            val session = GeckoSession(settings)
            attachSessionDelegates(tabId, session)
            session.open(runtime)
            runCatching { enforceHighPriorityActive(session) }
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
                runCatching { session.loadUri(safeInitialUrl) }
                    .onFailure { err -> recordSessionError(tabId, "Failed loading initial URL", err) }
            }
            setSessionError(null)
            session
        } catch (err: Throwable) {
            recordSessionError(tabId, "Failed to open browser tab", err)
            null
        }
    }

    fun getOrCreateSession(tabId: String, initialUrl: String): GeckoSession {
        return getOrCreateSessionSafe(tabId, initialUrl)
            ?: throw IllegalStateException(_sessionError.value ?: "Browser session unavailable for tab=$tabId")
    }

    fun reactivateSession(tabId: String) {
        val runOnMain = {
            val fallbackUrl = _navigationStates.value[tabId]?.currentUrl ?: sessionLastGoodUrl[tabId]
            sessions[tabId]?.let { session ->
                runCatching {
                    val recovered = recoverOrOpenSession(
                        tabId = tabId,
                        session = session,
                        fallbackUrl = fallbackUrl,
                        forceReload = false
                    )
                    runCatching {
                        enforceHighPriorityActive(session)
                        session.setFocused(true)
                    }
                    if (!recovered) {
                        runtimeProvider.installedExtension.value?.let { ext ->
                            attachExtensionDelegateIfNeeded(tabId, session, ext)
                        }
                    }
                }.onFailure { err ->
                    recordSessionError(tabId, "Failed reactivating browser tab", err)
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runOnMain()
        } else {
            scope.launch { runOnMain() }
        }
    }

    private fun recoverOrOpenSession(
        tabId: String,
        session: GeckoSession,
        fallbackUrl: String? = null,
        forceReload: Boolean = false
    ): Boolean {
        return try {
            val wasClosed = !session.isOpen()
            attachSessionDelegates(tabId, session)
            if (wasClosed) {
                val runtime = runtimeProvider.getOrCreateRuntimeSafe().getOrElse { err ->
                    setSessionError(
                        runtimeProvider.runtimeError.value
                            ?: "Browser engine unavailable during recovery: ${err.message ?: err::class.java.simpleName}"
                    )
                    return false
                }
                session.open(runtime)
                delegatesAttached.remove(tabId)
            }
            runCatching { enforceHighPriorityActive(session) }
            runtimeProvider.installedExtension.value?.let { ext ->
                attachExtensionDelegateIfNeeded(tabId, session, ext)
            }

            if (wasClosed || forceReload) {
                val recoveryUrl = sessionLastGoodUrl[tabId]
                    ?: sanitizeHttpUrl(_navigationStates.value[tabId]?.currentUrl.orEmpty())
                    ?: fallbackUrl?.let { sanitizeHttpUrl(it) }
                Log.w(TAG, "Recovering GeckoSession tab=$tabId wasClosed=$wasClosed url=$recoveryUrl")
                runCatching { crashRecoveryListener?.invoke(tabId, recoveryUrl.orEmpty()) }
                if (recoveryUrl != null) {
                    runCatching { session.loadUri(recoveryUrl) }
                        .onFailure { err -> recordSessionError(tabId, "Failed reloading recovered URL", err) }
                    _navigationStates.update { current ->
                        val prev = current[tabId] ?: TabNavigationSnapshot(tabId)
                        current + (tabId to prev.copy(currentUrl = recoveryUrl, isLoading = true, loadingProgress = 15))
                    }
                }
            }
            wasClosed || forceReload
        } catch (err: Throwable) {
            recordSessionError(tabId, "Failed recovering browser tab", err)
            false
        }
    }

    fun loadUrl(tabId: String, rawInput: String): String? {
        val safeUrl = sanitizeHttpUrl(rawInput) ?: return null
        val performLoad = {
            runCatching {
                val session = sessions[tabId] ?: getOrCreateSessionSafe(tabId, safeUrl) ?: return@runCatching
                if (!session.isOpen()) {
                    attachSessionDelegates(tabId, session)
                    val runtime = runtimeProvider.getOrCreateRuntimeSafe().getOrElse { return@runCatching }
                    session.open(runtime)
                    delegatesAttached.remove(tabId)
                    runtimeProvider.installedExtension.value?.let { ext ->
                        attachExtensionDelegateIfNeeded(tabId, session, ext)
                    }
                }
                sessionLastGoodUrl[tabId] = safeUrl
                runCatching {
                    enforceHighPriorityActive(session)
                    if (_activeStakingTabId.value == null || _activeStakingTabId.value == tabId) {
                        session.setFocused(true)
                    }
                }
                session.loadUri(safeUrl)
                _navigationStates.update { current ->
                    val prev = current[tabId] ?: TabNavigationSnapshot(tabId)
                    current + (tabId to prev.copy(currentUrl = safeUrl, isLoading = true, loadingProgress = 15))
                }
            }.onFailure { err ->
                recordSessionError(tabId, "Failed loading URL in browser tab", err)
            }
        }
        runOnMain { performLoad() }
        return safeUrl
    }

    fun reload(tabId: String, fallbackUrl: String? = null) {
        val safeFallback = fallbackUrl?.let { sanitizeHttpUrl(it) } ?: sessionLastGoodUrl[tabId]
        runOnMain {
            val existing = sessions[tabId]
            val currentUrl = _navigationStates.value[tabId]?.currentUrl.orEmpty()
            if (existing == null) {
                if (safeFallback != null) {
                    getOrCreateSessionSafe(tabId, safeFallback)
                }
                return@runOnMain
            }
            runCatching {
                if (!existing.isOpen()) {
                    recoverOrOpenSession(tabId, existing, fallbackUrl = safeFallback, forceReload = true)
                    if (_activeStakingTabId.value == null || _activeStakingTabId.value == tabId) {
                        runCatching { existing.setFocused(true) }
                    }
                    return@runCatching
                }
                runCatching {
                    enforceHighPriorityActive(existing)
                    if (_activeStakingTabId.value == null || _activeStakingTabId.value == tabId) {
                        existing.setFocused(true)
                    }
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
            }.onFailure { err ->
                recordSessionError(tabId, "Failed reloading browser tab", err)
            }
        }
    }

    fun goBack(tabId: String) {
        runOnMain { runCatching { sessions[tabId]?.takeIf { it.isOpen() }?.goBack() } }
    }

    fun goForward(tabId: String) {
        runOnMain { runCatching { sessions[tabId]?.takeIf { it.isOpen() }?.goForward() } }
    }

    fun closeTab(tabId: String) {
        runCatching { bridgeManager.removeTabPorts(tabId) }
        delegatesAttached.remove(tabId)
        sessionLastGoodUrl.remove(tabId)
        val removed = sessions.remove(tabId)
        if (removed != null) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                runCatching { offscreenDisplayKeeper.release(tabId, removed) }
                runCatching { removed.close() }
            } else {
                scope.launch {
                    runCatching { offscreenDisplayKeeper.release(tabId, removed) }
                    runCatching { removed.close() }
                }
            }
        } else {
            runCatching { offscreenDisplayKeeper.release(tabId) }
        }
        _navigationStates.update { it - tabId }
        if (_activeStakingTabId.value == tabId) {
            _activeStakingTabId.value = null
        }
        _passiveScoutTabIds.update { list -> list.filterNot { it == tabId } }
    }

    fun closeAllTabs() {
        val ids = sessions.keys.toList() + _navigationStates.value.keys.toList()
        ids.distinct().forEach { closeTab(it) }
        runCatching { offscreenDisplayKeeper.releaseAll() }
        setSessionError(null)
    }

    fun findTabIdForSession(session: GeckoSession?): String? {
        if (session == null) return null
        return sessions.entries.firstOrNull { it.value === session }?.key
    }

    /**
     * Releases the 64x64 offscreen display for [tabId] BEFORE attaching its session to the
     * foreground GeckoView to avoid `Display already acquired`.
     */
    fun releaseOffscreenDisplay(tabId: String) {
        runOnMain {
            val session = sessions[tabId]
            runCatching { offscreenDisplayKeeper.release(tabId, session) }
        }
    }

    /**
     * Attaches a 64x64 offscreen SurfaceTexture display immediately after the foreground
     * GeckoView releases [session], keeping active/scouting background tabs alive.
     */
    fun attachOffscreenIfKeptAlive(tabId: String, session: GeckoSession) {
        val keepAlive = _activeStakingTabId.value == tabId ||
            tabId in _passiveScoutTabIds.value ||
            sessions.containsKey(tabId)
        if (!keepAlive) return
        runOnMain {
            if (sessions[tabId] === session && session.isOpen()) {
                enforceHighPriorityActive(session)
                offscreenDisplayKeeper.attach(tabId, session)
            }
        }
    }

    private fun enforceHighPriorityActive(session: GeckoSession) {
        runCatching { session.setActive(true) }
        runCatching { session.setPriorityHint(GeckoSession.PRIORITY_HIGH) }
    }

    private inline fun runOnMain(crossinline action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            scope.launch { action() }
        }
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

    private fun recordSessionError(tabId: String, summary: String, err: Throwable) {
        val msg = "$summary: ${err::class.java.simpleName}: ${err.message ?: "Unknown error"}"
        setSessionError(msg)
        AppCrashReporter.recordThrowable(
            origin = AppCrashReporter.ORIGIN_GECKO_SESSION,
            throwable = err,
            summaryPrefix = "$summary (tab=$tabId)"
        )
        Log.e(TAG, "$summary (tab=$tabId)", err)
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
        } catch (err: Throwable) {
            delegatesAttached.remove(tabId)
            AppCrashReporter.recordThrowable(
                origin = AppCrashReporter.ORIGIN_WEBEXTENSION,
                throwable = err,
                summaryPrefix = "Failed binding WebExtension delegate (tab=$tabId)"
            )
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
                runCatching { locationChangeListener?.invoke(tabId, url) }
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
                sanitizeHttpUrl(uri)?.let { safe -> runCatching { session.loadUri(safe) } }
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
                AppCrashReporter.recordMessage(
                    origin = AppCrashReporter.ORIGIN_GECKO_SESSION,
                    exceptionClass = "GeckoContentProcessCrash",
                    message = "Gecko content process crashed on tab $tabId",
                    detailTrace = "tabId=$tabId\nlastGoodUrl=${sessionLastGoodUrl[tabId].orEmpty()}\nisOpen=${runCatching { session.isOpen() }.getOrNull()}"
                )
                scope.launch {
                    runCatching { recoverOrOpenSession(tabId, session, forceReload = true) }
                }
            }

            override fun onKill(session: GeckoSession) {
                Log.w(TAG, "Gecko content process killed by OS for tab=$tabId — reopening session")
                scope.launch {
                    runCatching { recoverOrOpenSession(tabId, session, forceReload = true) }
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
