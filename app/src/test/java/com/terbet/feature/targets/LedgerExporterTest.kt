package com.terbet.feature.targets

import com.terbet.core.database.BetLedgerEntity
import com.terbet.core.model.MoneyMath
import com.terbet.feature.targets.export.LedgerExporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerExporterTest {

    @Test
    fun formatsWatTimestampsAccuratelyForAfricaLagos() {
        // Epoch 0 (1970-01-01 00:00:00 UTC) == 1970-01-01 01:00:00 WAT (UTC+1)
        assertEquals("1970-01-01 01:00:00 WAT", LedgerExporter.formatWatTimestamp(0L))
    }

    @Test
    fun escapesCommasAndQuotesPerRfc4180AndWritesValidCsvHeader() {
        val sampleRow = BetLedgerEntity(
            id = "led_001",
            tabId = "tab_super_hero",
            providerId = "FOOTBALL_COM",
            gameId = "SUPER_HERO",
            strategyId = "strat_custom",
            strategyName = """Martingale, "Safe" Pro""",
            targetSplitId = "split_super_hero",
            executionMode = "REAL",
            timestamp = 0L,
            stake = MoneyMath.ngn(100),
            targetOdds = MoneyMath.ngn("1.50"),
            crashMultiplier = MoneyMath.ngn("2.35"),
            result = "WIN",
            pnl = MoneyMath.ngn(50),
            balanceAfter = MoneyMath.ngn(25050),
            martingaleStep = 1,
            syncedToCloud = 0
        )

        val csv = LedgerExporter.buildCsvString(listOf(sampleRow))
        val lines = csv.lines()
        assertEquals(2, lines.size)
        assertEquals(LedgerExporter.CSV_HEADER, lines[0])
        assertTrue(lines[1].contains(""""Martingale, ""Safe"" Pro""""))
        assertTrue(lines[1].contains("1970-01-01 01:00:00 WAT"))
        assertTrue(lines[1].contains("100.00,1.50,2.35,WIN,50.00,25050.00,1"))
    }

    @Test
    fun buildsValidJsonExportPayloadWithTerBetMetadata() {
        val row = BetLedgerEntity(
            id = "led_002",
            tabId = "tab_aviator",
            providerId = "SPORTYBET",
            gameId = "AVIATOR",
            strategyId = "strat_paroli",
            strategyName = "Paroli",
            targetSplitId = null,
            executionMode = "PAPER",
            timestamp = 0L,
            stake = MoneyMath.ngn(200),
            targetOdds = MoneyMath.ngn("2.00"),
            crashMultiplier = MoneyMath.ngn("1.10"),
            result = "LOSS",
            pnl = MoneyMath.ngn(-200),
            balanceAfter = MoneyMath.ngn(49800),
            martingaleStep = 1,
            syncedToCloud = 0
        )

        val jsonStr = LedgerExporter.buildJsonString(listOf(row))
        assertTrue(jsonStr.contains("\"app\": \"TerBet\""))
        assertTrue(jsonStr.contains("\"timezone\": \"Africa/Lagos\""))
        assertTrue(jsonStr.contains("\"count\": 1"))
        assertTrue(jsonStr.contains("\"id\": \"led_002\""))
    }
}
