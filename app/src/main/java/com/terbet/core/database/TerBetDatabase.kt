package com.terbet.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.terbet.core.model.MoneyMath
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.math.BigDecimal
import java.util.Arrays
import java.util.concurrent.TimeUnit

@Database(
    entities = [
        StrategyEntity::class,
        TargetEntity::class,
        TargetSplitEntity::class,
        BrowserTabEntity::class,
        BotRuntimeStateEntity::class,
        InFlightBetJournalEntity::class,
        BetLedgerEntity::class,
        SportsbookSiteEntity::class,
        OtaSelectorCacheEntity::class,
        DomLobbyFingerprintEntity::class,
        SavedLoginEntity::class,
        OrchestratorConfigEntity::class
    ],
    version = 7,
    exportSchema = false
)
@TypeConverters(TerBetTypeConverters::class)
abstract class TerBetDatabase : RoomDatabase() {
    abstract fun strategyDao(): StrategyDao
    abstract fun targetDao(): TargetDao
    abstract fun workspaceDao(): WorkspaceDao
    abstract fun ledgerDao(): LedgerDao
    abstract fun sportsbookDao(): SportsbookDao
    abstract fun otaSelectorDao(): OtaSelectorDao
    abstract fun domFingerprintDao(): DomLobbyFingerprintDao
    abstract fun savedLoginDao(): SavedLoginDao
    abstract fun orchestratorConfigDao(): OrchestratorConfigDao

    suspend fun recordSettledBetAtomically(
        ledgerEntry: BetLedgerEntity,
        updatedRuntime: BotRuntimeStateEntity,
        pendingBetId: String?,
        resolvedStatus: String,
        targetSplitId: String?,
        nowMs: Long
    ) {
        withTransaction {
            ledgerDao().insertBet(ledgerEntry)
            workspaceDao().upsertRuntimeState(updatedRuntime)
            if (pendingBetId != null) {
                workspaceDao().resolvePendingBet(pendingBetId, resolvedStatus, nowMs)
            }
            if (ledgerEntry.pnl.compareTo(BigDecimal.ZERO) != 0) {
                targetDao().addProfitToSplitAndParent(targetSplitId, ledgerEntry.pnl, nowMs)
            }
        }
    }

    /**
     * Atomically settles one or more panel wagers (including Dual-Panel Hedge) inside a single
     * Room transaction: updates in_flight_bet_journal, inserts immutable bet_ledger rows,
     * checkpoints bot_runtime_state, and updates real profit targets only when splitProfitDelta != null.
     */
    suspend fun settleRoundAtomically(
        resolvedJournals: List<InFlightBetJournalEntity>,
        ledgerEntries: List<BetLedgerEntity>,
        updatedRuntime: BotRuntimeStateEntity,
        targetSplitId: String?,
        splitProfitDelta: BigDecimal?,
        nowMs: Long
    ) {
        withTransaction {
            if (resolvedJournals.isNotEmpty()) {
                workspaceDao().upsertPendingBets(resolvedJournals)
            }
            if (ledgerEntries.isNotEmpty()) {
                ledgerDao().insertAll(ledgerEntries)
            }
            workspaceDao().upsertRuntimeState(updatedRuntime)
            if (splitProfitDelta != null && splitProfitDelta.compareTo(BigDecimal.ZERO) != 0) {
                targetDao().addProfitToSplitAndParent(targetSplitId, splitProfitDelta, nowMs)
            }
        }
    }

    companion object {
        const val DATABASE_NAME = "terbet_vault.db"

        private fun hasColumn(
            db: SupportSQLiteDatabase,
            tableName: String,
            columnName: String
        ): Boolean {
            return runCatching {
                db.query("PRAGMA table_info(`$tableName`)").use { cursor ->
                    val nameIdx = cursor.getColumnIndex("name")
                    if (nameIdx < 0) return false
                    while (cursor.moveToNext()) {
                        if (cursor.getString(nameIdx).equals(columnName, ignoreCase = true)) {
                            return true
                        }
                    }
                    false
                }
            }.getOrDefault(false)
        }

        private fun addColumnIfMissing(
            db: SupportSQLiteDatabase,
            tableName: String,
            columnName: String,
            columnDefinitionSql: String
        ) {
            if (!hasColumn(db, tableName, columnName)) {
                db.execSQL("ALTER TABLE `$tableName` ADD COLUMN `$columnName` $columnDefinitionSql")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "targets", "title", "TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    "DELETE FROM target_splits " +
                        "WHERE id IN ('split_super_hero', 'split_aviator', 'split_spacexy') " +
                        "AND current_amount IN ('0', '0.0', '0.00')"
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "targets", "strategy_id", "TEXT DEFAULT NULL")
                db.execSQL(
                    "DELETE FROM browser_tabs " +
                        "WHERE tab_id IN ('tab_super_hero', 'tab_aviator', 'tab_spacexy') " +
                        "AND tab_id IN (" +
                        "SELECT tab_id FROM bot_runtime_state " +
                        "WHERE is_running = 0 AND deepest_step_reached = 0 " +
                        "AND session_profit IN ('0', '0.0', '0.00')" +
                        ")"
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `dom_lobby_fingerprints` (
                        `provider_id` TEXT NOT NULL,
                        `game_id` TEXT NOT NULL,
                        `lobby_url_pattern` TEXT NOT NULL,
                        `css_selector` TEXT NOT NULL,
                        `text_match` TEXT NOT NULL,
                        `success_count` INTEGER NOT NULL,
                        `last_verified_at` INTEGER NOT NULL,
                        PRIMARY KEY(`provider_id`, `game_id`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `saved_logins` (
                        `id` TEXT NOT NULL,
                        `provider_id` TEXT NOT NULL,
                        `domain` TEXT NOT NULL,
                        `label` TEXT NOT NULL,
                        `username` TEXT NOT NULL,
                        `password_ct` TEXT NOT NULL,
                        `password_iv` TEXT NOT NULL,
                        `updated_at` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_saved_logins_domain` ON `saved_logins` (`domain`)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `idx_saved_logins_domain_user` ON `saved_logins` (`domain`, `username`)"
                )
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "strategies", "progression_mode", "TEXT NOT NULL DEFAULT 'UNIFORM_MULTIPLIER'")
                addColumnIfMissing(db, "strategies", "bet_panel_index", "INTEGER NOT NULL DEFAULT 1")
                addColumnIfMissing(db, "strategies", "cold_pause_enabled", "INTEGER NOT NULL DEFAULT 1")
                addColumnIfMissing(db, "strategies", "cold_pause_after_step", "INTEGER NOT NULL DEFAULT 3")
                addColumnIfMissing(db, "strategies", "max_single_bet_cap", "REAL NOT NULL DEFAULT 15000.0")
                addColumnIfMissing(db, "strategies", "max_sequence_risk_pct_wallet", "REAL NOT NULL DEFAULT 40.0")
                addColumnIfMissing(db, "strategies", "on_max_step_loss_action", "TEXT NOT NULL DEFAULT 'STOP_AND_ALERT'")

                addColumnIfMissing(db, "targets", "slice_lock_enabled", "INTEGER NOT NULL DEFAULT 1")
                addColumnIfMissing(db, "targets", "rebalance_on_account_stop", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "targets", "session_pacing_enabled", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "targets", "inter_session_cooldown_minutes", "INTEGER NOT NULL DEFAULT 45")

                addColumnIfMissing(db, "target_splits", "reference_wallet", "REAL NOT NULL DEFAULT 50000.0")
                addColumnIfMissing(db, "target_splits", "account_daily_stop_loss", "REAL NOT NULL DEFAULT 18500.0")
                addColumnIfMissing(db, "target_splits", "is_slice_locked", "INTEGER NOT NULL DEFAULT 0")

                addColumnIfMissing(db, "bot_runtime_state", "tab_state", "TEXT NOT NULL DEFAULT 'IDLE'")
                addColumnIfMissing(db, "bot_runtime_state", "cooloff_rounds_remaining", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "bot_runtime_state", "cooloff_until_ms", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "bot_runtime_state", "consecutive_clears", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "bot_runtime_state", "signal_valid_until_round", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "bot_runtime_state", "pending_config_edits_json", "TEXT DEFAULT NULL")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `orchestrator_config` (
                        `id` TEXT NOT NULL,
                        `arbitration_mode` TEXT NOT NULL DEFAULT 'PARALLEL_PER_WALLET',
                        `max_concurrent_active_tabs` INTEGER NOT NULL DEFAULT 3,
                        `deep_ladder_safety_enabled` INTEGER NOT NULL DEFAULT 1,
                        `max_concurrent_deep_ladders` INTEGER NOT NULL DEFAULT 2,
                        `deep_ladder_step_threshold` INTEGER NOT NULL DEFAULT 4,
                        `dispatch_jitter_min_ms` INTEGER NOT NULL DEFAULT 50,
                        `dispatch_jitter_max_ms` INTEGER NOT NULL DEFAULT 150,
                        `signal_expiry_rounds` INTEGER NOT NULL DEFAULT 1,
                        `fleet_daily_profit_target` REAL NOT NULL DEFAULT 5000.0,
                        `fleet_daily_stop_loss` REAL NOT NULL DEFAULT 37000.0,
                        `slice_lock_enabled` INTEGER NOT NULL DEFAULT 1,
                        `rebalance_on_account_stop` INTEGER NOT NULL DEFAULT 0,
                        `session_pacing_enabled` INTEGER NOT NULL DEFAULT 0,
                        `session_pacing_splits_json` TEXT NOT NULL DEFAULT '[{"sessionIndex":1,"targetProfitNgn":1500},{"sessionIndex":2,"targetProfitNgn":1500},{"sessionIndex":3,"targetProfitNgn":2000}]',
                        `inter_session_cooldown_minutes` INTEGER NOT NULL DEFAULT 45,
                        `max_steps_ceiling` INTEGER NOT NULL DEFAULT 6,
                        `max_base_stake` REAL NOT NULL DEFAULT 200.0,
                        `max_account_daily_stop_loss` REAL NOT NULL DEFAULT 18500.0,
                        `max_fleet_daily_stop_loss` REAL NOT NULL DEFAULT 37000.0,
                        `max_single_bet_cap` REAL DEFAULT 15000.0,
                        `synced_to_cloud` INTEGER NOT NULL DEFAULT 0,
                        `updated_at_ms` INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `orchestrator_config` (`id`) VALUES ('default')
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO `sportsbook_sites` (`provider_id`, `display_name`, `base_url`, `logo_key`, `is_custom`, `sort_order`, `is_enabled`)
                    VALUES
                        ('BC_GAME', 'BC.Game', 'https://bc.game/game/crash', 'BC', 0, 0, 1),
                        ('ILOTBET', 'iLotBet', 'https://www.ilotbet.com/casino', 'I', 0, 2, 1)
                    """.trimIndent()
                )
            }
        }

        fun createEncrypted(
            context: Context,
            passphraseBytes: ByteArray
        ): TerBetDatabase {
            runCatching { System.loadLibrary("sqlcipher") }
            val appContext = context.applicationContext
            val passphraseCopy = passphraseBytes.copyOf()
            ensureVaultReadableOrReset(appContext, passphraseCopy)

            val selfHealingFactory = SelfHealingSqlCipherFactory(
                context = appContext,
                passphraseCopy = passphraseCopy
            )
            return Room.databaseBuilder(
                appContext,
                TerBetDatabase::class.java,
                DATABASE_NAME
            )
                .openHelperFactory(selfHealingFactory)
                .addMigrations(
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7
                )
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
        }

        private fun deleteVaultFiles(context: Context, dbName: String = DATABASE_NAME) {
            runCatching { context.deleteDatabase(dbName) }
            val dbFile = context.getDatabasePath(dbName)
            listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
                runCatching {
                    java.io.File("${dbFile.absolutePath}$suffix").delete()
                }
            }
        }

        /**
         * Probes an existing terbet_vault.db file before Room opens it. If the file cannot be
         * decrypted with the current Keystore passphrase (for example after a key mismatch or
         * corrupted file), removes the unreadable database and WAL sidecars so Room can recreate
         * a clean Keystore-encrypted vault and re-seed defaults.
         */
        private fun ensureVaultReadableOrReset(context: Context, passphraseBytes: ByteArray) {
            val dbFile = context.getDatabasePath(DATABASE_NAME)
            if (!dbFile.exists() || dbFile.length() == 0L) return

            val readable = try {
                val probe = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
                    dbFile.absolutePath,
                    passphraseBytes.copyOf(),
                    null,
                    net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE,
                    null
                )
                probe.use { sqlDb ->
                    sqlDb.rawQuery("SELECT COUNT(*) FROM sqlite_schema;", null).use { cursor ->
                        cursor.moveToFirst()
                    }
                }
                true
            } catch (_: Throwable) {
                false
            }

            if (!readable) {
                deleteVaultFiles(context)
            }
        }

        private class SelfHealingSqlCipherFactory(
            private val context: Context,
            private var passphraseCopy: ByteArray
        ) : SupportSQLiteOpenHelper.Factory {
            override fun create(
                configuration: SupportSQLiteOpenHelper.Configuration
            ): SupportSQLiteOpenHelper {
                return SelfHealingSqlCipherHelper(context, configuration, passphraseCopy)
            }
        }

        private class SelfHealingSqlCipherHelper(
            private val context: Context,
            private val configuration: SupportSQLiteOpenHelper.Configuration,
            private val passphraseCopy: ByteArray
        ) : SupportSQLiteOpenHelper {
            private val lock = Any()
            @Volatile
            private var walEnabled: Boolean? = null

            @Volatile
            private var delegate: SupportSQLiteOpenHelper =
                SupportOpenHelperFactory(passphraseCopy.copyOf(), null, false).create(configuration)

            override val databaseName: String?
                get() = delegate.databaseName

            override fun setWriteAheadLoggingEnabled(enabled: Boolean) {
                synchronized(lock) {
                    walEnabled = enabled
                    runCatching { delegate.setWriteAheadLoggingEnabled(enabled) }
                }
            }

            override val writableDatabase: SupportSQLiteDatabase
                get() = openWithSelfHealing { it.writableDatabase }

            override val readableDatabase: SupportSQLiteDatabase
                get() = openWithSelfHealing { it.readableDatabase }

            override fun close() {
                synchronized(lock) {
                    runCatching { delegate.close() }
                }
            }

            private fun openWithSelfHealing(
                accessor: (SupportSQLiteOpenHelper) -> SupportSQLiteDatabase
            ): SupportSQLiteDatabase {
                synchronized(lock) {
                    return try {
                        val db = accessor(delegate)
                        Arrays.fill(passphraseCopy, 0.toByte())
                        db
                    } catch (_: Throwable) {
                        runCatching { delegate.close() }
                        val targetName = configuration.name?.takeIf { it.isNotBlank() } ?: DATABASE_NAME
                        deleteVaultFiles(context, targetName)
                        val rebuilt = SupportOpenHelperFactory(passphraseCopy.copyOf(), null, false)
                            .create(configuration)
                        walEnabled?.let { enabled ->
                            runCatching { rebuilt.setWriteAheadLoggingEnabled(enabled) }
                        }
                        delegate = rebuilt
                        val db = accessor(rebuilt)
                        Arrays.fill(passphraseCopy, 0.toByte())
                        db
                    }
                }
            }
        }

        fun createInMemoryForTest(context: Context): TerBetDatabase {
            return Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                TerBetDatabase::class.java
            )
                .allowMainThreadQueries()
                .build()
        }
    }
}

object TerBetDatabaseSeeder {
    suspend fun seedIfEmpty(db: TerBetDatabase) {
        // Idempotent direct-entry URL upgrade for existing installed v7 databases (no data wipe)
        db.sportsbookDao().upgradeIlotBetBaseUrl()
        db.sportsbookDao().upgradeBcGameBaseUrl()

        if (db.sportsbookDao().count() > 0) return

        val now = System.currentTimeMillis()
        val dayEnd = now + TimeUnit.HOURS.toMillis(12)
        val weekEnd = now + TimeUnit.DAYS.toMillis(5)
        val monthEnd = now + TimeUnit.DAYS.toMillis(20)

        db.withTransaction {
            // 1. Default Sportsbooks (BC.Game, Football.com, iLotBet + SportyBet/Bet9ja)
            db.sportsbookDao().upsertAll(
                listOf(
                    SportsbookSiteEntity(
                        providerId = "BC_GAME",
                        displayName = "BC.Game",
                        baseUrl = "https://bc.game/game/crash",
                        logoKey = "BC",
                        isCustom = 0,
                        sortOrder = 0,
                        isEnabled = 1
                    ),
                    SportsbookSiteEntity(
                        providerId = "FOOTBALL_COM",
                        displayName = "Football.com",
                        baseUrl = "https://www.football.com/ng/games",
                        logoKey = "F",
                        isCustom = 0,
                        sortOrder = 1,
                        isEnabled = 1
                    ),
                    SportsbookSiteEntity(
                        providerId = "ILOTBET",
                        displayName = "iLotBet",
                        baseUrl = "https://www.ilotbet.com/casino",
                        logoKey = "I",
                        isCustom = 0,
                        sortOrder = 2,
                        isEnabled = 1
                    ),
                    SportsbookSiteEntity(
                        providerId = "SPORTYBET",
                        displayName = "SportyBet",
                        baseUrl = "https://www.sportybet.com/ng/games",
                        logoKey = "S",
                        isCustom = 0,
                        sortOrder = 3,
                        isEnabled = 1
                    ),
                    SportsbookSiteEntity(
                        providerId = "BET9JA",
                        displayName = "Bet9ja",
                        baseUrl = "https://casino.bet9ja.com/",
                        logoKey = "B",
                        isCustom = 0,
                        sortOrder = 4,
                        isEnabled = 1
                    )
                )
            )

            // 1b. Seed Multi-Tab Orchestrator & Fleet Risk Config
            db.orchestratorConfigDao().upsert(
                OrchestratorConfigEntity(
                    id = "default",
                    arbitrationMode = "PARALLEL_PER_WALLET",
                    maxConcurrentActiveTabs = 3,
                    deepLadderSafetyEnabled = 1,
                    maxConcurrentDeepLadders = 2,
                    deepLadderStepThreshold = 4,
                    dispatchJitterMinMs = 50,
                    dispatchJitterMaxMs = 150,
                    signalExpiryRounds = 1,
                    fleetDailyProfitTarget = MoneyMath.ngn(5000),
                    fleetDailyStopLoss = MoneyMath.ngn(37000),
                    sliceLockEnabled = 1,
                    rebalanceOnAccountStop = 0,
                    sessionPacingEnabled = 0,
                    interSessionCooldownMinutes = 45,
                    maxStepsCeiling = 6,
                    maxBaseStake = MoneyMath.ngn(200),
                    maxAccountDailyStopLoss = MoneyMath.ngn(18500),
                    maxFleetDailyStopLoss = MoneyMath.ngn(37000),
                    maxSingleBetCap = MoneyMath.ngn(15000),
                    syncedToCloud = 0,
                    updatedAtMs = now
                )
            )

            // 2. Default 8 Strategy Presets (Starting with Triggered Martingale)
            db.strategyDao().upsertAll(
                listOf(
                    StrategyEntity(
                        id = "strat_triggered_martingale",
                        name = "Triggered Martingale",
                        type = "MARTINGALE",
                        targetOdds = MoneyMath.ngn("1.50"),
                        waitBelowOdds = MoneyMath.ngn("1.50"),
                        consecutiveRounds = 3,
                        lossCooldownRounds = 1,
                        skipInstantCrash = 1,
                        baseStake = MoneyMath.ngn(100),
                        lossMultiplier = MoneyMath.ngn("2.20"),
                        maxSteps = 6,
                        panelAssignment = "PANEL_1",
                        takeProfit = MoneyMath.ngn(4000),
                        stopLoss = MoneyMath.ngn(3000),
                        isTemplate = 1,
                        syncedToCloud = 1,
                        updatedAt = now
                    ),
                    StrategyEntity(
                        id = "strat_recovery_ladder",
                        name = "Recovery Ladder",
                        type = "RECOVERY_LADDER",
                        targetOdds = MoneyMath.ngn("1.65"),
                        waitBelowOdds = MoneyMath.ngn("1.40"),
                        consecutiveRounds = 2,
                        lossCooldownRounds = 1,
                        skipInstantCrash = 1,
                        baseStake = MoneyMath.ngn(150),
                        lossMultiplier = MoneyMath.ngn("1.85"),
                        maxSteps = 5,
                        panelAssignment = "PANEL_1",
                        takeProfit = MoneyMath.ngn(3500),
                        stopLoss = MoneyMath.ngn(2500),
                        customLadderJson = """[{"step":1,"stake":150.0,"targetOdds":1.65},{"step":2,"stake":300.0,"targetOdds":1.75},{"step":3,"stake":600.0,"targetOdds":1.90},{"step":4,"stake":1200.0,"targetOdds":2.00},{"step":5,"stake":2400.0,"targetOdds":2.10}]""",
                        isTemplate = 1,
                        syncedToCloud = 1,
                        updatedAt = now - 1000
                    ),
                    StrategyEntity(
                        id = "strat_paroli",
                        name = "Paroli",
                        type = "PAROLI",
                        targetOdds = MoneyMath.ngn("2.00"),
                        waitBelowOdds = MoneyMath.ngn("1.50"),
                        consecutiveRounds = 2,
                        lossCooldownRounds = 0,
                        skipInstantCrash = 1,
                        baseStake = MoneyMath.ngn(200),
                        lossMultiplier = MoneyMath.ngn("2.00"),
                        maxSteps = 3,
                        panelAssignment = "PANEL_1",
                        takeProfit = MoneyMath.ngn(5000),
                        stopLoss = MoneyMath.ngn(2000),
                        extraConfigJson = """{"paroliWinMultiplier":2.0,"paroliTargetStreak":3}""",
                        isTemplate = 1,
                        syncedToCloud = 1,
                        updatedAt = now - 2000
                    ),
                    StrategyEntity(
                        id = "strat_dalembert",
                        name = "D'Alembert",
                        type = "D_ALEMBERT",
                        targetOdds = MoneyMath.ngn("1.80"),
                        waitBelowOdds = MoneyMath.ngn("1.60"),
                        consecutiveRounds = 2,
                        lossCooldownRounds = 1,
                        skipInstantCrash = 1,
                        baseStake = MoneyMath.ngn(100),
                        lossMultiplier = MoneyMath.ngn("1.25"),
                        maxSteps = 8,
                        panelAssignment = "PANEL_1",
                        takeProfit = MoneyMath.ngn(2500),
                        stopLoss = MoneyMath.ngn(2000),
                        extraConfigJson = """{"dAlembertLossUnit":50.0,"dAlembertWinUnit":50.0,"dAlembertMaxCeiling":2000.0}""",
                        isTemplate = 1,
                        syncedToCloud = 1,
                        updatedAt = now - 3000
                    ),
                    StrategyEntity(
                        id = "strat_fibonacci",
                        name = "Fibonacci",
                        type = "FIBONACCI",
                        targetOdds = MoneyMath.ngn("1.75"),
                        waitBelowOdds = MoneyMath.ngn("1.50"),
                        consecutiveRounds = 3,
                        lossCooldownRounds = 1,
                        skipInstantCrash = 1,
                        baseStake = MoneyMath.ngn(100),
                        lossMultiplier = MoneyMath.ngn("1.62"),
                        maxSteps = 7,
                        panelAssignment = "PANEL_2",
                        takeProfit = MoneyMath.ngn(3000),
                        stopLoss = MoneyMath.ngn(2500),
                        isTemplate = 1,
                        syncedToCloud = 1,
                        updatedAt = now - 4000
                    ),
                    StrategyEntity(
                        id = "strat_dual_hedge",
                        name = "Dual-Panel Hedge",
                        type = "DUAL_HEDGE",
                        targetOdds = MoneyMath.ngn("1.40"),
                        waitBelowOdds = MoneyMath.ngn("1.35"),
                        consecutiveRounds = 2,
                        lossCooldownRounds = 1,
                        skipInstantCrash = 1,
                        baseStake = MoneyMath.ngn(200),
                        lossMultiplier = MoneyMath.ngn("2.00"),
                        maxSteps = 4,
                        panelAssignment = "DUAL",
                        takeProfit = MoneyMath.ngn(4500),
                        stopLoss = MoneyMath.ngn(3000),
                        extraConfigJson = """{"panel2Stake":100.0,"panel2TargetOdds":3.00}""",
                        isTemplate = 1,
                        syncedToCloud = 1,
                        updatedAt = now - 5000
                    ),
                    StrategyEntity(
                        id = "strat_flat_sniping",
                        name = "Flat Sniping",
                        type = "FLAT",
                        targetOdds = MoneyMath.ngn("2.20"),
                        waitBelowOdds = MoneyMath.ngn("1.30"),
                        consecutiveRounds = 4,
                        lossCooldownRounds = 0,
                        skipInstantCrash = 1,
                        baseStake = MoneyMath.ngn(250),
                        lossMultiplier = MoneyMath.ngn("1.00"),
                        maxSteps = 1,
                        panelAssignment = "PANEL_1",
                        takeProfit = MoneyMath.ngn(3000),
                        stopLoss = MoneyMath.ngn(1500),
                        isTemplate = 1,
                        syncedToCloud = 1,
                        updatedAt = now - 6000
                    ),
                    StrategyEntity(
                        id = "strat_volatility_pause",
                        name = "Volatility Pause",
                        type = "VOLATILITY_PAUSE",
                        targetOdds = MoneyMath.ngn("1.55"),
                        waitBelowOdds = MoneyMath.ngn("1.50"),
                        consecutiveRounds = 3,
                        lossCooldownRounds = 2,
                        skipInstantCrash = 1,
                        baseStake = MoneyMath.ngn(100),
                        lossMultiplier = MoneyMath.ngn("2.10"),
                        maxSteps = 5,
                        panelAssignment = "PANEL_1",
                        takeProfit = MoneyMath.ngn(3500),
                        stopLoss = MoneyMath.ngn(2000),
                        extraConfigJson = """{"volatilityLookbackRounds":20,"volatilityMinHitRatePercent":45,"enableVolatilityFilter":true}""",
                        isTemplate = 1,
                        syncedToCloud = 1,
                        updatedAt = now - 7000
                    )
                )
            )

            // 3. Initial Targets (Daily, Weekly, Monthly) + Multi-Game Splits — 100% real-time zero baseline
            val cal = java.util.Calendar.getInstance()
            cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
            cal.set(java.util.Calendar.MINUTE, 0)
            cal.set(java.util.Calendar.SECOND, 0)
            cal.set(java.util.Calendar.MILLISECOND, 0)
            val startOfToday = cal.timeInMillis
            val endOfToday = startOfToday + TimeUnit.DAYS.toMillis(1) - 1L

            val startOfWeek = (cal.clone() as java.util.Calendar).apply {
                set(java.util.Calendar.DAY_OF_WEEK, firstDayOfWeek)
            }.timeInMillis
            val endOfWeek = startOfWeek + TimeUnit.DAYS.toMillis(7) - 1L

            val startOfMonth = (cal.clone() as java.util.Calendar).apply {
                set(java.util.Calendar.DAY_OF_MONTH, 1)
            }.timeInMillis
            val daysInMonth = cal.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)
            val endOfMonth = startOfMonth + TimeUnit.DAYS.toMillis(daysInMonth.toLong()) - 1L

            db.targetDao().upsertTarget(
                TargetEntity(
                    id = "target_daily_current",
                    title = "Daily Fleet Profit Target",
                    timeframe = "DAILY",
                    strategyId = "strat_triggered_martingale",
                    targetAmount = MoneyMath.ngn(5000),
                    currentAmount = MoneyMath.ZERO,
                    globalStopLoss = MoneyMath.ngn(37000),
                    sliceLockEnabled = 1,
                    rebalanceOnAccountStop = 0,
                    sessionPacingEnabled = 0,
                    interSessionCooldownMinutes = 45,
                    startTime = startOfToday,
                    endTime = endOfToday,
                    status = "ACTIVE",
                    syncedToCloud = 0,
                    updatedAt = now
                )
            )
            db.targetDao().upsertSplits(
                listOf(
                    TargetSplitEntity(
                        id = "split_bc_game_crash",
                        targetId = "target_daily_current",
                        providerId = "BC_GAME",
                        gameId = "CRASH",
                        allocatedAmount = MoneyMath.ngn(1700),
                        currentAmount = MoneyMath.ZERO,
                        referenceWallet = MoneyMath.ngn(50000),
                        accountDailyStopLoss = MoneyMath.ngn(18500),
                        strategyId = "strat_triggered_martingale",
                        status = "WAITING",
                        autoLockOnHit = 1,
                        isSliceLocked = 0,
                        updatedAt = now
                    ),
                    TargetSplitEntity(
                        id = "split_football_super_hero",
                        targetId = "target_daily_current",
                        providerId = "FOOTBALL_COM",
                        gameId = "SUPER_HERO",
                        allocatedAmount = MoneyMath.ngn(1700),
                        currentAmount = MoneyMath.ZERO,
                        referenceWallet = MoneyMath.ngn(50000),
                        accountDailyStopLoss = MoneyMath.ngn(18500),
                        strategyId = "strat_triggered_martingale",
                        status = "WAITING",
                        autoLockOnHit = 1,
                        isSliceLocked = 0,
                        updatedAt = now
                    ),
                    TargetSplitEntity(
                        id = "split_ilotbet_aviator",
                        targetId = "target_daily_current",
                        providerId = "ILOTBET",
                        gameId = "BEST_AVIATOR",
                        allocatedAmount = MoneyMath.ngn(1700),
                        currentAmount = MoneyMath.ZERO,
                        referenceWallet = MoneyMath.ngn(50000),
                        accountDailyStopLoss = MoneyMath.ngn(18500),
                        strategyId = "strat_triggered_martingale",
                        status = "WAITING",
                        autoLockOnHit = 1,
                        isSliceLocked = 0,
                        updatedAt = now
                    )
                )
            )
            db.targetDao().upsertTarget(
                TargetEntity(
                    id = "target_weekly_current",
                    title = "Weekly Profit Target",
                    timeframe = "WEEKLY",
                    strategyId = "strat_triggered_martingale",
                    targetAmount = MoneyMath.ngn(35000),
                    currentAmount = MoneyMath.ZERO,
                    globalStopLoss = MoneyMath.ngn(50000),
                    startTime = startOfWeek,
                    endTime = endOfWeek,
                    status = "ACTIVE",
                    syncedToCloud = 0,
                    updatedAt = now
                )
            )
            db.targetDao().upsertTarget(
                TargetEntity(
                    id = "target_monthly_current",
                    title = "Monthly Profit Target",
                    timeframe = "MONTHLY",
                    strategyId = "strat_triggered_martingale",
                    targetAmount = MoneyMath.ngn(150000),
                    currentAmount = MoneyMath.ZERO,
                    globalStopLoss = MoneyMath.ngn(100000),
                    startTime = startOfMonth,
                    endTime = endOfMonth,
                    status = "ACTIVE",
                    syncedToCloud = 0,
                    updatedAt = now
                )
            )

            // 4. Initial OTA Selector Cache (Baseline v2.5)
            // Note: Browser tabs & live bot sessions are strictly created from real user targets/launches, never hardcoded.
            val baselinePayload = """{"version":"v2.5","providers":{"BC_GAME":{"balance":[".wallet-balance",".balance-value"],"multiplier":[".crash-multiplier",".multiplier-value"],"panel1Stake":["input.bet-amount","#panel1-stake"]},"FOOTBALL_COM":{"balance":[".wallet-balance",".m-balance"],"multiplier":[".crash-multiplier",".payout-value"],"panel1Stake":["#panel1-stake","input.stake"]},"ILOTBET":{"balance":[".wallet-balance",".user-balance"],"multiplier":[".crash-multiplier",".payout-value"],"panel1Stake":["#panel1-stake","input.stake"]},"SPORTYBET":{"balance":[".m-balance",".wallet-balance"],"multiplier":[".payout-value",".crash-multiplier"],"panel1Stake":["input.stake","#panel1-stake"]},"BET9JA":{"balance":[".user-bal",".wallet-balance"],"multiplier":[".multiplier-readout",".crash-multiplier"],"panel1Stake":[".bet-input input","#panel1-stake"]}}}"""
            val baselineHash = com.terbet.core.security.Sha256Util.hex(baselinePayload)
            db.otaSelectorDao().activateSelectorCache(
                OtaSelectorCacheEntity(
                    configVersion = "v2.5",
                    sha256Hash = baselineHash,
                    payloadJson = baselinePayload,
                    fetchedAt = now,
                    isActive = 1
                )
            )
        }
    }

    /**
     * Test-only helper used by Robolectric crash-recovery and portfolio rotation unit tests.
     */
    suspend fun seedWorkspaceTabsForTest(db: TerBetDatabase) {
        val now = System.currentTimeMillis()
        db.withTransaction {
            db.workspaceDao().upsertTabs(
                listOf(
                    BrowserTabEntity(
                        tabId = "tab_super_hero",
                        providerId = "FOOTBALL_COM",
                        gameId = "SUPER_HERO",
                        title = "Super Hero",
                        currentUrl = "https://www.football.com/ng/games",
                        iframeUrl = null,
                        sortOrder = 0,
                        isActiveTab = 1,
                        executionMode = "PAPER",
                        updatedAt = now
                    ),
                    BrowserTabEntity(
                        tabId = "tab_aviator",
                        providerId = "SPORTYBET",
                        gameId = "AVIATOR",
                        title = "Aviator",
                        currentUrl = "https://www.sportybet.com/ng/games",
                        iframeUrl = null,
                        sortOrder = 1,
                        isActiveTab = 0,
                        executionMode = "PAPER",
                        updatedAt = now
                    ),
                    BrowserTabEntity(
                        tabId = "tab_spacexy",
                        providerId = "BET9JA",
                        gameId = "SPACEXY",
                        title = "SpaceXY",
                        currentUrl = "https://casino.bet9ja.com/",
                        iframeUrl = null,
                        sortOrder = 2,
                        isActiveTab = 0,
                        executionMode = "PAPER",
                        updatedAt = now
                    )
                )
            )
            db.workspaceDao().upsertRuntimeState(
                BotRuntimeStateEntity(
                    tabId = "tab_super_hero",
                    providerId = "FOOTBALL_COM",
                    gameId = "SUPER_HERO",
                    strategyId = "strat_triggered_martingale",
                    targetSplitId = null,
                    currentStep = 1,
                    currentStake = MoneyMath.ngn(100),
                    triggerStreakCount = 0,
                    cooldownRemaining = 0,
                    recentMultipliersJson = "[]",
                    sessionProfit = MoneyMath.ZERO,
                    sessionMaxDrawdown = MoneyMath.ZERO,
                    deepestStepReached = 0,
                    isRunning = 0,
                    needsResumeConfirmation = 0,
                    lastKnownBalance = MoneyMath.ZERO,
                    updatedAt = now
                )
            )
            db.workspaceDao().upsertRuntimeState(
                BotRuntimeStateEntity(
                    tabId = "tab_aviator",
                    providerId = "SPORTYBET",
                    gameId = "AVIATOR",
                    strategyId = "strat_recovery_ladder",
                    targetSplitId = null,
                    currentStep = 1,
                    currentStake = MoneyMath.ngn(150),
                    triggerStreakCount = 0,
                    cooldownRemaining = 0,
                    recentMultipliersJson = "[]",
                    sessionProfit = MoneyMath.ZERO,
                    sessionMaxDrawdown = MoneyMath.ZERO,
                    deepestStepReached = 0,
                    isRunning = 0,
                    needsResumeConfirmation = 0,
                    lastKnownBalance = MoneyMath.ZERO,
                    updatedAt = now
                )
            )
            db.workspaceDao().upsertRuntimeState(
                BotRuntimeStateEntity(
                    tabId = "tab_spacexy",
                    providerId = "BET9JA",
                    gameId = "SPACEXY",
                    strategyId = "strat_dual_hedge",
                    targetSplitId = null,
                    currentStep = 1,
                    currentStake = MoneyMath.ngn(200),
                    triggerStreakCount = 0,
                    cooldownRemaining = 0,
                    recentMultipliersJson = "[]",
                    sessionProfit = MoneyMath.ZERO,
                    sessionMaxDrawdown = MoneyMath.ZERO,
                    deepestStepReached = 0,
                    isRunning = 0,
                    needsResumeConfirmation = 0,
                    lastKnownBalance = MoneyMath.ZERO,
                    updatedAt = now
                )
            )
        }
    }
}
