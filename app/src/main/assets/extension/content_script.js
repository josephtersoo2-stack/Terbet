// TerBet Cross-Origin Iframe Telemetry, Zero-LLM Lobby Navigator, Calibration & Humanized Automation (all_frames: true)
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
  let activeCalibrationTarget = null;
  let calibrationClickHandler = null;

  // Baseline multi-provider crash game CSS selectors (dynamically overridden by APPLY_OTA_SELECTORS from Kotlin)
  const DEFAULT_SELECTORS = {
    multiplier: [
      ".crash-multiplier",
      ".payouts-wrapper .payout",
      ".payout-value",
      ".multiplier-readout",
      ".coefficient",
      ".coeff-value",
      ".stage-board .payout",
      "[data-testid='multiplier']",
      "[class*='multiplier']",
      "[class*='payout']"
    ],
    balance: [
      ".wallet-balance",
      ".balance-amount",
      ".balance .amount",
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
      ".payouts-wrapper .payout",
      ".history-item",
      ".crash-history-item",
      ".result-history .bubble-multiplier",
      "[class*='history'] [class*='multiplier']",
      "[class*='payouts'] span",
      "[class*='payouts'] div"
    ],
    panel1Stake: [
      "#panel1-stake",
      "input[data-testid='bet-input-1']",
      "app-bet-control:nth-of-type(1) input",
      ".bet-control:nth-of-type(1) input[type='text']",
      ".bet-control:nth-of-type(1) input[type='number']",
      ".bet-block:nth-of-type(1) input",
      ".spinner .input input",
      "input.stake",
      ".bet-input input",
      "input[class*='bet']"
    ],
    panel2Stake: [
      "#panel2-stake",
      "input[data-testid='bet-input-2']",
      "app-bet-control:nth-of-type(2) input",
      ".bet-control:nth-of-type(2) input[type='text']",
      ".bet-control:nth-of-type(2) input[type='number']",
      ".bet-block:nth-of-type(2) input"
    ],
    panel1BetBtn: [
      "#panel1-bet-btn",
      "button[data-testid='bet-btn-1']",
      "app-bet-control:nth-of-type(1) button.bet",
      ".bet-control:nth-of-type(1) button.bet",
      ".bet-control:nth-of-type(1) button[class*='bet']",
      ".bet-block:nth-of-type(1) button.bet",
      "button.btn-bet",
      "button.bet",
      "button[class*='place-bet']"
    ],
    panel2BetBtn: [
      "#panel2-bet-btn",
      "button[data-testid='bet-btn-2']",
      "app-bet-control:nth-of-type(2) button.bet",
      ".bet-control:nth-of-type(2) button.bet",
      ".bet-control:nth-of-type(2) button[class*='bet']",
      ".bet-block:nth-of-type(2) button.bet"
    ],
    panel1CashoutBtn: [
      "#panel1-cashout-btn",
      "button[data-testid='cashout-btn-1']",
      "app-bet-control:nth-of-type(1) button.cashout",
      ".bet-control:nth-of-type(1) button.cashout",
      ".bet-control:nth-of-type(1) button[class*='cashout']",
      "button.cashout",
      "button[class*='cash-out']"
    ],
    panel2CashoutBtn: [
      "#panel2-cashout-btn",
      "button[data-testid='cashout-btn-2']",
      "app-bet-control:nth-of-type(2) button.cashout",
      ".bet-control:nth-of-type(2) button.cashout",
      ".bet-control:nth-of-type(2) button[class*='cashout']"
    ],
    panel1AutoCashoutToggle: [
      "#panel1-autocashout-toggle",
      "app-bet-control:nth-of-type(1) input[type='checkbox']",
      ".bet-control:nth-of-type(1) input[type='checkbox']",
      ".bet-control:nth-of-type(1) [class*='auto-cashout'] [class*='toggle']"
    ],
    panel2AutoCashoutToggle: [
      "#panel2-autocashout-toggle",
      "app-bet-control:nth-of-type(2) input[type='checkbox']",
      ".bet-control:nth-of-type(2) input[type='checkbox']",
      ".bet-control:nth-of-type(2) [class*='auto-cashout'] [class*='toggle']"
    ],
    panel1AutoCashoutInput: [
      "#panel1-autocashout",
      "app-bet-control:nth-of-type(1) input[class*='auto']",
      ".bet-control:nth-of-type(1) input[class*='auto']",
      ".bet-control:nth-of-type(1) input[placeholder*='1.']",
      "input[class*='autocashout']"
    ],
    panel2AutoCashoutInput: [
      "#panel2-autocashout",
      "app-bet-control:nth-of-type(2) input[class*='auto']",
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

  function isElementVisible(el) {
    if (!el || el.nodeType !== 1) return false;
    const rect = el.getBoundingClientRect();
    if (rect.width <= 0 || rect.height <= 0) return false;
    const style = window.getComputedStyle(el);
    if (!style || style.display === "none" || style.visibility === "hidden" || parseFloat(style.opacity || "1") === 0) {
      return false;
    }
    return true;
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
   * Scrapes the top-bar real wallet balance (e.g. "NGN 2,065.80" or "2,065.80 NGN") even when
   * selectors vary across Football.com lobby vs Spribe Aviator header.
   */
  function findHeaderBalanceValue() {
    const balEl = queryFirst("balance");
    if (balEl) {
      const parsed = parseNumericText(balEl.textContent);
      if (parsed !== null) return parsed;
    }
    try {
      const nodes = document.querySelectorAll("header *, nav *, [class*='header'] *, [class*='top'] *, button, a, span, div");
      let checked = 0;
      for (const node of nodes) {
        if (checked++ > 220) break;
        if (node.children && node.children.length > 2) continue;
        if (!isElementVisible(node)) continue;
        const rect = node.getBoundingClientRect();
        if (rect.top > 130) continue; // Strictly top header strip
        const txt = (node.textContent || "").replace(/\s+/g, " ").trim();
        if (!txt || txt.length > 28) continue;
        const m = txt.match(/^(?:(?:NGN|₦)\s*([\d,]+(?:\.\d{1,2})?)|([\d,]+(?:\.\d{1,2})?)\s*(?:NGN|₦))$/i);
        if (m) {
          const val = parseNumericText(m[1] || m[2]);
          if (val !== null) return val;
        }
      }
    } catch (_) {}
    return null;
  }

  /**
   * Heuristic fallback for Bet button inside crash-game frames (e.g. Spribe Aviator green "Bet 10.00 NGN" button).
   */
  function findBetButtonHeuristic(panel) {
    const direct = queryFirst(panel === 2 ? "panel2BetBtn" : "panel1BetBtn");
    if (direct) return direct;
    try {
      const btns = Array.from(document.querySelectorAll("button")).filter((b) => {
        if (!isElementVisible(b)) return false;
        const txt = (b.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
        return txt === "bet" || txt.startsWith("bet ") || txt.includes("place bet");
      });
      if (btns.length > 0) {
        return panel === 2 && btns.length > 1 ? btns[1] : btns[0];
      }
    } catch (_) {}
    return null;
  }

  function findStakeInputHeuristic(panel) {
    const direct = queryFirst(panel === 2 ? "panel2Stake" : "panel1Stake");
    if (direct) return direct;
    try {
      const inputs = Array.from(document.querySelectorAll("input[type='text'], input[type='number'], input:not([type])")).filter((inp) => {
        if (!isElementVisible(inp)) return false;
        const ph = (inp.getAttribute("placeholder") || "").toLowerCase();
        if (ph.includes("search") || ph.includes("phone") || ph.includes("email") || ph.includes("password")) return false;
        const val = parseNumericText(inp.value);
        return val !== null && val >= 1 && val <= 1000000;
      });
      if (inputs.length > 0) {
        return panel === 2 && inputs.length > 1 ? inputs[1] : inputs[0];
      }
    } catch (_) {}
    return null;
  }

  function gaussianDelayMs(minMs = 250, maxMs = 850) {
    const u1 = Math.max(1e-6, Math.random());
    const u2 = Math.random();
    const z = Math.sqrt(-2.0 * Math.log(u1)) * Math.cos(2.0 * Math.PI * u2);
    const mean = (minMs + maxMs) / 2;
    const stdDev = (maxMs - minMs) / 6;
    const sample = Math.round(mean + z * stdDev);
    return Math.max(minMs, Math.min(maxMs, sample));
  }

  /**
   * Strict crash-game frame detector.
   * Deliberately excludes bare sportsbook lobby hostnames (football.com / sportybet / bet9ja)
   * so hidden lobby analytics/promo iframes NEVER falsely trigger IFRAME OK or DOM Self-Test!
   */
  function isCrashGameFrame() {
    const href = (window.location.href || "").toLowerCase();
    const isTinyHiddenFrame = isIframe && (window.innerWidth < 220 || window.innerHeight < 220);
    if (isTinyHiddenFrame) return false;

    const dedicatedGameSignals = [
      "spribe", "aviator", "superhero", "super-hero", "super_hero",
      "superjet", "super-jet", "spacexy", "space-xy", "bgaming",
      "jetx", "smartsoft", "crash-game", "crashgame", "turbo-games",
      "spribegaming", "launch.spribe", "evoplay"
    ];

    const hasDedicatedGameUrl = dedicatedGameSignals.some((s) => href.includes(s));
    const hasCanvas = !!document.querySelector("canvas");
    const hasMultiplier = !!queryFirst("multiplier");
    const hasBetBtn = !!findBetButtonHeuristic(1);
    const hasHistory = queryAll("historyItems").length >= 2;

    if (isIframe) {
      if (hasDedicatedGameUrl) return true;
      // Generic crash game iframe (even if proxied under a sportsbook path like /game/launch/...)
      if (hasCanvas && (hasMultiplier || hasBetBtn || hasHistory)) return true;
      if (hasBetBtn && (hasMultiplier || hasHistory)) return true;
      return false;
    }

    // Top-level document: only counts as a crash game if NOT a lobby (must have canvas + bet/multiplier)
    const looksLikeLobbyUrl = /\/games\/?(?:\?|$|#)|\/lobby\/?(?:\?|$|#)/i.test(href);
    if (looksLikeLobbyUrl && !hasBetBtn) return false;
    return hasCanvas && (hasMultiplier || hasBetBtn);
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

    const inGame = detectedGame || isCrashGameFrame();
    const multEl = inGame ? queryFirst("multiplier") : null;
    const balVal = findHeaderBalanceValue();
    const historyNodes = inGame ? queryAll("historyItems") : [];

    const multVal = multEl ? parseMultiplier(multEl.textContent) : null;
    const history = [];
    for (const node of historyNodes.slice(0, 12)) {
      const m = parseMultiplier(node.textContent);
      if (m !== null) history.push(m);
    }

    if (multVal === null && balVal === null && history.length === 0 && !inGame) {
      return;
    }

    const phase = inGame ? detectPhase(multEl, multVal) : "IDLE";
    const snapshot = {
      type: "TELEMETRY_UPDATE",
      tabId: "session",
      phase: phase,
      multiplier: multVal !== null ? multVal : 1.0,
      balance: balVal,
      history: history,
      frameUrl: window.location.href,
      isIframe: isIframe,
      detectedGame: inGame,
      timestamp: now
    };

    const hash = `${snapshot.detectedGame}|${snapshot.phase}|${snapshot.multiplier}|${snapshot.balance}|${history.slice(0, 5).join(",")}`;
    if (!force && hash === lastStateHash) return;

    lastStateHash = hash;
    lastEmitTs = now;
    sendNative(snapshot);
  }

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
   * Pre-Arm DOM Self-Test:
   * Strictly runs ONLY inside a verified crash-game frame so the top-level Football.com lobby
   * never produces false DOM_SELF_TEST_RESULT failures while Aviator is loaded inside its iframe!
   */
  function executeDomSelfTest() {
    if (!detectedGame && !isCrashGameFrame()) {
      return;
    }
    const missingKeys = [];
    if (findHeaderBalanceValue() === null) missingKeys.push("balance");
    const hasMult = queryFirst("multiplier") !== null || !!document.querySelector("canvas");
    if (!hasMult) missingKeys.push("multiplier");
    if (findStakeInputHeuristic(1) === null) missingKeys.push("p1.stakeInput");
    if (findBetButtonHeuristic(1) === null) missingKeys.push("p1.betBtn");
    if (queryAll("historyItems").length === 0) missingKeys.push("historyStrip");

    sendNative({
      type: "DOM_SELF_TEST_RESULT",
      tabId: "session",
      passed: missingKeys.length === 0,
      missingKeys: missingKeys,
      timestamp: Date.now()
    });
  }

  // =========================================================================
  // ZERO-LLM DETERMINISTIC FOOTBALL.COM / SPORTSBOOK LOBBY NAVIGATOR
  // =========================================================================

  function sleepMs(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
  }

  function dismissPromoPopups() {
    const selectors = [
      "[class*='modal'] button[class*='close']",
      "[class*='popup'] button[class*='close']",
      "[class*='dialog'] button[class*='close']",
      "button[aria-label='Close' i]",
      "button[aria-label='Dismiss' i]",
      ".close-btn",
      ".modal-close"
    ];
    for (const sel of selectors) {
      try {
        const el = document.querySelector(sel);
        if (el && isElementVisible(el)) {
          dispatchHumanClick(el);
          return true;
        }
      } catch (_) {}
    }
    return false;
  }

  function normalizeGameNeedle(name) {
    return String(name || "")
      .toLowerCase()
      .replace(/[_\-]+/g, " ")
      .replace(/\s+/g, " ")
      .trim();
  }

  function findVisibleGameCard(gameName) {
    const needle = normalizeGameNeedle(gameName);
    if (!needle) return null;
    const compactNeedle = needle.replace(/\s+/g, "");

    const candidates = document.querySelectorAll(
      "a, button, [role='button'], [class*='game'], [class*='card'], [class*='tile'], [class*='item'], img"
    );

    let bestMatch = null;
    let bestScore = -1;

    for (const node of candidates) {
      if (!isElementVisible(node)) continue;
      const rect = node.getBoundingClientRect();
      // Skip tiny icons, top nav bars, or huge full-page wrappers
      if (rect.width < 52 || rect.height < 52) continue;
      if (rect.width > window.innerWidth * 0.92 && rect.height > window.innerHeight * 0.55) continue;
      if (rect.top < 80) continue; // Ignore header nav items

      const alt = normalizeGameNeedle(node.getAttribute && node.getAttribute("alt"));
      const aria = normalizeGameNeedle(node.getAttribute && node.getAttribute("aria-label"));
      const title = normalizeGameNeedle(node.getAttribute && node.getAttribute("title"));
      const href = normalizeGameNeedle(node.getAttribute && node.getAttribute("href"));
      const src = normalizeGameNeedle(node.getAttribute && node.getAttribute("src"));
      const imgChild = node.querySelector ? node.querySelector("img") : null;
      const imgAlt = normalizeGameNeedle(imgChild && imgChild.getAttribute("alt"));
      const imgSrc = normalizeGameNeedle(imgChild && imgChild.getAttribute("src"));
      const ownText = normalizeGameNeedle((node.innerText || node.textContent || "").slice(0, 64));

      const fields = [alt, aria, title, imgAlt, ownText];
      const urlFields = [href, src, imgSrc];

      let score = -1;
      for (const f of fields) {
        if (!f) continue;
        const compactF = f.replace(/\s+/g, "");
        if (f === needle || compactF === compactNeedle) {
          score = Math.max(score, 100);
        } else if (f.length <= 36 && (f.includes(needle) || compactF.includes(compactNeedle))) {
          score = Math.max(score, 85);
        }
      }
      for (const u of urlFields) {
        if (!u) continue;
        const compactU = u.replace(/[^a-z0-9]/g, "");
        if (compactU.includes(compactNeedle)) {
          score = Math.max(score, 75);
        }
      }

      if (score > bestScore) {
        // Prefer the clickable card wrapper around an <img>
        const clickTarget = node.tagName === "IMG"
          ? (node.closest("a, button, [role='button'], [class*='game'], [class*='card'], [class*='item']") || node)
          : node;
        // Favor tile-sized cards over wide container rows
        const tileBonus = (rect.width <= window.innerWidth * 0.6 && rect.height <= 320) ? 10 : 0;
        bestScore = score + tileBonus;
        bestMatch = clickTarget;
      }
    }
    return bestMatch;
  }

  function findVisibleTextAction(exactLabel, minTop = 60) {
    const target = exactLabel.toLowerCase().trim();
    const els = document.querySelectorAll("button, a, li, [role='menuitem'], [role='option'], [role='button'], div, span");
    let best = null;
    let bestArea = Number.MAX_SAFE_INTEGER;
    for (const el of els) {
      if (!isElementVisible(el)) continue;
      const rect = el.getBoundingClientRect();
      if (rect.top < minTop || rect.height > 90 || rect.width < 40) continue;
      const txt = (el.innerText || el.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
      if (txt === target) {
        const area = rect.width * rect.height;
        if (area < bestArea) {
          bestArea = area;
          best = el.closest("button, a, li, [role='menuitem'], [role='option'], [role='button']") || el;
        }
      }
    }
    return best;
  }

  function findCategoryDropdownTrigger() {
    // Football.com top-right category picker sits around y=90..260, right half of screen, showing current category (Home/Popular/Crash/etc.)
    const knownLabels = ["home", "popular", "new", "crash", "quick", "my favourites", "card games", "all games", "instant"];
    const els = document.querySelectorAll("button, [role='button'], [class*='select'], [class*='dropdown'], [class*='category'], div");
    let best = null;
    let bestScore = -1;
    for (const el of els) {
      if (!isElementVisible(el)) continue;
      const rect = el.getBoundingClientRect();
      if (rect.top < 70 || rect.top > 280) continue;
      if (rect.left < window.innerWidth * 0.42) continue; // Right side next to Search games
      if (rect.height < 28 || rect.height > 76 || rect.width < 70 || rect.width > window.innerWidth * 0.58) continue;
      const txt = (el.innerText || el.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
      if (!txt || txt.length > 26) continue;
      if (knownLabels.some((lbl) => txt === lbl || txt.includes(lbl))) {
        const hasSvgOrArrow = !!el.querySelector("svg, i, [class*='arrow'], [class*='chevron']");
        const score = (hasSvgOrArrow ? 50 : 20) + (rect.width < 220 ? 20 : 0);
        if (score > bestScore) {
          bestScore = score;
          best = el;
        }
      }
    }
    return best;
  }

  function isCategoryMenuOpen() {
    const popularEl = findVisibleTextAction("Popular", 130);
    const quickEl = findVisibleTextAction("Quick", 130);
    const crashEl = findVisibleTextAction("Crash", 130);
    return Boolean(crashEl && (popularEl || quickEl));
  }

  function findSearchGamesInput() {
    const inputs = document.querySelectorAll("input[type='search'], input[type='text'], input:not([type])");
    for (const inp of inputs) {
      if (!isElementVisible(inp)) continue;
      const ph = (inp.getAttribute("placeholder") || "").toLowerCase();
      const aria = (inp.getAttribute("aria-label") || "").toLowerCase();
      if (ph.includes("search") || aria.includes("search")) {
        return inp;
      }
    }
    return null;
  }

  async function runZeroLlmLobbyNavigation(priorityGames) {
    const targets = (Array.isArray(priorityGames) && priorityGames.length > 0)
      ? priorityGames
      : ["Aviator", "Super Hero", "Super Jet"];

    const tryPickPriorityCard = () => {
      for (const name of targets) {
        const card = findVisibleGameCard(name);
        if (card) return { name, card };
      }
      return null;
    };

    const clickCardAndReport = (matched) => {
      try {
        matched.card.scrollIntoView({ behavior: "smooth", block: "center" });
      } catch (_) {}
      const rect = matched.card.getBoundingClientRect();
      const xNorm = Math.round(((rect.left + rect.width / 2) / Math.max(1, window.innerWidth)) * 1000);
      const yNorm = Math.round(((rect.top + rect.height / 2) / Math.max(1, window.innerHeight)) * 1000);
      const selector = buildStableSelector(matched.card);
      const label = extractElementLabel(matched.card) || matched.name;

      dispatchHumanClick(matched.card);
      sendNative({
        type: "VISION_FINGERPRINT_CAPTURED",
        tabId: "session",
        cssSelector: selector,
        textMatch: label,
        xNorm: Math.max(0, Math.min(1000, xNorm)),
        yNorm: Math.max(0, Math.min(1000, yNorm)),
        timestamp: Date.now()
      });
      sendNative({
        type: "DOM_LOBBY_NAV_RESULT",
        tabId: "session",
        found: true,
        matchedGame: matched.name,
        cssSelector: selector,
        textMatch: label,
        xNorm: Math.max(0, Math.min(1000, xNorm)),
        yNorm: Math.max(0, Math.min(1000, yNorm)),
        message: `DOM Navigator clicked ${matched.name}`,
        timestamp: Date.now()
      });
    };

    // 1. Dismiss any promo modal first
    if (dismissPromoPopups()) {
      await sleepMs(400);
    }

    // 2. If category dropdown is already open, select Crash and close menu
    if (isCategoryMenuOpen()) {
      const crashItem = findVisibleTextAction("Crash", 130);
      if (crashItem) {
        dispatchHumanClick(crashItem);
        await sleepMs(450);
      }
      if (isCategoryMenuOpen()) {
        const trigger = findCategoryDropdownTrigger();
        if (trigger) dispatchHumanClick(trigger);
        await sleepMs(350);
      }
    }

    // 3. Direct hit if Aviator / Super Hero / Super Jet is already visible in the grid
    const directHit = tryPickPriorityCard();
    if (directHit) {
      clickCardAndReport(directHit);
      return;
    }

    // 4. Open Category Dropdown -> Select "Crash" -> Close Dropdown -> Click Priority Crash Game
    const trigger = findCategoryDropdownTrigger();
    if (trigger) {
      const triggerTxt = (trigger.innerText || "").toLowerCase();
      if (!triggerTxt.includes("crash")) {
        dispatchHumanClick(trigger);
        await sleepMs(450);
        const crashItem = findVisibleTextAction("Crash", 130);
        if (crashItem) {
          dispatchHumanClick(crashItem);
          await sleepMs(550);
        }
        // Close menu if still expanded over the grid
        if (isCategoryMenuOpen()) {
          dispatchHumanClick(trigger);
          await sleepMs(350);
        }
      }
      const afterCrashFilter = tryPickPriorityCard();
      if (afterCrashFilter) {
        clickCardAndReport(afterCrashFilter);
        return;
      }
    }

    // 5. Fallback: Use Football.com "Search games" input box (still 0 LLM tokens!)
    const searchInput = findSearchGamesInput();
    if (searchInput) {
      for (const name of targets) {
        setInputValue(searchInput, name);
        searchInput.dispatchEvent(new KeyboardEvent("keyup", { bubbles: true, key: "Enter" }));
        await sleepMs(700);
        const searchHit = findVisibleGameCard(name);
        if (searchHit) {
          clickCardAndReport({ name, card: searchHit });
          return;
        }
      }
    }

    sendNative({
      type: "DOM_LOBBY_NAV_RESULT",
      tabId: "session",
      found: false,
      matchedGame: "",
      message: "Zero-LLM DOM Navigator could not locate game tile — escalating to Vision",
      timestamp: Date.now()
    });
  }

  // =========================================================================
  // 1-TAP CALIBRATION MODE (USER TAPS REAL ELEMENT TO SAVE $0 SHORTCUT)
  // =========================================================================

  function stopCalibrationCapture() {
    if (calibrationClickHandler) {
      document.removeEventListener("click", calibrationClickHandler, true);
      calibrationClickHandler = null;
    }
    activeCalibrationTarget = null;
  }

  function startCalibrationCapture(targetKey) {
    stopCalibrationCapture();
    activeCalibrationTarget = String(targetKey || "AVIATOR");
    calibrationClickHandler = (event) => {
      try {
        event.preventDefault();
        event.stopImmediatePropagation();
      } catch (_) {}

      const rawTarget = event.target;
      const clickable = (rawTarget && rawTarget.closest)
        ? (rawTarget.closest("a, button, [role='button'], [class*='game'], [class*='card'], [class*='item'], li") || rawTarget)
        : rawTarget;

      if (!clickable || clickable.nodeType !== 1) return;

      const rect = clickable.getBoundingClientRect();
      const xNorm = Math.round(((rect.left + rect.width / 2) / Math.max(1, window.innerWidth)) * 1000);
      const yNorm = Math.round(((rect.top + rect.height / 2) / Math.max(1, window.innerHeight)) * 1000);
      const cssSelector = buildStableSelector(clickable);
      const textMatch = extractElementLabel(clickable);
      const savedTargetKey = activeCalibrationTarget;

      // Visual emerald confirmation flash on the calibrated element
      const prevOutline = clickable.style.outline;
      clickable.style.outline = "3px solid #10B981";
      setTimeout(() => {
        try { clickable.style.outline = prevOutline; } catch (_) {}
      }, 900);

      stopCalibrationCapture();
      sendNative({
        type: "CALIBRATION_CAPTURED",
        tabId: "session",
        targetKey: savedTargetKey,
        cssSelector: cssSelector,
        textMatch: textMatch,
        xNorm: Math.max(0, Math.min(1000, xNorm)),
        yNorm: Math.max(0, Math.min(1000, yNorm)),
        timestamp: Date.now()
      });
    };
    document.addEventListener("click", calibrationClickHandler, true);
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
        if (!detectedGame && !isCrashGameFrame()) return;
        const stakeEl = findStakeInputHeuristic(panel);
        const autoToggleEl = queryFirst(panel === 2 ? "panel2AutoCashoutToggle" : "panel1AutoCashoutToggle");
        const autoEl = queryFirst(panel === 2 ? "panel2AutoCashoutInput" : "panel1AutoCashoutInput");
        const betBtn = findBetButtonHeuristic(panel);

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

        if (stakeEl && cmd.stake !== undefined && cmd.stake !== null) {
          setInputValue(stakeEl, cmd.stake);
        }

        const delayBeforeAuto = gaussianDelayMs(250, 850);
        setTimeout(() => {
          if (autoToggleEl && autoToggleEl.type === "checkbox" && !autoToggleEl.checked && cmd.autoCashout !== undefined && cmd.autoCashout !== null) {
            dispatchHumanClick(autoToggleEl);
          }
          if (autoEl && cmd.autoCashout !== undefined && cmd.autoCashout !== null) {
            setInputValue(autoEl, cmd.autoCashout);
          }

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
        if (!detectedGame && !isCrashGameFrame()) return;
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
        if (!detectedGame && !isCrashGameFrame()) return;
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

      case "DOM_NAVIGATE_LOBBY": {
        if (isIframe) return;
        const list = Array.isArray(cmd.priorityGames) && cmd.priorityGames.length > 0
          ? cmd.priorityGames
          : (cmd.targetGame ? [cmd.targetGame] : ["Aviator", "Super Hero", "Super Jet"]);
        runZeroLlmLobbyNavigation(list);
        break;
      }

      case "START_CALIBRATION": {
        if (isIframe) return;
        startCalibrationCapture(cmd.calibrationTarget || "AVIATOR");
        break;
      }

      case "STOP_CALIBRATION": {
        if (isIframe) return;
        stopCalibrationCapture();
        break;
      }

      case "TAP_LEARNED_FINGERPRINT": {
        if (isIframe) return;
        let targetEl = findElementByFingerprint(cmd.cssSelector, cmd.textMatch);
        // Normalized coordinate fallback if saved via calibration
        if (!targetEl && cmd.xNorm !== undefined && cmd.xNorm !== null && cmd.yNorm !== undefined && cmd.yNorm !== null) {
          const px = Math.max(0, Math.min(window.innerWidth - 1, Math.round((Number(cmd.xNorm) / 1000) * window.innerWidth)));
          const py = Math.max(0, Math.min(window.innerHeight - 1, Math.round((Number(cmd.yNorm) / 1000) * window.innerHeight)));
          const hit = document.elementFromPoint(px, py);
          if (hit) {
            targetEl = hit.closest("a, button, [role='button'], [class*='game'], [class*='card'], [class*='item']") || hit;
          }
        }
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
          const clickable = hitEl.closest("a, button, [role='button'], [onclick], .game-card, .game-item, [class*='game']") || hitEl;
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
        if (direct && isElementVisible(direct)) return direct;
      } catch (_) {}
    }
    if (textMatch && typeof textMatch === "string" && textMatch.trim().length > 0) {
      const cardMatch = findVisibleGameCard(textMatch);
      if (cardMatch) return cardMatch;
      const needle = textMatch.trim().toLowerCase();
      const candidates = document.querySelectorAll("a, button, [role='button'], img[alt], .game-card, .game-item, div, span");
      for (const node of candidates) {
        if (!isElementVisible(node)) continue;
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
      readTelemetryAndEmit(true);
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
