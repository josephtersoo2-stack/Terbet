package com.terbet.feature.targets.export

import android.content.Context
import android.net.Uri
import com.terbet.core.database.BetLedgerEntity
import com.terbet.strategy.target.TargetTimeframeHelper
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Zero-permission Storage Access Framework (SAF) CSV & JSON ledger exporter.
 * Formats timestamps in West Africa Time (Africa/Lagos, WAT) and strictly escapes
 * commas, quotes, and newlines per RFC 4180.
 */
object LedgerExporter {

    private val prettyJson = Json { prettyPrint = true }

    const val CSV_HEADER =
        "id,timestamp_wat,provider,game,strategy,mode,stake_ngn,target_odds,crash_odds,result,pnl_ngn,balance_after_ngn,step"

    fun suggestedFilename(extension: String = "csv", nowMs: Long = System.currentTimeMillis()): String {
        val fmt = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).apply {
            timeZone = TargetTimeframeHelper.WAT_TIME_ZONE
        }
        return "terbet_ledger_${fmt.format(Date(nowMs))}_WAT.$extension"
    }

    fun formatWatTimestamp(epochMs: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'WAT'", Locale.US).apply {
            timeZone = TargetTimeframeHelper.WAT_TIME_ZONE
        }
        return fmt.format(Date(epochMs))
    }

    fun escapeCsv(value: String): String {
        val needsQuotes = value.contains(',') || value.contains('"') || value.contains('\n') || value.contains('\r')
        if (!needsQuotes) return value
        val escaped = value.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    fun buildCsvString(rows: List<BetLedgerEntity>): String {
        val sb = StringBuilder(CSV_HEADER.length + rows.size * 120)
        sb.append(CSV_HEADER)
        for (row in rows) {
            sb.append('\n')
            sb.append(escapeCsv(row.id)).append(',')
            sb.append(escapeCsv(formatWatTimestamp(row.timestamp))).append(',')
            sb.append(escapeCsv(row.providerId)).append(',')
            sb.append(escapeCsv(row.gameId)).append(',')
            sb.append(escapeCsv(row.strategyName)).append(',')
            sb.append(escapeCsv(row.executionMode)).append(',')
            sb.append(row.stake.toPlainString()).append(',')
            sb.append(row.targetOdds.toPlainString()).append(',')
            sb.append(row.crashMultiplier.toPlainString()).append(',')
            sb.append(escapeCsv(row.result)).append(',')
            sb.append(row.pnl.toPlainString()).append(',')
            sb.append(row.balanceAfter.toPlainString()).append(',')
            sb.append(row.martingaleStep)
        }
        return sb.toString()
    }

    fun buildJsonString(rows: List<BetLedgerEntity>): String {
        val root = buildJsonObject {
            put("app", "TerBet")
            put("timezone", "Africa/Lagos")
            put("count", rows.size)
            put(
                "rows",
                buildJsonArray {
                    for (row in rows) {
                        add(
                            buildJsonObject {
                                put("id", row.id)
                                put("timestamp", row.timestamp)
                                put("timestamp_wat", formatWatTimestamp(row.timestamp))
                                put("provider_id", row.providerId)
                                put("game_id", row.gameId)
                                put("strategy_id", row.strategyId)
                                put("strategy_name", row.strategyName)
                                put("execution_mode", row.executionMode)
                                put("stake_ngn", row.stake.toPlainString())
                                put("target_odds", row.targetOdds.toPlainString())
                                put("crash_odds", row.crashMultiplier.toPlainString())
                                put("result", row.result)
                                put("pnl_ngn", row.pnl.toPlainString())
                                put("balance_after_ngn", row.balanceAfter.toPlainString())
                                put("martingale_step", row.martingaleStep)
                            }
                        )
                    }
                }
            )
        }
        return prettyJson.encodeToString(root)
    }

    fun exportToCsv(context: Context, uri: Uri, rows: List<BetLedgerEntity>): Result<Int> = runCatching {
        val csv = buildCsvString(rows)
        context.contentResolver.openOutputStream(uri)?.use { out ->
            OutputStreamWriter(out, StandardCharsets.UTF_8).use { writer ->
                writer.write(csv)
                writer.flush()
            }
        } ?: error("Unable to open output stream for selected file")
        rows.size
    }

    fun exportToJson(context: Context, uri: Uri, rows: List<BetLedgerEntity>): Result<Int> = runCatching {
        val json = buildJsonString(rows)
        context.contentResolver.openOutputStream(uri)?.use { out ->
            OutputStreamWriter(out, StandardCharsets.UTF_8).use { writer ->
                writer.write(json)
                writer.flush()
            }
        } ?: error("Unable to open output stream for selected file")
        rows.size
    }
}
