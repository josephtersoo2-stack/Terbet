"""All-frames visibility spoof, muted AudioContext, and Blob Worker rAF fallback."""

from __future__ import annotations

KEEPALIVE_INIT_SCRIPT = r"""
(() => {
  if (window.__terbetKeepaliveInstalled) return;
  window.__terbetKeepaliveInstalled = true;

  const defineSafe = (proto, prop, descriptor) => {
    try {
      Object.defineProperty(proto, prop, { configurable: true, ...descriptor });
    } catch (_) {
      // Ignore non-configurable properties on restricted frames.
    }
  };

  // 1. Visibility & focus spoofing across every frame and nested iframe.
  if (typeof Document !== "undefined" && Document.prototype) {
    defineSafe(Document.prototype, "hidden", { get: () => false });
    defineSafe(Document.prototype, "webkitHidden", { get: () => false });
    defineSafe(Document.prototype, "visibilityState", { get: () => "visible" });
    defineSafe(Document.prototype, "webkitVisibilityState", { get: () => "visible" });
    defineSafe(Document.prototype, "hasFocus", { value: () => true, writable: false });
  }

  // 2. Capture-phase suppression of background/focus-loss events.
  const BLOCKED_EVENTS = [
    "visibilitychange",
    "webkitvisibilitychange",
    "blur",
    "pagehide",
    "freeze",
  ];
  const stopEvent = (event) => {
    try {
      // Only suppress page/tab focus-loss blur; never block real <input>/<select> blur handlers (Angular/React commit).
      if (event && event.type === "blur" && event.target && event.target !== window && event.target !== document) {
        return;
      }
      event.stopImmediatePropagation();
    } catch (_) {
      // no-op
    }
  };
  for (const name of BLOCKED_EVENTS) {
    try {
      window.addEventListener(name, stopEvent, true);
      document.addEventListener(name, stopEvent, true);
    } catch (_) {
      // no-op
    }
  }

  // 3. Muted zero-gain AudioContext keep-alive (safe no-op if autoplay-suspended).
  let audioCtx = null;
  const initAudioKeepAlive = () => {
    try {
      if (audioCtx) {
        if (audioCtx.state === "suspended" && typeof audioCtx.resume === "function") {
          audioCtx.resume().catch(() => {});
        }
        return;
      }
      const AC = window.AudioContext || window.webkitAudioContext;
      if (!AC) return;
      audioCtx = new AC();
      const osc = audioCtx.createOscillator();
      const gain = audioCtx.createGain();
      gain.gain.value = 0;
      osc.connect(gain);
      gain.connect(audioCtx.destination);
      osc.start();
      if (audioCtx.state === "suspended" && typeof audioCtx.resume === "function") {
        audioCtx.resume().catch(() => {});
      }
    } catch (_) {
      // Autoplay/headless audio device unavailable — safe no-op.
    }
  };
  initAudioKeepAlive();
  window.addEventListener("pointerdown", initAudioKeepAlive, { once: true, capture: true });

  // 4. Blob Web Worker requestAnimationFrame fallback ticker.
  // Flushes queued rAF callbacks every ~100ms whenever native frames stall > 250ms.
  const nativeRAF = window.requestAnimationFrame ? window.requestAnimationFrame.bind(window) : null;
  const nativeCAF = window.cancelAnimationFrame ? window.cancelAnimationFrame.bind(window) : null;
  if (nativeRAF) {
    let nextId = 1;
    let lastNativeFrameAt = performance.now();
    const pending = new Map();

    const flushCallbacks = (source) => {
      const now = performance.now();
      if (source === "worker" && now - lastNativeFrameAt <= 250) {
        return;
      }
      if (pending.size === 0) return;
      const batch = Array.from(pending.entries());
      pending.clear();
      for (const [, cb] of batch) {
        try {
          cb(now);
        } catch (_) {
          // Keep ticker alive even if a game callback throws.
        }
      }
    };

    window.requestAnimationFrame = (callback) => {
      const id = nextId++;
      pending.set(id, callback);
      nativeRAF(() => {
        lastNativeFrameAt = performance.now();
        if (pending.has(id)) {
          const cb = pending.get(id);
          pending.delete(id);
          try {
            cb(lastNativeFrameAt);
          } catch (_) {
            // ignore
          }
        }
      });
      return id;
    };

    window.cancelAnimationFrame = (id) => {
      pending.delete(id);
      if (nativeCAF) nativeCAF(id);
    };

    try {
      const workerCode = "setInterval(() => postMessage(1), 100);";
      const blob = new Blob([workerCode], { type: "application/javascript" });
      const workerUrl = URL.createObjectURL(blob);
      const ticker = new Worker(workerUrl);
      ticker.onmessage = () => flushCallbacks("worker");
      window.__terbetRafWorkerActive = true;
    } catch (_) {
      setInterval(() => flushCallbacks("worker"), 100);
      window.__terbetRafWorkerActive = false;
    }
  }
})();
"""


async def install_keepalive(context_or_page) -> None:
    """Attach KEEPALIVE_INIT_SCRIPT to a persistent context or page (all frames)."""
    await context_or_page.add_init_script(KEEPALIVE_INIT_SCRIPT)
