package com.terbet.core.background

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.terbet.app.TerBetApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Periodic 15-minute watchdog ensuring that if Android killed BotEngineService while a bot
 * was marked running, TerBet flags safe recovery rather than silently resuming blind bets.
 */
class ServiceWatchdogWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? TerBetApplication ?: return Result.success()
        val workspaceDao = app.container.database.workspaceDao()
        val runningStates = workspaceDao.getRunningStates()
        val pendingBets = workspaceDao.getUnresolvedPendingBets()
        val serviceAlive = BotServiceStateHolder.snapshot.value.isRunning

        if ((runningStates.isNotEmpty() || pendingBets.isNotEmpty()) && !serviceAlive) {
            val now = System.currentTimeMillis()
            workspaceDao.markAllActiveForRecovery(now)
            NotificationFactory.postRecoveryAlert(
                context = applicationContext,
                pendingCount = maxOf(runningStates.size, pendingBets.size)
            )
            runCatching {
                app.container.cloudRepository.reportException(
                    errorType = "CRASH",
                    providerId = runningStates.firstOrNull()?.providerId,
                    gameId = runningStates.firstOrNull()?.gameId,
                    details = "Watchdog detected dead service with ${runningStates.size} active sessions and ${pendingBets.size} pending bets."
                )
            }
        }
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "terbet_service_watchdog"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ServiceWatchdogWorker>(15, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val pendingResult = goAsync()
        val app = context.applicationContext as? TerBetApplication
        if (app == null) {
            pendingResult.finish()
            return
        }
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val dao = app.container.database.workspaceDao()
                val running = dao.getRunningStates()
                val pending = dao.getUnresolvedPendingBets()
                if (running.isNotEmpty() || pending.isNotEmpty()) {
                    dao.markAllActiveForRecovery(System.currentTimeMillis())
                    NotificationFactory.postRecoveryAlert(
                        context = context,
                        pendingCount = maxOf(running.size, pending.size)
                    )
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
