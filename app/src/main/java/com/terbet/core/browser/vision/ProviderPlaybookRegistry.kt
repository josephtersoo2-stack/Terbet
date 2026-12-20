package com.terbet.core.browser.vision

/**
 * Navigation strategies that can be composed per sportsbook environment.
 */
enum class LobbyNavStrategy(
    val shortLabel: String,
    val title: String,
    val description: String,
    val costTag: String
) {
    CALIBRATED_SEARCH_FIRST_RESULT(
        shortLabel = "Search",
        title = "Calibrated Search + First Result",
        description = "Taps your saved Search Box, types exact game name, and taps First Result",
        costTag = "$0 Fast"
    ),
    CALIBRATED_DIRECT_SPOT(
        shortLabel = "Direct Spot",
        title = "Calibrated Direct Game Spot",
        description = "Taps a saved game tile directly on the lobby screen",
        costTag = "$0 Instant"
    ),
    DOM_NAVIGATOR(
        shortLabel = "DOM Auto",
        title = "DOM Auto-Navigator",
        description = "Scans page elements & Crash category menu automatically",
        costTag = "$0 Auto"
    ),
    GEMINI_VISION(
        shortLabel = "AI Vision",
        title = "Gemini AI Vision",
        description = "Captures live screen & uses Gemini multimodal AI to find the game",
        costTag = "Cloud AI"
    )
}

/**
 * A known crash game on a sportsbook provider with its canonical ID and exact search query string.
 */
data class CrashGameEntry(
    val gameId: String,
    val displayName: String,
    val exactSearchQuery: String = displayName,
    val group: String = "Crash",
    val category: String = "Aviation & Space",
    val providers: Set<String> = setOf("FOOTBALL_COM")
) {
    fun belongsToProvider(providerId: String): Boolean {
        val norm = providerId.trim().uppercase()
        return norm.isBlank() || norm == "ALL" || norm in providers
    }
}

/**
 * Environment-aware playbook describing how TerBet navigates a specific sportsbook website.
 */
data class ProviderPlaybook(
    val providerId: String,
    val displayName: String,
    val environmentBadge: String,
    val supportsSearchFlow: Boolean,
    val supportsCategoryMenu: Boolean,
    val orderedStrategies: List<LobbyNavStrategy>,
    val recommendedCalibrationTargets: List<String>,
    val gamesLobbyUrl: String? = null,
    val searchSettleMs: Long = 1_850L
) {
    /**
     * Returns true when [currentUrl] is already on this provider's Games lobby route
     * (e.g. `football.com/ng/games` or `ilotbet.com/casino`), false when sitting on Home or another section.
     */
    fun isOnGamesLobbyUrl(currentUrl: String?): Boolean {
        val target = gamesLobbyUrl?.trim()?.lowercase() ?: return true
        val live = currentUrl?.trim()?.lowercase().orEmpty()
        if (live.isBlank()) return false
        return when (providerId.uppercase()) {
            "FOOTBALL_COM" -> live.contains("football.com") && live.contains("/games")
            "SPORTYBET" -> live.contains("sportybet.com") && live.contains("/games")
            "ILOTBET" -> (live.contains("ilotbet.com") || live.contains("ilot.ng")) &&
                (live.contains("/casino") || live.contains("/games") || live.contains("/crash"))
            "BC_GAME" -> live.contains("bc.game") && live.contains("/game/crash")
            else -> live.startsWith(target.substringBefore("?"))
        }
    }
}

/**
 * Central registry of:
 * 1. All Football.com Crash Games (66 exact search titles) and all 22 iLotBet Crash Games, categorized cleanly.
 * 2. Environment-aware per-provider navigation playbooks (resolved from live URL host + providerId).
 */
object ProviderPlaybookRegistry {

    const val ANCHOR_SEARCH_BOX = "SEARCH_BOX"
    const val ANCHOR_SEARCH_FIRST_RESULT = "SEARCH_FIRST_RESULT"
    const val ANCHOR_CRASH_MENU = "CRASH_MENU"

    const val CATEGORY_AVIATION_SPACE = "Aviation & Space"
    const val CATEGORY_CHICKEN_ANIMAL = "Chicken & Animal"
    const val CATEGORY_ACTION_ROBBERY = "Action & Robbery"
    const val CATEGORY_SPORTS_SPECIALTY = "Sports & Specialty"

    val ALL_CATEGORIES: List<String> = listOf(
        CATEGORY_AVIATION_SPACE,
        CATEGORY_CHICKEN_ANIMAL,
        CATEGORY_ACTION_ROBBERY,
        CATEGORY_SPORTS_SPECIALTY
    )

    val DEFAULT_SELECTED_CRASH_GAMES: List<String> = listOf(
        "AVIATOR",
        "SUPER_HERO",
        "SUPER_JET"
    )

    /**
     * Complete 66-game Football.com Crash lobby catalog with exact search query strings.
     * Shared titles carry multi-provider tags so iLotBet filters include all 22 games without duplicate IDs.
     */
    val FOOTBALL_COM_CRASH_GAMES: List<CrashGameEntry> = listOf(
        // Featured & Top Row
        CrashGameEntry("AVIATOR", "Aviator", "Aviator", "Featured", CATEGORY_AVIATION_SPACE, setOf("FOOTBALL_COM", "ILOTBET")),
        CrashGameEntry("SUPER_HERO", "Super Hero", "Super Hero", "Featured"),
        CrashGameEntry("SUPER_JET", "Super Jet", "Super Jet", "Featured"),
        CrashGameEntry("RUSH", "Rush", "Rush", "Featured"),
        CrashGameEntry("FOREST_OF_FEAR", "Forest of Fear", "Forest of Fear", "Featured"),
        CrashGameEntry("ASTRO_X", "Astro X", "Astro X", "Featured"),
        CrashGameEntry("SKY_LEGENDS", "Sky Legends", "Sky Legends", "Featured"),
        CrashGameEntry("ULTRA_DRIVE", "Ultra Drive", "Ultra Drive", "Featured"),
        CrashGameEntry("TURBO_KICK", "Turbo Kick", "Turbo Kick", "Featured"),
        CrashGameEntry("JET_GOLF", "Jet Golf", "Jet Golf", "Featured"),
        CrashGameEntry("LALIGA_KICK", "LaLiga Kick", "LaLiga Kick", "Featured"),
        CrashGameEntry("LALIGA_SKILLS", "LaLiga Skills", "LaLiga Skills", "Featured"),
        CrashGameEntry("ULTRA_SPEED", "Ultra Speed", "Ultra Speed", "Featured"),
        CrashGameEntry("CRAZY_RIDER", "Crazy Rider", "Crazy Rider", "Featured"),
        CrashGameEntry("JUNGLE_RUN", "Jungle Run", "Jungle Run", "Featured"),

        // Classic & Arcade Crash
        CrashGameEntry("RALLY_RUSH", "Rally Rush", "Rally Rush", "Classic"),
        CrashGameEntry("ULTRA_GLIDE", "Ultra Glide", "Ultra Glide", "Classic"),
        CrashGameEntry("POCKET_ROCKETS", "Pocket Rockets", "Pocket Rockets", "Classic"),
        CrashGameEntry("SUPER_SUB", "Super Sub", "Super Sub", "Classic"),
        CrashGameEntry("SUPER_WOMAN", "Super Woman", "Super Woman", "Classic"),
        CrashGameEntry("GALAXY_GO", "Galaxy Go", "Galaxy Go", "Classic"),
        CrashGameEntry("FOOTY_SKILLS", "Footy Skills", "Footy Skills", "Classic"),
        CrashGameEntry("1_PUNCH", "1 Punch", "1 Punch", "Classic"),
        CrashGameEntry("CLIMB_EXTREME", "Climb Extreme", "Climb Extreme", "Classic"),
        CrashGameEntry("PING_PONG", "Ping Pong", "Ping Pong", "Classic"),
        CrashGameEntry("THE_SPECIAL_ONE", "The Special One", "The Special One", "Classic"),
        CrashGameEntry("HIGH_FLYER", "High Flyer", "High Flyer", "Classic"),
        CrashGameEntry("AVIATRIX", "Aviatrix", "Aviatrix", "Classic"),
        CrashGameEntry("SPACEMAN", "Spaceman", "Spaceman", "Classic", CATEGORY_AVIATION_SPACE, setOf("FOOTBALL_COM", "ILOTBET")),
        CrashGameEntry("CRASH_X", "Crash X", "Crash X", "Classic", CATEGORY_AVIATION_SPACE, setOf("FOOTBALL_COM", "ILOTBET")),

        // Deluxe & Instant Crash
        CrashGameEntry("SKYWARD_DELUXE", "Skyward Deluxe", "Skyward Deluxe", "Deluxe"),
        CrashGameEntry("AERO", "Aero", "Aero", "Deluxe", CATEGORY_AVIATION_SPACE, setOf("FOOTBALL_COM", "ILOTBET")),
        CrashGameEntry("BALLOON", "Balloon", "Balloon", "Deluxe"),
        CrashGameEntry("BIG_BASS_CRASH", "Big Bass Crash", "Big Bass Crash", "Deluxe"),
        CrashGameEntry("PIPA_CRASH", "Pipa Crash", "Pipa Crash", "Deluxe"),
        CrashGameEntry("DEEP_RUSH", "Deep Rush", "Deep Rush", "Deluxe"),
        CrashGameEntry("LIMBO_RIDER", "Limbo Rider", "Limbo Rider", "Deluxe"),
        CrashGameEntry("CRASH_X_FOOTBALL_EDITION", "Crash X Football Edition", "Crash X Football Edition", "Deluxe"),
        CrashGameEntry("STOCK_MARKET_LIVE", "Stock Market Live", "Stock Market Live", "Deluxe"),
        CrashGameEntry("CHICKY_CHOICE", "Chicky Choice", "Chicky Choice", "Deluxe"),
        CrashGameEntry("FIRE_CRASH", "Fire Crash", "Fire Crash", "Deluxe"),
        CrashGameEntry("BANK_RUN", "Bank Run", "Bank Run", "Deluxe"),
        CrashGameEntry("BOOM_BALL_JUGGLE", "Boom Ball Juggle", "Boom Ball Juggle", "Deluxe"),
        CrashGameEntry("DANFO_CRASH", "Danfo Crash", "Danfo Crash", "Deluxe"),
        CrashGameEntry("JET_ESCAPE", "Jet Escape", "Jet Escape", "Deluxe"),

        // Action & New Crash
        CrashGameEntry("JEWEL_CLICKER", "Jewel Clicker", "Jewel Clicker", "Action"),
        CrashGameEntry("CRASH_SQUAD", "Crash Squad", "Crash Squad", "Action"),
        CrashGameEntry("PENGUIN_RUSH", "Penguin Rush", "Penguin Rush", "Action"),
        CrashGameEntry("TRADER", "Trader", "Trader", "Action"),
        CrashGameEntry("SUPER_HERO_INSTANT", "Super Hero Instant", "Super Hero Instant", "Action"),
        CrashGameEntry("CHICKEN_ROUTE", "Chicken Route", "Chicken Route", "Action"),
        CrashGameEntry("SUPER_BIRDS", "Super Birds", "Super Birds", "Action"),
        CrashGameEntry("SUPER_CARS", "Super Cars", "Super Cars", "Action"),
        CrashGameEntry("PILOT_CHICKEN", "Pilot Chicken", "Pilot Chicken", "Action", CATEGORY_CHICKEN_ANIMAL, setOf("FOOTBALL_COM", "ILOTBET")),
        CrashGameEntry("JOLLOF_KO", "Jollof KO", "Jollof KO", "Action"),
        CrashGameEntry("STREET_FOOTBALL", "Street Football", "Street Football", "Action"),
        CrashGameEntry("CHICKEN_GOAL", "Chicken Goal", "Chicken Goal", "Action"),
        CrashGameEntry("ULTRA_HERO", "Ultra Hero", "Ultra Hero", "Action"),
        CrashGameEntry("ULTRA_JET", "Ultra Jet", "Ultra Jet", "Action"),
        CrashGameEntry("SUPER_SAFARI", "Super Safari", "Super Safari", "Action"),
        CrashGameEntry("TUG_OF_WAR", "Tug of War", "Tug of War", "Action"),
        CrashGameEntry("CHICKEN_PIRATE_ROUTE", "Chicken Pirate Route", "Chicken Pirate Route", "Action"),
        CrashGameEntry("CRIME_WAVE_MIAMI", "Crime Wave Miami", "Crime Wave Miami", "Action"),
        CrashGameEntry("RODEO", "Rodeo", "Rodeo", "Action"),
        CrashGameEntry("SIGNAL_LOST", "Signal Lost", "Signal Lost", "Action"),
        CrashGameEntry("ZOMBIE_MANOR", "Zombie Manor", "Zombie Manor", "Action")
    )

    /**
     * 17 iLotBet-exclusive Crash games (paired with the 5 shared titles above for all 22 games in iLotBet Casino > Crash).
     */
    val ILOTBET_EXCLUSIVE_CRASH_GAMES: List<CrashGameEntry> = listOf(
        // Aviation & Space
        CrashGameEntry("BEST_AVIATOR", "Best Aviator", "Best Aviator", "Featured", CATEGORY_AVIATION_SPACE, setOf("ILOTBET")),
        CrashGameEntry("SKYROCKET_CRASH", "Skyrocket Crash", "Skyrocket Crash", "Featured", CATEGORY_AVIATION_SPACE, setOf("ILOTBET")),
        CrashGameEntry("NAVIGATOR", "Navigator", "Navigator", "Classic", CATEGORY_AVIATION_SPACE, setOf("ILOTBET")),
        CrashGameEntry("CASH_GALAXY", "Cash Galaxy", "Cash Galaxy", "Classic", CATEGORY_AVIATION_SPACE, setOf("ILOTBET")),

        // Chicken & Animal
        CrashGameEntry("CHICKEN_RUNNER", "Chicken Runner", "Chicken Runner", "Action", CATEGORY_CHICKEN_ANIMAL, setOf("ILOTBET")),
        CrashGameEntry("CASH_RABBIT", "Cash Rabbit", "Cash Rabbit", "Action", CATEGORY_CHICKEN_ANIMAL, setOf("ILOTBET")),
        CrashGameEntry("QUACKINATOR", "Quackinator", "Quackinator", "Deluxe", CATEGORY_CHICKEN_ANIMAL, setOf("ILOTBET")),
        CrashGameEntry("UNHOOKED", "Unhooked!", "Unhooked!", "Deluxe", CATEGORY_CHICKEN_ANIMAL, setOf("ILOTBET")),

        // Action & Robbery
        CrashGameEntry("CASH_BANDITS", "Cash Bandits", "Cash Bandits", "Featured", CATEGORY_ACTION_ROBBERY, setOf("ILOTBET")),
        CrashGameEntry("BEAT_BANK", "Beat Bank", "Beat Bank", "Deluxe", CATEGORY_ACTION_ROBBERY, setOf("ILOTBET")),
        CrashGameEntry("IRON_FRONT_CRX", "Iron Front CRX", "Iron Front CRX", "Action", CATEGORY_ACTION_ROBBERY, setOf("ILOTBET")),
        CrashGameEntry("AFRO_HERO", "Afro Hero", "Afro Hero", "Featured", CATEGORY_ACTION_ROBBERY, setOf("ILOTBET")),

        // Sports & Specialty
        CrashGameEntry("CASH_GOAL", "Cash Goal", "Cash Goal", "Featured", CATEGORY_SPORTS_SPECIALTY, setOf("ILOTBET")),
        CrashGameEntry("PENALTY_FROM_THE_STREETS", "Penalty from the Streets", "Penalty from the Streets", "Action", CATEGORY_SPORTS_SPECIALTY, setOf("ILOTBET")),
        CrashGameEntry("ASCOT_GOLD", "Ascot Gold", "Ascot Gold", "Classic", CATEGORY_SPORTS_SPECIALTY, setOf("ILOTBET")),
        CrashGameEntry("GOLD_CRAFT", "Gold Craft", "Gold Craft", "Deluxe", CATEGORY_SPORTS_SPECIALTY, setOf("ILOTBET")),
        CrashGameEntry("BEST_STOCKS", "Best Stocks", "Best Stocks", "Deluxe", CATEGORY_SPORTS_SPECIALTY, setOf("ILOTBET"))
    )

    private val UNIVERSAL_EXTRA_CRASH_GAMES: List<CrashGameEntry> = listOf(
        CrashGameEntry("CRASH", "Crash", "Crash", "Featured", CATEGORY_AVIATION_SPACE, setOf("BC_GAME")),
        CrashGameEntry("JETX", "JetX", "JetX", "Classic", CATEGORY_AVIATION_SPACE, setOf("SPORTYBET", "BET9JA", "BC_GAME")),
        CrashGameEntry("SPACE_XY", "Space XY", "Space XY", "Classic", CATEGORY_AVIATION_SPACE, setOf("SPORTYBET", "BET9JA", "BC_GAME"))
    )

    /**
     * All 22 iLotBet Casino > Crash games (shared + exclusive), ordered by category/popularity.
     */
    val ILOTBET_CRASH_GAMES: List<CrashGameEntry> =
        (ILOTBET_EXCLUSIVE_CRASH_GAMES + FOOTBALL_COM_CRASH_GAMES.filter { "ILOTBET" in it.providers })
            .distinctBy { it.gameId }
            .sortedWith(compareBy({ ALL_CATEGORIES.indexOf(it.category).takeIf { i -> i >= 0 } ?: 99 }, { it.displayName }))

    val ALL_KNOWN_CRASH_GAMES: List<CrashGameEntry> =
        (FOOTBALL_COM_CRASH_GAMES + ILOTBET_EXCLUSIVE_CRASH_GAMES + UNIVERSAL_EXTRA_CRASH_GAMES)
            .distinctBy { it.gameId }

    private val catalogById: Map<String, CrashGameEntry> =
        ALL_KNOWN_CRASH_GAMES.associateBy { it.gameId }

    private val catalogByLowerName: Map<String, CrashGameEntry> =
        ALL_KNOWN_CRASH_GAMES.associateBy { it.displayName.lowercase() }

    private val footballComPlaybook = ProviderPlaybook(
        providerId = "FOOTBALL_COM",
        displayName = "Football.com",
        environmentBadge = "Football.com • Search Playbook",
        supportsSearchFlow = true,
        supportsCategoryMenu = true,
        orderedStrategies = listOf(
            LobbyNavStrategy.CALIBRATED_SEARCH_FIRST_RESULT,
            LobbyNavStrategy.CALIBRATED_DIRECT_SPOT,
            LobbyNavStrategy.DOM_NAVIGATOR,
            LobbyNavStrategy.GEMINI_VISION
        ),
        recommendedCalibrationTargets = listOf(
            ANCHOR_SEARCH_BOX,
            ANCHOR_SEARCH_FIRST_RESULT,
            "AVIATOR",
            "SUPER_HERO",
            "SUPER_JET",
            ANCHOR_CRASH_MENU
        ),
        gamesLobbyUrl = "https://www.football.com/ng/games",
        searchSettleMs = 1_850L
    )

    private val sportyBetPlaybook = ProviderPlaybook(
        providerId = "SPORTYBET",
        displayName = "SportyBet",
        environmentBadge = "SportyBet • Search / Direct Playbook",
        supportsSearchFlow = true,
        supportsCategoryMenu = true,
        orderedStrategies = listOf(
            LobbyNavStrategy.CALIBRATED_SEARCH_FIRST_RESULT,
            LobbyNavStrategy.CALIBRATED_DIRECT_SPOT,
            LobbyNavStrategy.DOM_NAVIGATOR,
            LobbyNavStrategy.GEMINI_VISION
        ),
        recommendedCalibrationTargets = listOf(
            ANCHOR_SEARCH_BOX,
            ANCHOR_SEARCH_FIRST_RESULT,
            "AVIATOR",
            "SUPER_HERO",
            ANCHOR_CRASH_MENU
        ),
        gamesLobbyUrl = "https://www.sportybet.com/ng/games",
        searchSettleMs = 1_850L
    )

    private val bet9jaPlaybook = ProviderPlaybook(
        providerId = "BET9JA",
        displayName = "Bet9ja",
        environmentBadge = "Bet9ja • Direct / Menu Playbook",
        supportsSearchFlow = false,
        supportsCategoryMenu = true,
        orderedStrategies = listOf(
            LobbyNavStrategy.CALIBRATED_DIRECT_SPOT,
            LobbyNavStrategy.DOM_NAVIGATOR,
            LobbyNavStrategy.GEMINI_VISION
        ),
        recommendedCalibrationTargets = listOf(
            "AVIATOR",
            "SUPER_HERO",
            "SUPER_JET",
            ANCHOR_CRASH_MENU
        ),
        gamesLobbyUrl = "https://casino.bet9ja.com/"
    )

    private val ilotBetPlaybook = ProviderPlaybook(
        providerId = "ILOTBET",
        displayName = "iLotBet",
        environmentBadge = "iLotBet • Casino / Crash Playbook",
        supportsSearchFlow = true,
        supportsCategoryMenu = true,
        orderedStrategies = listOf(
            LobbyNavStrategy.DOM_NAVIGATOR,
            LobbyNavStrategy.CALIBRATED_DIRECT_SPOT,
            LobbyNavStrategy.CALIBRATED_SEARCH_FIRST_RESULT,
            LobbyNavStrategy.GEMINI_VISION
        ),
        recommendedCalibrationTargets = listOf(
            "BEST_AVIATOR",
            "AVIATOR",
            "AERO",
            "CRASH_X",
            "SPACEMAN",
            ANCHOR_CRASH_MENU
        ),
        gamesLobbyUrl = "https://www.ilotbet.com/casino",
        searchSettleMs = 2_000L
    )

    private val bcGamePlaybook = ProviderPlaybook(
        providerId = "BC_GAME",
        displayName = "BC.Game",
        environmentBadge = "BC.Game • Crash Direct Playbook",
        supportsSearchFlow = false,
        supportsCategoryMenu = false,
        orderedStrategies = listOf(
            LobbyNavStrategy.CALIBRATED_DIRECT_SPOT,
            LobbyNavStrategy.DOM_NAVIGATOR,
            LobbyNavStrategy.GEMINI_VISION
        ),
        recommendedCalibrationTargets = listOf(
            "CRASH",
            "AVIATOR",
            "SPACE_XY"
        ),
        gamesLobbyUrl = "https://bc.game/game/crash",
        searchSettleMs = 1_800L
    )

    /**
     * Resolves the active navigation playbook using the live URL host first (so TerBet always
     * adapts to the actual site loaded in GeckoView), falling back to [providerId], and applying
     * any user-configured primary/fallback strategy overrides for that provider.
     */
    fun resolvePlaybook(
        providerId: String,
        currentUrl: String? = null,
        customOrderOverrides: Map<String, List<LobbyNavStrategy>> = emptyMap()
    ): ProviderPlaybook {
        val urlLower = currentUrl.orEmpty().lowercase()
        val idUpper = providerId.trim().uppercase()

        val base = when {
            urlLower.contains("football.com") -> footballComPlaybook
            urlLower.contains("sportybet.com") -> sportyBetPlaybook
            urlLower.contains("bet9ja.com") -> bet9jaPlaybook
            urlLower.contains("ilotbet.com") || urlLower.contains("ilot.ng") -> ilotBetPlaybook
            urlLower.contains("bc.game") -> bcGamePlaybook
            idUpper == "FOOTBALL_COM" -> footballComPlaybook
            idUpper == "SPORTYBET" -> sportyBetPlaybook
            idUpper == "BET9JA" -> bet9jaPlaybook
            idUpper == "ILOTBET" -> ilotBetPlaybook
            idUpper == "BC_GAME" -> bcGamePlaybook
            else -> {
                val cleanName = providerId
                    .removePrefix("CUSTOM_")
                    .replace('_', ' ')
                    .lowercase()
                    .split(" ")
                    .filter { it.isNotBlank() }
                    .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
                    .ifBlank { "Custom Site" }
                ProviderPlaybook(
                    providerId = idUpper.ifBlank { "CUSTOM" },
                    displayName = cleanName,
                    environmentBadge = "$cleanName • Direct / Vision Playbook",
                    supportsSearchFlow = false,
                    supportsCategoryMenu = true,
                    orderedStrategies = listOf(
                        LobbyNavStrategy.CALIBRATED_DIRECT_SPOT,
                        LobbyNavStrategy.DOM_NAVIGATOR,
                        LobbyNavStrategy.GEMINI_VISION
                    ),
                    recommendedCalibrationTargets = listOf(
                        "AVIATOR",
                        "SUPER_HERO",
                        "SUPER_JET",
                        ANCHOR_CRASH_MENU
                    )
                )
            }
        }

        val customOrder = customOrderOverrides[base.providerId]
            ?: customOrderOverrides[idUpper]
        if (customOrder.isNullOrEmpty()) return base

        val sanitized = customOrder.distinct()
        val chainPreview = sanitized.joinToString(" → ") { it.shortLabel }
        val supportsSearch = LobbyNavStrategy.CALIBRATED_SEARCH_FIRST_RESULT in sanitized
        val nextTargets = if (supportsSearch) {
            (listOf(ANCHOR_SEARCH_BOX, ANCHOR_SEARCH_FIRST_RESULT) + base.recommendedCalibrationTargets).distinct()
        } else {
            base.recommendedCalibrationTargets
        }
        return base.copy(
            orderedStrategies = sanitized,
            supportsSearchFlow = supportsSearch,
            recommendedCalibrationTargets = nextTargets,
            environmentBadge = "${base.displayName} • $chainPreview"
        )
    }

    fun defaultStrategiesFor(providerId: String): List<LobbyNavStrategy> =
        resolvePlaybook(providerId, currentUrl = null, customOrderOverrides = emptyMap()).orderedStrategies

    fun encodeNavOrderOverrides(overrides: Map<String, List<LobbyNavStrategy>>): String {
        if (overrides.isEmpty()) return ""
        return overrides.entries
            .mapNotNull { (prov, list) ->
                val cleanProv = prov.trim().uppercase()
                val cleanList = list.distinct()
                if (cleanProv.isBlank() || cleanList.isEmpty()) null
                else "$cleanProv=${cleanList.joinToString(",") { it.name }}"
            }
            .joinToString(";")
    }

    fun decodeNavOrderOverrides(raw: String?): Map<String, List<LobbyNavStrategy>> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = linkedMapOf<String, List<LobbyNavStrategy>>()
        raw.split(";").forEach { entry ->
            val idx = entry.indexOf('=')
            if (idx <= 0) return@forEach
            val prov = entry.substring(0, idx).trim().uppercase()
            val strategies = entry.substring(idx + 1)
                .split(",")
                .mapNotNull { token ->
                    val cleaned = token.trim()
                    if (cleaned.isEmpty()) null else runCatching { LobbyNavStrategy.valueOf(cleaned) }.getOrNull()
                }
                .distinct()
            if (prov.isNotBlank() && strategies.isNotEmpty()) {
                result[prov] = strategies
            }
        }
        return result
    }

    fun normalizeGameId(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "AVIATOR"
        catalogByLowerName[trimmed.lowercase()]?.let { return it.gameId }
        val normalized = trimmed
            .uppercase()
            .replace(Regex("[^A-Z0-9]+"), "_")
            .trim('_')
        return normalized.ifBlank { "AVIATOR" }
    }

    fun findGame(idOrName: String): CrashGameEntry? {
        val trimmed = idOrName.trim()
        if (trimmed.isEmpty()) return null
        catalogByLowerName[trimmed.lowercase()]?.let { return it }
        val normalized = trimmed
            .uppercase()
            .replace(Regex("[^A-Z0-9]+"), "_")
            .trim('_')
        return catalogById[normalized]
    }

    /**
     * Returns the exact string TerBet should type into Football.com's search box for a given game ID or title.
     */
    fun resolveExactSearchQuery(idOrName: String): String {
        findGame(idOrName)?.let { return it.exactSearchQuery }
        val trimmed = idOrName.trim()
        if (trimmed.isEmpty()) return "Aviator"
        // If caller passed a clean human-typed title (contains spaces or mixed case), preserve it
        if (!trimmed.contains('_') && trimmed.any { it.isLowerCase() }) {
            return trimmed
        }
        return trimmed
            .replace('_', ' ')
            .lowercase()
            .split(" ")
            .filter { it.isNotBlank() }
            .joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }
            .ifBlank { "Aviator" }
    }

    fun resolveDisplayName(idOrName: String): String =
        findGame(idOrName)?.displayName ?: resolveExactSearchQuery(idOrName)

    /**
     * Returns the full crash game catalog ordered for the given provider, putting the user's
     * active/recommended games first while keeping all catalog titles searchable.
     */
    fun gamesForProvider(providerId: String, priorityGameIds: List<String> = emptyList()): List<CrashGameEntry> {
        val playbook = resolvePlaybook(providerId)
        val recommendedIds = (priorityGameIds + playbook.recommendedCalibrationTargets)
            .map { normalizeGameId(it) }
            .filterNot { isSearchAnchorKey(it) || it == ANCHOR_CRASH_MENU || it == "LOBBY" }
            .distinct()
        val recommendedEntries = recommendedIds.map { id ->
            catalogById[id] ?: CrashGameEntry(id, resolveDisplayName(id), resolveExactSearchQuery(id), "Featured")
        }
        val recommendedSet = recommendedEntries.map { it.gameId }.toSet()
        val providerCatalog = when (playbook.providerId) {
            "ILOTBET" -> ILOTBET_CRASH_GAMES + ALL_KNOWN_CRASH_GAMES.filterNot { "ILOTBET" in it.providers }
            "FOOTBALL_COM" -> FOOTBALL_COM_CRASH_GAMES + ALL_KNOWN_CRASH_GAMES.filterNot { "FOOTBALL_COM" in it.providers }
            else -> ALL_KNOWN_CRASH_GAMES
        }
        return recommendedEntries + providerCatalog.filterNot { it.gameId in recommendedSet }
    }

    /**
     * Automatically identifies a crash game from a live iframe URL, page URL, or DOM header title.
     * Checks specific/longer names (e.g. "Best Aviator") BEFORE generic tokens like "aviator" or "spribe".
     * Returns null when the signals only describe a generic sportsbook lobby page.
     */
    fun detectCrashGameFromHints(
        iframeUrl: String? = null,
        pageUrl: String? = null,
        domTitle: String? = null
    ): CrashGameEntry? {
        val rawCombinedUrl = listOfNotNull(iframeUrl, pageUrl)
            .joinToString(" ")
        val decodedCombinedUrl = runCatching {
            java.net.URLDecoder.decode(rawCombinedUrl.replace("+", " "), "UTF-8")
        }.getOrDefault(rawCombinedUrl).lowercase()
        val normalizedUrl = decodedCombinedUrl.replace(Regex("[^a-z0-9]+"), " ")
        val compactUrl = decodedCombinedUrl.replace(Regex("[^a-z0-9]+"), "")
        val urlExplicitlySaysBestAviator =
            compactUrl.contains("bestaviator") || normalizedUrl.contains("best aviator")
        val isBcGameCrashUrl =
            decodedCombinedUrl.contains("bc.game") && decodedCombinedUrl.contains("/game/crash")
        if (isBcGameCrashUrl) {
            return catalogById["CRASH"]
        }

        // 1. Direct DOM title match (e.g. header bar displaying "Best Aviator", "Spribe Aviator", "Aviator", or "Super Hero")
        val cleanTitle = domTitle?.trim().orEmpty()
        if (cleanTitle.isNotEmpty() && !isGenericLobbyTitle(cleanTitle)) {
            val lowerTitle = cleanTitle.lowercase()
            val compactTitle = lowerTitle.replace(Regex("[^a-z0-9]+"), "")

            if (compactTitle.contains("bestaviator") || lowerTitle.contains("best aviator")) {
                return catalogById["BEST_AVIATOR"]
            }
            if (lowerTitle == "spribe aviator" || compactTitle.contains("spribeaviator")) {
                return if (urlExplicitlySaysBestAviator) {
                    catalogById["BEST_AVIATOR"]
                } else {
                    catalogById["AVIATOR"]
                }
            }

            val directMatch = findGame(cleanTitle)
                ?: sortedCatalogByNameLength.firstOrNull { entry ->
                    val entryLower = entry.displayName.lowercase()
                    val entryCompact = entryLower.replace(Regex("[^a-z0-9]+"), "")
                    lowerTitle == entryLower ||
                        Regex("\\b${Regex.escape(entryLower)}\\b").containsMatchIn(lowerTitle) ||
                        (entryCompact.length >= 6 && compactTitle.contains(entryCompact))
                }
            if (directMatch != null) {
                // Never let a generic "Aviator" DOM fallback mask an explicit Best Aviator URL
                if (directMatch.gameId == "AVIATOR" && urlExplicitlySaysBestAviator) {
                    return catalogById["BEST_AVIATOR"]
                }
                return directMatch
            }
        }

        // 2. Live iframe / game URL slug inspection
        if (decodedCombinedUrl.isNotBlank()) {
            // Check explicit specific compound game names first so "best-aviator" never collapses to "aviator"
            if (urlExplicitlySaysBestAviator) {
                return catalogById["BEST_AVIATOR"]
            }
            if (compactUrl.contains("skyrocketcrash") || normalizedUrl.contains("skyrocket crash")) {
                return catalogById["SKYROCKET_CRASH"]
            }
            if (compactUrl.contains("penaltyfromthestreets") || normalizedUrl.contains("penalty from the streets")) {
                return catalogById["PENALTY_FROM_THE_STREETS"]
            }
            sortedCatalogByNameLength.firstOrNull { entry ->
                val slugSpaces = entry.displayName.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
                val slugCompact = slugSpaces.replace(" ", "")
                slugCompact.length >= 4 && (
                    Regex("\\b${Regex.escape(slugSpaces)}\\b").containsMatchIn(normalizedUrl) ||
                        compactUrl.contains(slugCompact)
                    )
            }?.let { return it }

            // Generic engine/provider fallback tokens
            if (decodedCombinedUrl.contains("spribe") || decodedCombinedUrl.contains("aviator")) {
                return catalogById["AVIATOR"]
            }
            if (decodedCombinedUrl.contains("jetx") || decodedCombinedUrl.contains("jet-x") || decodedCombinedUrl.contains("smartsoft")) {
                return catalogById["JETX"]
            }
            if (decodedCombinedUrl.contains("spacexy") || decodedCombinedUrl.contains("space-xy") || decodedCombinedUrl.contains("bgaming")) {
                return catalogById["SPACE_XY"]
            }
        }

        return null
    }

    private val sortedCatalogByNameLength: List<CrashGameEntry> by lazy {
        ALL_KNOWN_CRASH_GAMES.sortedByDescending { it.displayName.length }
    }

    private fun isGenericLobbyTitle(raw: String): Boolean {
        val lower = raw.trim().lowercase()
        return lower in setOf(
            "football.com", "football.com lobby", "sportybet", "sportybet lobby",
            "bet9ja", "bet9ja lobby", "ilotbet", "ilotbet lobby",
            "lobby", "games", "all games", "crash", "casino", "home"
        ) || lower.endsWith(" lobby")
    }

    fun isSearchAnchorKey(key: String): Boolean {
        val norm = key.trim().uppercase()
        return norm == ANCHOR_SEARCH_BOX ||
            norm == ANCHOR_SEARCH_FIRST_RESULT
    }
}
