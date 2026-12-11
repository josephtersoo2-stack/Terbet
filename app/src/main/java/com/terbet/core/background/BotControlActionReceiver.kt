package com.terbet.core.background

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BotControlActionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_PAUSE_ALL = "com.terbet.broadcast.PAUSE_ALL"
        const val ACTION_EMERGENCY_STOP = "com.terbet.broadcast.EMERGENCY_STOP"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_PAUSE_ALL -> BotEngineService.sendPauseAll(context)
            ACTION_EMERGENCY_STOP -> BotEngineService.sendEmergencyStop(context)
        }
    }
}
