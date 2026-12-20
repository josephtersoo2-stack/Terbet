package com.terbet.core.browser.gameui

import com.terbet.core.browser.vision.HybridLobbyNavigator
import com.terbet.core.database.DomLobbyFingerprintEntity
import com.terbet.core.model.MoneyMath
import java.math.BigDecimal
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The 5 universal interactive controls present on crash-game betting panels.
 * Used as Tier-3 calibrated spatial fallback when a game's DOM/canvas cannot be
 * controlled via built-in profiles or OTA CSS selectors.
 */
enum class GameControlAnchor(
    val suffix: String,
    val chipLabel: String,
    val tip: String,
    val requiredForBetting: Boolean
) {
    AUTO_TAB(
        suffix = "AUTO_TAB",
        chipLabel = "Auto Tab",
        tip = "Tap the \"Auto\" tab on the bet panel (e.g. next to \"Bet\" on Aviator)",
        requiredForBetting = false
    ),
    AUTO_CASHOUT_TOGGLE(
        suffix = "CASHOUT_TOGGLE",
        chipLabel = "Cashout Switch",
        tip = "Tap the \"Auto Cash Out\" toggle switch (NOT \"Auto bet\")",
        requiredForBetting = false
    ),
    AUTO_CASHOUT_INPUT(
        suffix = "CASHOUT_INPUT",
        chipLabel = "Cashout Odds",
        tip = "Tap the Auto Cash Out multiplier input box (e.g. 1.50)",
        requiredForBetting = false
    ),
    STAKE_INPUT(
        suffix = "STAKE_INPUT",
        chipLabel = "Stake Input",
        tip = "Tap the bet stake amount box (e.g. 10.00)",
        requiredForBetting = true
    ),
    BET_BUTTON(
        suffix = "BET_BUTTON",
        chipLabel = "Bet Button",
        tip = "Tap the main green \"Bet\" submit button",
        requiredForBetting = true
    );

    companion object {
        fun fromKey(rawKey: String): GameControlAnchor? {
            val upper = rawKey.trim().uppercase()
            return entries.firstOrNull { upper.endsWith("_${it.suffix}") || upper == it.suffix }
        }
    }
}

data class CalibratedGameControlSet(
    val gameId: String,
    val points: Map<GameControlAnchor, Pair<Int, Int>>
) {
    val hasMinimumBetControls: Boolean
        get() = points.containsKey(GameControlAnchor.STAKE_INPUT) &&
            points.containsKey(GameControlAnchor.BET_BUTTON)

    val hasAutoCashoutControls: Boolean
        get() = points.containsKey(GameControlAnchor.AUTO_CASHOUT_INPUT)

    val calibratedCount: Int get() = points.size
}

/**
 * Randomized human-like timing plan generated per betting round so consecutive bets
 * never share identical millisecond intervals or robotic typing cadence.
 */
data class HumanBetTimingPlan(
    val entryDelayMs: Int,
    val charDelayMs: Int,
    val preClickPauseMs: Int,
    val tapJitterNorm: Int
)

/**
 * Central registry for Hybrid Universal Game UI Profiles + Game Control Calibration keys
 * + Anti-Detection Human Timing Planner.
 */
object GameUiControlRegistry {

    const val PROFILE_SPRIBE_AVIATOR = "spribe_aviator"
    const val PROFILE_INLINE_AUTO_CRASH = "inline_auto_crash"
    const val PROFILE_UNIVERSAL_HEURISTIC = "universal_heuristic"
    const val PROFILE_CALIBRATED_NATIVE = "calibrated_native"

    private const val KEY_PREFIX = "GAME_UI_"

    private val inlineAutoGameIds = setOf(
        "SUPER_HERO",
        "SUPER_JET",
        "SPACEMAN",
        "JETX",
        "CRASH_X",
        "CRASH_X_FOOTBALL_EDITION",
        "ASTRO_X",
        "BALLOON",
        "AVIATRIX",
        "AERO",
        "SKY_LEGENDS",
        "SKYWARD_DELUXE",
        "ULTRA_SPEED",
        "ULTRA_DRIVE",
        "ULTRA_HERO",
        "ULTRA_JET",
        "HIGH_FLYER",
        "POCKET_ROCKETS",
        "DANFO_CRASH",
        "FIRE_CRASH",
        "BIG_BASS_CRASH",
        "PIPA_CRASH",
        "CRASH_SQUAD",
        "LIMBO_RIDER"
    )

    fun anchorKey(gameId: String, anchor: GameControlAnchor): String {
        val normGame = HybridLobbyNavigator.normalizeGameId(gameId.ifBlank { "AVIATOR" })
        return "$KEY_PREFIX${normGame}_${anchor.suffix}"
    }

    fun allAnchorKeysForGame(gameId: String): List<String> =
        GameControlAnchor.entries.map { anchorKey(gameId, it) }

    fun isGameControlAnchorKey(rawKey: String): Boolean =
        rawKey.trim().uppercase().startsWith(KEY_PREFIX)

    fun displayLabelForAnchorKey(rawKey: String): String {
        val anchor = GameControlAnchor.fromKey(rawKey)
        return anchor?.chipLabel ?: rawKey
    }

    fun resolveProfileHint(gameId: String?, iframeUrl: String?): String {
        val normGame = HybridLobbyNavigator.normalizeGameId(gameId.orEmpty())
        val lowerUrl = iframeUrl.orEmpty().lowercase()
        if (normGame == "AVIATOR" || lowerUrl.contains("spribe") || lowerUrl.contains("aviator")) {
            return PROFILE_SPRIBE_AVIATOR
        }
        if (normGame in inlineAutoGameIds ||
            lowerUrl.contains("smartsoft") ||
            lowerUrl.contains("pragmatic") ||
            lowerUrl.contains("bgaming") ||
            lowerUrl.contains("turbo")
        ) {
            return PROFILE_INLINE_AUTO_CRASH
        }
        return PROFILE_UNIVERSAL_HEURISTIC
    }

    fun profileDisplayName(profileId: String?): String = when (profileId?.lowercase()) {
        PROFILE_SPRIBE_AVIATOR -> "Spribe Aviator"
        "bc_game_crash" -> "BC.Game Crash"
        PROFILE_INLINE_AUTO_CRASH -> "Inline Crash"
        PROFILE_CALIBRATED_NATIVE -> "Calibrated Controls"
        else -> "Universal Auto"
    }

    fun extractCalibratedControls(
        gameId: String,
        entries: List<DomLobbyFingerprintEntity>
    ): CalibratedGameControlSet {
        val normGame = HybridLobbyNavigator.normalizeGameId(gameId.ifBlank { "AVIATOR" })
        val byKey = entries.associateBy { HybridLobbyNavigator.normalizeGameId(it.gameId) }
        val resolved = LinkedHashMap<GameControlAnchor, Pair<Int, Int>>()
        GameControlAnchor.entries.forEach { anchor ->
            val key = anchorKey(normGame, anchor)
            val entity = byKey[key]
            val coords = entity?.let { HybridLobbyNavigator.parseEncodedCoords(it.lobbyUrlPattern) }
            if (coords != null) {
                resolved[anchor] = coords
            }
        }
        return CalibratedGameControlSet(gameId = normGame, points = resolved)
    }

    /**
     * Formats a stake value the way a real human types it into a sportsbook input
     * (whole numbers without trailing `.00`, preserving decimals only when fractional).
     */
    fun formatHumanStake(stake: BigDecimal): String {
        val safe = stake.max(MoneyMath.ZERO).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
        val stripped = safe.stripTrailingZeros()
        return if (stripped.scale() <= 0) {
            stripped.toPlainString()
        } else {
            safe.toPlainString()
        }
    }

    fun formatHumanOdds(odds: BigDecimal): String {
        return odds.max(MoneyMath.MIN_ODDS)
            .setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
            .toPlainString()
    }

    /**
     * Generates a balanced randomized timing plan for a single betting entry.
     * Ensures consecutive entries avoid matching delays (anti-detection).
     */
    fun nextTimingPlan(
        previousEntryDelayMs: Int? = null,
        random: Random = Random.Default
    ): HumanBetTimingPlan {
        var entryDelay = gaussianInt(min = 680, max = 2_150, random = random)
        if (previousEntryDelayMs != null && abs(entryDelay - previousEntryDelayMs) < 180) {
            val delta = random.nextInt(220, 420)
            val nudged = if (previousEntryDelayMs > 1_400) {
                previousEntryDelayMs - delta
            } else {
                previousEntryDelayMs + delta
            }
            entryDelay = nudged.coerceIn(680, 2_150)
        }
        val charDelay = gaussianInt(min = 95, max = 160, random = random)
        val preClickPause = gaussianInt(min = 290, max = 640, random = random)
        val jitter = random.nextInt(4, 10)
        return HumanBetTimingPlan(
            entryDelayMs = entryDelay,
            charDelayMs = charDelay,
            preClickPauseMs = preClickPause,
            tapJitterNorm = jitter
        )
    }

    internal fun gaussianInt(min: Int, max: Int, random: Random = Random.Default): Int {
        if (max <= min) return min
        val u1 = random.nextDouble().coerceAtLeast(1e-6)
        val u2 = random.nextDouble()
        val z = sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
        val mean = (min + max) / 2.0
        val stdDev = (max - min) / 6.0
        return (mean + z * stdDev).roundToInt().coerceIn(min, max)
    }
}
