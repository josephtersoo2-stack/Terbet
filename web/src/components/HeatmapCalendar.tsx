import type { HeatmapDay } from '../api/types';

function formatNaira(val: number): string {
  const sign = val > 0 ? '+' : val < 0 ? '-' : '';
  return `${sign}₦${Math.abs(val).toLocaleString('en-NG', {
    minimumFractionDigits: 0,
    maximumFractionDigits: 0,
  })}`;
}

export function HeatmapCalendar({ days }: { days: HeatmapDay[] }) {
  const weekdayLabels = ['M', 'T', 'W', 'T', 'F', 'S', 'S'];

  return (
    <div>
      <div className="mb-2 grid grid-cols-7 gap-1.5 text-center text-[11px] font-medium uppercase tracking-wider text-slate-500">
        {weekdayLabels.map((lbl, i) => (
          <div key={i}>{lbl}</div>
        ))}
      </div>
      <div className="grid grid-cols-7 gap-1.5">
        {days.map((day) => {
          let cellClasses = 'border-slate-800 bg-obsidian/80 text-slate-500';
          if (day.status === 'HIT') {
            cellClasses =
              day.net_pnl >= 10000
                ? 'border-emerald-400/50 bg-emerald-500/35 text-emerald-100'
                : 'border-emerald-500/35 bg-emerald-500/20 text-emerald-200';
          } else if (day.status === 'MISS') {
            cellClasses =
              day.net_pnl <= -10000
                ? 'border-red-400/50 bg-red-600/35 text-red-100'
                : 'border-red-500/35 bg-red-600/20 text-red-200';
          } else if (day.status === 'FLAT') {
            cellClasses = 'border-amber-500/35 bg-amber-500/15 text-amber-200';
          }

          return (
            <div
              key={day.date}
              title={`${day.date} • ${day.bets} bet(s) • ${formatNaira(day.net_pnl)}`}
              className={`group relative flex flex-col items-center justify-center rounded-lg border px-1 py-2 text-center transition hover:scale-[1.03] ${cellClasses}`}
            >
              <span className="font-mono text-[10px] opacity-80">
                {day.date.slice(8, 10)}
              </span>
              <span className="mt-0.5 truncate font-mono text-[10px] font-semibold tabular-nums">
                {day.status === 'NONE' ? '—' : formatNaira(day.net_pnl)}
              </span>
            </div>
          );
        })}
      </div>
      <div className="mt-3 flex flex-wrap items-center justify-between gap-2 text-[11px] text-slate-400">
        <span>Last 35 days (WAT)</span>
        <div className="flex items-center gap-3">
          <span className="inline-flex items-center gap-1.5">
            <span className="h-2.5 w-2.5 rounded-sm bg-emerald-500/40 border border-emerald-400/50" />
            Hit (+P&amp;L)
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span className="h-2.5 w-2.5 rounded-sm bg-red-600/40 border border-red-400/50" />
            Miss (-P&amp;L)
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span className="h-2.5 w-2.5 rounded-sm bg-obsidian border border-slate-700" />
            Idle
          </span>
        </div>
      </div>
    </div>
  );
}
