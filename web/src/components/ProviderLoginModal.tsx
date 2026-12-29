import { useCallback, useEffect, useId, useRef, useState } from 'react';
import {
  CheckCircle2,
  ChevronDown,
  ChevronUp,
  ClipboardPaste,
  CornerDownLeft,
  Delete,
  Hand,
  Keyboard,
  Loader2,
  Maximize2,
  Minimize2,
  MousePointerClick,
  RefreshCw,
  Scan,
  ShieldAlert,
  X,
} from 'lucide-react';
import type RFBType from '@novnc/novnc';

import {
  PolicyValidationError,
  closeLoginSession,
  fetchLoginSessionStatus,
  startLoginSession,
} from '../api/workerFleet';

type ModalPhase =
  | 'REQUESTING'
  | 'STARTING'
  | 'CONNECTING'
  | 'CONNECTED'
  | 'DISCONNECTED'
  | 'CLOSING'
  | 'CONFLICT'
  | 'ERROR';

type ViewMode = 'fit' | 'pan' | 'click';

function formatCountdown(msRemaining: number): string {
  const sec = Math.max(0, Math.ceil(msRemaining / 1000));
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
}

function charToKeysym(ch: string): number {
  const code = ch.codePointAt(0);
  if (code === undefined) return 0;
  if (ch === '\n' || ch === '\r') return 0xff0d;
  if (ch === '\t') return 0xff09;
  if (code >= 0x20 && code <= 0x7e) return code;
  if (code >= 0xa0 && code <= 0xff) return code;
  // X11 Unicode keysym convention
  return 0x01000000 | code;
}

export function ProviderLoginModal({
  provider,
  workerId,
  onClose,
}: {
  provider: string;
  workerId?: string;
  onClose: (note?: string) => void;
}) {
  const titleId = useId();
  const pasteInputId = useId();
  const dialogRef = useRef<HTMLDialogElement | null>(null);
  const containerRef = useRef<HTMLDivElement | null>(null);
  const rfbRef = useRef<RFBType | null>(null);
  const wsUrlRef = useRef<string | null>(null);
  const closedRef = useRef(false);

  const [phase, setPhase] = useState<ModalPhase>('REQUESTING');
  const [message, setMessage] = useState('Requesting isolated login browser...');
  const [expiresAtMs, setExpiresAtMs] = useState<number | null>(null);
  const [nowMs, setNowMs] = useState(() => Date.now());
  const [pasteText, setPasteText] = useState('');
  const [conflictDetail, setConflictDetail] = useState<string | null>(null);
  const [viewMode, setViewMode] = useState<ViewMode>('fit');
  const viewModeRef = useRef<ViewMode>('fit');
  const [toolsOpen, setToolsOpen] = useState(false);
  const [isFullscreen, setIsFullscreen] = useState(false);

  const applyViewMode = useCallback((rfb: RFBType | null, mode: ViewMode) => {
    if (!rfb) return;
    if (mode === 'fit') {
      rfb.scaleViewport = true;
      rfb.clipViewport = false;
      rfb.dragViewport = false;
    } else if (mode === 'pan') {
      rfb.scaleViewport = false;
      rfb.clipViewport = true;
      rfb.dragViewport = true;
    } else {
      rfb.scaleViewport = false;
      rfb.clipViewport = false;
      rfb.dragViewport = false;
    }
  }, []);

  const handleSetViewMode = useCallback(
    (mode: ViewMode) => {
      viewModeRef.current = mode;
      setViewMode(mode);
      applyViewMode(rfbRef.current, mode);
    },
    [applyViewMode]
  );

  const disconnectRfb = useCallback(() => {
    const rfb = rfbRef.current;
    rfbRef.current = null;
    if (rfb) {
      try {
        rfb.disconnect();
      } catch {
        // Ignore disconnect race during unmount
      }
    }
  }, []);

  const connectRfb = useCallback(
    async (wsUrl: string) => {
      if (!containerRef.current || closedRef.current) return;
      disconnectRfb();
      setPhase('CONNECTING');
      setMessage('Connecting secure VNC stream...');
      try {
        const mod = await import('@novnc/novnc');
        const RFB = mod.default;
        if (!containerRef.current || closedRef.current) return;
        const rfb = new RFB(containerRef.current, wsUrl);
        rfb.resizeSession = false;
        rfb.qualityLevel = 5;
        rfb.compressionLevel = 5;
        applyViewMode(rfb, viewModeRef.current);

        rfb.addEventListener('connect', () => {
          if (closedRef.current) return;
          setPhase('CONNECTED');
          setMessage('Live browser ready. Use Pan for zoomed tap control, or rotate sideways for full width.');
        });
        rfb.addEventListener('disconnect', (evt: Event) => {
          if (closedRef.current) return;
          const clean = Boolean((evt as CustomEvent<{ clean?: boolean }>).detail?.clean);
          setPhase('DISCONNECTED');
          setMessage(
            clean
              ? 'Stream disconnected cleanly.'
              : 'Stream disconnected. Tap Reconnect or Done to resume.'
          );
        });
        rfb.addEventListener('securityfailure', () => {
          if (closedRef.current) return;
          setPhase('ERROR');
          setMessage('VNC authentication failed or token expired.');
        });

        rfbRef.current = rfb;
      } catch (err) {
        setPhase('ERROR');
        setMessage(err instanceof Error ? err.message : 'Failed to initialize noVNC client.');
      }
    },
    [applyViewMode, disconnectRfb]
  );

  const beginSession = useCallback(
    async (forcePause = false) => {
      setConflictDetail(null);
      setPhase('REQUESTING');
      setMessage('Requesting isolated login browser...');
      try {
        const started = await startLoginSession(provider, {
          force_pause: forcePause,
          worker_id: workerId || undefined,
        });
        if (closedRef.current) {
          void closeLoginSession(provider).catch(() => {});
          return;
        }
        // Keep one-time WS URL strictly in memory ref (never localStorage or URL history).
        wsUrlRef.current = started.ws_url;
        setExpiresAtMs(Date.parse(started.expires_at));
        setPhase('STARTING');
        setMessage('Waiting for VPS worker to launch Chromium login display...');

        const deadline = Date.now() + 90_000;
        while (!closedRef.current && Date.now() < deadline) {
          const statusRes = await fetchLoginSessionStatus(provider);
          const session = statusRes.session;
          if (!session || session.session_id !== started.session_id) {
            await new Promise((r) => setTimeout(r, 1000));
            continue;
          }
          if (session.status === 'READY' || session.status === 'ACTIVE') {
            if (wsUrlRef.current) {
              await connectRfb(wsUrlRef.current);
            }
            return;
          }
          if (session.status === 'FAILED' || session.status === 'EXPIRED' || session.status === 'CLOSED') {
            setPhase('ERROR');
            setMessage(session.status_note || `Login session ${session.status.toLowerCase()}.`);
            wsUrlRef.current = null;
            return;
          }
          await new Promise((r) => setTimeout(r, 1000));
        }
        if (!closedRef.current) {
          setPhase('ERROR');
          setMessage('Timed out waiting for worker login display to become ready.');
        }
      } catch (err) {
        if (closedRef.current) return;
        if (err instanceof PolicyValidationError && err.status === 409) {
          setPhase('CONFLICT');
          setConflictDetail(err.message);
          setMessage(err.message);
          return;
        }
        setPhase('ERROR');
        setMessage(err instanceof Error ? err.message : 'Could not start login session.');
      }
    },
    [connectRfb, provider, workerId]
  );

  const handleDoneAndClose = useCallback(async () => {
    if (closedRef.current) return;
    closedRef.current = true;
    setPhase('CLOSING');
    setMessage('Saving cookies and resuming worker browser...');
    if (document.fullscreenElement) {
      await document.exitFullscreen().catch(() => {});
    }
    disconnectRfb();
    wsUrlRef.current = null;
    try {
      await closeLoginSession(provider);
    } catch {
      // Best-effort close; worker idle timeout also cleans up safely.
    }
    const dlg = dialogRef.current;
    if (dlg && dlg.open) {
      dlg.close();
    }
    onClose(`Login session closed for ${provider}; worker resuming.`);
  }, [disconnectRfb, onClose, provider]);

  useEffect(() => {
    const dlg = dialogRef.current;
    if (dlg && !dlg.open) {
      dlg.showModal();
    }
    void beginSession(false);

    const onFsChange = () => setIsFullscreen(Boolean(document.fullscreenElement));
    document.addEventListener('fullscreenchange', onFsChange);

    return () => {
      document.removeEventListener('fullscreenchange', onFsChange);
      closedRef.current = true;
      disconnectRfb();
      wsUrlRef.current = null;
    };
  }, [beginSession, disconnectRfb]);

  useEffect(() => {
    if (!expiresAtMs) return;
    const id = window.setInterval(() => setNowMs(Date.now()), 1000);
    return () => window.clearInterval(id);
  }, [expiresAtMs]);

  const toggleFullscreen = async () => {
    const dlg = dialogRef.current;
    if (!dlg) return;
    try {
      if (document.fullscreenElement) {
        await document.exitFullscreen();
      } else if (dlg.requestFullscreen) {
        await dlg.requestFullscreen();
      }
    } catch {
      // Ignore fullscreen denial on browsers without support
    }
  };

  const handleQuickKey = (keysym: number, code: string) => {
    if (!rfbRef.current) return;
    rfbRef.current.sendKey(keysym, code, true);
    rfbRef.current.sendKey(keysym, code, false);
    rfbRef.current.focus();
  };

  const handleCtrlKey = (keysym: number, code: string) => {
    if (!rfbRef.current) return;
    rfbRef.current.sendKey(0xffe3, 'ControlLeft', true);
    rfbRef.current.sendKey(keysym, code, true);
    rfbRef.current.sendKey(keysym, code, false);
    rfbRef.current.sendKey(0xffe3, 'ControlLeft', false);
    rfbRef.current.focus();
  };

  const handlePasteAndInsert = () => {
    if (!pasteText || !rfbRef.current) return;
    rfbRef.current.clipboardPasteFrom(pasteText);
    // Give X11 clipboard a tick to propagate, then press Ctrl+V into the focused field
    window.setTimeout(() => {
      handleCtrlKey(0x0076, 'KeyV');
    }, 80);
    setPasteText('');
  };

  const handleDirectType = () => {
    const rfb = rfbRef.current;
    if (!pasteText || !rfb) return;
    for (const ch of pasteText) {
      const sym = charToKeysym(ch);
      if (sym) {
        rfb.sendKey(sym, '', true);
        rfb.sendKey(sym, '', false);
      }
    }
    rfb.focus();
    setPasteText('');
  };

  const remainingMs = expiresAtMs ? expiresAtMs - nowMs : null;

  return (
    <dialog
      ref={dialogRef}
      aria-labelledby={titleId}
      onCancel={(e) => {
        e.preventDefault();
        void handleDoneAndClose();
      }}
      className="m-auto h-[100dvh] w-screen max-w-none overflow-hidden rounded-none border-0 bg-black p-0 text-slate-100 shadow-2xl open:flex open:flex-col sm:h-[96dvh] sm:w-[98vw] sm:max-w-[1440px] sm:rounded-2xl sm:border sm:border-slate-700"
    >
      {/* Compact single-row header */}
      <div className="flex shrink-0 items-center justify-between gap-2 border-b border-slate-800 bg-surface px-2.5 py-2 sm:px-4">
        <div className="flex min-w-0 items-center gap-1.5 sm:gap-2">
          <span
            title={phase}
            className={`h-2.5 w-2.5 shrink-0 rounded-full ${
              phase === 'CONNECTED'
                ? 'bg-emerald-400'
                : phase === 'ERROR' || phase === 'CONFLICT'
                  ? 'bg-red-400'
                  : 'animate-pulse bg-amber-400'
            }`}
          />
          <h1 id={titleId} className="truncate text-xs font-bold uppercase tracking-wide text-white sm:text-sm">
            {provider}
          </h1>
          {remainingMs !== null && (
            <span className="rounded border border-slate-700 bg-obsidian px-1.5 py-0.5 font-mono text-[10px] text-slate-300">
              {formatCountdown(remainingMs)}
            </span>
          )}
        </div>

        <div className="flex shrink-0 items-center gap-1.5">
          {wsUrlRef.current && (phase === 'DISCONNECTED' || phase === 'ERROR') && (
            <button
              type="button"
              onClick={() => wsUrlRef.current && void connectRfb(wsUrlRef.current)}
              className="inline-flex items-center gap-1 rounded-lg border border-slate-700 px-2 py-1.5 text-[11px] font-semibold text-slate-200 hover:bg-slate-800"
            >
              <RefreshCw className="h-3.5 w-3.5" />
              <span className="hidden sm:inline">Reconnect</span>
            </button>
          )}
          <button
            type="button"
            aria-label={isFullscreen ? 'Exit fullscreen' : 'Enter fullscreen'}
            title={isFullscreen ? 'Exit fullscreen' : 'Fullscreen'}
            onClick={() => void toggleFullscreen()}
            className="rounded-lg border border-slate-700 p-1.5 text-slate-300 hover:bg-slate-800 hover:text-white"
          >
            {isFullscreen ? <Minimize2 className="h-3.5 w-3.5" /> : <Maximize2 className="h-3.5 w-3.5" />}
          </button>
          <button
            type="button"
            onClick={() => void handleDoneAndClose()}
            className="inline-flex items-center gap-1 rounded-lg bg-emerald-600 px-2.5 py-1.5 text-[11px] font-semibold text-white hover:bg-emerald-500 sm:px-3 sm:text-xs"
          >
            <CheckCircle2 className="h-3.5 w-3.5" />
            <span>Save &amp; Resume</span>
          </button>
          <button
            type="button"
            aria-label="Close login modal"
            onClick={() => void handleDoneAndClose()}
            className="rounded-lg p-1.5 text-slate-400 hover:bg-slate-800 hover:text-white"
          >
            <X className="h-4 w-4" />
          </button>
        </div>
      </div>

      {/* Main full-bleed VNC viewport */}
      <div className="relative min-h-0 flex-1 overflow-auto bg-[#111827] touch-auto">
        <div
          ref={containerRef}
          className={`h-full w-full ${viewMode === 'pan' ? 'cursor-grab active:cursor-grabbing' : ''}`}
        />

        {phase !== 'CONNECTED' && (
          <div className="pointer-events-auto absolute inset-0 flex flex-col items-center justify-center gap-3 bg-obsidian/92 p-6 text-center">
            {phase === 'CONFLICT' ? (
              <>
                <ShieldAlert className="h-8 w-8 text-amber-400" />
                <p className="max-w-md text-xs text-slate-200">{conflictDetail}</p>
                <div className="flex flex-wrap justify-center gap-2">
                  <button
                    type="button"
                    onClick={() => void beginSession(true)}
                    className="rounded-xl bg-amber-600 px-3.5 py-2 text-xs font-semibold text-white hover:bg-amber-500"
                  >
                    Force Pause &amp; Open Login
                  </button>
                  <button
                    type="button"
                    onClick={() => void handleDoneAndClose()}
                    className="rounded-xl border border-slate-700 px-3.5 py-2 text-xs font-semibold text-slate-200 hover:bg-slate-800"
                  >
                    Cancel
                  </button>
                </div>
              </>
            ) : phase === 'ERROR' ? (
              <>
                <ShieldAlert className="h-8 w-8 text-red-400" />
                <p className="max-w-md text-xs text-red-200">{message}</p>
                <button
                  type="button"
                  onClick={() => void beginSession(false)}
                  className="inline-flex items-center gap-1.5 rounded-xl bg-emerald-600 px-3.5 py-2 text-xs font-semibold text-white hover:bg-emerald-500"
                >
                  <RefreshCw className="h-3.5 w-3.5" />
                  Retry
                </button>
              </>
            ) : (
              <>
                <Loader2 className="h-7 w-7 animate-spin text-emerald-400" />
                <p className="text-xs text-slate-300">{message}</p>
              </>
            )}
          </div>
        )}
      </div>

      {/* Compact mobile control bar (Fit / Pan / Click + expandable Paste/Type & Keys) */}
      <div className="shrink-0 border-t border-slate-800 bg-surface">
        {toolsOpen && (
          <div className="space-y-2 border-b border-slate-800/80 px-2.5 py-2.5 sm:px-4">
            <div className="flex flex-wrap items-center gap-1.5">
              <label htmlFor={pasteInputId} className="sr-only">
                Type or paste text, password, or SMS OTP into remote browser
              </label>
              <input
                id={pasteInputId}
                type="text"
                autoComplete="off"
                autoCorrect="off"
                autoCapitalize="none"
                spellCheck={false}
                placeholder="Type or paste email / password / OTP..."
                value={pasteText}
                onChange={(e) => setPasteText(e.target.value)}
                className="min-w-[160px] flex-1 rounded-lg border border-slate-700 bg-obsidian px-2.5 py-1.5 text-xs text-white outline-none focus:border-emerald-500"
              />
              <button
                type="button"
                disabled={!pasteText || phase !== 'CONNECTED'}
                onClick={handleDirectType}
                className="inline-flex shrink-0 items-center gap-1 rounded-lg bg-emerald-600/90 px-2.5 py-1.5 text-[11px] font-semibold text-white hover:bg-emerald-500 disabled:opacity-40"
              >
                <Keyboard className="h-3.5 w-3.5" />
                Type
              </button>
              <button
                type="button"
                disabled={!pasteText || phase !== 'CONNECTED'}
                onClick={handlePasteAndInsert}
                className="inline-flex shrink-0 items-center gap-1 rounded-lg border border-sky-500/40 bg-sky-950/40 px-2.5 py-1.5 text-[11px] font-semibold text-sky-200 hover:bg-sky-900/50 disabled:opacity-40"
              >
                <ClipboardPaste className="h-3.5 w-3.5" />
                Paste
              </button>
            </div>

            <div className="flex flex-wrap items-center gap-1.5">
              <button
                type="button"
                disabled={phase !== 'CONNECTED'}
                onClick={() => handleQuickKey(0xff1b, 'Escape')}
                className="rounded-lg border border-slate-700 bg-obsidian px-2.5 py-1.5 text-[11px] font-semibold text-slate-200 hover:bg-slate-800 disabled:opacity-40"
              >
                Esc
              </button>
              <button
                type="button"
                disabled={phase !== 'CONNECTED'}
                onClick={() => handleCtrlKey(0x0061, 'KeyA')}
                className="rounded-lg border border-slate-700 bg-obsidian px-2.5 py-1.5 text-[11px] font-semibold text-slate-200 hover:bg-slate-800 disabled:opacity-40"
              >
                Ctrl+A
              </button>
              <button
                type="button"
                disabled={phase !== 'CONNECTED'}
                onClick={() => handleCtrlKey(0x0076, 'KeyV')}
                className="rounded-lg border border-slate-700 bg-obsidian px-2.5 py-1.5 text-[11px] font-semibold text-slate-200 hover:bg-slate-800 disabled:opacity-40"
              >
                Ctrl+V
              </button>
              <button
                type="button"
                disabled={phase !== 'CONNECTED'}
                onClick={() => handleQuickKey(0xff55, 'PageUp')}
                className="rounded-lg border border-slate-700 bg-obsidian px-2.5 py-1.5 text-[11px] font-semibold text-slate-200 hover:bg-slate-800 disabled:opacity-40"
              >
                PgUp
              </button>
              <button
                type="button"
                disabled={phase !== 'CONNECTED'}
                onClick={() => handleQuickKey(0xff56, 'PageDown')}
                className="rounded-lg border border-slate-700 bg-obsidian px-2.5 py-1.5 text-[11px] font-semibold text-slate-200 hover:bg-slate-800 disabled:opacity-40"
              >
                PgDn
              </button>
            </div>
          </div>
        )}

        <div className="flex items-center justify-between gap-1.5 overflow-x-auto px-2.5 py-2 sm:px-4">
          {/* Viewport interaction mode switcher */}
          <div className="inline-flex shrink-0 items-center rounded-lg border border-slate-700 bg-obsidian p-0.5">
            <button
              type="button"
              onClick={() => handleSetViewMode('fit')}
              className={`inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] font-semibold transition ${
                viewMode === 'fit' ? 'bg-emerald-600 text-white' : 'text-slate-300 hover:text-white'
              }`}
            >
              <Scan className="h-3 w-3" />
              Fit
            </button>
            <button
              type="button"
              onClick={() => handleSetViewMode('pan')}
              className={`inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] font-semibold transition ${
                viewMode === 'pan' ? 'bg-emerald-600 text-white' : 'text-slate-300 hover:text-white'
              }`}
            >
              <Hand className="h-3 w-3" />
              Pan
            </button>
            <button
              type="button"
              onClick={() => handleSetViewMode('click')}
              className={`inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] font-semibold transition ${
                viewMode === 'click' ? 'bg-emerald-600 text-white' : 'text-slate-300 hover:text-white'
              }`}
            >
              <MousePointerClick className="h-3 w-3" />
              1:1
            </button>
          </div>

          {/* Primary quick actions */}
          <div className="flex shrink-0 items-center gap-1">
            <button
              type="button"
              aria-expanded={toolsOpen}
              onClick={() => setToolsOpen((prev) => !prev)}
              className={`inline-flex items-center gap-1 rounded-lg border px-2 py-1.5 text-[11px] font-semibold ${
                toolsOpen
                  ? 'border-sky-500/60 bg-sky-950/50 text-sky-200'
                  : 'border-slate-700 bg-obsidian text-slate-200 hover:bg-slate-800'
              }`}
            >
              <Keyboard className="h-3.5 w-3.5" />
              <span>Type</span>
              {toolsOpen ? <ChevronDown className="h-3 w-3" /> : <ChevronUp className="h-3 w-3" />}
            </button>
            <button
              type="button"
              disabled={phase !== 'CONNECTED'}
              onClick={() => handleQuickKey(0xff09, 'Tab')}
              className="rounded-lg border border-slate-700 bg-obsidian px-2 py-1.5 text-[11px] font-semibold text-slate-200 hover:bg-slate-800 disabled:opacity-40"
            >
              Tab
            </button>
            <button
              type="button"
              disabled={phase !== 'CONNECTED'}
              onClick={() => handleQuickKey(0xff0d, 'Enter')}
              aria-label="Enter"
              className="rounded-lg border border-slate-700 bg-obsidian px-2 py-1.5 text-[11px] font-semibold text-slate-200 hover:bg-slate-800 disabled:opacity-40"
            >
              <CornerDownLeft className="h-3.5 w-3.5" />
            </button>
            <button
              type="button"
              disabled={phase !== 'CONNECTED'}
              onClick={() => handleQuickKey(0xff08, 'Backspace')}
              aria-label="Backspace"
              className="rounded-lg border border-slate-700 bg-obsidian px-2 py-1.5 text-[11px] font-semibold text-slate-200 hover:bg-slate-800 disabled:opacity-40"
            >
              <Delete className="h-3.5 w-3.5" />
            </button>
          </div>
        </div>
      </div>
    </dialog>
  );
}
