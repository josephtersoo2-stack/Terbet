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
  let lastDomMutationTs = Date.now();
  let lastRealUserTouchTs = Date.now();
  let lastKeepAliveTs = Date.now();
  let nextKeepAliveDelayMs = 19500 + Math.floor(Math.random() * 5000);
  let lastUniversalHistorySet = new Set();

  if (!isIframe && typeof MutationObserver !== "undefined") {
    try {
      const readinessObserver = new MutationObserver(() => {
        lastDomMutationTs = Date.now();
      });
      const attachObserver = () => {
        if (document.documentElement) {
          readinessObserver.observe(document.documentElement, {
            childList: true,
            subtree: true,
            attributes: false
          });
        }
      };
      if (document.documentElement) attachObserver();
      else document.addEventListener("DOMContentLoaded", attachObserver, { once: true });
    } catch (_) {}
  }

  // Baseline multi-provider crash game CSS selectors (dynamically overridden by APPLY_OTA_SELECTORS from Kotlin)
  const DEFAULT_SELECTORS = {
    multiplier: [
      ".crash-multiplier",
      ".stage-board .payout",
      ".stage-board [class*='multiplier']",
      ".payout-value",
      ".multiplier-readout",
      ".coefficient",
      ".coeff-value",
      "[data-testid='multiplier']",
      "[class*='multiplier']"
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
    panel3Stake: [
      "#panel3-stake",
      "input[data-testid='bet-input-3']",
      "app-bet-control:nth-of-type(3) input",
      ".bet-control:nth-of-type(3) input[type='text']",
      ".bet-control:nth-of-type(3) input[type='number']",
      ".bet-block:nth-of-type(3) input"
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
    panel3BetBtn: [
      "#panel3-bet-btn",
      "button[data-testid='bet-btn-3']",
      "app-bet-control:nth-of-type(3) button.bet",
      ".bet-control:nth-of-type(3) button.bet",
      ".bet-control:nth-of-type(3) button[class*='bet']",
      ".bet-block:nth-of-type(3) button.bet"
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
    panel3CashoutBtn: [
      "#panel3-cashout-btn",
      "button[data-testid='cashout-btn-3']",
      "app-bet-control:nth-of-type(3) button.cashout",
      ".bet-control:nth-of-type(3) button.cashout",
      ".bet-control:nth-of-type(3) button[class*='cashout']"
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
    panel3AutoCashoutToggle: [
      "#panel3-autocashout-toggle",
      "app-bet-control:nth-of-type(3) input[type='checkbox']",
      ".bet-control:nth-of-type(3) input[type='checkbox']",
      ".bet-control:nth-of-type(3) [class*='auto-cashout'] [class*='toggle']"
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
    panel3AutoCashoutInput: [
      "#panel3-autocashout",
      "app-bet-control:nth-of-type(3) input[class*='auto']",
      ".bet-control:nth-of-type(3) input[class*='auto']"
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

  function panelKey(panel, suffix) {
    const p = (panel === 2 || panel === 3) ? panel : 1;
    return `panel${p}${suffix}`;
  }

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
    assign("panel3Stake", raw.panel3Stake);
    assign("panel3BetBtn", raw.panel3BetBtn);
    assign("panel3CashoutBtn", raw.panel3CashoutBtn);
    assign("panel3AutoCashoutInput", raw.panel3AutoCashoutInput);
    assign("panel3AutoCashoutToggle", raw.panel3AutoCashoutToggle);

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
    if (raw.p3 && typeof raw.p3 === "object") {
      assign("panel3Stake", raw.p3.stakeInput);
      assign("panel3BetBtn", raw.p3.betBtn);
      assign("panel3CashoutBtn", raw.p3.cashoutBtn);
      assign("panel3AutoCashoutToggle", raw.p3.autoCashoutToggle);
      assign("panel3AutoCashoutInput", raw.p3.autoCashoutInput);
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

  function isInsideBetOrInputControl(el) {
    if (!el || !el.closest) return false;
    try {
      if (el.closest(
        "app-bet-control, app-bet-controls, [class*='bet-control'], [class*='bets-block'], " +
        "[class*='bet-panel'], [class*='stake'], [class*='bet-btn'], [class*='btn-bet'], " +
        "[class*='cashout'], [class*='auto-cash'], [class*='amount-input'], [class*='bet-amount'], " +
        "[class*='quick-bet'], [class*='preset'], input, textarea, select, form"
      )) {
        return true;
      }
      const btn = el.closest("button");
      if (btn) {
        const bTxt = (btn.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
        if (bTxt.startsWith("bet") || bTxt.includes("place bet") || bTxt.includes("cash out") || bTxt.includes("cancel")) {
          return true;
        }
      }
    } catch (_) {}
    return false;
  }

  /**
   * Scrapes the top-bar real wallet balance (e.g. "NGN 2,065.80" or "2,065.80 NGN") across
   * both sportsbook lobbies (Football.com, SportyBet, Bet9ja) and crash-game iframes (Spribe Aviator).
   * Strictly ignores stake inputs, quick-bet chips, and "Bet 10.00 NGN" buttons so stake amounts
   * can NEVER overwrite the real wallet balance!
   */
  function findHeaderBalanceValue() {
    const balEl = queryFirst("balance");
    if (balEl && isElementVisible(balEl) && !isInsideBetOrInputControl(balEl)) {
      const rect = balEl.getBoundingClientRect();
      if (rect.top >= -10 && rect.top <= 165) {
        const parsed = parseNumericText(balEl.textContent);
        if (parsed !== null && parsed >= 0 && parsed < 50000000) return parsed;
      }
    }

    const currencyRegex = /(?:(?:NGN|₦)\s*([\d,]+(?:\.\d{1,2})?)|([\d,]+(?:\.\d{1,2})?)\s*(?:NGN|₦))/i;

    // Pass 1: Dedicated balance/wallet containers strictly in the top header strip (outside bet controls)
    try {
      const priorityNodes = document.querySelectorAll(
        "app-header [class*='balance'], app-header [class*='amount'], header [class*='balance'], " +
        "header [class*='wallet'], [class*='balance'], [class*='wallet'], [id*='balance'], [data-testid*='balance']"
      );
      for (const node of priorityNodes) {
        if (!isElementVisible(node) || isInsideBetOrInputControl(node)) continue;
        const rect = node.getBoundingClientRect();
        if (rect.top < -10 || rect.top > 150 || rect.height > 68) continue;
        const txt = (node.textContent || "").replace(/\s+/g, " ").trim();
        if (!txt || txt.length > 36) continue;
        if (/bonus|free|jackpot|win|prize|min|max|bet\s+\d|stake|cash\s*out/i.test(txt)) continue;
        const m = txt.match(currencyRegex);
        if (m) {
          const val = parseNumericText(m[1] || m[2]);
          if (val !== null && val >= 0 && val < 50000000) return val;
        }
        // Some headers render just the numeric amount inside `.balance-amount` or `app-header .amount`
        if (/^[\d,]+(?:\.\d{1,2})?$/.test(txt)) {
          const parentTxt = (node.parentElement && node.parentElement.textContent) || "";
          const cls = String(node.className || "").toLowerCase();
          const inBalanceParent = Boolean(
            cls.includes("balance") ||
            cls.includes("wallet") ||
            node.closest("[class*='balance'], [class*='wallet'], app-header, header")
          );
          if (inBalanceParent && /NGN|₦|USD|GHS|KES|balance|wallet/i.test(parentTxt) && !/bet\s+/i.test(parentTxt)) {
            const val = parseNumericText(txt);
            if (val !== null && val >= 0 && val < 50000000) return val;
          }
        }
      }
    } catch (_) {}

    // Pass 2: Broader top-header scan (strictly top 135px, excluding bet/stake controls)
    try {
      const nodes = document.querySelectorAll(
        "app-header *, header *, nav *, [class*='header'] *, [class*='top-bar'] *, [class*='topbar'] *, [class*='nav'] *"
      );
      let checked = 0;
      for (const node of nodes) {
        if (checked++ > 550) break;
        if (node.children && node.children.length > 4) continue;
        if (!isElementVisible(node) || isInsideBetOrInputControl(node)) continue;
        const rect = node.getBoundingClientRect();
        if (rect.top < -10 || rect.top > 135 || rect.height > 58) continue;
        const txt = (node.textContent || "").replace(/\s+/g, " ").trim();
        if (!txt || txt.length > 34) continue;
        if (/bonus|free|jackpot|bet\s+\d|stake|cash\s*out|\bwon\b/i.test(txt)) continue;
        const m = txt.match(currencyRegex);
        if (m) {
          const val = parseNumericText(m[1] || m[2]);
          if (val !== null && val >= 0 && val < 50000000) return val;
        }
      }
      // Universal fallback: top-strip "Balance: 0.91 NGN" or "₦0.91" even without header/nav tags
      const maxTopY = Math.min(140, Math.max(90, Math.round(window.innerHeight * 0.14)));
      const allShortNodes = document.querySelectorAll("div, span, p");
      let universalChecked = 0;
      for (const node of allShortNodes) {
        if (universalChecked++ > 650) break;
        if (node.children && node.children.length > 2) continue;
        if (!isElementVisible(node) || isInsideBetOrInputControl(node)) continue;
        const rect = node.getBoundingClientRect();
        if (rect.top < -8 || rect.top > maxTopY || rect.height > 44) continue;
        const txt = (node.textContent || "").replace(/\s+/g, " ").trim();
        if (!txt || txt.length > 38) continue;
        if (/bonus|free|jackpot|bet\s+\d|stake|cash\s*out|\bwon\b/i.test(txt)) continue;
        const labeled = txt.match(/(?:balance|bal)[:\s]+(?:₦|ngn|usd|\$|€|£)?\s*([\d,]+(?:\.\d{1,2})?)/i);
        if (labeled) {
          const val = parseNumericText(labeled[1]);
          if (val !== null && val >= 0 && val < 50000000) return val;
        }
        const rawCur = txt.match(/^([\d,]+\.\d{2})\s*(?:ngn|usd)$/i);
        if (rawCur) {
          const val = parseNumericText(rawCur[1]);
          if (val !== null && val >= 0 && val < 50000000) return val;
        }
      }
    } catch (_) {}
    return null;
  }

  function safeDecodeUrlLower(rawUrl) {
    const raw = String(rawUrl || "");
    try {
      return decodeURIComponent(raw.replace(/\+/g, " ")).toLowerCase();
    } catch (_) {
      return raw.toLowerCase();
    }
  }

  function hasBestAviatorChromeFingerprint() {
    try {
      const panels = getVisibleBetPanels();
      const bodyText = ((document.body && document.body.innerText) || "").toLowerCase();
      const hasSpribeSignal =
        Boolean(document.querySelector("app-bet-control")) ||
        /\bspribe\b|official game/.test(bodyText) ||
        Array.from(document.querySelectorAll("img[src], img[alt]")).some((img) => {
          const meta = `${img.getAttribute("alt") || ""} ${img.getAttribute("src") || ""}`.toLowerCase();
          return meta.includes("spribe");
        });
      if (hasSpribeSignal) return false;

      // iLotBet Best Aviator renders 3 stacked bet panels (Spribe Aviator renders 2)
      // and shows "Balance:" + "My Bets" + "All Bets" + "BET <n> NGN".
      if (panels.length >= 3) {
        return true;
      }
      const hasBalanceLabel = /balance\s*:\s*[\d,.]+\s*(ngn|₦|usd|\$)/i.test(bodyText);
      const hasMyBetsTab = /\bmy\s+bets\b/.test(bodyText);
      const hasAllBetsTab = /\ball\s+bets\b/.test(bodyText);
      const hasIlotTicker = /\bilot\w*\s+won\s+[\d,.]+/i.test(bodyText);
      if ((hasBalanceLabel && hasMyBetsTab && hasAllBetsTab) || (hasIlotTicker && hasAllBetsTab)) {
        return true;
      }
    } catch (_) {}
    return false;
  }

  function isSpribeAviatorFingerprint(hrefLower) {
    try {
      if (hrefLower.includes("spribe")) return true;
      if (document.querySelector("app-bet-control")) return true;
      const bodyText = ((document.body && document.body.innerText) || "").toLowerCase();
      if (/\bspribe\b/.test(bodyText) || /official\s+game/.test(bodyText)) return true;
      if (/\ball\s+bets\b/.test(bodyText) && /\bprevious\b/.test(bodyText) && /\btop\b/.test(bodyText)) {
        const panels = getVisibleBetPanels();
        if (panels.length > 0 && panels.length <= 2) return true;
      }
    } catch (_) {}
    return false;
  }

  function isBcGameCrashPage() {
    try {
      const href = safeDecodeUrlLower(window.location.href || "");
      if (href.includes("bc.game") && href.includes("/crash")) return true;
      const bodyText = ((document.body && document.body.innerText) || "").toLowerCase();
      if (
        bodyText.includes("auto cash out") &&
        bodyText.includes("amount") &&
        bodyText.includes("chance") &&
        (bodyText.includes("bet (next round)") || (bodyText.includes("manual") && bodyText.includes("auto")))
      ) {
        return true;
      }
    } catch (_) {}
    return false;
  }

  /**
   * Detects the human-readable crash game title from the live frame URL or header title bar.
   * Checks specific compound titles (e.g. "Best Aviator") BEFORE generic tokens like "aviator" / "spribe",
   * inspects nested logo <img> alt/src attributes, and uses structural fingerprints so iLotBet
   * Best Aviator (3-panel) never collapses to "Aviator".
   */
  function detectActiveGameTitle(isVerifiedGameFrame) {
    if (isBcGameCrashPage()) {
      return "Crash";
    }
    const href = safeDecodeUrlLower(window.location.href || "");
    const compactHref = href.replace(/[^a-z0-9]+/g, "");
    const specificUrlHints = [
      ["best-aviator", "Best Aviator"],
      ["best_aviator", "Best Aviator"],
      ["bestaviator", "Best Aviator"],
      ["best aviator", "Best Aviator"],
      ["best/aviator", "Best Aviator"],
      ["skyrocket-crash", "Skyrocket Crash"],
      ["skyrocket_crash", "Skyrocket Crash"],
      ["skyrocketcrash", "Skyrocket Crash"],
      ["penalty-from-the-streets", "Penalty from the Streets"],
      ["pilot-chicken", "Pilot Chicken"],
      ["pilot_chicken", "Pilot Chicken"],
      ["pilotchicken", "Pilot Chicken"],
      ["chicken-runner", "Chicken Runner"],
      ["chickenrunner", "Chicken Runner"],
      ["cash-bandits", "Cash Bandits"],
      ["cashbandits", "Cash Bandits"],
      ["cash-rabbit", "Cash Rabbit"],
      ["cashrabbit", "Cash Rabbit"],
      ["cash-galaxy", "Cash Galaxy"],
      ["cashgalaxy", "Cash Galaxy"],
      ["cash-goal", "Cash Goal"],
      ["cashgoal", "Cash Goal"],
      ["afro-hero", "Afro Hero"],
      ["afrohero", "Afro Hero"],
      ["iron-front", "Iron Front CRX"],
      ["ironfront", "Iron Front CRX"],
      ["beat-bank", "Beat Bank"],
      ["beatbank", "Beat Bank"],
      ["quackinator", "Quackinator"],
      ["unhooked", "Unhooked!"],
      ["ascot-gold", "Ascot Gold"],
      ["ascotgold", "Ascot Gold"],
      ["gold-craft", "Gold Craft"],
      ["goldcraft", "Gold Craft"],
      ["best-stocks", "Best Stocks"],
      ["beststocks", "Best Stocks"],
      ["navigator", "Navigator"],
      ["aviatrix", "Aviatrix"],
      ["superhero", "Super Hero"],
      ["super-hero", "Super Hero"],
      ["super_hero", "Super Hero"],
      ["superjet", "Super Jet"],
      ["super-jet", "Super Jet"],
      ["super_jet", "Super Jet"],
      ["jetx", "JetX"],
      ["jet-x", "JetX"],
      ["spacexy", "Space XY"],
      ["space-xy", "Space XY"],
      ["spaceman", "Spaceman"],
      ["crashx", "Crash X"],
      ["crash-x", "Crash X"],
      ["skyward", "Skyward Deluxe"],
      ["highflyer", "High Flyer"],
      ["high-flyer", "High Flyer"],
      ["bigbasscrash", "Big Bass Crash"],
      ["big-bass-crash", "Big Bass Crash"],
      ["aero", "Aero"]
    ];
    for (const [needle, label] of specificUrlHints) {
      const needleCompact = needle.replace(/[^a-z0-9]+/g, "");
      if (href.includes(needle) || (needleCompact.length >= 6 && compactHref.includes(needleCompact))) {
        return label;
      }
    }

    // Check visible DOM header/logo text + nested img/svg attributes BEFORE generic URL substrings
    let domFallbackTitle = null;
    try {
      const genericTitles = /^(football\.com|sportybet|bet9ja|ilotbet|bc\.game|games|lobby|home|casino|crash|all games|login|deposit|menu)$/i;
      const domCompoundMatches = [
        ["best aviator", "Best Aviator"],
        ["skyrocket crash", "Skyrocket Crash"],
        ["penalty from the streets", "Penalty from the Streets"],
        ["pilot chicken", "Pilot Chicken"],
        ["chicken runner", "Chicken Runner"],
        ["cash bandits", "Cash Bandits"],
        ["cash rabbit", "Cash Rabbit"],
        ["cash galaxy", "Cash Galaxy"],
        ["cash goal", "Cash Goal"],
        ["afro hero", "Afro Hero"],
        ["iron front", "Iron Front CRX"],
        ["beat bank", "Beat Bank"],
        ["best stocks", "Best Stocks"],
        ["ascot gold", "Ascot Gold"],
        ["gold craft", "Gold Craft"],
        ["space xy", "Space XY"],
        ["crash x", "Crash X"],
        ["big bass crash", "Big Bass Crash"],
        ["high flyer", "High Flyer"],
        ["super hero", "Super Hero"],
        ["super jet", "Super Jet"],
        ["skyward deluxe", "Skyward Deluxe"]
      ];
      const matchCompound = (rawStr) => {
        const lower = String(rawStr || "").toLowerCase();
        const compact = lower.replace(/[^a-z0-9]+/g, "");
        if (!compact) return null;
        for (const [needle, label] of domCompoundMatches) {
          const needleCompact = needle.replace(/[^a-z0-9]+/g, "");
          if (lower.includes(needle) || compact.includes(needleCompact)) return label;
        }
        return null;
      };

      const titleNodes = document.querySelectorAll(
        "app-header [class*='logo'], [class*='game-title'], [class*='game-name'], [class*='header-title'], " +
        "header h1, header h2, [class*='nav-title'], [class*='top-bar'] span, [class*='topbar'] span, " +
        "[class*='logo'], header img, [class*='header'] img, [class*='top'] img"
      );
      for (const el of titleNodes) {
        if (!isElementVisible(el)) continue;
        const rect = el.getBoundingClientRect();
        if (rect.top < -5 || rect.top > 140 || rect.height > 80) continue;

        const attrParts = [
          el.textContent || "",
          el.getAttribute("alt") || "",
          el.getAttribute("title") || "",
          el.getAttribute("aria-label") || "",
          el.tagName === "IMG" ? (el.getAttribute("src") || "") : ""
        ];
        if (el.tagName !== "IMG") {
          const nestedImg = el.querySelector("img");
          if (nestedImg) {
            attrParts.push(nestedImg.getAttribute("alt") || "");
            attrParts.push(nestedImg.getAttribute("title") || "");
            attrParts.push(nestedImg.getAttribute("src") || "");
          }
          const nestedSvgTitle = el.querySelector("svg title");
          if (nestedSvgTitle) attrParts.push(nestedSvgTitle.textContent || "");
        }
        for (const part of attrParts) {
          const compound = matchCompound(part);
          if (compound) return compound;
        }

        const rawText = (el.textContent || el.getAttribute("alt") || el.querySelector("img")?.getAttribute("alt") || "")
          .replace(/\s+/g, " ")
          .trim();
        if (
          !domFallbackTitle &&
          rawText.length >= 3 &&
          rawText.length <= 32 &&
          !/\d{2,}|NGN|₦|USD|x$/i.test(rawText) &&
          !genericTitles.test(rawText)
        ) {
          domFallbackTitle = rawText;
        }
      }

      const ogTitleEl = document.querySelector("meta[property='og:title'], meta[name='title']");
      const metaTitle = (ogTitleEl && ogTitleEl.getAttribute("content")) || "";
      const metaCompound = matchCompound(metaTitle);
      if (metaCompound) return metaCompound;

      const docTitle = (document.title || "").split(/[|\-–—]/)[0].trim();
      const docCompound = matchCompound(docTitle);
      if (docCompound) return docCompound;
      if (
        !domFallbackTitle &&
        docTitle.length >= 3 &&
        docTitle.length <= 32 &&
        !genericTitles.test(docTitle) &&
        !/football\.com|sportybet|bet9ja|ilotbet|bc\.game/i.test(docTitle)
      ) {
        domFallbackTitle = docTitle;
      }
    } catch (_) {}

    const inGameFrame = typeof isVerifiedGameFrame === "boolean"
      ? isVerifiedGameFrame
      : (detectedGame || isCrashGameFrame());

    // Disambiguate Best Aviator vs Spribe Aviator strictly by live game structure
    // before falling back to generic "Aviator".
    if (inGameFrame) {
      const domLower = String(domFallbackTitle || "").toLowerCase();
      const looksLikeOtherNamedGame = Boolean(domFallbackTitle) && !domLower.includes("aviator");
      if (!looksLikeOtherNamedGame && hasBestAviatorChromeFingerprint()) {
        return "Best Aviator";
      }
      if (!looksLikeOtherNamedGame && isSpribeAviatorFingerprint(href)) {
        // ProviderPlaybookRegistry maps "Spribe Aviator" -> displayName "Aviator"
        // while letting StrategyEngineManager safely distinguish it from Best Aviator.
        return "Spribe Aviator";
      }
    }

    if (domFallbackTitle) return domFallbackTitle;

    // Only emit generic "Aviator" from a verified game frame (never from outer wrapper frames).
    if (inGameFrame && (href.includes("aviator") || href.includes("spribe"))) {
      return isSpribeAviatorFingerprint(href) ? "Spribe Aviator" : "Aviator";
    }
    return null;
  }

  /**
   * True only when the crash game has finished its splash/loading screen and actually rendered
   * visible interactive betting controls (stake input + bet action button).
   */
  function isBetPanelVisiblyReady() {
    if (!detectedGame && !isCrashGameFrame()) return false;
    try {
      const stakeInput = findStakeInputHeuristic(1);
      if (!stakeInput || !isElementVisible(stakeInput)) return false;
      const betBtn = findBetButtonHeuristic(1);
      if (betBtn && isElementVisible(betBtn)) return true;
      // Also accept active Cancel / Cash Out buttons during a live round as proof the bet panel rendered
      const controlRoot = document.querySelector("app-bet-control") || document;
      const btns = Array.from(controlRoot.querySelectorAll("button")).filter((b) => isElementVisible(b));
      return btns.some((b) => {
        const t = (b.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
        return t === "bet" || t.startsWith("bet ") || t.includes("cash out") || t.includes("cancel");
      });
    } catch (_) {
      return false;
    }
  }

  /**
   * Heuristic fallback for Bet button inside crash-game frames (e.g. Spribe Aviator green "Bet 10.00 NGN" button).
   */
  function findBetButtonHeuristic(panel) {
    const direct = queryFirst(panelKey(panel, "BetBtn"));
    if (direct) return direct;
    try {
      const btns = Array.from(document.querySelectorAll("button")).filter((b) => {
        if (!isElementVisible(b)) return false;
        const txt = (b.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
        return txt === "bet" || txt.startsWith("bet ") || txt.includes("place bet");
      });
      if (btns.length > 0) {
        const idx = Math.min(Math.max(0, (panel || 1) - 1), btns.length - 1);
        return btns[idx];
      }
    } catch (_) {}
    return null;
  }

  function findStakeInputHeuristic(panel) {
    const direct = queryFirst(panelKey(panel, "Stake"));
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
        const idx = Math.min(Math.max(0, (panel || 1) - 1), inputs.length - 1);
        return inputs[idx];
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
      "spribe", "aviator", "bestaviator", "best-aviator", "best_aviator",
      "superhero", "super-hero", "super_hero", "skyrocket", "cashbandits",
      "cashgoal", "pilotchicken", "chickenrunner", "ironfront", "quackinator",
      "superjet", "super-jet", "spacexy", "space-xy", "spaceman", "crashx",
      "crash-x", "bgaming", "jetx", "smartsoft", "crash-game", "crashgame",
      "turbo-games", "spribegaming", "launch.spribe", "evoplay", "unhooked",
      "beatbank", "ascotgold", "goldcraft", "beststocks", "cashrabbit",
      "cashgalaxy", "afrohero", "navigator"
    ];

    const hasDedicatedGameUrl = dedicatedGameSignals.some((s) => href.includes(s));
    const hasCanvas = !!document.querySelector("canvas");
    const hasMultiplier = !!findLiveStageMultiplierEl();
    const hasBetBtn = !!findBetButtonHeuristic(1);
    const hasHistory = queryAll("historyItems").length >= 2 || scanUniversalHistoryStrip().length >= 3;

    if (isIframe) {
      if (hasDedicatedGameUrl) return true;
      // Generic crash game iframe (even if proxied under a sportsbook path like /game/launch/...)
      if (hasCanvas && (hasMultiplier || hasBetBtn || hasHistory)) return true;
      if (hasBetBtn && (hasMultiplier || hasHistory)) return true;
      return false;
    }

    // Top-level document: only counts as a crash game if NOT a lobby (must have canvas + bet/multiplier/history)
    const looksLikeLobbyUrl = /\/games\/?(?:\?|$|#)|\/lobby\/?(?:\?|$|#)|\/casino\/?(?:\?|$|#)/i.test(href);
    if (looksLikeLobbyUrl && !hasBetBtn && !hasHistory) return false;
    return hasCanvas && (hasMultiplier || hasBetBtn || hasHistory);
  }

  function sendNative(payload) {
    if (!nativePort) return;
    try {
      nativePort.postMessage(payload);
    } catch (err) {
      console.warn("[TerBet CS] Failed posting native message", err);
    }
  }

  // History-strip head tracker for canvas-rendered crash games (e.g., Spribe Aviator)
  // Detects every finished round the exact millisecond its crash pill prepends to the history bar,
  // emits CRASHED with the exact multiplier, then transitions cleanly into the WAITING betting window.
  let historyTrackerInitialized = false;
  let lastHistoryHeadNode = null;
  let lastHistoryHeadSig = "";
  let syntheticPhase = null; // "CRASHED" | "WAITING" | null
  let syntheticCrashValue = null;
  let lastCrashDetectedTs = 0;
  let waitingTransitionTimer = null;

  function isInsideHistoryOrBetsList(el) {
    if (!el || !el.closest) return false;
    if (lastUniversalHistorySet.has(el)) return true;
    try {
      return Boolean(
        el.closest(
          ".payouts-block, .payouts-wrapper, .result-history, .history-list, " +
          "[class*='payouts-block'], [class*='payouts-wrapper'], [class*='history'], " +
          "[class*='previous'], app-bets-widget, app-all-bets, app-my-bets, app-top-bets, table"
        )
      );
    } catch (_) {
      return false;
    }
  }

  /**
   * Universal structural scanner for horizontal recent-multiplier history strips
   * (works on iLotBet Best Aviator and any crash game without Spribe CSS class names).
   */
  function scanUniversalHistoryStrip() {
    try {
      const vh = window.innerHeight || 720;
      const vw = window.innerWidth || 360;
      const maxTop = Math.min(280, Math.round(vh * 0.34));
      const multRegex = /^\d{1,4}(?:\.\d{1,2})?x$/i;
      const candidates = [];
      const nodes = document.querySelectorAll("span, div, button, a, li");
      let checked = 0;

      for (const el of nodes) {
        if (checked++ > 1100) break;
        if (el.children && el.children.length > 1) continue;
        if (!isElementVisible(el) || isInsideBetOrInputControl(el)) continue;
        const rect = el.getBoundingClientRect();
        if (rect.top < -4 || rect.top > maxTop) continue;
        if (rect.width < 22 || rect.width > 115 || rect.height < 12 || rect.height > 44) continue;
        if (rect.right < 0 || rect.left > vw + 160) continue;
        const txt = (el.textContent || "").replace(/\s+/g, "").trim();
        if (!multRegex.test(txt)) continue;
        const val = parseMultiplier(txt);
        if (val === null || val < 1.0 || val > 50000) continue;
        candidates.push({ el, rect, cy: rect.top + rect.height / 2, val });
      }

      if (candidates.length < 3) return [];

      // Cluster elements sharing nearly the same horizontal baseline (within 14px Y)
      let bestRow = [];
      for (const seed of candidates) {
        const row = candidates.filter((c) => Math.abs(c.cy - seed.cy) <= 14);
        if (row.length >= 3 && row.length > bestRow.length) {
          bestRow = row;
        }
      }
      if (bestRow.length < 3) return [];

      // Sort left-to-right (newest pill on left) and deduplicate nested identical boxes
      bestRow.sort((a, b) => a.rect.left - b.rect.left);
      const deduped = [];
      for (const item of bestRow) {
        const prev = deduped[deduped.length - 1];
        if (prev && Math.abs(prev.rect.left - item.rect.left) < 10 && Math.abs(prev.rect.top - item.rect.top) < 8) {
          continue;
        }
        deduped.push(item);
      }
      if (deduped.length < 3) return [];
      lastUniversalHistorySet = new Set(deduped.map((d) => d.el));
      return deduped.map((d) => d.el);
    } catch (_) {
      return [];
    }
  }

  /**
   * Universal structural scanner for the big live flying multiplier readout centered over the game stage.
   */
  function scanUniversalLiveStageMultiplier() {
    try {
      const vh = window.innerHeight || 720;
      const vw = window.innerWidth || 360;
      const minTop = Math.round(vh * 0.10);
      const maxTop = Math.round(vh * 0.68);
      const multRegex = /^\d{1,4}(?:\.\d{1,2})?x$/i;
      const nodes = document.querySelectorAll("div, span, p, h1, h2, h3, strong, b");
      let bestEl = null;
      let bestScore = 0;
      let checked = 0;

      for (const el of nodes) {
        if (checked++ > 1100) break;
        if (el.children && el.children.length > 1) continue;
        if (!isElementVisible(el)) continue;
        if (isInsideHistoryOrBetsList(el) || isInsideBetOrInputControl(el)) continue;
        const rect = el.getBoundingClientRect();
        if (rect.top < minTop || rect.bottom > maxTop + 60) continue;
        if (rect.width < 36 || rect.height < 18 || rect.left > vw * 0.9 || rect.right < vw * 0.1) continue;
        const txt = (el.textContent || "").replace(/\s+/g, "").trim();
        if (!multRegex.test(txt)) continue;
        const val = parseMultiplier(txt);
        if (val === null || val < 1.0 || val > 50000) continue;
        const cs = window.getComputedStyle ? window.getComputedStyle(el) : null;
        const fontSize = cs ? parseFloat(cs.fontSize || "14") : rect.height;
        if (fontSize < 18 && rect.height < 26) continue;
        const centerDist = Math.abs((rect.left + rect.width / 2) - (vw / 2));
        const score = fontSize * 3 + rect.height - centerDist * 0.12;
        if (score > bestScore) {
          bestScore = score;
          bestEl = el;
        }
      }
      return bestEl;
    } catch (_) {
      return null;
    }
  }

  /**
   * Detects centered "Connection..." / "Reconnecting..." disconnect overlays (e.g. iLotBet idle timeout).
   */
  function detectConnectionOverlay() {
    try {
      const vh = window.innerHeight || 720;
      const nodes = document.querySelectorAll("div, span, p");
      let checked = 0;
      for (const el of nodes) {
        if (checked++ > 500) break;
        if (!isElementVisible(el)) continue;
        if (el.children && el.children.length > 2) continue;
        const txt = (el.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
        if (!txt || txt.length > 36) continue;
        if (
          txt === "connection..." ||
          txt === "connecting..." ||
          txt === "reconnecting..." ||
          txt === "reconnecting" ||
          txt === "connection lost" ||
          txt.includes("connection lost") ||
          txt.includes("lost connection")
        ) {
          const rect = el.getBoundingClientRect();
          if (rect.top >= vh * 0.12 && rect.bottom <= vh * 0.85) {
            return true;
          }
        }
      }
    } catch (_) {}
    return false;
  }

  /**
   * Detects anti-idle / abnormal game popups (e.g., iLotBet "The game appears abnormal, please click OK to exit the game!").
   * Returns a concise alert string when visible, or null otherwise.
   */
  function detectAbnormalGameOverlay() {
    try {
      const nodes = document.querySelectorAll("div, p, span, h2, h3");
      let checked = 0;
      for (const el of nodes) {
        if (checked++ > 450) break;
        if (!isElementVisible(el)) continue;
        if (el.children && el.children.length > 3) continue;
        const raw = (el.textContent || "").replace(/\s+/g, " ").trim();
        if (!raw || raw.length > 140) continue;
        const lower = raw.toLowerCase();
        if (
          lower.includes("game appears abnormal") ||
          lower.includes("please click ok to exit") ||
          lower.includes("abnormal, please") ||
          lower.includes("session has expired")
        ) {
          return raw;
        }
      }
    } catch (_) {}
    return null;
  }

  /**
   * Finds ONLY the live stage/flying multiplier element — strictly excluding history strip pills
   * and bet tables so a static historical pill (e.g. 8.24x) can NEVER pin the phase to RUNNING!
   */
  function findLiveStageMultiplierEl() {
    const list = getSelectors("multiplier");
    for (const sel of list) {
      try {
        const nodes = document.querySelectorAll(sel);
        for (const el of nodes) {
          if (!isElementVisible(el)) continue;
          if (isInsideHistoryOrBetsList(el) || isInsideBetOrInputControl(el)) continue;
          const m = parseMultiplier(el.textContent);
          if (m !== null) return el;
        }
      } catch (_) {}
    }
    return scanUniversalLiveStageMultiplier();
  }

  function detectPhase(multEl, multVal) {
    const now = Date.now();
    if (syntheticPhase === "CRASHED" && now - lastCrashDetectedTs < 950) {
      return "CRASHED";
    }
    if (syntheticPhase === "WAITING" && now - lastCrashDetectedTs < 5400) {
      // Only leave WAITING early if a genuine live stage multiplier starts ticking up
      if (multEl && multVal !== null && multVal > 1.03) {
        syntheticPhase = null;
        return "RUNNING";
      }
      return "WAITING";
    }
    if (syntheticPhase !== null && now - lastCrashDetectedTs >= 5400) {
      syntheticPhase = null;
    }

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
    if (multEl && multVal !== null && multVal > 1.0) {
      return "RUNNING";
    }
    return "WAITING";
  }

  function readTelemetryAndEmit(force) {
    const now = Date.now();
    if (!force && now - lastEmitTs < 80) return;

    const inGame = detectedGame || isCrashGameFrame();
    let historyNodes = inGame ? queryAll("historyItems") : [];
    if (inGame && historyNodes.length < 3) {
      const universalHistory = scanUniversalHistoryStrip();
      if (universalHistory.length >= historyNodes.length) {
        historyNodes = universalHistory;
      }
    }
    const multEl = inGame ? findLiveStageMultiplierEl() : null;
    const balVal = findHeaderBalanceValue();

    const multVal = multEl ? parseMultiplier(multEl.textContent) : null;
    const history = [];
    for (const node of historyNodes.slice(0, 12)) {
      const m = parseMultiplier(node.textContent);
      if (m !== null) history.push(m);
    }

    // Detect newly completed round from history strip head prepending (universal for ALL canvas crash games)
    if (inGame && history.length > 0) {
      const headNode = historyNodes[0] || null;
      const headSig = history.slice(0, 6).join(",");
      if (!historyTrackerInitialized) {
        historyTrackerInitialized = true;
        lastHistoryHeadNode = headNode;
        lastHistoryHeadSig = headSig;
      } else if (headSig !== lastHistoryHeadSig || (headNode && headNode !== lastHistoryHeadNode)) {
        const prevParts = lastHistoryHeadSig ? lastHistoryHeadSig.split(",") : [];
        const shiftedForward =
          prevParts.length === 0 ||
          String(history[0]) !== prevParts[0] ||
          (history.length >= 2 && String(history[1]) === prevParts[0]);
        lastHistoryHeadNode = headNode;
        lastHistoryHeadSig = headSig;
        if (shiftedForward) {
          syntheticCrashValue = history[0];
          lastCrashDetectedTs = now;
          syntheticPhase = "CRASHED";
          clearTimeout(waitingTransitionTimer);
          waitingTransitionTimer = setTimeout(() => {
            if (Date.now() - lastCrashDetectedTs >= 600) {
              syntheticPhase = "WAITING";
              readTelemetryAndEmit(true);
            }
          }, 720);
        }
      }
    }

    if (multVal === null && balVal === null && history.length === 0 && !inGame) {
      return;
    }

    const isReconnecting = inGame ? detectConnectionOverlay() : false;
    const gameAlertMessage = inGame ? detectAbnormalGameOverlay() : null;
    const isAbnormalGame = Boolean(gameAlertMessage);
    const phase = inGame ? detectPhase(multEl, multVal) : "IDLE";
    const reportedMult =
      phase === "CRASHED" && syntheticCrashValue !== null
        ? syntheticCrashValue
        : multVal !== null
          ? multVal
          : history.length > 0 && phase === "WAITING"
            ? history[0]
            : 1.0;
    const panelReady = inGame ? isBetPanelVisiblyReady() : false;
    const gameTitle = detectActiveGameTitle(inGame);
    const snapshot = {
      type: "TELEMETRY_UPDATE",
      tabId: "session",
      phase: phase,
      multiplier: reportedMult,
      balance: balVal,
      history: history,
      frameUrl: window.location.href,
      isIframe: isIframe,
      detectedGame: inGame,
      betPanelReady: panelReady,
      detectedGameTitle: gameTitle,
      isReconnecting: isReconnecting,
      isAbnormalGame: isAbnormalGame,
      gameAlertMessage: gameAlertMessage,
      timestamp: now
    };

    const hash = `${snapshot.detectedGame}|${snapshot.betPanelReady}|${snapshot.isReconnecting}|${snapshot.isAbnormalGame}|${snapshot.detectedGameTitle || ""}|${snapshot.phase}|${snapshot.multiplier}|${snapshot.balance}|${history.slice(0, 5).join(",")}`;
    if (!force && hash === lastStateHash) return;

    lastStateHash = hash;
    lastEmitTs = now;
    updateStaleWatchdogState(inGame, isReconnecting, phase, reportedMult, history, now);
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
   * True when the current top-level page is merely a sportsbook wrapper hosting a nested
   * crash-game <iframe> (e.g., Football.com wrapping Spribe Aviator). Such wrapper frames
   * must NEVER answer DOM Self-Test so they cannot race against the real game iframe!
   */
  function isOuterGameWrapperFrame() {
    if (isIframe) return false;
    try {
      const iframes = Array.from(document.querySelectorAll("iframe"));
      const hasLargeGameIframe = iframes.some((f) => {
        if (!isElementVisible(f)) return false;
        const r = f.getBoundingClientRect();
        return r.width >= 240 && r.height >= 240;
      });
      if (!hasLargeGameIframe) return false;
      const root = resolveBetPanelContainer(1);
      const hasLocalBetPanel = Boolean(findStakeInputInPanel(root, 1) && findBetButtonInPanel(root, 1));
      return !hasLocalBetPanel;
    } catch (_) {
      return false;
    }
  }

  /**
   * Pre-Arm DOM Self-Test:
   * Strictly runs ONLY inside a verified crash-game frame that hosts actual betting controls
   * (never from a top-level sportsbook wrapper around a cross-origin iframe).
   * Uses the exact same hybrid universal/profile-aware detectors used by live betting.
   */
  function executeDomSelfTest() {
    if (isOuterGameWrapperFrame()) {
      return;
    }
    if (!detectedGame && !isCrashGameFrame()) {
      return;
    }
    const root = resolveBetPanelContainer(1);
    const missingKeys = [];
    const hasMult = queryFirst("multiplier") !== null || !!document.querySelector("canvas");
    if (!hasMult) missingKeys.push("multiplier");
    const hasStake = findStakeInputInPanel(root, 1) !== null;
    if (!hasStake) missingKeys.push("p1.stakeInput");
    const hasBetBtn = findBetButtonInPanel(root, 1) !== null || isBetPanelVisiblyReady();
    if (!hasBetBtn) missingKeys.push("p1.betBtn");

    sendNative({
      type: "DOM_SELF_TEST_RESULT",
      tabId: "session",
      passed: missingKeys.length === 0,
      missingKeys: missingKeys,
      frameUrl: window.location.href,
      isIframe: isIframe,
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
  // PAGE READINESS INSPECTION, HUMANIZED TYPING & RETICLE FEEDBACK
  // =========================================================================

  function hasBlockingLoadingOverlay() {
    try {
      const selectors = [
        "[aria-busy='true']",
        "[class*='page-loading']",
        "[class*='full-loading']",
        "[class*='splash']",
        "[class*='loading-mask']",
        "[class*='loader-overlay']",
        "[class*='skeleton']",
        ".loading-spinner",
        ".spinner-overlay"
      ];
      for (const sel of selectors) {
        const nodes = document.querySelectorAll(sel);
        for (const node of nodes) {
          if (!isElementVisible(node)) continue;
          const rect = node.getBoundingClientRect();
          if (rect.width >= 48 && rect.height >= 48) {
            return true;
          }
        }
      }
    } catch (_) {}
    return false;
  }

  function countVisibleLobbyGameTiles() {
    try {
      const nodes = document.querySelectorAll(
        "a, button, [role='button'], [class*='game'], [class*='card'], [class*='tile'], [class*='item'], img"
      );
      let count = 0;
      for (const node of nodes) {
        if (!isElementVisible(node)) continue;
        const rect = node.getBoundingClientRect();
        if (rect.width >= 56 && rect.height >= 56 && rect.top >= 70 && rect.width <= window.innerWidth * 0.9) {
          count++;
          if (count >= 25) break;
        }
      }
      return count;
    } catch (_) {
      return 0;
    }
  }

  function isSearchInputCurrentlyFocused() {
    try {
      const active = document.activeElement;
      return Boolean(active && (active.tagName === "INPUT" || active.tagName === "TEXTAREA") && isElementVisible(active));
    } catch (_) {
      return false;
    }
  }

  function emitPageReadyStatus() {
    const readyState = String(document.readyState || "loading");
    const blocking = hasBlockingLoadingOverlay();
    const quietMs = Date.now() - lastDomMutationTs;
    const domSettled = quietMs >= 420;
    const bodyHasContent = Boolean(document.body && (document.body.innerText || "").trim().length > 20);
    const ready = readyState === "complete" && !blocking && domSettled && bodyHasContent;
    sendNative({
      type: "PAGE_READY_STATUS",
      tabId: "session",
      ready: ready,
      readyState: readyState,
      hasBlockingSpinner: blocking,
      domSettled: domSettled,
      url: String(window.location.href || ""),
      searchInputFocused: isSearchInputCurrentlyFocused(),
      searchResultsCount: countVisibleLobbyGameTiles(),
      timestamp: Date.now()
    });
  }

  async function typeTextHumanLike(el, query, humanPace, baseCharDelayMs) {
    try {
      el.scrollIntoView({ behavior: "smooth", block: "center" });
    } catch (_) {}
    try {
      dispatchHumanClick(el);
      el.focus();
    } catch (_) {}

    const useHumanPace = humanPace !== false;
    const delayBase = Number.isFinite(Number(baseCharDelayMs)) && Number(baseCharDelayMs) > 0
      ? Number(baseCharDelayMs)
      : (useHumanPace ? 125 : 15);

    // Clear any prior text naturally
    setInputValue(el, "");
    await sleepMs(useHumanPace ? gaussianDelayMs(180, 320) : 20);

    const proto = el.tagName === "TEXTAREA"
      ? window.HTMLTextAreaElement && window.HTMLTextAreaElement.prototype
      : window.HTMLInputElement && window.HTMLInputElement.prototype;
    const valueSetter = proto && Object.getOwnPropertyDescriptor(proto, "value")
      ? Object.getOwnPropertyDescriptor(proto, "value").set
      : null;

    let currentText = "";
    for (let i = 0; i < query.length; i++) {
      const ch = query[i];
      const keyCode = ch.toUpperCase().charCodeAt(0);
      try {
        el.focus();
        el.dispatchEvent(new KeyboardEvent("keydown", {
          bubbles: true,
          cancelable: true,
          key: ch,
          keyCode: keyCode,
          which: keyCode
        }));
        el.dispatchEvent(new InputEvent("beforeinput", {
          bubbles: true,
          cancelable: true,
          data: ch,
          inputType: "insertText"
        }));
      } catch (_) {}

      currentText += ch;
      try {
        if (valueSetter) {
          valueSetter.call(el, currentText);
        } else {
          el.value = currentText;
        }
      } catch (_) {
        el.value = currentText;
      }

      try {
        el.dispatchEvent(new InputEvent("input", {
          bubbles: true,
          data: ch,
          inputType: "insertText"
        }));
      } catch (_) {
        el.dispatchEvent(new Event("input", { bubbles: true }));
      }
      try {
        el.dispatchEvent(new KeyboardEvent("keyup", {
          bubbles: true,
          key: ch,
          keyCode: keyCode,
          which: keyCode
        }));
      } catch (_) {}

      if (useHumanPace) {
        const minPause = ch === " " ? Math.round(delayBase * 1.45) : Math.round(delayBase * 0.72);
        const maxPause = ch === " " ? Math.round(delayBase * 2.15) : Math.round(delayBase * 1.38);
        await sleepMs(gaussianDelayMs(minPause, maxPause));
      } else {
        await sleepMs(delayBase);
      }
    }

    try {
      el.dispatchEvent(new Event("change", { bubbles: true }));
      await sleepMs(useHumanPace ? gaussianDelayMs(240, 380) : 25);
      el.dispatchEvent(new KeyboardEvent("keydown", { bubbles: true, key: "Enter", code: "Enter", keyCode: 13 }));
      el.dispatchEvent(new KeyboardEvent("keyup", { bubbles: true, key: "Enter", code: "Enter", keyCode: 13 }));
    } catch (_) {}
  }

  function flashTargetReticle(px, py, rect, labelText, colorHex) {
    try {
      const color = colorHex || "#10B981";
      const wrap = document.createElement("div");
      wrap.style.cssText = "position:fixed;inset:0;z-index:2147483646;pointer-events:none;";

      if (rect && rect.width > 4 && rect.height > 4) {
        const box = document.createElement("div");
        box.style.cssText = [
          "position:fixed",
          `left:${Math.max(0, rect.left - 3)}px`,
          `top:${Math.max(0, rect.top - 3)}px`,
          `width:${Math.max(12, rect.width + 6)}px`,
          `height:${Math.max(12, rect.height + 6)}px`,
          `border:3px solid ${color}`,
          "border-radius:10px",
          `box-shadow:0 0 18px ${color}88`,
          "box-sizing:border-box"
        ].join(";");
        wrap.appendChild(box);
      }

      const dot = document.createElement("div");
      dot.style.cssText = [
        "position:fixed",
        `left:${Math.max(6, Math.min(window.innerWidth - 6, px)) - 12}px`,
        `top:${Math.max(6, Math.min(window.innerHeight - 6, py)) - 12}px`,
        "width:24px",
        "height:24px",
        "border-radius:50%",
        `border:3px solid ${color}`,
        `background:${color}33`,
        "box-sizing:border-box"
      ].join(";");
      wrap.appendChild(dot);

      if (labelText) {
        const badge = document.createElement("div");
        badge.textContent = labelText;
        const badgeTop = Math.max(14, Math.min(window.innerHeight - 44, py - 38));
        const badgeLeft = Math.max(12, Math.min(window.innerWidth - 190, px - 60));
        badge.style.cssText = [
          "position:fixed",
          `left:${badgeLeft}px`,
          `top:${badgeTop}px`,
          `background:${color}`,
          "color:#FFFFFF",
          "font:700 12px/1.2 -apple-system,BlinkMacSystemFont,sans-serif",
          "padding:5px 10px",
          "border-radius:999px",
          "box-shadow:0 4px 12px rgba(0,0,0,0.45)",
          "white-space:nowrap"
        ].join(";");
        wrap.appendChild(badge);
      }

      document.documentElement.appendChild(wrap);
      setTimeout(() => {
        try { if (wrap.parentNode) wrap.parentNode.removeChild(wrap); } catch (_) {}
      }, 1350);
    } catch (_) {}
  }

  // =========================================================================
  // HYBRID UNIVERSAL CRASH GAME UI CONTROLLER (Spribe Aviator + Inline + Heuristic)
  // =========================================================================

  const panelActionBusy = { 1: false, 2: false, 3: false };
  const panelLastConfiguredOdds = { 1: null, 2: null, 3: null };
  const lastBetClickTsByPanel = { 1: 0, 2: 0, 3: 0 };

  function formatStakeForTyping(stakeVal) {
    const num = Number(stakeVal);
    if (!Number.isFinite(num) || num <= 0) return "";
    const rounded = Math.round(num * 100) / 100;
    return Number.isInteger(rounded) ? String(rounded) : rounded.toFixed(2);
  }

  function formatOddsForTyping(oddsVal) {
    const num = Number(oddsVal);
    if (!Number.isFinite(num) || num < 1.01) return "";
    return (Math.round(num * 100) / 100).toFixed(2);
  }

  async function dispatchHumanClickAsync(el, reticleLabel, reticleColor) {
    if (!el) return false;
    try {
      el.scrollIntoView({ behavior: "smooth", block: "nearest" });
    } catch (_) {}
    const rect = el.getBoundingClientRect();
    // Sample inside inner 60% of the element so clicks never repeat dead-center coordinates
    const rx = (Math.random() - 0.5) * Math.min(rect.width * 0.52, 26);
    const ry = (Math.random() - 0.5) * Math.min(rect.height * 0.52, 16);
    const clientX = rect.left + rect.width / 2 + rx;
    const clientY = rect.top + rect.height / 2 + ry;
    const opts = { bubbles: true, cancelable: true, view: window, clientX, clientY };

    if (reticleLabel) {
      flashTargetReticle(clientX, clientY, rect, reticleLabel, reticleColor || "#10B981");
    }

    try {
      el.dispatchEvent(new PointerEvent("pointerdown", opts));
      el.dispatchEvent(new MouseEvent("mousedown", opts));
      await sleepMs(gaussianDelayMs(45, 112));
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

  function isBetButtonNowActiveOrCancel(betBtn) {
    if (!betBtn) return false;
    const txt = (betBtn.innerText || betBtn.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
    const cls = String(betBtn.className || "").toLowerCase();
    return (
      betBtn.disabled ||
      txt.includes("cancel") ||
      txt.includes("cash out") ||
      txt.includes("cashout") ||
      txt.includes("waiting") ||
      cls.includes("btn-danger") ||
      cls.includes("cancel") ||
      cls.includes("cashout")
    );
  }

  /**
   * Single-fire Bet click immune to double-triggering (Bet -> Cancel).
   * Spribe Aviator and similar Angular crash games can accept a bet on pointerdown/mousedown
   * and immediately flip the SAME <button> into a red "Cancel" button — meaning a trailing
   * synthetic click 80ms later would cancel the bet that was just placed!
   * Here we fire ONE native click, wait 180ms to see if the bet was accepted, and ONLY if
   * the button is still untouched green "Bet" do we fall back to a single pointer tap.
   */
  async function dispatchSingleSafeBetClick(betBtn, panel, reticleLabel, reticleColor) {
    if (!betBtn) return false;
    const now = Date.now();
    if (now - (lastBetClickTsByPanel[panel] || 0) < 3000) {
      return false;
    }
    const check = isBetButtonSafeToClick(betBtn);
    if (!check.ok) return false;

    try {
      betBtn.scrollIntoView({ behavior: "smooth", block: "nearest" });
    } catch (_) {}

    const rect = betBtn.getBoundingClientRect();
    const rx = (Math.random() - 0.5) * Math.min(rect.width * 0.45, 22);
    const ry = (Math.random() - 0.5) * Math.min(rect.height * 0.45, 14);
    const clientX = rect.left + rect.width / 2 + rx;
    const clientY = rect.top + rect.height / 2 + ry;

    if (reticleLabel) {
      flashTargetReticle(clientX, clientY, rect, reticleLabel, reticleColor || "#10B981");
    }

    lastBetClickTsByPanel[panel] = now;
    try {
      betBtn.click();
    } catch (_) {
      try {
        betBtn.dispatchEvent(new MouseEvent("click", { bubbles: true, cancelable: true, view: window, clientX, clientY }));
      } catch (e) {
        return false;
      }
    }

    await sleepMs(190);
    if (isBetButtonNowActiveOrCancel(betBtn)) {
      return true;
    }

    // Fallback ONLY if the button completely ignored native .click() and is STILL an untouched Bet button
    const recheck = isBetButtonSafeToClick(betBtn);
    if (!recheck.ok) {
      return true;
    }
    const opts = { bubbles: true, cancelable: true, view: window, clientX, clientY };
    try {
      betBtn.dispatchEvent(new PointerEvent("pointerdown", opts));
      await sleepMs(gaussianDelayMs(35, 70));
      if (!isBetButtonNowActiveOrCancel(betBtn)) {
        betBtn.dispatchEvent(new PointerEvent("pointerup", opts));
      }
      return true;
    } catch (_) {
      return true;
    }
  }

  function parseBetButtonAmount(betBtn) {
    if (!betBtn) return null;
    const txt = (betBtn.innerText || betBtn.textContent || "").replace(/\s+/g, " ").trim();
    const match = txt.match(/([\d,]+(?:\.\d{1,2})?)/);
    return match ? parseNumericText(match[1]) : null;
  }

  function setNativeInputVal(inputEl, valueStr) {
    const proto = window.HTMLInputElement && window.HTMLInputElement.prototype;
    const valueSetter = proto && Object.getOwnPropertyDescriptor(proto, "value")
      ? Object.getOwnPropertyDescriptor(proto, "value").set
      : null;
    try {
      if (valueSetter) valueSetter.call(inputEl, String(valueStr));
      else inputEl.value = String(valueStr);
    } catch (_) {
      inputEl.value = String(valueStr);
    }
  }

  /**
   * Completely clears every existing digit in an Angular/React/Spribe numeric input by:
   * 1. Tapping any adjacent clear ('x') button if visible.
   * 2. Moving the caret to the end and sending genuine Backspace keystrokes for every digit.
   * 3. Running a select-all + delete fallback if a framework mask re-injected digits.
   */
  async function clearInputCompletely(inputEl, clearBtnEl) {
    if (!inputEl) return;
    if (clearBtnEl && isElementVisible(clearBtnEl)) {
      await dispatchHumanClickAsync(clearBtnEl, null, null);
      await sleepMs(gaussianDelayMs(90, 170));
      try { inputEl.focus(); } catch (_) {}
    }

    // Move caret to end so Backspace erases from the rightmost character leftward
    try {
      inputEl.focus();
      const len = String(inputEl.value || "").length;
      if (typeof inputEl.setSelectionRange === "function") {
        inputEl.setSelectionRange(len, len);
      }
    } catch (_) {}

    const maxBackspaces = Math.max(String(inputEl.value || "").length + 4, 12);
    for (let i = 0; i < maxBackspaces; i++) {
      const cur = String(inputEl.value || "");
      if (cur.length === 0) break;
      try {
        inputEl.focus();
        if (typeof inputEl.setSelectionRange === "function") {
          inputEl.setSelectionRange(cur.length, cur.length);
        }
        inputEl.dispatchEvent(new KeyboardEvent("keydown", { bubbles: true, cancelable: true, key: "Backspace", code: "Backspace", keyCode: 8, which: 8 }));
        inputEl.dispatchEvent(new InputEvent("beforeinput", { bubbles: true, cancelable: true, data: null, inputType: "deleteContentBackward" }));
      } catch (_) {}

      const nextVal = cur.slice(0, -1);
      setNativeInputVal(inputEl, nextVal);

      try {
        inputEl.dispatchEvent(new InputEvent("input", { bubbles: true, data: null, inputType: "deleteContentBackward" }));
      } catch (_) {
        inputEl.dispatchEvent(new Event("input", { bubbles: true }));
      }
      try {
        inputEl.dispatchEvent(new KeyboardEvent("keyup", { bubbles: true, cancelable: true, key: "Backspace", code: "Backspace", keyCode: 8, which: 8 }));
      } catch (_) {}

      await sleepMs(gaussianDelayMs(24, 52));
    }

    // Final guarantee sweep if any framework mask left residual characters
    if (String(inputEl.value || "").length > 0) {
      try {
        inputEl.focus();
        if (typeof inputEl.select === "function") inputEl.select();
        else if (typeof inputEl.setSelectionRange === "function") {
          inputEl.setSelectionRange(0, String(inputEl.value || "").length);
        }
        try { document.execCommand("selectAll", false, null); } catch (_) {}
        try { document.execCommand("delete", false, null); } catch (_) {}
        setNativeInputVal(inputEl, "");
        inputEl.dispatchEvent(new InputEvent("input", { bubbles: true, data: null, inputType: "deleteContentBackward" }));
        inputEl.dispatchEvent(new Event("change", { bubbles: true }));
      } catch (_) {
        setInputValue(inputEl, "");
      }
      await sleepMs(gaussianDelayMs(70, 130));
    }
  }

  async function typeNumericValueHumanLike(inputEl, targetText, baseCharDelayMs, clearBtnEl) {
    if (!inputEl || !targetText) return false;
    try {
      inputEl.scrollIntoView({ behavior: "smooth", block: "nearest" });
    } catch (_) {}

    await dispatchHumanClickAsync(inputEl, null, null);
    try { inputEl.focus(); } catch (_) {}
    await sleepMs(gaussianDelayMs(95, 190));

    // Step 1: Erase every existing digit completely before typing a single character
    await clearInputCompletely(inputEl, clearBtnEl);

    const delayBase = Number.isFinite(Number(baseCharDelayMs)) && Number(baseCharDelayMs) >= 40
      ? Number(baseCharDelayMs)
      : gaussianDelayMs(90, 140);

    // Step 2: Type target digits cleanly from an empty buffer (never concatenating onto stale DOM value)
    let typed = "";
    for (let i = 0; i < targetText.length; i++) {
      const ch = targetText[i];
      const keyCode = ch === "." ? 190 : ch.charCodeAt(0);
      try {
        inputEl.focus();
        inputEl.dispatchEvent(new KeyboardEvent("keydown", { bubbles: true, cancelable: true, key: ch, keyCode, which: keyCode }));
        inputEl.dispatchEvent(new InputEvent("beforeinput", { bubbles: true, cancelable: true, data: ch, inputType: "insertText" }));
      } catch (_) {}

      typed += ch;
      setNativeInputVal(inputEl, typed);

      try {
        inputEl.dispatchEvent(new InputEvent("input", { bubbles: true, data: ch, inputType: "insertText" }));
      } catch (_) {
        inputEl.dispatchEvent(new Event("input", { bubbles: true }));
      }
      try {
        inputEl.dispatchEvent(new KeyboardEvent("keyup", { bubbles: true, cancelable: true, key: ch, keyCode, which: keyCode }));
      } catch (_) {}

      const minStep = ch === "." ? Math.round(delayBase * 1.1) : Math.round(delayBase * 0.65);
      const maxStep = ch === "." ? Math.round(delayBase * 1.65) : Math.round(delayBase * 1.38);
      let pause = gaussianDelayMs(minStep, maxStep);
      if (Math.random() < 0.12) pause += gaussianDelayMs(50, 120);
      await sleepMs(pause);
    }

    // Step 3: Commit value to Angular/React form controls (Spribe updates "Bet X NGN" on change/blur)
    try {
      inputEl.dispatchEvent(new Event("input", { bubbles: true }));
      inputEl.dispatchEvent(new Event("change", { bubbles: true }));
      inputEl.dispatchEvent(new FocusEvent("blur", { bubbles: true }));
      inputEl.blur();
    } catch (_) {}
    await sleepMs(gaussianDelayMs(95, 160));
    return true;
  }

  /**
   * Clears, types, and strictly verifies a numeric input (stake or auto cash out odds).
   * Retries up to 3 times if the game framework mis-formatted or appended digits (e.g., 50 -> 1050).
   * Also verifies the live Bet button amount when [verifyBtnEl] is supplied.
   */
  async function setAndVerifyNumericInput(inputEl, expectedNum, formattedText, tolerance, baseCharDelayMs, clearBtnEl, verifyBtnEl) {
    if (!inputEl || !formattedText || !Number.isFinite(expectedNum)) {
      return { ok: false, actual: null };
    }
    const maxAttempts = 3;
    let lastActual = null;
    for (let attempt = 1; attempt <= maxAttempts; attempt++) {
      await typeNumericValueHumanLike(inputEl, formattedText, baseCharDelayMs, clearBtnEl);
      lastActual = parseNumericText(inputEl.value);
      const inputOk = lastActual !== null && Math.abs(lastActual - expectedNum) <= tolerance;
      let btnOk = true;
      if (verifyBtnEl) {
        const btnAmt = parseBetButtonAmount(verifyBtnEl);
        if (btnAmt !== null && Math.abs(btnAmt - expectedNum) > tolerance) {
          btnOk = false;
        }
      }
      if (inputOk && btnOk) {
        return { ok: true, actual: lastActual };
      }
      // If framework resisted on attempt 1-2, hard-reset via selectAll + execCommand + native setter before next pass
      await sleepMs(gaussianDelayMs(110, 190));
    }
    return { ok: false, actual: lastActual };
  }

  function panelHasBetControls(el) {
    if (!el || !el.querySelectorAll) return false;
    if (el.querySelector("input")) return true;
    const btns = el.querySelectorAll("button, [role='tab'], [role='button']");
    for (const b of btns) {
      const t = (b.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
      if (t === "bet" || t === "auto" || t.startsWith("bet ") || t.includes("cash out")) {
        return true;
      }
    }
    return false;
  }

  function getVisibleBetPanels() {
    const selectors = [
      "app-bet-control",
      ".bet-control",
      ".bet-block",
      "[class*='bet-control']",
      "[class*='bet-panel']",
      "[class*='bet-box']",
      "[class*='betting-panel']"
    ];
    const uniqueCandidates = new Set();
    for (const sel of selectors) {
      try {
        const nodes = document.querySelectorAll(sel);
        for (const n of nodes) {
          if (!isElementVisible(n)) continue;
          const r = n.getBoundingClientRect();
          if (r.width < 180 || r.height < 90) continue;
          if (!panelHasBetControls(n)) continue;
          uniqueCandidates.add(n);
        }
      } catch (_) {}
    }

    if (uniqueCandidates.size === 0) return [];
    const allList = Array.from(uniqueCandidates);
    // Drop outer wrapper containers that contain another matching panel card
    const innermost = allList.filter((node) =>
      !allList.some((other) => other !== node && node.contains(other))
    );
    const chosenPool = innermost.length > 0 ? innermost : allList;
    // Sort strictly by visual screen position: top-to-bottom, then left-to-right
    chosenPool.sort((a, b) => {
      const ra = a.getBoundingClientRect();
      const rb = b.getBoundingClientRect();
      if (Math.abs(ra.top - rb.top) > 12) return ra.top - rb.top;
      return ra.left - rb.left;
    });
    return chosenPool;
  }

  function resolveBetPanelContainer(panel) {
    const chosenPool = getVisibleBetPanels();
    if (chosenPool.length > 0) {
      const idx = Math.min(Math.max(0, (panel || 1) - 1), chosenPool.length - 1);
      return chosenPool[idx];
    }

    // Fallback: climb from the panel's bet button to a reasonable card container
    const betBtn = findBetButtonHeuristic(panel);
    if (betBtn) {
      let cur = betBtn.parentElement;
      for (let depth = 0; depth < 6 && cur && cur !== document.body; depth++) {
        const r = cur.getBoundingClientRect();
        if (r.width >= 240 && r.height >= 120 && r.height <= window.innerHeight * 0.65) {
          if (cur.querySelector("input")) return cur;
        }
        cur = cur.parentElement;
      }
    }
    return document;
  }

  function detectActiveGameUiProfile(profileHint, root) {
    if (isBcGameCrashPage()) {
      return { id: "bc_game_crash", label: "BC.Game Crash", hasAutoTab: false };
    }
    const href = (window.location.href || "").toLowerCase();
    const hint = String(profileHint || "").toLowerCase();
    const hasSpribeControl = Boolean(document.querySelector("app-bet-control")) ||
      href.includes("spribe") ||
      href.includes("aviator");
    if (hasSpribeControl || hint === "spribe_aviator") {
      return { id: "spribe_aviator", label: "Spribe Aviator", hasAutoTab: true };
    }
    const autoTab = findAutoTabInPanel(root || document);
    if (autoTab) {
      return { id: "spribe_aviator", label: "Tabbed Crash UI", hasAutoTab: true };
    }
    if (hint === "inline_auto_crash") {
      return { id: "inline_auto_crash", label: "Inline Crash", hasAutoTab: false };
    }
    return { id: "universal_heuristic", label: "Universal Auto", hasAutoTab: false };
  }

  function findLabeledNumericInput(scope, labelRegex) {
    try {
      const labels = Array.from((scope || document).querySelectorAll("label, div, span, p")).filter((el) => {
        if (!isElementVisible(el)) return false;
        if (el.children && el.children.length > 2) return false;
        const txt = (el.innerText || el.textContent || "").replace(/\s+/g, " ").trim();
        return txt.length >= 3 && txt.length <= 28 && labelRegex.test(txt);
      });
      labels.sort((a, b) => {
        const ra = a.getBoundingClientRect();
        const rb = b.getBoundingClientRect();
        return (ra.width * ra.height) - (rb.width * rb.height);
      });
      for (const lbl of labels) {
        let cur = lbl.parentElement;
        for (let depth = 0; depth < 4 && cur && cur !== document.body; depth++) {
          const inputs = Array.from(cur.querySelectorAll("input[type='text'], input[type='number'], input:not([type])"))
            .filter((inp) => inp.type !== "checkbox" && !inp.readOnly && !inp.disabled && isElementVisible(inp));
          if (inputs.length === 1) return inputs[0];
          if (inputs.length > 1) {
            const lr = lbl.getBoundingClientRect();
            const belowOrNearest = inputs
              .filter((inp) => inp.getBoundingClientRect().top >= lr.top - 12)
              .sort((a, b) => a.getBoundingClientRect().top - b.getBoundingClientRect().top);
            if (belowOrNearest.length > 0) return belowOrNearest[0];
          }
          cur = cur.parentElement;
        }
      }
    } catch (_) {}
    return null;
  }

  function findBcGameCrashInputs(scope) {
    const root = scope || document;
    let stakeEl = findLabeledNumericInput(root, /^amount\b/i) || findLabeledNumericInput(document, /^amount\b/i);
    let oddsEl = findLabeledNumericInput(root, /^auto\s*cash\s*out\b/i) || findLabeledNumericInput(document, /^auto\s*cash\s*out\b/i);
    if (!stakeEl || !oddsEl || stakeEl === oddsEl) {
      const visibleInputs = Array.from(document.querySelectorAll("input[type='text'], input[type='number'], input:not([type])"))
        .filter((inp) => {
          if (inp.type === "checkbox" || inp.readOnly || inp.disabled || !isElementVisible(inp)) return false;
          const ph = (inp.getAttribute("placeholder") || "").toLowerCase();
          if (ph.includes("search") || ph.includes("chat") || ph.includes("message")) return false;
          return true;
        })
        .sort((a, b) => a.getBoundingClientRect().top - b.getBoundingClientRect().top);
      if (!stakeEl && visibleInputs.length >= 1) stakeEl = visibleInputs[0];
      if ((!oddsEl || oddsEl === stakeEl) && visibleInputs.length >= 2) {
        oddsEl = visibleInputs.find((i) => i !== stakeEl) || null;
      }
    }
    let clearBtnEl = null;
    if (oddsEl && oddsEl.parentElement) {
      const siblingBtns = Array.from(oddsEl.parentElement.querySelectorAll("button, span, div, i")).filter((b) => {
        if (b === oddsEl || !isElementVisible(b)) return false;
        const r = b.getBoundingClientRect();
        if (r.width > 42 || r.height > 42) return false;
        const t = (b.innerText || b.textContent || "").trim();
        const cls = String(b.className || "").toLowerCase();
        return t === "×" || t === "x" || t === "X" || cls.includes("clear") || cls.includes("close");
      });
      if (siblingBtns.length > 0) clearBtnEl = siblingBtns[0];
    }
    return { stakeEl, oddsEl, clearBtnEl };
  }

  function findAutoTabInPanel(root) {
    const scope = root || document;
    const candidates = scope.querySelectorAll("button, [role='tab'], [role='button'], .tab, [class*='tab'], div, span");
    let best = null;
    let bestArea = Number.MAX_SAFE_INTEGER;
    for (const el of candidates) {
      if (!isElementVisible(el)) continue;
      const txt = (el.innerText || el.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
      if (txt !== "auto") continue;
      const rect = el.getBoundingClientRect();
      if (rect.width < 36 || rect.height < 18 || rect.height > 64 || rect.width > 240) continue;
      const area = rect.width * rect.height;
      if (area < bestArea) {
        bestArea = area;
        best = el.closest("button, [role='tab'], [role='button']") || el;
      }
    }
    return best;
  }

  function isToggleElementOn(el) {
    if (!el) return false;
    if (el.tagName === "INPUT" && (el.type === "checkbox" || el.type === "radio")) {
      return Boolean(el.checked);
    }
    const nestedInput = el.querySelector && el.querySelector("input[type='checkbox']");
    if (nestedInput) return Boolean(nestedInput.checked);
    const aria = (el.getAttribute && el.getAttribute("aria-checked")) || "";
    if (aria === "true") return true;
    if (aria === "false") return false;
    const dataState = String((el.getAttribute && (el.getAttribute("data-state") || el.getAttribute("data-checked"))) || "").toLowerCase();
    if (dataState === "checked" || dataState === "on" || dataState === "true") return true;
    if (dataState === "unchecked" || dataState === "off" || dataState === "false") return false;
    const cls = String(el.className || "").toLowerCase();
    if (cls.includes("input-switch")) {
      return !cls.includes("off") && !cls.includes("disabled");
    }
    if (cls.includes("unchecked") || cls.includes("switch-off") || cls.includes("toggle-off") || /\boff\b/.test(cls)) {
      return false;
    }
    if (cls.includes("checked") || cls.includes("active") || cls.includes("enabled") || cls.includes("switch-on") || cls.includes("toggle-on") || /\bon\b/.test(cls)) {
      return true;
    }
    // Visual color heuristic for custom green/emerald pill switches (e.g., iLotBet Best Aviator)
    try {
      const cs = window.getComputedStyle ? window.getComputedStyle(el) : null;
      if (cs && cs.backgroundColor) {
        const rgb = cs.backgroundColor.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)/i);
        if (rgb) {
          const r = parseInt(rgb[1], 10);
          const g = parseInt(rgb[2], 10);
          const b = parseInt(rgb[3], 10);
          if (g > 110 && g > r + 28 && g > b + 20) return true;
        }
      }
    } catch (_) {}
    const parentCls = String((el.parentElement && el.parentElement.className) || "").toLowerCase();
    if (parentCls.includes("input-switch")) {
      return !parentCls.includes("off") && !parentCls.includes("disabled");
    }
    return parentCls.includes("checked") || parentCls.includes("active") || parentCls.includes("switch-on") || parentCls.includes("toggle-on");
  }

  function isSwitchPillCandidate(el, labelNode, excludePatterns) {
    if (!el || !isElementVisible(el)) return false;
    // Never accept the label text node itself or an ancestor wrapper that wraps the label text!
    if (el === labelNode || (el.contains && el.contains(labelNode))) return false;
    const tag = (el.tagName || "").toUpperCase();
    if (tag === "INPUT" && (el.type === "checkbox" || el.type === "radio")) return true;
    const rect = el.getBoundingClientRect();
    if (rect.width < 18 || rect.width > 98 || rect.height < 12 || rect.height > 48) return false;
    // Reject text containers carrying the label or excluded words
    const txt = (el.innerText || el.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
    if (txt.length > 6) return false;
    if (txt.includes("auto") || txt.includes("cash") || txt.includes("bet")) return false;
    if (excludePatterns && excludePatterns.some((p) => txt.includes(p))) return false;
    // Prefer pill-shaped ratio (wider than tall or square knob/checkbox)
    return rect.width >= rect.height * 0.85;
  }

  function findLabeledToggleInPanel(root, labelPatterns, excludePatterns) {
    const scope = root || document;
    const nodes = scope.querySelectorAll("div, span, label, p");
    let labelNode = null;
    let smallestArea = Number.MAX_SAFE_INTEGER;

    for (const node of nodes) {
      if (!isElementVisible(node)) continue;
      const txt = (node.innerText || node.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
      if (!txt || txt.length > 36) continue;
      const matches = labelPatterns.some((p) => txt === p || txt.includes(p));
      const excluded = excludePatterns && excludePatterns.some((p) => txt.includes(p));
      if (!matches || excluded) continue;
      const rect = node.getBoundingClientRect();
      const area = rect.width * rect.height;
      if (area < smallestArea) {
        smallestArea = area;
        labelNode = node;
      }
    }
    if (!labelNode) return null;

    const labelRect = labelNode.getBoundingClientRect();
    const labelCenterY = labelRect.top + labelRect.height / 2;
    const candidates = [];

    // Walk up 1-3 ancestors to collect ONLY true pill switches / checkboxes adjacent to this label
    let container = labelNode.parentElement;
    for (let depth = 0; depth < 3 && container && container !== scope; depth++) {
      const switchEls = container.querySelectorAll(
        "input[type='checkbox'], [role='switch'], .input-switch, [class*='switch'], [class*='toggle'], [class*='slider'], [class*='knob']"
      );
      for (const sw of switchEls) {
        if (!isSwitchPillCandidate(sw, labelNode, excludePatterns)) continue;
        const swRect = sw.getBoundingClientRect();
        const swCenterY = swRect.top + swRect.height / 2;
        const dy = Math.abs(swCenterY - labelCenterY);
        if (dy > 32) continue;
        const isNative = (sw.tagName === "INPUT" && sw.type === "checkbox") || sw.getAttribute("role") === "switch";
        const isRightOfLabel = swRect.left >= labelRect.right - 14;
        const dx = isRightOfLabel ? swRect.left - labelRect.right : labelRect.left - swRect.right;
        if (Math.abs(dx) > 180) continue;
        const score = (isNative ? 120 : 0) + (isRightOfLabel ? 40 : 0) + (swRect.width > swRect.height * 1.2 ? 30 : 0) - dy * 2 - Math.abs(dx) * 0.25 - depth * 12;
        candidates.push({ el: sw, score });
      }
      // If we found valid candidates at this tight row depth, pick the best right away
      if (candidates.length > 0) {
        candidates.sort((a, b) => b.score - a.score);
        return candidates[0].el;
      }
      container = container.parentElement;
    }

    // Visual fallback: small empty rounded pill sibling directly to the right of the label
    let row = labelNode.parentElement;
    for (let depth = 0; depth < 2 && row && row !== scope; depth++) {
      const siblings = row.querySelectorAll("div, span, button, label");
      for (const el of siblings) {
        if (!isSwitchPillCandidate(el, labelNode, excludePatterns)) continue;
        const r = el.getBoundingClientRect();
        const dy = Math.abs((r.top + r.height / 2) - labelCenterY);
        if (dy <= 22 && r.left >= labelRect.right - 6 && r.left - labelRect.right <= 95 && r.width >= 26 && r.width <= 76 && r.height >= 14 && r.height <= 36) {
          const cs = window.getComputedStyle ? window.getComputedStyle(el) : null;
          const radius = cs ? parseFloat(cs.borderRadius || "0") : 0;
          if (radius >= 6 || r.width >= r.height * 1.35) {
            return el;
          }
        }
      }
      row = row.parentElement;
    }
    return null;
  }

  function findAutoCashoutControlsInPanel(root, panel) {
    const scope = root || document;
    const toggleEl =
      findLabeledToggleInPanel(scope, ["auto cash out", "auto cashout", "cash out"], ["auto bet"]) ||
      queryFirst(panelKey(panel, "AutoCashoutToggle"));

    const autoBetToggleEl = findLabeledToggleInPanel(scope, ["auto bet", "autobet"], ["cash out", "cashout"]);

    let inputEl = null;
    // 1. Check direct OTA / default selectors inside panel scope
    const otaKeys = getSelectors(panelKey(panel, "AutoCashoutInput"));
    for (const sel of otaKeys) {
      try {
        const candidate = scope.querySelector(sel);
        if (candidate && isElementVisible(candidate)) {
          inputEl = candidate;
          break;
        }
      } catch (_) {}
    }

    // 2. Semantic proximity: input inside the same row as the Auto Cash Out toggle/label
    if (!inputEl && toggleEl) {
      let row = toggleEl.parentElement;
      for (let depth = 0; depth < 4 && row && row !== scope; depth++) {
        const candidates = Array.from(row.querySelectorAll("input[type='text'], input[type='number'], input:not([type])"))
          .filter((inp) => inp.type !== "checkbox" && isElementVisible(inp));
        if (candidates.length > 0) {
          inputEl = candidates[candidates.length - 1];
          break;
        }
        row = row.parentElement;
      }
    }

    // 3. Fallback: second visible numeric input in the panel (first is Stake, second is Auto Cash Out)
    if (!inputEl) {
      const stakeEl = findStakeInputInPanel(scope, panel);
      const visibleInputs = Array.from(scope.querySelectorAll("input[type='text'], input[type='number'], input:not([type])"))
        .filter((inp) => inp !== stakeEl && inp.type !== "checkbox" && isElementVisible(inp));
      if (visibleInputs.length > 0) {
        inputEl = visibleInputs[visibleInputs.length - 1];
      }
    }

    // Locate adjacent clear '×' button next to Auto Cash Out input (as on Spribe Aviator)
    let clearBtnEl = null;
    if (inputEl && inputEl.parentElement) {
      const siblingBtns = Array.from(inputEl.parentElement.querySelectorAll("button, span, div, i")).filter((b) => {
        if (b === inputEl || !isElementVisible(b)) return false;
        const r = b.getBoundingClientRect();
        if (r.width > 42 || r.height > 42) return false;
        const t = (b.innerText || b.textContent || "").trim();
        const cls = String(b.className || "").toLowerCase();
        return t === "×" || t === "x" || t === "X" || cls.includes("clear") || cls.includes("close");
      });
      if (siblingBtns.length > 0) clearBtnEl = siblingBtns[0];
    }

    return { toggleEl, autoBetToggleEl, inputEl, clearBtnEl };
  }

  function findStakeInputInPanel(root, panel) {
    const scope = root || document;
    const selectors = getSelectors(panelKey(panel, "Stake"));
    for (const sel of selectors) {
      try {
        const el = scope.querySelector(sel);
        if (el && el.type !== "checkbox" && isElementVisible(el)) return el;
      } catch (_) {}
    }
    const candidates = Array.from(scope.querySelectorAll("input[type='text'], input[type='number'], input:not([type])"))
      .filter((inp) => {
        if (inp.type === "checkbox" || !isElementVisible(inp)) return false;
        const ph = (inp.getAttribute("placeholder") || "").toLowerCase();
        if (ph.includes("search") || ph.includes("phone") || ph.includes("email") || ph.includes("password")) return false;
        return true;
      });
    if (candidates.length > 0) return candidates[0];
    return findStakeInputHeuristic(panel);
  }

  function findBetButtonInPanel(root, panel) {
    const scope = root || document;
    const selectors = getSelectors(panelKey(panel, "BetBtn"));
    for (const sel of selectors) {
      try {
        const el = scope.querySelector(sel);
        if (el && isElementVisible(el)) return el;
      } catch (_) {}
    }
    const btns = Array.from(scope.querySelectorAll("button")).filter((b) => {
      if (!isElementVisible(b)) return false;
      const txt = (b.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
      return txt === "bet" || txt.startsWith("bet ") || txt.includes("place bet");
    });
    if (btns.length > 0) return btns[0];
    return findBetButtonHeuristic(panel);
  }

  function isBetButtonSafeToClick(betBtn) {
    if (!betBtn || !isElementVisible(betBtn) || betBtn.disabled) return { ok: false, reason: "Bet button disabled or hidden" };
    const txt = (betBtn.innerText || betBtn.textContent || "").replace(/\s+/g, " ").trim().toLowerCase();
    const cls = String(betBtn.className || "").toLowerCase();
    if (
      txt.includes("cancel") ||
      txt.includes("cash out") ||
      txt.includes("cashout") ||
      txt.includes("waiting") ||
      cls.includes("btn-danger") ||
      cls.includes("cancel") ||
      cls.includes("cashout")
    ) {
      return { ok: false, reason: `Button already in '${txt.slice(0, 24)}' state` };
    }
    const inPostCrashWindow = lastCrashDetectedTs > 0 && (Date.now() - lastCrashDetectedTs) < 5400;
    if (!inPostCrashWindow) {
      const multEl = findLiveStageMultiplierEl();
      const multVal = multEl ? parseMultiplier(multEl.textContent) : null;
      if (multEl && multVal !== null && multVal > 1.05) {
        return { ok: false, reason: "Round already started flying (RUNNING) before entry completed" };
      }
    }
    return { ok: true, reason: "" };
  }

  async function configureGameUiPanel(panel, targetOdds, targetStake, profileHint, charDelayMs, ensureAutoBetOff) {
    if (isOuterGameWrapperFrame()) return;
    if (!detectedGame && !isCrashGameFrame()) return;
    if (panelActionBusy[panel]) return;
    panelActionBusy[panel] = true;

    try {
      const root = resolveBetPanelContainer(panel);
      const profile = detectActiveGameUiProfile(profileHint, root);
      const oddsStr = formatOddsForTyping(targetOdds);
      const stakeNum = Number(targetStake);
      const stakeStr = Number.isFinite(stakeNum) && stakeNum > 0 ? formatStakeForTyping(stakeNum) : null;
      let autoTabActive = !profile.hasAutoTab;

      // Dedicated BC.Game Crash inline path: NO Auto tab switch (it's below Bet),
      // NO toggles — fill Amount + Auto cash out only, and NEVER tap Bet (Next Round).
      if (profile.id === "bc_game_crash") {
        const bcInputs = findBcGameCrashInputs(root);
        let configuredOddsNum = null;
        if (bcInputs.oddsEl && oddsStr) {
          const targetNum = parseFloat(oddsStr);
          const currentVal = parseNumericText(bcInputs.oddsEl.value);
          if (currentVal !== null && Math.abs(currentVal - targetNum) < 0.005) {
            configuredOddsNum = currentVal;
          } else {
            const verifiedOdds = await setAndVerifyNumericInput(
              bcInputs.oddsEl,
              targetNum,
              oddsStr,
              0.005,
              charDelayMs,
              bcInputs.clearBtnEl,
              null
            );
            if (verifiedOdds.ok) {
              configuredOddsNum = verifiedOdds.actual;
            }
          }
          if (configuredOddsNum !== null) {
            panelLastConfiguredOdds[panel] = configuredOddsNum;
          }
        }

        let configuredStakeNum = null;
        if (bcInputs.stakeEl && stakeStr) {
          const currentStakeVal = parseNumericText(bcInputs.stakeEl.value);
          if (currentStakeVal !== null && Math.abs(currentStakeVal - stakeNum) < 0.01) {
            configuredStakeNum = currentStakeVal;
          } else {
            const verifiedStake = await setAndVerifyNumericInput(
              bcInputs.stakeEl,
              stakeNum,
              stakeStr,
              0.01,
              charDelayMs,
              null,
              null
            );
            if (verifiedStake.ok) {
              configuredStakeNum = verifiedStake.actual;
            }
          }
        }

        const oddsReady = !oddsStr || configuredOddsNum !== null;
        const stakeReady = !stakeStr || configuredStakeNum !== null;
        const ready = Boolean(bcInputs.stakeEl && bcInputs.oddsEl) && oddsReady && stakeReady;
        const stakeBadge = configuredStakeNum !== null ? ` • Amount ₦${formatStakeForTyping(configuredStakeNum)}` : "";

        sendNative({
          type: "GAME_UI_CONFIGURED",
          tabId: "session",
          panel: panel,
          profileId: profile.id,
          profileLabel: profile.label,
          autoTabActive: true,
          autoBetDisabled: true,
          autoCashoutEnabled: Boolean(oddsReady && bcInputs.oddsEl),
          configuredOdds: configuredOddsNum,
          configuredStake: configuredStakeNum,
          ready: ready,
          message: ready
            ? `BC.Game Crash ready${stakeBadge} • Auto cash out ${oddsStr || "—"}x (no Bet tap)`
            : "BC.Game Crash setup incomplete — check Amount / Auto cash out inputs",
          timestamp: Date.now()
        });
        return;
      }

      // 1. Switch panel from "Bet" tab to "Auto" tab so Auto Cash Out controls appear (e.g. Spribe Aviator)
      const autoTab = findAutoTabInPanel(root);
      if (autoTab) {
        const controlsBefore = findAutoCashoutControlsInPanel(root, panel);
        if (!controlsBefore.inputEl || !controlsBefore.toggleEl) {
          await dispatchHumanClickAsync(autoTab, "Auto Tab", "#38BDF8");
          await sleepMs(gaussianDelayMs(300, 520));
        }
        autoTabActive = true;
      }

      const controls = findAutoCashoutControlsInPanel(root, panel);

      // 2. Ensure "Auto bet" stays OFF so TerBet retains exact strategy & progression control
      let autoBetDisabled = true;
      if (ensureAutoBetOff !== false && controls.autoBetToggleEl) {
        if (isToggleElementOn(controls.autoBetToggleEl)) {
          await dispatchHumanClickAsync(controls.autoBetToggleEl, "Auto Bet OFF", "#F59E0B");
          await sleepMs(gaussianDelayMs(220, 380));
        }
        autoBetDisabled = !isToggleElementOn(controls.autoBetToggleEl);
      }

      // 3. Turn ON "Auto Cash Out" toggle (click ONLY the actual pill switch, verify state, 1 safe fallback tap)
      let autoCashoutEnabled = false;
      if (controls.toggleEl) {
        if (!isToggleElementOn(controls.toggleEl)) {
          await dispatchHumanClickAsync(controls.toggleEl, "Auto Cashout ON", "#10B981");
          await sleepMs(gaussianDelayMs(260, 440));
          // Safe single retry targeting the right half/child knob if custom switch didn't flip yet
          if (!isToggleElementOn(controls.toggleEl) && !(controls.inputEl && !controls.inputEl.disabled)) {
            const innerKnob = controls.toggleEl.querySelector && controls.toggleEl.querySelector("span, div, input");
            if (innerKnob && innerKnob !== controls.toggleEl && isElementVisible(innerKnob)) {
              await dispatchHumanClickAsync(innerKnob, "Auto Cashout Knob", "#10B981");
            } else {
              dispatchHumanClick(controls.toggleEl);
            }
            await sleepMs(gaussianDelayMs(220, 360));
          }
        }
        autoCashoutEnabled = isToggleElementOn(controls.toggleEl) || Boolean(controls.inputEl && !controls.inputEl.disabled);
      } else if (controls.inputEl) {
        autoCashoutEnabled = true;
      }

      // 4. Clear, type, and strictly verify target odds in Auto Cash Out input
      let configuredOddsNum = null;
      if (controls.inputEl && oddsStr) {
        const targetNum = parseFloat(oddsStr);
        const currentVal = parseNumericText(controls.inputEl.value);
        if (currentVal !== null && Math.abs(currentVal - targetNum) < 0.005) {
          configuredOddsNum = currentVal;
        } else {
          const verifiedOdds = await setAndVerifyNumericInput(
            controls.inputEl,
            targetNum,
            oddsStr,
            0.005,
            charDelayMs,
            controls.clearBtnEl,
            null
          );
          if (verifiedOdds.ok) {
            configuredOddsNum = verifiedOdds.actual;
          }
        }
        if (configuredOddsNum !== null) {
          panelLastConfiguredOdds[panel] = configuredOddsNum;
        }
      }

      // 5. Clear, type, and strictly verify strategy Base Stake in stake input + Bet button
      const stakeEl = findStakeInputInPanel(root, panel);
      const betBtn = findBetButtonInPanel(root, panel);
      let configuredStakeNum = null;
      if (stakeEl && stakeStr) {
        const currentStakeVal = parseNumericText(stakeEl.value);
        const currentBtnAmt = parseBetButtonAmount(betBtn);
        const alreadyExact =
          currentStakeVal !== null &&
          Math.abs(currentStakeVal - stakeNum) < 0.01 &&
          (currentBtnAmt === null || Math.abs(currentBtnAmt - stakeNum) < 0.01);
        if (alreadyExact) {
          configuredStakeNum = currentStakeVal;
        } else {
          const verifiedStake = await setAndVerifyNumericInput(
            stakeEl,
            stakeNum,
            stakeStr,
            0.01,
            charDelayMs,
            null,
            betBtn
          );
          if (verifiedStake.ok) {
            configuredStakeNum = verifiedStake.actual;
          }
        }
      }

      const hasStakeAndBet = Boolean(stakeEl && betBtn);
      const oddsReady = !oddsStr || configuredOddsNum !== null;
      const stakeReady = !stakeStr || configuredStakeNum !== null;
      const ready = hasStakeAndBet && oddsReady && stakeReady;
      const stakeBadge = configuredStakeNum !== null ? ` • Stake ₦${formatStakeForTyping(configuredStakeNum)}` : "";

      sendNative({
        type: "GAME_UI_CONFIGURED",
        tabId: "session",
        panel: panel,
        profileId: profile.id,
        profileLabel: profile.label,
        autoTabActive: autoTabActive,
        autoBetDisabled: autoBetDisabled,
        autoCashoutEnabled: autoCashoutEnabled,
        configuredOdds: configuredOddsNum,
        configuredStake: configuredStakeNum,
        ready: ready,
        message: ready
          ? `${profile.label} ready${stakeBadge} • Auto Cash Out ${oddsStr || "—"}x`
          : `${profile.label} setup mismatch — verify stake/odds or calibrate controls`,
        timestamp: Date.now()
      });
    } catch (err) {
      sendNative({
        type: "AUTOMATION_ERROR",
        tabId: "session",
        code: "GAME_UI_CONFIG_ERROR",
        message: String(err)
      });
    } finally {
      panelActionBusy[panel] = false;
    }
  }

  async function executeHumanizedPlaceBet(cmd, panel) {
    if (isOuterGameWrapperFrame()) return;
    if (!detectedGame && !isCrashGameFrame()) return;
    if (panelActionBusy[panel]) return;
    panelActionBusy[panel] = true;

    try {
      // 1. Randomized waiting-window reaction delay so consecutive entries never fire on the same second
      const entryDelay = Number.isFinite(Number(cmd.entryDelayMs)) && Number(cmd.entryDelayMs) > 0
        ? Number(cmd.entryDelayMs)
        : gaussianDelayMs(680, 2150);
      await sleepMs(entryDelay);

      const root = resolveBetPanelContainer(panel);
      const stakeEl = findStakeInputInPanel(root, panel);
      const betBtn = findBetButtonInPanel(root, panel);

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

      const earlySafety = isBetButtonSafeToClick(betBtn);
      if (!earlySafety.ok) {
        sendNative({
          type: "BET_ABORTED_LATE",
          tabId: "session",
          panel: panel,
          stake: Number(cmd.stake || 0),
          reason: earlySafety.reason,
          timestamp: Date.now()
        });
        return;
      }

      // 2. Quick verification of Auto Cash Out ONLY if target odds changed or toggle fell off
      const desiredOdds = Number(cmd.autoCashout);
      const oddsChanged = Number.isFinite(desiredOdds) &&
        (panelLastConfiguredOdds[panel] === null || Math.abs(panelLastConfiguredOdds[panel] - desiredOdds) >= 0.005);

      if (cmd.verifyAutoCashout === true || oddsChanged) {
        const autoTab = findAutoTabInPanel(root);
        let controls = findAutoCashoutControlsInPanel(root, panel);
        if (autoTab && (!controls.inputEl || !controls.toggleEl)) {
          await dispatchHumanClickAsync(autoTab, "Auto Tab", "#38BDF8");
          await sleepMs(gaussianDelayMs(240, 420));
          controls = findAutoCashoutControlsInPanel(root, panel);
        }
        if (controls.autoBetToggleEl && isToggleElementOn(controls.autoBetToggleEl)) {
          await dispatchHumanClickAsync(controls.autoBetToggleEl, "Auto Bet OFF", "#F59E0B");
          await sleepMs(gaussianDelayMs(160, 280));
        }
        if (controls.toggleEl && !isToggleElementOn(controls.toggleEl)) {
          await dispatchHumanClickAsync(controls.toggleEl, "Auto Cashout ON", "#10B981");
          await sleepMs(gaussianDelayMs(180, 320));
        }
        if (controls.inputEl && Number.isFinite(desiredOdds)) {
          const curOdds = parseNumericText(controls.inputEl.value);
          if (curOdds === null || Math.abs(curOdds - desiredOdds) >= 0.005) {
            const oddsCheck = await setAndVerifyNumericInput(
              controls.inputEl,
              desiredOdds,
              formatOddsForTyping(desiredOdds),
              0.005,
              cmd.charDelayMs,
              controls.clearBtnEl,
              null
            );
            if (!oddsCheck.ok) {
              sendNative({
                type: "BET_ABORTED_LATE",
                tabId: "session",
                panel: panel,
                stake: Number(cmd.stake || 0),
                reason: `Auto Cash Out verification failed (expected ${formatOddsForTyping(desiredOdds)}x, saw ${oddsCheck.actual ?? "empty"})`,
                timestamp: Date.now()
              });
              return;
            }
            panelLastConfiguredOdds[panel] = oddsCheck.actual;
            await sleepMs(gaussianDelayMs(120, 220));
          }
        }
      }

      // 3. Erase old digits completely, type exact strategy stake, and VERIFY both input & Bet button before clicking!
      const desiredStake = Number(cmd.stake);
      const stakeStr = formatStakeForTyping(desiredStake);
      if (stakeEl && stakeStr && Number.isFinite(desiredStake) && desiredStake > 0) {
        const curStakeVal = parseNumericText(stakeEl.value);
        const curBtnAmt = parseBetButtonAmount(betBtn);
        const alreadyExact =
          curStakeVal !== null &&
          Math.abs(curStakeVal - desiredStake) < 0.01 &&
          (curBtnAmt === null || Math.abs(curBtnAmt - desiredStake) < 0.01);

        if (!alreadyExact) {
          const stakeCheck = await setAndVerifyNumericInput(
            stakeEl,
            desiredStake,
            stakeStr,
            0.01,
            cmd.charDelayMs,
            null,
            betBtn
          );
          if (!stakeCheck.ok) {
            sendNative({
              type: "BET_ABORTED_LATE",
              tabId: "session",
              panel: panel,
              stake: desiredStake,
              reason: `Stake verification mismatch (expected ₦${stakeStr}, saw ${stakeCheck.actual ?? "empty"}) — aborted for safety`,
              timestamp: Date.now()
            });
            return;
          }
        }
      }

      // 4. Natural pause after typing before pressing Bet
      const preClickPause = Number.isFinite(Number(cmd.preClickPauseMs)) && Number(cmd.preClickPauseMs) > 0
        ? Number(cmd.preClickPauseMs)
        : gaussianDelayMs(290, 640);
      await sleepMs(preClickPause);

      // 5. Final stake + phase safety gate right before clicking Bet (never risk clicking a wrong stake!)
      if (stakeEl && Number.isFinite(desiredStake) && desiredStake > 0) {
        const finalInputStake = parseNumericText(stakeEl.value);
        const finalBtnStake = parseBetButtonAmount(betBtn);
        const inputMismatch = finalInputStake === null || Math.abs(finalInputStake - desiredStake) >= 0.01;
        const btnMismatch = finalBtnStake !== null && Math.abs(finalBtnStake - desiredStake) >= 0.01;
        if (inputMismatch || btnMismatch) {
          sendNative({
            type: "BET_ABORTED_LATE",
            tabId: "session",
            panel: panel,
            stake: desiredStake,
            reason: `Final stake guard blocked mismatch (expected ₦${stakeStr}, input=${finalInputStake}, btn=${finalBtnStake})`,
            timestamp: Date.now()
          });
          return;
        }
      }

      const finalSafety = isBetButtonSafeToClick(betBtn);
      if (!finalSafety.ok) {
        sendNative({
          type: "BET_ABORTED_LATE",
          tabId: "session",
          panel: panel,
          stake: Number(cmd.stake || 0),
          reason: finalSafety.reason,
          timestamp: Date.now()
        });
        return;
      }

      const clicked = await dispatchSingleSafeBetClick(betBtn, panel, `Bet ₦${stakeStr}`, "#10B981");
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
    } catch (err) {
      sendNative({
        type: "AUTOMATION_ERROR",
        tabId: "session",
        code: "PLACE_BET_ERROR",
        message: String(err)
      });
    } finally {
      panelActionBusy[panel] = false;
    }
  }

  function handleCommand(rawMsg) {
    const cmd = typeof rawMsg === "string" ? JSON.parse(rawMsg) : rawMsg;
    if (!cmd || !cmd.command) return;

    const parsedPanel = Number(cmd.panel);
    const panel = (parsedPanel === 2 || parsedPanel === 3) ? parsedPanel : 1;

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

      case "CONFIGURE_GAME_UI": {
        configureGameUiPanel(
          panel,
          cmd.autoCashout,
          cmd.stake,
          cmd.profileHint,
          cmd.charDelayMs,
          cmd.ensureAutoBetOff
        );
        break;
      }

      case "PLACE_BET": {
        executeHumanizedPlaceBet(cmd, panel);
        break;
      }

      case "CASH_OUT": {
        if (!detectedGame && !isCrashGameFrame()) return;
        const cashoutBtn = queryFirst(panelKey(panel, "CashoutBtn"));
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
        configureGameUiPanel(
          panel,
          cmd.autoCashout,
          cmd.stake,
          cmd.profileHint,
          cmd.charDelayMs,
          cmd.enableAutoBet !== true
        );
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

      case "CHECK_PAGE_READY": {
        if (isIframe) return;
        emitPageReadyStatus();
        break;
      }

      case "INSPECT_POINT": {
        if (isIframe) return;
        const xNorm = Number(cmd.xNorm || 0);
        const yNorm = Number(cmd.yNorm || 0);
        const px = Math.max(0, Math.min(window.innerWidth - 1, Math.round((xNorm / 1000) * window.innerWidth)));
        const py = Math.max(0, Math.min(window.innerHeight - 1, Math.round((yNorm / 1000) * window.innerHeight)));
        const hit = document.elementFromPoint(px, py);
        const el = (hit && hit.closest)
          ? (hit.closest("a, button, input, select, [role='button'], [role='option'], [class*='game'], [class*='card'], [class*='item'], [class*='select'], [class*='dropdown'], li") || hit)
          : hit;
        if (el && el.nodeType === 1) {
          sendNative({
            type: "CALIBRATION_CAPTURED",
            tabId: "session",
            targetKey: String(cmd.calibrationTarget || "AVIATOR"),
            cssSelector: buildStableSelector(el),
            textMatch: extractElementLabel(el),
            xNorm: Math.max(0, Math.min(1000, xNorm)),
            yNorm: Math.max(0, Math.min(1000, yNorm)),
            timestamp: Date.now()
          });
        }
        break;
      }

      case "TYPE_SEARCH_QUERY": {
        if (isIframe) return;
        const query = String(cmd.textToType || "").trim();
        const useHumanPace = cmd.humanPace !== false;
        const charDelayMs = cmd.charDelayMs;

        const resolveInputFromNode = (node) => {
          if (!node || node.nodeType !== 1) return null;
          if ((node.tagName === "INPUT" || node.tagName === "TEXTAREA") && isElementVisible(node)) {
            return node;
          }
          const closestInput = node.closest && node.closest("input, textarea");
          if (closestInput && isElementVisible(closestInput)) return closestInput;
          const nestedInput = node.querySelector && node.querySelector("input, textarea");
          if (nestedInput && isElementVisible(nestedInput)) return nestedInput;
          return null;
        };

        const locateSearchInput = () => {
          const active = document.activeElement;
          if (active && (active.tagName === "INPUT" || active.tagName === "TEXTAREA") && isElementVisible(active)) {
            return active;
          }
          if (cmd.xNorm !== undefined && cmd.xNorm !== null && cmd.yNorm !== undefined && cmd.yNorm !== null) {
            const px = Math.max(0, Math.min(window.innerWidth - 1, Math.round((Number(cmd.xNorm) / 1000) * window.innerWidth)));
            const py = Math.max(0, Math.min(window.innerHeight - 1, Math.round((Number(cmd.yNorm) / 1000) * window.innerHeight)));
            const hit = document.elementFromPoint(px, py);
            const resolvedAtPoint = resolveInputFromNode(hit);
            if (resolvedAtPoint) return resolvedAtPoint;
          }
          if (cmd.cssSelector && typeof cmd.cssSelector === "string" && cmd.cssSelector.trim().length > 0) {
            try {
              const candidate = document.querySelector(cmd.cssSelector);
              const resolved = resolveInputFromNode(candidate);
              if (resolved) return resolved;
            } catch (_) {}
          }
          const byHeuristic = findSearchGamesInput();
          if (byHeuristic) return byHeuristic;
          return null;
        };

        const runHumanType = async (el) => {
          const rect = el.getBoundingClientRect();
          flashTargetReticle(
            rect.left + rect.width / 2,
            rect.top + rect.height / 2,
            rect,
            `Typing "${query}"`,
            "#10B981"
          );
          await typeTextHumanLike(el, query, useHumanPace, charDelayMs);
          sendNative({
            type: "FINGERPRINT_TAP_RESULT",
            tabId: "session",
            found: true,
            selector: `SEARCH_TYPED: ${query}`,
            timestamp: Date.now()
          });
        };

        if (query.length === 0) {
          sendNative({
            type: "FINGERPRINT_TAP_RESULT",
            tabId: "session",
            found: false,
            selector: "EMPTY_SEARCH_QUERY",
            timestamp: Date.now()
          });
          break;
        }

        (async () => {
          let inputEl = locateSearchInput();
          if (!inputEl) {
            let triggerEl = null;
            if (cmd.xNorm !== undefined && cmd.xNorm !== null && cmd.yNorm !== undefined && cmd.yNorm !== null) {
              const px = Math.max(0, Math.min(window.innerWidth - 1, Math.round((Number(cmd.xNorm) / 1000) * window.innerWidth)));
              const py = Math.max(0, Math.min(window.innerHeight - 1, Math.round((Number(cmd.yNorm) / 1000) * window.innerHeight)));
              triggerEl = document.elementFromPoint(px, py);
            }
            if (!triggerEl && cmd.cssSelector && typeof cmd.cssSelector === "string" && cmd.cssSelector.trim().length > 0) {
              try { triggerEl = document.querySelector(cmd.cssSelector); } catch (_) {}
            }
            if (triggerEl) {
              try { dispatchHumanClick(triggerEl); } catch (_) {}
            }
            await sleepMs(useHumanPace ? 750 : 120);
            inputEl = locateSearchInput();
          }

          if (inputEl) {
            await runHumanType(inputEl);
          } else {
            sendNative({
              type: "FINGERPRINT_TAP_RESULT",
              tabId: "session",
              found: false,
              selector: "SEARCH_INPUT_NOT_FOUND",
              timestamp: Date.now()
            });
          }
        })();
        break;
      }

      case "TAP_LEARNED_FINGERPRINT": {
        if (isIframe) return;
        let targetEl = null;
        let matchMethod = "";

        let fallbackPx = null;
        let fallbackPy = null;
        if (cmd.xNorm !== undefined && cmd.xNorm !== null && cmd.yNorm !== undefined && cmd.yNorm !== null) {
          fallbackPx = Math.max(0, Math.min(window.innerWidth - 1, Math.round((Number(cmd.xNorm) / 1000) * window.innerWidth)));
          fallbackPy = Math.max(0, Math.min(window.innerHeight - 1, Math.round((Number(cmd.yNorm) / 1000) * window.innerHeight)));
        }

        if (cmd.cssSelector && typeof cmd.cssSelector === "string" && cmd.cssSelector.trim().length > 0) {
          try {
            const direct = document.querySelector(cmd.cssSelector);
            if (direct && isElementVisible(direct)) {
              targetEl = direct;
              matchMethod = "CSS";
            }
          } catch (_) {}
        }
        if (!targetEl && cmd.textMatch && typeof cmd.textMatch === "string" && cmd.textMatch.trim().length > 0) {
          targetEl = findElementByFingerprint("", cmd.textMatch);
          if (targetEl) matchMethod = "LABEL";
        }
        if (!targetEl && fallbackPx !== null && fallbackPy !== null) {
          const hit = document.elementFromPoint(fallbackPx, fallbackPy);
          if (hit) {
            targetEl = hit.closest("a, button, input, select, [role='button'], [role='option'], [class*='game'], [class*='card'], [class*='item'], [class*='select'], [class*='dropdown'], li") || hit;
            matchMethod = "COORDS";
          }
        }

        if (targetEl) {
          try {
            targetEl.scrollIntoView({ behavior: "smooth", block: "center" });
          } catch (_) {}
          const rect = targetEl.getBoundingClientRect();
          const cx = rect.width > 0 ? (rect.left + rect.width / 2) : (fallbackPx || window.innerWidth / 2);
          const cy = rect.height > 0 ? (rect.top + rect.height / 2) : (fallbackPy || window.innerHeight / 2);
          flashTargetReticle(cx, cy, rect, cmd.textMatch || "Opening", "#10B981");
          setTimeout(() => {
            if (targetEl.tagName === "INPUT" || targetEl.tagName === "TEXTAREA") {
              try { targetEl.focus(); } catch (_) {}
            }
            dispatchHumanClick(targetEl);
            const label = extractElementLabel(targetEl) || cmd.textMatch || cmd.cssSelector || "";
            sendNative({
              type: "FINGERPRINT_TAP_RESULT",
              tabId: "session",
              found: true,
              selector: `${matchMethod}: ${label || buildStableSelector(targetEl)}`,
              timestamp: Date.now()
            });
          }, gaussianDelayMs(240, 460));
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

      case "AUTOFILL_LOGIN": {
        const fields = findVisibleLoginFields(document.activeElement);
        let filledCount = 0;
        if (fields.usernameInput && cmd.username !== undefined && cmd.username !== null) {
          applyLoginInputValue(fields.usernameInput, String(cmd.username));
          filledCount++;
        }
        if (fields.passwordInput && cmd.password !== undefined && cmd.password !== null) {
          applyLoginInputValue(fields.passwordInput, String(cmd.password));
          filledCount++;
        }
        sendNative({
          type: "FINGERPRINT_TAP_RESULT",
          tabId: "session",
          found: filledCount > 0,
          selector: "AUTOFILL_LOGIN",
          timestamp: Date.now()
        });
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
    const uniqueAttrs = ["data-testid", "data-game-id", "data-game", "data-id", "name", "placeholder"];
    for (const attr of uniqueAttrs) {
      const val = el.getAttribute && el.getAttribute(attr);
      if (val && val.length > 0 && val.length < 96) {
        const candidate = `${el.tagName.toLowerCase()}[${attr}="${val.replace(/"/g, '\\"')}"]`;
        try {
          if (document.querySelectorAll(candidate).length === 1) return candidate;
        } catch (_) {}
      }
    }
    const href = el.getAttribute && el.getAttribute("href");
    if (el.tagName === "A" && href && href.length < 120) {
      const candidate = `a[href="${href.replace(/"/g, '\\"')}"]`;
      try {
        if (document.querySelectorAll(candidate).length === 1) return candidate;
      } catch (_) {}
    }
    // Check unique child image alt or src filename (very reliable for Football.com game artwork tiles)
    const img = el.tagName === "IMG" ? el : (el.querySelector && el.querySelector("img"));
    if (img) {
      const alt = (img.getAttribute("alt") || "").trim();
      if (alt.length >= 3 && alt.length < 64) {
        const imgSel = `img[alt="${alt.replace(/"/g, '\\"')}"]`;
        try {
          if (document.querySelectorAll(imgSel).length === 1) return imgSel;
        } catch (_) {}
      }
      const src = (img.getAttribute("src") || "").trim();
      const filePart = src.split("?")[0].split("/").pop() || "";
      if (filePart.length >= 5 && filePart.length < 72 && /^[A-Za-z0-9._-]+$/.test(filePart)) {
        const imgSrcSel = `img[src*="${filePart}"]`;
        try {
          if (document.querySelectorAll(imgSrcSel).length === 1) return imgSrcSel;
        } catch (_) {}
      }
    }

    const parts = [];
    let current = el;
    let depth = 0;
    while (current && current.nodeType === 1 && depth < 5 && current !== document.body) {
      let part = current.tagName.toLowerCase();
      if (current.classList && current.classList.length > 0) {
        const safeClasses = Array.from(current.classList)
          .filter((c) => /^[A-Za-z][A-Za-z0-9_-]{1,32}$/.test(c))
          .slice(0, 2);
        if (safeClasses.length > 0) {
          part += "." + safeClasses.join(".");
        }
      }
      // Disambiguate identical sibling cards (e.g. Top 10 game tiles on Football.com) via :nth-of-type
      const parent = current.parentElement;
      if (parent) {
        const sameTagSiblings = Array.from(parent.children).filter((c) => c.tagName === current.tagName);
        if (sameTagSiblings.length > 1) {
          const idx = sameTagSiblings.indexOf(current) + 1;
          if (idx > 0) part += `:nth-of-type(${idx})`;
        }
      }
      parts.unshift(part);
      const candidate = parts.join(" > ");
      try {
        if (document.querySelectorAll(candidate).length === 1) return candidate;
      } catch (_) {}
      current = parent;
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
        detectedGameTitle: detectActiveGameTitle(true),
        timestamp: Date.now()
      });
      readTelemetryAndEmit(true);
    }
  }

  // --- Sportsbook Login Form Watcher & Credential Autofill (Zero Secret Logging) ---
  let lastLoginFocusEmitAt = 0;
  let lastLoginSubmitKey = "";
  let lastLoginSubmitAt = 0;
  let cachedTypedLogin = { username: "", password: "", domain: "", ts: 0 };

  function isLoginIdentifierInput(el) {
    if (!el || el.tagName !== "INPUT" || el.disabled || el.readOnly) return false;
    if (!isElementVisible(el)) return false;
    const type = String(el.type || "text").toLowerCase();
    if (!["text", "tel", "email", "number", ""].includes(type)) return false;
    const meta = [
      el.name || "",
      el.id || "",
      el.placeholder || "",
      el.getAttribute("aria-label") || "",
      el.getAttribute("autocomplete") || ""
    ].join(" ").toLowerCase();
    if (/(search|filter|stake|bet\s*amount|cashout|odds|promo|coupon|otp|code)/.test(meta)) {
      return false;
    }
    return true;
  }

  function isStrongLoginIdentifierInput(el) {
    if (!isLoginIdentifierInput(el)) return false;
    const type = String(el.type || "").toLowerCase();
    if (type === "tel" || type === "email") return true;
    const meta = [
      el.name || "",
      el.id || "",
      el.placeholder || "",
      el.getAttribute("aria-label") || "",
      el.getAttribute("autocomplete") || ""
    ].join(" ").toLowerCase();
    if (/(user|phone|mobile|tel|email|account|login|identifier)/.test(meta)) return true;
    const inAuthScope = Boolean(el.closest && el.closest('form, [class*="login"], [class*="auth"], [class*="signin"], [class*="modal"], [class*="dialog"], [role="dialog"]'));
    const path = (window.location.pathname || "").toLowerCase();
    const isAuthPath = /(login|signin|sign-in|auth|account)/.test(path);
    return inAuthScope && isAuthPath;
  }

  function findVisibleLoginFields(preferredEl) {
    const pwInputs = Array.from(document.querySelectorAll('input[type="password"]'))
      .filter((el) => !el.disabled && isElementVisible(el));
    if (pwInputs.length === 0) {
      // Support 2-step sportsbook logins (e.g. phone/email first -> Next -> password)
      const step1Candidate = (preferredEl && isStrongLoginIdentifierInput(preferredEl))
        ? preferredEl
        : Array.from(document.querySelectorAll("input")).find((el) => isStrongLoginIdentifierInput(el)) || null;
      return {
        usernameInput: step1Candidate,
        passwordInput: null,
        isAuthStep1: Boolean(step1Candidate)
      };
    }
    const preferredPw = preferredEl && preferredEl.tagName === "INPUT" &&
      String(preferredEl.type || "").toLowerCase() === "password" &&
      pwInputs.includes(preferredEl)
      ? preferredEl
      : null;
    const preferredScope = preferredEl && preferredEl.closest
      ? preferredEl.closest('form, [class*="login"], [class*="auth"], [class*="signin"], [class*="modal"], [class*="dialog"], [role="dialog"]')
      : null;
    const passwordInput = preferredPw ||
      (preferredScope && pwInputs.find((pw) => preferredScope.contains(pw))) ||
      pwInputs[0];

    const scope = (passwordInput.closest && passwordInput.closest('form, [class*="login"], [class*="auth"], [class*="signin"], [class*="modal"], [class*="dialog"], [role="dialog"]')) ||
      document.body;
    const allInputs = Array.from((scope || document).querySelectorAll("input"))
      .filter((el) => isElementVisible(el));
    const pwIdx = allInputs.indexOf(passwordInput);
    const precedingCandidates = (pwIdx > 0 ? allInputs.slice(0, pwIdx) : allInputs)
      .filter((el) => el !== passwordInput && isLoginIdentifierInput(el));

    const scored = precedingCandidates.map((el, idx) => {
      const meta = [
        el.name || "",
        el.id || "",
        el.placeholder || "",
        el.getAttribute("aria-label") || "",
        el.getAttribute("autocomplete") || ""
      ].join(" ").toLowerCase();
      let score = idx; // closer to password field scores higher
      if (/(user|phone|mobile|tel|email|account|login|identifier)/.test(meta)) {
        score += 100;
      }
      if (["tel", "email", "text"].includes(String(el.type || "").toLowerCase())) {
        score += 10;
      }
      return { el, score };
    });
    scored.sort((a, b) => b.score - a.score);
    return {
      usernameInput: scored.length > 0 ? scored[0].el : null,
      passwordInput,
      isAuthStep1: false
    };
  }

  function applyLoginInputValue(inputEl, valueStr) {
    if (!inputEl) return;
    try { inputEl.focus(); } catch (_) {}
    setNativeInputVal(inputEl, valueStr);
    try {
      inputEl.dispatchEvent(new Event("input", { bubbles: true, cancelable: true }));
      inputEl.dispatchEvent(new Event("change", { bubbles: true }));
      inputEl.dispatchEvent(new Event("blur", { bubbles: true }));
    } catch (_) {}
  }

  function emitLoginSubmittedIfReady(preferredEl) {
    const now = Date.now();
    const fields = findVisibleLoginFields(preferredEl);
    let username = fields.usernameInput ? String(fields.usernameInput.value || "").trim() : "";
    let password = fields.passwordInput ? String(fields.passwordInput.value || "") : "";
    if ((!username || !password) && now - cachedTypedLogin.ts <= 120000 &&
      cachedTypedLogin.domain === (window.location.hostname || "")) {
      username = username || cachedTypedLogin.username;
      password = password || cachedTypedLogin.password;
    }
    if (!username || !password || password.length < 2) return;
    const dedupKey = `${window.location.hostname || ""}|${username}`;
    if (dedupKey === lastLoginSubmitKey && now - lastLoginSubmitAt < 2500) return;
    lastLoginSubmitKey = dedupKey;
    lastLoginSubmitAt = now;
    sendNative({
      type: "LOGIN_FORM_SUBMITTED",
      tabId: "session",
      domain: window.location.hostname || "",
      pageUrl: window.location.href || "",
      username: username,
      password: password,
      timestamp: now
    });
  }

  function installLoginFormWatchers() {
    const notifyLoginFieldInteraction = (target) => {
      if (!target || target.tagName !== "INPUT") return;
      const fields = findVisibleLoginFields(target);
      if (!fields.passwordInput && !fields.isAuthStep1) return;
      if (target !== fields.passwordInput && target !== fields.usernameInput) return;
      const now = Date.now();
      if (now - lastLoginFocusEmitAt < 900) return;
      lastLoginFocusEmitAt = now;
      sendNative({
        type: "LOGIN_FORM_FOCUSED",
        tabId: "session",
        domain: window.location.hostname || "",
        pageUrl: window.location.href || "",
        fieldKind: target === fields.passwordInput ? "password" : "username",
        currentUsername: fields.usernameInput ? String(fields.usernameInput.value || "").trim() : "",
        timestamp: now
      });
    };

    document.addEventListener("focusin", (ev) => {
      notifyLoginFieldInteraction(ev.target);
    }, true);

    const captureTypedLogin = (ev) => {
      const target = ev.target;
      if (!target || target.tagName !== "INPUT") return;
      const fields = findVisibleLoginFields(target);
      if (!fields.passwordInput && !fields.isAuthStep1) return;
      const u = fields.usernameInput ? String(fields.usernameInput.value || "").trim() : "";
      const p = fields.passwordInput ? String(fields.passwordInput.value || "") : "";
      const sameHost = cachedTypedLogin.domain === (window.location.hostname || "");
      if (u || p) {
        cachedTypedLogin = {
          username: u || (sameHost ? cachedTypedLogin.username : ""),
          password: p || (sameHost ? cachedTypedLogin.password : ""),
          domain: window.location.hostname || "",
          ts: Date.now()
        };
      }
    };
    document.addEventListener("input", captureTypedLogin, true);
    document.addEventListener("change", captureTypedLogin, true);

    document.addEventListener("submit", (ev) => {
      emitLoginSubmittedIfReady(ev.target);
    }, true);

    document.addEventListener("click", (ev) => {
      if (ev.target && ev.target.tagName === "INPUT") {
        notifyLoginFieldInteraction(ev.target);
      }
      const clickable = ev.target && ev.target.closest
        ? ev.target.closest('button, input[type="submit"], a[role="button"], [role="button"]')
        : null;
      if (!clickable) return;
      const label = (clickable.innerText || clickable.value || clickable.getAttribute("aria-label") || "")
        .replace(/\s+/g, " ")
        .trim()
        .toLowerCase();
      const isSubmitBtn = clickable.type === "submit" ||
        /^(log\s*in|login|sign\s*in|submit|enter|continue|next)$/i.test(label);
      if (!isSubmitBtn) return;
      const fields = findVisibleLoginFields(clickable);
      if (fields.isAuthStep1 && fields.usernameInput) {
        const u = String(fields.usernameInput.value || "").trim();
        if (u) {
          cachedTypedLogin = {
            username: u,
            password: cachedTypedLogin.domain === (window.location.hostname || "") ? cachedTypedLogin.password : "",
            domain: window.location.hostname || "",
            ts: Date.now()
          };
        }
      }
      if (fields.passwordInput) {
        emitLoginSubmittedIfReady(clickable);
      }
    }, true);
  }

  function isInteractiveKeepAliveTarget(el) {
    if (!el || !el.closest) return true;
    const tag = (el.tagName || "").toUpperCase();
    if (tag === "BUTTON" || tag === "INPUT" || tag === "SELECT" || tag === "TEXTAREA" || tag === "A") {
      return true;
    }
    return Boolean(
      el.closest("button, input, select, textarea, a, [role='button'], [role='switch'], [role='tab'], .bet-control, app-bet-control")
    );
  }

  function installKeepAliveWatchers() {
    const recordUserActivity = (ev) => {
      if (ev && ev.isTrusted) {
        lastRealUserTouchTs = Date.now();
      }
    };
    document.addEventListener("pointerdown", recordUserActivity, { capture: true, passive: true });
    document.addEventListener("touchstart", recordUserActivity, { capture: true, passive: true });
    document.addEventListener("mousedown", recordUserActivity, { capture: true, passive: true });
    document.addEventListener("keydown", recordUserActivity, { capture: true, passive: true });
  }

  function findSafeScrollTarget() {
    try {
      const se = document.scrollingElement || document.documentElement;
      if (se && se.scrollHeight > se.clientHeight + 24) {
        return { kind: "window", el: window, initialTop: window.scrollY || se.scrollTop || 0, maxTop: se.scrollHeight - se.clientHeight };
      }
      const candidates = document.querySelectorAll("main, [class*='scroll'], [class*='content'], [class*='game-wrap'], [class*='container'], body");
      let best = null;
      for (const el of candidates) {
        if (!isElementVisible(el)) continue;
        if (el.scrollHeight <= el.clientHeight + 24) continue;
        if (el.closest("input, select, textarea, [role='dialog']")) continue;
        const r = el.getBoundingClientRect();
        if (r.height < 180 || r.width < 180) continue;
        if (!best || el.scrollHeight > best.scrollHeight) best = el;
      }
      if (best) {
        return { kind: "element", el: best, initialTop: best.scrollTop || 0, maxTop: best.scrollHeight - best.clientHeight };
      }
    } catch (_) {}
    return null;
  }

  function runUniversalKeepAliveIfIdle() {
    if (document.hidden) return;
    const inGame = detectedGame || isCrashGameFrame();
    if (!inGame) return;
    const now = Date.now();
    // Pause keep-alive while the user is actively interacting, on a login screen, or when an alert modal is shown
    if (now - lastRealUserTouchTs < 18000) return;
    if (now - lastKeepAliveTs < nextKeepAliveDelayMs) return;
    if (detectAbnormalGameOverlay() || detectConnectionOverlay()) return;
    try {
      const loginFields = findVisibleLoginFields(null);
      if (loginFields && loginFields.passwordInput) return;
    } catch (_) {}

    lastKeepAliveTs = now;
    nextKeepAliveDelayMs = 22000 + Math.floor(Math.random() * 8000);

    try {
      // 1. Safe gentle scroll-and-return (zero .focus(), zero input edits, zero keyboard popup)
      const scrollTarget = findSafeScrollTarget();
      if (scrollTarget) {
        const delta = 18 + Math.floor(Math.random() * 9); // 18..26px
        const initialTop = scrollTarget.initialTop;
        const nextTop = initialTop + delta <= scrollTarget.maxTop
          ? initialTop + delta
          : Math.max(0, initialTop - delta);
        if (Math.abs(nextTop - initialTop) >= 4) {
          if (scrollTarget.kind === "window") {
            window.scrollTo({ top: nextTop, behavior: "smooth" });
            setTimeout(() => {
              if (Date.now() - lastRealUserTouchTs >= 1000) {
                window.scrollTo({ top: initialTop, behavior: "smooth" });
              }
            }, 520);
          } else {
            const container = scrollTarget.el;
            container.scrollTo({ top: nextTop, behavior: "smooth" });
            setTimeout(() => {
              if (Date.now() - lastRealUserTouchTs >= 1000) {
                container.scrollTo({ top: initialTop, behavior: "smooth" });
              }
            }, 520);
          }
        }
      }

      // 2. Subtle passive pointer/mouse move on a neutral non-interactive stage point (NO TouchEvent!)
      const vw = window.innerWidth || 360;
      const vh = window.innerHeight || 720;
      const candidates = [
        [Math.round(vw * 0.12), Math.round(vh * 0.30)],
        [Math.round(vw * 0.88), Math.round(vh * 0.30)],
        [Math.round(vw * 0.50), Math.round(vh * 0.24)]
      ];
      let target = null;
      let cx = candidates[0][0];
      let cy = candidates[0][1];
      for (const [px, py] of candidates) {
        const hit = document.elementFromPoint(px, py);
        if (hit && !isInteractiveKeepAliveTarget(hit)) {
          target = hit;
          cx = px;
          cy = py;
          break;
        }
      }
      if (!target) {
        const canvas = document.querySelector("canvas");
        if (canvas && !isInteractiveKeepAliveTarget(canvas)) {
          const r = canvas.getBoundingClientRect();
          cx = Math.round(r.left + Math.max(8, r.width * 0.15));
          cy = Math.round(r.top + Math.max(8, r.height * 0.20));
          target = canvas;
        }
      }
      if (!target) return;

      const jitterX = cx + Math.floor(Math.random() * 6) - 3;
      const jitterY = cy + Math.floor(Math.random() * 6) - 3;
      const moveOpts = { bubbles: true, cancelable: false, view: window, clientX: jitterX, clientY: jitterY };
      target.dispatchEvent(new PointerEvent("pointermove", moveOpts));
      target.dispatchEvent(new MouseEvent("mousemove", moveOpts));
    } catch (_) {}
  }

  // --- Stale-Connection Auto-Recovery Watchdog ---
  // Detects "Connection..." overlays persisting > 8s or frozen live multipliers > 20s
  // inside verified game frames and asks Kotlin MultiTabOrchestrator to reconcile & reload this tab only.
  const STALE_AUTO_RELOAD_ENABLED = false;
  const STALE_OVERLAY_THRESHOLD_MS = 8000;
  const STALE_FREEZE_THRESHOLD_MS = 20000;
  const STALE_EMIT_COOLDOWN_MS = 15000;
  let connectionOverlaySinceTs = 0;
  let lastLiveStreamSig = "";
  let lastLiveStreamChangeTs = 0;
  let lastStaleEmitTs = 0;

  function updateStaleWatchdogState(inGame, isReconnecting, phase, multVal, history, nowTs) {
    if (!inGame) {
      connectionOverlaySinceTs = 0;
      lastLiveStreamChangeTs = 0;
      lastLiveStreamSig = "";
      return;
    }
    if (isReconnecting) {
      if (connectionOverlaySinceTs === 0) connectionOverlaySinceTs = nowTs;
    } else {
      connectionOverlaySinceTs = 0;
    }
    const sig = `${phase}|${multVal}|${(history || []).slice(0, 3).join(",")}`;
    if (sig !== lastLiveStreamSig || lastLiveStreamChangeTs === 0) {
      lastLiveStreamSig = sig;
      lastLiveStreamChangeTs = nowTs;
    }
  }

  function checkStaleConnectionWatchdog() {
    if (!STALE_AUTO_RELOAD_ENABLED) return;
    if (!nativePort) return;
    const inGame = detectedGame || isCrashGameFrame();
    if (!inGame) return;
    const now = Date.now();
    const isReconnecting = detectConnectionOverlay();
    if (isReconnecting) {
      if (connectionOverlaySinceTs === 0) connectionOverlaySinceTs = now;
      const overlayDur = now - connectionOverlaySinceTs;
      if (overlayDur >= STALE_OVERLAY_THRESHOLD_MS && now - lastStaleEmitTs >= STALE_EMIT_COOLDOWN_MS) {
        lastStaleEmitTs = now;
        sendNative({
          type: "STALE_CONNECTION_DETECTED",
          tabId: "session",
          reason: "CONNECTION_OVERLAY",
          durationMs: overlayDur,
          frameUrl: window.location.href,
          isIframe: isIframe,
          timestamp: now
        });
      }
      return;
    }
    connectionOverlaySinceTs = 0;

    if (lastLiveStreamChangeTs > 0 && document.readyState === "complete") {
      const frozenDur = now - lastLiveStreamChangeTs;
      if (frozenDur >= STALE_FREEZE_THRESHOLD_MS && now - lastStaleEmitTs >= STALE_EMIT_COOLDOWN_MS) {
        lastStaleEmitTs = now;
        sendNative({
          type: "STALE_CONNECTION_DETECTED",
          tabId: "session",
          reason: "MULTIPLIER_FROZEN",
          durationMs: frozenDur,
          frameUrl: window.location.href,
          isIframe: isIframe,
          timestamp: now
        });
      }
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
      checkStaleConnectionWatchdog();
      runUniversalKeepAliveIfIdle();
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
  installLoginFormWatchers();
  installKeepAliveWatchers();
  startDomObserver();
})();
