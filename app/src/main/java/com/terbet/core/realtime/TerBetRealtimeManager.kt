package com.terbet.core.realtime

import android.util.Log
import com.terbet.core.network.CloudRepository
import com.terbet.core.network.RealtimeEventRequestDto
import com.terbet.core.network.RealtimeHeartbeatRequestDto
import com.terbet.core.security.TokenVault
import io.ably.lib.realtime.AblyRealtime
import io.ably.lib.realtime.Channel
import io.ably.lib.realtime.ConnectionState
import io.ably.lib.rest.Auth
import io.ably.lib.types.AblyException
import io.ably.lib.types.ClientOptions
import io.ably.lib.types.ErrorInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

sealed interface RealtimeConnectionState {
    data object Disconnected : RealtimeConnectionState
    data object Connecting : RealtimeConnectionState
    data object Connected : RealtimeConnectionState
    data class Failed(val reason: String) : RealtimeConnectionState
}

data class UserRealtimeEvent(
    val eventName: String,
    val payloadJson: String,
    val receivedAtMs: Long = System.currentTimeMillis()
)

/**
 * Real-Time Ably Android Client (Phase 6D.4).
 *
 * - Authenticates strictly via `POST /terbet-api/v1/realtime/token/` (`exchange = true`)
 *   through [CloudRepository] so JWT auto-refresh and server-side token exchange work seamlessly.
 * - Subscribes to `device:<uuid>:commands` and `user:<id>:events`.
 * - Enters presence on `admin:fleet` so the React Admin Dashboard displays live online status.
 * - Sends compact 10-second heartbeats + discrete state transitions (NEVER 80ms multiplier ticks).
 */
class TerBetRealtimeManager(
    private val tokenVault: TokenVault,
    private val cloudRepository: CloudRepository,
    private val remoteCommandExecutor: RemoteCommandExecutor,
    private val externalScope: CoroutineScope
) {
    private var ably: AblyRealtime? = null
    private var heartbeatJob: Job? = null

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _connectionState = MutableStateFlow<RealtimeConnectionState>(RealtimeConnectionState.Disconnected)
    val connectionState: StateFlow<RealtimeConnectionState> = _connectionState.asStateFlow()

    private val _userEvents = MutableSharedFlow<UserRealtimeEvent>(extraBufferCapacity = 32)
    val userEvents: SharedFlow<UserRealtimeEvent> = _userEvents.asSharedFlow()

    @Synchronized
    fun connectIfAuthenticated() {
        val accessToken = tokenVault.getAccessToken() ?: return
        val userId = tokenVault.getUserId() ?: return
        val deviceUuid = tokenVault.getOrCreateDeviceUuid()
        if (accessToken.isBlank() || userId <= 0L) return
        if (ably != null) return

        try {
            val options = ClientOptions().apply {
                authCallback = Auth.TokenCallback { _ ->
                    val rawJson = runBlocking {
                        cloudRepository.fetchRealtimeTokenJson(deviceUuid = deviceUuid, exchange = true)
                    }.getOrElse { err ->
                        throw AblyException.fromErrorInfo(
                            ErrorInfo(err.message ?: "Failed fetching Ably token", 401, 40100)
                        )
                    }
                    val obj = runCatching { JSONObject(rawJson) }.getOrNull()
                    if (obj != null && obj.has("token")) {
                        Auth.TokenDetails.fromJson(rawJson)
                    } else {
                        Auth.TokenRequest.fromJson(rawJson)
                    }
                }
                autoConnect = true
            }

            val client = AblyRealtime(options)
            ably = client
            _connectionState.value = RealtimeConnectionState.Connecting

            client.connection.on { stateChange ->
                val connected = stateChange.current == ConnectionState.connected
                _isConnected.value = connected
                _connectionState.value = when (stateChange.current) {
                    ConnectionState.connected -> RealtimeConnectionState.Connected
                    ConnectionState.connecting, ConnectionState.initialized -> RealtimeConnectionState.Connecting
                    ConnectionState.failed, ConnectionState.suspended -> RealtimeConnectionState.Failed(
                        stateChange.reason?.message ?: stateChange.current.name
                    )
                    else -> RealtimeConnectionState.Disconnected
                }
                Log.i(TAG, "Ably connection state: ${stateChange.current}")
                if (connected) {
                    enterFleetPresence(client, userId, deviceUuid)
                }
            }

            // 1. Subscribe to 2-way Admin Remote Commands
            val cmdChannel: Channel = client.channels.get("device:$deviceUuid:commands")
            cmdChannel.subscribe { msg ->
                val payloadStr = msg.data?.toString() ?: "{}"
                externalScope.launch {
                    runCatching {
                        remoteCommandExecutor.handleIncomingCommand(
                            commandName = msg.name,
                            payloadJson = payloadStr
                        )
                    }.onFailure { err ->
                        Log.e(TAG, "Failed handling remote command ${msg.name}", err)
                    }
                }
            }

            // 2. Subscribe to user:<id>:events for backend AI decision & state updates
            val userChannel: Channel = client.channels.get("user:$userId:events")
            userChannel.subscribe { msg ->
                val payloadStr = msg.data?.toString() ?: "{}"
                Log.d(TAG, "User real-time event [${msg.name}]: ${payloadStr.take(180)}")
                _userEvents.tryEmit(
                    UserRealtimeEvent(
                        eventName = msg.name ?: "EVENT",
                        payloadJson = payloadStr
                    )
                )
            }
        } catch (err: Exception) {
            Log.e(TAG, "Failed initializing AblyRealtime client", err)
            ably = null
            _isConnected.value = false
            _connectionState.value = RealtimeConnectionState.Failed(err.message ?: "Connection failed")
        }
    }

    private fun enterFleetPresence(client: AblyRealtime, userId: Long, deviceUuid: String) {
        runCatching {
            val fleetChannel: Channel = client.channels.get("admin:fleet")
            val presencePayload = """{"user_id":$userId,"device_uuid":"$deviceUuid"}"""
            fleetChannel.presence.enter(presencePayload, null)
        }.onFailure { err ->
            Log.w(TAG, "Failed entering admin:fleet presence", err)
        }
    }

    /**
     * Starts lightweight 10-second heartbeat sync (NEVER streams 80ms multiplier ticks).
     */
    fun startHeartbeatLoop(snapshotProvider: suspend () -> RealtimeHeartbeatRequestDto?) {
        heartbeatJob?.cancel()
        heartbeatJob = externalScope.launch {
            while (isActive) {
                if (!tokenVault.getAccessToken().isNullOrBlank()) {
                    runCatching {
                        snapshotProvider()?.let { payload ->
                            cloudRepository.sendRealtimeHeartbeat(payload)
                        }
                    }.onFailure { err ->
                        Log.w(TAG, "Heartbeat upload skipped: ${err.message}")
                    }
                }
                delay(HEARTBEAT_INTERVAL_MS)
            }
        }
    }

    fun stopHeartbeatLoop() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    fun emitStateEvent(
        eventType: String,
        status: String? = null,
        providerId: String = "",
        gameId: String = "",
        strategyName: String = "",
        executionMode: String? = null,
        liveBalance: String? = null,
        sessionProfit: String? = null,
        message: String = "",
        metadata: Map<String, String> = emptyMap()
    ) {
        emitDiscreteStateEventAsync(
            eventType = eventType,
            status = status,
            providerId = providerId,
            gameId = gameId,
            strategyName = strategyName,
            executionMode = executionMode,
            liveBalance = liveBalance,
            sessionProfit = sessionProfit,
            message = message,
            metadata = metadata
        )
    }

    fun emitDiscreteStateEventAsync(
        eventType: String,
        status: String? = null,
        providerId: String = "",
        gameId: String = "",
        strategyName: String = "",
        executionMode: String? = null,
        liveBalance: String? = null,
        sessionProfit: String? = null,
        message: String = "",
        metadata: Map<String, String> = emptyMap()
    ) {
        if (tokenVault.getAccessToken().isNullOrBlank()) return
        externalScope.launch {
            emitDiscreteStateEvent(
                eventType = eventType,
                status = status,
                providerId = providerId,
                gameId = gameId,
                strategyName = strategyName,
                executionMode = executionMode,
                liveBalance = liveBalance,
                sessionProfit = sessionProfit,
                message = message,
                metadata = metadata
            )
        }
    }

    suspend fun emitDiscreteStateEvent(
        eventType: String,
        status: String? = null,
        providerId: String = "",
        gameId: String = "",
        strategyName: String = "",
        executionMode: String? = null,
        liveBalance: String? = null,
        sessionProfit: String? = null,
        message: String = "",
        metadata: Map<String, String> = emptyMap()
    ) {
        if (tokenVault.getAccessToken().isNullOrBlank()) return
        runCatching {
            cloudRepository.sendRealtimeEvent(
                RealtimeEventRequestDto(
                    deviceUuid = tokenVault.getOrCreateDeviceUuid(),
                    eventType = eventType,
                    status = status,
                    providerId = providerId,
                    gameId = gameId,
                    strategyName = strategyName,
                    executionMode = executionMode,
                    liveBalance = liveBalance,
                    sessionProfit = sessionProfit,
                    message = message.take(250),
                    metadata = metadata
                )
            )
        }.onFailure { err ->
            Log.w(TAG, "Failed emitting discrete state event $eventType: ${err.message}")
        }
    }

    @Synchronized
    fun disconnect() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        runCatching { ably?.close() }
        ably = null
        _isConnected.value = false
        _connectionState.value = RealtimeConnectionState.Disconnected
    }

    companion object {
        private const val TAG = "TerBetRealtime"
        private const val HEARTBEAT_INTERVAL_MS = 10_000L
    }
}
