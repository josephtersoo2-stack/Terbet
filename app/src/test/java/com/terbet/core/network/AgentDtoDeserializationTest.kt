package com.terbet.core.network

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentDtoDeserializationTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        coerceInputValues = true
        isLenient = true
    }

    @Test
    fun loginAndRegisterResponse_parsesUuidDeviceIdCleanly() {
        val serverPayload = """
            {
              "access": "jwt.access.token",
              "refresh": "jwt.refresh.token",
              "offline_entitlement_token": "payload.signature",
              "user": {
                "id": 7,
                "username": "josephtersoo2",
                "email": "josephterso1o@gmail.com",
                "phone_number": "08064076049",
                "is_staff": false,
                "is_superuser": false,
                "subscription": {
                  "plan_name": "Starter Trial",
                  "status": "ACTIVE",
                  "is_entitled": true,
                  "current_period_start": "2026-12-12T22:58:25Z",
                  "current_period_end": "2026-12-19T22:58:25Z",
                  "max_devices": 1,
                  "ai_daily_call_limit": 25
                },
                "devices": [
                  {
                    "id": "81bfee35-1203-47e8-92f1-bd4a9c001122",
                    "device_uuid": "android-uuid-001",
                    "device_model": "Pixel 9",
                    "android_version": "15",
                    "app_version_code": 1,
                    "is_active": true,
                    "last_active_at": "2026-12-12T22:58:25Z",
                    "created_at": "2026-12-12T22:58:25Z"
                  }
                ],
                "ai_daily_call_limit": 25,
                "remaining_daily_ai_quota": 25
              }
            }
        """.trimIndent()

        val parsed = json.decodeFromString<LoginResponseDto>(serverPayload)
        assertEquals("josephtersoo2", parsed.user.username)
        assertEquals(1, parsed.user.devices.size)
        assertEquals("81bfee35-1203-47e8-92f1-bd4a9c001122", parsed.user.devices[0].id)
        assertTrue(parsed.user.subscription?.isEntitled == true)
    }

    @Test
    fun agentQuotaResponse_parsesDjangoQuotaServiceKeys() {
        val quotaPayload = """
            {
              "plan_name": "Starter Trial",
              "daily_call_limit": 25,
              "calls_used_today": 3,
              "calls_remaining_today": 22,
              "daily_usd_cap_usd": "0.2500",
              "usd_spent_today_usd": "0.004200",
              "usd_remaining_today_usd": "0.245800",
              "reset_date": "2026-12-12",
              "cache_backend_healthy": true
            }
        """.trimIndent()

        val parsed = json.decodeFromString<AgentQuotaDto>(quotaPayload)
        assertEquals(25, parsed.dailyCallLimit)
        assertEquals(3, parsed.callsUsedToday)
        assertEquals(22, parsed.remainingCalls)
        assertEquals("0.004200", parsed.spendUsdToday)
        assertEquals("0.2500", parsed.dailySpendCapUsd)
        assertEquals("0.245800", parsed.remainingSpendUsd)
    }

    @Test
    fun agentChatResponse_parsesAutonomousExecutionPlanAndRiskFlags() {
        val payload = """
            {
              "reply": "Executing ₦500 daily target on Football.com with Vision crash discovery.",
              "execution_plan": [
                {
                  "command": "CREATE_TARGET",
                  "target_title": "₦500 Daily Profit",
                  "target_amount_ngn": 500.0,
                  "days": 1,
                  "stop_loss_ngn": 1000.0,
                  "reason": "Lock in ₦500 daily profit target"
                },
                {
                  "command": "CONFIGURE_STRATEGY",
                  "strategy_id": "low_odds_grinder",
                  "base_stake_ngn": 100.0,
                  "target_odds": 1.35,
                  "max_steps": 4,
                  "loss_multiplier": 1.5,
                  "take_profit_ngn": 500.0,
                  "reason": "Tune stake for ₦500 target"
                },
                {
                  "command": "OPEN_PROVIDER",
                  "provider_id": "FOOTBALL_COM",
                  "reason": "Open Football.com crash games"
                },
                {
                  "command": "LAUNCH_GAME_VISION",
                  "provider_id": "FOOTBALL_COM",
                  "game_id": "AUTO_CRASH",
                  "target_game": "AUTO_CRASH",
                  "reason": "Inspect lobby screenshot and pick best crash game"
                },
                {
                  "command": "START_AUTOPILOT",
                  "provider_id": "FOOTBALL_COM",
                  "strategy_id": "low_odds_grinder",
                  "execution_mode": "PAPER",
                  "reason": "Arm live autopilot engine"
                }
              ],
              "was_adjusted_by_risk_policy": true,
              "risk_adjustment_reason": "base_stake_ngn clamped to wallet risk ceiling.",
              "model_used": "gemini-2.5-flash-lite",
              "usage": {
                "prompt_tokens": 340,
                "completion_tokens": 180,
                "estimated_cost_usd": "0.001200"
              }
            }
        """.trimIndent()

        val parsed = json.decodeFromString<AgentChatResponseDto>(payload)
        assertEquals(5, parsed.executionPlan.size)
        assertEquals("CREATE_TARGET", parsed.executionPlan[0].command)
        assertEquals(500.0, parsed.executionPlan[0].targetAmountNgn ?: 0.0, 0.001)
        assertEquals(1, parsed.executionPlan[0].days)
        assertEquals("CONFIGURE_STRATEGY", parsed.executionPlan[1].command)
        assertEquals("low_odds_grinder", parsed.executionPlan[1].strategyId)
        assertEquals(1.35, parsed.executionPlan[1].targetOdds ?: 0.0, 0.001)
        assertEquals("OPEN_PROVIDER", parsed.executionPlan[2].command)
        assertEquals("FOOTBALL_COM", parsed.executionPlan[2].providerId)
        assertEquals("LAUNCH_GAME_VISION", parsed.executionPlan[3].command)
        assertEquals("AUTO_CRASH", parsed.executionPlan[3].gameId)
        assertEquals("START_AUTOPILOT", parsed.executionPlan[4].command)
        assertEquals("PAPER", parsed.executionPlan[4].executionMode)
        assertTrue(parsed.wasAdjustedByRiskPolicy)
        assertEquals("gemini-2.5-flash-lite", parsed.modelUsed)
    }

    @Test
    fun visionActionResponse_parsesSelectedGameName() {
        val payload = """
            {
              "action": "TAP",
              "x_norm": 480,
              "y_norm": 360,
              "selected_game_name": "Aviator",
              "reason": "Selected Aviator from Football.com crash lobby"
            }
        """.trimIndent()

        val parsed = json.decodeFromString<VisionActionDto>(payload)
        assertEquals("TAP", parsed.action)
        assertEquals(480, parsed.xNorm)
        assertEquals(360, parsed.yNorm)
        assertEquals("Aviator", parsed.selectedGameName)
    }
}

