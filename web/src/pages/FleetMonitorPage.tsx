import { useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Activity,
  AlertTriangle,
  ChevronRight,
  OctagonAlert,
  PauseCircle,
  Radio,
  RefreshCw,
  Search,
  ShieldAlert,
  ShieldOff,
  Smartphone,
  TrendingUp,
  Users,
} from 'lucide-react';

import { fetchFleet, sendDeviceCommand } from '../api/endpoints';
import type { BotLiveSession, BotStatus, RemoteCommandType, TabState } from '../api/types';
import { RemoteCommandModal } from '../components/RemoteCommandModal';
import { StatusBadge } from '../components/StatusBadge';
import type { LiveEventNotification } from '../hooks/useAblyFleet';

const TAB_CHIP_STYLES: Record<TabState, string> = {
  IDLE: 'border-slate-700 bg-slate-800/80 text-slate-300',
  SCOUTING: 'border-sky-500/30 bg-sky-500/10 text-sky-300',
  ACTIVE_CYCLE: 'border-emerald-500/35 bg-emerald-500/15 text-emerald-300',
  PARKED_COOLOFF: 'border-amber-500/35 bg-amber-500/15 text-amber-300',
  READY_TO_RESUME: 'border-cyan-500/35 bg-cyan-500/15 text-cyan-300',
  SLICE_LOCKED: 'border-purple-500/35 bg-purple-500/15 text-purple-300',
  STOP_LOSS_HALTED: 'border-red-500/35 bg-red-600/20 text-red-300',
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

function formatSignedProfit(raw: string | number): string {
  const num = typeof raw === 'number' ? raw : Number.parseFloat(raw || '0');
  if (Number.isNaN(num)) return '₦0';
  const sign = num > 0 ? '+' : num < 0 ? '-' : '';
  return `${sign}₦${Math.abs(num).toLocaleString('en-NG', {
    minimumFractionDigits: 0,
    maximumFractionDigits: 2,
  })}`;
}

function formatRelativeTime(iso: string): string {
  const ms = Date.now() - new Date(iso).getTime();
  if (Number.isNaN(ms) || ms < 0) return 'just now';
  const sec = Math.floor(ms / 1000);
  if (sec < 60) return `${sec}s ago`;
  const min = Math.floor(sec / 60);
  if (min < 60) return `${min}m ago`;
  const hr = Math.floor(min / 60);
  return `${hr}h ago`;
}

export function FleetMonitorPage({
  lastEvent,
}: {
  lastEvent: LiveEventNotification | null;
}) {
  const queryClient = useQueryClient();
  const [search, setSearch] = useState('');
  const [statusFilter, setStatusFilter] = useState<'ALL' | BotStatus>('ALL');
  const [toast, setToast] = useState<{ type: 'ok' | 'err'; text: string } | null>(null);
  const [pendingCmd, setPendingCmd] = useState<{
    session: BotLiveSession;
    command: RemoteCommandType;
  } | null>(null);

  const fleetQuery = useQuery({
    queryKey: ['fleet'],
    queryFn: fetchFleet,
    refetchInterval: 30_000,
  });

  const commandMutation = useMutation({
    mutationFn: ({
      deviceUuid,
      command,
      reason,
    }: {
      deviceUuid: string;
      command: RemoteCommandType;
      reason: string;
    }) => sendDeviceCommand(deviceUuid, command, reason ? { reason } : {}),
    onSuccess: (res) => {
      setPendingCmd(null);
      setToast({
        type: 'ok',
        text: `${res.command} dispatched to ${res.device_uuid}${
          res.tokens_blacklisted ? ` (${res.tokens_blacklisted} token(s) revoked)` : ''
        }.`,
      });
      void queryClient.invalidateQueries({ queryKey: ['fleet'] });
    },
    onError: (err) => {
      setToast({
        type: 'err',
        text: err instanceof Error ? err.message : 'Failed to dispatch remote command.',
      });
    },
  });

  const sessions = fleetQuery.data?.sessions ?? [];
  const summary = fleetQuery.data?.summary;

  const filteredSessions = useMemo(() => {
    const q = search.trim().toLowerCase();
    return sessions.filter((s) => {
      const effective = (s.effective_status || s.status) as BotStatus;
      if (statusFilter !== 'ALL' && effective !== statusFilter) return false;
      if (!q) return true;
      return (
        s.username.toLowerCase().includes(q) ||
        s.device_uuid.toLowerCase().includes(q) ||
        s.provider_id.toLowerCase().includes(q) ||
        s.game_id.toLowerCase().includes(q) ||
        s.strategy_name.toLowerCase().includes(q)
      );
    });
  }, [sessions, search, statusFilter]);

  const fleetProfitNum = Number.parseFloat(summary?.fleet_session_profit || '0') || 0;
  const alertCount = (summary?.desync_hold ?? 0) + (summary?.error ?? 0);

  return (
    <div className="space-y-6">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div>
          <h1 className="text-xl font-bold tracking-tight text-white sm:text-2xl">
            Live Subscriber Fleet
          </h1>
          <p className="mt-0.5 text-sm text-slate-400">
            Real-time 10s heartbeats, discrete state events, and 2-way emergency kill-switches.
          </p>
        </div>
        <button
          type="button"
          onClick={() => void fleetQuery.refetch()}
          className="inline-flex items-center justify-center gap-2 rounded-xl border border-slate-700 bg-surface px-3.5 py-2 text-xs font-semibold text-slate-200 transition hover:border-emerald-500/50 hover:text-white"
        >
          <RefreshCw
            className={`h-3.5 w-3.5 ${fleetQuery.isFetching ? 'animate-spin text-emerald-400' : ''}`}
          />
          Refresh Fleet
        </button>
      </div>

      {lastEvent && (
        <div className="flex items-center justify-between gap-3 rounded-xl border border-emerald-500/30 bg-emerald-500/10 px-4 py-2.5 text-xs text-emerald-200">
          <div className="flex items-center gap-2 truncate">
            <Radio className="h-4 w-4 shrink-0 text-emerald-400" />
            <span className="font-semibold text-white">{lastEvent.username}</span>
            <span className="rounded bg-emerald-500/20 px-1.5 py-0.5 font-mono text-[10px] font-semibold text-emerald-300">
              {lastEvent.eventType}
            </span>
            <span className="truncate text-emerald-100/90">{lastEvent.message}</span>
          </div>
          <span className="shrink-0 font-mono text-[11px] text-emerald-300/80">
            {formatRelativeTime(lastEvent.timestamp)}
          </span>
        </div>
      )}

      {toast && (
        <div
          className={`flex items-center justify-between rounded-xl border px-4 py-2.5 text-sm ${
            toast.type === 'ok'
              ? 'border-emerald-500/40 bg-emerald-950/50 text-emerald-200'
              : 'border-red-500/40 bg-red-950/50 text-red-200'
          }`}
        >
          <span>{toast.text}</span>
          <button
            type="button"
            onClick={() => setToast(null)}
            className="ml-4 text-xs font-semibold opacity-75 hover:opacity-100"
          >
            Dismiss
          </button>
        </div>
      )}

      {/* KPI Cards */}
      <div className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        <div className="rounded-2xl border border-slate-800 bg-surface p-4">
          <div className="flex items-center justify-between text-xs font-medium text-slate-400">
            <span>Running Bots</span>
            <Activity className="h-4 w-4 text-emerald-400" />
          </div>
          <div className="mt-2 font-mono text-2xl font-bold text-white tabular-nums">
            {summary?.running ?? 0}
            <span className="ml-1.5 text-xs font-normal text-slate-400">
              / {summary?.total_sessions ?? 0} devices
            </span>
          </div>
        </div>

        <div className="rounded-2xl border border-slate-800 bg-surface p-4">
          <div className="flex items-center justify-between text-xs font-medium text-slate-400">
            <span>Active Seats</span>
            <Users className="h-4 w-4 text-sky-400" />
          </div>
          <div className="mt-2 font-mono text-2xl font-bold text-white tabular-nums">
            {summary?.active_seats ?? 0}
            <span className="ml-1 text-sm font-normal text-slate-400">
              / {summary?.max_seats ?? 100}
            </span>
          </div>
        </div>

        <div className="rounded-2xl border border-slate-800 bg-surface p-4">
          <div className="flex items-center justify-between text-xs font-medium text-slate-400">
            <span>Fleet Session P&amp;L</span>
            <TrendingUp
              className={`h-4 w-4 ${fleetProfitNum >= 0 ? 'text-emerald-400' : 'text-red-400'}`}
            />
          </div>
          <div
            className={`mt-2 font-mono text-2xl font-bold tabular-nums ${
              fleetProfitNum > 0
                ? 'text-emerald-400'
                : fleetProfitNum < 0
                  ? 'text-red-400'
                  : 'text-white'
            }`}
          >
            {formatSignedProfit(fleetProfitNum)}
          </div>
        </div>

        <div className="rounded-2xl border border-slate-800 bg-surface p-4">
          <div className="flex items-center justify-between text-xs font-medium text-slate-400">
            <span>Desync / Errors</span>
            <AlertTriangle
              className={`h-4 w-4 ${alertCount > 0 ? 'text-amber-400' : 'text-slate-500'}`}
            />
          </div>
          <div
            className={`mt-2 font-mono text-2xl font-bold tabular-nums ${
              alertCount > 0 ? 'text-amber-300' : 'text-white'
            }`}
          >
            {alertCount}
          </div>
        </div>
      </div>

      {/* Filters */}
      <div className="flex flex-col gap-3 md:flex-row md:items-center md:justify-between">
        <div className="relative flex-1 md:max-w-sm">
          <Search className="pointer-events-none absolute left-3.5 top-1/2 h-4 w-4 -translate-y-1/2 text-slate-500" />
          <input
            type="text"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            placeholder="Filter by user, provider, game, or device..."
            className="w-full rounded-xl border border-slate-800 bg-surface py-2 pl-10 pr-3.5 text-sm text-slate-100 placeholder-slate-500 focus:border-emerald-500 focus:outline-none"
          />
        </div>
        <div className="flex flex-wrap items-center gap-1.5">
          {(
            ['ALL', 'RUNNING', 'ONLINE_IDLE', 'PAUSED', 'DESYNC_HOLD', 'ERROR', 'OFFLINE'] as const
          ).map((st) => (
            <button
              key={st}
              type="button"
              onClick={() => setStatusFilter(st)}
              className={`rounded-lg border px-2.5 py-1 text-xs font-semibold transition ${
                statusFilter === st
                  ? 'border-emerald-500/50 bg-emerald-500/15 text-emerald-300'
                  : 'border-slate-800 bg-surface text-slate-400 hover:text-slate-200'
              }`}
            >
              {st === 'ALL' ? 'All' : st.replace('_', ' ')}
            </button>
          ))}
        </div>
      </div>

      {/* Fleet Grid */}
      {fleetQuery.isLoading ? (
        <div className="grid gap-4 md:grid-cols-2 xl:grid-cols-3">
          {[1, 2, 3].map((n) => (
            <div
              key={n}
              className="h-56 animate-pulse rounded-2xl border border-slate-800 bg-surface/70"
            />
          ))}
        </div>
      ) : fleetQuery.isError ? (
        <div className="rounded-2xl border border-red-500/40 bg-red-950/30 p-6 text-sm text-red-200">
          Failed to load fleet state:{' '}
          {fleetQuery.error instanceof Error ? fleetQuery.error.message : 'Unknown error'}
        </div>
      ) : filteredSessions.length === 0 ? (
        <div className="flex flex-col items-center justify-center rounded-2xl border border-dashed border-slate-800 bg-surface/50 px-6 py-14 text-center">
          <Smartphone className="h-10 w-10 text-slate-600" />
          <h3 className="mt-3 text-base font-semibold text-white">
            No live subscriber sessions match
          </h3>
          <p className="mt-1 max-w-md text-sm text-slate-400">
            Active Android devices appear here automatically as soon as they send their first
            10-second heartbeat to <code className="font-mono text-emerald-400">/realtime/heartbeat/</code>.
          </p>
        </div>
      ) : (
        <div className="grid gap-4 md:grid-cols-2 xl:grid-cols-3">
          {filteredSessions.map((session) => {
            const effectiveStatus = (session.effective_status || session.status) as BotStatus;
            const profitNum =
              Number.parseFloat(session.fleet_pnl ?? session.session_profit ?? '0') || 0;
            const isReal = session.execution_mode === 'REAL';

            return (
              <div
                key={session.device_uuid}
                className="flex flex-col justify-between rounded-2xl border border-slate-800/90 bg-surface p-5 shadow-lg transition hover:border-slate-700"
              >
                <div>
                  {/* Card Header */}
                  <div className="flex items-start justify-between gap-2">
                    <div className="min-w-0">
                      <div className="flex flex-wrap items-center gap-1.5">
                        <Link
                          to={`/users/${session.user_id}`}
                          className="truncate text-base font-semibold text-white hover:text-emerald-400"
                        >
                          {session.username}
                        </Link>
                        <span
                          className={`rounded px-1.5 py-0.5 font-mono text-[10px] font-bold ${
                            isReal
                              ? 'bg-emerald-500/20 text-emerald-300'
                              : 'bg-slate-700/70 text-slate-300'
                          }`}
                        >
                          {session.execution_mode}
                        </span>
                        {session.arbitration_mode && (
                          <span className="rounded border border-sky-500/30 bg-sky-500/10 px-1.5 py-0.5 font-mono text-[10px] font-semibold text-sky-300">
                            {session.arbitration_mode === 'PARALLEL_PER_WALLET'
                              ? 'PARALLEL'
                              : session.arbitration_mode === 'HYBRID_STEP_HANDOVER'
                                ? 'HYBRID'
                                : 'SINGLE'}
                          </span>
                        )}
                      </div>
                      <p className="mt-0.5 truncate font-mono text-[11px] text-slate-400">
                        {session.device_model || 'Android'} • {session.device_uuid.slice(0, 12)}
                      </p>
                    </div>
                    <StatusBadge status={effectiveStatus} />
                  </div>

                  {/* Provider / Game / Strategy */}
                  <div className="mt-4 rounded-xl border border-slate-800/80 bg-obsidian/70 p-3">
                    <div className="flex items-center justify-between text-xs">
                      <span className="font-semibold text-slate-200">
                        {session.provider_id || 'No provider'} • {session.game_id || 'Idle'}
                      </span>
                      <span className="font-mono text-[11px] text-slate-400">
                        {session.open_tabs_count} tab{session.open_tabs_count === 1 ? '' : 's'}
                      </span>
                    </div>
                    <div className="mt-1 flex items-center justify-between text-xs text-slate-400">
                      <span className="truncate">{session.strategy_name || 'No active rule'}</span>
                      <span className="shrink-0 font-mono text-slate-300">
                        Step {session.current_step}/{session.max_steps}
                      </span>
                    </div>
                  </div>

                  {/* Compact Per-Tab State Chips */}
                  {session.tab_summaries && session.tab_summaries.length > 0 && (
                    <div className="mt-2.5 flex flex-wrap gap-1.5">
                      {session.tab_summaries.map((tab) => (
                        <span
                          key={tab.tab_id}
                          className={`rounded-md border px-2 py-0.5 font-mono text-[10px] font-semibold ${
                            TAB_CHIP_STYLES[tab.tab_state] || TAB_CHIP_STYLES.IDLE
                          }`}
                        >
                          {tab.provider_id} • {tab.tab_state} (S{tab.martingale_step}/{tab.max_steps} •{' '}
                          {formatSignedProfit(tab.slice_pnl)})
                        </span>
                      ))}
                    </div>
                  )}

                  {/* Balance & Profit */}
                  <div className="mt-3 grid grid-cols-2 gap-2.5">
                    <div className="rounded-xl border border-slate-800/80 bg-obsidian/50 px-3 py-2">
                      <div className="text-[11px] text-slate-400">Live Balance</div>
                      <div className="mt-0.5 font-mono text-sm font-semibold text-white tabular-nums">
                        {formatMoney(session.live_balance)}
                      </div>
                    </div>
                    <div className="rounded-xl border border-slate-800/80 bg-obsidian/50 px-3 py-2">
                      <div className="text-[11px] text-slate-400">
                        Fleet P&amp;L
                        {session.fleet_stop_loss_remaining
                          ? ` • SL ${formatMoney(session.fleet_stop_loss_remaining)}`
                          : ''}
                      </div>
                      <div
                        className={`mt-0.5 font-mono text-sm font-semibold tabular-nums ${
                          profitNum > 0
                            ? 'text-emerald-400'
                            : profitNum < 0
                              ? 'text-red-400'
                              : 'text-slate-200'
                        }`}
                      >
                        {formatSignedProfit(profitNum)}
                      </div>
                    </div>
                  </div>

                  {/* Last Event */}
                  <div className="mt-3 flex items-center justify-between gap-2 text-xs text-slate-400">
                    <span className="truncate">
                      {session.last_event_text || 'Waiting for telemetry event...'}
                    </span>
                    <span className="shrink-0 font-mono text-[11px] text-slate-500">
                      {formatRelativeTime(session.last_heartbeat_at)}
                    </span>
                  </div>
                </div>

                {/* 2-Way Remote Controls */}
                <div className="mt-4 flex items-center justify-between gap-1.5 border-t border-slate-800/80 pt-3">
                  <div className="flex items-center gap-1.5">
                    <button
                      type="button"
                      title="Remote Pause"
                      onClick={() =>
                        setPendingCmd({ session, command: 'REMOTE_PAUSE' })
                      }
                      className="inline-flex items-center gap-1 rounded-lg border border-amber-500/30 bg-amber-500/10 px-2.5 py-1.5 text-xs font-medium text-amber-300 transition hover:bg-amber-500/20"
                    >
                      <PauseCircle className="h-3.5 w-3.5" />
                      Pause
                    </button>
                    <button
                      type="button"
                      title="Force Fleet Pause"
                      onClick={() =>
                        setPendingCmd({ session, command: 'FORCE_FLEET_PAUSE' })
                      }
                      className="inline-flex items-center gap-1 rounded-lg border border-orange-500/35 bg-orange-500/10 px-2 py-1.5 text-xs font-medium text-orange-300 transition hover:bg-orange-500/20"
                    >
                      <ShieldAlert className="h-3.5 w-3.5" />
                      Fleet
                    </button>
                    <button
                      type="button"
                      title="Emergency Stop"
                      onClick={() =>
                        setPendingCmd({ session, command: 'REMOTE_EMERGENCY_STOP' })
                      }
                      className="inline-flex items-center gap-1 rounded-lg border border-red-500/40 bg-red-600/15 px-2.5 py-1.5 text-xs font-semibold text-red-300 transition hover:bg-red-600/25"
                    >
                      <OctagonAlert className="h-3.5 w-3.5" />
                      Kill
                    </button>
                    <button
                      type="button"
                      title="Force Logout & Revoke JWT"
                      onClick={() =>
                        setPendingCmd({ session, command: 'FORCE_LOGOUT' })
                      }
                      className="inline-flex items-center rounded-lg border border-slate-700 bg-obsidian px-2 py-1.5 text-slate-300 transition hover:border-red-500/40 hover:text-red-300"
                    >
                      <ShieldOff className="h-3.5 w-3.5" />
                    </button>
                  </div>
                  <Link
                    to={`/users/${session.user_id}`}
                    className="inline-flex items-center gap-0.5 text-xs font-semibold text-emerald-400 hover:text-emerald-300"
                  >
                    Inspect
                    <ChevronRight className="h-3.5 w-3.5" />
                  </Link>
                </div>
              </div>
            );
          })}
        </div>
      )}

      {pendingCmd && (
        <RemoteCommandModal
          open
          username={pendingCmd.session.username}
          deviceUuid={pendingCmd.session.device_uuid}
          command={pendingCmd.command}
          isSubmitting={commandMutation.isPending}
          onCancel={() => setPendingCmd(null)}
          onConfirm={(reason) =>
            commandMutation.mutate({
              deviceUuid: pendingCmd.session.device_uuid,
              command: pendingCmd.command,
              reason,
            })
          }
        />
      )}
    </div>
  );
}
