package com.terbet.core.diagnostics

import android.content.Context
import android.os.Build
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.example.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
data class CrashReport(
    val id: String,
    val origin: String,
    val timestampMs: Long,
    val threadName: String,
    val exceptionClass: String,
    val message: String,
    val stackTrace: String,
    val appVersion: String,
    val versionCode: Int,
    val androidRelease: String,
    val sdkInt: Int,
    val manufacturer: String,
    val model: String,
    val supportedAbis: String,
    val pageSizeBytes: Long,
    val acknowledged: Boolean = false
) {
    fun formatShareableReport(): String {
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date(timestampMs))
        val pageLabel = when (pageSizeBytes) {
            16384L -> "16 KB (16384 B)"
            4096L -> "4 KB (4096 B)"
            in 1L..Long.MAX_VALUE -> "$pageSizeBytes B"
            else -> "Unknown"
        }
        return buildString {
            appendLine("=== TerBet Diagnostic Report ===")
            appendLine("Time: $dateStr")
            appendLine("Origin: $origin")
            appendLine("Thread: $threadName")
            appendLine("App: v$appVersion (build $versionCode)")
            appendLine("Device: $manufacturer $model")
            appendLine("Android: $androidRelease (API $sdkInt)")
            appendLine("ABIs: $supportedAbis")
            appendLine("OS Page Size: $pageLabel")
            appendLine("Error: $exceptionClass: $message")
            appendLine("--- Stack Trace ---")
            appendLine(stackTrace.trim())
        }
    }
}

/**
 * Lightweight zero-permission on-device crash & browser-engine error recorder.
 * Persists the latest fatal JVM crash or GeckoView initialization failure to private app storage
 * so real devices always expose a copyable stack trace without needing ADB.
 */
object AppCrashReporter {
    private const val TAG = "TerBetCrashReporter"
    private const val REPORT_FILENAME = "terbet_last_crash.json"
    private const val MAX_STACK_CHARS = 16_000

    const val ORIGIN_UNCAUGHT = "UNCAUGHT_EXCEPTION"
    const val ORIGIN_GECKO_RUNTIME = "GECKO_RUNTIME"
    const val ORIGIN_GECKO_SESSION = "GECKO_SESSION"
    const val ORIGIN_WEBEXTENSION = "WEBEXTENSION"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var installedHandler: Boolean = false

    @Volatile
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    private val _latestReport = MutableStateFlow<CrashReport?>(null)
    val latestReport: StateFlow<CrashReport?> = _latestReport.asStateFlow()

    fun install(context: Context) {
        appContext = context.applicationContext
        _latestReport.value = readReportFromDisk(context.applicationContext)
        if (installedHandler) return
        synchronized(this) {
            if (installedHandler) return
            previousHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    recordThrowable(
                        origin = ORIGIN_UNCAUGHT,
                        throwable = throwable,
                        threadName = thread.name,
                        context = appContext
                    )
                }
                val prev = previousHandler
                if (prev != null) {
                    prev.uncaughtException(thread, throwable)
                } else {
                    Log.e(TAG, "Uncaught exception on ${thread.name}", throwable)
                }
            }
            installedHandler = true
        }
    }

    fun recordThrowable(
        origin: String,
        throwable: Throwable,
        summaryPrefix: String? = null,
        threadName: String = Thread.currentThread().name,
        context: Context? = appContext
    ): CrashReport {
        val rawMessage = throwable.message.orEmpty().ifBlank { "No detail message" }
        val message = if (!summaryPrefix.isNullOrBlank()) "$summaryPrefix — $rawMessage" else rawMessage
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val trace = sw.toString().take(MAX_STACK_CHARS)
        val report = buildReport(
            origin = origin,
            threadName = threadName,
            exceptionClass = throwable::class.java.name,
            message = message,
            stackTrace = trace
        )
        saveReport(report, context)
        Log.e(TAG, "Recorded [$origin] ${report.exceptionClass}: ${report.message}")
        return report
    }

    fun recordMessage(
        origin: String,
        exceptionClass: String,
        message: String,
        detailTrace: String = message,
        context: Context? = appContext
    ): CrashReport {
        val report = buildReport(
            origin = origin,
            threadName = Thread.currentThread().name,
            exceptionClass = exceptionClass,
            message = message,
            stackTrace = detailTrace.take(MAX_STACK_CHARS)
        )
        saveReport(report, context)
        Log.e(TAG, "Recorded [$origin] $exceptionClass: $message")
        return report
    }

    fun acknowledgeCurrent(context: Context? = appContext) {
        val current = _latestReport.value ?: return
        val updated = current.copy(acknowledged = true)
        saveReport(updated, context)
    }

    fun clearAll(context: Context? = appContext) {
        _latestReport.value = null
        val ctx = context ?: appContext ?: return
        runCatching {
            val file = File(ctx.filesDir, REPORT_FILENAME)
            if (file.exists()) file.delete()
        }
    }

    fun reloadFromDisk(context: Context) {
        appContext = context.applicationContext
        _latestReport.value = readReportFromDisk(context.applicationContext)
    }

    private fun buildReport(
        origin: String,
        threadName: String,
        exceptionClass: String,
        message: String,
        stackTrace: String
    ): CrashReport {
        val now = System.currentTimeMillis()
        val abis = runCatching { Build.SUPPORTED_ABIS?.joinToString(", ").orEmpty() }
            .getOrDefault("unknown")
            .ifBlank { "unknown" }
        val pageSize = detectOsPageSizeBytes()
        return CrashReport(
            id = "crash_$now",
            origin = origin,
            timestampMs = now,
            threadName = threadName.ifBlank { "unknown" },
            exceptionClass = exceptionClass,
            message = message,
            stackTrace = stackTrace,
            appVersion = runCatching { BuildConfig.VERSION_NAME }.getOrDefault("1.0.0"),
            versionCode = runCatching { BuildConfig.VERSION_CODE }.getOrDefault(0),
            androidRelease = runCatching { Build.VERSION.RELEASE.orEmpty() }.getOrDefault("unknown"),
            sdkInt = Build.VERSION.SDK_INT,
            manufacturer = runCatching { Build.MANUFACTURER.orEmpty() }.getOrDefault("unknown"),
            model = runCatching { Build.MODEL.orEmpty() }.getOrDefault("unknown"),
            supportedAbis = abis,
            pageSizeBytes = pageSize,
            acknowledged = false
        )
    }

    private fun detectOsPageSizeBytes(): Long {
        return runCatching {
            Os.sysconf(OsConstants._SC_PAGESIZE)
        }.getOrDefault(-1L)
    }

    private fun saveReport(report: CrashReport, context: Context?) {
        _latestReport.value = report
        val ctx = context ?: appContext ?: return
        runCatching {
            val file = File(ctx.filesDir, REPORT_FILENAME)
            val tmp = File(ctx.filesDir, "$REPORT_FILENAME.tmp")
            tmp.writeText(json.encodeToString(report), Charsets.UTF_8)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                file.writeText(json.encodeToString(report), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun readReportFromDisk(context: Context): CrashReport? {
        return runCatching {
            val file = File(context.filesDir, REPORT_FILENAME)
            if (!file.exists()) return null
            val raw = file.readText(Charsets.UTF_8)
            if (raw.isBlank()) return null
            json.decodeFromString<CrashReport>(raw)
        }.getOrNull()
    }
}
