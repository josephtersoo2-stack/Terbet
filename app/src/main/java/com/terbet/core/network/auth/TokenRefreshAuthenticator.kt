package com.terbet.core.network.auth

import com.terbet.core.security.TokenVault
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Authenticator
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

sealed interface TokenRefreshOutcome {
    data class Refreshed(
        val accessToken: String,
        val refreshToken: String?,
        val offlineEntitlementToken: String?
    ) : TokenRefreshOutcome

    data class SubscriptionExpired(val detail: String) : TokenRefreshOutcome
    data object Unauthorized : TokenRefreshOutcome
    data object TransientFailure : TokenRefreshOutcome
}

fun interface AuthRefreshGateway {
    suspend fun refreshToken(refreshToken: String): TokenRefreshOutcome
}

/**
 * Single-Flight OkHttp Authenticator for rotating JWT access/refresh tokens.
 *
 * Uses a Kotlin [Mutex] so multiple concurrent HTTP 401 responses trigger at most
 * ONE `POST /terbet-api/v1/auth/refresh/` network call while all waiting requests
 * immediately replay with the freshly minted Bearer token.
 */
class TokenRefreshAuthenticator(
    private val tokenVault: TokenVault,
    private val refreshGateway: AuthRefreshGateway
) : Authenticator {

    private val refreshMutex = Mutex()

    override fun authenticate(route: Route?, response: Response): Request? {
        // Prevent infinite retry loops without wiping a valid local session on endpoint-specific 401s
        if (responseCount(response) >= 2) {
            return null
        }

        // Never attempt recursive refresh on auth endpoints themselves
        val path = response.request.url.encodedPath
        if (path.endsWith("/auth/login/") || path.endsWith("/auth/register/") || path.endsWith("/auth/refresh/")) {
            return null
        }

        val failedToken = response.request.header("Authorization")?.removePrefix("Bearer ")?.trim()
        return runBlocking {
            refreshMutex.withLock {
                // Another coroutine already refreshed the access token while we waited on the mutex
                val latestAccess = tokenVault.getAccessToken()
                if (!latestAccess.isNullOrBlank() && latestAccess != failedToken) {
                    return@withLock response.request.newBuilder()
                        .header("Authorization", "Bearer $latestAccess")
                        .build()
                }

                val currentRefresh = tokenVault.getRefreshToken()
                if (currentRefresh.isNullOrBlank()) {
                    return@withLock null
                }

                when (val outcome = runCatching { refreshGateway.refreshToken(currentRefresh) }.getOrNull()) {
                    is TokenRefreshOutcome.Refreshed -> {
                        tokenVault.saveTokens(
                            accessToken = outcome.accessToken,
                            refreshToken = outcome.refreshToken ?: currentRefresh,
                            offlineEntitlementToken = outcome.offlineEntitlementToken
                        )
                        tokenVault.clearCloudSyncNeedsReauth()
                        response.request.newBuilder()
                            .header("Authorization", "Bearer ${outcome.accessToken}")
                            .build()
                    }
                    is TokenRefreshOutcome.SubscriptionExpired -> {
                        tokenVault.markSubscriptionExpired(outcome.detail)
                        null
                    }
                    is TokenRefreshOutcome.Unauthorized -> {
                        // Never silently log out the user on refresh 401/expiry; keep session intact behind PIN/Biometric lock.
                        // Session is cleared strictly on manual Sign Out or explicit Admin FORCE_LOGOUT.
                        tokenVault.markCloudSyncNeedsReauth()
                        null
                    }
                    TokenRefreshOutcome.TransientFailure, null -> {
                        // Do not wipe offline vault on transient network/5xx errors
                        null
                    }
                }
            }
        }
    }

    private fun responseCount(response: Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }
}
