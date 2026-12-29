import { useCallback, useEffect, useId, useRef, useState } from 'react';
import {
  CheckCircle2,
  ClipboardPaste,
  CornerDownLeft,
  Delete,
  Loader2,
  RefreshCw,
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

function formatCountdown(msRemaining: number): string {
  const sec = Math.max(0, Math.ceil(msRemaining / 1000));
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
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
        rfb.scaleViewport = true;
        rfb.resizeSession = false;

        rfb.addEventListener('connect', () => {
          if (closedRef.current) return;
          setPhase('CONNECTED');
          setMessage('Live browser ready. Complete login, 2FA, or CAPTCHA.');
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
    [disconnectRfb]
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

        // Poll status until READY (or terminal failure/expiry)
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

    return () => {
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

  const handleSendClipboard = () => {
    if (!pasteText || !rfbRef.current) return;
    rfbRef.current.clipboardPasteFrom(pasteText);
    rfbRef.current.focus();
    setPasteText('');
  };

  const handleQuickKey = (keysym: number, code: string) => {
    if (!rfbRef.current) return;
    rfbRef.current.sendKey(keysym, code, true);
    rfbRef.current.sendKey(keysym, code, false);
    rfbRef.current.focus();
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
      className="m-auto h-[94dvh] w-[96vw] max-w-5xl overflow-hidden rounded-2xl border border-slate-700 bg-obsidian p-0 text-slate-100 shadow-2xl open:flex open:flex-col"
    >
      {/* Header */}
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-800 bg-surface px-4 py-3">
        <div className="flex flex-wrap items-center gap-2">
          <h1 id={titleId} className="text-sm font-bold uppercase tracking-wide text-white">
            {provider} Live Login
          </h1>
          <span
            role="status"
            aria-live="polite"
            className={`rounded-full border px-2 py-0.5 text-[10px] font-semibold ${
              phase === 'CONNECTED'
                ? 'border-emerald-500/40 bg-emerald-500/15 text-emerald-300'
                : phase === 'ERROR' || phase === 'CONFLICT'
                  ? 'border-red-500/40 bg-red-500/15 text-red-300'
                  : 'border-amber-500/40 bg-amber-500/15 text-amber-300'
            }`}
          >
            {phase}
          </span>
          {remainingMs !== null && (
            <span className="rounded-full border border-slate-700 bg-obsidian px-2 py-0.5 font-mono text-[10px] text-slate-300">
              {formatCountdown(remainingMs)}
            </span>
          )}
        </div>

        <div className="flex items-center gap-2">
          {wsUrlRef.current && (phase === 'DISCONNECTED' || phase === 'ERROR') && (
            <button
              type="button"
              onClick={() => wsUrlRef.current && void connectRfb(wsUrlRef.current)}
              className="inline-flex items-center gap-1 rounded-xl border border-slate-700 px-2.5 py-1.5 text-xs font-semibold text-slate-200 hover:bg-slate-800"
            >
              <RefreshCw className="h-3.5 w-3.5" />
              Reconnect
            </button>
          )}
          <button
            type="button"
            onClick={() => void handleDoneAndClose()}
            className="inline-flex items-center gap-1.5 rounded-xl bg-emerald-600 px-3 py-1.5 text-xs font-semibold text-white hover:bg-emerald-500"
          >
            <CheckCircle2 className="h-3.5 w-3.5" />
            Done — Save &amp; Resume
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

      {/* Status strip */}
      <div className="border-b border-slate-800/80 bg-obsidian/90 px-4 py-1.5 text-[11px] text-slate-300">
        {message}
      </div>

      {/* Viewport */}
      <div className="relative flex-1 overflow-auto bg-black">
        <div ref={containerRef} className="h-full w-full" />

        {phase !== 'CONNECTED' && (
          <div className="pointer-events-auto absolute inset-0 flex flex-col items-center justify-center gap-3 bg-obsidian/90 p-6 text-center">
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

      {/* Mobile-friendly Clipboard & Quick Keys Toolbar */}
      <div className="flex flex-col gap-2 border-t border-slate-800 bg-surface px-4 py-3 sm:flex-row sm:items-center">
        <div className="flex min-w-0 flex-1 items-center gap-2">
          <label htmlFor={pasteInputId} className="sr-only">
            Paste password or OTP to send to remote clipboard
          </label>
          <input
            id={pasteInputId}
            type="text"
            autoComplete="off"
            autoCorrect="off"
            autoCapitalize="none"
            spellCheck={false}
            placeholder="Paste password / SMS OTP..."
            value={pasteText}
            onChange={(e) => setPasteText(e.target.value)}
            className="min-w-0 flex-1 rounded-xl border border-slate-700 bg-obsidian px-3 py-2 text-xs text-white outline-none focus:border-emerald-500"
          />
          <button
            type="button"
            disabled={!pasteText || phase !== 'CONNECTED'}
            onClick={handleSendClipboard}
            className="inline-flex shrink-0 items-center gap-1.5 rounded-xl border border-sky-500/40 bg-sky-950/40 px-3 py-2 text-xs font-semibold text-sky-200 hover:bg-sky-900/50 disabled:opacity-40"
          >
            <ClipboardPaste className="h-3.5 w-3.5" />
            Send to Clipboard
          </button>
        </div>

        <div className="flex items-center justify-end gap-1.5">
          <button
            type="button"
            disabled={phase !== 'CONNECTED'}
            onClick={() => handleQuickKey(0xff0d, 'Enter')}
            className="inline-flex items-center gap-1 rounded-xl border border-slate-700 bg-obsidian px-2.5 py-2 text-xs font-semibold text-slate-200 hover:bg-slate-800 disabled:opacity-40"
          >
            <CornerDownLeft className="h-3.5 w-3.5" />
            Enter
          </button>
          <button
            type="button"
            disabled={phase !== 'CONNECTED'}
            onClick={() => handleQuickKey(0xff09, 'Tab')}
            className="rounded-xl border border-slate-700 bg-obsidian px-2.5 py-2 text-xs font-semibold text-slate-200 hover:bg-slate-800 disabled:opacity-40"
          >
            Tab
          </button>
          <button
            type="button"
            disabled={phase !== 'CONNECTED'}
            onClick={() => handleQuickKey(0xff08, 'Backspace')}
            className="inline-flex items-center gap-1 rounded-xl border border-slate-700 bg-obsidian px-2.5 py-2 text-xs font-semibold text-slate-200 hover:bg-slate-800 disabled:opacity-40"
          >
            <Delete className="h-3.5 w-3.5" />
            Bksp
          </button>
        </div>
      </div>
    </dialog>
  );
}
