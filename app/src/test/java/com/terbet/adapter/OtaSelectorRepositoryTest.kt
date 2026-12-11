package com.terbet.adapter

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.terbet.core.database.TerBetDatabase
import com.terbet.core.security.Sha256Util
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class OtaSelectorRepositoryTest {

    private lateinit var database: TerBetDatabase
    private lateinit var repository: OtaSelectorRepository

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        database = Room.inMemoryDatabaseBuilder(context, TerBetDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = OtaSelectorRepository(database.otaSelectorDao())
    }

    @After
    fun teardown() {
        database.close()
    }

    @Test
    fun cachesNestedGameSelectorsAndRejectsTamperedPayload() = runTest {
        val validJson = """
            {
              "config_version": "v2.5",
              "providers": {
                "FOOTBALL_COM": {
                  "SUPER_HERO": {
                    "balance": ".wallet-bal",
                    "multiplier": ".coeff-live",
                    "historyStrip": ".history-pill",
                    "oneTapConfirmBtn": ".one-tap-yes",
                    "p1": {
                      "stakeInput": "#p1-stake",
                      "betBtn": "#p1-bet",
                      "cashoutBtn": "#p1-cashout"
                    }
                  },
                  "AVIATOR": {
                    "balance": ".av-bal",
                    "multiplier": ".av-mult",
                    "p1": {
                      "stakeInput": "#av-stake",
                      "betBtn": "#av-bet"
                    }
                  }
                }
              }
            }
        """.trimIndent()
        val validHash = Sha256Util.hex(validJson)

        val validOutcome = repository.verifyAndCache("v2.5", validJson, validHash)
        assertTrue(validOutcome is OtaVerificationResult.Valid)
        assertEquals("v2.5", repository.getActiveVersion())

        val superHeroJson = repository.getSelectorsJsonForGame("FOOTBALL_COM", "SUPER_HERO")
        assertNotNull(superHeroJson)
        assertTrue(superHeroJson!!.contains(".wallet-bal"))
        assertTrue(superHeroJson.contains("#p1-bet"))

        val aviatorJson = repository.getSelectorsJsonForGame("FOOTBALL_COM", "AVIATOR")
        assertNotNull(aviatorJson)
        assertTrue(aviatorJson!!.contains(".av-mult"))

        // Tampered payload with original hash must be rejected without overwriting v2.5
        val tamperedJson = validJson.replace(".wallet-bal", ".hacked-bal")
        val tamperedOutcome = repository.verifyAndCache("v2.6", tamperedJson, validHash)
        assertTrue(tamperedOutcome is OtaVerificationResult.Rejected)
        assertEquals("v2.5", repository.getActiveVersion())
        assertTrue(repository.getSelectorsJsonForGame("FOOTBALL_COM", "SUPER_HERO")!!.contains(".wallet-bal"))
    }
}
