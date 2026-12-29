import { useEffect, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Activity,
  Camera,
  Cpu,
  Database,
  HardDrive,
  LogIn,
  OctagonAlert,
  PauseCircle,
  Play,
  PlayCircle,
  Power,
  RefreshCw,
  Server,
  ShieldAlert,
  SlidersHorizontal,
  Wifi,
  WifiOff,
  Wrench,
  X,
} from 'lucide-react';

import {
  fetchAuthorizedSnapshotBlobUrl,
  fetchWorkerDashboardOverview,
  sendWorkerDashboardCommand,
  type TabTelemetry,
  type WorkerAccountSummary,
  type WorkerCommandType,
  type WorkerSnapshotMeta,
} from '../api/workerFleet';
import { OddsFeedsPanel } from '../components/OddsFeedsPanel';
import { ProviderLoginModal } from '../components/ProviderLoginModal';
import { VpsFleetSettingsPanel } from '../components/VpsFleetSettingsPanel';
import { useAblyWorkerFleet } from '../hooks/useAblyWorkerFleet';

function formatUptime(sec: number): string {
  const h = Math.floor(sec / 3600);
  const m = Math.floor((sec % 3600) / 60);
  return `${h}h ${m}m`;
}

function stateBadgeClass(state: string): string {
  if (state === 'OBSERVING' || state === 'IN_LADDER' || state === 'BET_ACCEPTED') {
    return 'border-emerald-500/40 bg-emerald-500/15 text-emerald-300';
  }
  if (state === 'TRIGGER_READY' || state === 'PAUSED' || state === 'SLICE_LOCKED' || state === 'FLEET_LOCKED') {
    return 'border-amber-500/40 bg-amber-500/15 text-amber-300';
  }
  return 'border-red-500/40 bg-red-500/15 text-red-300';
}

function modeBadgeClass(mode: string): string {
  if (mode === 'LIVE') return 'bg-red-500/20 text-red-300 border-red-500/40';
  if (mode === 'PAPER') return 'bg-sky-500/20 text-sky-300 border-sky-500/40';
  return 'bg-slate-700/60 text-slate-300 border-slate-600/60';
}

function SnapshotThumb({
  snapshot,
  onOpen,
}: {
  snapshot: WorkerSnapshotMeta;
  onOpen: (meta: WorkerSnapshotMeta, url: string) => void;
}) {
  const [blobUrl, setBlobUrl] = useState<string | null>(null);
  const [err, setErr] = useState<string | null>(null);

  useEffect(() => {
    let active = true;
    let created: string | null = null;
    fetchAuthorizedSnapshotBlobUrl(snapshot.image_url)
      .then((u) => {
        if (!active) {
          URL.revokeObjectURL(u);
          return;
        }
        created = u;
        setBlobUrl(u);
      })
      .catch((e) => {
        if (active) setErr(e instanceof Error ? e.message : 'Failed to load');
      });
    return () => {
      active = false;
      if (created) URL.revokeObjectURL(created);
    };
  }, [snapshot.image_url]);

  return (
    <button
      type="button"
      onClick={() => blobUrl && onOpen(snapshot, blobUrl)}
      className="group overflow-hidden rounded-xl border border-slate-800 bg-obsidian/70 text-left transition hover:border-emerald-500/40"
    >
      <div className="flex h-28 items-center justify-center bg-slate-900/80">
        {blobUrl ? (
          <img
            src={blobUrl}
            alt={`${snapshot.provider} ${snapshot.game}`}
            className="h-full w-full object-cover transition group-hover:scale-[1.02]"
          />
        ) : (
          <span className="text-[11px] text-slate-500">{err || 'Loading JPEG...'}</span>
        )}
      </div>
      <div className="p-2">
        <div className="flex items-center justify-between gap-2 text-[11px] font-semibold text-slate-200">
          <span className="truncate">
            {snapshot.provider || 'fleet'}/{snapshot.game || 'tab'}
          </span>
          <span className="rounded bg-slate-800 px-1.5 py-0.5 text-[10px] text-amber-300">
            {snapshot.trigger_reason}
          </span>
        </div>
        <div className="mt-0.5 text-[10px] text-slate-500">
          {new Date(snapshot.captured_at).toLocaleString()}
        </div>
      </div>
    </button>
  );
}

export function VpsFleetPage() {
  const queryClient = useQueryClient();
  const [activeTab, setActiveTab] = useState<'monitor' | 'feeds' | 'settings'>('monitor');
  const [drawerOpen, setDrawerOpen] = useState(false);
  const [preview, setPreview] = useState<{ meta: WorkerSnapshotMeta; url: string } | null>(null);
  const [toast, setToast] = useState<string | null>(null);
  const [loginProvider, setLoginProvider] = useState<string | null>(null);
  const [selectedProviders, setSelectedProviders] = useState<Record<string, { selected: boolean; game_1: string; game_2: string }>>({
    bcgame: { selected: true, game_1: 'crash', game_2: '' },
    football: { selected: true, game_1: 'super_hero', game_2: 'aviator' },
    ilotbet: { selected: false, game_1: 'best_aviator', game_2: 'aviator' },
  });
  const [selectionSeeded, setSelectionSeeded] = useState(false);

  const { relayMode, presentWorkers, liveTicks, lastAck, clearLastAck } = useAblyWorkerFleet(true);

  const { data, isLoading, error, refetch } = useQuery({
    queryKey: ['worker-dashboard-overview'],
    queryFn: fetchWorkerDashboardOverview,
    refetchInterval: relayMode === 'connected' ? 15_000 : 4_000,
  });

  useEffect(() => {
    if (selectionSeeded || !data?.policy?.providers.length) return;
    const next: Record<string, { selected: boolean; game_1: string; game_2: string }> = {};
    for (const p of data.policy.providers) {
      next[p.provider] = {
        selected: p.enabled,
        game_1: p.game_1 || '',
        game_2: p.game_2 || '',
      };
    }
    setSelectedProviders((prev) => ({ ...prev, ...next }));
    setSelectionSeeded(true);
  }, [data?.policy?.providers, selectionSeeded]);

  const commandMutation = useMutation({
    mutationFn: sendWorkerDashboardCommand,
    onSuccess: (cmd) => {
      setToast(`Dispatched ${cmd.command_type} (${cmd.status}) to ${cmd.worker_id}`);
      void queryClient.invalidateQueries({ queryKey: ['worker-dashboard-overview'] });
    },
    onError: (err) => {
      setToast(err instanceof Error ? `Command failed: ${err.message}` : 'Command failed');
    },
  });

  const primaryWorker = data?.workers[0] ?? null;
  const workerId = primaryWorker?.worker_id ?? '';
  const isPresentOnAbly = Boolean(workerId && presentWorkers.includes(workerId));
  const isOnline = Boolean(primaryWorker && (primaryWorker.is_online || isPresentOnAbly));

  const policy = data?.policy ?? null;
  const exposureUsed = Number.parseFloat(data?.fleet_summary.exposure_used_ngn || '0') || 0;
  const stopLossLimit = Number.parseFloat(policy?.effective_fleet_daily_stop_loss || '0') || 0;
  const exposurePct = stopLossLimit > 0 ? Math.min(100, (exposureUsed / stopLossLimit) * 100) : 0;

  const fleetPnl = Number.parseFloat(data?.fleet_summary.fleet_daily_pnl_ngn || '0') || 0;
  const profitTarget = Number.parseFloat(policy?.effective_fleet_daily_profit_target || '0') || 0;
  const targetPct = profitTarget > 0 ? Math.min(100, Math.max(0, (fleetPnl / profitTarget) * 100)) : 0;

  const dispatch = (
    command_type: WorkerCommandType,
    payload_json: Record<string, unknown> = {},
    confirmText?: string
  ) => {
    if (!workerId) return;
    if (confirmText && !window.confirm(confirmText)) return;
    commandMutation.mutate({ worker_id: workerId, command_type, payload_json });
  };

  const accountsByProvider = new Map<string, WorkerAccountSummary>();
  for (const acc of data?.accounts ?? []) {
    accountsByProvider.set(acc.provider, acc);
  }

  const handleLaunchSelected = () => {
    const targets = Object.entries(selectedProviders)
      .filter(([, cfg]) => cfg.selected)
      .map(([provider, cfg]) => ({
        provider,
        game_1: cfg.game_1,
        game_2: cfg.game_2,
      }));
    if (targets.length === 0) {
      setToast('Select at least one provider before starting browsers.');
      return;
    }
    dispatch('LAUNCH_BROWSERS', { providers: targets, stop_unselected: false });
  };

  return (
    <div className="space-y-6">
      {/* Top Mobile-Friendly View Switcher */}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="inline-flex flex-wrap rounded-xl border border-slate-800 bg-surface p-1">
          <button
            type="button"
            onClick={() => setActiveTab('monitor')}
            className={`inline-flex items-center gap-1.5 rounded-lg px-3 py-2 text-xs font-semibold transition ${
              activeTab === 'monitor'
                ? 'bg-emerald-500/20 text-emerald-300 border border-emerald-500/30'
                : 'text-slate-400 hover:text-white border border-transparent'
            }`}
          >
            <Activity className="h-3.5 w-3.5" />
            Live Monitor
          </button>
          <button
            type="button"
            onClick={() => setActiveTab('feeds')}
            className={`inline-flex items-center gap-1.5 rounded-lg px-3 py-2 text-xs font-semibold transition ${
              activeTab === 'feeds'
                ? 'bg-emerald-500/20 text-emerald-300 border border-emerald-500/30'
                : 'text-slate-400 hover:text-white border border-transparent'
            }`}
          >
            <Database className="h-3.5 w-3.5" />
            Odds Feeds
          </button>
          <button
            type="button"
            onClick={() => setActiveTab('settings')}
            className={`inline-flex items-center gap-1.5 rounded-lg px-3 py-2 text-xs font-semibold transition ${
              activeTab === 'settings'
                ? 'bg-emerald-500/20 text-emerald-300 border border-emerald-500/30'
                : 'text-slate-400 hover:text-white border border-transparent'
            }`}
          >
            <SlidersHorizontal className="h-3.5 w-3.5" />
            Settings
          </button>
        </div>
      </div>

      {activeTab === 'settings' ? (
        <VpsFleetSettingsPanel />
      ) : activeTab === 'feeds' ? (
        <OddsFeedsPanel />
      ) : (
        <>
          {!isLoading && !policy && (
            <div className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-amber-500/40 bg-amber-950/30 px-4 py-3 text-xs text-amber-200">
              <span>No active Fleet Policy is configured yet. Configure risk limits &amp; provider modes to arm the worker.</span>
              <button
                type="button"
                onClick={() => setActiveTab('settings')}
                className="inline-flex items-center gap-1.5 rounded-lg bg-amber-500 px-3 py-1.5 text-xs font-semibold text-obsidian hover:bg-amber-400"
              >
                <SlidersHorizontal className="h-3.5 w-3.5" />
                Configure Policy
              </button>
            </div>
          )}
      {/* Header & Worker Metrics */}
      <div className="flex flex-col gap-4 rounded-2xl border border-slate-800 bg-surface p-5 lg:flex-row lg:items-center lg:justify-between">
        <div className="space-y-1">
          <div className="flex flex-wrap items-center gap-2.5">
            <Server className="h-5 w-5 text-emerald-400" />
            <h1 className="text-lg font-bold text-white">VPS Worker Fleet</h1>
            <span
              className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-[11px] font-semibold ${
                isOnline
                  ? 'border-emerald-500/40 bg-emerald-500/15 text-emerald-300'
                  : 'border-red-500/40 bg-red-500/15 text-red-300'
              }`}
            >
              {isOnline ? <Wifi className="h-3 w-3" /> : <WifiOff className="h-3 w-3" />}
              {isOnline ? 'ONLINE' : 'OFFLINE'}
            </span>
            {primaryWorker?.is_emergency_stopped && (
              <span className="inline-flex items-center gap-1 rounded-full border border-red-500/50 bg-red-950/60 px-2.5 py-0.5 text-[11px] font-semibold text-red-300">
                <OctagonAlert className="h-3 w-3" />
                EMERGENCY STOP
              </span>
            )}
            <span className="rounded-full border border-slate-700 bg-slate-800/80 px-2.5 py-0.5 text-[10px] font-medium uppercase tracking-wider text-slate-300">
              Relay: {relayMode}
            </span>
          </div>
          {primaryWorker ? (
            <div className="flex flex-wrap gap-x-4 gap-y-1 font-mono text-xs text-slate-400">
              <span>{primaryWorker.worker_id}</span>
              <span>commit: {primaryWorker.git_commit || '—'}</span>
              <span>policy v{primaryWorker.config_version}</span>
              <span>uptime: {formatUptime(primaryWorker.uptime_sec)}</span>
              <span>
                hb age:{' '}
                {primaryWorker.heartbeat_age_sec !== null
                  ? `${primaryWorker.heartbeat_age_sec}s`
                  : 'never'}
              </span>
            </div>
          ) : (
            <p className="text-xs text-slate-400">
              No VPS worker heartbeat received yet. Start the worker or check API credentials.
            </p>
          )}
        </div>

        <div className="flex flex-wrap items-center gap-3 text-xs">
          {primaryWorker && (
            <div className="flex items-center gap-3 rounded-xl border border-slate-800 bg-obsidian/70 px-3 py-2 font-mono text-slate-300">
              <span className="inline-flex items-center gap-1">
                <Cpu className="h-3.5 w-3.5 text-emerald-400" />
                {primaryWorker.cpu_pct}%
              </span>
              <span className="inline-flex items-center gap-1">
                <Activity className="h-3.5 w-3.5 text-sky-400" />
                {primaryWorker.ram_used_mb} MB
              </span>
              <span className="inline-flex items-center gap-1">
                <HardDrive className="h-3.5 w-3.5 text-amber-400" />
                {primaryWorker.disk_used_pct}%
              </span>
            </div>
          )}
          <button
            type="button"
            onClick={() => void refetch()}
            className="inline-flex items-center gap-1.5 rounded-xl border border-slate-700 px-3 py-2 font-medium text-slate-200 transition hover:bg-slate-800"
          >
            <RefreshCw className="h-3.5 w-3.5" />
            Refresh
          </button>
          <button
            type="button"
            onClick={() => setDrawerOpen(true)}
            className="inline-flex items-center gap-1.5 rounded-xl border border-emerald-500/40 bg-emerald-500/15 px-3 py-2 font-medium text-emerald-300 transition hover:bg-emerald-500/25"
          >
            <Camera className="h-3.5 w-3.5" />
            Snapshots ({data?.snapshots.length ?? 0})
          </button>
        </div>
      </div>

      {/* ACK & Action Toasts */}
      {(toast || lastAck) && (
        <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-emerald-500/30 bg-emerald-950/30 px-4 py-2.5 text-xs text-emerald-200">
          <div className="font-mono">
            {lastAck
              ? `ACK ${lastAck.command_type}: ${lastAck.status}${
                  lastAck.round_trip_ms !== null ? ` (${lastAck.round_trip_ms} ms)` : ''
                }${lastAck.reason ? ` — ${lastAck.reason}` : ''}`
              : toast}
          </div>
          <button
            type="button"
            onClick={() => {
              setToast(null);
              clearLastAck();
            }}
            className="text-slate-400 hover:text-white"
          >
            <X className="h-3.5 w-3.5" />
          </button>
        </div>
      )}

      {error && (
        <div className="rounded-xl border border-red-500/40 bg-red-950/30 p-3 text-xs text-red-300">
          Failed to load VPS fleet overview: {error instanceof Error ? error.message : 'Unknown error'}
        </div>
      )}

      {/* Dynamic Budget & Profit Target Meters */}
      <div className="grid gap-4 md:grid-cols-2">
        <div className="rounded-2xl border border-slate-800 bg-surface p-4">
          <div className="mb-2 flex items-center justify-between text-xs">
            <span className="font-semibold text-slate-300">Fleet Exposure Budget Used</span>
            <span className="font-mono text-white">
              ₦{exposureUsed.toLocaleString()} / ₦{stopLossLimit.toLocaleString()}
            </span>
          </div>
          <div className="h-2.5 overflow-hidden rounded-full bg-slate-800">
            <div
              className={`h-full transition-all ${
                exposurePct >= 80 ? 'bg-red-500' : exposurePct >= 50 ? 'bg-amber-400' : 'bg-emerald-500'
              }`}
              style={{ width: `${exposurePct}%` }}
            />
          </div>
          <div className="mt-2 text-[11px] text-slate-400">
            Effective policy: {policy ? `${policy.name} (v${policy.config_version})` : 'Unconfigured'} • max ladder ₦
            {policy?.max_ladder_exposure_ngn ?? '—'}
          </div>
        </div>

        <div className="rounded-2xl border border-slate-800 bg-surface p-4">
          <div className="mb-2 flex items-center justify-between text-xs">
            <span className="font-semibold text-slate-300">Daily Profit Target Progress</span>
            <span className="font-mono text-white">
              ₦{fleetPnl.toLocaleString()} / ₦{profitTarget.toLocaleString()}
            </span>
          </div>
          <div className="h-2.5 overflow-hidden rounded-full bg-slate-800">
            <div
              className="h-full bg-emerald-400 transition-all"
              style={{ width: `${targetPct}%` }}
            />
          </div>
          <div className="mt-2 text-[11px] text-slate-400">
            Per-provider slice lock: ₦{policy?.effective_per_provider_profit_lock ?? '—'} • max steps:{' '}
            {policy?.effective_max_steps ?? '—'}
          </div>
        </div>
      </div>

      {/* Remote Command Bar */}
      <div className="flex flex-wrap items-center gap-2.5 rounded-2xl border border-slate-800 bg-surface p-4">
        <button
          type="button"
          disabled={!workerId || commandMutation.isPending}
          onClick={() => dispatch('PING_WORKER')}
          className="inline-flex items-center gap-1.5 rounded-xl border border-slate-700 px-3 py-2 text-xs font-semibold text-slate-200 transition hover:bg-slate-800 disabled:opacity-40"
        >
          <Activity className="h-3.5 w-3.5" />
          Ping Worker
        </button>
        <button
          type="button"
          disabled={!workerId || commandMutation.isPending}
          onClick={() => dispatch('CAPTURE_SNAPSHOT', { all_tabs: true })}
          className="inline-flex items-center gap-1.5 rounded-xl border border-slate-700 px-3 py-2 text-xs font-semibold text-slate-200 transition hover:bg-slate-800 disabled:opacity-40"
        >
          <Camera className="h-3.5 w-3.5" />
          Capture All Snapshots
        </button>
        <button
          type="button"
          disabled={!workerId || commandMutation.isPending}
          onClick={() => dispatch('FORCE_FLEET_PAUSE')}
          className="inline-flex items-center gap-1.5 rounded-xl border border-amber-500/40 bg-amber-500/15 px-3 py-2 text-xs font-semibold text-amber-300 transition hover:bg-amber-500/25 disabled:opacity-40"
        >
          <PauseCircle className="h-3.5 w-3.5" />
          Force Fleet Pause
        </button>
        <button
          type="button"
          disabled={!workerId || commandMutation.isPending}
          onClick={() => dispatch('RESUME', { manual_resume_approved: true })}
          className="inline-flex items-center gap-1.5 rounded-xl border border-emerald-500/40 bg-emerald-500/15 px-3 py-2 text-xs font-semibold text-emerald-300 transition hover:bg-emerald-500/25 disabled:opacity-40"
        >
          <PlayCircle className="h-3.5 w-3.5" />
          Resume
        </button>
        <button
          type="button"
          disabled={!workerId || commandMutation.isPending}
          onClick={() =>
            dispatch(
              'EMERGENCY_STOP',
              { reason: 'dashboard_operator' },
              'Trigger EMERGENCY STOP across the entire VPS worker fleet?'
            )
          }
          className="ml-auto inline-flex items-center gap-1.5 rounded-xl border border-red-500/50 bg-red-600/20 px-3 py-2 text-xs font-semibold text-red-300 transition hover:bg-red-600/35 disabled:opacity-40"
        >
          <ShieldAlert className="h-3.5 w-3.5" />
          Emergency Stop
        </button>
      </div>

      {/* Step-by-Step Admin Browser & Panel Workflow (No Terminal Needed) */}
      <div className="rounded-2xl border border-emerald-500/30 bg-surface p-4 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 className="text-sm font-bold text-white">Browser Launch &amp; Panel Setup Workflow</h2>
            <p className="text-[11px] text-slate-400">
              1) Select providers &amp; games and launch in background (odds stream &amp; save to DB immediately) → 2) Setup &amp; verify panels with your config → 3) Start working.
            </p>
          </div>
          <button
            type="button"
            onClick={() => setActiveTab('feeds')}
            className="inline-flex items-center gap-1.5 rounded-lg border border-sky-500/40 bg-sky-500/15 px-2.5 py-1.5 text-[11px] font-semibold text-sky-300 hover:bg-sky-500/25"
          >
            <Database className="h-3.5 w-3.5" />
            View &amp; Export Odds Feeds
          </button>
        </div>

        <div className="grid gap-3 md:grid-cols-3">
          {(['bcgame', 'football', 'ilotbet'] as const).map((pid) => {
            const sel = selectedProviders[pid] ?? { selected: false, game_1: '', game_2: '' };
            return (
              <div
                key={pid}
                className={`rounded-xl border p-3 transition ${
                  sel.selected
                    ? 'border-emerald-500/50 bg-emerald-950/20'
                    : 'border-slate-800 bg-obsidian/50'
                }`}
              >
                <label className="flex items-center justify-between gap-2 text-xs font-bold uppercase text-white cursor-pointer">
                  <span className="flex items-center gap-2">
                    <input
                      type="checkbox"
                      checked={sel.selected}
                      onChange={(e) =>
                        setSelectedProviders((prev) => ({
                          ...prev,
                          [pid]: { ...sel, selected: e.target.checked },
                        }))
                      }
                      className="h-4 w-4 rounded border-slate-600 bg-obsidian text-emerald-500 focus:ring-emerald-500"
                    />
                    {pid}
                  </span>
                  <span className="text-[10px] font-mono font-normal text-slate-400">
                    {sel.game_2 ? '2 tabs' : '1 tab'}
                  </span>
                </label>
                <div className="mt-2 flex flex-wrap gap-1.5 font-mono text-[10px]">
                  {sel.game_1 && (
                    <span className="rounded border border-slate-700 bg-obsidian px-2 py-0.5 text-emerald-300">
                      {sel.game_1}
                    </span>
                  )}
                  {sel.game_2 && (
                    <span className="rounded border border-slate-700 bg-obsidian px-2 py-0.5 text-sky-300">
                      {sel.game_2}
                    </span>
                  )}
                </div>
              </div>
            );
          })}
        </div>

        <div className="flex flex-wrap items-center gap-2.5">
          <button
            type="button"
            disabled={!workerId || commandMutation.isPending}
            onClick={handleLaunchSelected}
            className="inline-flex items-center gap-1.5 rounded-xl bg-emerald-600 px-3.5 py-2 text-xs font-semibold text-white transition hover:bg-emerald-500 disabled:opacity-40"
          >
            <Play className="h-3.5 w-3.5" />
            1. Start Selected Browsers
          </button>
          <button
            type="button"
            disabled={!workerId || commandMutation.isPending}
            onClick={() => dispatch('SETUP_PANELS', { sync_config: true })}
            className="inline-flex items-center gap-1.5 rounded-xl border border-sky-500/40 bg-sky-500/15 px-3.5 py-2 text-xs font-semibold text-sky-200 transition hover:bg-sky-500/25 disabled:opacity-40"
          >
            <Wrench className="h-3.5 w-3.5" />
            2. Setup Panels &amp; Verify
          </button>
          <button
            type="button"
            disabled={!workerId || commandMutation.isPending}
            onClick={() =>
              dispatch(
                'START_WORKING',
                { manual_resume_approved: true },
                'Start working with your current active policy & provider modes?'
              )
            }
            className="inline-flex items-center gap-1.5 rounded-xl border border-emerald-500/50 bg-emerald-500/20 px-3.5 py-2 text-xs font-semibold text-emerald-200 transition hover:bg-emerald-500/30 disabled:opacity-40"
          >
            <PlayCircle className="h-3.5 w-3.5" />
            3. Start Working
          </button>
        </div>
      </div>

      {/* Live Provider Cards & Per-Tab Status */}
      {isLoading ? (
        <div className="rounded-2xl border border-slate-800 bg-surface p-8 text-center text-sm text-slate-400">
          Loading VPS fleet telemetry...
        </div>
      ) : (
        <div className="grid gap-4 lg:grid-cols-3">
          {(policy?.providers.length
            ? policy.providers.map((p) => p.provider)
            : Array.from(accountsByProvider.keys())
          ).map((providerId) => {
            const provCfg = policy?.providers.find((p) => p.provider === providerId);
            const acc = accountsByProvider.get(providerId);
            const g1 = (acc?.tab1_game || provCfg?.game_1 || '').trim();
            const g2 = (acc ? acc.tab2_game : provCfg?.game_2 ?? '').trim();
            const tick1 = g1 ? liveTicks[`${providerId}:${g1}`] : undefined;
            const tick2 = g2 ? liveTicks[`${providerId}:${g2}`] : undefined;
            const tel1: TabTelemetry | undefined = g1 ? acc?.tab_telemetry_json?.[g1] : undefined;
            const tel2: TabTelemetry | undefined = g2 ? acc?.tab_telemetry_json?.[g2] : undefined;
            const tabs = [
              ...(g1
                ? [{ game: g1, wsAge: tick1?.ws_age_sec ?? acc?.tab1_ws_age_sec, mult: tick1?.crash_multiplier ?? tel1?.last_multiplier ?? undefined, state: tick1?.state ?? tel1?.state ?? acc?.state ?? 'STARTING', tel: tel1 }]
                : []),
              ...(g2
                ? [{ game: g2, wsAge: tick2?.ws_age_sec ?? acc?.tab2_ws_age_sec, mult: tick2?.crash_multiplier ?? tel2?.last_multiplier ?? undefined, state: tick2?.state ?? tel2?.state ?? acc?.state ?? 'STARTING', tel: tel2 }]
                : []),
            ];
            const needsLogin =
              acc?.auth_ok === false ||
              acc?.state === 'AUTH_REQUIRED' ||
              acc?.state === 'LOGIN_REQUIRED';
            const anyRunning = tabs.some((t) => t.tel?.browser_running);
            return (
              <div key={providerId} className="rounded-2xl border border-slate-800 bg-surface p-4 space-y-3">
                <div className="flex flex-wrap items-start justify-between gap-2">
                  <div>
                    <div className="flex items-center gap-2">
                      <h2 className="text-sm font-bold uppercase tracking-wide text-white">{providerId}</h2>
                      <span
                        className={`rounded-full border px-2 py-0.5 text-[10px] font-semibold ${modeBadgeClass(
                          acc?.mode || 'OBSERVE_ONLY'
                        )}`}
                      >
                        {acc?.mode || 'OBSERVE_ONLY'}
                      </span>
                    </div>
                    <div className="text-[11px] font-mono text-slate-400">
                      proxy: {acc?.proxy_exit_ip || '—'} • auth: {acc?.auth_ok === false ? 'REQUIRED' : 'OK'}
                    </div>
                  </div>
                  <div className="flex flex-wrap items-center gap-1.5">
                    <button
                      type="button"
                      onClick={() => setLoginProvider(providerId)}
                      className={`inline-flex items-center gap-1 rounded-lg border px-2 py-1 text-[10px] font-semibold transition ${
                        needsLogin
                          ? 'border-amber-400/70 bg-amber-500/20 text-amber-200 hover:bg-amber-500/30'
                          : 'border-slate-700 bg-obsidian text-slate-200 hover:bg-slate-800'
                      }`}
                    >
                      <LogIn className="h-3 w-3" />
                      Log In
                    </button>
                    <button
                      type="button"
                      disabled={!workerId || commandMutation.isPending}
                      onClick={() =>
                        dispatch('SETUP_PANELS', { provider: providerId, sync_config: true })
                      }
                      title={`Setup panels for ${providerId}`}
                      className="inline-flex items-center gap-1 rounded-lg border border-sky-500/40 bg-sky-500/10 px-2 py-1 text-[10px] font-semibold text-sky-200 hover:bg-sky-500/20 disabled:opacity-40"
                    >
                      <Wrench className="h-3 w-3" />
                      Setup
                    </button>
                    {anyRunning ? (
                      <button
                        type="button"
                        disabled={!workerId || commandMutation.isPending}
                        onClick={() => dispatch('STOP_PROVIDER', { provider: providerId })}
                        title={`Stop ${providerId} browser`}
                        className="inline-flex items-center gap-1 rounded-lg border border-red-500/40 bg-red-500/10 px-2 py-1 text-[10px] font-semibold text-red-300 hover:bg-red-500/20 disabled:opacity-40"
                      >
                        <Power className="h-3 w-3" />
                        Stop
                      </button>
                    ) : (
                      <button
                        type="button"
                        disabled={!workerId || commandMutation.isPending}
                        onClick={() =>
                          dispatch('LAUNCH_BROWSERS', {
                            providers: [{ provider: providerId, game_1: g1, game_2: g2 }],
                          })
                        }
                        title={`Start ${providerId} browser`}
                        className="inline-flex items-center gap-1 rounded-lg border border-emerald-500/40 bg-emerald-500/15 px-2 py-1 text-[10px] font-semibold text-emerald-300 hover:bg-emerald-500/25 disabled:opacity-40"
                      >
                        <Play className="h-3 w-3" />
                        Start
                      </button>
                    )}
                  </div>
                </div>

                <div className="grid grid-cols-2 gap-2 rounded-xl bg-obsidian/70 p-2.5 text-xs">
                  <div>
                    <div className="text-[10px] text-slate-500">Balance</div>
                    <div className="font-mono font-semibold text-white">₦{acc?.balance_ngn ?? '0.00'}</div>
                  </div>
                  <div>
                    <div className="text-[10px] text-slate-500">Daily P&amp;L</div>
                    <div
                      className={`font-mono font-semibold ${
                        Number.parseFloat(acc?.daily_pnl_ngn || '0') < 0 ? 'text-red-400' : 'text-emerald-400'
                      }`}
                    >
                      ₦{acc?.daily_pnl_ngn ?? '0.00'}
                    </div>
                  </div>
                </div>

                <div className="space-y-2">
                  {tabs.map((t) => {
                    const tel = t.tel;
                    const wsOk = Boolean(tel?.ws_connected || (t.wsAge && Number.parseFloat(t.wsAge) < 30));
                    return (
                      <div
                        key={t.game}
                        className="rounded-xl border border-slate-800/90 bg-obsidian/50 px-3 py-2.5 text-xs space-y-1.5"
                      >
                        <div className="flex items-center justify-between gap-2">
                          <div className="min-w-0">
                            <div className="truncate font-semibold text-slate-200">{t.game}</div>
                            <div className="font-mono text-[11px] text-slate-400">
                              {t.mult ? `${t.mult}x` : '—'} • {t.wsAge ? `${t.wsAge}s ago` : 'no frame'}
                              {tel ? ` • ${tel.rounds_captured} saved` : ''}
                            </div>
                          </div>
                          <div className="flex items-center gap-1.5">
                            <span className={`rounded-full border px-2 py-0.5 text-[10px] font-semibold ${stateBadgeClass(t.state)}`}>
                              {t.state}
                            </span>
                            <button
                              type="button"
                              title={`Pause ${providerId}/${t.game}`}
                              disabled={!workerId || commandMutation.isPending}
                              onClick={() => dispatch('PAUSE_SINGLE_TAB', { provider: providerId, game: t.game })}
                              className="rounded-lg border border-slate-700 p-1 text-slate-400 hover:bg-slate-800 hover:text-amber-300 disabled:opacity-40"
                            >
                              <PauseCircle className="h-3.5 w-3.5" />
                            </button>
                          </div>
                        </div>

                        {tel && (
                          <div className="space-y-1">
                            <div className="flex flex-wrap gap-1 font-mono text-[9px]">
                              <span className={`rounded border px-1.5 py-0.5 ${tel.browser_running ? 'border-emerald-500/40 text-emerald-300' : 'border-slate-700 text-slate-500'}`}>
                                BRW:{tel.browser_running ? 'ON' : 'OFF'}
                              </span>
                              <span className={`rounded border px-1.5 py-0.5 ${tel.game_open ? 'border-emerald-500/40 text-emerald-300' : 'border-slate-700 text-slate-500'}`}>
                                GAME:{tel.game_open ? 'OPEN' : 'NO'}
                              </span>
                              <span className={`rounded border px-1.5 py-0.5 ${wsOk ? 'border-emerald-500/40 text-emerald-300' : 'border-amber-500/40 text-amber-300'}`}>
                                WS:{tel.ws_frame_count}f
                              </span>
                              <span className={`rounded border px-1.5 py-0.5 ${tel.panel_ready ? 'border-emerald-500/40 text-emerald-300' : 'border-amber-500/40 text-amber-300'}`}>
                                PNL:{tel.panel_status}
                              </span>
                              {tel.detected_currency && (
                                <span className="rounded border border-sky-500/40 px-1.5 py-0.5 text-sky-300">
                                  {tel.detected_currency}
                                </span>
                              )}
                            </div>
                            {tel.panel_detail && (
                              <div className="truncate text-[10px] text-slate-500" title={tel.panel_detail}>
                                {tel.panel_detail}
                              </div>
                            )}
                          </div>
                        )}
                      </div>
                    );
                  })}
                </div>
              </div>
            );
          })}
        </div>
      )}

      {/* Recent Commands Audit Table */}
      <div className="rounded-2xl border border-slate-800 bg-surface p-4">
        <h3 className="mb-3 text-sm font-bold text-white">Recent Commands &amp; ACKs</h3>
        <div className="overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead className="border-b border-slate-800 text-[11px] text-slate-400">
              <tr>
                <th className="py-2 pr-4">Command</th>
                <th className="py-2 pr-4">Status</th>
                <th className="py-2 pr-4">Latency</th>
                <th className="py-2 pr-4">Issued By</th>
                <th className="py-2">Issued At</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-800/70 font-mono">
              {(data?.commands ?? []).slice(0, 10).map((cmd) => (
                <tr key={cmd.command_id}>
                  <td className="py-2 pr-4 text-slate-200">{cmd.command_type}</td>
                  <td className="py-2 pr-4">
                    <span
                      className={
                        cmd.status === 'ACKED'
                          ? 'text-emerald-400'
                          : cmd.status === 'PENDING'
                            ? 'text-amber-400'
                            : 'text-red-400'
                      }
                    >
                      {cmd.status}
                    </span>
                  </td>
                  <td className="py-2 pr-4 text-slate-400">
                    {cmd.round_trip_ms !== null ? `${cmd.round_trip_ms} ms` : '—'}
                  </td>
                  <td className="py-2 pr-4 text-slate-400">{cmd.issued_by}</td>
                  <td className="py-2 text-slate-500">
                    {cmd.issued_at ? new Date(cmd.issued_at).toLocaleString() : '—'}
                  </td>
                </tr>
              ))}
              {(!data?.commands || data.commands.length === 0) && (
                <tr>
                  <td colSpan={5} className="py-4 text-center text-slate-500">
                    No commands issued yet.
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>
      </div>

      {/* Snapshot Drawer */}
      {drawerOpen && (
        <div className="fixed inset-0 z-50 flex justify-end bg-black/70">
          <div className="flex h-full w-full max-w-lg flex-col border-l border-slate-800 bg-surface p-5">
            <div className="mb-4 flex items-center justify-between">
              <h3 className="text-sm font-bold text-white">Diagnostic Snapshots</h3>
              <button
                type="button"
                onClick={() => {
                  setDrawerOpen(false);
                  setPreview(null);
                }}
                className="rounded-lg p-1 text-slate-400 hover:bg-slate-800 hover:text-white"
              >
                <X className="h-4 w-4" />
              </button>
            </div>

            {preview && (
              <div className="mb-4 rounded-xl border border-slate-700 bg-obsidian p-2">
                <img src={preview.url} alt="Snapshot full view" className="w-full rounded-lg" />
                <div className="mt-2 flex items-center justify-between text-xs text-slate-300">
                  <span>
                    {preview.meta.provider}/{preview.meta.game} ({preview.meta.trigger_reason})
                  </span>
                  <button
                    type="button"
                    onClick={() => setPreview(null)}
                    className="text-slate-400 hover:text-white"
                  >
                    Close Preview
                  </button>
                </div>
              </div>
            )}

            <div className="grid flex-1 grid-cols-2 gap-3 overflow-y-auto">
              {(data?.snapshots ?? []).map((snap) => (
                <SnapshotThumb
                  key={snap.id}
                  snapshot={snap}
                  onOpen={(meta, url) => setPreview({ meta, url })}
                />
              ))}
              {(!data?.snapshots || data.snapshots.length === 0) && (
                <div className="col-span-2 py-8 text-center text-xs text-slate-500">
                  No diagnostic snapshots uploaded yet.
                </div>
              )}
            </div>
          </div>
        </div>
      )}
        </>
      )}

      {loginProvider && (
        <ProviderLoginModal
          provider={loginProvider}
          workerId={workerId || undefined}
          onClose={(note) => {
            setLoginProvider(null);
            if (note) setToast(note);
            void queryClient.invalidateQueries({ queryKey: ['worker-dashboard-overview'] });
          }}
        />
      )}
    </div>
  );
}
