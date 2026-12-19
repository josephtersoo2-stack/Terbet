package com.terbet.app

import android.app.Application
import androidx.annotation.VisibleForTesting
import com.terbet.adapter.OtaSelectorRepository
import com.terbet.core.background.BotEngineService
import com.terbet.core.background.CloudSyncWorker
import com.terbet.core.background.NotificationFactory
import com.terbet.core.background.ServiceWatchdogWorker
import com.terbet.core.background.SystemHealthManager
import com.terbet.core.browser.GeckoBridgeManager
import com.terbet.core.browser.GeckoRuntimeProvider
import com.terbet.core.browser.TabHeartbeatWatchdog
import com.terbet.core.browser.TabManager
import com.terbet.core.browser.gameui.CalibratedGameUiFallback
import com.terbet.core.browser.vision.CloudVisionApiClient
import com.terbet.core.browser.vision.GeckoFrameCapturer
import com.terbet.core.browser.vision.HybridLobbyNavigator
import com.terbet.core.browser.vision.LobbyBridgeClient
import com.terbet.core.browser.vision.RoomFingerprintStore
import com.terbet.core.browser.vision.TabPageController
import com.terbet.core.database.TerBetDatabase
import com.terbet.core.database.TerBetDatabaseSeeder
import com.terbet.core.datastore.AppPreferences
import com.terbet.core.datastore.AppPreferencesRepository
import com.terbet.core.model.ThemeMode
import com.terbet.core.model.browser.GameCommand
import com.terbet.core.model.browser.GameEvent
import com.terbet.core.network.AppUpdateManager
import com.terbet.core.network.CloudRepository
import com.terbet.core.realtime.RemoteCommandExecutor
import com.terbet.core.realtime.RemoteCommandHooks
import com.terbet.core.realtime.TerBetRealtimeManager
import com.terbet.core.security.AppLockCoordinator
import com.terbet.core.security.AuthState
import com.terbet.core.security.BiometricAuthManager
import com.terbet.core.security.DataStorePinStorage
import com.terbet.core.security.DatabasePassphraseProvider
import com.terbet.core.security.EntitlementGuard
import com.terbet.core.security.KeystoreCryptoManager
import com.terbet.core.security.KeystoreTokenCipher
import com.terbet.core.security.PinSecurityManager
import com.terbet.core.security.RoomSavedLoginStore
import com.terbet.core.security.SavedLoginVault
import com.terbet.core.security.TokenVault
import com.terbet.strategy.autopilot.AgentDecisionScheduler
import com.terbet.strategy.autopilot.HardRiskValidator
import com.terbet.strategy.autopilot.LlmOrchestrator
import com.terbet.strategy.autopilot.LocalHardRiskValidator
import com.terbet.strategy.autopilot.RuleBasedOrchestrator
import com.terbet.strategy.engine.MultiTabOrchestrator
import com.terbet.strategy.engine.ProgressionCalculator
import com.terbet.strategy.engine.StrategyEngineManager
import com.terbet.strategy.engine.TriggerEvaluator
import com.terbet.strategy.recovery.BalanceDesyncGuard
import com.terbet.strategy.recovery.CrashRecoveryReconciler
import com.terbet.strategy.scout.GameTemperatureScorer
import com.terbet.strategy.target.TargetPortfolioManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

class TerBetAppContainer(private val application: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val preferencesRepository = AppPreferencesRepository(application)
    val cryptoManager = KeystoreCryptoManager()
    val tokenVault = TokenVault.create(application, cryptoManager)
    val entitlementGuard = EntitlementGuard(tokenVault)
    val passphraseProvider = DatabasePassphraseProvider(preferencesRepository, cryptoManager)
    val pinSecurityManager = PinSecurityManager(DataStorePinStorage(preferencesRepository))
    val biometricAuthManager = BiometricAuthManager(application, cryptoManager)
    val appLockCoordinator = AppLockCoordinator(preferencesRepository)
    val systemHealthManager = SystemHealthManager(application)

    // Phase 2 Mozilla GeckoView + Built-in WebExtension Bridge
    val geckoBridgeManager = GeckoBridgeManager()
    val geckoRuntimeProvider = GeckoRuntimeProvider(application, geckoBridgeManager)
    val tabManager: TabManager by lazy {
        TabManager(geckoRuntimeProvider, geckoBridgeManager)
    }

    // Phase 3 Decoupled 8-Strategy Engine & Safety Guards
    val progressionCalculator = ProgressionCalculator()
    val triggerEvaluator = TriggerEvaluator()
    val balanceDesyncGuard = BalanceDesyncGuard()

    // Phase 5 Hardening, Watchdog, Autopilot Risk Sandbox & Self-Hosted APK Updater
    val tabHeartbeatWatchdog: TabHeartbeatWatchdog = TabHeartbeatWatchdog.createForAndroid(application)
    val hardRiskValidator = HardRiskValidator()
    val ruleBasedOrchestrator = RuleBasedOrchestrator(hardRiskValidator)
    val appUpdateManager = AppUpdateManager(application)

    // Phase 6D Zero-Token Scout, Local Hard Risk Validator, Vision Frame Capturer & Ably Real-Time
    val gameTemperatureScorer = GameTemperatureScorer()
    val localHardRiskValidator = LocalHardRiskValidator()
    val agentDecisionScheduler = AgentDecisionScheduler()
    val geckoFrameCapturer = GeckoFrameCapturer()

    @Volatile
    var cachedShowLiveProfitOnLockScreen: Boolean = false

    val initialThemeMode: ThemeMode = runBlocking {
        val prefs = runCatching { preferencesRepository.getSnapshot() }
            .getOrDefault(AppPreferences())
        cachedShowLiveProfitOnLockScreen = prefs.showLiveProfitOnLockScreen
        prefs.themeMode
    }

    val database: TerBetDatabase by lazy {
        if (TerBetApplication.useInMemoryDatabaseForTest) {
            TerBetDatabase.createInMemoryForTest(application)
        } else {
            // SupportOpenHelperFactory clears the byte array internally once Room lazily opens the DB.
            val passphrase = runCatching {
                runBlocking { passphraseProvider.getOrCreatePassphrase() }
            }.getOrElse { ByteArray(32) }
            TerBetDatabase.createEncrypted(application, passphrase)
        }
    }

    val otaSelectorRepository: OtaSelectorRepository by lazy {
        OtaSelectorRepository(database.otaSelectorDao())
    }

    val savedLoginVault: SavedLoginVault by lazy {
        SavedLoginVault(
            store = RoomSavedLoginStore(database.savedLoginDao()),
            cipher = KeystoreTokenCipher(cryptoManager)
        )
    }

    val cloudRepository: CloudRepository by lazy {
        CloudRepository(database, preferencesRepository, tokenVault)
    }

    val multiTabOrchestrator: MultiTabOrchestrator by lazy {
        MultiTabOrchestrator(
            database = database,
            progressionCalculator = progressionCalculator
        )
    }

    val remoteCommandExecutor: RemoteCommandExecutor by lazy {
        RemoteCommandExecutor(
            appContext = application,
            database = database,
            tabManager = tabManager,
            cloudRepository = cloudRepository,
            tokenVault = tokenVault
        ).apply {
            attachHooks(object : RemoteCommandHooks {
                override suspend fun pauseAllTabs(reason: String) {
                    strategyEngineManager.onAllBotsPaused(tabManager.getOpenTabIds().toList())
                }

                override suspend fun pauseSingleTab(tabId: String, reason: String) {
                    strategyEngineManager.pauseSingleTabRemote(tabId, reason)
                }

                override suspend fun resetTabStep(tabId: String, reason: String) {
                    strategyEngineManager.resetTabStepRemote(tabId, reason)
                }

                override suspend fun emergencyStopAll(reason: String) {
                    strategyEngineManager.onEmergencyStop(tabManager.getOpenTabIds().toList(), reason)
                    BotEngineService.sendEmergencyStop(application)
                }

                override suspend fun pushOtaSelectorsToAllTabs(): Int {
                    strategyEngineManager.pushActiveOtaSelectorsToAllTabs()
                    return tabManager.getOpenTabIds().size
                }

                override fun disconnectRealtime() {
                    realtimeManager.disconnect()
                }
            })
        }
    }

    val realtimeManager: TerBetRealtimeManager by lazy {
        TerBetRealtimeManager(
            tokenVault = tokenVault,
            cloudRepository = cloudRepository,
            remoteCommandExecutor = remoteCommandExecutor,
            externalScope = appScope
        )
    }

    val hybridLobbyNavigator: HybridLobbyNavigator by lazy {
        HybridLobbyNavigator(
            fingerprintStore = RoomFingerprintStore(database.domFingerprintDao()),
            bridgeClient = object : LobbyBridgeClient {
                override val incomingEvents: Flow<GameEvent> = geckoBridgeManager.incomingEvents
                override fun sendCommand(command: GameCommand): Boolean = geckoBridgeManager.sendCommand(command)
            },
            visionApiClient = CloudVisionApiClient(cloudRepository),
            frameCapturer = geckoFrameCapturer,
            onUserInterventionRequired = { _, blocker, reason ->
                NotificationFactory.postActionRequiredNotification(
                    context = application,
                    title = "TerBet Action Required ($blocker)",
                    body = reason
                )
            },
            navOrderOverridesProvider = {
                preferencesRepository.getSnapshot().providerNavOrderOverrides
            },
            tabPageController = object : TabPageController {
                override fun getCurrentUrl(tabId: String): String? =
                    tabManager.navigationStates.value[tabId]?.currentUrl

                override fun isTabLoading(tabId: String): Boolean =
                    tabManager.navigationStates.value[tabId]?.isLoading == true

                override fun getLoadingProgress(tabId: String): Int =
                    tabManager.navigationStates.value[tabId]?.loadingProgress ?: 0

                override suspend fun loadUrl(tabId: String, url: String) {
                    withContext(Dispatchers.Main) {
                        tabManager.loadUrl(tabId, url)
                    }
                }
            },
            foregroundVisionLock = { tabId, block ->
                multiTabOrchestrator.withForegroundVisionLock(tabId, block)
            }
        )
    }

    val llmOrchestrator: LlmOrchestrator by lazy {
        LlmOrchestrator(
            riskValidator = hardRiskValidator,
            fallbackOrchestrator = ruleBasedOrchestrator,
            remoteDecide = { snapshotJson -> cloudRepository.requestAiDecision(snapshotJson) }
        )
    }

    // Phase 4 Target Portfolio Engine & Crash Recovery Reconciler
    val targetPortfolioManager: TargetPortfolioManager by lazy {
        TargetPortfolioManager(database, preferencesRepository)
    }

    val crashRecoveryReconciler: CrashRecoveryReconciler by lazy {
        CrashRecoveryReconciler(database, preferencesRepository, progressionCalculator)
    }

    val calibratedGameUiFallback: CalibratedGameUiFallback by lazy {
        CalibratedGameUiFallback(
            fingerprintDao = database.domFingerprintDao(),
            frameCapturer = geckoFrameCapturer
        )
    }

    val strategyEngineManager: StrategyEngineManager by lazy {
        StrategyEngineManager(
            database = database,
            preferencesRepository = preferencesRepository,
            bridgeManager = geckoBridgeManager,
            tabManager = tabManager,
            otaSelectorRepository = otaSelectorRepository,
            heartbeatWatchdog = tabHeartbeatWatchdog,
            progressionCalculator = progressionCalculator,
            triggerEvaluator = triggerEvaluator,
            desyncGuard = balanceDesyncGuard,
            targetPortfolioManager = targetPortfolioManager,
            crashRecoveryReconciler = crashRecoveryReconciler,
            cloudRepository = cloudRepository,
            externalScope = appScope,
            realtimeManager = realtimeManager,
            gameTemperatureScorer = gameTemperatureScorer,
            agentDecisionScheduler = agentDecisionScheduler,
            localHardRiskValidator = localHardRiskValidator,
            calibratedGameUiFallback = calibratedGameUiFallback,
            multiTabOrchestrator = multiTabOrchestrator
        )
    }
}

class TerBetApplication : Application() {

    lateinit var container: TerBetAppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        runCatching { com.terbet.core.diagnostics.AppCrashReporter.install(this) }
        // Load native SQLCipher library once before any Room database access
        runCatching { System.loadLibrary("sqlcipher") }

        runCatching { NotificationFactory.ensureChannels(this) }
        container = TerBetAppContainer(this)
        container.appLockCoordinator.attachToProcessLifecycle()

        container.appScope.launch {
            runCatching {
                val deviceUuid = container.preferencesRepository.getOrCreateDeviceUuid()
                container.tokenVault.setDeviceUuidIfEmpty(deviceUuid)
                TerBetDatabaseSeeder.seedIfEmpty(container.database)
                // One-time automatic cleanup of legacy v1 calibration rows so stale points never hijack v2 runs
                if (!container.preferencesRepository.isCalibrationV2Purged()) {
                    container.database.domFingerprintDao().deleteAll()
                    container.preferencesRepository.markCalibrationV2Purged()
                }
                // Roll over any expired WAT Daily/Weekly/Monthly targets before live telemetry arrives
                container.targetPortfolioManager.ensureTimeframeRollover()
                // Boot live Strategy Engine collector & TabHeartbeatWatchdog so GeckoView events are processed immediately
                container.strategyEngineManager
                container.tabManager.setOnSessionCrashRecovered { tabId, reloadUrl ->
                    container.strategyEngineManager.onGeckoCrashRecovery(tabId, reloadUrl)
                }
                // Connect Ably real-time channel & refresh user/quota if already signed in
                if (container.tokenVault.authState.value is AuthState.Authenticated) {
                    container.realtimeManager.connectIfAuthenticated()
                    container.cloudRepository.refreshMeAndQuota()
                }
            }
        }

        // Schedule resilient background watchdog & periodic cloud sync
        runCatching {
            ServiceWatchdogWorker.schedule(this)
            CloudSyncWorker.schedulePeriodic(this)
        }
    }

    @VisibleForTesting
    fun shutdownForTest() {
        runCatching { container.tabHeartbeatWatchdog.stop() }
        runCatching { container.realtimeManager.disconnect() }
        runCatching { container.appScope.cancel() }
        runCatching { container.database.close() }
    }

    companion object {
        @VisibleForTesting
        @Volatile
        var useInMemoryDatabaseForTest: Boolean = false
    }
}
