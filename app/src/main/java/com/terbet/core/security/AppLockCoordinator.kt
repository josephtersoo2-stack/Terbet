package com.terbet.core.security

import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.terbet.core.datastore.AppPreferences
import com.terbet.core.datastore.AppPreferencesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class LockState {
    UNLOCKED,
    LOCKED
}

/**
 * Observes ProcessLifecycleOwner to enforce auto-lock timeout and cold-launch lock
 * without ever stopping or pausing BotEngineService.
 */
class AppLockCoordinator(
    private val preferencesRepository: AppPreferencesRepository
) : DefaultLifecycleObserver {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _lockState = MutableStateFlow(LockState.UNLOCKED)
    val lockState: StateFlow<LockState> = _lockState.asStateFlow()

    private var lastBackgroundedElapsedMs: Long = 0L
    private var hasCompletedInitialStart: Boolean = false

    fun attachToProcessLifecycle() {
        runCatching {
            ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        lastBackgroundedElapsedMs = SystemClock.elapsedRealtime()
    }

    override fun onStart(owner: LifecycleOwner) {
        scope.launch {
            val prefs = runCatching { preferencesRepository.getSnapshot() }
                .getOrDefault(AppPreferences())
            if (!prefs.pinEnabled) {
                _lockState.value = LockState.UNLOCKED
                hasCompletedInitialStart = true
                return@launch
            }

            if (!hasCompletedInitialStart) {
                hasCompletedInitialStart = true
                _lockState.value = LockState.LOCKED
                return@launch
            }

            if (lastBackgroundedElapsedMs > 0L) {
                val elapsed = SystemClock.elapsedRealtime() - lastBackgroundedElapsedMs
                if (elapsed >= prefs.autoLockTimeoutMs) {
                    _lockState.value = LockState.LOCKED
                }
            }
        }
    }

    fun lockNow() {
        _lockState.value = LockState.LOCKED
    }

    fun unlock() {
        lastBackgroundedElapsedMs = 0L
        _lockState.value = LockState.UNLOCKED
    }
}
