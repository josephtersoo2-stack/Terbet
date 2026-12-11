package com.terbet.core.background

import android.annotation.SuppressLint
import android.content.Context
import android.os.PowerManager
import java.util.concurrent.TimeUnit

class WakeLockManager(context: Context) {
    companion object {
        const val WAKE_LOCK_TAG = "TerBet:EngineWakeLock"
        private val RENEWAL_WINDOW_MS = TimeUnit.MINUTES.toMillis(15)
    }

    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private var wakeLock: PowerManager.WakeLock? = null

    @Synchronized
    @SuppressLint("WakelockTimeout")
    fun acquireOrRenew() {
        val lock = wakeLock ?: powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            WAKE_LOCK_TAG
        ).apply {
            setReferenceCounted(false)
            wakeLock = this
        }
        if (lock.isHeld) {
            lock.release()
        }
        lock.acquire(RENEWAL_WINDOW_MS)
    }

    @Synchronized
    fun release() {
        wakeLock?.let { lock ->
            if (lock.isHeld) {
                runCatching { lock.release() }
            }
        }
        wakeLock = null
    }

    @Synchronized
    fun isHeld(): Boolean = wakeLock?.isHeld == true
}
