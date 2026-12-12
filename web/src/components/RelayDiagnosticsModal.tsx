import { useEffect, useState } from 'react';
import {
  CheckCircle2,
  Loader2,
  RefreshCw,
  Wifi,
  X,
  XCircle,
} from 'lucide-react';

import { fetchRealtimeHealth } from '../api/endpoints';
import type { RealtimeHealthResponse } from '../api/types';
import type { RelayConnectionState } from '../hooks/useAblyFleet';

interface RelayDiagnosticsModalProps {
  open: boolean;
  onClose: () => void;
  connectionState: RelayConnectionState;
  browserError: string | null;
  onReconnect: () => void;
}

export function RelayDiagnosticsModal({
  open,
  onClose,
  connectionState,
  browserError,
  onReconnect,
}: RelayDiagnosticsModalProps) {
  const [loading, setLoading] = useState(false);
  const [health, setHealth] = useState<RealtimeHealthResponse | null>(null);
  const [probeError, setProbeError] = useState<string | null>(null);

  const runSelfTest = async () => {
    setLoading(true);
    setProbeError(null);
    try {
      const res = await fetchRealtimeHealth();
      setHealth(res);
    } catch (err) {
      setHealth(null);
      setProbeError(
        err instanceof Error ? err.message : 'Unable to reach /admin-api/realtime/health/'
      );
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    if (open) {
      void runSelfTest();
    }
  }, [open]);

  if (!open) return null;

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/75 p-4 backdrop-blur-sm">
      <div className="w-full max-w-md rounded-2xl border border-slate-800 bg-surface p-5 shadow-2xl">
        <div className="mb-4 flex items-center justify-between">
          <div className="flex items-center gap-2.5">
            <div className="flex h-9 w-9 items-center justify-center rounded-xl border border-emerald-500/30 bg-emerald-500/15 text-emerald-400">
              <Wifi className="h-4 w-4" />
            </div>
            <div>
              <h2 className="text-sm font-bold text-white">Ably Relay Diagnostics</h2>
              <p className="text-xs text-slate-400">Live key &amp; WebSocket self-test</p>
            </div>
          </div>
          <button
            type="button"
            onClick={onClose}
            className="rounded-lg p-1.5 text-slate-400 hover:bg-slate-800 hover:text-white"
            aria-label="Close diagnostics"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        <div className="space-y-3 text-xs">
          {/* Browser WebSocket State */}
          <div className="rounded-xl border border-slate-800 bg-obsidian/80 p-3">
            <div className="mb-1 flex items-center justify-between">
              <span className="font-semibold text-slate-300">Browser WebSocket</span>
              <span
                className={`font-mono font-semibold uppercase ${
                  connectionState === 'connected'
                    ? 'text-emerald-400'
                    : connectionState === 'connecting'
                      ? 'text-amber-400'
                      : 'text-red-400'
                }`}
              >
                {connectionState}
              </span>
            </div>
            {browserError ? (
              <p className="mt-1 break-words rounded-lg bg-red-950/50 p-2 font-mono text-[11px] text-red-300">
                {browserError}
              </p>
            ) : (
              <p className="text-[11px] text-slate-400">
                {connectionState === 'connected'
                  ? 'Subscribed to admin:fleet live events.'
                  : 'No browser error captured yet.'}
              </p>
            )}
          </div>

          {/* Server Ably Self-Test */}
          <div className="rounded-xl border border-slate-800 bg-obsidian/80 p-3">
            <div className="mb-2 flex items-center justify-between">
              <span className="font-semibold text-slate-300">Server Ably Key Test</span>
              {loading && <Loader2 className="h-3.5 w-3.5 animate-spin text-emerald-400" />}
            </div>

            {probeError && (
              <p className="break-words rounded-lg bg-red-950/50 p-2 font-mono text-[11px] text-red-300">
                {probeError}
              </p>
            )}

            {health && (
              <div className="space-y-1.5 font-mono text-[11px]">
                <div className="flex items-center justify-between">
                  <span className="text-slate-400">REALTIME_DRIVER</span>
                  <span className={health.driver === 'ably' ? 'text-emerald-400' : 'text-amber-400'}>
                    {health.driver}
                  </span>
                </div>
                <div className="flex items-center justify-between">
                  <span className="text-slate-400">ABLY_API_KEY</span>
                  <span className={health.key_configured ? 'text-emerald-400' : 'text-red-400'}>
                    {health.key_configured ? health.key_name : 'MISSING / INVALID FORMAT'}
                  </span>
                </div>
                <div className="flex items-center justify-between">
                  <span className="text-slate-400">Ably Token Exchange</span>
                  <span
                    className={`inline-flex items-center gap-1 ${
                      health.ably_exchange_ok ? 'text-emerald-400' : 'text-red-400'
                    }`}
                  >
                    {health.ably_exchange_ok ? (
                      <>
                        <CheckCircle2 className="h-3.5 w-3.5" />
                        OK ({health.ably_status_code})
                      </>
                    ) : (
                      <>
                        <XCircle className="h-3.5 w-3.5" />
                        FAILED {health.ably_status_code ? `(${health.ably_status_code})` : ''}
                      </>
                    )}
                  </span>
                </div>
                <div className="flex items-center justify-between">
                  <span className="text-slate-400">Server UTC</span>
                  <span className="text-slate-300">{health.server_time_iso.slice(0, 19)}Z</span>
                </div>
                {health.error && (
                  <p className="mt-2 break-words rounded-lg bg-red-950/50 p-2 text-red-300">
                    {health.error}
                  </p>
                )}
              </div>
            )}
          </div>
        </div>

        <div className="mt-4 flex gap-2">
          <button
            type="button"
            onClick={() => void runSelfTest()}
            disabled={loading}
            className="flex flex-1 items-center justify-center gap-1.5 rounded-xl border border-slate-700 bg-slate-800/80 px-3 py-2 text-xs font-semibold text-slate-200 transition hover:bg-slate-700 disabled:opacity-50"
          >
            <RefreshCw className={`h-3.5 w-3.5 ${loading ? 'animate-spin' : ''}`} />
            Re-Test Key
          </button>
          <button
            type="button"
            onClick={() => {
              onReconnect();
            }}
            className="flex flex-1 items-center justify-center gap-1.5 rounded-xl bg-emerald-500 px-3 py-2 text-xs font-semibold text-obsidian transition hover:bg-emerald-400"
          >
            Reconnect Relay
          </button>
        </div>
      </div>
    </div>
  );
}
