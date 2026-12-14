package com.terbet.core.browser.gameui

import android.util.Log
import com.terbet.core.browser.vision.FrameCaptureProvider
import com.terbet.core.database.DomLobbyFingerprintDao
import kotlinx.coroutines.delay
import java.math.BigDecimal
import kotlin.random.Random

/**
 * Tier-3 Native Calibrated Game Controls Executor.
 *
 * When a crash game renders controls inside an opaque WebGL canvas or non-standard DOM
 * where Tier-1 (built-in game profiles) and Tier-2 (OTA selectors) cannot interact directly,
 * this fallback uses the user's calibrated Game Controls spatial points (`Auto Tab`,
 * `Cashout Switch`, `Cashout Odds`, `Stake Input`, `Bet Button`) to dispatch genuine
 * human-jittered Android MotionEvents and per-character KeyEvents via [FrameCaptureProvider].
 */
class CalibratedGameUiFallback(
    private val fingerprintDao: DomLobbyFingerprintDao,
    private val frameCapturer: FrameCaptureProvider
) {

    suspend fun getCalibratedSet(providerId: String, gameId: String): CalibratedGameControlSet {
        val entries = fingerprintDao.getAllForProvider(providerId)
        return GameUiControlRegistry.extractCalibratedControls(gameId, entries)
    }

    suspend fun hasCalibratedControls(providerId: String, gameId: String): Boolean {
        return getCalibratedSet(providerId, gameId).hasMinimumBetControls
    }

    /**
     * Configures Auto Tab + Auto Cash Out toggle & target odds (and optionally strategy Base Stake)
     * using calibrated coordinates.
     * Returns true if at least the Auto Cash Out odds input was calibrated and typed.
     */
    suspend fun configureAutoCashout(
        providerId: String,
        gameId: String,
        targetOdds: BigDecimal,
        baseStake: BigDecimal? = null,
        random: Random = Random.Default
    ): Boolean {
        val set = getCalibratedSet(providerId, gameId)
        if (!set.hasAutoCashoutControls && set.points[GameControlAnchor.STAKE_INPUT] == null) return false

        val timing = GameUiControlRegistry.nextTimingPlan(random = random)
        val jitter = timing.tapJitterNorm

        // 1. Optional Auto Tab (e.g., Spribe Aviator segmented Bet / Auto switch)
        set.points[GameControlAnchor.AUTO_TAB]?.let { (x, y) ->
            dispatchJitteredTap(x, y, jitter, random)
            delay(random.nextLong(320L, 540L))
        }

        // 2. Optional Auto Cash Out toggle switch
        set.points[GameControlAnchor.AUTO_CASHOUT_TOGGLE]?.let { (x, y) ->
            dispatchJitteredTap(x, y, jitter, random)
            delay(random.nextLong(260L, 460L))
        }

        // 3. Auto Cash Out target odds input
        var configuredOdds = false
        set.points[GameControlAnchor.AUTO_CASHOUT_INPUT]?.let { oddsPt ->
            val tappedOdds = dispatchJitteredTap(oddsPt.first, oddsPt.second, jitter, random)
            if (tappedOdds) {
                delay(random.nextLong(220L, 380L))
                val oddsText = GameUiControlRegistry.formatHumanOdds(targetOdds)
                configuredOdds = frameCapturer.dispatchNativeText(oddsText, submitEnter = false)
                Log.i(TAG, "Calibrated native Auto Cash Out configured for $gameId -> ${oddsText}x (typed=$configuredOdds)")
            }
        }

        // 4. Optional Strategy Base Stake input
        var configuredStake = false
        if (baseStake != null && baseStake > BigDecimal.ZERO) {
            set.points[GameControlAnchor.STAKE_INPUT]?.let { stakePt ->
                delay(random.nextLong(220L, 380L))
                val tappedStake = dispatchJitteredTap(stakePt.first, stakePt.second, jitter, random)
                if (tappedStake) {
                    delay(random.nextLong(190L, 320L))
                    val stakeText = GameUiControlRegistry.formatHumanStake(baseStake)
                    configuredStake = frameCapturer.dispatchNativeText(stakeText, submitEnter = false)
                    Log.i(TAG, "Calibrated native Base Stake configured for $gameId -> $stakeText (typed=$configuredStake)")
                }
            }
        }

        return configuredOdds || configuredStake
    }

    /**
     * Places a humanized wager using calibrated Stake Input + Bet Button coordinates.
     * Respects randomized entry delay, natural digit typing, and pre-click hesitation,
     * and checks [isStillWaiting] before typing and again right before clicking Bet so
     * late rounds are safely aborted.
     */
    suspend fun placeBet(
        providerId: String,
        gameId: String,
        stake: BigDecimal,
        timingPlan: HumanBetTimingPlan,
        isStillWaiting: () -> Boolean,
        random: Random = Random.Default
    ): CalibratedBetDispatchResult {
        val set = getCalibratedSet(providerId, gameId)
        val stakePt = set.points[GameControlAnchor.STAKE_INPUT]
        val betBtnPt = set.points[GameControlAnchor.BET_BUTTON]
        if (stakePt == null || betBtnPt == null) {
            return CalibratedBetDispatchResult.NotCalibrated
        }

        // Balanced randomized entry delay inside the waiting window
        delay(timingPlan.entryDelayMs.toLong())
        if (!isStillWaiting()) {
            return CalibratedBetDispatchResult.AbortedLate("Round started during calibrated entry delay")
        }

        // 1. Focus stake input with subtle organic inner jitter
        val tappedStake = dispatchJitteredTap(stakePt.first, stakePt.second, timingPlan.tapJitterNorm, random)
        if (!tappedStake) {
            return CalibratedBetDispatchResult.Failed("Viewport not attached for calibrated stake tap")
        }
        delay(random.nextLong(170L, 310L))

        // 2. Type dynamic stake manually digit-by-digit
        val stakeText = GameUiControlRegistry.formatHumanStake(stake)
        val typed = frameCapturer.dispatchNativeText(stakeText, submitEnter = false)
        if (!typed) {
            return CalibratedBetDispatchResult.Failed("Could not type calibrated stake '$stakeText'")
        }

        // 3. Human review pause before clicking Bet
        delay(timingPlan.preClickPauseMs.toLong())
        if (!isStillWaiting()) {
            return CalibratedBetDispatchResult.AbortedLate("Round started right before calibrated Bet click")
        }

        // 4. Tap Bet button with organic jitter
        val tappedBet = dispatchJitteredTap(betBtnPt.first, betBtnPt.second, timingPlan.tapJitterNorm, random)
        return if (tappedBet) {
            Log.i(TAG, "Calibrated native bet dispatched for $gameId stake=$stakeText")
            CalibratedBetDispatchResult.Submitted
        } else {
            CalibratedBetDispatchResult.Failed("Viewport not attached for calibrated Bet tap")
        }
    }

    private suspend fun dispatchJitteredTap(
        xNorm: Int,
        yNorm: Int,
        jitterNorm: Int,
        random: Random
    ): Boolean {
        val dx = if (jitterNorm > 0) random.nextInt(-jitterNorm, jitterNorm + 1) else 0
        val dy = if (jitterNorm > 0) random.nextInt(-jitterNorm, jitterNorm + 1) else 0
        return frameCapturer.dispatchNativeTap(
            xNorm = (xNorm + dx).coerceIn(0, 1000),
            yNorm = (yNorm + dy).coerceIn(0, 1000)
        )
    }

    companion object {
        private const val TAG = "TerBetCalibratedGameUi"
    }
}

sealed interface CalibratedBetDispatchResult {
    data object Submitted : CalibratedBetDispatchResult
    data object NotCalibrated : CalibratedBetDispatchResult
    data class AbortedLate(val reason: String) : CalibratedBetDispatchResult
    data class Failed(val reason: String) : CalibratedBetDispatchResult
}
