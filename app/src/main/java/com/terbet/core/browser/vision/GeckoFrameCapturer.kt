package com.terbet.core.browser.vision

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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

    suspend fun dispatchNativeTap(xNorm: Int, yNorm: Int): Boolean = false

    suspend fun dispatchNativeText(text: String, submitEnter: Boolean = true): Boolean = false
}

/**
 * Captures the live GeckoView hardware compositor surface via:
 * 1. [GeckoView.capturePixels] (primary compositor readback), validated with [isLikelyBlankBitmap]
 * 2. Android hardware [PixelCopy.request] against the host [Activity] window bounds of [GeckoView]
 *    (reliable hardware SurfaceView fallback — NEVER falls back to View.draw(canvas) which
 *    produces solid white/blank frames over a SurfaceView).
 *
 * Scales down to [maxWidthPx] (default 720px) and compresses strictly under [maxBytes] (default 400KB).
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
        return view.isAttachedToWindow && view.width > 0 && view.height > 0
    }

    /**
     * Dispatches a genuine Android MotionEvent (ACTION_DOWN -> ACTION_UP) directly onto the
     * attached GeckoView at normalized (0..1000) coordinates. Works reliably across top-level DOM,
     * cross-origin iframes, WebGL canvases, and SPA touch handlers.
     */
    override suspend fun dispatchNativeTap(xNorm: Int, yNorm: Int): Boolean {
        val geckoView = viewRef?.get() ?: return false
        val clampedX = xNorm.coerceIn(0, 1000)
        val clampedY = yNorm.coerceIn(0, 1000)
        return withContext(Dispatchers.Main) {
            if (!geckoView.isAttachedToWindow || geckoView.width <= 0 || geckoView.height <= 0) {
                return@withContext false
            }
            val px = (clampedX / 1000f) * geckoView.width.toFloat()
            val py = (clampedY / 1000f) * geckoView.height.toFloat()
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, px, py, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            val handledDown = runCatching { geckoView.dispatchTouchEvent(down) }.getOrDefault(false)
            down.recycle()
            delay((68L..108L).random())
            val upTime = SystemClock.uptimeMillis()
            val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, px, py, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            val handledUp = runCatching { geckoView.dispatchTouchEvent(up) }.getOrDefault(false)
            up.recycle()
            Log.i(TAG, "Native spatial tap dispatched at norm=($clampedX,$clampedY) px=(${px.toInt()},${py.toInt()}) handled=$handledDown/$handledUp")
            true
        }
    }

    /**
     * Dispatches genuine Android hardware KeyEvents for [text] one character at a time with natural
     * human typing rhythm directly onto the attached GeckoView as a resilient native fallback.
     */
    override suspend fun dispatchNativeText(text: String, submitEnter: Boolean): Boolean {
        val geckoView = viewRef?.get() ?: return false
        val clean = text.trim()
        if (clean.isEmpty()) return false
        return withContext(Dispatchers.Main) {
            if (!geckoView.isAttachedToWindow) return@withContext false
            val charMap = runCatching { KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD) }.getOrNull()
                ?: return@withContext false

            // Clear any pre-existing digits reliably on mobile GeckoView:
            // Ctrl+A + Backspace, then MOVE_END + 14x Backspace + 6x Forward-Delete so stale digits can never remain!
            runCatching {
                val clearTs = SystemClock.uptimeMillis()
                geckoView.dispatchKeyEvent(KeyEvent(clearTs, clearTs, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 0, KeyEvent.META_CTRL_ON))
                geckoView.dispatchKeyEvent(KeyEvent(clearTs, clearTs + 25L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, 0, KeyEvent.META_CTRL_ON))
                delay(40L)
                val endTs = SystemClock.uptimeMillis()
                geckoView.dispatchKeyEvent(KeyEvent(endTs, endTs, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END, 0))
                geckoView.dispatchKeyEvent(KeyEvent(endTs, endTs + 20L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MOVE_END, 0))
                delay(30L)
                repeat(14) {
                    val delTs = SystemClock.uptimeMillis()
                    geckoView.dispatchKeyEvent(KeyEvent(delTs, delTs, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL, 0))
                    geckoView.dispatchKeyEvent(KeyEvent(delTs, delTs + 16L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL, 0))
                    delay((18L..32L).random())
                }
                repeat(6) {
                    val fwdTs = SystemClock.uptimeMillis()
                    geckoView.dispatchKeyEvent(KeyEvent(fwdTs, fwdTs, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_FORWARD_DEL, 0))
                    geckoView.dispatchKeyEvent(KeyEvent(fwdTs, fwdTs + 16L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_FORWARD_DEL, 0))
                    delay((16L..26L).random())
                }
            }
            delay((110L..180L).random())

            for (ch in clean) {
                val events = charMap.getEvents(charArrayOf(ch)) ?: continue
                for (ev in events) {
                    runCatching { geckoView.dispatchKeyEvent(ev) }
                    if (ev.action == KeyEvent.ACTION_DOWN) {
                        delay((24L..44L).random())
                    }
                }
                val interCharPause = if (ch == ' ') (185L..265L).random() else (95L..175L).random()
                delay(interCharPause)
            }
            if (submitEnter) {
                delay((220L..340L).random())
                val now = SystemClock.uptimeMillis()
                runCatching {
                    geckoView.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0))
                    delay(35L)
                    geckoView.dispatchKeyEvent(KeyEvent(now, now + 35L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0))
                }
            }
            Log.i(TAG, "Human-paced native key events dispatched for query='$clean' (enter=$submitEnter)")
            true
        }
    }

    override suspend fun captureCompressedJpeg(
        maxWidthPx: Int,
        maxBytes: Int
    ): ByteArray? {
        val geckoView = viewRef?.get() ?: return null

        // Retry up to 3 times if the hardware surface is mid-swap or transiently blank
        var nonBlankBitmap: Bitmap? = null
        for (attempt in 0 until 3) {
            val candidate = withContext(Dispatchers.Main) {
                captureHardwareFrame(geckoView)
            }
            if (candidate != null) {
                val blank = withContext(Dispatchers.Default) {
                    isLikelyBlankBitmap(candidate)
                }
                if (!blank) {
                    nonBlankBitmap = candidate
                    break
                } else {
                    Log.w(TAG, "Discarded blank/solid GeckoView frame on attempt ${attempt + 1}")
                    if (!candidate.isRecycled) candidate.recycle()
                }
            }
            if (attempt < 2) {
                delay(450L)
            }
        }

        val rawBitmap = nonBlankBitmap ?: return null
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

    private suspend fun captureHardwareFrame(geckoView: GeckoView): Bitmap? {
        if (!geckoView.isAttachedToWindow || geckoView.width <= 0 || geckoView.height <= 0) {
            return null
        }

        // 1. Primary: GeckoView compositor capturePixels() with strict timeout
        val geckoBmp = runCatching {
            withTimeoutOrNull(2_500L) {
                awaitGeckoBitmap(geckoView.capturePixels())
            }
        }.getOrNull()
        if (geckoBmp != null && !isLikelyBlankBitmap(geckoBmp)) {
            return geckoBmp
        }
        geckoBmp?.let { if (!it.isRecycled) it.recycle() }

        // 2. Hardware fallback: Android PixelCopy against the Activity Window's exact GeckoView rect
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val pixelCopyBmp = captureViaPixelCopy(geckoView)
            if (pixelCopyBmp != null) {
                return pixelCopyBmp
            }
        }

        return null
    }

    private suspend fun captureViaPixelCopy(geckoView: GeckoView): Bitmap? {
        val activity = findActivity(geckoView.context) ?: return null
        val window = activity.window ?: return null
        val width = geckoView.width
        val height = geckoView.height
        if (width <= 0 || height <= 0) return null

        val location = IntArray(2)
        geckoView.getLocationInWindow(location)
        val rect = Rect(
            location[0].coerceAtLeast(0),
            location[1].coerceAtLeast(0),
            (location[0] + width).coerceAtLeast(1),
            (location[1] + height).coerceAtLeast(1)
        )
        if (rect.width() <= 0 || rect.height() <= 0) return null

        val destBitmap = runCatching {
            Bitmap.createBitmap(rect.width(), rect.height(), Bitmap.Config.ARGB_8888)
        }.getOrNull() ?: return null

        val copyResult = withTimeoutOrNull(2_500L) {
            suspendCancellableCoroutine<Int> { cont ->
                try {
                    PixelCopy.request(
                        window,
                        rect,
                        destBitmap,
                        { resultCode ->
                            if (cont.isActive) cont.resume(resultCode)
                        },
                        Handler(Looper.getMainLooper())
                    )
                } catch (err: Exception) {
                    Log.w(TAG, "PixelCopy.request failed: ${err.message}")
                    if (cont.isActive) cont.resume(PixelCopy.ERROR_UNKNOWN)
                }
            }
        }

        return if (copyResult == PixelCopy.SUCCESS) {
            destBitmap
        } else {
            Log.w(TAG, "PixelCopy unsuccessful (code=$copyResult)")
            if (!destBitmap.isRecycled) destBitmap.recycle()
            null
        }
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

    private fun findActivity(context: Context): Activity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return current as? Activity
    }

    companion object {
        private const val TAG = "TerBetFrameCapturer"

        /**
         * Fast interior 6x6 pixel grid check that detects blank white, solid black, or fully
         * transparent frames before they can waste a Vision API call or trigger false blockers.
         */
        fun isLikelyBlankBitmap(bitmap: Bitmap): Boolean {
            if (bitmap.isRecycled || bitmap.width < 16 || bitmap.height < 16) return true
            val cols = 6
            val rows = 6
            val startX = (bitmap.width * 0.10f).toInt()
            val endX = (bitmap.width * 0.90f).toInt().coerceAtLeast(startX + 1)
            val startY = (bitmap.height * 0.10f).toInt()
            val endY = (bitmap.height * 0.90f).toInt().coerceAtLeast(startY + 1)

            val distinctBuckets = HashSet<Int>()
            var opaqueCount = 0
            for (r in 0 until rows) {
                val y = startY + ((endY - startY) * r) / (rows - 1).coerceAtLeast(1)
                for (c in 0 until cols) {
                    val x = startX + ((endX - startX) * c) / (cols - 1).coerceAtLeast(1)
                    val px = bitmap.getPixel(
                        x.coerceIn(0, bitmap.width - 1),
                        y.coerceIn(0, bitmap.height - 1)
                    )
                    if (Color.alpha(px) > 16) {
                        opaqueCount++
                    }
                    // Quantize RGB into 16-level buckets to ignore minor anti-aliasing noise
                    val bucket = ((Color.red(px) shr 4) shl 8) or
                        ((Color.green(px) shr 4) shl 4) or
                        (Color.blue(px) shr 4)
                    distinctBuckets.add(bucket)
                }
            }
            // Fewer than 3 distinct color buckets across the entire page interior => solid/blank frame
            return opaqueCount == 0 || distinctBuckets.size < 3
        }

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
                var quality = 70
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
