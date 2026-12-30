import { useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import {
  AlertTriangle,
  BarChart3,
  Calendar,
  Clock,
  Download,
  Flame,
  RefreshCw,
  ShieldAlert,
  TrendingUp,
} from 'lucide-react';

import {
  downloadWorkerStreaksCsv,
  fetchWorkerStreaks,
  type StreakRecord,
  type WorkerStreakFilters,
} from '../api/workerFleet';

const THRESHOLD_PRESETS = ['1.20', '1.50', '2.00', '3.00', '5.00', '10.00'];

function formatDuration(sec: number): string {
  if (sec < 60) return `${sec}s`;
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  return `${m}m ${s}s`;
}

function formatWatDateTime(iso: string | null): { date: string; time: string } {
  if (!iso) return { date: '—', time: '—' };
  const dt = new Date(iso);
  if (Number.isNaN(dt.getTime())) return { date: iso.slice(0, 10), time: iso.slice(11, 19) };
  return {
    date: dt.toLocaleDateString('en-GB', {
      timeZone: 'Africa/Lagos',
      day: '2-digit',
      month: 'short',
      year: 'numeric',
    }),
    time: dt.toLocaleTimeString('en-GB', {
      timeZone: 'Africa/Lagos',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
      hour12: false,
    }),
  };
}

function streakStatusBadge(status: StreakRecord['status']): { label: string; cls: string } {
  if (status === 'BROKEN_EVEN') {
    return {
      label: 'BROKEN EVEN',
      cls: 'border-emerald-500/40 bg-emerald-500/15 text-emerald-300',
    };
  }
  if (status === 'ONGOING') {
    return {
      label: 'ONGOING LIVE',
      cls: 'border-amber-500/50 bg-amber-500/20 text-amber-200 animate-pulse',
    };
  }
  return {
    label: 'GAP SPLIT',
    cls: 'border-slate-600 bg-slate-800/80 text-slate-300',
  };
}

function streakLengthBadgeClass(len: number, maxSteps: number): string {
  if (len > maxSteps) return 'border-red-500/70 bg-red-600/25 text-red-200';
  if (len >= Math.max(4, maxSteps - 1)) return 'border-orange-500/50 bg-orange-500/20 text-orange-200';
  if (len >= 3) return 'border-amber-500/40 bg-amber-500/15 text-amber-200';
  return 'border-slate-700 bg-slate-800/80 text-slate-200';
}

export function OddsStreaksPanel() {
  const [thresholdInput, setThresholdInput] = useState('1.50');
  const [threshold, setThreshold] = useState('1.50');
  const [provider, setProvider] = useState('');
  const [game, setGame] = useState('');
  const [dateFrom, setDateFrom] = useState('');
  const [dateTo, setDateTo] = useState('');
  const [minStreak, setMinStreak] = useState(1);
  const [includeMock, setIncludeMock] = useState(false);
  const [exporting, setExporting] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [feedOrder, setFeedOrder] = useState<'newest' | 'oldest'>('newest');
  const [expandedStreaks, setExpandedStreaks] = useState<Record<string, boolean>>({});

  const filters: WorkerStreakFilters = {
    threshold,
    provider: provider || undefined,
    game: game || undefined,
    date_from: dateFrom || undefined,
    date_to: dateTo || undefined,
    min_streak: minStreak,
    include_mock: includeMock,
    limit: 200,
  };

  const { data, isLoading, error, refetch, isFetching } = useQuery({
    queryKey: ['worker-streaks', filters],
    queryFn: () => fetchWorkerStreaks(filters),
    refetchInterval: 10_000,
  });

  const applyThreshold = (raw: string) => {
    const cleaned = raw.trim();
    const num = Number.parseFloat(cleaned);
    if (!Number.isFinite(num) || num <= 1.0) {
      setNotice('Threshold must be a number greater than 1.00 (e.g. 1.50 or 2.00).');
      return;
    }
    setNotice(null);
    const formatted = num.toFixed(2);
    setThresholdInput(formatted);
    setThreshold(formatted);
  };

  const handleExport = async () => {
    setExporting(true);
    setNotice(null);
    try {
      const filename = await downloadWorkerStreaksCsv(filters);
      setNotice(`Exported ${filename}`);
    } catch (err) {
      setNotice(err instanceof Error ? err.message : 'CSV export failed');
    } finally {
      setExporting(false);
    }
  };

  const gameOptions = useMemo(() => {
    const set = new Set<string>();
    for (const s of data?.game_summaries ?? []) {
      if (!provider || s.provider === provider) {
        set.add(s.game);
      }
    }
    return Array.from(set).sort();
  }, [data?.game_summaries, provider]);

  const maxDistCount = useMemo(
    () => Math.max(1, ...(data?.distribution ?? []).map((d) => d.count)),
    [data?.distribution]
  );

  const ov = data?.overview;
  const maxSteps = data?.max_steps_policy ?? 6;
  const activeOngoing = (data?.game_summaries ?? []).filter((g) => g.current_streak > 0);

  return (
    <div className="space-y-5">
      {/* Header */}
      <div className="flex flex-col gap-3 rounded-2xl border border-slate-800 bg-surface p-4 sm:flex-row sm:items-center sm:justify-between">
        <div className="space-y-0.5">
          <div className="flex flex-wrap items-center gap-2">
            <BarChart3 className="h-5 w-5 text-emerald-400" />
            <h2 className="text-base font-bold text-white">Odds Streaks &amp; Break-Even Analytics</h2>
            <span className="rounded-full border border-sky-500/40 bg-sky-500/15 px-2 py-0.5 font-mono text-[10px] font-semibold text-sky-300">
              &lt; {threshold}x in a row
            </span>
          </div>
          <p className="text-xs text-slate-400">
            Exact sequential run analysis per provider &amp; game in Africa/Lagos (WAT, UTC+1). Numeric round-ID gaps split streaks automatically so missed downtime rounds never create false streaks.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            disabled={exporting || isLoading}
            onClick={() => void handleExport()}
            className="inline-flex items-center gap-1.5 rounded-xl border border-emerald-500/40 bg-emerald-500/15 px-3 py-2 text-xs font-semibold text-emerald-300 transition hover:bg-emerald-500/25 disabled:opacity-40"
          >
            <Download className="h-3.5 w-3.5" />
            {exporting ? 'Exporting...' : 'Export CSV'}
          </button>
          <button
            type="button"
            onClick={() => void refetch()}
            className="inline-flex items-center gap-1.5 rounded-xl border border-slate-700 px-3 py-2 text-xs font-semibold text-slate-200 transition hover:bg-slate-800"
          >
            <RefreshCw className={`h-3.5 w-3.5 ${isFetching ? 'animate-spin' : ''}`} />
            Refresh
          </button>
        </div>
      </div>

      {notice && (
        <div className="rounded-xl border border-emerald-500/30 bg-emerald-950/30 px-4 py-2 text-xs font-mono text-emerald-200">
          {notice}
        </div>
      )}

      {error && (
        <div className="rounded-xl border border-red-500/40 bg-red-950/30 p-3 text-xs text-red-300">
          Failed to load streak analytics: {error instanceof Error ? error.message : 'Unknown error'}
        </div>
      )}

      {/* Filter Bar */}
      <div className="rounded-2xl border border-slate-800 bg-surface p-4 space-y-3">
        <div className="flex flex-wrap items-center gap-2">
          <span className="text-[11px] font-semibold uppercase tracking-wider text-slate-400">Threshold (&lt;)</span>
          {THRESHOLD_PRESETS.map((preset) => (
            <button
              key={preset}
              type="button"
              onClick={() => applyThreshold(preset)}
              className={`rounded-lg border px-2.5 py-1 font-mono text-xs font-semibold transition ${
                threshold === preset
                  ? 'border-emerald-500/60 bg-emerald-500/20 text-emerald-300'
                  : 'border-slate-700 bg-obsidian text-slate-300 hover:border-slate-600 hover:text-white'
              }`}
            >
              &lt; {preset}x
            </button>
          ))}
          <div className="flex items-center gap-1.5 ml-auto">
            <input
              type="text"
              inputMode="decimal"
              value={thresholdInput}
              onChange={(e) => setThresholdInput(e.target.value)}
              onKeyDown={(e) => e.key === 'Enter' && applyThreshold(thresholdInput)}
              placeholder="e.g. 1.75"
              className="w-24 rounded-lg border border-slate-700 bg-obsidian px-2.5 py-1 font-mono text-xs text-white outline-none focus:border-emerald-500"
            />
            <button
              type="button"
              onClick={() => applyThreshold(thresholdInput)}
              className="rounded-lg bg-emerald-600 px-2.5 py-1 text-xs font-semibold text-white hover:bg-emerald-500"
            >
              Apply
            </button>
          </div>
        </div>

        <div className="grid gap-2.5 sm:grid-cols-2 lg:grid-cols-6">
          <label className="space-y-1 text-[11px] text-slate-400">
            <span>Provider</span>
            <select
              value={provider}
              onChange={(e) => {
                setProvider(e.target.value);
                setGame('');
              }}
              className="w-full rounded-lg border border-slate-700 bg-obsidian px-2.5 py-1.5 text-xs text-white outline-none focus:border-emerald-500"
            >
              <option value="">All Providers</option>
              <option value="bcgame">BC.Game</option>
              <option value="football">Football.com</option>
              <option value="ilotbet">iLotBet</option>
            </select>
          </label>
          <label className="space-y-1 text-[11px] text-slate-400">
            <span>Game</span>
            <select
              value={game}
              onChange={(e) => setGame(e.target.value)}
              className="w-full rounded-lg border border-slate-700 bg-obsidian px-2.5 py-1.5 text-xs text-white outline-none focus:border-emerald-500"
            >
              <option value="">All Games</option>
              {gameOptions.map((g) => (
                <option key={g} value={g}>
                  {g}
                </option>
              ))}
            </select>
          </label>
          <label className="space-y-1 text-[11px] text-slate-400">
            <span>Date From (WAT)</span>
            <input
              type="date"
              value={dateFrom}
              onChange={(e) => setDateFrom(e.target.value)}
              className="w-full rounded-lg border border-slate-700 bg-obsidian px-2.5 py-1.5 text-xs text-white outline-none focus:border-emerald-500"
            />
          </label>
          <label className="space-y-1 text-[11px] text-slate-400">
            <span>Date To (WAT)</span>
            <input
              type="date"
              value={dateTo}
              onChange={(e) => setDateTo(e.target.value)}
              className="w-full rounded-lg border border-slate-700 bg-obsidian px-2.5 py-1.5 text-xs text-white outline-none focus:border-emerald-500"
            />
          </label>
          <label className="space-y-1 text-[11px] text-slate-400">
            <span>Min Streak Length</span>
            <select
              value={minStreak}
              onChange={(e) => setMinStreak(Number.parseInt(e.target.value, 10))}
              className="w-full rounded-lg border border-slate-700 bg-obsidian px-2.5 py-1.5 text-xs text-white outline-none focus:border-emerald-500"
            >
              {[1, 2, 3, 4, 5, 6, 7, 8].map((n) => (
                <option key={n} value={n}>
                  {n}+ in a row
                </option>
              ))}
            </select>
          </label>
          <div className="flex items-end pb-1">
            <label className="inline-flex items-center gap-2 text-xs text-slate-300 cursor-pointer">
              <input
                type="checkbox"
                checked={includeMock}
                onChange={(e) => setIncludeMock(e.target.checked)}
                className="h-4 w-4 rounded border-slate-600 bg-obsidian text-emerald-500"
              />
              Include mock rows
            </label>
          </div>
        </div>
      </div>

      {isLoading ? (
        <div className="rounded-2xl border border-slate-800 bg-surface p-8 text-center text-sm text-slate-400">
          Computing sequential streaks from MariaDB...
        </div>
      ) : ov ? (
        <>
          {/* Headline KPI Cards */}
          <div className="grid gap-3 grid-cols-2 lg:grid-cols-6">
            <div className="rounded-2xl border border-slate-800 bg-surface p-3.5">
              <div className="flex items-center justify-between text-[10px] font-semibold uppercase text-slate-400">
                <span>Max In A Row</span>
                <Flame className="h-3.5 w-3.5 text-orange-400" />
              </div>
              <div className="mt-1 font-mono text-2xl font-bold text-white">{ov.max_streak}</div>
              <div className="mt-0.5 truncate text-[10px] text-slate-400">
                {ov.max_streak_detail
                  ? `${ov.max_streak_detail.provider}/${ov.max_streak_detail.game} • ${ov.max_streak_detail.date_wat}`
                  : 'No cold streaks'}
              </div>
            </div>

            <div className="rounded-2xl border border-slate-800 bg-surface p-3.5">
              <div className="flex items-center justify-between text-[10px] font-semibold uppercase text-slate-400">
                <span>Live Streak</span>
                <Clock className="h-3.5 w-3.5 text-amber-400" />
              </div>
              <div className="mt-1 font-mono text-2xl font-bold text-amber-300">
                {activeOngoing.length > 0 ? Math.max(...activeOngoing.map((g) => g.current_streak)) : 0}
              </div>
              <div className="mt-0.5 truncate text-[10px] text-slate-400">
                {activeOngoing.length > 0
                  ? activeOngoing.map((g) => `${g.game}: ${g.current_streak}`).join(' · ')
                  : 'All games clear'}
              </div>
            </div>

            <div className="rounded-2xl border border-slate-800 bg-surface p-3.5">
              <div className="text-[10px] font-semibold uppercase text-slate-400">Cold Rate (&lt; {threshold}x)</div>
              <div className="mt-1 font-mono text-2xl font-bold text-red-300">{ov.cold_rate_pct}%</div>
              <div className="mt-0.5 font-mono text-[10px] text-slate-400">
                {ov.cold_rounds} / {ov.total_rounds} rounds
              </div>
            </div>

            <div className="rounded-2xl border border-slate-800 bg-surface p-3.5">
              <div className="text-[10px] font-semibold uppercase text-slate-400">Avg Before Break</div>
              <div className="mt-1 font-mono text-2xl font-bold text-sky-300">{ov.avg_streak}</div>
              <div className="mt-0.5 text-[10px] text-slate-400">rounds per run</div>
            </div>

            <div className="rounded-2xl border border-slate-800 bg-surface p-3.5">
              <div className="flex items-center justify-between text-[10px] font-semibold uppercase text-slate-400">
                <span>Break-Evens</span>
                <TrendingUp className="h-3.5 w-3.5 text-emerald-400" />
              </div>
              <div className="mt-1 font-mono text-2xl font-bold text-emerald-300">{ov.break_even_count}</div>
              <div className="mt-0.5 font-mono text-[10px] text-slate-400">
                Hit rate: {ov.hit_rate_pct}%
              </div>
            </div>

            <div className="rounded-2xl border border-slate-800 bg-surface p-3.5">
              <div className="flex items-center justify-between text-[10px] font-semibold uppercase text-slate-400">
                <span>&gt; {maxSteps} Steps Risk</span>
                <ShieldAlert className={`h-3.5 w-3.5 ${ov.over_max_steps_count > 0 ? 'text-red-400' : 'text-emerald-400'}`} />
              </div>
              <div className={`mt-1 font-mono text-2xl font-bold ${ov.over_max_steps_count > 0 ? 'text-red-400' : 'text-emerald-300'}`}>
                {ov.over_max_steps_count}
              </div>
              <div className="mt-0.5 text-[10px] text-slate-400">
                {ov.gap_count} sequence gap{ov.gap_count === 1 ? '' : 's'}
              </div>
            </div>
          </div>

          {/* Per-Provider / Per-Game Comparison Cards */}
          <div className="grid gap-3 md:grid-cols-2 lg:grid-cols-3">
            {(data?.game_summaries ?? []).map((gs) => {
              const seen = formatWatDateTime(gs.last_seen_at);
              return (
                <div
                  key={`${gs.provider}:${gs.game}`}
                  className="rounded-2xl border border-slate-800 bg-surface p-4 space-y-3"
                >
                  <div className="flex items-start justify-between gap-2">
                    <div>
                      <div className="flex items-center gap-2">
                        <span className="text-xs font-bold uppercase text-white">{gs.provider}</span>
                        <span className="rounded border border-slate-700 bg-obsidian px-1.5 py-0.5 font-mono text-[10px] text-emerald-300">
                          {gs.game}
                        </span>
                      </div>
                      <div className="mt-0.5 font-mono text-[10px] text-slate-500">
                        Last #{gs.last_round_id} ({gs.last_multiplier}x) • {seen.time} WAT
                      </div>
                    </div>
                    <span
                      className={`rounded-full border px-2 py-0.5 font-mono text-[10px] font-semibold ${
                        gs.current_streak >= 2
                          ? 'border-amber-500/60 bg-amber-500/20 text-amber-200'
                          : gs.current_streak === 1
                            ? 'border-sky-500/40 bg-sky-500/15 text-sky-300'
                            : 'border-emerald-500/40 bg-emerald-500/15 text-emerald-300'
                      }`}
                    >
                      {gs.current_streak > 0 ? `Live: ${gs.current_streak}` : 'Clear'}
                    </span>
                  </div>

                  <div className="grid grid-cols-4 gap-2 rounded-xl bg-obsidian/70 p-2.5 text-center font-mono">
                    <div>
                      <div className="text-[9px] text-slate-500">MAX</div>
                      <div className="text-sm font-bold text-orange-300">{gs.max_streak}</div>
                    </div>
                    <div>
                      <div className="text-[9px] text-slate-500">AVG</div>
                      <div className="text-sm font-bold text-sky-300">{gs.avg_streak}</div>
                    </div>
                    <div>
                      <div className="text-[9px] text-slate-500">COLD %</div>
                      <div className="text-sm font-bold text-red-300">{gs.cold_rate_pct}%</div>
                    </div>
                    <div>
                      <div className="text-[9px] text-slate-500">ROUNDS</div>
                      <div className="text-sm font-bold text-white">{gs.total_rounds}</div>
                    </div>
                  </div>

                  {gs.current_streak_multipliers.length > 0 ? (
                    <div className="flex flex-wrap items-center gap-1 font-mono text-[10px]">
                      <span className="text-slate-500">Now:</span>
                      {gs.current_streak_multipliers.map((m, idx) => (
                        <span
                          key={idx}
                          className="rounded border border-red-500/40 bg-red-500/15 px-1.5 py-0.5 text-red-300"
                        >
                          {m}x
                        </span>
                      ))}
                    </div>
                  ) : gs.last_streak && gs.last_streak.multipliers.length > 0 ? (
                    <div className="flex flex-wrap items-center gap-1 font-mono text-[10px]">
                      <span className="text-slate-500">Last &lt;{threshold}x:</span>
                      {gs.last_streak.multipliers.slice(0, 8).map((m, idx) => (
                        <span
                          key={idx}
                          className="rounded border border-red-500/30 bg-red-500/10 px-1.5 py-0.5 text-red-300/90"
                        >
                          {m}x
                        </span>
                      ))}
                      {gs.last_streak.multipliers.length > 8 && (
                        <span className="text-slate-500">+{gs.last_streak.multipliers.length - 8}</span>
                      )}
                      {gs.last_streak.break_even_multiplier && (
                        <>
                          <span className="text-slate-500">→</span>
                          <span className="rounded border border-emerald-500/40 bg-emerald-500/15 px-1.5 py-0.5 font-semibold text-emerald-300">
                            {gs.last_streak.break_even_multiplier}x
                          </span>
                        </>
                      )}
                    </div>
                  ) : null}

                  {gs.gap_count > 0 && (
                    <div className="inline-flex items-center gap-1 text-[10px] text-amber-300/90">
                      <AlertTriangle className="h-3 w-3" />
                      {gs.gap_count} downtime gap{gs.gap_count === 1 ? '' : 's'} excluded from streaks
                    </div>
                  )}
                </div>
              );
            })}
          </div>

          {/* Distribution Chart + Martingale Step Survival */}
          <div className="grid gap-4 lg:grid-cols-2">
            <div className="rounded-2xl border border-slate-800 bg-surface p-4 space-y-3">
              <div className="flex items-center justify-between">
                <h3 className="text-sm font-bold text-white">Streak Length Distribution (&lt; {threshold}x)</h3>
                <span className="font-mono text-[10px] text-slate-400">{ov.total_streaks} total runs</span>
              </div>
              <div className="space-y-2">
                {(data?.distribution ?? []).map((row) => {
                  const widthPct = Math.max(row.count > 0 ? 3 : 0, (row.count / maxDistCount) * 100);
                  const isHigh = row.bucket === '8+' || Number.parseInt(row.bucket, 10) >= maxSteps;
                  return (
                    <div key={row.bucket} className="grid grid-cols-[54px_1fr_92px] items-center gap-2 text-xs font-mono">
                      <span className="text-slate-300">{row.bucket} row</span>
                      <div className="h-5 overflow-hidden rounded-md bg-obsidian">
                        <div
                          className={`h-full rounded-md transition-all ${
                            isHigh
                              ? 'bg-gradient-to-r from-red-600 to-orange-500'
                              : Number.parseInt(row.bucket, 10) >= 3
                                ? 'bg-gradient-to-r from-amber-500 to-yellow-400'
                                : 'bg-gradient-to-r from-emerald-600 to-emerald-400'
                          }`}
                          style={{ width: `${widthPct}%` }}
                        />
                      </div>
                      <span className="text-right text-[11px] text-slate-300">
                        {row.count} <span className="text-slate-500">({row.pct}%)</span>
                      </span>
                    </div>
                  );
                })}
              </div>
            </div>

            <div className="rounded-2xl border border-slate-800 bg-surface p-4 space-y-3">
              <div className="flex items-center justify-between">
                <h3 className="text-sm font-bold text-white">Break-Even Survival vs Policy (Max {maxSteps} Steps)</h3>
                <span className="font-mono text-[10px] text-emerald-300">{ov.break_even_count} completed</span>
              </div>
              <div className="overflow-x-auto">
                <table className="w-full text-left text-xs font-mono">
                  <thead className="border-b border-slate-800 text-[10px] text-slate-400">
                    <tr>
                      <th className="py-1.5 pr-3">Length</th>
                      <th className="py-1.5 pr-3">Policy Stake</th>
                      <th className="py-1.5 pr-3">Broke Even</th>
                      <th className="py-1.5 pr-3">Clear %</th>
                      <th className="py-1.5 text-right">Continued Past</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-800/60">
                    {(data?.step_survival ?? []).map((row) => (
                      <tr key={row.step}>
                        <td className="py-1.5 pr-3 text-slate-200">{row.step} in a row</td>
                        <td className="py-1.5 pr-3 text-slate-400">
                          {row.stake_ngn ? `₦${row.stake_ngn}` : '—'}
                        </td>
                        <td className="py-1.5 pr-3 text-emerald-300">{row.exact_count}</td>
                        <td className="py-1.5 pr-3 text-slate-300">{row.clear_pct}%</td>
                        <td className={`py-1.5 text-right ${row.exceeded_count > 0 && row.step >= maxSteps ? 'text-red-400 font-bold' : 'text-amber-300'}`}>
                          {row.exceeded_count} ({row.exceed_pct}%)
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          </div>

          {/* Daily Trend Table (Africa/Lagos) */}
          {(data?.daily_breakdown ?? []).length > 0 && (
            <div className="rounded-2xl border border-slate-800 bg-surface p-4 space-y-3">
              <div className="flex items-center gap-2">
                <Calendar className="h-4 w-4 text-sky-400" />
                <h3 className="text-sm font-bold text-white">Daily Performance (Africa/Lagos)</h3>
              </div>
              <div className="overflow-x-auto">
                <table className="w-full text-left text-xs font-mono">
                  <thead className="border-b border-slate-800 text-[10px] text-slate-400">
                    <tr>
                      <th className="py-2 pr-4">Date (WAT)</th>
                      <th className="py-2 pr-4">Rounds</th>
                      <th className="py-2 pr-4">Cold (&lt; {threshold}x)</th>
                      <th className="py-2 pr-4">Cold %</th>
                      <th className="py-2 pr-4">Streaks</th>
                      <th className="py-2 pr-4">Max Run</th>
                      <th className="py-2 pr-4">Avg Run</th>
                      <th className="py-2 text-right">&gt; {maxSteps} Risk</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-800/60">
                    {(data?.daily_breakdown ?? []).map((d) => (
                      <tr key={d.date}>
                        <td className="py-2 pr-4 text-white">{d.date}</td>
                        <td className="py-2 pr-4 text-slate-300">{d.total_rounds}</td>
                        <td className="py-2 pr-4 text-red-300">{d.cold_rounds}</td>
                        <td className="py-2 pr-4 text-slate-300">{d.cold_rate_pct}%</td>
                        <td className="py-2 pr-4 text-slate-300">{d.streak_count}</td>
                        <td className="py-2 pr-4 font-bold text-orange-300">{d.max_streak}</td>
                        <td className="py-2 pr-4 text-sky-300">{d.avg_streak}</td>
                        <td className={`py-2 text-right ${d.over_max_steps_count > 0 ? 'text-red-400 font-bold' : 'text-emerald-400'}`}>
                          {d.over_max_steps_count}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          )}

          {/* Chronological <threshold Odds Stream ("How They Came") */}
          {(() => {
            const rawEvents = data?.cold_events ?? [];
            const orderedEvents = feedOrder === 'oldest' ? [...rawEvents].reverse() : rawEvents;
            return (
              <div className="rounded-2xl border border-slate-800 bg-surface p-4 space-y-3">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div>
                    <h3 className="text-sm font-bold text-white">
                      &lt; {threshold}x Odds — How They Came ({orderedEvents.length}
                      {ov.matching_cold_events !== undefined ? ` of ${ov.matching_cold_events}` : ''})
                    </h3>
                    <p className="text-[11px] text-slate-400">
                      Every individual round below {threshold}x in exact arrival order, showing its step inside the run and the break-even odd that followed.
                    </p>
                  </div>
                  <div className="inline-flex rounded-lg border border-slate-700 bg-obsidian p-0.5 text-[11px] font-semibold">
                    <button
                      type="button"
                      onClick={() => setFeedOrder('newest')}
                      className={`rounded-md px-2.5 py-1 transition ${
                        feedOrder === 'newest' ? 'bg-emerald-500/20 text-emerald-300' : 'text-slate-400 hover:text-white'
                      }`}
                    >
                      Newest First
                    </button>
                    <button
                      type="button"
                      onClick={() => setFeedOrder('oldest')}
                      className={`rounded-md px-2.5 py-1 transition ${
                        feedOrder === 'oldest' ? 'bg-emerald-500/20 text-emerald-300' : 'text-slate-400 hover:text-white'
                      }`}
                    >
                      Oldest First
                    </button>
                  </div>
                </div>

                {orderedEvents.length === 0 ? (
                  <div className="rounded-xl border border-slate-800 bg-obsidian/50 p-5 text-center text-xs text-slate-400">
                    No &lt; {threshold}x rounds match the current filters.
                  </div>
                ) : (
                  <>
                    {/* Compact visual flow strip */}
                    <div className="flex flex-wrap items-center gap-1 rounded-xl border border-slate-800/80 bg-obsidian/60 p-2.5 font-mono text-[10px]">
                      {orderedEvents.slice(0, 48).map((ev, i) => (
                        <span
                          key={`${ev.provider}:${ev.game}:${ev.round_id}:${i}`}
                          title={`${ev.provider}/${ev.game} #${ev.round_id} • ${formatWatDateTime(ev.at).date} ${formatWatDateTime(ev.at).time} WAT (step #${ev.run_index} of ${ev.run_length}${ev.break_even_multiplier ? ` → BE ${ev.break_even_multiplier}x` : ''})`}
                          className={`inline-flex items-center gap-0.5 rounded border px-1.5 py-0.5 ${
                            ev.run_index >= maxSteps
                              ? 'border-red-500/70 bg-red-600/25 text-red-200 font-bold'
                              : ev.run_length >= 3
                                ? 'border-amber-500/45 bg-amber-500/15 text-amber-200'
                                : 'border-red-500/35 bg-red-500/10 text-red-300'
                          }`}
                        >
                          {ev.multiplier}x
                          <span className="text-[8px] opacity-65">({ev.run_index}/{ev.run_length})</span>
                        </span>
                      ))}
                      {orderedEvents.length > 48 && (
                        <span className="px-1 text-slate-500">+{orderedEvents.length - 48} more below</span>
                      )}
                    </div>

                    <div className="max-h-72 overflow-auto rounded-xl border border-slate-800/70">
                      <table className="w-full text-left text-xs">
                        <thead className="sticky top-0 border-b border-slate-800 bg-obsidian text-[10px] uppercase text-slate-400">
                          <tr>
                            <th className="py-2 pl-3 pr-3">#</th>
                            <th className="py-2 pr-3">Date &amp; Time (WAT)</th>
                            <th className="py-2 pr-3">Provider / Game</th>
                            <th className="py-2 pr-3">Round ID</th>
                            <th className="py-2 pr-3">Odd (&lt; {threshold}x)</th>
                            <th className="py-2 pr-3">Position in Run</th>
                            <th className="py-2 pr-3 text-right">Break-Even Outcome</th>
                          </tr>
                        </thead>
                        <tbody className="divide-y divide-slate-800/60 font-mono text-[11px]">
                          {orderedEvents.map((ev, i) => {
                            const fmt = formatWatDateTime(ev.at);
                            return (
                              <tr key={`${ev.provider}:${ev.game}:${ev.round_id}:${i}`} className="hover:bg-slate-800/30">
                                <td className="py-1.5 pl-3 pr-3 text-slate-500">{i + 1}</td>
                                <td className="py-1.5 pr-3 whitespace-nowrap text-slate-300">
                                  {fmt.date} <span className="text-slate-500">{fmt.time}</span>
                                </td>
                                <td className="py-1.5 pr-3 whitespace-nowrap">
                                  <span className="font-sans font-bold uppercase text-white">{ev.provider}</span>{' '}
                                  <span className="text-[10px] text-emerald-300">{ev.game}</span>
                                </td>
                                <td className="py-1.5 pr-3 text-slate-400">#{ev.round_id}</td>
                                <td className="py-1.5 pr-3">
                                  <span className="rounded border border-red-500/40 bg-red-500/15 px-1.5 py-0.5 font-bold text-red-300">
                                    {ev.multiplier}x
                                  </span>
                                </td>
                                <td className="py-1.5 pr-3 text-amber-200">
                                  #{ev.run_index} of {ev.run_length}
                                </td>
                                <td className="py-1.5 pr-3 text-right whitespace-nowrap">
                                  {ev.break_even_multiplier ? (
                                    <span className="rounded border border-emerald-500/40 bg-emerald-500/15 px-1.5 py-0.5 text-emerald-300">
                                      BE {ev.break_even_multiplier}x (#{ev.break_even_round_id})
                                    </span>
                                  ) : ev.run_status === 'ONGOING' ? (
                                    <span className="text-amber-300">ONGOING</span>
                                  ) : (
                                    <span className="text-slate-400">GAP SPLIT</span>
                                  )}
                                </td>
                              </tr>
                            );
                          })}
                        </tbody>
                      </table>
                    </div>
                  </>
                )}
              </div>
            );
          })()}

          {/* Detailed Streak Event Log */}
          <div className="rounded-2xl border border-slate-800 bg-surface p-4 space-y-3">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <h3 className="text-sm font-bold text-white">
                Streak Log Before Break-Even ({data?.streaks.length ?? 0} of {ov.matching_streak_rows})
              </h3>
              <span className="text-[11px] text-slate-400">
                Red = &lt; {threshold}x sequence in order arrived • Green = Break-Even recovery round
              </span>
            </div>

            {(data?.streaks ?? []).length === 0 ? (
              <div className="rounded-xl border border-slate-800 bg-obsidian/50 p-6 text-center text-xs text-slate-400">
                No streaks match the current filters. Lower Min Streak or adjust the threshold/date range.
              </div>
            ) : (
              <div className="overflow-x-auto">
                <table className="w-full text-left text-xs">
                  <thead className="border-b border-slate-800 text-[10px] uppercase text-slate-400">
                    <tr>
                      <th className="py-2 pr-3">Date &amp; Time (WAT)</th>
                      <th className="py-2 pr-3">Provider / Game</th>
                      <th className="py-2 pr-3">Run</th>
                      <th className="py-2 pr-3">Status</th>
                      <th className="py-2 pr-3">&lt; {threshold}x Odds (How They Came) → Break-Even</th>
                      <th className="py-2 pr-3">Rounds</th>
                      <th className="py-2 text-right">Duration</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-800/70">
                    {(data?.streaks ?? []).map((st, idx) => {
                      const rowKey = `${st.provider}:${st.game}:${st.start_round_id}:${idx}`;
                      const startFmt = formatWatDateTime(st.start_at);
                      const badge = streakStatusBadge(st.status);
                      const isExpanded = Boolean(expandedStreaks[rowKey]);
                      const entries = st.round_entries ?? [];
                      const visibleMults = isExpanded || st.multipliers.length <= 20
                        ? st.multipliers
                        : st.multipliers.slice(0, 20);
                      return (
                        <tr key={rowKey} className="align-top">
                          <td className="py-2.5 pr-3 whitespace-nowrap font-mono text-[11px]">
                            <div className="text-slate-200">{startFmt.date}</div>
                            <div className="text-slate-500">{startFmt.time}</div>
                          </td>
                          <td className="py-2.5 pr-3 whitespace-nowrap">
                            <div className="text-[11px] font-bold uppercase text-white">{st.provider}</div>
                            <div className="font-mono text-[10px] text-emerald-300">{st.game}</div>
                          </td>
                          <td className="py-2.5 pr-3 whitespace-nowrap">
                            <span
                              className={`inline-flex rounded-lg border px-2 py-0.5 font-mono text-xs font-bold ${streakLengthBadgeClass(
                                st.length,
                                maxSteps
                              )}`}
                            >
                              {st.length}x row
                            </span>
                          </td>
                          <td className="py-2.5 pr-3 whitespace-nowrap">
                            <span className={`inline-flex rounded-full border px-2 py-0.5 text-[9px] font-semibold ${badge.cls}`}>
                              {badge.label}
                            </span>
                          </td>
                          <td className="py-2.5 pr-3 min-w-[240px]">
                            <div className="flex flex-wrap items-center gap-1 font-mono text-[10px]">
                              {visibleMults.map((m, mi) => {
                                const ent = entries[mi];
                                const titleText = ent
                                  ? `#${ent.round_id} • ${formatWatDateTime(ent.at).time} WAT (step ${mi + 1})`
                                  : `Step ${mi + 1}`;
                                return (
                                  <span
                                    key={mi}
                                    title={titleText}
                                    className="inline-flex items-center gap-0.5 rounded border border-red-500/35 bg-red-500/15 px-1.5 py-0.5 text-red-300"
                                  >
                                    <span className="text-[8px] text-red-400/75">{mi + 1}:</span>
                                    {m}x
                                  </span>
                                );
                              })}
                              {st.multipliers.length > 20 && (
                                <button
                                  type="button"
                                  onClick={() =>
                                    setExpandedStreaks((prev) => ({ ...prev, [rowKey]: !prev[rowKey] }))
                                  }
                                  className="rounded border border-slate-700 bg-obsidian px-1.5 py-0.5 text-[10px] text-sky-300 hover:border-sky-500/50"
                                >
                                  {isExpanded ? 'Collapse' : `+${st.multipliers.length - 20} more`}
                                </button>
                              )}
                              {st.break_even_multiplier && (
                                <>
                                  <span className="text-slate-500">→</span>
                                  <span
                                    title={st.break_even_at ? `Break-even #${st.break_even_round_id} • ${formatWatDateTime(st.break_even_at).time} WAT` : undefined}
                                    className="rounded border border-emerald-500/50 bg-emerald-500/20 px-1.5 py-0.5 font-bold text-emerald-300"
                                  >
                                    {st.break_even_multiplier}x
                                  </span>
                                </>
                              )}
                            </div>
                          </td>
                          <td className="py-2.5 pr-3 whitespace-nowrap font-mono text-[10px] text-slate-400">
                            #{st.start_round_id} → #{st.break_even_round_id ?? st.end_round_id}
                          </td>
                          <td className="py-2.5 whitespace-nowrap text-right font-mono text-[11px] text-slate-400">
                            {formatDuration(st.duration_sec)}
                          </td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        </>
      ) : null}
    </div>
  );
}
