package com.terbet.core.browser.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoView
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import kotlin.coroutines.resume

/**
 * Abstraction for capturing a compressed JPEG snapshot of the currently rendered browser tab,
 * allowing deterministic unit testing without a live GeckoView surface.
 */
interface FrameCaptureProvider {
    suspend fun captureCompressedJpeg(
        maxWidthPx: Int = 720,
        maxBytes: Int = 400_000
    ): ByteArray?
}

/**
 * Captures the live GeckoView framebuffer via [GeckoView.capturePixels], scales it down to
 * [maxWidthPx] (default 720px), and JPEG-compresses it strictly under [maxBytes] (default 400KB)
 * to match the backend `/terbet-api/v1/agent/vision/` upload budget.
 */
class GeckoFrameCapturer : FrameCaptureProvider {

    @Volatile
    private var viewRef: WeakReference<GeckoView>? = null

    fun attachView(view: GeckoView) {
        viewRef = WeakReference(view)
    }

    fun detachView(view: GeckoView) {
        if (viewRef?.get() === view) {
            viewRef = null
        }
    }

    fun isAttached(): Boolean {
        val view = viewRef?.get() ?: return false
        return view.width > 0 && view.height > 0
    }

    override suspend fun captureCompressedJpeg(
        maxWidthPx: Int,
        maxBytes: Int
    ): ByteArray? {
        val geckoView = viewRef?.get() ?: return null
        val rawBitmap = withContext(Dispatchers.Main) {
            captureFromGeckoView(geckoView)
        } ?: return null

        return withContext(Dispatchers.Default) {
            try {
                compressBitmapToBudget(rawBitmap, maxWidthPx = maxWidthPx, maxBytes = maxBytes)
            } finally {
                if (!rawBitmap.isRecycled) {
                    rawBitmap.recycle()
                }
            }
        }
    }

    private suspend fun captureFromGeckoView(geckoView: GeckoView): Bitmap? {
        val captured = runCatching {
            awaitGeckoBitmap(geckoView.capturePixels())
        }.getOrNull()
        if (captured != null) return captured

        // Fallback software view draw if hardware surface capture is unavailable
        if (geckoView.width <= 0 || geckoView.height <= 0) return null
        return runCatching {
            val bmp = Bitmap.createBitmap(geckoView.width, geckoView.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            geckoView.draw(canvas)
            bmp
        }.onFailure { err ->
            Log.w(TAG, "GeckoView software fallback capture failed", err)
        }.getOrNull()
    }

    private suspend fun awaitGeckoBitmap(result: GeckoResult<Bitmap>): Bitmap? {
        return suspendCancellableCoroutine { cont ->
            result.accept(
                { bitmap ->
                    if (cont.isActive) cont.resume(bitmap)
                },
                { err ->
                    Log.w(TAG, "GeckoView.capturePixels failed: ${err?.message}")
                    if (cont.isActive) cont.resume(null)
                }
            )
        }
    }

    companion object {
        private const val TAG = "TerBetFrameCapturer"

        fun compressBitmapToBudget(
            source: Bitmap,
            maxWidthPx: Int = 720,
            maxBytes: Int = 400_000
        ): ByteArray? {
            if (source.width <= 0 || source.height <= 0) return null
            val scaled = if (source.width > maxWidthPx) {
                val ratio = maxWidthPx.toFloat() / source.width.toFloat()
                val targetHeight = (source.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(source, maxWidthPx, targetHeight, true)
            } else {
                source
            }
            return try {
                var quality = 65
                var outputBytes: ByteArray
                do {
                    val baos = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                    outputBytes = baos.toByteArray()
                    quality -= 10
                } while (outputBytes.size > maxBytes && quality >= 25)
                if (outputBytes.size <= maxBytes) outputBytes else null
            } finally {
                if (scaled !== source && !scaled.isRecycled) {
                    scaled.recycle()
                }
            }
        }
    }
}
