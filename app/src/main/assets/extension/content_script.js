// TerBet Cross-Origin Iframe Telemetry, DOM Self-Test & Humanized Automation Content Script (all_frames: true)
(function () {
  if (window.__TERBET_BRIDGE_INSTALLED__) return;
  window.__TERBET_BRIDGE_INSTALLED__ = true;

  const isIframe = window.self !== window.top;
  let nativePort = null;
  let detectedGame = false;
  let lastEmitTs = 0;
  let lastHeartbeatTs = 0;
  let lastStateHash = "";
  let otaSelectors = null;
  let reconnectTimer = null;

  // Baseline multi-provider crash game CSS selectors (dynamically overridden by APPLY_OTA_SELECTORS from Kotlin)
  const DEFAULT_SELECTORS = {
    multiplier: [
      ".crash-multiplier",
      ".payouts-wrapper .payout",
      ".payout-value",
      ".multiplier-readout",
      ".coefficient",
      ".coeff-value",
      "[data-testid='multiplier']",
      "[class*='multiplier']",
      "[class*='payout']"
    ],
    balance: [
      ".wallet-balance",
      ".balance-amount",
      ".m-balance",
      ".user-bal",
      ".header-balance",
      "[data-testid='balance']",
      "[class*='balance']"
    ],
    waitingIndicator: [
      ".waiting-next-round",
      "[data-testid='waiting-indicator']",
      "[class*='waiting']"
    ],
    crashedIndicator: [
      ".flew-away",
      ".crashed-banner",
      "[data-testid='crashed-indicator']",
      "[class*='crashed']"
    ],
    historyItems: [
      ".payouts-block .payout",
      ".history-item",
      ".crash-history-item",
      ".result-history .bubble-multiplier",
      "[class*='history'] [class*='multiplier']",
      "[class*='payouts'] span"
    ],
    panel1Stake: [
      "#panel1-stake",
      "input[data-testid='bet-input-1']",
      ".bet-control:nth-of-type(1) input[type='text']",
      ".bet-control:nth-of-type(1) input[type='number']",
      "input.stake",
      ".bet-input input",
      "input[class*='bet']"
    ],
    panel2Stake: [
      "#panel2-stake",
      "input[data-testid='bet-input-2']",
      ".bet-control:nth-of-type(2) input[type='text']",
      ".bet-control:nth-of-type(2) input[type='number']"
    ],
    panel1BetBtn: [
      "#panel1-bet-btn",
      "button[data-testid='bet-btn-1']",
      ".bet-control:nth-of-type(1) button.bet",
      ".bet-control:nth-of-type(1) button[class*='bet']",
      "button.btn-bet",
      "button[class*='place-bet']"
    ],
    panel2BetBtn: [
      "#panel2-bet-btn",
      "button[data-testid='bet-btn-2']",
      ".bet-control:nth-of-type(2) button.bet",
      ".bet-control:nth-of-type(2) button[class*='bet']"
    ],
    panel1CashoutBtn: [
      "#panel1-cashout-btn",
      "button[data-testid='cashout-btn-1']",
      ".bet-control:nth-of-type(1) button.cashout",
      ".bet-control:nth-of-type(1) button[class*='cashout']",
      "button[class*='cash-out']"
    ],
    panel2CashoutBtn: [
      "#panel2-cashout-btn",
      "button[data-testid='cashout-btn-2']",
      ".bet-control:nth-of-type(2) button.cashout",
      ".bet-control:nth-of-type(2) button[class*='cashout']"
    ],
    panel1AutoCashoutToggle: [
      "#panel1-autocashout-toggle",
      ".bet-control:nth-of-type(1) input[type='checkbox']",
      ".bet-control:nth-of-type(1) [class*='auto-cashout'] [class*='toggle']"
    ],
    panel2AutoCashoutToggle: [
      "#panel2-autocashout-toggle",
      ".bet-control:nth-of-type(2) input[type='checkbox']",
      ".bet-control:nth-of-type(2) [class*='auto-cashout'] [class*='toggle']"
    ],
    panel1AutoCashoutInput: [
      "#panel1-autocashout",
      ".bet-control:nth-of-type(1) input[class*='auto']",
      ".bet-control:nth-of-type(1) input[placeholder*='1.']",
      "input[class*='autocashout']"
    ],
    panel2AutoCashoutInput: [
      "#panel2-autocashout",
      ".bet-control:nth-of-type(2) input[class*='auto']"
    ],
    oneTapModal: [
      ".one-tap-modal",
      "[data-testid='one-tap-modal']"
    ],
    oneTapModalBtn: [
      "button[data-testid='confirm-one-tap']",
      ".modal button.confirm",
      "button[class*='one-tap']",
      "button[class*='confirm']"
    ]
  };

  /**
   * Normalizes both canonical nested OTA selector JSON (`p1.stakeInput`, `historyStrip`, `oneTapConfirmBtn`, ...)
   * and legacy flat maps into our internal selector dictionary.
   */
  function normalizeOtaSelectors(raw) {
    if (!raw || typeof raw !== "object") return null;
    const out = {};
    const assign = (targetKey, value) => {
      if (!value) return;
      if (Array.isArray(value)) {
        const cleaned = value.filter((v) => typeof v === "string" && v.trim().length > 0);
        if (cleaned.length > 0) out[targetKey] = cleaned;
      } else if (typeof value === "string" && value.trim().length > 0) {
        out[targetKey] = [value.trim()];
      }
    };

    assign("balance", raw.balance);
    assign("multiplier", raw.multiplier);
    assign("waitingIndicator", raw.waitingIndicator);
    assign("crashedIndicator", raw.crashedIndicator);
    assign("historyItems", raw.historyStrip || raw.historyItems);
    assign("oneTapModal", raw.oneTapModal);
    assign("oneTapModalBtn", raw.oneTapConfirmBtn || raw.oneTapModalBtn);

    // Legacy flat fallbacks
    assign("panel1Stake", raw.panel1Stake || raw.betInput);
    assign("panel1CashoutBtn", raw.panel1CashoutBtn || raw.cashoutButton);
    assign("panel1BetBtn", raw.panel1BetBtn);
    assign("panel1AutoCashoutInput", raw.panel1AutoCashoutInput);
    assign("panel1AutoCashoutToggle", raw.panel1AutoCashoutToggle);
    assign("panel2Stake", raw.panel2Stake);
    assign("panel2BetBtn", raw.panel2BetBtn);
    assign("panel2CashoutBtn", raw.panel2CashoutBtn);
    assign("panel2AutoCashoutInput", raw.panel2AutoCashoutInput);
    assign("panel2AutoCashoutToggle", raw.panel2AutoCashoutToggle);

    // Canonical Phase 5 nested p1/p2 blocks
    if (raw.p1 && typeof raw.p1 === "object") {
      assign("panel1Stake", raw.p1.stakeInput);
      assign("panel1BetBtn", raw.p1.betBtn);
      assign("panel1CashoutBtn", raw.p1.cashoutBtn);
      assign("panel1AutoCashoutToggle", raw.p1.autoCashoutToggle);
      assign("panel1AutoCashoutInput", raw.p1.autoCashoutInput);
    }
    if (raw.p2 && typeof raw.p2 === "object") {
      assign("panel2Stake", raw.p2.stakeInput);
      assign("panel2BetBtn", raw.p2.betBtn);
      assign("panel2CashoutBtn", raw.p2.cashoutBtn);
      assign("panel2AutoCashoutToggle", raw.p2.autoCashoutToggle);
      assign("panel2AutoCashoutInput", raw.p2.autoCashoutInput);
    }

    return out;
  }

  function getSelectors(key) {
    const merged = [];
    if (otaSelectors && otaSelectors[key]) {
      if (Array.isArray(otaSelectors[key])) {
        merged.push(...otaSelectors[key]);
      } else if (typeof otaSelectors[key] === "string") {
        merged.push(otaSelectors[key]);
      }
    }
    const defaults = DEFAULT_SELECTORS[key] || [];
    for (const sel of defaults) {
      if (!merged.includes(sel)) merged.push(sel);
    }
    return merged;
  }

  function queryFirst(key) {
    const list = getSelectors(key);
    for (const sel of list) {
      try {
        const el = document.querySelector(sel);
        if (el) return el;
      } catch (_) {}
    }
    return null;
  }

  function queryAll(key) {
    const list = getSelectors(key);
    for (const sel of list) {
      try {
        const nodes = document.querySelectorAll(sel);
        if (nodes && nodes.length > 0) return Array.from(nodes);
      } catch (_) {}
    }
    return [];
  }

  function parseNumericText(raw) {
    if (!raw) return null;
    const cleaned = String(raw).replace(/,/g, "").replace(/[^\d.]/g, "");
    if (!cleaned) return null;
    const num = parseFloat(cleaned);
    return Number.isFinite(num) ? num : null;
  }

  function parseMultiplier(raw) {
    if (!raw) return null;
    const match = String(raw).match(/(\d+(?:\.\d{1,2})?)\s*x/i);
    if (match) {
      const val = parseFloat(match[1]);
      return Number.isFinite(val) && val >= 1.0 && val < 100000 ? val : null;
    }
    const val = parseNumericText(raw);
    return val !== null && val >= 1.0 && val < 100000 ? val : null;
  }

  /**
   * Box-Muller Gaussian-like random delay clamped strictly within [minMs, maxMs] (default 250ms–850ms)
   * so DOM interactions resemble natural human motor variance rather than rigid machine ticks.
   */
  function gaussianDelayMs(minMs = 250, maxMs = 850) {
    const u1 = Math.max(1e-6, Math.random());
    const u2 = Math.random();
    const z = Math.sqrt(-2.0 * Math.log(u1)) * Math.cos(2.0 * Math.PI * u2);
    const mean = (minMs + maxMs) / 2;
    const stdDev = (maxMs - minMs) / 6;
    const sample = Math.round(mean + z * stdDev);
    return Math.max(minMs, Math.min(maxMs, sample));
  }

  function isCrashGameFrame() {
    const href = (window.location.href || "").toLowerCase();
    const urlSignals = [
      "aviator", "spribe", "superhero", "super-hero", "super_hero",
      "spacexy", "space-xy", "bgaming", "crash", "jetx", "smartsoft",
      "football.com", "sportybet", "bet9ja"
    ];
    if (urlSignals.some((s) => href.includes(s))) {
      if (!isIframe) {
        return !!(document.querySelector("canvas") && queryFirst("multiplier"));
      }
      return true;
    }
    if (isIframe && document.querySelector("canvas") && queryFirst("multiplier")) {
      return true;
    }
    return false;
  }

  function sendNative(payload) {
    if (!nativePort) return;
    try {
      nativePort.postMessage(payload);
    } catch (err) {
      console.warn("[TerBet CS] Failed posting native message", err);
    }
  }

  function detectPhase(multEl, multVal) {
    const crashedEl = queryFirst("crashedIndicator");
    if (crashedEl && crashedEl.offsetParent !== null) {
      return "CRASHED";
    }
    const waitingEl = queryFirst("waitingIndicator");
    if (waitingEl && waitingEl.offsetParent !== null) {
      return "WAITING";
    }
    const bodyText = ((multEl && multEl.parentElement && multEl.parentElement.innerText) || "").toLowerCase();
    if (
      bodyText.includes("flew away") ||
      bodyText.includes("crashed") ||
      bodyText.includes("busted") ||
      bodyText.includes("exploded")
    ) {
      return "CRASHED";
    }
    if (
      bodyText.includes("waiting") ||
      bodyText.includes("next round") ||
      bodyText.includes("place your bet") ||
      bodyText.includes("starting")
    ) {
      return "WAITING";
    }
    if (multVal !== null && multVal > 1.0) {
      return "RUNNING";
    }
    return "WAITING";
  }

  function readTelemetryAndEmit(force) {
    const now = Date.now();
    if (!force && now - lastEmitTs < 80) return;

    const multEl = queryFirst("multiplier");
    const balEl = queryFirst("balance");
    const historyNodes = queryAll("historyItems");

    const multVal = multEl ? parseMultiplier(multEl.textContent) : null;
    const balVal = balEl ? parseNumericText(balEl.textContent) : null;
    const history = [];
    for (const node of historyNodes.slice(0, 12)) {
      const m = parseMultiplier(node.textContent);
      if (m !== null) history.push(m);
    }

    if (multVal === null && balVal === null && history.length === 0 && !detectedGame) {
      return;
    }

    const phase = detectPhase(multEl, multVal);
    const snapshot = {
      type: "TELEMETRY_UPDATE",
      tabId: "session",
      phase: phase,
      multiplier: multVal !== null ? multVal : 1.0,
      balance: balVal,
      history: history,
      frameUrl: window.location.href,
      isIframe: isIframe,
      timestamp: now
    };

    const hash = `${snapshot.phase}|${snapshot.multiplier}|${snapshot.balance}|${history.slice(0, 5).join(",")}`;
    if (!force && hash === lastStateHash) return;

    lastStateHash = hash;
    lastEmitTs = now;
    sendNative(snapshot);
  }

  /**
   * Dispatches a full pointer/mouse click sequence with ±3px bounding-box coordinate jitter.
   */
  function dispatchHumanClick(el) {
    if (!el) return false;
    const rect = el.getBoundingClientRect();
    const maxJitterX = Math.min(3, Math.max(1, rect.width * 0.15));
    const maxJitterY = Math.min(3, Math.max(1, rect.height * 0.15));
    const jitterX = (Math.random() * 2 - 1) * maxJitterX;
    const jitterY = (Math.random() * 2 - 1) * maxJitterY;
    const clientX = rect.left + rect.width / 2 + jitterX;
    const clientY = rect.top + rect.height / 2 + jitterY;
    const opts = { bubbles: true, cancelable: true, view: window, clientX, clientY };
    try {
      el.dispatchEvent(new PointerEvent("pointerdown", opts));
      el.dispatchEvent(new MouseEvent("mousedown", opts));
      el.dispatchEvent(new PointerEvent("pointerup", opts));
      el.dispatchEvent(new MouseEvent("mouseup", opts));
      el.dispatchEvent(new MouseEvent("click", opts));
      return true;
    } catch (_) {
      try {
        el.click();
        return true;
      } catch (e) {
        return false;
      }
    }
  }

  function setInputValue(inputEl, valueStr) {
    if (!inputEl) return false;
    try {
      inputEl.focus();
      const proto = window.HTMLInputElement.prototype;
      const descriptor = Object.getOwnPropertyDescriptor(proto, "value");
      if (descriptor && descriptor.set) {
        descriptor.set.call(inputEl, String(valueStr));
      } else {
        inputEl.value = String(valueStr);
      }
      inputEl.dispatchEvent(new Event("input", { bubbles: true }));
      inputEl.dispatchEvent(new Event("change", { bubbles: true }));
      inputEl.blur();
      return true;
    } catch (_) {
      return false;
    }
  }

  function checkAndConfirmOneTapModal() {
    const modalEl = queryFirst("oneTapModal");
    const candidates = queryAll("oneTapModalBtn");
    for (const btn of candidates) {
      const txt = (btn.textContent || "").toLowerCase();
      const insideModal = modalEl ? modalEl.contains(btn) : false;
      if (
        (insideModal || txt.includes("one-tap") || txt.includes("one tap") || txt.includes("continue") || txt.includes("confirm")) &&
        btn.offsetParent !== null
      ) {
        dispatchHumanClick(btn);
        sendNative({
          type: "ONE_TAP_MODAL_CONFIRMED",
          tabId: "session",
          timestamp: Date.now()
        });
        return;
      }
    }
  }

  /**
   * Phase 5 Pre-Arm DOM Self-Test:
   * Verifies that critical crash-game DOM controls exist in the active game frame
   * before REAL-money automation is permitted to arm.
   */
  function executeDomSelfTest() {
    // Non-game wrapper frames stay quiet if another iframe is hosting the crash game
    if (!detectedGame && !isCrashGameFrame() && !queryFirst("panel1BetBtn") && !queryFirst("multiplier")) {
      return;
    }
    const requiredChecks = [
      ["balance", "balance"],
      ["multiplier", "multiplier"],
      ["p1.stakeInput", "panel1Stake"],
      ["p1.betBtn", "panel1BetBtn"],
      ["historyStrip", "historyItems"]
    ];
    const missingKeys = [];
    for (const [label, internalKey] of requiredChecks) {
      const found = internalKey === "historyItems"
        ? queryAll(internalKey).length > 0
        : queryFirst(internalKey) !== null;
      if (!found) {
        missingKeys.push(label);
      }
    }
    sendNative({
      type: "DOM_SELF_TEST_RESULT",
      tabId: "session",
      passed: missingKeys.length === 0,
      missingKeys: missingKeys,
      timestamp: Date.now()
    });
  }

  function handleCommand(rawMsg) {
    const cmd = typeof rawMsg === "string" ? JSON.parse(rawMsg) : rawMsg;
    if (!cmd || !cmd.command) return;

    const panel = cmd.panel === 2 ? 2 : 1;

    switch (cmd.command) {
      case "APPLY_OTA_SELECTORS": {
        if (cmd.selectorsJson) {
          try {
            const parsed = typeof cmd.selectorsJson === "string"
              ? JSON.parse(cmd.selectorsJson)
              : cmd.selectorsJson;
            otaSelectors = normalizeOtaSelectors(parsed);
            readTelemetryAndEmit(true);
          } catch (err) {
            sendNative({
              type: "AUTOMATION_ERROR",
              tabId: "session",
              code: "OTA_PARSE_FAILED",
              message: String(err)
            });
          }
        }
        break;
      }

      case "RUN_DOM_SELF_TEST": {
        executeDomSelfTest();
        break;
      }

      case "PLACE_BET": {
        if (!detectedGame && !queryFirst("panel1BetBtn") && !queryFirst("panel2BetBtn")) return;
        const stakeEl = queryFirst(panel === 2 ? "panel2Stake" : "panel1Stake");
        const autoToggleEl = queryFirst(panel === 2 ? "panel2AutoCashoutToggle" : "panel1AutoCashoutToggle");
        const autoEl = queryFirst(panel === 2 ? "panel2AutoCashoutInput" : "panel1AutoCashoutInput");
        const betBtn = queryFirst(panel === 2 ? "panel2BetBtn" : "panel1BetBtn");

        if (!betBtn) {
          if (detectedGame) {
            sendNative({
              type: "AUTOMATION_ERROR",
              tabId: "session",
              code: "BET_BTN_NOT_FOUND",
              message: `Panel ${panel} bet button not found in DOM`
            });
          }
          return;
        }

        // Step 1: Set stake input immediately
        if (stakeEl && cmd.stake !== undefined && cmd.stake !== null) {
          setInputValue(stakeEl, cmd.stake);
        }

        // Step 2: Gaussian delay (250ms-850ms) -> Toggle & set Auto-Cashout
        const delayBeforeAuto = gaussianDelayMs(250, 850);
        setTimeout(() => {
          if (autoToggleEl && autoToggleEl.type === "checkbox" && !autoToggleEl.checked && cmd.autoCashout !== undefined && cmd.autoCashout !== null) {
            dispatchHumanClick(autoToggleEl);
          }
          if (autoEl && cmd.autoCashout !== undefined && cmd.autoCashout !== null) {
            setInputValue(autoEl, cmd.autoCashout);
          }

          // Step 3: Gaussian delay (250ms-850ms) -> Human-jittered click on Bet button
          const delayBeforeClick = gaussianDelayMs(250, 850);
          setTimeout(() => {
            const clicked = dispatchHumanClick(betBtn);
            if (clicked) {
              sendNative({
                type: "BET_SUBMITTED",
                tabId: "session",
                panel: panel,
                stake: Number(cmd.stake || 0),
                timestamp: Date.now()
              });
              setTimeout(checkAndConfirmOneTapModal, gaussianDelayMs(250, 500));
            }
          }, delayBeforeClick);
        }, delayBeforeAuto);
        break;
      }

      case "CASH_OUT": {
        const cashoutBtn = queryFirst(panel === 2 ? "panel2CashoutBtn" : "panel1CashoutBtn");
        if (!cashoutBtn) return;
        const clicked = dispatchHumanClick(cashoutBtn);
        if (clicked) {
          const multEl = queryFirst("multiplier");
          const mult = multEl ? parseMultiplier(multEl.textContent) : null;
          sendNative({
            type: "CASHOUT_SUBMITTED",
            tabId: "session",
            panel: panel,
            multiplier: mult,
            timestamp: Date.now()
          });
        }
        break;
      }

      case "SET_AUTO_BET": {
        const autoEl = queryFirst(panel === 2 ? "panel2AutoCashoutInput" : "panel1AutoCashoutInput");
        if (autoEl && cmd.autoCashout !== undefined && cmd.autoCashout !== null) {
          setInputValue(autoEl, cmd.autoCashout);
          sendNative({
            type: "AUTO_BET_TOGGLED",
            tabId: "session",
            panel: panel,
            enabled: Boolean(cmd.enableAutoBet)
          });
        }
        break;
      }

      case "TAP_LEARNED_FINGERPRINT": {
        // Lobby navigation always runs in the top-level document frame
        if (isIframe) return;
        const targetEl = findElementByFingerprint(cmd.cssSelector, cmd.textMatch);
        if (targetEl) {
          try {
            targetEl.scrollIntoView({ behavior: "smooth", block: "center" });
          } catch (_) {}
          setTimeout(() => {
            dispatchHumanClick(targetEl);
            sendNative({
              type: "FINGERPRINT_TAP_RESULT",
              tabId: "session",
              found: true,
              selector: cmd.cssSelector || buildStableSelector(targetEl),
              timestamp: Date.now()
            });
          }, gaussianDelayMs(160, 320));
        } else {
          sendNative({
            type: "FINGERPRINT_TAP_RESULT",
            tabId: "session",
            found: false,
            selector: cmd.cssSelector || null,
            timestamp: Date.now()
          });
        }
        break;
      }

      case "VISION_POINT_ACTION": {
        if (isIframe) return;
        const action = String(cmd.visionAction || "").toUpperCase();
        if (action === "SCROLL") {
          const dir = String(cmd.scrollDirection || "DOWN").toUpperCase();
          const deltaY = dir === "UP" ? -420 : 420;
          try {
            window.scrollBy({ top: deltaY, behavior: "smooth" });
          } catch (_) {
            window.scrollBy(0, deltaY);
          }
          break;
        }
        const xNorm = Number(cmd.xNorm || 0);
        const yNorm = Number(cmd.yNorm || 0);
        const px = Math.max(0, Math.min(window.innerWidth - 1, Math.round((xNorm / 1000) * window.innerWidth)));
        const py = Math.max(0, Math.min(window.innerHeight - 1, Math.round((yNorm / 1000) * window.innerHeight)));
        const hitEl = document.elementFromPoint(px, py);
        if (!hitEl) break;

        if (action === "TYPE") {
          const inputTarget = hitEl.closest("input, textarea") || hitEl;
          setInputValue(inputTarget, String(cmd.textToType || ""));
          break;
        }

        if (action === "TAP") {
          const clickable = hitEl.closest("a, button, [role='button'], [onclick], .game-card, .game-item") || hitEl;
          const selector = buildStableSelector(clickable);
          const textMatch = extractElementLabel(clickable);
          dispatchHumanClick(clickable);
          sendNative({
            type: "VISION_FINGERPRINT_CAPTURED",
            tabId: "session",
            cssSelector: selector,
            textMatch: textMatch,
            xNorm: xNorm,
            yNorm: yNorm,
            timestamp: Date.now()
          });
        }
        break;
      }
    }
  }

  function extractElementLabel(el) {
    if (!el) return "";
    const aria = el.getAttribute && (el.getAttribute("aria-label") || el.getAttribute("title") || el.getAttribute("alt"));
    if (aria && aria.trim()) return aria.trim().slice(0, 64);
    const img = el.querySelector && el.querySelector("img[alt]");
    if (img && img.getAttribute("alt")) return img.getAttribute("alt").trim().slice(0, 64);
    const text = (el.innerText || el.textContent || "").replace(/\s+/g, " ").trim();
    return text.slice(0, 64);
  }

  function buildStableSelector(el) {
    if (!el || el.nodeType !== 1) return "";
    if (el.id && /^[A-Za-z][A-Za-z0-9_-]{1,48}$/.test(el.id)) {
      return `#${el.id}`;
    }
    const testId = el.getAttribute && el.getAttribute("data-testid");
    if (testId) return `[data-testid="${testId.replace(/"/g, '\\"')}"]`;
    const href = el.getAttribute && el.getAttribute("href");
    if (el.tagName === "A" && href && href.length < 120) {
      return `a[href="${href.replace(/"/g, '\\"')}"]`;
    }
    const parts = [];
    let current = el;
    let depth = 0;
    while (current && current.nodeType === 1 && depth < 4 && current !== document.body) {
      let part = current.tagName.toLowerCase();
      if (current.classList && current.classList.length > 0) {
        const safeClasses = Array.from(current.classList)
          .filter((c) => /^[A-Za-z][A-Za-z0-9_-]{1,32}$/.test(c))
          .slice(0, 2);
        if (safeClasses.length > 0) {
          part += "." + safeClasses.join(".");
        }
      }
      parts.unshift(part);
      current = current.parentElement;
      depth++;
    }
    return parts.join(" > ");
  }

  function findElementByFingerprint(cssSelector, textMatch) {
    if (cssSelector && typeof cssSelector === "string" && cssSelector.trim().length > 0) {
      try {
        const direct = document.querySelector(cssSelector);
        if (direct && direct.offsetParent !== null) return direct;
      } catch (_) {}
    }
    if (textMatch && typeof textMatch === "string" && textMatch.trim().length > 0) {
      const needle = textMatch.trim().toLowerCase();
      const candidates = document.querySelectorAll("a, button, [role='button'], img[alt], .game-card, .game-item, div, span");
      for (const node of candidates) {
        if (node.offsetParent === null) continue;
        const label = extractElementLabel(node).toLowerCase();
        if (label && (label === needle || (label.length <= 48 && label.includes(needle)))) {
          return node.closest("a, button, [role='button'], .game-card, .game-item") || node;
        }
      }
    }
    return null;
  }

  function connectNativeBridge() {
    try {
      nativePort = browser.runtime.connectNative("terbet_bridge");
      nativePort.onMessage.addListener((msg) => {
        try {
          handleCommand(msg);
        } catch (err) {
          sendNative({
            type: "AUTOMATION_ERROR",
            tabId: "session",
            code: "COMMAND_EXCEPTION",
            message: String(err)
          });
        }
      });
      nativePort.onDisconnect.addListener(() => {
        nativePort = null;
        clearTimeout(reconnectTimer);
        reconnectTimer = setTimeout(connectNativeBridge, 2000);
      });

      checkGameFrameAndNotify();
    } catch (err) {
      clearTimeout(reconnectTimer);
      reconnectTimer = setTimeout(connectNativeBridge, 2500);
    }
  }

  function checkGameFrameAndNotify() {
    if (!detectedGame && isCrashGameFrame()) {
      detectedGame = true;
      sendNative({
        type: "IFRAME_DETECTED",
        tabId: "session",
        iframeUrl: window.location.href,
        isIframe: isIframe,
        timestamp: Date.now()
      });
      readTelemetryAndEmit(true);
    }
  }

  function startDomObserver() {
    const target = document.documentElement || document.body;
    if (!target) {
      window.addEventListener("DOMContentLoaded", startDomObserver, { once: true });
      return;
    }

    const observer = new MutationObserver(() => {
      if (!detectedGame) checkGameFrameAndNotify();
      readTelemetryAndEmit(false);
    });

    observer.observe(target, {
      childList: true,
      subtree: true,
      characterData: true
    });

    // Periodic lightweight telemetry check & keep-alive heartbeat so TabHeartbeatWatchdog stays green
    setInterval(() => {
      if (!detectedGame) checkGameFrameAndNotify();
      readTelemetryAndEmit(false);
      const now = Date.now();
      if (nativePort && now - lastHeartbeatTs >= 5000) {
        lastHeartbeatTs = now;
        sendNative({
          type: "HEARTBEAT",
          tabId: "session",
          isIframe: isIframe,
          detectedGame: detectedGame,
          timestamp: now
        });
      }
    }, 750);
  }

  connectNativeBridge();
  startDomObserver();
})();
