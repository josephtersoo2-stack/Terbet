package com.terbet.core.background

import com.terbet.core.model.MoneyMath
import com.terbet.core.model.ServiceRuntimeSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.math.BigDecimal

object BotServiceStateHolder {
    private val _snapshot = MutableStateFlow(ServiceRuntimeSnapshot())
    val snapshot: StateFlow<ServiceRuntimeSnapshot> = _snapshot.asStateFlow()

    fun updateRunningState(
        isRunning: Boolean,
        activeBotCount: Int,
        summaryLabel: String,
        todayProfit: BigDecimal = _snapshot.value.todayProfitNgn,
        todayTarget: BigDecimal = _snapshot.value.todayTargetNgn,
        emergencyStopped: Boolean = false
    ) {
        _snapshot.update {
            it.copy(
                isRunning = isRunning,
                activeBotCount = activeBotCount,
                activeSummaryLabel = summaryLabel,
                todayProfitNgn = todayProfit,
                todayTargetNgn = todayTarget,
                emergencyStopped = emergencyStopped,
                lastHeartbeatMs = System.currentTimeMillis()
            )
        }
    }

    fun markEmergencyStopped() {
        _snapshot.update {
            it.copy(
                isRunning = false,
                activeBotCount = 0,
                activeSummaryLabel = "Emergency Stopped",
                emergencyStopped = true,
                lastHeartbeatMs = System.currentTimeMillis()
            )
        }
    }

    fun updateTodayProgress(profit: BigDecimal, target: BigDecimal) {
        _snapshot.update {
            it.copy(
                todayProfitNgn = profit,
                todayTargetNgn = target.max(MoneyMath.ONE),
                lastHeartbeatMs = System.currentTimeMillis()
            )
        }
    }
}
