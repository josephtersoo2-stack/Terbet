// TerBet MAIN-World Background Liveness & Anti-Throttle Shim
// Runs at document_start across ALL frames (including cross-origin game iframes)
// before game engines initialize their visibility listeners, timers, or WebSockets.
(() => {
  "use strict";
  if (window.__TERBET_KEEPALIVE_INSTALLED__) return;
  window.__TERBET_KEEPALIVE_INSTALLED__ = true;

  // --- 1. Visibility & Focus Spoofing ---
  try {
    Object.defineProperty(Document.prototype, "hidden", {
      configurable: true,
      enumerable: true,
      get: () => false
    });
  } catch (_) {}

  try {
    Object.defineProperty(Document.prototype, "webkitHidden", {
      configurable: true,
      enumerable: true,
      get: () => false
    });
  } catch (_) {}

  try {
    Object.defineProperty(Document.prototype, "visibilityState", {
      configurable: true,
      enumerable: true,
      get: () => "visible"
    });
  } catch (_) {}

  try {
    Object.defineProperty(Document.prototype, "webkitVisibilityState", {
      configurable: true,
      enumerable: true,
      get: () => "visible"
    });
  } catch (_) {}

  try {
    Document.prototype.hasFocus = function hasFocus() {
      return true;
    };
  } catch (_) {}

  // Block background/lifecycle events in capture phase on both window & document.
  // For "blur", only suppress window/document focus-loss events so real <input> blurs keep working.
  const blockLifecycleEvent = (evt) => {
    try {
      if (!evt) return;
      if (evt.type === "blur" && evt.target !== window && evt.target !== document) {
        return;
      }
      evt.stopImmediatePropagation();
      evt.stopPropagation();
    } catch (_) {}
  };

  const blockedEvents = [
    "visibilitychange",
    "webkitvisibilitychange",
    "blur",
    "pagehide",
    "freeze"
  ];
  for (const name of blockedEvents) {
    try {
      window.addEventListener(name, blockLifecycleEvent, { capture: true, passive: false });
      document.addEventListener(name, blockLifecycleEvent, { capture: true, passive: false });
    } catch (_) {}
  }

  // --- 2. Silent Zero-Gain AudioContext Anti-Throttle Anchor ---
  let audioCtx = null;
  let audioStarted = false;

  const ensureSilentAudioKeepAlive = () => {
    if (audioStarted) {
      try {
        if (audioCtx && audioCtx.state === "suspended") {
          audioCtx.resume().catch(() => {});
        }
      } catch (_) {}
      return;
    }
    const Ctor = window.AudioContext || window.webkitAudioContext;
    if (!Ctor) return;
    try {
      if (!audioCtx) {
        audioCtx = new Ctor();
        const gain = audioCtx.createGain();
        gain.gain.value = 0;
        const osc = audioCtx.createOscillator();
        osc.frequency.value = 1;
        osc.connect(gain);
        gain.connect(audioCtx.destination);
        osc.start(0);
      }
      if (audioCtx.state === "running") {
        audioStarted = true;
      } else {
        audioCtx.resume().then(() => {
          if (audioCtx && audioCtx.state === "running") {
            audioStarted = true;
          }
        }).catch(() => {});
      }
    } catch (_) {}
  };

  // Best-effort initial start + reliable start on first gesture
  ensureSilentAudioKeepAlive();
  const gestureEvents = ["pointerdown", "touchstart", "keydown", "click"];
  const onFirstGesture = () => {
    ensureSilentAudioKeepAlive();
    if (audioStarted) {
      for (const g of gestureEvents) {
        try {
          window.removeEventListener(g, onFirstGesture, true);
        } catch (_) {}
      }
    }
  };
  for (const g of gestureEvents) {
    try {
      window.addEventListener(g, onFirstGesture, { capture: true, passive: true });
    } catch (_) {}
  }

  // --- 3. Blob Web Worker requestAnimationFrame Fallback Ticker ---
  const nativeRaf = typeof window.requestAnimationFrame === "function"
    ? window.requestAnimationFrame.bind(window)
    : null;
  const nativeCancelRaf = typeof window.cancelAnimationFrame === "function"
    ? window.cancelAnimationFrame.bind(window)
    : null;

  if (nativeRaf) {
    let nextId = 1;
    const pendingCallbacks = new Map();
    const nativeIdByCustomId = new Map();
    let lastNativeTickMs = (typeof performance !== "undefined" && performance.now)
      ? performance.now()
      : Date.now();
    let fallbackWorker = null;

    const flushPendingFromWorker = () => {
      if (pendingCallbacks.size === 0) return;
      const now = (typeof performance !== "undefined" && performance.now)
        ? performance.now()
        : Date.now();
      // Only step in if native rAF has stalled for > 250ms
      if (now - lastNativeTickMs < 250) return;

      const batch = Array.from(pendingCallbacks.entries());
      pendingCallbacks.clear();
      for (const [id, cb] of batch) {
        const nId = nativeIdByCustomId.get(id);
        if (nId !== undefined && nativeCancelRaf) {
          try { nativeCancelRaf(nId); } catch (_) {}
        }
        nativeIdByCustomId.delete(id);
        try {
          cb(now);
        } catch (_) {}
      }
    };

    try {
      const workerCode = "setInterval(function(){ postMessage(1); }, 100);";
      const blob = new Blob([workerCode], { type: "application/javascript" });
      const blobUrl = URL.createObjectURL(blob);
      fallbackWorker = new Worker(blobUrl);
      fallbackWorker.onmessage = flushPendingFromWorker;
      try { URL.revokeObjectURL(blobUrl); } catch (_) {}
    } catch (_) {
      // Fallback if CSP blocks blob: workers
      setInterval(flushPendingFromWorker, 100);
    }

    try {
      window.requestAnimationFrame = function requestAnimationFrame(cb) {
        if (typeof cb !== "function") return 0;
        const id = nextId++;
        pendingCallbacks.set(id, cb);
        const nId = nativeRaf((ts) => {
          lastNativeTickMs = (typeof performance !== "undefined" && performance.now)
            ? performance.now()
            : Date.now();
          nativeIdByCustomId.delete(id);
          const fn = pendingCallbacks.get(id);
          if (!fn) return;
          pendingCallbacks.delete(id);
          fn(ts);
        });
        nativeIdByCustomId.set(id, nId);
        return id;
      };

      window.cancelAnimationFrame = function cancelAnimationFrame(id) {
        pendingCallbacks.delete(id);
        const nId = nativeIdByCustomId.get(id);
        if (nId !== undefined && nativeCancelRaf) {
          nativeIdByCustomId.delete(id);
          try { nativeCancelRaf(nId); } catch (_) {}
        }
      };
    } catch (_) {}
  }
})();
