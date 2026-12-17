import { useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  ArrowLeft,
  Download,
  FileText,
  Layers,
  OctagonAlert,
  PauseCircle,
  RefreshCw,
  RotateCcw,
  ShieldAlert,
  ShieldOff,
  Sliders,
  Smartphone,
  Target,
  Terminal,
} from 'lucide-react';

import {
  downloadPrivateFile,
  fetchUserDetail,
  sendDeviceCommand,
} from '../api/endpoints';
import type { BotStatus, RemoteCommandType, TabState } from '../api/types';
import { RemoteCommandModal } from '../components/RemoteCommandModal';
import { StatusBadge } from '../components/StatusBadge';

const TAB_STATE_STYLES: Record<TabState, string> = {
  IDLE: 'border-slate-700 bg-slate-800/80 text-slate-300',
  SCOUTING: 'border-sky-500/35 bg-sky-500/10 text-sky-300',
  ACTIVE_CYCLE: 'border-emerald-500/40 bg-emerald-500/15 text-emerald-300',
  PARKED_COOLOFF: 'border-amber-500/40 bg-amber-500/15 text-amber-300',
  READY_TO_RESUME: 'border-cyan-500/40 bg-cyan-500/15 text-cyan-300',
  SLICE_LOCKED: 'border-purple-500/40 bg-purple-500/15 text-purple-300',
  STOP_LOSS_HALTED: 'border-red-500/40 bg-red-600/20 text-red-300',
  DOM_ERROR: 'border-red-500/40 bg-red-950/60 text-red-300',
};

function formatMoney(raw: string | number): string {
  const num = typeof raw === 'number' ? raw : Number.parseFloat(raw || '0');
  if (Number.isNaN(num)) return '₦0';
  return `₦${num.toLocaleString('en-NG', {
    minimumFractionDigits: 0,
    maximumFractionDigits: 2,
  })}`;
}

export function UserDetailPage() {
  const { userId } = useParams<{ userId: string }>();
  const queryClient = useQueryClient();
  const [feedback, setFeedback] = useState<string | null>(null);
  const [pendingCmd, setPendingCmd] = useState<{
    deviceUuid: string;
    command: RemoteCommandType;
    payloadExtra?: Record<string, unknown>;
    targetLabel?: string;
  } | null>(null);

  const detailQuery = useQuery({
    queryKey: ['user-detail', userId],
    queryFn: () => fetchUserDetail(userId!),
    enabled: Boolean(userId),
  });

  const commandMutation = useMutation({
    mutationFn: ({
      deviceUuid,
      command,
      reason,
      payloadExtra,
    }: {
      deviceUuid: string;
      command: RemoteCommandType;
      reason: string;
      payloadExtra?: Record<string, unknown>;
    }) =>
      sendDeviceCommand(deviceUuid, command, {
        ...(payloadExtra || {}),
        ...(reason ? { reason } : {}),
      }),
    onSuccess: (res) => {
      setPendingCmd(null);
      setFeedback(`Dispatched ${res.command} to ${res.device_uuid}.`);
      void queryClient.invalidateQueries({ queryKey: ['user-detail', userId] });
      void queryClient.invalidateQueries({ queryKey: ['fleet'] });
    },
    onError: (err) => {
      setFeedback(err instanceof Error ? err.message : 'Command dispatch failed.');
    },
  });

  if (detailQuery.isLoading) {
    return (
      <div className="space-y-4">
        <div className="h-10 w-48 animate-pulse rounded-xl bg-surface" />
        <div className="h-44 animate-pulse rounded-2xl bg-surface" />
        <div className="h-64 animate-pulse rounded-2xl bg-surface" />
      </div>
    );
  }

  if (detailQuery.isError || !detailQuery.data) {
    return (
      <div className="space-y-4">
        <Link
          to="/"
          className="inline-flex items-center gap-1.5 text-sm font-medium text-emerald-400 hover:text-emerald-300"
        >
          <ArrowLeft className="h-4 w-4" />
          Back to Fleet
        </Link>
        <div className="rounded-2xl border border-red-500/40 bg-red-950/30 p-6 text-sm text-red-200">
          Unable to load subscriber details.
        </div>
      </div>
    );
  }

  const data = detailQuery.data;
  const activeDevice =
    data.devices.find((d) => d.is_active) || data.devices[0] || null;

  return (
    <div className="space-y-6">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div>
          <Link
            to="/"
            className="inline-flex items-center gap-1.5 text-xs font-semibold uppercase tracking-wider text-emerald-400 hover:text-emerald-300"
          >
            <ArrowLeft className="h-3.5 w-3.5" />
            Back to Fleet Monitor
          </Link>
          <h1 className="mt-1 text-2xl font-bold text-white">{data.user.username}</h1>
          <p className="text-sm text-slate-400">
            {data.user.email || 'No email'} •{' '}
            {data.subscription
              ? `${data.subscription.plan_name} (${data.subscription.status})`
              : 'No subscription'}
          </p>
        </div>

        {activeDevice && (
          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              onClick={() =>
                setPendingCmd({
                  deviceUuid: activeDevice.device_uuid,
                  command: 'REMOTE_PAUSE',
                })
              }
              className="inline-flex items-center gap-1.5 rounded-xl border border-amber-500/35 bg-amber-500/10 px-3 py-2 text-xs font-semibold text-amber-300 hover:bg-amber-500/20"
            >
              <PauseCircle className="h-4 w-4" />
              Pause
            </button>
            <button
              type="button"
              onClick={() =>
                setPendingCmd({
                  deviceUuid: activeDevice.device_uuid,
                  command: 'PUSH_OTA_SELECTOR',
                })
              }
              className="inline-flex items-center gap-1.5 rounded-xl border border-emerald-500/35 bg-emerald-500/10 px-3 py-2 text-xs font-semibold text-emerald-300 hover:bg-emerald-500/20"
            >
              <RefreshCw className="h-4 w-4" />
              Push OTA
            </button>
            <button
              type="button"
              onClick={() =>
                setPendingCmd({
                  deviceUuid: activeDevice.device_uuid,
                  command: 'FORCE_FLEET_PAUSE',
                })
              }
              className="inline-flex items-center gap-1.5 rounded-xl border border-orange-500/40 bg-orange-500/15 px-3 py-2 text-xs font-semibold text-orange-300 hover:bg-orange-500/25"
            >
              <ShieldAlert className="h-4 w-4" />
              Force Fleet Pause
            </button>
            <button
              type="button"
              onClick={() =>
                setPendingCmd({
                  deviceUuid: activeDevice.device_uuid,
                  command: 'REMOTE_EMERGENCY_STOP',
                })
              }
              className="inline-flex items-center gap-1.5 rounded-xl bg-crimsonAlert px-3 py-2 text-xs font-semibold text-white hover:bg-red-700"
            >
              <OctagonAlert className="h-4 w-4" />
              Emergency Stop
            </button>
            <button
              type="button"
              onClick={() =>
                setPendingCmd({
                  deviceUuid: activeDevice.device_uuid,
                  command: 'FORCE_LOGOUT',
                })
              }
              className="inline-flex items-center gap-1.5 rounded-xl border border-red-500/40 bg-red-950/40 px-3 py-2 text-xs font-semibold text-red-300 hover:bg-red-900/40"
            >
              <ShieldOff className="h-4 w-4" />
              Force Logout
            </button>
          </div>
        )}
      </div>

      {feedback && (
        <div className="rounded-xl border border-emerald-500/40 bg-emerald-950/40 px-4 py-2.5 text-sm text-emerald-200">
          {feedback}
        </div>
      )}

      {/* Live Sessions & Bound Devices */}
      <div className="grid gap-4 lg:grid-cols-2">
        <section className="rounded-2xl border border-slate-800 bg-surface p-5">
          <div className="flex items-center gap-2 text-sm font-semibold text-white">
            <Smartphone className="h-4 w-4 text-emerald-400" />
            Live Sessions &amp; Devices
          </div>
          <div className="mt-4 space-y-3">
            {data.live_sessions.length === 0 ? (
              <p className="text-sm text-slate-400">No live session heartbeat recorded yet.</p>
            ) : (
              data.live_sessions.map((s) => {
                const fleetStopCap =
                  Number.parseFloat(data.orchestrator_config?.fleet_daily_stop_loss || '37000') ||
                  37000;
                const stopRemaining =
                  Number.parseFloat(s.fleet_stop_loss_remaining || String(fleetStopCap)) || 0;
                const stopPct = Math.max(
                  0,
                  Math.min(100, Math.round((stopRemaining / Math.max(1, fleetStopCap)) * 100))
                );
                const fleetPnlNum =
                  Number.parseFloat(s.fleet_pnl ?? s.session_profit ?? '0') || 0;

                return (
                  <div
                    key={s.device_uuid}
                    className="rounded-xl border border-slate-800 bg-obsidian/70 p-3.5"
                  >
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <span className="font-mono text-xs text-slate-300">
                        {s.device_model || 'Android'} ({s.device_uuid})
                      </span>
                      <div className="flex items-center gap-1.5">
                        {s.arbitration_mode && (
                          <span className="rounded border border-sky-500/30 bg-sky-500/10 px-2 py-0.5 font-mono text-[10px] font-semibold text-sky-300">
                            {s.arbitration_mode.replace(/_/g, ' ')}
                          </span>
                        )}
                        <StatusBadge status={(s.effective_status || s.status) as BotStatus} />
                      </div>
                    </div>
                    <div className="mt-2 grid grid-cols-3 gap-2 text-xs">
                      <div>
                        <span className="text-slate-500">Primary Tab</span>
                        <div className="font-medium text-slate-200">
                          {s.provider_id || '—'} / {s.game_id || '—'}
                        </div>
                      </div>
                      <div>
                        <span className="text-slate-500">Balance</span>
                        <div className="font-mono font-semibold text-white">
                          {formatMoney(s.live_balance)}
                        </div>
                      </div>
                      <div>
                        <span className="text-slate-500">Fleet P&amp;L</span>
                        <div
                          className={`font-mono font-semibold ${
                            fleetPnlNum >= 0 ? 'text-emerald-400' : 'text-red-400'
                          }`}
                        >
                          {formatMoney(fleetPnlNum)}
                        </div>
                      </div>
                    </div>

                    <div className="mt-2.5">
                      <div className="flex items-center justify-between text-[11px] text-slate-400">
                        <span>Fleet Stop-Loss Headroom</span>
                        <span className="font-mono text-slate-300">
                          {formatMoney(stopRemaining)} / {formatMoney(fleetStopCap)} ({stopPct}%)
                        </span>
                      </div>
                      <div className="mt-1 h-1.5 w-full overflow-hidden rounded-full bg-slate-800">
                        <div
                          className={`h-full rounded-full ${
                            stopPct > 35 ? 'bg-emerald-500' : stopPct > 15 ? 'bg-amber-500' : 'bg-red-500'
                          }`}
                          style={{ width: `${stopPct}%` }}
                        />
                      </div>
                    </div>

                    {s.tab_summaries && s.tab_summaries.length > 0 && (
                      <div className="mt-3 space-y-2 border-t border-slate-800/80 pt-2.5">
                        <div className="text-[11px] font-semibold uppercase tracking-wider text-slate-400">
                          Live Multi-Tab Telemetry ({s.tab_summaries.length})
                        </div>
                        {s.tab_summaries.map((tab) => (
                          <div
                            key={tab.tab_id}
                            className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-slate-800 bg-surface/80 px-2.5 py-2 text-xs"
                          >
                            <div className="min-w-0 space-y-0.5">
                              <div className="flex flex-wrap items-center gap-1.5">
                                <span className="font-semibold text-white">
                                  {tab.provider_id}
                                </span>
                                <span
                                  className={`rounded border px-1.5 py-0.5 font-mono text-[10px] font-semibold ${
                                    TAB_STATE_STYLES[tab.tab_state] || TAB_STATE_STYLES.IDLE
                                  }`}
                                >
                                  {tab.tab_state}
                                </span>
                                <span className="font-mono text-[11px] text-slate-300">
                                  Step {tab.martingale_step}/{tab.max_steps}
                                </span>
                                {tab.cooloff_progress && (
                                  <span className="font-mono text-[11px] text-amber-300">
                                    ({tab.cooloff_progress})
                                  </span>
                                )}
                              </div>
                              <div className="font-mono text-[11px] text-slate-400">
                                Bal {formatMoney(tab.live_balance)} • Slice{' '}
                                {formatMoney(tab.slice_pnl)}/{formatMoney(tab.slice_target)} • Stake{' '}
                                {formatMoney(tab.current_stake)}
                              </div>
                            </div>
                            <div className="flex items-center gap-1.5">
                              <button
                                type="button"
                                onClick={() =>
                                  setPendingCmd({
                                    deviceUuid: s.device_uuid,
                                    command: 'PAUSE_SINGLE_TAB',
                                    payloadExtra: {
                                      tab_id: tab.tab_id,
                                      provider_id: tab.provider_id,
                                    },
                                    targetLabel: `${tab.provider_id} (${tab.tab_id})`,
                                  })
                                }
                                className="inline-flex items-center gap-1 rounded-md border border-amber-500/35 bg-amber-500/10 px-2 py-1 text-[11px] font-semibold text-amber-300 hover:bg-amber-500/20"
                              >
                                <PauseCircle className="h-3 w-3" />
                                Pause Tab
                              </button>
                              <button
                                type="button"
                                onClick={() =>
                                  setPendingCmd({
                                    deviceUuid: s.device_uuid,
                                    command: 'RESET_TAB_STEP',
                                    payloadExtra: {
                                      tab_id: tab.tab_id,
                                      provider_id: tab.provider_id,
                                    },
                                    targetLabel: `${tab.provider_id} (${tab.tab_id})`,
                                  })
                                }
                                className="inline-flex items-center gap-1 rounded-md border border-sky-500/35 bg-sky-500/10 px-2 py-1 text-[11px] font-semibold text-sky-300 hover:bg-sky-500/20"
                              >
                                <RotateCcw className="h-3 w-3" />
                                Reset Step
                              </button>
                            </div>
                          </div>
                        ))}
                      </div>
                    )}
                  </div>
                );
              })
            )}
          </div>
        </section>

        {/* Active Targets & Splits */}
        <section className="rounded-2xl border border-slate-800 bg-surface p-5">
          <div className="flex items-center gap-2 text-sm font-semibold text-white">
            <Target className="h-4 w-4 text-emerald-400" />
            Targets &amp; Multi-Game Splits ({data.targets.length})
          </div>
          <div className="mt-4 space-y-3">
            {data.targets.length === 0 ? (
              <p className="text-sm text-slate-400">No synced targets yet.</p>
            ) : (
              data.targets.slice(0, 4).map((t) => {
                const targetNum = Number.parseFloat(t.target_amount) || 1;
                const currentNum = Number.parseFloat(t.current_amount) || 0;
                const pct = Math.max(0, Math.min(100, Math.round((currentNum / targetNum) * 100)));
                const splits = data.target_splits.filter((sp) => sp.target_id === t.id);

                return (
                  <div
                    key={t.id}
                    className="rounded-xl border border-slate-800 bg-obsidian/70 p-3.5"
                  >
                    <div className="flex items-center justify-between text-xs">
                      <span className="font-semibold text-white">
                        {t.title ? `${t.title} • ` : ''}
                        {t.timeframe} • {t.status}
                      </span>
                      <span className="font-mono text-emerald-300 tabular-nums">
                        {formatMoney(t.current_amount)} / {formatMoney(t.target_amount)} ({pct}%)
                      </span>
                    </div>
                    <div className="mt-2 h-1.5 w-full overflow-hidden rounded-full bg-slate-800">
                      <div
                        className="h-full rounded-full bg-emerald-500"
                        style={{ width: `${pct}%` }}
                      />
                    </div>
                    {splits.length > 0 && (
                      <div className="mt-2.5 flex flex-wrap gap-1.5">
                        {splits.map((sp) => (
                          <span
                            key={sp.id}
                            className={`rounded-md border px-2 py-0.5 font-mono text-[11px] ${
                              sp.is_slice_locked
                                ? 'border-purple-500/40 bg-purple-500/10 text-purple-200'
                                : 'border-slate-700 bg-surface text-slate-300'
                            }`}
                          >
                            {sp.provider_id} • {sp.game_id} ({formatMoney(sp.current_amount)}/
                            {formatMoney(sp.allocated_amount)})
                            {sp.reference_wallet ? ` • Ref ${formatMoney(sp.reference_wallet)}` : ''}
                            {sp.account_daily_stop_loss
                              ? ` • SL ${formatMoney(sp.account_daily_stop_loss)}`
                              : ''}
                            {sp.is_slice_locked ? ' • LOCKED' : ''}
                          </span>
                        ))}
                      </div>
                    )}
                  </div>
                );
              })
            )}
          </div>
        </section>
      </div>

      {/* Orchestrator & Hard Risk Ceilings */}
      {data.orchestrator_config && (
        <section className="rounded-2xl border border-slate-800 bg-surface p-5">
          <div className="flex items-center justify-between gap-2">
            <div className="flex items-center gap-2 text-sm font-semibold text-white">
              <Layers className="h-4 w-4 text-emerald-400" />
              Orchestrator &amp; Hard Risk Ceilings
            </div>
            <span className="rounded border border-sky-500/35 bg-sky-500/10 px-2 py-0.5 font-mono text-[11px] font-semibold text-sky-300">
              {data.orchestrator_config.arbitration_mode}
            </span>
          </div>
          <div className="mt-4 grid grid-cols-2 gap-3 text-xs sm:grid-cols-4 lg:grid-cols-6">
            <div className="rounded-xl border border-slate-800 bg-obsidian/70 p-3">
              <span className="text-slate-500">Max Active Tabs</span>
              <div className="mt-0.5 font-mono font-semibold text-white">
                {data.orchestrator_config.max_concurrent_active_tabs}
              </div>
            </div>
            <div className="rounded-xl border border-slate-800 bg-obsidian/70 p-3">
              <span className="text-slate-500">Deep-Ladder Guard</span>
              <div className="mt-0.5 font-mono font-semibold text-white">
                {data.orchestrator_config.deep_ladder_safety_enabled
                  ? `Max ${data.orchestrator_config.max_concurrent_deep_ladders} @ Step ${data.orchestrator_config.deep_ladder_step_threshold}+`
                  : 'Disabled'}
              </div>
            </div>
            <div className="rounded-xl border border-slate-800 bg-obsidian/70 p-3">
              <span className="text-slate-500">Max Base Stake</span>
              <div className="mt-0.5 font-mono font-semibold text-emerald-300">
                {formatMoney(data.orchestrator_config.max_base_stake)}
              </div>
            </div>
            <div className="rounded-xl border border-slate-800 bg-obsidian/70 p-3">
              <span className="text-slate-500">Max Steps Ceiling</span>
              <div className="mt-0.5 font-mono font-semibold text-white">
                {data.orchestrator_config.max_steps_ceiling} steps
              </div>
            </div>
            <div className="rounded-xl border border-slate-800 bg-obsidian/70 p-3">
              <span className="text-slate-500">Max Account SL</span>
              <div className="mt-0.5 font-mono font-semibold text-amber-300">
                {formatMoney(data.orchestrator_config.max_account_daily_stop_loss)}
              </div>
            </div>
            <div className="rounded-xl border border-slate-800 bg-obsidian/70 p-3">
              <span className="text-slate-500">Max Fleet SL</span>
              <div className="mt-0.5 font-mono font-semibold text-red-300">
                {formatMoney(data.orchestrator_config.max_fleet_daily_stop_loss)}
              </div>
            </div>
          </div>
        </section>
      )}

      {/* Strategies & Private Files */}
      <div className="grid gap-4 lg:grid-cols-2">
        <section className="rounded-2xl border border-slate-800 bg-surface p-5">
          <div className="flex items-center gap-2 text-sm font-semibold text-white">
            <Sliders className="h-4 w-4 text-emerald-400" />
            Strategies ({data.strategies.length})
          </div>
          <div className="mt-3 divide-y divide-slate-800/80">
            {data.strategies.length === 0 ? (
              <p className="py-2 text-sm text-slate-400">No strategies synced.</p>
            ) : (
              data.strategies.map((st) => (
                <div key={st.id} className="flex items-center justify-between py-2.5 text-sm">
                  <span className="font-medium text-slate-200">{st.name}</span>
                  <span className="rounded bg-slate-800 px-2 py-0.5 font-mono text-[11px] text-emerald-300">
                    {st.strategy_type}
                  </span>
                </div>
              ))
            )}
          </div>
        </section>

        <section className="rounded-2xl border border-slate-800 bg-surface p-5">
          <div className="flex items-center gap-2 text-sm font-semibold text-white">
            <FileText className="h-4 w-4 text-emerald-400" />
            Private Files ({data.private_files.length})
          </div>
          <div className="mt-3 divide-y divide-slate-800/80">
            {data.private_files.length === 0 ? (
              <p className="py-2 text-sm text-slate-400">No private files uploaded.</p>
            ) : (
              data.private_files.map((f) => (
                <div key={f.id} className="flex items-center justify-between gap-2 py-2.5 text-sm">
                  <div className="min-w-0">
                    <div className="truncate font-medium text-slate-200">
                      {f.original_filename}
                    </div>
                    <div className="font-mono text-[11px] text-slate-500">
                      {f.category} • {(f.size_bytes / 1024).toFixed(1)} KB
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={() => void downloadPrivateFile(f.download_url, f.original_filename)}
                    className="inline-flex shrink-0 items-center gap-1 rounded-lg border border-slate-700 bg-obsidian px-2.5 py-1 text-xs font-medium text-emerald-400 hover:border-emerald-500/40"
                  >
                    <Download className="h-3.5 w-3.5" />
                    Download
                  </button>
                </div>
              ))
            )}
          </div>
        </section>
      </div>

      {/* Recent 50 Ledger Rows */}
      <section className="rounded-2xl border border-slate-800 bg-surface p-5">
        <h2 className="text-sm font-semibold text-white">
          Recent Bet Ledger (Last {data.recent_ledger.length})
        </h2>
        <div className="mt-3 overflow-x-auto">
          <table className="w-full min-w-[680px] text-left text-xs">
            <thead>
              <tr className="border-b border-slate-800 text-[11px] uppercase tracking-wider text-slate-400">
                <th className="py-2.5 pr-3">Time</th>
                <th className="py-2.5 pr-3">Mode</th>
                <th className="py-2.5 pr-3">Provider / Game</th>
                <th className="py-2.5 pr-3">Strategy</th>
                <th className="py-2.5 pr-3 text-right">Stake</th>
                <th className="py-2.5 pr-3 text-right">Crash / Target</th>
                <th className="py-2.5 pr-3 text-right">P&amp;L</th>
                <th className="py-2.5 text-right">Result</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-800/60 font-mono">
              {data.recent_ledger.length === 0 ? (
                <tr>
                  <td colSpan={8} className="py-6 text-center font-sans text-slate-400">
                    No ledger entries recorded yet.
                  </td>
                </tr>
              ) : (
                data.recent_ledger.map((row) => (
                  <tr key={row.id} className="hover:bg-obsidian/40">
                    <td className="py-2 pr-3 text-slate-400">
                      {new Date(row.timestamp).toLocaleString()}
                    </td>
                    <td className="py-2 pr-3">
                      <span
                        className={`rounded px-1.5 py-0.5 text-[10px] font-bold ${
                          row.execution_mode === 'REAL'
                            ? 'bg-emerald-500/20 text-emerald-300'
                            : 'bg-slate-800 text-slate-300'
                        }`}
                      >
                        {row.execution_mode}
                      </span>
                    </td>
                    <td className="py-2 pr-3 font-sans text-slate-200">
                      {row.provider_id} • {row.game_id}
                    </td>
                    <td className="py-2 pr-3 font-sans text-slate-300">{row.strategy_name}</td>
                    <td className="py-2 pr-3 text-right tabular-nums text-slate-200">
                      {formatMoney(row.stake)}
                    </td>
                    <td className="py-2 pr-3 text-right tabular-nums text-slate-400">
                      {row.crash_multiplier}x / {row.target_odds}x
                    </td>
                    <td
                      className={`py-2 pr-3 text-right font-semibold tabular-nums ${
                        Number.parseFloat(row.pnl) >= 0 ? 'text-emerald-400' : 'text-red-400'
                      }`}
                    >
                      {formatMoney(row.pnl)}
                    </td>
                    <td className="py-2 text-right">
                      <span
                        className={`rounded px-1.5 py-0.5 text-[10px] font-bold ${
                          row.result === 'WIN'
                            ? 'bg-emerald-500/20 text-emerald-300'
                            : 'bg-red-600/20 text-red-300'
                        }`}
                      >
                        {row.result}
                      </span>
                    </td>
                  </tr>
                ))
              )}
            </tbody>
          </table>
        </div>
      </section>

      {/* Remote Command Audit Trail */}
      <section className="rounded-2xl border border-slate-800 bg-surface p-5">
        <div className="flex items-center gap-2 text-sm font-semibold text-white">
          <Terminal className="h-4 w-4 text-emerald-400" />
          Remote Command Audit Log
        </div>
        <div className="mt-3 space-y-2">
          {data.recent_commands.length === 0 ? (
            <p className="text-sm text-slate-400">No remote commands issued for this user.</p>
          ) : (
            data.recent_commands.map((cmd) => (
              <div
                key={cmd.id}
                className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-slate-800/80 bg-obsidian/60 px-3.5 py-2 text-xs"
              >
                <div className="flex items-center gap-2">
                  <span className="rounded bg-slate-800 px-2 py-0.5 font-mono font-semibold text-amber-300">
                    {cmd.command}
                  </span>
                  <span className="text-slate-300">by {cmd.issued_by_username}</span>
                </div>
                <span className="font-mono text-slate-500">
                  {new Date(cmd.created_at).toLocaleString()}
                </span>
              </div>
            ))
          )}
        </div>
      </section>

      {pendingCmd && (
        <RemoteCommandModal
          open
          username={data.user.username}
          deviceUuid={pendingCmd.deviceUuid}
          command={pendingCmd.command}
          targetLabel={pendingCmd.targetLabel}
          isSubmitting={commandMutation.isPending}
          onCancel={() => setPendingCmd(null)}
          onConfirm={(reason) =>
            commandMutation.mutate({
              deviceUuid: pendingCmd.deviceUuid,
              command: pendingCmd.command,
              reason,
              payloadExtra: pendingCmd.payloadExtra,
            })
          }
        />
      )}
    </div>
  );
}
