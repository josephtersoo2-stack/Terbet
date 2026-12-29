import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Database, Download, RefreshCw } from 'lucide-react';

import {
  downloadWorkerFeedsExport,
  fetchWorkerFeeds,
  type WorkerFeedFilters,
} from '../api/workerFleet';

function multBadgeClass(raw: string): string {
  const v = Number.parseFloat(raw);
  if (Number.isNaN(v)) return 'text-slate-300 bg-slate-800 border-slate-700';
  if (v < 1.5) return 'text-red-300 bg-red-500/15 border-red-500/30';
  if (v >= 5.0) return 'text-amber-300 bg-amber-500/15 border-amber-500/30';
  return 'text-emerald-300 bg-emerald-500/15 border-emerald-500/30';
}

export function OddsFeedsPanel() {
  const [provider, setProvider] = useState('');
  const [game, setGame] = useState('');
  const [dateFrom, setDateFrom] = useState('');
  const [dateTo, setDateTo] = useState('');
  const [exporting, setExporting] = useState<'csv' | 'json' | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const filters: WorkerFeedFilters = {
    provider: provider || undefined,
    game: game || undefined,
    date_from: dateFrom || undefined,
    date_to: dateTo || undefined,
    limit: 150,
  };

  const { data, isLoading, error, refetch, isFetching } = useQuery({
    queryKey: ['worker-feeds', filters],
    queryFn: () => fetchWorkerFeeds(filters),
    refetchInterval: 5_000,
  });

  const handleExport = async (fmt: 'csv' | 'json') => {
    setExporting(fmt);
    setNotice(null);
    try {
      const filename = await downloadWorkerFeedsExport(fmt, {
        provider: provider || undefined,
        game: game || undefined,
        date_from: dateFrom || undefined,
        date_to: dateTo || undefined,
      });
      setNotice(`Downloaded ${filename}`);
    } catch (err) {
      setNotice(err instanceof Error ? err.message : 'Export failed');
    } finally {
      setExporting(null);
    }
  };

  const gameOptions = Array.from(
    new Set(
      (data?.summary ?? [])
        .filter((s) => !provider || s.provider === provider)
        .map((s) => s.game)
    )
  ).sort();

  return (
    <div className="space-y-5">
      {/* Summary Header */}
      <div className="flex flex-col gap-3 rounded-2xl border border-slate-800 bg-surface p-4 sm:flex-row sm:items-center sm:justify-between">
        <div className="space-y-0.5">
          <div className="flex items-center gap-2">
            <Database className="h-5 w-5 text-emerald-400" />
            <h2 className="text-base font-bold text-white">Live Odds Feeds &amp; Export</h2>
          </div>
          <p className="text-xs text-slate-400">
            Every round streamed from running browsers is saved idempotently in MariaDB (ProviderRoundHistory).
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            disabled={exporting !== null}
            onClick={() => void handleExport('csv')}
            className="inline-flex items-center gap-1.5 rounded-xl border border-emerald-500/40 bg-emerald-500/15 px-3 py-2 text-xs font-semibold text-emerald-300 transition hover:bg-emerald-500/25 disabled:opacity-40"
          >
            <Download className="h-3.5 w-3.5" />
            {exporting === 'csv' ? 'Exporting...' : 'Export CSV'}
          </button>
          <button
            type="button"
            disabled={exporting !== null}
            onClick={() => void handleExport('json')}
            className="inline-flex items-center gap-1.5 rounded-xl border border-sky-500/40 bg-sky-500/15 px-3 py-2 text-xs font-semibold text-sky-300 transition hover:bg-sky-500/25 disabled:opacity-40"
          >
            <Download className="h-3.5 w-3.5" />
            {exporting === 'json' ? 'Exporting...' : 'Export JSON'}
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
          Failed to load odds feeds: {error instanceof Error ? error.message : 'Unknown error'}
        </div>
      )}

      {/* Per-Game Feed Cards */}
      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
        {(data?.summary ?? []).map((item) => {
          const isSelected = provider === item.provider && game === item.game;
          return (
            <button
              key={`${item.provider}:${item.game}`}
              type="button"
              onClick={() => {
                if (isSelected) {
                  setProvider('');
                  setGame('');
                } else {
                  setProvider(item.provider);
                  setGame(item.game);
                }
              }}
              className={`rounded-2xl border p-4 text-left transition ${
                isSelected
                  ? 'border-emerald-500/60 bg-emerald-950/25'
                  : 'border-slate-800 bg-surface hover:border-slate-600'
              }`}
            >
              <div className="flex items-center justify-between gap-2">
                <div className="min-w-0">
                  <div className="text-[11px] font-bold uppercase tracking-wider text-slate-400">
                    {item.provider}
                  </div>
                  <div className="truncate text-sm font-bold text-white">{item.game}</div>
                </div>
                {item.latest_multiplier && (
                  <span
                    className={`rounded-lg border px-2 py-1 font-mono text-xs font-bold ${multBadgeClass(
                      item.latest_multiplier
                    )}`}
                  >
                    {item.latest_multiplier}x
                  </span>
                )}
              </div>
              <div className="mt-3 flex items-center justify-between text-[11px] text-slate-400">
                <span className="font-mono text-slate-200">
                  {item.total_rounds.toLocaleString()} rounds
                </span>
                <span>
                  {item.last_seen_at
                    ? new Date(item.last_seen_at).toLocaleTimeString()
                    : '—'}
                </span>
              </div>
            </button>
          );
        })}
        {!isLoading && (!data?.summary || data.summary.length === 0) && (
          <div className="col-span-full rounded-2xl border border-slate-800 bg-surface p-6 text-center text-xs text-slate-500">
            No odds rounds saved yet. Start your browsers from Live Monitor to begin streaming feeds.
          </div>
        )}
      </div>

      {/* Filters */}
      <div className="grid gap-3 rounded-2xl border border-slate-800 bg-surface p-4 sm:grid-cols-2 lg:grid-cols-4">
        <label className="space-y-1 text-xs">
          <span className="font-medium text-slate-400">Provider</span>
          <select
            value={provider}
            onChange={(e) => {
              setProvider(e.target.value);
              setGame('');
            }}
            className="w-full rounded-xl border border-slate-700 bg-obsidian px-3 py-2 text-xs text-white outline-none focus:border-emerald-500"
          >
            <option value="">All providers</option>
            <option value="bcgame">BC.Game</option>
            <option value="football">Football.com</option>
            <option value="ilotbet">iLotBet</option>
          </select>
        </label>

        <label className="space-y-1 text-xs">
          <span className="font-medium text-slate-400">Game</span>
          <select
            value={game}
            onChange={(e) => setGame(e.target.value)}
            className="w-full rounded-xl border border-slate-700 bg-obsidian px-3 py-2 text-xs text-white outline-none focus:border-emerald-500"
          >
            <option value="">All games</option>
            {gameOptions.map((g) => (
              <option key={g} value={g}>
                {g}
              </option>
            ))}
          </select>
        </label>

        <label className="space-y-1 text-xs">
          <span className="font-medium text-slate-400">From Date</span>
          <input
            type="date"
            value={dateFrom}
            onChange={(e) => setDateFrom(e.target.value)}
            className="w-full rounded-xl border border-slate-700 bg-obsidian px-3 py-2 text-xs text-white outline-none focus:border-emerald-500"
          />
        </label>

        <label className="space-y-1 text-xs">
          <span className="font-medium text-slate-400">To Date</span>
          <input
            type="date"
            value={dateTo}
            onChange={(e) => setDateTo(e.target.value)}
            className="w-full rounded-xl border border-slate-700 bg-obsidian px-3 py-2 text-xs text-white outline-none focus:border-emerald-500"
          />
        </label>
      </div>

      {/* Rounds Table */}
      <div className="rounded-2xl border border-slate-800 bg-surface p-4">
        <div className="mb-3 flex items-center justify-between gap-2 text-xs">
          <h3 className="font-bold text-white">Saved Rounds History</h3>
          <span className="font-mono text-slate-400">
            Showing {data?.rounds.length ?? 0} of {(data?.total_matching ?? 0).toLocaleString()}
          </span>
        </div>

        <div className="overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead className="border-b border-slate-800 text-[11px] text-slate-400">
              <tr>
                <th className="py-2 pr-4">Provider</th>
                <th className="py-2 pr-4">Game</th>
                <th className="py-2 pr-4">Round ID</th>
                <th className="py-2 pr-4">Crash Odd</th>
                <th className="py-2 pr-4">Source</th>
                <th className="py-2 pr-4">Status</th>
                <th className="py-2">Saved At</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-800/70 font-mono">
              {(data?.rounds ?? []).map((r) => (
                <tr key={r.id}>
                  <td className="py-2 pr-4 uppercase text-slate-300">{r.provider}</td>
                  <td className="py-2 pr-4 text-slate-200">{r.game}</td>
                  <td className="py-2 pr-4 text-slate-400">{r.round_id}</td>
                  <td className="py-2 pr-4">
                    <span
                      className={`inline-block rounded border px-1.5 py-0.5 font-bold ${multBadgeClass(
                        r.crash_multiplier
                      )}`}
                    >
                      {r.crash_multiplier}x
                    </span>
                  </td>
                  <td className="py-2 pr-4 text-slate-400">{r.data_source}</td>
                  <td className="py-2 pr-4 text-emerald-400">{r.validity_status}</td>
                  <td className="py-2 text-slate-500">
                    {new Date(r.created_at).toLocaleString()}
                  </td>
                </tr>
              ))}
              {!isLoading && (!data?.rounds || data.rounds.length === 0) && (
                <tr>
                  <td colSpan={7} className="py-6 text-center font-sans text-slate-500">
                    No matching rounds found for the selected filters.
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
}
