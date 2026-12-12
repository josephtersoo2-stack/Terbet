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
}
