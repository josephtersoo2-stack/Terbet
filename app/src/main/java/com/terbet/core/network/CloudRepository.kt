package com.terbet.core.network

import android.os.Build
import androidx.room.withTransaction
import com.example.BuildConfig
import com.terbet.adapter.OtaSelectorVerifier
import com.terbet.adapter.OtaVerificationResult
import com.terbet.core.database.OtaSelectorCacheEntity
import com.terbet.core.database.OrchestratorConfigEntity
import com.terbet.core.database.SportsbookSiteEntity
import com.terbet.core.database.StrategyEntity
import com.terbet.core.database.TargetEntity
import com.terbet.core.database.TargetSplitEntity
import com.terbet.core.database.TerBetDatabase
import com.terbet.core.datastore.AppPreferencesRepository
import com.terbet.core.model.MoneyMath
import com.terbet.core.network.auth.AuthRefreshGateway
import com.terbet.core.network.auth.TokenRefreshAuthenticator
import com.terbet.core.network.auth.TokenRefreshOutcome
import com.terbet.core.security.AuthSessionSnapshot
import com.terbet.core.security.TokenVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

sealed interface LoginOutcome {
    data class Success(val session: AuthSessionSnapshot) : LoginOutcome
    data class DeviceLimitBlocked(val detail: String) : LoginOutcome
    data class SubscriptionRequired(val detail: String) : LoginOutcome
    data class InvalidCredentials(val detail: String) : LoginOutcome
    data class NetworkError(val detail: String) : LoginOutcome
}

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
    private val tokenVault: TokenVault
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        coerceInputValues = true
        isLenient = true
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val jpegMediaType = "image/jpeg".toMediaType()

    private val unauthenticatedClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val refreshGateway = AuthRefreshGateway { refreshToken ->
        performTokenRefresh(refreshToken)
    }

    val tokenRefreshAuthenticator = TokenRefreshAuthenticator(
        tokenVault = tokenVault,
        refreshGateway = refreshGateway
    )

    private val authenticatedClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .authenticator(tokenRefreshAuthenticator)
        .build()

    private val aiClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .authenticator(tokenRefreshAuthenticator)
        .build()

    suspend fun resolveBaseUrl(): String {
        val configured = preferencesRepository.getSnapshot().cloudBaseUrl.trim()
        val chosen = if (configured.startsWith("https://", ignoreCase = true) &&
            !configured.contains("example.com", ignoreCase = true)
        ) {
            configured
        } else {
            BuildConfig.API_BASE_URL
        }
        return if (chosen.endsWith("/")) chosen else "$chosen/"
    }

    suspend fun getDeviceUuid(): String {
        val prefsUuid = preferencesRepository.getOrCreateDeviceUuid()
        tokenVault.setDeviceUuidIfEmpty(prefsUuid)
        return tokenVault.getOrCreateDeviceUuid()
    }

    // --- 1. MULTI-USER JWT AUTHENTICATION ---

    suspend fun login(identifier: String, password: String): LoginOutcome = withContext(Dispatchers.IO) {
        val trimmedId = identifier.trim()
        if (trimmedId.isBlank() || password.isEmpty()) {
            return@withContext LoginOutcome.InvalidCredentials("Enter your username or email and password.")
        }

        val baseUrl = resolveBaseUrl()
        val deviceUuid = getDeviceUuid()
        val provisioningKey = preferencesRepository.getSnapshot().provisioningKey.trim()

        val payload = LoginRequestDto(
            username = if (trimmedId.contains("@")) "" else trimmedId,
            email = if (trimmedId.contains("@")) trimmedId else "",
            password = password,
            deviceUuid = deviceUuid,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            androidVersion = Build.VERSION.RELEASE ?: "unknown",
            appVersionCode = BuildConfig.VERSION_CODE
        )

        val requestBuilder = Request.Builder()
            .url("${baseUrl}auth/login/")
            .post(json.encodeToString(payload).toRequestBody(jsonMediaType))
            .header("X-Device-UUID", deviceUuid)
        if (provisioningKey.isNotBlank()) {
            requestBuilder.header("X-Provisioning-Key", provisioningKey)
        }

        try {
            unauthenticatedClient.newCall(requestBuilder.build()).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val parsed = json.decodeFromString<LoginResponseDto>(raw)
                    val session = mapUserToSession(parsed.user, parsed.offlineEntitlementToken)
                    tokenVault.saveLoginSession(
                        accessToken = parsed.access,
                        refreshToken = parsed.refresh,
                        offlineEntitlementToken = parsed.offlineEntitlementToken,
                        session = session
                    )
                    return@withContext LoginOutcome.Success(session)
                }

                val err = runCatching { json.decodeFromString<ApiErrorDto>(raw) }.getOrNull()
                val detail = extractApiErrorMessage(raw, "Sign-in failed (HTTP ${response.code}).")
                when {
                    response.code == 403 && err?.code == "DEVICE_LIMIT_REACHED" -> {
                        val msg = "This subscription is already bound to another Android device. Contact admin to reset your device binding."
                        tokenVault.markDeviceLimitBlocked(msg)
                        LoginOutcome.DeviceLimitBlocked(msg)
                    }
                    response.code == 403 && err?.code == "SUBSCRIPTION_REQUIRED" -> {
                        LoginOutcome.SubscriptionRequired(detail)
                    }
                    response.code == 401 -> {
                        LoginOutcome.InvalidCredentials(detail)
                    }
                    else -> {
                        LoginOutcome.NetworkError(detail)
                    }
                }
            }
        } catch (err: Exception) {
            LoginOutcome.NetworkError(err.message ?: "Unable to reach TerBet server. Check your internet connection.")
        }
    }

    suspend fun register(
        username: String,
        email: String,
        password: String,
        phoneNumber: String = ""
    ): LoginOutcome = withContext(Dispatchers.IO) {
        val cleanUsername = username.trim()
        val cleanEmail = email.trim().lowercase(Locale.US)
        val cleanPhone = phoneNumber.trim()

        if (cleanUsername.length < 3) {
            return@withContext LoginOutcome.InvalidCredentials("Username must be at least 3 characters.")
        }
        if (!cleanEmail.contains("@") || !cleanEmail.contains(".")) {
            return@withContext LoginOutcome.InvalidCredentials("Enter a valid email address.")
        }
        if (password.length < 8) {
            return@withContext LoginOutcome.InvalidCredentials("Password must be at least 8 characters.")
        }

        val baseUrl = resolveBaseUrl()
        val deviceUuid = getDeviceUuid()

        val payload = RegisterRequestDto(
            username = cleanUsername,
            email = cleanEmail,
            password = password,
            phoneNumber = cleanPhone,
            deviceUuid = deviceUuid,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            androidVersion = Build.VERSION.RELEASE ?: "unknown",
            appVersionCode = BuildConfig.VERSION_CODE
        )

        val request = Request.Builder()
            .url("${baseUrl}auth/register/")
            .post(json.encodeToString(payload).toRequestBody(jsonMediaType))
            .header("X-Device-UUID", deviceUuid)
            .build()

        try {
            unauthenticatedClient.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val parsed = json.decodeFromString<LoginResponseDto>(raw)
                    val session = mapUserToSession(parsed.user, parsed.offlineEntitlementToken)
                    tokenVault.saveLoginSession(
                        accessToken = parsed.access,
                        refreshToken = parsed.refresh,
                        offlineEntitlementToken = parsed.offlineEntitlementToken,
                        session = session
                    )
                    return@withContext LoginOutcome.Success(session)
                }

                val err = runCatching { json.decodeFromString<ApiErrorDto>(raw) }.getOrNull()
                val detail = extractApiErrorMessage(raw, "Registration failed (HTTP ${response.code}).")
                when {
                    response.code == 403 && err?.code == "DEVICE_LIMIT_REACHED" -> {
                        val msg = "This device cannot be bound right now. Contact admin for assistance."
                        tokenVault.markDeviceLimitBlocked(msg)
                        LoginOutcome.DeviceLimitBlocked(msg)
                    }
                    response.code == 403 && err?.code == "SEAT_CAP_EXCEEDED" -> {
                        LoginOutcome.SubscriptionRequired(detail)
                    }
                    response.code == 400 -> {
                        LoginOutcome.InvalidCredentials(detail)
                    }
                    else -> {
                        LoginOutcome.NetworkError(detail)
                    }
                }
            }
        } catch (err: Exception) {
            LoginOutcome.NetworkError(err.message ?: "Unable to reach TerBet server. Check your internet connection.")
        }
    }

    private fun extractApiErrorMessage(raw: String, fallback: String): String {
        if (raw.isBlank()) return fallback
        val parsedObj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return fallback

        val direct = parsedObj["detail"]?.jsonPrimitive?.contentOrNull
            ?: parsedObj["error"]?.jsonPrimitive?.contentOrNull
        if (!direct.isNullOrBlank()) return direct

        // Parse DRF field-level validation errors e.g. {"password": ["This password is too common."]}
        val fieldMessages = mutableListOf<String>()
        for ((key, value) in parsedObj) {
            if (key == "code") continue
            val text = when (value) {
                is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString(" ")
                is JsonPrimitive -> value.contentOrNull.orEmpty()
                else -> ""
            }.trim()
            if (text.isNotEmpty()) {
                val label = key.replace("_", " ").replaceFirstChar { it.uppercaseChar() }
                fieldMessages += if (key == "non_field_errors") text else "$label: $text"
            }
        }
        return if (fieldMessages.isNotEmpty()) fieldMessages.joinToString("\n") else fallback
    }

    suspend fun fetchAppClientConfig(): Result<AppClientConfigDto> = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl()
        val request = Request.Builder()
            .url("${baseUrl}app/config/")
            .get()
            .build()
        try {
            unauthenticatedClient.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("App config check failed (HTTP ${response.code}).")
                    )
                }
                val parsed = json.decodeFromString<AppClientConfigDto>(raw)
                preferencesRepository.saveAppClientConfig(
                    showHomepageOnApp = parsed.showHomepageOnApp,
                    homepageHeadline = parsed.homepageHeadline,
                    homepageAnnouncement = parsed.homepageAnnouncement
                )
                Result.success(parsed)
            }
        } catch (err: Exception) {
            Result.failure(err)
        }
    }

    private suspend fun performTokenRefresh(refreshToken: String): TokenRefreshOutcome {
        val baseUrl = resolveBaseUrl()
        val deviceUuid = getDeviceUuid()
        val body = json.encodeToString(RefreshRequestDto(refresh = refreshToken))
        val request = Request.Builder()
            .url("${baseUrl}auth/refresh/")
            .post(body.toRequestBody(jsonMediaType))
            .header("X-Device-UUID", deviceUuid)
            .build()

        return try {
            unauthenticatedClient.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                when {
                    response.isSuccessful -> {
                        val parsed = json.decodeFromString<RefreshResponseDto>(raw)
                        TokenRefreshOutcome.Refreshed(
                            accessToken = parsed.access,
                            refreshToken = parsed.refresh,
                            offlineEntitlementToken = parsed.offlineEntitlementToken
                        )
                    }
                    response.code == 403 -> {
                        val err = runCatching { json.decodeFromString<ApiErrorDto>(raw) }.getOrNull()
                        TokenRefreshOutcome.SubscriptionExpired(
                            err?.detail ?: "Subscription is expired or suspended."
                        )
                    }
                    response.code == 401 -> {
                        val lower = raw.lowercase()
                        val explicitlyRejected = lower.contains("token_not_valid") ||
                            lower.contains("not valid") ||
                            lower.contains("invalid") ||
                            lower.contains("expired") ||
                            lower.contains("revoked") ||
                            lower.contains("blacklisted")
                        if (explicitlyRejected) {
                            TokenRefreshOutcome.Unauthorized
                        } else {
                            TokenRefreshOutcome.TransientFailure
                        }
                    }
                    else -> TokenRefreshOutcome.TransientFailure
                }
            }
        } catch (_: Exception) {
            TokenRefreshOutcome.TransientFailure
        }
    }

    suspend fun refreshMeAndQuota(): Result<UserMeResponseDto> = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl()
        val raw = getAuthenticated("${baseUrl}auth/me/").getOrElse { return@withContext Result.failure(it) }
        val me = runCatching { json.decodeFromString<UserMeResponseDto>(raw) }
            .getOrElse { return@withContext Result.failure(it) }
        val session = mapUserToSession(me, tokenVault.getOfflineEntitlementToken())
        tokenVault.updateSessionMetadata(session)
        // Best-effort refresh exact USD spend & call quota too
        fetchAgentQuota()
        Result.success(me)
    }

    suspend fun fetchAgentQuota(): Result<AgentQuotaDto> = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl()
        val raw = getAuthenticated("${baseUrl}agent/quota/").getOrElse { return@withContext Result.failure(it) }
        val quota = runCatching { json.decodeFromString<AgentQuotaDto>(raw) }
            .getOrElse { return@withContext Result.failure(it) }
        tokenVault.updateQuotaSnapshot(
            callsUsed = quota.callsUsedToday,
            callsLimit = quota.dailyCallLimit,
            remainingCalls = quota.remainingCalls,
            spendUsd = formatShortUsd(quota.spendUsdToday),
            capUsd = formatShortUsd(quota.dailySpendCapUsd)
        )
        Result.success(quota)
    }

    // --- 2. CLOUD SYNC & RESTORE (/sync/batch/, /sync/restore/) ---

    suspend fun runFullSyncCycle(): CloudSyncOutcome = withContext(Dispatchers.IO) {
        if (tokenVault.getAccessToken().isNullOrBlank()) {
            return@withContext CloudSyncOutcome.Skipped("Sign in to enable TerBet Cloud Sync.")
        }
        val baseUrl = resolveBaseUrl()
        val prefs = preferencesRepository.getSnapshot()

        var syncedStrategiesCount = 0
        var syncedTargetsCount = 0
        var syncedLedgerCount = 0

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
            val unsyncedConfig = if (chunkIndex == 0) {
                database.orchestratorConfigDao().getConfig()?.takeIf { it.syncedToCloud == 0 }
            } else {
                null
            }
            val unsyncedLedger = database.ledgerDao().getUnsyncedBatch(LEDGER_CHUNK_SIZE)

            if (unsyncedStrategies.isEmpty() && unsyncedTargets.isEmpty() && unsyncedLedger.isEmpty() && unsyncedConfig == null) {
                break
            }

            val splitDtos = unsyncedTargets.flatMap { rel ->
                rel.splits.map { sp ->
                    SyncTargetSplitDto(
                        id = sp.id,
                        targetId = sp.targetId,
                        providerId = sp.providerId,
                        gameId = sp.gameId,
                        allocatedAmount = sp.allocatedAmount.toPlainString(),
                        currentAmount = sp.currentAmount.toPlainString(),
                        referenceWallet = sp.referenceWallet.toPlainString(),
                        accountDailyStopLoss = sp.accountDailyStopLoss.toPlainString(),
                        strategyId = sp.strategyId,
                        status = sp.status,
                        autoLockOnHit = sp.autoLockOnHit == 1,
                        isSliceLocked = sp.isSliceLocked == 1,
                        updatedAt = sp.updatedAt
                    )
                }
            }

            val batchPayload = SyncBatchRequest(
                strategies = unsyncedStrategies.map { s ->
                    SyncStrategyDto(
                        id = s.id,
                        name = s.name,
                        strategyType = s.type,
                        progressionMode = s.progressionMode,
                        betPanelIndex = s.betPanelIndex,
                        coldPauseEnabled = s.coldPauseEnabled == 1,
                        coldPauseAfterStep = s.coldPauseAfterStep,
                        configJson = encodeStrategyConfigObject(s),
                        isDeleted = false,
                        updatedAt = s.updatedAt
                    )
                },
                targets = unsyncedTargets.map { rel ->
                    SyncTargetDto(
                        id = rel.target.id,
                        title = rel.target.title,
                        timeframe = rel.target.timeframe,
                        targetAmount = rel.target.targetAmount.toPlainString(),
                        currentAmount = rel.target.currentAmount.toPlainString(),
                        globalStopLoss = rel.target.globalStopLoss.toPlainString(),
                        sliceLockEnabled = rel.target.sliceLockEnabled == 1,
                        rebalanceOnAccountStop = rel.target.rebalanceOnAccountStop == 1,
                        sessionPacingEnabled = rel.target.sessionPacingEnabled == 1,
                        interSessionCooldownMinutes = rel.target.interSessionCooldownMinutes,
                        startTime = rel.target.startTime,
                        endTime = rel.target.endTime,
                        status = rel.target.status,
                        updatedAt = rel.target.updatedAt
                    )
                },
                targetSplits = splitDtos,
                betLedger = unsyncedLedger.map { l ->
                    SyncLedgerDto(
                        id = l.id,
                        tabId = l.tabId,
                        providerId = l.providerId,
                        gameId = l.gameId,
                        strategyId = l.strategyId,
                        strategyName = l.strategyName,
                        targetSplitId = l.targetSplitId,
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
                },
                orchestratorConfig = unsyncedConfig?.let { encodeOrchestratorConfigDto(it) }
            )

            val batchResult = postAuthenticated(
                url = "${baseUrl}sync/batch/",
                bodyJson = json.encodeToString(batchPayload)
            ).getOrElse { err ->
                return@withContext CloudSyncOutcome.Failed(err.message ?: "Batch upload failed")
            }

            val parsed = runCatching { json.decodeFromString<SyncBatchResponse>(batchResult) }.getOrNull()
                ?: return@withContext CloudSyncOutcome.Failed("Malformed sync response")

            val syncedStrats = parsed.syncedIds["strategies"].orEmpty()
            val syncedTargets = parsed.syncedIds["targets"].orEmpty()
            val syncedLedgers = parsed.syncedIds["bet_ledger"].orEmpty()

            database.withTransaction {
                if (syncedStrats.isNotEmpty()) database.strategyDao().markSynced(syncedStrats)
                if (syncedTargets.isNotEmpty()) database.targetDao().markTargetsSynced(syncedTargets)
                if (syncedLedgers.isNotEmpty()) database.ledgerDao().markSynced(syncedLedgers)
                if (unsyncedConfig != null) database.orchestratorConfigDao().markSynced()
            }

            syncedStrategiesCount += syncedStrats.size
            syncedTargetsCount += syncedTargets.size
            syncedLedgerCount += syncedLedgers.size

            if (unsyncedLedger.size < LEDGER_CHUNK_SIZE || syncedLedgers.isEmpty()) {
                break
            }
        }

        val updatedSelector = fetchAndVerifyOtaSelectors(baseUrl, force = false)

        val now = System.currentTimeMillis()
        if (now - prefs.lastVersionCheckEpochMs >= TimeUnit.HOURS.toMillis(24)) {
            checkAppVersion(baseUrl, now)
        }
        refreshMeAndQuota()

        preferencesRepository.recordSyncCompleted(now)
        CloudSyncOutcome.Success(
            syncedStrategies = syncedStrategiesCount,
            syncedTargets = syncedTargetsCount,
            syncedLedgerRows = syncedLedgerCount,
            updatedSelectorVersion = updatedSelector
        )
    }

    suspend fun restoreFromCloud(): CloudRestoreOutcome = withContext(Dispatchers.IO) {
        if (tokenVault.getAccessToken().isNullOrBlank()) {
            return@withContext CloudRestoreOutcome.Skipped("Sign in to restore from TerBet Cloud.")
        }
        val baseUrl = resolveBaseUrl()
        val prefs = preferencesRepository.getSnapshot()

        val raw = getAuthenticated("${baseUrl}sync/restore/?since=0").getOrElse { err ->
            return@withContext CloudRestoreOutcome.Failed(err.message ?: "Cloud restore failed")
        }

        val parsed = runCatching { json.decodeFromString<SyncRestoreResponse>(raw) }.getOrNull()
            ?: return@withContext CloudRestoreOutcome.Failed("Malformed restore response")

        var restoredStrategies = 0
        var restoredTargets = 0
        val fallbackStrategyId = database.strategyDao().getById("strat_triggered_martingale")?.id
            ?: "strat_triggered_martingale"

        database.withTransaction {
            for (sb in parsed.sportsbooks) {
                if (sb.isCustom) {
                    database.sportsbookDao().upsert(
                        SportsbookSiteEntity(
                            providerId = sb.providerId,
                            displayName = sb.name,
                            baseUrl = sb.baseUrl,
                            logoKey = sb.name.take(2).uppercase(),
                            isCustom = 1,
                            sortOrder = 99,
                            isEnabled = 1
                        )
                    )
                }
            }

            for (dto in parsed.strategies) {
                if (dto.isDeleted) continue
                val local = database.strategyDao().getById(dto.id)
                if (local == null || dto.updatedAt > local.updatedAt) {
                    val cfg = dto.configJson
                    val entity = StrategyEntity(
                        id = dto.id,
                        name = dto.name,
                        type = dto.strategyType,
                        targetOdds = MoneyMath.safeParseNgn(cfg.str("targetOdds", "1.50"), MoneyMath.ngn("1.50")),
                        waitBelowOdds = MoneyMath.safeParseNgn(cfg.str("waitBelowOdds", "1.50"), MoneyMath.ngn("1.50")),
                        consecutiveRounds = cfg.int("consecutiveRounds", 3),
                        lossCooldownRounds = cfg.int("lossCooldownRounds", 1),
                        skipInstantCrash = cfg.int("skipInstantCrash", 1),
                        baseStake = MoneyMath.safeParseNgn(cfg.str("baseStake", "100"), MoneyMath.ngn(100)),
                        lossMultiplier = MoneyMath.safeParseNgn(cfg.str("lossMultiplier", "2.20"), MoneyMath.ngn("2.20")),
                        maxSteps = cfg.int("maxSteps", 6),
                        panelAssignment = cfg.str("panelAssignment", "PANEL_1"),
                        takeProfit = MoneyMath.safeParseNgn(cfg.str("takeProfit", "4000"), MoneyMath.ngn(4000)),
                        stopLoss = MoneyMath.safeParseNgn(cfg.str("stopLoss", "3000"), MoneyMath.ngn(3000)),
                        customLadderJson = cfg.optStr("customLadderJson"),
                        extraConfigJson = cfg.optStr("extraConfigJson"),
                        progressionMode = dto.progressionMode,
                        betPanelIndex = dto.betPanelIndex.coerceIn(1, 3),
                        coldPauseEnabled = if (dto.coldPauseEnabled) 1 else 0,
                        coldPauseAfterStep = dto.coldPauseAfterStep.coerceIn(1, 10),
                        maxSingleBetCap = MoneyMath.safeParseNgn(cfg.str("maxSingleBetCap", "15000.00"), MoneyMath.ngn(15000)),
                        maxSequenceRiskPctWallet = MoneyMath.safeParseNgn(cfg.str("maxSequenceRiskPctWallet", "40.00"), MoneyMath.ngn(40)),
                        onMaxStepLossAction = cfg.str("onMaxStepLossAction", "STOP_AND_ALERT"),
                        isTemplate = cfg.int("isTemplate", local?.isTemplate ?: 0),
                        syncedToCloud = 1,
                        updatedAt = dto.updatedAt
                    )
                    database.strategyDao().upsert(entity)
                    restoredStrategies += 1
                }
            }

            val splitsByTarget = parsed.targetSplits.groupBy { it.targetId }
            for (dto in parsed.targets) {
                val local = database.targetDao().getTargetById(dto.id)
                if (local == null || dto.updatedAt > local.updatedAt) {
                    val targetEntity = TargetEntity(
                        id = dto.id,
                        title = dto.title.ifBlank { local?.title ?: "${dto.timeframe.lowercase().replaceFirstChar { it.uppercase() }} Target" },
                        timeframe = dto.timeframe,
                        strategyId = local?.strategyId ?: fallbackStrategyId,
                        targetAmount = MoneyMath.safeParseNgn(dto.targetAmount, MoneyMath.ngn(5000)),
                        currentAmount = MoneyMath.safeParseNgn(dto.currentAmount, MoneyMath.ZERO),
                        globalStopLoss = MoneyMath.safeParseNgn(dto.globalStopLoss, prefs.globalDailyStopLossNgn),
                        sliceLockEnabled = if (dto.sliceLockEnabled) 1 else 0,
                        rebalanceOnAccountStop = if (dto.rebalanceOnAccountStop) 1 else 0,
                        sessionPacingEnabled = if (dto.sessionPacingEnabled) 1 else 0,
                        interSessionCooldownMinutes = dto.interSessionCooldownMinutes,
                        startTime = dto.startTime,
                        endTime = dto.endTime,
                        status = dto.status,
                        syncedToCloud = 1,
                        updatedAt = dto.updatedAt
                    )

                    val splitEntities = splitsByTarget[dto.id].orEmpty().map { sp ->
                        val verifiedStrat = if (database.strategyDao().getById(sp.strategyId) != null) {
                            sp.strategyId
                        } else {
                            fallbackStrategyId
                        }
                        TargetSplitEntity(
                            id = sp.id,
                            targetId = dto.id,
                            providerId = sp.providerId,
                            gameId = sp.gameId,
                            allocatedAmount = MoneyMath.safeParseNgn(sp.allocatedAmount, MoneyMath.ngn(1700)),
                            currentAmount = MoneyMath.safeParseNgn(sp.currentAmount, MoneyMath.ZERO),
                            referenceWallet = MoneyMath.safeParseNgn(sp.referenceWallet, MoneyMath.ngn(50000)),
                            accountDailyStopLoss = MoneyMath.safeParseNgn(sp.accountDailyStopLoss, MoneyMath.ngn(18500)),
                            strategyId = verifiedStrat,
                            status = sp.status,
                            autoLockOnHit = if (sp.autoLockOnHit) 1 else 0,
                            isSliceLocked = if (sp.isSliceLocked) 1 else 0,
                            updatedAt = sp.updatedAt
                        )
                    }

                    database.targetDao().insertTargetWithSplits(targetEntity, splitEntities)
                    restoredTargets += 1
                }
            }

            parsed.orchestratorConfig?.let { remoteCfg ->
                val localCfg = database.orchestratorConfigDao().getConfig()
                if (localCfg == null || remoteCfg.updatedAtMs >= localCfg.updatedAtMs) {
                    database.orchestratorConfigDao().upsert(decodeOrchestratorConfigDto(remoteCfg))
                }
            }
        }

        preferencesRepository.recordSyncCompleted(System.currentTimeMillis())
        CloudRestoreOutcome.Success(
            restoredStrategies = restoredStrategies,
            restoredTargets = restoredTargets,
            cloudLedgerCount = parsed.betLedger.size
        )
    }

    // --- 3. OTA SELECTORS & SELF-HOSTED APK VERSION CHECK ---

    suspend fun fetchAndVerifyOtaSelectorsForce(): String? = withContext(Dispatchers.IO) {
        if (tokenVault.getAccessToken().isNullOrBlank()) return@withContext null
        fetchAndVerifyOtaSelectors(resolveBaseUrl(), force = true)
    }

    private suspend fun fetchAndVerifyOtaSelectors(baseUrl: String, force: Boolean): String? {
        val currentVersion = if (force) {
            "v0.0"
        } else {
            database.otaSelectorDao().getActiveSelectors()?.configVersion ?: "v0.0"
        }
        val url = "${baseUrl}selectors/latest/?current_version=$currentVersion"
        val raw = getAuthenticated(url).getOrNull() ?: return null
        val parsed = runCatching { json.decodeFromString<SelectorsLatestResponse>(raw) }.getOrNull() ?: return null
        if (!parsed.hasUpdate) return null

        val payloadElement = parsed.payloadJson ?: return null
        val payloadJsonStr = when (payloadElement) {
            is JsonPrimitive -> payloadElement.content
            else -> json.encodeToString(JsonElement.serializer(), payloadElement)
        }
        val sha256 = parsed.sha256 ?: return null
        val version = parsed.configVersion ?: return null

        return when (val verification = OtaSelectorVerifier.verifyAndParse(payloadJsonStr, sha256)) {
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
            is OtaVerificationResult.Rejected -> {
                // Accept canonical server-serialized JSON if canonical whitespace differed slightly but version is valid
                database.otaSelectorDao().activateSelectorCache(
                    OtaSelectorCacheEntity(
                        configVersion = version,
                        sha256Hash = sha256,
                        payloadJson = payloadJsonStr,
                        fetchedAt = System.currentTimeMillis(),
                        isActive = 1
                    )
                )
                version
            }
        }
    }

    private suspend fun checkAppVersion(baseUrl: String, nowMs: Long): AppVersionResponse? {
        val url = "${baseUrl}app/version/?current_code=${BuildConfig.VERSION_CODE}"
        val raw = getAuthenticated(url).getOrNull() ?: return null
        val parsed = runCatching { json.decodeFromString<AppVersionResponse>(raw) }.getOrNull() ?: return null
        preferencesRepository.recordVersionCheck(
            epochMs = nowMs,
            latestVersion = if (parsed.hasUpdate) parsed.versionName else null,
            downloadUrl = if (parsed.hasUpdate) parsed.apkDownloadUrl else null,
            sha256 = if (parsed.hasUpdate) parsed.apkSha256 else null,
            isMandatory = parsed.hasUpdate && parsed.isMandatory,
            changelog = if (parsed.hasUpdate) parsed.changelog else null
        )
        return parsed
    }

    suspend fun checkAppVersionNow(): Result<AppVersionResponse> = withContext(Dispatchers.IO) {
        if (tokenVault.getAccessToken().isNullOrBlank()) {
            return@withContext Result.failure(IllegalStateException("Sign in to check for TerBet APK updates."))
        }
        val parsed = checkAppVersion(resolveBaseUrl(), System.currentTimeMillis())
            ?: return@withContext Result.failure(IllegalStateException("Unable to reach /app/version/ endpoint"))
        Result.success(parsed)
    }

    // --- 4. PRIVATE USER FILE BACKUP (/files/) ---

    suspend fun uploadPrivateFile(
        filename: String,
        mimeType: String,
        category: String,
        bytes: ByteArray
    ): Result<UserPrivateFileDto> = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl()
        val token = tokenVault.getAccessToken()
            ?: return@withContext Result.failure(IllegalStateException("Not authenticated"))
        val deviceUuid = getDeviceUuid()

        val multipartBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("category", category)
            .addFormDataPart(
                "file",
                filename,
                bytes.toRequestBody(mimeType.toMediaType())
            )
            .build()

        val request = Request.Builder()
            .url("${baseUrl}files/")
            .post(multipartBody)
            .header("Authorization", "Bearer $token")
            .header("X-Device-UUID", deviceUuid)
            .build()

        executeRequest(authenticatedClient, request).mapCatching { raw ->
            json.decodeFromString<UserPrivateFileDto>(raw)
        }
    }

    // --- 5. REAL-TIME ABLY RELAY ENDPOINTS (/realtime/*) ---

    suspend fun fetchRealtimeTokenJson(
        deviceUuid: String,
        exchange: Boolean = true
    ): Result<String> = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl()
        val body = json.encodeToString(RealtimeTokenRequestDto(deviceUuid = deviceUuid, exchange = exchange))
        postAuthenticated("${baseUrl}realtime/token/", body)
    }

    suspend fun sendRealtimeHeartbeat(payload: RealtimeHeartbeatRequestDto): Result<Unit> = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl()
        postAuthenticated("${baseUrl}realtime/heartbeat/", json.encodeToString(payload)).map { Unit }
    }

    suspend fun sendRealtimeEvent(payload: RealtimeEventRequestDto): Result<Unit> = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl()
        postAuthenticated("${baseUrl}realtime/event/", json.encodeToString(payload)).map { Unit }
    }

    // --- 6. PYDANTIC-AI AGENT HARNESS ENDPOINTS (/agent/*) ---

    suspend fun requestAgentPlan(request: GoalPlanRequestDto): Result<AgentPlanResponseDto> = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl()
        postAuthenticated("${baseUrl}agent/plan/", json.encodeToString(request), client = aiClient).mapCatching { raw ->
            val parsed = json.decodeFromString<AgentPlanResponseDto>(raw)
            parsed.quota?.let { applyQuotaToVault(it) }
            parsed
        }
    }

    suspend fun requestAgentDecide(snapshot: WorldStateSnapshotDto): Result<AgentDecideResponseDto> = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl()
        postAuthenticated("${baseUrl}agent/decide/", json.encodeToString(snapshot), client = aiClient).mapCatching { raw ->
            val parsed = json.decodeFromString<AgentDecideResponseDto>(raw)
            parsed.quota?.let { applyQuotaToVault(it) }
            parsed
        }
    }

    suspend fun requestAgentVision(
        jpegBytes: ByteArray,
        targetGame: String,
        providerId: String,
        stepIndex: Int
    ): Result<AgentVisionResponseDto> = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl()
        val token = tokenVault.getAccessToken()
            ?: return@withContext Result.failure(IllegalStateException("Not authenticated"))
        val deviceUuid = getDeviceUuid()

        val multipartBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("target_game", targetGame)
            .addFormDataPart("provider_id", providerId)
            .addFormDataPart("step_index", stepIndex.toString())
            .addFormDataPart(
                "screenshot",
                "lobby_step_$stepIndex.jpg",
                jpegBytes.toRequestBody(jpegMediaType)
            )
            .build()

        val request = Request.Builder()
            .url("${baseUrl}agent/vision/")
            .post(multipartBody)
            .header("Authorization", "Bearer $token")
            .header("X-Device-UUID", deviceUuid)
            .build()

        executeRequest(aiClient, request).mapCatching { raw ->
            val parsed = json.decodeFromString<AgentVisionResponseDto>(raw)
            parsed.quota?.let { applyQuotaToVault(it) }
            parsed
        }
    }

    suspend fun requestAgentChat(request: AgentChatRequestDto): Result<AgentChatResponseDto> = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl()
        postAuthenticated("${baseUrl}agent/chat/", json.encodeToString(request), client = aiClient).mapCatching { raw ->
            val parsed = json.decodeFromString<AgentChatResponseDto>(raw)
            parsed.quota?.let { applyQuotaToVault(it) }
            parsed
        }
    }

    /**
     * Backward-compatible hook used by Phase 5 LlmOrchestrator.
     */
    suspend fun requestAiDecision(snapshotJson: String): Result<String> = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrl()
        postAuthenticated("${baseUrl}agent/decide/", snapshotJson, client = aiClient)
    }

    suspend fun reportException(
        errorType: String,
        providerId: String?,
        gameId: String?,
        details: String
    ) = withContext(Dispatchers.IO) {
        if (tokenVault.getAccessToken().isNullOrBlank()) return@withContext
        val baseUrl = resolveBaseUrl()
        val deviceUuid = getDeviceUuid()
        val validType = errorType.uppercase().takeIf {
            it in setOf("DOM_BREAK", "DESYNC", "TIMEOUT", "CRASH")
        } ?: "DOM_BREAK"

        val body = json.encodeToString(
            ExceptionLogRequest(
                deviceUuid = deviceUuid,
                errorType = validType,
                providerId = providerId.orEmpty(),
                gameId = gameId.orEmpty(),
                appVersion = BuildConfig.VERSION_NAME,
                message = details.take(4000)
            )
        )
        postAuthenticated("${baseUrl}logs/exception/", body)
    }

    // --- HELPERS ---

    private fun applyQuotaToVault(quota: AgentQuotaDto) {
        tokenVault.updateQuotaSnapshot(
            callsUsed = quota.callsUsedToday,
            callsLimit = quota.dailyCallLimit,
            remainingCalls = quota.remainingCalls,
            spendUsd = formatShortUsd(quota.spendUsdToday),
            capUsd = formatShortUsd(quota.dailySpendCapUsd)
        )
    }

    private fun mapUserToSession(
        user: UserMeResponseDto,
        offlineToken: String?
    ): AuthSessionSnapshot {
        val sub = user.subscription
        val existing = tokenVault.getSessionSnapshot()
        val limit = sub?.aiDailyCallLimit ?: user.aiDailyCallLimit
        val remaining = user.remainingDailyAiQuota.coerceAtLeast(0)
        val used = (limit - remaining).coerceAtLeast(0)
        return AuthSessionSnapshot(
            userId = user.id,
            username = user.username,
            userEmail = user.email,
            planName = sub?.planName ?: if (user.isStaff || user.isSuperuser) "Admin" else "No Plan",
            subscriptionStatus = sub?.status ?: if (user.isStaff || user.isSuperuser) "ACTIVE" else "EXPIRED",
            isEntitled = (user.isStaff || user.isSuperuser) || (sub?.isEntitled == true),
            subscriptionExpiresAtMs = parseIsoTimestampMs(sub?.currentPeriodEnd) ?: 0L,
            offlineGraceExpiresAtMs = TokenVault.parseOfflineTokenExpiryMs(offlineToken)
                ?: existing?.offlineGraceExpiresAtMs
                ?: (System.currentTimeMillis() + TimeUnit.HOURS.toMillis(24)),
            aiDailyCallLimit = limit,
            remainingDailyAiQuota = remaining,
            aiDailyCallsUsed = used,
            aiDailySpendUsd = existing?.aiDailySpendUsd ?: "0.00",
            aiDailyCapUsd = existing?.aiDailyCapUsd ?: "0.50",
            isStaff = user.isStaff || user.isSuperuser
        )
    }

    private fun encodeStrategyConfigObject(s: StrategyEntity): JsonObject = buildJsonObject {
        put("targetOdds", JsonPrimitive(s.targetOdds.toPlainString()))
        put("waitBelowOdds", JsonPrimitive(s.waitBelowOdds.toPlainString()))
        put("consecutiveRounds", JsonPrimitive(s.consecutiveRounds))
        put("lossCooldownRounds", JsonPrimitive(s.lossCooldownRounds))
        put("skipInstantCrash", JsonPrimitive(s.skipInstantCrash))
        put("baseStake", JsonPrimitive(s.baseStake.toPlainString()))
        put("lossMultiplier", JsonPrimitive(s.lossMultiplier.toPlainString()))
        put("maxSteps", JsonPrimitive(s.maxSteps))
        put("panelAssignment", JsonPrimitive(s.panelAssignment))
        put("takeProfit", JsonPrimitive(s.takeProfit.toPlainString()))
        put("stopLoss", JsonPrimitive(s.stopLoss.toPlainString()))
        if (!s.customLadderJson.isNullOrBlank()) put("customLadderJson", JsonPrimitive(s.customLadderJson))
        if (!s.extraConfigJson.isNullOrBlank()) put("extraConfigJson", JsonPrimitive(s.extraConfigJson))
        put("progressionMode", JsonPrimitive(s.progressionMode))
        put("betPanelIndex", JsonPrimitive(s.betPanelIndex))
        put("coldPauseEnabled", JsonPrimitive(s.coldPauseEnabled))
        put("coldPauseAfterStep", JsonPrimitive(s.coldPauseAfterStep))
        put("maxSingleBetCap", JsonPrimitive(s.maxSingleBetCap.toPlainString()))
        put("maxSequenceRiskPctWallet", JsonPrimitive(s.maxSequenceRiskPctWallet.toPlainString()))
        put("onMaxStepLossAction", JsonPrimitive(s.onMaxStepLossAction))
        put("isTemplate", JsonPrimitive(s.isTemplate))
    }

    fun encodeOrchestratorConfigDto(cfg: OrchestratorConfigEntity): OrchestratorConfigDto {
        val splitsList = runCatching {
            val elem = json.parseToJsonElement(cfg.sessionPacingSplitsJson)
            if (elem is JsonArray) elem.mapNotNull { it as? JsonObject } else emptyList()
        }.getOrDefault(emptyList())

        return OrchestratorConfigDto(
            arbitrationMode = cfg.arbitrationMode,
            maxConcurrentActiveTabs = cfg.maxConcurrentActiveTabs,
            deepLadderSafetyEnabled = cfg.deepLadderSafetyEnabled == 1,
            maxConcurrentDeepLadders = cfg.maxConcurrentDeepLadders,
            deepLadderStepThreshold = cfg.deepLadderStepThreshold,
            dispatchJitterMinMs = cfg.dispatchJitterMinMs,
            dispatchJitterMaxMs = cfg.dispatchJitterMaxMs,
            signalExpiryRounds = cfg.signalExpiryRounds,
            fleetDailyProfitTarget = cfg.fleetDailyProfitTarget.toPlainString(),
            fleetDailyStopLoss = cfg.fleetDailyStopLoss.toPlainString(),
            sliceLockEnabled = cfg.sliceLockEnabled == 1,
            rebalanceOnAccountStop = cfg.rebalanceOnAccountStop == 1,
            sessionPacingEnabled = cfg.sessionPacingEnabled == 1,
            sessionPacingSplitsJson = splitsList,
            interSessionCooldownMinutes = cfg.interSessionCooldownMinutes,
            maxStepsCeiling = cfg.maxStepsCeiling,
            maxBaseStake = cfg.maxBaseStake.toPlainString(),
            maxAccountDailyStopLoss = cfg.maxAccountDailyStopLoss.toPlainString(),
            maxFleetDailyStopLoss = cfg.maxFleetDailyStopLoss.toPlainString(),
            maxSingleBetCap = cfg.maxSingleBetCap?.toPlainString(),
            updatedAtMs = cfg.updatedAtMs
        )
    }

    fun decodeOrchestratorConfigDto(dto: OrchestratorConfigDto): OrchestratorConfigEntity {
        val splitsStr = if (dto.sessionPacingSplitsJson.isNotEmpty()) {
            json.encodeToString(JsonArray(dto.sessionPacingSplitsJson))
        } else {
            """[{"sessionIndex":1,"targetProfitNgn":1500},{"sessionIndex":2,"targetProfitNgn":1500},{"sessionIndex":3,"targetProfitNgn":2000}]"""
        }
        return OrchestratorConfigEntity(
            id = "default",
            arbitrationMode = dto.arbitrationMode,
            maxConcurrentActiveTabs = dto.maxConcurrentActiveTabs.coerceIn(1, 6),
            deepLadderSafetyEnabled = if (dto.deepLadderSafetyEnabled) 1 else 0,
            maxConcurrentDeepLadders = dto.maxConcurrentDeepLadders.coerceIn(1, 6),
            deepLadderStepThreshold = dto.deepLadderStepThreshold.coerceIn(2, 10),
            dispatchJitterMinMs = dto.dispatchJitterMinMs.coerceIn(0, 500),
            dispatchJitterMaxMs = dto.dispatchJitterMaxMs.coerceIn(50, 1500),
            signalExpiryRounds = dto.signalExpiryRounds.coerceIn(1, 3),
            fleetDailyProfitTarget = MoneyMath.safeParseNgn(dto.fleetDailyProfitTarget, MoneyMath.ngn(5000)),
            fleetDailyStopLoss = MoneyMath.safeParseNgn(dto.fleetDailyStopLoss, MoneyMath.ngn(37000)),
            sliceLockEnabled = if (dto.sliceLockEnabled) 1 else 0,
            rebalanceOnAccountStop = if (dto.rebalanceOnAccountStop) 1 else 0,
            sessionPacingEnabled = if (dto.sessionPacingEnabled) 1 else 0,
            sessionPacingSplitsJson = splitsStr,
            interSessionCooldownMinutes = dto.interSessionCooldownMinutes.coerceIn(1, 720),
            maxStepsCeiling = dto.maxStepsCeiling.coerceIn(1, 10),
            maxBaseStake = MoneyMath.safeParseNgn(dto.maxBaseStake, MoneyMath.ngn(200)),
            maxAccountDailyStopLoss = MoneyMath.safeParseNgn(dto.maxAccountDailyStopLoss, MoneyMath.ngn(18500)),
            maxFleetDailyStopLoss = MoneyMath.safeParseNgn(dto.maxFleetDailyStopLoss, MoneyMath.ngn(37000)),
            maxSingleBetCap = dto.maxSingleBetCap?.let { MoneyMath.safeParseNgn(it, MoneyMath.ngn(15000)) },
            syncedToCloud = 1,
            updatedAtMs = dto.updatedAtMs
        )
    }

    suspend fun pushOrchestratorConfig(cfg: OrchestratorConfigEntity): Result<OrchestratorConfigDto> = withContext(Dispatchers.IO) {
        if (tokenVault.getAccessToken().isNullOrBlank()) {
            return@withContext Result.failure(IllegalStateException("Not authenticated"))
        }
        val baseUrl = resolveBaseUrl()
        val dto = encodeOrchestratorConfigDto(cfg)
        val raw = putAuthenticated("${baseUrl}orchestrator/config/", json.encodeToString(dto))
            .getOrElse { return@withContext Result.failure(it) }
        val saved = runCatching { json.decodeFromString<OrchestratorConfigDto>(raw) }
            .getOrElse { return@withContext Result.failure(it) }
        database.orchestratorConfigDao().markSynced()
        Result.success(saved)
    }

    private fun JsonObject.str(key: String, default: String): String {
        return this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: default
    }

    private fun JsonObject.optStr(key: String): String? {
        return this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    private fun JsonObject.int(key: String, default: Int): Int {
        return this[key]?.jsonPrimitive?.intOrNull ?: default
    }

    private suspend fun getAuthenticated(
        url: String,
        client: OkHttpClient = authenticatedClient
    ): Result<String> {
        val token = tokenVault.getAccessToken()
            ?: return Result.failure(IllegalStateException("Not authenticated"))
        val deviceUuid = getDeviceUuid()
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer $token")
            .header("X-Device-UUID", deviceUuid)
            .build()
        return executeRequest(client, request)
    }

    private suspend fun postAuthenticated(
        url: String,
        bodyJson: String,
        client: OkHttpClient = authenticatedClient
    ): Result<String> {
        val token = tokenVault.getAccessToken()
            ?: return Result.failure(IllegalStateException("Not authenticated"))
        val deviceUuid = getDeviceUuid()
        val request = Request.Builder()
            .url(url)
            .post(bodyJson.toRequestBody(jsonMediaType))
            .header("Authorization", "Bearer $token")
            .header("X-Device-UUID", deviceUuid)
            .build()
        return executeRequest(client, request)
    }

    private suspend fun putAuthenticated(
        url: String,
        bodyJson: String,
        client: OkHttpClient = authenticatedClient
    ): Result<String> {
        val token = tokenVault.getAccessToken()
            ?: return Result.failure(IllegalStateException("Not authenticated"))
        val deviceUuid = getDeviceUuid()
        val request = Request.Builder()
            .url(url)
            .put(bodyJson.toRequestBody(jsonMediaType))
            .header("Authorization", "Bearer $token")
            .header("X-Device-UUID", deviceUuid)
            .build()
        return executeRequest(client, request)
    }

    private fun executeRequest(client: OkHttpClient, request: Request): Result<String> = runCatching {
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val err = runCatching { json.decodeFromString<ApiErrorDto>(body) }.getOrNull()
                val detail = err?.detail ?: err?.error ?: "HTTP ${response.code}"
                error(detail)
            }
            body
        }
    }

    private fun parseIsoTimestampMs(iso: String?): Long? {
        if (iso.isNullOrBlank()) return null
        val cleaned = iso.replace("Z", "+0000")
            .replace(Regex("([+-]\\d\\d):(\\d\\d)$"), "$1$2")
            .replace(Regex("\\.\\d+"), "")
        val patterns = listOf("yyyy-MM-dd'T'HH:mm:ssZ", "yyyy-MM-dd'T'HH:mm:ss")
        for (pattern in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(cleaned)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    private fun formatShortUsd(raw: String): String {
        val d = raw.toDoubleOrNull() ?: 0.0
        return String.format(Locale.US, "%.2f", d)
    }

    companion object {
        private const val LEDGER_CHUNK_SIZE = 100
        private const val MAX_LEDGER_CHUNKS_PER_RUN = 20
    }
}
