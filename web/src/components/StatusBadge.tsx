import type { BotStatus } from '../api/types';

const STATUS_STYLES: Record<
  BotStatus,
  { bg: string; text: string; dot: string; label: string; pulse?: boolean }
> = {
  RUNNING: {
    bg: 'bg-emerald-500/15 border-emerald-500/40',
    text: 'text-emerald-300',
    dot: 'bg-emerald-400',
    label: 'RUNNING',
    pulse: true,
  },
  ONLINE_IDLE: {
    bg: 'bg-sky-500/15 border-sky-500/40',
    text: 'text-sky-300',
    dot: 'bg-sky-400',
    label: 'IDLE',
  },
  PAUSED: {
    bg: 'bg-amber-500/15 border-amber-500/40',
    text: 'text-amber-300',
    dot: 'bg-amber-400',
    label: 'PAUSED',
  },
  DESYNC_HOLD: {
    bg: 'bg-orange-500/15 border-orange-500/40',
    text: 'text-orange-300',
    dot: 'bg-orange-400',
    label: 'DESYNC HOLD',
  },
  ERROR: {
    bg: 'bg-red-600/20 border-red-500/50',
    text: 'text-red-300',
    dot: 'bg-red-500',
    label: 'ERROR',
  },
  OFFLINE: {
    bg: 'bg-slate-700/40 border-slate-600/40',
    text: 'text-slate-400',
    dot: 'bg-slate-500',
    label: 'OFFLINE',
  },
};

export function StatusBadge({ status }: { status: BotStatus }) {
  const cfg = STATUS_STYLES[status] || STATUS_STYLES.OFFLINE;
  return (
    <span
      className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-[11px] font-semibold tracking-wider ${cfg.bg} ${cfg.text}`}
    >
      <span className="relative flex h-2 w-2">
        {cfg.pulse && (
          <span
            className={`absolute inline-flex h-full w-full animate-ping rounded-full opacity-75 ${cfg.dot}`}
          />
        )}
        <span className={`relative inline-flex h-2 w-2 rounded-full ${cfg.dot}`} />
      </span>
      {cfg.label}
    </span>
  );
}
