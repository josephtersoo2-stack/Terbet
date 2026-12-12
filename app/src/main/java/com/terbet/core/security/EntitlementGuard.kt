package com.terbet.core.security

sealed interface EntitlementCheckResult {
    data object Allowed : EntitlementCheckResult
    data class Blocked(
        val code: String,
        val message: String
    ) : EntitlementCheckResult
}

/**
 * 24-Hour Offline Grace Entitlement Guard (Phase 6D.2).
 *
 * Checked before arming any bot (`REAL` or `PAPER`). When blocked, read-only access
 * to Bet Ledger, CSV Export, and Settings remains available.
 */
class EntitlementGuard(
    private val tokenVault: TokenVault,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    fun checkBotArmEntitlement(): EntitlementCheckResult {
        val authState = tokenVault.authState.value
        val now = clockMs()

        return when (authState) {
            is AuthState.Unauthenticated -> EntitlementCheckResult.Blocked(
                code = "UNAUTHENTICATED",
                message = "Sign in to your TerBet account to arm automated bots."
            )
            is AuthState.DeviceLimitBlocked -> EntitlementCheckResult.Blocked(
                code = "DEVICE_LIMIT_REACHED",
                message = authState.message
            )
            is AuthState.SubscriptionExpired -> EntitlementCheckResult.Blocked(
                code = "SUBSCRIPTION_EXPIRED",
                message = authState.message
            )
            is AuthState.Authenticated -> {
                if (tokenVault.isWithinOfflineGraceWindow(now)) {
                    EntitlementCheckResult.Allowed
                } else {
                    EntitlementCheckResult.Blocked(
                        code = "OFFLINE_GRACE_EXPIRED",
                        message = "24-hour offline grace window expired. Reconnect to refresh your TerBet subscription before arming bots."
                    )
                }
            }
        }
    }
}
