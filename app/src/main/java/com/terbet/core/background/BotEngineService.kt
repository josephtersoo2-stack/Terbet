package com.terbet.core.background

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.terbet.app.TerBetApplication
import com.terbet.core.network.RealtimeHeartbeatRequestDto
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class BotEngineService : LifecycleService() {

    companion object {
        const val ACTION_START = "com.terbet.action.START_ENGINE"
        const val ACTION_PAUSE_ALL = "com.terbet.action.PAUSE_ALL"
        const val ACTION_EMERGENCY_STOP = "com.terbet.action.EMERGENCY_STOP"

        fun start(context: Context) {
            val intent = Intent(context, BotEngineService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun sendPauseAll(context: Context) {
            val intent = Intent(context, BotEngineService::class.java).apply {
                action = ACTION_PAUSE_ALL
            }
            runCatching { context.startService(intent) }
        }

        fun sendEmergencyStop(context: Context) {
            val intent = Intent(context, BotEngineService::class.java).apply {
                action = ACTION_EMERGENCY_STOP
            }
            runCatching { context.startService(intent) }
        }
    }

    private lateinit var wakeLockManager: WakeLockManager
    private var isObserving = false

    override fun onCreate() {
        super.onCreate()
        wakeLockManager = WakeLockManager(this)
        NotificationFactory.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val app = application as TerBetApplication
        val container = app.container

        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                lifecycleScope.launch {
                    container.database.workspaceDao().pauseAllBots(System.currentTimeMillis())
                    wakeLockManager.release()
                    BotServiceStateHolder.updateRunningState(
                        isRunning = true,
                        activeBotCount = 0,
                        summaryLabel = "All Bots Paused"
                    )
                    refreshNotification()
                }
                return START_STICKY
            }

            ACTION_EMERGENCY_STOP -> {
                lifecycleScope.launch {
                    val now = System.currentTimeMillis()
                    container.database.workspaceDao().pauseAllBots(now)
                    container.database.workspaceDao().cancelAllPendingBets(now)
                    container.realtimeManager.stopHeartbeatLoop()
                    wakeLockManager.release()
                    BotServiceStateHolder.markEmergencyStopped()
                    NotificationFactory.postEmergencyStoppedConfirmation(this@BotEngineService)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return START_NOT_STICKY
            }

            else -> {
                // Start foreground immediately to meet Android 12+ foreground timing guarantee
                startForegroundCompat()
                if (!isObserving) {
                    isObserving = true
                    observeEngineState(container)
                    startWakeLockRenewalLoop()
                    startRealtimeHeartbeat(container)
                }
                return START_STICKY
            }
        }
    }

    private fun startRealtimeHeartbeat(container: com.terbet.app.TerBetAppContainer) {
        container.realtimeManager.connectIfAuthenticated()
        container.realtimeManager.startHeartbeatLoop {
            val deviceUuid = container.tokenVault.getOrCreateDeviceUuid().ifBlank {
                container.preferencesRepository.getOrCreateDeviceUuid()
            }
            val runningStates = container.database.workspaceDao().getRunningStates()
            val primary = runningStates.firstOrNull()
            val tab = primary?.let { container.database.workspaceDao().getTabById(it.tabId) }
            val snap = primary?.let { container.strategyEngineManager.snapshots.value[it.tabId] }
            val strategy = primary?.let { container.database.strategyDao().getById(it.strategyId) }
            val orchCfg = container.multiTabOrchestrator.getOrSeedConfig()
            val dailyTarget = container.database.targetDao().getLatestNonArchivedTargetForTimeframe("DAILY")
            val fleetPnl = dailyTarget?.currentAmount ?: com.terbet.core.model.MoneyMath.ZERO
            val fleetSlRemaining = orchCfg.fleetDailyStopLoss.add(fleetPnl).max(com.terbet.core.model.MoneyMath.ZERO)
            val tabSummaries = container.multiTabOrchestrator.buildCompactTabSummaries(
                container.strategyEngineManager.snapshots.value
            )

            RealtimeHeartbeatRequestDto(
                deviceUuid = deviceUuid,
                status = if (runningStates.isNotEmpty()) "RUNNING" else "IDLE",
                providerId = primary?.providerId ?: tab?.providerId.orEmpty(),
                gameId = primary?.gameId ?: tab?.gameId.orEmpty(),
                strategyName = strategy?.name ?: snap?.strategyName.orEmpty(),
                executionMode = tab?.executionMode ?: "PAPER",
                currentStep = primary?.currentStep ?: 1,
                maxSteps = strategy?.maxSteps ?: snap?.maxSteps ?: 6,
                liveBalance = (snap?.activeBalance ?: primary?.lastKnownBalance)?.toPlainString() ?: "0.00",
                sessionProfit = (primary?.sessionProfit)?.toPlainString() ?: "0.00",
                openTabsCount = container.tabManager.getOpenTabIds().size,
                arbitrationMode = orchCfg.arbitrationMode,
                fleetPnl = fleetPnl.toPlainString(),
                fleetStopLossRemaining = fleetSlRemaining.toPlainString(),
                tabSummaries = tabSummaries,
                activeTabTitle = tab?.title.orEmpty(),
                isRunning = runningStates.isNotEmpty(),
                lastEventText = snap?.statusLog.orEmpty()
            )
        }
    }

    private fun startForegroundCompat() {
        val prefs = runCatching {
            (application as TerBetApplication).container.cachedShowLiveProfitOnLockScreen
        }.getOrDefault(false)
        val notification = NotificationFactory.buildEngineNotification(
            context = this,
            snapshot = BotServiceStateHolder.snapshot.value,
            showLiveProfitOnLockScreen = prefs
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NotificationFactory.ENGINE_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NotificationFactory.ENGINE_NOTIFICATION_ID, notification)
        }
    }

    private fun observeEngineState(container: com.terbet.app.TerBetAppContainer) {
        lifecycleScope.launch {
            combine(
                container.database.workspaceDao().observeRuntimeStates(),
                container.database.targetDao().observeActiveTargetForTimeframe("DAILY"),
                container.preferencesRepository.preferencesFlow
            ) { states, dailyTarget, prefs ->
                Triple(states, dailyTarget, prefs)
            }.collect { (states, dailyTarget, prefs) ->
                container.cachedShowLiveProfitOnLockScreen = prefs.showLiveProfitOnLockScreen
                val runningStates = states.filter { it.isRunning == 1 }
                val activeCount = runningStates.size
                if (activeCount > 0) {
                    wakeLockManager.acquireOrRenew()
                } else {
                    wakeLockManager.release()
                }

                val summary = if (runningStates.isNotEmpty()) {
                    val primary = runningStates.first()
                    val gameTitle = primary.gameId.replace("_", " ").lowercase()
                        .replaceFirstChar { it.uppercase() }
                    "$gameTitle Step ${primary.currentStep}"
                } else {
                    "Standby • Ready"
                }

                val todayProfit = dailyTarget?.target?.currentAmount ?: BotServiceStateHolder.snapshot.value.todayProfitNgn
                val todayTarget = dailyTarget?.target?.targetAmount ?: BotServiceStateHolder.snapshot.value.todayTargetNgn

                BotServiceStateHolder.updateRunningState(
                    isRunning = true,
                    activeBotCount = activeCount,
                    summaryLabel = summary,
                    todayProfit = todayProfit,
                    todayTarget = todayTarget,
                    emergencyStopped = false
                )
                refreshNotification(prefs.showLiveProfitOnLockScreen)
            }
        }
    }

    private fun startWakeLockRenewalLoop() {
        lifecycleScope.launch {
            while (true) {
                delay(10 * 60 * 1000L)
                if (BotServiceStateHolder.snapshot.value.activeBotCount > 0) {
                    wakeLockManager.acquireOrRenew()
                }
            }
        }
    }

    private fun refreshNotification(showLiveProfitOnLockScreen: Boolean = false) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = NotificationFactory.buildEngineNotification(
            context = this,
            snapshot = BotServiceStateHolder.snapshot.value,
            showLiveProfitOnLockScreen = showLiveProfitOnLockScreen
        )
        runCatching { manager.notify(NotificationFactory.ENGINE_NOTIFICATION_ID, notification) }
    }

    override fun onDestroy() {
        runCatching {
            (application as? TerBetApplication)?.container?.realtimeManager?.stopHeartbeatLoop()
        }
        wakeLockManager.release()
        BotServiceStateHolder.updateRunningState(
            isRunning = false,
            activeBotCount = 0,
            summaryLabel = "Stopped"
        )
        super.onDestroy()
    }
}
