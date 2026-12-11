package com.terbet.core.network

import android.os.Build
import androidx.room.withTransaction
import com.example.BuildConfig
import com.terbet.adapter.OtaSelectorVerifier
import com.terbet.adapter.OtaVerificationResult
import com.terbet.core.database.OtaSelectorCacheEntity
import com.terbet.core.database.StrategyEntity
import com.terbet.core.database.TargetEntity
import com.terbet.core.database.TargetSplitEntity
import com.terbet.core.database.TerBetDatabase
import com.terbet.core.datastore.AppPreferencesRepository
import com.terbet.core.model.MoneyMath
import com.terbet.core.security.KeystoreCryptoManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

sealed interface CloudSyncOutcome {
    data class Success(
        val syncedStrategies: Int,
        val syncedTargets: Int,
        val syncedLedgerRows: Int,
        val updatedSelectorVersion: String?
    ) : CloudSyncOutcome

    data class Skipped(val reason: String) : CloudSyncOutcome
    data class Failed(val reason: String) : CloudSyncOutcome
}

sealed interface CloudRestoreOutcome {
    data class Success(
        val restoredStrategies: Int,
        val restoredTargets: Int,
        val cloudLedgerCount: Int
    ) : CloudRestoreOutcome

    data class Skipped(val reason: String) : CloudRestoreOutcome
    data class Failed(val reason: String) : CloudRestoreOutcome
}

class CloudRepository(
    private val database: TerBetDatabase,
    private val preferencesRepository: AppPreferencesRepository,
    private val cryptoManager: KeystoreCryptoManager
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val aiClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .build()

    private suspend fun getStoredApiToken(): String? {
        val blob = preferencesRepository.getEncryptedApiToken() ?: return null
        return runCatching {
            String(cryptoManager.decryptWithMasterKey(blob), StandardCharsets.UTF_8)
        }.getOrNull()
    }

    private suspend fun storeApiToken(token: String) {
        val blob = cryptoManager.encryptWithMasterKey(token.toByteArray(StandardCharsets.UTF_8))
        preferencesRepository.saveEncryptedApiToken(blob)
    }

    private fun normalizeBaseUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return null
        return if (trimmed.endsWith("/")) trimmed else "$trimmed/"
    }

    private fun encodeStrategyConfigJson(s: StrategyEntity): String = JSONObject().apply {
        put("targetOdds", s.targetOdds.toPlainString())
        put("waitBelowOdds", s.waitBelowOdds.toPlainString())
        put("consecutiveRounds", s.consecutiveRounds)
        put("lossCooldownRounds", s.lossCooldownRounds)
        put("skipInstantCrash", s.skipInstantCrash)
        put("baseStake", s.baseStake.toPlainString())
        put("lossMultiplier", s.lossMultiplier.toPlainString())
        put("maxSteps", s.maxSteps)
        put("panelAssignment", s.panelAssignment)
        put("takeProfit", s.takeProfit.toPlainString())
        put("stopLoss", s.stopLoss.toPlainString())
        if (!s.customLadderJson.isNullOrBlank()) put("customLadderJson", s.customLadderJson)
        if (!s.extraConfigJson.isNullOrBlank()) put("extraConfigJson", s.extraConfigJson)
        put("isTemplate", s.isTemplate)
    }.toString()

    private fun encodeSplitsJson(splits: List<TargetSplitEntity>): String {
        val arr = JSONArray()
        for (sp in splits) {
            arr.put(
                JSONObject().apply {
                    put("id", sp.id)
                    put("providerId", sp.providerId)
                    put("gameId", sp.gameId)
                    put("allocated", sp.allocatedAmount.toPlainString())
                    put("current", sp.currentAmount.toPlainString())
                    put("strategyId", sp.strategyId)
                    put("status", sp.status)
                    put("autoLockOnHit", sp.autoLockOnHit)
                    put("updatedAt", sp.updatedAt)
                }
            )
        }
        return arr.toString()
    }

    /**
     * Executes an idempotent, shared-hosting-safe sync cycle:
     * Drains unsynced Room bet ledger rows in strict 100-row chunks (max 20 chunks per run)
     * so cPanel PHP `max_execution_time` and `post_max_size` limits are never breached,
     * followed by SHA-256 verified OTA selector fetch and 24-hour APK release check.
     */
    suspend fun runFullSyncCycle(): CloudSyncOutcome = withContext(Dispatchers.IO) {
        val prefs = preferencesRepository.getSnapshot()
        val baseUrl = normalizeBaseUrl(prefs.cloudBaseUrl)
            ?: return@withContext CloudSyncOutcome.Skipped("Configure an HTTPS /terbet-api/v1/ URL in Settings to enable Cloud Sync.")

        if (baseUrl.contains("example.com", ignoreCase = true)) {
            return@withContext CloudSyncOutcome.Skipped("Set your cPanel server URL in Autopilot → Cloud Control Plane.")
        }

        val deviceUuid = preferencesRepository.getOrCreateDeviceUuid()
        val token = getStoredApiToken() ?: registerDevice(
            baseUrl = baseUrl,
            deviceUuid = deviceUuid,
            provisioningKey = prefs.provisioningKey
        ).getOrElse { err ->
            return@withContext CloudSyncOutcome.Failed(err.message ?: "Device registration failed")
        }

        var syncedStrategiesCount = 0
        var syncedTargetsCount = 0
        var syncedLedgerCount = 0

        // Step 1: Drain unsynced strategies, targets, and ledger rows in 100-row chunks
        for (chunkIndex in 0 until MAX_LEDGER_CHUNKS_PER_RUN) {
            val unsyncedStrategies = if (chunkIndex == 0) {
                database.strategyDao().getUnsyncedStrategies()
            } else {
                emptyList()
            }
            val unsyncedTargets = if (chunkIndex == 0) {
                database.targetDao().getUnsyncedTargetsWithSplits()
            } else {
                emptyList()
            }
            val unsyncedLedger = database.ledgerDao().getUnsyncedBatch(LEDGER_CHUNK_SIZE)

            if (unsyncedStrategies.isEmpty() && unsyncedTargets.isEmpty() && unsyncedLedger.isEmpty()) {
                break
            }

            val batchPayload = SyncBatchRequest(
                strategies = unsyncedStrategies.map { s ->
                    SyncStrategyDto(
                        id = s.id,
                        name = s.name,
                        type = s.type,
                        configJson = encodeStrategyConfigJson(s),
                        updatedAt = s.updatedAt
                    )
                },
                targets = unsyncedTargets.map { rel ->
                    SyncTargetDto(
                        id = rel.target.id,
                        timeframe = rel.target.timeframe,
                        targetAmount = rel.target.targetAmount.toPlainString(),
                        currentAmount = rel.target.currentAmount.toPlainString(),
                        startTime = rel.target.startTime,
                        endTime = rel.target.endTime,
                        status = rel.target.status,
                        splitsJson = encodeSplitsJson(rel.splits),
                        updatedAt = rel.target.updatedAt
                    )
                },
                ledger = unsyncedLedger.map { l ->
                    SyncLedgerDto(
                        id = l.id,
                        providerId = l.providerId,
                        gameId = l.gameId,
                        strategyName = l.strategyName,
                        executionMode = l.executionMode,
                        timestamp = l.timestamp,
                        stake = l.stake.toPlainString(),
                        targetOdds = l.targetOdds.toPlainString(),
                        crashMultiplier = l.crashMultiplier.toPlainString(),
                        result = l.result,
                        pnl = l.pnl.toPlainString(),
                        balanceAfter = l.balanceAfter.toPlainString(),
                        martingaleStep = l.martingaleStep
                    )
                }
            )

            val batchResult = postAuthenticated(
                url = "${baseUrl}sync/batch",
                token = token,
                deviceUuid = deviceUuid,
                bodyJson = json.encodeToString(batchPayload)
            ).getOrElse { err ->
                return@withContext CloudSyncOutcome.Failed(err.message ?: "Batch upload failed")
            }

            val parsed = runCatching { json.decodeFromString<SyncBatchResponse>(batchResult) }.getOrNull()
                ?: return@withContext CloudSyncOutcome.Failed("Malformed sync response")

            if (!parsed.ok) {
                return@withContext CloudSyncOutcome.Failed(parsed.error ?: "Server rejected sync batch")
            }

            database.withTransaction {
                if (parsed.syncedStrategyIds.isNotEmpty()) {
                    database.strategyDao().markSynced(parsed.syncedStrategyIds)
                }
                if (parsed.syncedTargetIds.isNotEmpty()) {
                    database.targetDao().markTargetsSynced(parsed.syncedTargetIds)
                }
                if (parsed.syncedLedgerIds.isNotEmpty()) {
                    database.ledgerDao().markSynced(parsed.syncedLedgerIds)
                }
            }

            syncedStrategiesCount += parsed.syncedStrategyIds.size
            syncedTargetsCount += parsed.syncedTargetIds.size
            syncedLedgerCount += parsed.syncedLedgerIds.size

            // Stop looping if fewer than 100 ledger rows remained or server didn't advance ledger
            if (unsyncedLedger.size < LEDGER_CHUNK_SIZE || parsed.syncedLedgerIds.isEmpty()) {
                break
            }
        }

        // Step 2: Check OTA site selectors with SHA-256 verification
        val updatedSelector = fetchAndVerifyOtaSelectors(baseUrl, token, deviceUuid)

        // Step 3: Check self-hosted APK release once per 24h
        val now = System.currentTimeMillis()
        if (now - prefs.lastVersionCheckEpochMs >= TimeUnit.HOURS.toMillis(24)) {
            checkAppVersion(baseUrl, token, deviceUuid, now)
        }

        preferencesRepository.recordSyncCompleted(now)
        CloudSyncOutcome.Success(
            syncedStrategies = syncedStrategiesCount,
            syncedTargets = syncedTargetsCount,
            syncedLedgerRows = syncedLedgerCount,
            updatedSelectorVersion = updatedSelector
        )
    }

    /**
     * Pulls cloud-backed strategies and targets from `GET /terbet-api/v1/sync/restore`
     * and upserts them into local SQLCipher Room using `updated_at` last-write-wins resolution.
     */
    suspend fun restoreFromCloud(): CloudRestoreOutcome = withContext(Dispatchers.IO) {
        val prefs = preferencesRepository.getSnapshot()
        val baseUrl = normalizeBaseUrl(prefs.cloudBaseUrl)
            ?: return@withContext CloudRestoreOutcome.Skipped("Configure an HTTPS /terbet-api/v1/ URL in Settings first.")

        if (baseUrl.contains("example.com", ignoreCase = true)) {
            return@withContext CloudRestoreOutcome.Skipped("Set your cPanel server URL in Autopilot → Cloud Control Plane.")
        }

        val deviceUuid = preferencesRepository.getOrCreateDeviceUuid()
        val token = getStoredApiToken() ?: registerDevice(
            baseUrl = baseUrl,
            deviceUuid = deviceUuid,
            provisioningKey = prefs.provisioningKey
        ).getOrElse { err ->
            return@withContext CloudRestoreOutcome.Failed(err.message ?: "Device authentication failed")
        }

        val raw = getAuthenticated("${baseUrl}sync/restore?since=0", token, deviceUuid).getOrElse { err ->
            return@withContext CloudRestoreOutcome.Failed(err.message ?: "Cloud restore request failed")
        }

        val parsed = runCatching { json.decodeFromString<SyncRestoreResponse>(raw) }.getOrNull()
            ?: return@withContext CloudRestoreOutcome.Failed("Malformed restore response")

        if (!parsed.ok) {
            return@withContext CloudRestoreOutcome.Failed(parsed.error ?: "Server rejected restore request")
        }

        var restoredStrategies = 0
        var restoredTargets = 0
        val fallbackStrategyId = database.strategyDao().getById("strat_triggered_martingale")?.id
            ?: "strat_triggered_martingale"

        database.withTransaction {
            // 1. Restore Strategies first (satisfies target_splits foreign key constraint)
            for (dto in parsed.strategies) {
                val local = database.strategyDao().getById(dto.id)
                if (local == null || dto.updatedAt > local.updatedAt) {
                    val cfg = runCatching { JSONObject(dto.configJson) }.getOrNull() ?: JSONObject()
                    val entity = StrategyEntity(
                        id = dto.id,
                        name = dto.name,
                        type = dto.type,
                        targetOdds = MoneyMath.safeParseNgn(cfg.optString("targetOdds", "1.50"), MoneyMath.ngn("1.50")),
                        waitBelowOdds = MoneyMath.safeParseNgn(cfg.optString("waitBelowOdds", "1.50"), MoneyMath.ngn("1.50")),
                        consecutiveRounds = cfg.optInt("consecutiveRounds", 3),
                        lossCooldownRounds = cfg.optInt("lossCooldownRounds", 1),
                        skipInstantCrash = cfg.optInt("skipInstantCrash", 1),
                        baseStake = MoneyMath.safeParseNgn(cfg.optString("baseStake", "100"), MoneyMath.ngn(100)),
                        lossMultiplier = MoneyMath.safeParseNgn(cfg.optString("lossMultiplier", "2.20"), MoneyMath.ngn("2.20")),
                        maxSteps = cfg.optInt("maxSteps", 6),
                        panelAssignment = cfg.optString("panelAssignment", "PANEL_1"),
                        takeProfit = MoneyMath.safeParseNgn(cfg.optString("takeProfit", "4000"), MoneyMath.ngn(4000)),
                        stopLoss = MoneyMath.safeParseNgn(cfg.optString("stopLoss", "3000"), MoneyMath.ngn(3000)),
                        customLadderJson = cfg.optString("customLadderJson").takeIf { it.isNotBlank() },
                        extraConfigJson = cfg.optString("extraConfigJson").takeIf { it.isNotBlank() },
                        isTemplate = cfg.optInt("isTemplate", local?.isTemplate ?: 0),
                        syncedToCloud = 1,
                        updatedAt = dto.updatedAt
                    )
                    database.strategyDao().upsert(entity)
                    restoredStrategies += 1
                }
            }

            // 2. Restore Targets & Nested Splits (last-write-wins by updated_at)
            for (dto in parsed.targets) {
                val local = database.targetDao().getTargetById(dto.id)
                if (local == null || dto.updatedAt > local.updatedAt) {
                    val targetEntity = TargetEntity(
                        id = dto.id,
                        timeframe = dto.timeframe,
                        targetAmount = MoneyMath.safeParseNgn(dto.targetAmount, MoneyMath.ngn(10000)),
                        currentAmount = MoneyMath.safeParseNgn(dto.currentAmount, MoneyMath.ZERO),
                        globalStopLoss = local?.globalStopLoss ?: prefs.globalDailyStopLossNgn,
                        startTime = dto.startTime,
                        endTime = dto.endTime,
                        status = dto.status,
                        syncedToCloud = 1,
                        updatedAt = dto.updatedAt
                    )

                    val splitsArr = runCatching { JSONArray(dto.splitsJson) }.getOrNull() ?: JSONArray()
                    val splitEntities = buildList {
                        for (i in 0 until splitsArr.length()) {
                            val obj = splitsArr.optJSONObject(i) ?: continue
                            val splitId = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                            val candidateStratId = obj.optString("strategyId").takeIf { it.isNotBlank() }
                                ?: fallbackStrategyId
                            val verifiedStratId = if (database.strategyDao().getById(candidateStratId) != null) {
                                candidateStratId
                            } else {
                                fallbackStrategyId
                            }
                            add(
                                TargetSplitEntity(
                                    id = splitId,
                                    targetId = dto.id,
                                    providerId = obj.optString("providerId", "FOOTBALL_COM"),
                                    gameId = obj.optString("gameId", "SUPER_HERO"),
                                    allocatedAmount = MoneyMath.safeParseNgn(obj.optString("allocated", "2500"), MoneyMath.ngn(2500)),
                                    currentAmount = MoneyMath.safeParseNgn(obj.optString("current", "0"), MoneyMath.ZERO),
                                    strategyId = verifiedStratId,
                                    status = obj.optString("status", "WAITING"),
                                    autoLockOnHit = obj.optInt("autoLockOnHit", 1),
                                    updatedAt = obj.optLong("updatedAt", dto.updatedAt)
                                )
                            )
                        }
                    }

                    database.targetDao().insertTargetWithSplits(targetEntity, splitEntities)
                    restoredTargets += 1
                }
            }
        }

        preferencesRepository.recordSyncCompleted(System.currentTimeMillis())
        CloudRestoreOutcome.Success(
            restoredStrategies = restoredStrategies,
            restoredTargets = restoredTargets,
            cloudLedgerCount = parsed.ledgerCount
        )
    }

    private suspend fun registerDevice(
        baseUrl: String,
        deviceUuid: String,
        provisioningKey: String
    ): Result<String> {
        val reqBody = json.encodeToString(
            AuthRegisterRequest(
                deviceUuid = deviceUuid,
                appVersion = BuildConfig.VERSION_NAME,
                deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                androidVersion = Build.VERSION.RELEASE ?: "unknown",
                provisioningKey = provisioningKey
            )
        )
        val request = Request.Builder()
            .url("${baseUrl}auth/register")
            .post(reqBody.toRequestBody(jsonMediaType))
            .header("X-Device-UUID", deviceUuid)
            .build()

        return runCatching {
            client.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    error("Auth register HTTP ${response.code}")
                }
                val parsed = json.decodeFromString<AuthRegisterResponse>(raw)
                val token = parsed.apiToken?.takeIf { parsed.ok && it.isNotBlank() }
                    ?: error(parsed.error ?: "Missing API token")
                storeApiToken(token)
                token
            }
        }
    }

    private suspend fun fetchAndVerifyOtaSelectors(
        baseUrl: String,
        token: String,
        deviceUuid: String
    ): String? {
        val currentVersion = database.otaSelectorDao().getActiveSelectors()?.configVersion ?: "v0.0"
        val url = "${baseUrl}selectors/latest?current_version=$currentVersion&app_version_code=${BuildConfig.VERSION_CODE}"
        val raw = getAuthenticated(url, token, deviceUuid).getOrNull() ?: return null
        val parsed = runCatching { json.decodeFromString<SelectorsLatestResponse>(raw) }.getOrNull() ?: return null
        if (!parsed.ok || !parsed.hasUpdate) return null

        val payloadJson = parsed.payloadJson ?: return null
        val sha256 = parsed.sha256 ?: return null
        val version = parsed.configVersion ?: return null

        return when (val verification = OtaSelectorVerifier.verifyAndParse(payloadJson, sha256)) {
            is OtaVerificationResult.Valid -> {
                database.otaSelectorDao().activateSelectorCache(
                    OtaSelectorCacheEntity(
                        configVersion = version,
                        sha256Hash = verification.sha256,
                        payloadJson = verification.rawJson,
                        fetchedAt = System.currentTimeMillis(),
                        isActive = 1
                    )
                )
                version
            }
            is OtaVerificationResult.Rejected -> null
        }
    }

    private suspend fun checkAppVersion(
        baseUrl: String,
        token: String,
        deviceUuid: String,
        nowMs: Long
    ): AppVersionResponse? {
        val url = "${baseUrl}app/version?current_code=${BuildConfig.VERSION_CODE}"
        val raw = getAuthenticated(url, token, deviceUuid).getOrNull() ?: return null
        val parsed = runCatching { json.decodeFromString<AppVersionResponse>(raw) }.getOrNull() ?: return null
        if (parsed.ok) {
            preferencesRepository.recordVersionCheck(
                epochMs = nowMs,
                latestVersion = if (parsed.hasUpdate) parsed.versionName else null,
                downloadUrl = if (parsed.hasUpdate) parsed.downloadUrl else null,
                sha256 = if (parsed.hasUpdate) parsed.sha256 else null,
                isMandatory = parsed.hasUpdate && parsed.isMandatory,
                changelog = if (parsed.hasUpdate) parsed.changelog else null
            )
        }
        return parsed
    }

    suspend fun checkAppVersionNow(): Result<AppVersionResponse> = withContext(Dispatchers.IO) {
        val prefs = preferencesRepository.getSnapshot()
        val baseUrl = normalizeBaseUrl(prefs.cloudBaseUrl)
            ?: return@withContext Result.failure(IllegalStateException("Configure an HTTPS /terbet-api/v1/ URL first"))
        if (baseUrl.contains("example.com", ignoreCase = true)) {
            return@withContext Result.failure(IllegalStateException("Set your cPanel server URL in Autopilot → Cloud Control Plane"))
        }
        val deviceUuid = preferencesRepository.getOrCreateDeviceUuid()
        val token = getStoredApiToken() ?: registerDevice(
            baseUrl = baseUrl,
            deviceUuid = deviceUuid,
            provisioningKey = prefs.provisioningKey
        ).getOrElse { return@withContext Result.failure(it) }

        val parsed = checkAppVersion(baseUrl, token, deviceUuid, System.currentTimeMillis())
            ?: return@withContext Result.failure(IllegalStateException("Unable to reach /app/version endpoint"))
        Result.success(parsed)
    }

    /**
     * Phase 5 LLM Autopilot proxy call (`POST /terbet-api/v1/ai/decide`) with strict 5s timeout.
     */
    suspend fun requestAiDecision(snapshotJson: String): Result<String> = withContext(Dispatchers.IO) {
        val prefs = preferencesRepository.getSnapshot()
        val baseUrl = normalizeBaseUrl(prefs.cloudBaseUrl)
            ?: return@withContext Result.failure(IllegalStateException("Cloud URL not configured"))
        if (baseUrl.contains("example.com", ignoreCase = true)) {
            return@withContext Result.failure(IllegalStateException("Placeholder cloud URL"))
        }
        val deviceUuid = preferencesRepository.getOrCreateDeviceUuid()
        val token = getStoredApiToken()
            ?: return@withContext Result.failure(IllegalStateException("Device not yet authenticated"))

        val request = Request.Builder()
            .url("${baseUrl}ai/decide")
            .post(snapshotJson.toRequestBody(jsonMediaType))
            .header("Authorization", "Bearer $token")
            .header("X-Device-UUID", deviceUuid)
            .build()

        runCatching {
            aiClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    error("AI proxy HTTP ${response.code}")
                }
                body
            }
        }
    }

    suspend fun reportException(
        errorType: String,
        providerId: String?,
        gameId: String?,
        details: String
    ) = withContext(Dispatchers.IO) {
        val prefs = preferencesRepository.getSnapshot()
        val baseUrl = normalizeBaseUrl(prefs.cloudBaseUrl) ?: return@withContext
        if (baseUrl.contains("example.com", ignoreCase = true)) return@withContext
        val token = getStoredApiToken() ?: return@withContext
        val deviceUuid = preferencesRepository.getOrCreateDeviceUuid()

        val body = json.encodeToString(
            ExceptionLogRequest(
                errorType = errorType,
                providerId = providerId,
                gameId = gameId,
                appVersion = BuildConfig.VERSION_NAME,
                details = details.take(4000)
            )
        )
        postAuthenticated("${baseUrl}logs/exception", token, deviceUuid, body)
    }

    private fun getAuthenticated(url: String, token: String, deviceUuid: String): Result<String> {
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer $token")
            .header("X-Device-UUID", deviceUuid)
            .build()
        return executeRequest(request)
    }

    private fun postAuthenticated(
        url: String,
        token: String,
        deviceUuid: String,
        bodyJson: String
    ): Result<String> {
        val request = Request.Builder()
            .url(url)
            .post(bodyJson.toRequestBody(jsonMediaType))
            .header("Authorization", "Bearer $token")
            .header("X-Device-UUID", deviceUuid)
            .build()
        return executeRequest(request)
    }

    private fun executeRequest(request: Request): Result<String> = runCatching {
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                error("HTTP ${response.code}: ${body.take(180)}")
            }
            body
        }
    }

    companion object {
        private const val LEDGER_CHUNK_SIZE = 100
        private const val MAX_LEDGER_CHUNKS_PER_RUN = 20
    }
}
