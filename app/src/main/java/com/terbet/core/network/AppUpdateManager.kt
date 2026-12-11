package com.terbet.core.network

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

sealed interface ApkDownloadOutcome {
    data class Verified(val apkFile: File, val sha256: String) : ApkDownloadOutcome
    data class Failed(val reason: String) : ApkDownloadOutcome
}

/**
 * Phase 5 Self-Hosted In-App APK Updater.
 *
 * Security invariants:
 * - Strictly requires `https://` download URLs (rejects cleartext HTTP or file/content schemes).
 * - Writes strictly into app-private `externalCacheDir` (or internal `cacheDir/apk_updates`),
 *   requiring ZERO broad storage permissions.
 * - Verifies constant-time SHA-256 digest against the server-supplied `apk_sha256` BEFORE
 *   handing off to Android's package installer via `FileProvider`. Any checksum mismatch
 *   immediately deletes the downloaded file.
 */
class AppUpdateManager(
    private val context: Context,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()
) {
    suspend fun downloadAndVerifyApk(
        downloadUrl: String,
        expectedSha256: String,
        onProgress: (Int) -> Unit = {}
    ): ApkDownloadOutcome = withContext(Dispatchers.IO) {
        val cleanUrl = downloadUrl.trim()
        if (!cleanUrl.startsWith("https://", ignoreCase = true)) {
            return@withContext ApkDownloadOutcome.Failed("Update URL must use HTTPS")
        }
        val normalizedHash = expectedSha256.trim().lowercase()
        if (!isValidSha256Hex(normalizedHash)) {
            return@withContext ApkDownloadOutcome.Failed("Server update checksum is missing or malformed")
        }

        val targetDir = context.externalCacheDir ?: File(context.cacheDir, "apk_updates").apply { mkdirs() }
        val apkFile = File(targetDir, APK_FILENAME)
        if (apkFile.exists()) apkFile.delete()

        val request = Request.Builder()
            .url(cleanUrl)
            .get()
            .build()

        runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("Download failed (HTTP ${response.code})")
                }
                val body = response.body ?: error("Empty APK response body")
                val totalBytes = body.contentLength()
                var downloadedBytes = 0L

                body.byteStream().use { input ->
                    FileOutputStream(apkFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloadedBytes += read
                            if (totalBytes > 0L) {
                                val pct = ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                onProgress(pct)
                            }
                        }
                        output.flush()
                    }
                }
            }
        }.onFailure { err ->
            if (apkFile.exists()) apkFile.delete()
            return@withContext ApkDownloadOutcome.Failed(err.message ?: "APK download failed")
        }

        val verified = verifyOrDeleteApk(apkFile, normalizedHash)
        if (!verified) {
            return@withContext ApkDownloadOutcome.Failed("SHA-256 checksum mismatch — corrupted or tampered APK deleted")
        }

        ApkDownloadOutcome.Verified(apkFile = apkFile, sha256 = normalizedHash)
    }

    fun buildInstallIntent(apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    companion object {
        const val APK_FILENAME = "terbet_update.apk"
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"

        fun isValidSha256Hex(hash: String): Boolean {
            val h = hash.trim().lowercase()
            return h.length == 64 && h.all { it in '0'..'9' || it in 'a'..'f' }
        }

        fun computeFileSha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { fis ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = fis.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            val bytes = digest.digest()
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                sb.append(String.format("%02x", b))
            }
            return sb.toString()
        }

        /**
         * Constant-time SHA-256 verification of [apkFile]. Immediately deletes [apkFile]
         * if verification fails or digest format is invalid.
         */
        fun verifyOrDeleteApk(apkFile: File, expectedSha256: String): Boolean {
            if (!apkFile.exists() || !apkFile.isFile || !isValidSha256Hex(expectedSha256)) {
                if (apkFile.exists()) apkFile.delete()
                return false
            }
            val actual = computeFileSha256(apkFile).lowercase().toByteArray(StandardCharsets.UTF_8)
            val expected = expectedSha256.trim().lowercase().toByteArray(StandardCharsets.UTF_8)
            val match = MessageDigest.isEqual(actual, expected)
            if (!match) {
                apkFile.delete()
            }
            return match
        }
    }
}
