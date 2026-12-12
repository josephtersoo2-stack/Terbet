package com.terbet.core.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.R
import com.terbet.app.MainActivity
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.ServiceRuntimeSnapshot

object NotificationFactory {
    const val ENGINE_CHANNEL_ID = "terbet_engine_channel"
    const val ALERTS_CHANNEL_ID = "terbet_alerts_channel"

    const val ENGINE_NOTIFICATION_ID = 1001
    const val RECOVERY_NOTIFICATION_ID = 1002
    const val EMERGENCY_NOTIFICATION_ID = 1003

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val engineChannel = NotificationChannel(
            ENGINE_CHANNEL_ID,
            context.getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.notif_channel_desc)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        val alertsChannel = NotificationChannel(
            ALERTS_CHANNEL_ID,
            "TerBet Safety Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Crash recovery and Emergency Stop confirmations"
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        manager.createNotificationChannel(engineChannel)
        manager.createNotificationChannel(alertsChannel)
    }

    fun buildEngineNotification(
        context: Context,
        snapshot: ServiceRuntimeSnapshot,
        showLiveProfitOnLockScreen: Boolean
    ): Notification {
        ensureChannels(context)

        val openAppIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseIntent = PendingIntent.getBroadcast(
            context,
            10,
            Intent(context, BotControlActionReceiver::class.java).apply {
                action = BotControlActionReceiver.ACTION_PAUSE_ALL
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val emergencyIntent = PendingIntent.getBroadcast(
            context,
            11,
            Intent(context, BotControlActionReceiver::class.java).apply {
                action = BotControlActionReceiver.ACTION_EMERGENCY_STOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pct = MoneyMath.computeProgressPercent(snapshot.todayProfitNgn, snapshot.todayTargetNgn)
        val title = if (snapshot.activeBotCount > 0) {
            "TerBet Active • ${snapshot.activeBotCount} Bot${if (snapshot.activeBotCount == 1) "" else "s"} Running"
        } else {
            "TerBet Engine • Standby"
        }
        val body = "Today: ${MoneyMath.formatNaira(snapshot.todayProfitNgn)} / " +
            "${MoneyMath.formatNaira(snapshot.todayTargetNgn)} (${String.format("%.1f", pct)}%) • ${snapshot.activeSummaryLabel}"

        // Clean generic public version for lock screen privacy when showLiveProfitOnLockScreen is OFF
        val publicNotification = NotificationCompat.Builder(context, ENGINE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(context.getString(R.string.notif_public_title))
            .setContentText(context.getString(R.string.notif_public_body))
            .setOngoing(true)
            .setSilent(true)
            .build()

        val visibility = if (showLiveProfitOnLockScreen) {
            NotificationCompat.VISIBILITY_PUBLIC
        } else {
            NotificationCompat.VISIBILITY_PRIVATE
        }

        return NotificationCompat.Builder(context, ENGINE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setSilent(true)
            .setVisibility(visibility)
            .setPublicVersion(publicNotification)
            .addAction(0, context.getString(R.string.notif_action_pause), pauseIntent)
            .addAction(0, context.getString(R.string.notif_action_emergency), emergencyIntent)
            .build()
    }

    fun postRecoveryAlert(context: Context, pendingCount: Int) {
        ensureChannels(context)
        val openAppIntent = PendingIntent.getActivity(
            context,
            20,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val detail = if (pendingCount > 0) {
            "$pendingCount unresolved session(s) paused safely. Tap to reconcile before resuming."
        } else {
            context.getString(R.string.notif_recovery_body)
        }

        val notif = NotificationCompat.Builder(context, ALERTS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(context.getString(R.string.notif_recovery_title))
            .setContentText(detail)
            .setContentIntent(openAppIntent)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { manager.notify(RECOVERY_NOTIFICATION_ID, notif) }
    }

    fun postEmergencyStoppedConfirmation(context: Context) {
        ensureChannels(context)
        val notif = NotificationCompat.Builder(context, ALERTS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("TerBet • Emergency Stop Executed")
            .setContentText("All sessions halted, pending bets cancelled, and wake lock released.")
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { manager.notify(EMERGENCY_NOTIFICATION_ID, notif) }
    }

    fun postActionRequiredNotification(context: Context, title: String, body: String) {
        ensureChannels(context)
        val openAppIntent = PendingIntent.getActivity(
            context,
            30,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(context, ALERTS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openAppIntent)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { manager.notify(ACTION_REQUIRED_NOTIFICATION_ID, notif) }
    }

    const val ACTION_REQUIRED_NOTIFICATION_ID = 1004
}
