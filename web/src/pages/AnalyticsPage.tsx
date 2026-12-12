import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import {
  Area,
  AreaChart,
  Bar,
  BarChart,
  CartesianGrid,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { Download, Loader2, TrendingDown, TrendingUp, Trophy, Users } from 'lucide-react';

import { downloadAnalyticsCsv, fetchAnalyticsOverview } from '../api/endpoints';
import { HeatmapCalendar } from '../components/HeatmapCalendar';

function formatNaira(raw: string | number): string {
  const num = typeof raw === 'number' ? raw : Number.parseFloat(raw || '0');
  if (Number.isNaN(num)) return '₦0';
  const sign = num < 0 ? '-' : '';
  return `${sign}₦${Math.abs(num).toLocaleString('en-NG', {
    minimumFractionDigits: 0,
    maximumFractionDigits: 2,
  })}`;
}

export function AnalyticsPage() {
  const [executionMode, setExecutionMode] = useState<'ALL' | 'REAL' | 'PAPER'>('ALL');
  const [days, setDays] = useState<number>(30);
  const [exporting, setExporting] = useState(false);

  const analyticsQuery = useQuery({
    queryKey: ['analytics-overview', executionMode, days],
    queryFn: () => fetchAnalyticsOverview({ executionMode, days }),
  });

  const handleExport = async () => {
    setExporting(true);
    try {
      await downloadAnalyticsCsv({ executionMode, days });
    } finally {
      setExporting(false);
    }
  };

  const data = analyticsQuery.data;
  const netPnlNum = Number.parseFloat(data?.net_pnl || '0') || 0;

  return (
    <div className="space-y-6">
      {/* Header + Controls */}
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div>
          <h1 className="text-xl font-bold tracking-tight text-white sm:text-2xl">
            Fleet P&amp;L &amp; Provider Analytics
          </h1>
          <p className="mt-0.5 text-sm text-slate-400">
            Aggregated win rate, drawdown, sportsbook ROI breakdown, and ledger CSV export.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <div className="inline-flex rounded-xl border border-slate-800 bg-surface p-1">
            {(['ALL', 'REAL', 'PAPER'] as const).map((m) => (
              <button
                key={m}
                type="button"
                onClick={() => setExecutionMode(m)}
                className={`rounded-lg px-2.5 py-1 text-xs font-semibold transition ${
                  executionMode === m
                    ? 'bg-emerald-500/20 text-emerald-300'
                    : 'text-slate-400 hover:text-slate-200'
                }`}
              >
                {m}
              </button>
            ))}
          </div>

          <div className="inline-flex rounded-xl border border-slate-800 bg-surface p-1">
            {[7, 30, 90].map((d) => (
              <button
                key={d}
                type="button"
                onClick={() => setDays(d)}
                className={`rounded-lg px-2.5 py-1 text-xs font-semibold transition ${
                  days === d
                    ? 'bg-emerald-500/20 text-emerald-300'
                    : 'text-slate-400 hover:text-slate-200'
                }`}
              >
                {d}d
              </button>
            ))}
          </div>

          <button
            type="button"
            disabled={exporting}
            onClick={() => void handleExport()}
            className="inline-flex items-center gap-1.5 rounded-xl bg-emerald-600 px-3.5 py-2 text-xs font-semibold text-white shadow-lg transition hover:bg-emerald-500 disabled:opacity-60"
          >
            {exporting ? (
              <Loader2 className="h-3.5 w-3.5 animate-spin" />
            ) : (
              <Download className="h-3.5 w-3.5" />
            )}
            Export CSV
          </button>
        </div>
      </div>

      {analyticsQuery.isLoading ? (
        <div className="grid gap-4 md:grid-cols-4">
          {[1, 2, 3, 4].map((i) => (
            <div key={i} className="h-28 animate-pulse rounded-2xl bg-surface" />
          ))}
        </div>
      ) : analyticsQuery.isError || !data ? (
        <div className="rounded-2xl border border-red-500/40 bg-red-950/30 p-6 text-sm text-red-200">
          Failed to load analytics overview.
        </div>
      ) : (
        <>
          {/* KPI Row */}
          <div className="grid grid-cols-2 gap-3 lg:grid-cols-4">
            <div className="rounded-2xl border border-slate-800 bg-surface p-4">
              <div className="flex items-center justify-between text-xs text-slate-400">
                <span>Net Fleet P&amp;L</span>
                <TrendingUp
                  className={`h-4 w-4 ${netPnlNum >= 0 ? 'text-emerald-400' : 'text-red-400'}`}
                />
              </div>
              <div
                className={`mt-2 font-mono text-2xl font-bold tabular-nums ${
                  netPnlNum >= 0 ? 'text-emerald-400' : 'text-red-400'
                }`}
              >
                {formatNaira(netPnlNum)}
              </div>
              <div className="mt-1 font-mono text-[11px] text-slate-400">
                ROI {data.roi_pct}% • Staked {formatNaira(data.total_staked)}
              </div>
            </div>

            <div className="rounded-2xl border border-slate-800 bg-surface p-4">
              <div className="flex items-center justify-between text-xs text-slate-400">
                <span>Win Rate</span>
                <Trophy className="h-4 w-4 text-emerald-400" />
              </div>
              <div className="mt-2 font-mono text-2xl font-bold text-white tabular-nums">
                {data.win_rate_pct}%
              </div>
              <div className="mt-1 font-mono text-[11px] text-slate-400">
                {data.wins}W / {data.losses}L ({data.total_bets} bets)
              </div>
            </div>

            <div className="rounded-2xl border border-slate-800 bg-surface p-4">
              <div className="flex items-center justify-between text-xs text-slate-400">
                <span>Max Drawdown</span>
                <TrendingDown className="h-4 w-4 text-red-400" />
              </div>
              <div className="mt-2 font-mono text-2xl font-bold text-red-300 tabular-nums">
                {formatNaira(data.max_drawdown)}
              </div>
              <div className="mt-1 text-[11px] text-slate-400">
                Peak-to-trough ({data.window_days}d window)
              </div>
            </div>

            <div className="rounded-2xl border border-slate-800 bg-surface p-4">
              <div className="flex items-center justify-between text-xs text-slate-400">
                <span>Seat Utilization</span>
                <Users className="h-4 w-4 text-sky-400" />
              </div>
              <div className="mt-2 font-mono text-2xl font-bold text-white tabular-nums">
                {data.active_seats} / {data.max_seats}
              </div>
              <div className="mt-2 h-1.5 w-full overflow-hidden rounded-full bg-slate-800">
                <div
                  className="h-full rounded-full bg-emerald-500"
                  style={{
                    width: `${Math.min(
                      100,
                      Math.round((data.active_seats / Math.max(1, data.max_seats)) * 100)
                    )}%`,
                  }}
                />
              </div>
            </div>
          </div>

          {/* Charts Row */}
          <div className="grid gap-4 lg:grid-cols-3">
            <div className="rounded-2xl border border-slate-800 bg-surface p-5 lg:col-span-2">
              <h2 className="text-sm font-semibold text-white">Cumulative Equity Curve (₦)</h2>
              <div className="mt-4 h-64">
                {data.daily_pnl.length === 0 ? (
                  <div className="flex h-full items-center justify-center text-sm text-slate-500">
                    No ledger history in this period yet.
                  </div>
                ) : (
                  <ResponsiveContainer width="100%" height="100%">
                    <AreaChart data={data.daily_pnl}>
                      <defs>
                        <linearGradient id="pnlGrad" x1="0" y1="0" x2="0" y2="1">
                          <stop offset="5%" stopColor="#10B981" stopOpacity={0.35} />
                          <stop offset="95%" stopColor="#10B981" stopOpacity={0.0} />
                        </linearGradient>
                      </defs>
                      <CartesianGrid strokeDasharray="3 3" stroke="#1E293B" />
                      <XAxis
                        dataKey="date"
                        stroke="#64748B"
                        tick={{ fontSize: 11 }}
                        tickFormatter={(v: string) => v.slice(5)}
                      />
                      <YAxis stroke="#64748B" tick={{ fontSize: 11 }} />
                      <Tooltip
                        contentStyle={{
                          backgroundColor: '#0B0F14',
                          borderColor: '#334155',
                          borderRadius: '12px',
                          fontSize: '12px',
                        }}
                      />
                      <Area
                        type="monotone"
                        dataKey="cumulative_pnl"
                        name="Cumulative P&L"
                        stroke="#10B981"
                        strokeWidth={2}
                        fill="url(#pnlGrad)"
                      />
                    </AreaChart>
                  </ResponsiveContainer>
                )}
              </div>
            </div>

            <div className="rounded-2xl border border-slate-800 bg-surface p-5">
              <h2 className="mb-4 text-sm font-semibold text-white">Monthly Hit / Miss Heatmap</h2>
              <HeatmapCalendar days={data.monthly_heatmap} />
            </div>
          </div>

          {/* Provider Breakdown */}
          <div className="grid gap-4 lg:grid-cols-2">
            <div className="rounded-2xl border border-slate-800 bg-surface p-5">
              <h2 className="text-sm font-semibold text-white">Net P&amp;L by Sportsbook</h2>
              <div className="mt-4 h-60">
                {data.by_provider.length === 0 ? (
                  <div className="flex h-full items-center justify-center text-sm text-slate-500">
                    No sportsbook data yet.
                  </div>
                ) : (
                  <ResponsiveContainer width="100%" height="100%">
                    <BarChart
                      data={data.by_provider.map((p) => ({
                        ...p,
                        net_pnl_num: Number.parseFloat(p.net_pnl) || 0,
                      }))}
                    >
                      <CartesianGrid strokeDasharray="3 3" stroke="#1E293B" />
                      <XAxis dataKey="provider_id" stroke="#64748B" tick={{ fontSize: 11 }} />
                      <YAxis stroke="#64748B" tick={{ fontSize: 11 }} />
                      <Tooltip
                        contentStyle={{
                          backgroundColor: '#0B0F14',
                          borderColor: '#334155',
                          borderRadius: '12px',
                          fontSize: '12px',
                        }}
                      />
                      <Bar dataKey="net_pnl_num" name="Net P&L (₦)" fill="#10B981" radius={[6, 6, 0, 0]} />
                    </BarChart>
                  </ResponsiveContainer>
                )}
              </div>
            </div>

            <div className="rounded-2xl border border-slate-800 bg-surface p-5">
              <h2 className="text-sm font-semibold text-white">Sportsbook ROI Table</h2>
              <div className="mt-3 overflow-x-auto">
                <table className="w-full text-left text-xs">
                  <thead>
                    <tr className="border-b border-slate-800 text-[11px] uppercase tracking-wider text-slate-400">
                      <th className="py-2 pr-3">Provider</th>
                      <th className="py-2 pr-3 text-right">Bets</th>
                      <th className="py-2 pr-3 text-right">Win %</th>
                      <th className="py-2 pr-3 text-right">Net P&amp;L</th>
                      <th className="py-2 text-right">ROI</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-800/70 font-mono">
                    {data.by_provider.length === 0 ? (
                      <tr>
                        <td colSpan={5} className="py-6 text-center font-sans text-slate-500">
                          No provider records in window.
                        </td>
                      </tr>
                    ) : (
                      data.by_provider.map((p) => (
                        <tr key={p.provider_id}>
                          <td className="py-2.5 pr-3 font-sans font-medium text-slate-200">
                            {p.provider_id}
                          </td>
                          <td className="py-2.5 pr-3 text-right text-slate-300">{p.bets}</td>
                          <td className="py-2.5 pr-3 text-right text-slate-300">
                            {p.win_rate_pct}%
                          </td>
                          <td
                            className={`py-2.5 pr-3 text-right font-semibold ${
                              Number.parseFloat(p.net_pnl) >= 0
                                ? 'text-emerald-400'
                                : 'text-red-400'
                            }`}
                          >
                            {formatNaira(p.net_pnl)}
                          </td>
                          <td className="py-2.5 text-right text-slate-200">{p.roi_pct}%</td>
                        </tr>
                      ))
                    )}
                  </tbody>
                </table>
              </div>
            </div>
          </div>
        </>
      )}
    </div>
  );
}
