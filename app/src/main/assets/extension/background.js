// TerBet Built-in WebExtension Background Coordinator
// Maintains native heartbeat port with Kotlin GeckoRuntime and relays tab IDs / fallback messages.

let nativeBgPort = null;

function connectBackgroundNative() {
  try {
    nativeBgPort = browser.runtime.connectNative("terbet_background");
    nativeBgPort.onMessage.addListener((msg) => {
      try {
        const payload = typeof msg === "string" ? JSON.parse(msg) : msg;
        if (payload && payload.type === "PING") {
          nativeBgPort.postMessage({ type: "PONG", ts: Date.now() });
        }
      } catch (err) {
        console.error("[TerBet BG] Failed parsing native background message", err);
      }
    });
    nativeBgPort.onDisconnect.addListener(() => {
      nativeBgPort = null;
      setTimeout(connectBackgroundNative, 2000);
    });
    nativeBgPort.postMessage({ type: "EXTENSION_READY", version: "2.0.0", ts: Date.now() });
  } catch (err) {
    console.warn("[TerBet BG] Native background port unavailable, retrying...", err);
    setTimeout(connectBackgroundNative, 2500);
  }
}

// Respond to content scripts requesting their Gecko tab metadata
browser.runtime.onMessage.addListener((message, sender) => {
  if (message && message.type === "GET_TAB_ID") {
    return Promise.resolve({
      tabId: sender && sender.tab && sender.tab.id !== undefined ? String(sender.tab.id) : "active",
      frameId: sender && sender.frameId !== undefined ? sender.frameId : 0
    });
  }
  return undefined;
});

connectBackgroundNative();
