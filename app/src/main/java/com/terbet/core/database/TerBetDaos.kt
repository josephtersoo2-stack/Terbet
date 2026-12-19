package com.terbet.core.database

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import java.math.BigDecimal

data class TargetWithSplitsRelation(
    @Embedded val target: TargetEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "target_id"
    )
    val splits: List<TargetSplitEntity>
)

@Dao
interface StrategyDao {
    @Query("SELECT * FROM strategies ORDER BY is_template DESC, updated_at DESC")
    fun observeAllStrategies(): Flow<List<StrategyEntity>>

    @Query("SELECT * FROM strategies WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): StrategyEntity?

    @Query("SELECT * FROM strategies WHERE synced_to_cloud = 0")
    suspend fun getUnsyncedStrategies(): List<StrategyEntity>

    @Upsert
    suspend fun upsert(strategy: StrategyEntity)

    @Upsert
    suspend fun upsertAll(strategies: List<StrategyEntity>)

    @Query("UPDATE strategies SET synced_to_cloud = 1 WHERE id IN (:ids)")
    suspend fun markSynced(ids: List<String>)

    @Query("DELETE FROM strategies WHERE id = :id AND is_template = 0")
    suspend fun deleteCustomStrategy(id: String)
}

@Dao
interface TargetDao {
    @Transaction
    @Query("SELECT * FROM targets WHERE status = 'ACTIVE' ORDER BY updated_at DESC")
    fun observeActiveTargetsWithSplits(): Flow<List<TargetWithSplitsRelation>>

    @Transaction
    @Query("SELECT * FROM targets WHERE status != 'ARCHIVED' ORDER BY updated_at DESC")
    fun observeCurrentTargetsWithSplits(): Flow<List<TargetWithSplitsRelation>>

    @Transaction
    @Query("SELECT * FROM targets WHERE timeframe = :timeframe AND status = 'ACTIVE' LIMIT 1")
    fun observeActiveTargetForTimeframe(timeframe: String): Flow<TargetWithSplitsRelation?>

    @Query("SELECT * FROM targets WHERE timeframe = :timeframe AND status = 'ACTIVE' ORDER BY updated_at DESC LIMIT 1")
    suspend fun getActiveTargetForTimeframe(timeframe: String): TargetEntity?

    @Query("SELECT * FROM targets WHERE timeframe = :timeframe AND status != 'ARCHIVED' ORDER BY updated_at DESC LIMIT 1")
    suspend fun getLatestNonArchivedTargetForTimeframe(timeframe: String): TargetEntity?

    @Query("SELECT * FROM target_splits WHERE target_id = :targetId ORDER BY rowid ASC")
    suspend fun getSplitsForTarget(targetId: String): List<TargetSplitEntity>

    @Transaction
    @Query("SELECT * FROM targets WHERE synced_to_cloud = 0")
    suspend fun getUnsyncedTargetsWithSplits(): List<TargetWithSplitsRelation>

    @Query("SELECT * FROM target_splits WHERE id = :splitId LIMIT 1")
    suspend fun getSplitById(splitId: String): TargetSplitEntity?

    @Query("SELECT * FROM targets WHERE id = :targetId LIMIT 1")
    suspend fun getTargetById(targetId: String): TargetEntity?

    @Upsert
    suspend fun upsertTarget(target: TargetEntity)

    @Update
    suspend fun updateTarget(target: TargetEntity)

    @Upsert
    suspend fun upsertSplit(split: TargetSplitEntity)

    @Update
    suspend fun updateSplit(split: TargetSplitEntity)

    @Upsert
    suspend fun upsertSplits(splits: List<TargetSplitEntity>)

    @Transaction
    suspend fun saveTargetPreservingChildren(target: TargetEntity) {
        if (getTargetById(target.id) != null) {
            updateTarget(target)
        } else {
            upsertTarget(target)
        }
    }

    @Transaction
    suspend fun saveSplitPreservingReferences(split: TargetSplitEntity) {
        if (getSplitById(split.id) != null) {
            updateSplit(split)
        } else {
            upsertSplit(split)
        }
    }

    @Query("UPDATE targets SET status = :status, synced_to_cloud = 0, updated_at = :nowMs WHERE id = :id")
    suspend fun updateTargetStatus(id: String, status: String, nowMs: Long)

    @Query("UPDATE target_splits SET status = :status, updated_at = :nowMs WHERE id = :id")
    suspend fun updateSplitStatus(id: String, status: String, nowMs: Long)

    @Query("UPDATE targets SET global_stop_loss = :stopLoss, synced_to_cloud = 0, updated_at = :nowMs WHERE timeframe = 'DAILY' AND status = 'ACTIVE'")
    suspend fun updateActiveDailyGlobalStopLoss(stopLoss: BigDecimal, nowMs: Long)

    @Query("UPDATE targets SET status = 'ARCHIVED', synced_to_cloud = 0, updated_at = :nowMs WHERE timeframe = :timeframe AND status != 'ARCHIVED'")
    suspend fun archiveTargetsForTimeframe(timeframe: String, nowMs: Long)

    @Transaction
    suspend fun insertTargetWithSplits(parent: TargetEntity, splits: List<TargetSplitEntity>) {
        saveTargetPreservingChildren(parent)
        for (split in splits) {
            saveSplitPreservingReferences(split)
        }
    }

    @Query("DELETE FROM target_splits WHERE id = :splitId")
    suspend fun deleteSplit(splitId: String)

    @Query("DELETE FROM targets WHERE id = :targetId")
    suspend fun deleteTarget(targetId: String)

    @Query("UPDATE targets SET synced_to_cloud = 1 WHERE id IN (:ids)")
    suspend fun markTargetsSynced(ids: List<String>)

    @Query("SELECT * FROM targets WHERE status = 'ACTIVE'")
    suspend fun getActiveTargets(): List<TargetEntity>

    @Query("UPDATE target_splits SET is_slice_locked = :locked, status = :status, updated_at = :nowMs WHERE id = :splitId")
    suspend fun setSliceLockState(splitId: String, locked: Int, status: String, nowMs: Long)

    @Query("UPDATE target_splits SET allocated_amount = :allocatedAmount, is_slice_locked = 0, status = 'RUNNING', updated_at = :nowMs WHERE id = :splitId")
    suspend fun updateSliceAllocationAndUnlock(splitId: String, allocatedAmount: BigDecimal, nowMs: Long)

    @Transaction
    suspend fun addProfitToSplitAndParent(splitId: String?, delta: BigDecimal, nowMs: Long) {
        if (splitId != null) {
            val split = getSplitById(splitId)
            if (split != null) {
                val newSplitAmount = split.currentAmount.add(delta)
                val shouldLock = split.autoLockOnHit == 1 && newSplitAmount >= split.allocatedAmount
                val newSplitStatus = if (shouldLock) {
                    "COMPLETED"
                } else if (split.status == "WAITING") {
                    "RUNNING"
                } else {
                    split.status
                }
                updateSplit(
                    split.copy(
                        currentAmount = newSplitAmount,
                        status = newSplitStatus,
                        isSliceLocked = if (shouldLock) 1 else split.isSliceLocked,
                        updatedAt = nowMs
                    )
                )
            }
        }
        // Keep Daily, Weekly, and Monthly active profit targets in real-time sync
        val activeTargets = getActiveTargets()
        for (target in activeTargets) {
            val newAmount = target.currentAmount.add(delta)
            val newStatus = if (newAmount >= target.targetAmount) "COMPLETED" else target.status
            updateTarget(
                target.copy(
                    currentAmount = newAmount,
                    status = newStatus,
                    syncedToCloud = 0,
                    updatedAt = nowMs
                )
            )
        }
    }
}

@Dao
interface WorkspaceDao {
    @Query("SELECT * FROM browser_tabs ORDER BY sort_order ASC")
    fun observeTabs(): Flow<List<BrowserTabEntity>>

    @Query("SELECT * FROM browser_tabs WHERE tab_id = :tabId LIMIT 1")
    suspend fun getTabById(tabId: String): BrowserTabEntity?

    @Query("SELECT * FROM browser_tabs WHERE provider_id = :providerId AND game_id = :gameId LIMIT 1")
    suspend fun findTabByProviderAndGame(providerId: String, gameId: String): BrowserTabEntity?

    @Query("SELECT * FROM bot_runtime_state ORDER BY updated_at DESC")
    fun observeRuntimeStates(): Flow<List<BotRuntimeStateEntity>>

    @Query("SELECT * FROM bot_runtime_state WHERE tab_id = :tabId LIMIT 1")
    suspend fun getRuntimeState(tabId: String): BotRuntimeStateEntity?

    @Query("SELECT * FROM bot_runtime_state WHERE is_running = 1")
    suspend fun getRunningStates(): List<BotRuntimeStateEntity>

    @Query("SELECT * FROM bot_runtime_state WHERE needs_resume_confirmation = 1")
    fun observeInterruptedStates(): Flow<List<BotRuntimeStateEntity>>

    @Upsert
    suspend fun upsertTab(tab: BrowserTabEntity)

    @Upsert
    suspend fun upsertTabs(tabs: List<BrowserTabEntity>)

    @Query("UPDATE browser_tabs SET is_active_tab = CASE WHEN tab_id = :tabId THEN 1 ELSE 0 END")
    suspend fun setActiveTab(tabId: String)

    @Query("DELETE FROM browser_tabs WHERE tab_id = :tabId")
    suspend fun deleteTab(tabId: String)

    @Query("DELETE FROM browser_tabs")
    suspend fun deleteAllTabs()

    @Query("UPDATE browser_tabs SET current_url = :currentUrl, updated_at = :nowMs WHERE tab_id = :tabId")
    suspend fun updateTabUrl(tabId: String, currentUrl: String, nowMs: Long)

    @Query("UPDATE browser_tabs SET iframe_url = :iframeUrl, updated_at = :nowMs WHERE tab_id = :tabId")
    suspend fun updateTabIframe(tabId: String, iframeUrl: String?, nowMs: Long)

    @Upsert
    suspend fun upsertRuntimeState(state: BotRuntimeStateEntity)

    @Transaction
    suspend fun checkpointRuntimeState(state: BotRuntimeStateEntity) {
        upsertRuntimeState(state)
    }

    @Query("UPDATE bot_runtime_state SET is_running = 0, updated_at = :nowMs WHERE tab_id = :tabId")
    suspend fun disarmTabBot(tabId: String, nowMs: Long)

    @Query("UPDATE bot_runtime_state SET is_running = 1, needs_resume_confirmation = 0, updated_at = :nowMs WHERE tab_id = :tabId")
    suspend fun armTabBot(tabId: String, nowMs: Long)

    @Query("UPDATE bot_runtime_state SET tab_state = :tabState, updated_at = :nowMs WHERE tab_id = :tabId")
    suspend fun updateTabExecutionState(tabId: String, tabState: String, nowMs: Long)

    @Query("UPDATE bot_runtime_state SET pending_config_edits_json = :pendingJson, updated_at = :nowMs WHERE tab_id = :tabId")
    suspend fun updatePendingConfigEdits(tabId: String, pendingJson: String?, nowMs: Long)

    @Transaction
    suspend fun transitionTabState(
        tabId: String,
        newTabState: String,
        isRunning: Int? = null,
        currentStep: Int? = null,
        currentStake: BigDecimal? = null,
        cooloffRoundsRemaining: Int? = null,
        cooloffUntilMs: Long? = null,
        consecutiveClears: Int? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val current = getRuntimeState(tabId) ?: return
        upsertRuntimeState(
            current.copy(
                tabState = newTabState,
                isRunning = isRunning ?: current.isRunning,
                currentStep = currentStep ?: current.currentStep,
                currentStake = currentStake ?: current.currentStake,
                cooloffRoundsRemaining = cooloffRoundsRemaining ?: current.cooloffRoundsRemaining,
                cooloffUntilMs = cooloffUntilMs ?: current.cooloffUntilMs,
                consecutiveClears = consecutiveClears ?: current.consecutiveClears,
                updatedAt = nowMs
            )
        )
    }

    @Query("UPDATE bot_runtime_state SET target_split_id = :splitId, strategy_id = :strategyId, updated_at = :nowMs WHERE tab_id = :tabId")
    suspend fun linkTabToSplit(tabId: String, splitId: String, strategyId: String, nowMs: Long)

    @Query("UPDATE bot_runtime_state SET is_running = 0, tab_state = 'IDLE', updated_at = :nowMs WHERE is_running = 1")
    suspend fun pauseAllBots(nowMs: Long)

    @Query(
        "UPDATE bot_runtime_state SET is_running = 0, needs_resume_confirmation = 1, updated_at = :nowMs " +
            "WHERE is_running = 1 OR tab_id IN (SELECT tab_id FROM in_flight_bet_journal WHERE status = 'PENDING')"
    )
    suspend fun markAllActiveForRecovery(nowMs: Long)

    @Query("UPDATE bot_runtime_state SET needs_resume_confirmation = 0, updated_at = :nowMs WHERE tab_id = :tabId")
    suspend fun clearResumeConfirmation(tabId: String, nowMs: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPendingBet(bet: InFlightBetJournalEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPendingBets(bets: List<InFlightBetJournalEntity>)

    @Query("SELECT * FROM in_flight_bet_journal WHERE status = 'PENDING'")
    suspend fun getUnresolvedPendingBets(): List<InFlightBetJournalEntity>

    @Query("SELECT * FROM in_flight_bet_journal WHERE tab_id = :tabId AND status = 'PENDING'")
    suspend fun getPendingBetsForTab(tabId: String): List<InFlightBetJournalEntity>

    @Query("SELECT * FROM in_flight_bet_journal WHERE status = 'PENDING'")
    fun observeUnresolvedPendingBets(): Flow<List<InFlightBetJournalEntity>>

    @Query("UPDATE in_flight_bet_journal SET status = :status, resolved_at = :resolvedAt WHERE bet_id = :betId")
    suspend fun resolvePendingBet(betId: String, status: String, resolvedAt: Long)

    @Query("UPDATE in_flight_bet_journal SET status = 'CANCELLED', resolved_at = :nowMs WHERE status = 'PENDING'")
    suspend fun cancelAllPendingBets(nowMs: Long)

    @Query("UPDATE in_flight_bet_journal SET status = 'CANCELLED', resolved_at = :nowMs WHERE tab_id = :tabId AND status = 'PENDING'")
    suspend fun cancelPendingBetsForTab(tabId: String, nowMs: Long)
}

@Dao
interface LedgerDao {
    @Query("SELECT * FROM bet_ledger ORDER BY timestamp DESC")
    fun observeAllLedger(): Flow<List<BetLedgerEntity>>

    @Query("SELECT * FROM bet_ledger ORDER BY timestamp DESC")
    suspend fun getAllLedgerSnapshot(): List<BetLedgerEntity>

    @Query("SELECT * FROM bet_ledger WHERE timestamp BETWEEN :startMs AND :endMs ORDER BY timestamp DESC")
    suspend fun getLedgerInRange(startMs: Long, endMs: Long): List<BetLedgerEntity>

    @Query("SELECT * FROM bet_ledger WHERE execution_mode = :mode ORDER BY timestamp DESC")
    suspend fun getLedgerByMode(mode: String): List<BetLedgerEntity>

    @Query("SELECT * FROM bet_ledger WHERE synced_to_cloud = 0 ORDER BY timestamp ASC LIMIT :limit")
    suspend fun getUnsyncedBatch(limit: Int = 100): List<BetLedgerEntity>

    @Query("SELECT COUNT(*) FROM bet_ledger WHERE synced_to_cloud = 0")
    fun observeUnsyncedCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBet(entry: BetLedgerEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(entries: List<BetLedgerEntity>)

    @Query("UPDATE bet_ledger SET synced_to_cloud = 1 WHERE id IN (:ids)")
    suspend fun markSynced(ids: List<String>)
}

@Dao
interface SportsbookDao {
    @Query("SELECT * FROM sportsbook_sites WHERE is_enabled = 1 ORDER BY sort_order ASC")
    fun observeEnabledSites(): Flow<List<SportsbookSiteEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(site: SportsbookSiteEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(sites: List<SportsbookSiteEntity>)

    @Query("SELECT COUNT(*) FROM sportsbook_sites")
    suspend fun count(): Int

    @Query(
        "UPDATE sportsbook_sites SET base_url = 'https://www.ilotbet.com/casino' " +
            "WHERE provider_id = 'ILOTBET' AND base_url IN (" +
            "'https://www.ilotbet.com', 'https://www.ilotbet.com/', " +
            "'https://ilotbet.com', 'https://ilotbet.com/', " +
            "'http://www.ilotbet.com', 'http://www.ilotbet.com/')"
    )
    suspend fun upgradeIlotBetBaseUrl(): Int

    @Query(
        "UPDATE sportsbook_sites SET base_url = 'https://bc.game/game/crash' " +
            "WHERE provider_id = 'BC_GAME' AND base_url IN (" +
            "'https://bc.game', 'https://bc.game/', " +
            "'https://www.bc.game', 'https://www.bc.game/', " +
            "'http://bc.game', 'http://bc.game/')"
    )
    suspend fun upgradeBcGameBaseUrl(): Int
}

@Dao
interface OtaSelectorDao {
    @Query("SELECT * FROM ota_selector_cache WHERE is_active = 1 ORDER BY fetched_at DESC LIMIT 1")
    fun observeActiveSelectors(): Flow<OtaSelectorCacheEntity?>

    @Query("SELECT * FROM ota_selector_cache WHERE is_active = 1 ORDER BY fetched_at DESC LIMIT 1")
    suspend fun getActiveSelectors(): OtaSelectorCacheEntity?

    @Query("UPDATE ota_selector_cache SET is_active = 0")
    suspend fun deactivateAll()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: OtaSelectorCacheEntity)

    @Transaction
    suspend fun activateSelectorCache(entry: OtaSelectorCacheEntity) {
        deactivateAll()
        insert(entry.copy(isActive = 1))
    }
}

@Dao
interface DomLobbyFingerprintDao {
    @Query("SELECT * FROM dom_lobby_fingerprints ORDER BY last_verified_at DESC")
    fun observeAllFingerprints(): Flow<List<DomLobbyFingerprintEntity>>

    @Query("SELECT * FROM dom_lobby_fingerprints WHERE provider_id = :providerId AND game_id = :gameId LIMIT 1")
    suspend fun getFingerprint(providerId: String, gameId: String): DomLobbyFingerprintEntity?

    @Query("SELECT * FROM dom_lobby_fingerprints WHERE provider_id = :providerId ORDER BY last_verified_at DESC")
    suspend fun getAllForProvider(providerId: String): List<DomLobbyFingerprintEntity>

    @Upsert
    suspend fun upsert(entry: DomLobbyFingerprintEntity)

    @Query(
        "UPDATE dom_lobby_fingerprints SET success_count = success_count + 1, last_verified_at = :nowMs " +
            "WHERE provider_id = :providerId AND game_id = :gameId"
    )
    suspend fun incrementSuccess(providerId: String, gameId: String, nowMs: Long)

    @Query("DELETE FROM dom_lobby_fingerprints WHERE provider_id = :providerId AND game_id = :gameId")
    suspend fun delete(providerId: String, gameId: String)

    @Query("DELETE FROM dom_lobby_fingerprints WHERE provider_id = :providerId")
    suspend fun deleteAllForProvider(providerId: String)

    @Query("DELETE FROM dom_lobby_fingerprints")
    suspend fun deleteAll()
}

@Dao
interface SavedLoginDao {
    @Query("SELECT * FROM saved_logins ORDER BY updated_at DESC")
    fun observeAll(): Flow<List<SavedLoginEntity>>

    @Query("SELECT * FROM saved_logins WHERE domain = :domain ORDER BY updated_at DESC")
    fun observeForDomain(domain: String): Flow<List<SavedLoginEntity>>

    @Query("SELECT * FROM saved_logins WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): SavedLoginEntity?

    @Query("SELECT * FROM saved_logins WHERE domain = :domain AND username = :username LIMIT 1")
    suspend fun findByDomainAndUsername(domain: String, username: String): SavedLoginEntity?

    @Query("SELECT * FROM saved_logins WHERE domain = :domain ORDER BY updated_at DESC")
    suspend fun listForDomain(domain: String): List<SavedLoginEntity>

    @Upsert
    suspend fun upsert(entry: SavedLoginEntity)

    @Query("DELETE FROM saved_logins WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface OrchestratorConfigDao {
    @Query("SELECT * FROM orchestrator_config WHERE id = 'default' LIMIT 1")
    fun observeConfig(): Flow<OrchestratorConfigEntity?>

    @Query("SELECT * FROM orchestrator_config WHERE id = 'default' LIMIT 1")
    suspend fun getConfig(): OrchestratorConfigEntity?

    @Upsert
    suspend fun upsert(config: OrchestratorConfigEntity)

    @Query("UPDATE orchestrator_config SET synced_to_cloud = 1 WHERE id = 'default'")
    suspend fun markSynced()
}


