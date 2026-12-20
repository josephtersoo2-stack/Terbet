package com.terbet.core.browser

import android.graphics.SurfaceTexture
import android.os.Looper
import android.util.Log
import android.view.Surface
import org.mozilla.geckoview.GeckoDisplay
import org.mozilla.geckoview.GeckoSession
import java.util.concurrent.ConcurrentHashMap

/**
 * Maintains lightweight 64x64 offscreen SurfaceTexture displays for hidden active/scouting
 * GeckoSessions so Gecko's compositor/vsync does not stall WebSockets or canvas game loops
 * when the user switches tabs or leaves the Browser screen.
 *
 * Strict ownership rule: callers MUST invoke [release] before attaching the same session
 * to a foreground GeckoView (prevents `Display already acquired` exceptions).
 */
class OffscreenDisplayKeeper {

    private data class OffscreenBundle(
        val session: GeckoSession,
        val display: GeckoDisplay,
        val surface: Surface,
        val surfaceTexture: SurfaceTexture
    )

    private val bundles = ConcurrentHashMap<String, OffscreenBundle>()

    fun isAttached(tabId: String): Boolean = bundles.containsKey(tabId)

    /**
     * Acquires a 64x64 offscreen display for [session]. Must be called on the main thread
     * after the foreground GeckoView has called `releaseSession()`.
     */
    fun attach(tabId: String, session: GeckoSession) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.w(TAG, "Ignoring off-thread attach for tab=$tabId")
            return
        }
        val existing = bundles[tabId]
        if (existing != null && existing.session === session) {
            return
        }
        if (existing != null) {
            release(tabId, existing.session)
        }
        if (!runCatching { session.isOpen() }.getOrDefault(false)) return

        var texture: SurfaceTexture? = null
        var surface: Surface? = null
        var display: GeckoDisplay? = null
        try {
            texture = SurfaceTexture(0).apply {
                setDefaultBufferSize(OFFSCREEN_SIZE_PX, OFFSCREEN_SIZE_PX)
            }
            surface = Surface(texture)
            display = session.acquireDisplay()
            val surfaceInfo = GeckoDisplay.SurfaceInfo.Builder(surface)
                .size(OFFSCREEN_SIZE_PX, OFFSCREEN_SIZE_PX)
                .build()
            display.surfaceChanged(surfaceInfo)
            bundles[tabId] = OffscreenBundle(
                session = session,
                display = display,
                surface = surface,
                surfaceTexture = texture
            )
            Log.d(TAG, "Attached ${OFFSCREEN_SIZE_PX}x${OFFSCREEN_SIZE_PX} offscreen display for tab=$tabId")
        } catch (err: Throwable) {
            Log.w(TAG, "Failed attaching offscreen display for tab=$tabId: ${err.message}")
            runCatching { display?.surfaceDestroyed() }
            runCatching { if (display != null) session.releaseDisplay(display) }
            runCatching { surface?.release() }
            runCatching { texture?.release() }
        }
    }

    /**
     * Releases any offscreen display held for [tabId] so the session can safely attach to
     * a foreground GeckoView or be closed cleanly.
     */
    fun release(tabId: String, expectedSession: GeckoSession? = null) {
        val bundle = bundles.remove(tabId) ?: return
        val sessionToRelease = expectedSession ?: bundle.session
        runCatching { bundle.display.surfaceDestroyed() }
        runCatching { sessionToRelease.releaseDisplay(bundle.display) }
        runCatching { bundle.surface.release() }
        runCatching { bundle.surfaceTexture.release() }
        Log.d(TAG, "Released offscreen display for tab=$tabId")
    }

    fun releaseAll() {
        val keys = bundles.keys.toList()
        keys.forEach { release(it) }
    }

    companion object {
        const val OFFSCREEN_SIZE_PX = 64
        private const val TAG = "TerBetOffscreenDisplay"
    }
}
