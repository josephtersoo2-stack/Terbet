import { useState } from 'react';
import {
  AlertTriangle,
  Loader2,
  OctagonAlert,
  PauseCircle,
  RefreshCw,
  RotateCcw,
  ShieldAlert,
  ShieldOff,
  X,
} from 'lucide-react';
import type { RemoteCommandType } from '../api/types';

interface RemoteCommandModalProps {
  open: boolean;
  username: string;
  deviceUuid: string;
  command: RemoteCommandType;
  targetLabel?: string;
  isSubmitting: boolean;
  onConfirm: (reason: string) => void;
  onCancel: () => void;
}

const COMMAND_META: Record<
  RemoteCommandType,
  {
    title: string;
    description: string;
    buttonLabel: string;
    danger: boolean;
    icon: typeof OctagonAlert;
  }
> = {
  REMOTE_PAUSE: {
    title: 'Pause Subscriber Automation',
    description:
      'Sends a REMOTE_PAUSE signal over Ably to disarm active betting tabs on this device.',
    buttonLabel: 'Send Pause Signal',
    danger: false,
    icon: PauseCircle,
  },
  REMOTE_EMERGENCY_STOP: {
    title: 'Trigger Emergency Kill-Switch',
    description:
      'Immediately halts all active automation loops and locks execution on this device.',
    buttonLabel: 'Execute Emergency Stop',
    danger: true,
    icon: OctagonAlert,
  },
  PUSH_OTA_SELECTOR: {
    title: 'Push Active OTA Selector Bundle',
    description:
      'Prompts the device to immediately fetch and apply the latest active DOM selector bundle.',
    buttonLabel: 'Push OTA Update',
    danger: false,
    icon: RefreshCw,
  },
  FORCE_LOGOUT: {
    title: 'Force Logout & Revoke JWT Tokens',
    description:
      'Immediately blacklists all active refresh tokens for this subscriber and forces sign-out on the device.',
    buttonLabel: 'Revoke & Force Logout',
    danger: true,
    icon: ShieldOff,
  },
  PAUSE_SINGLE_TAB: {
    title: 'Pause Single Betting Tab',
    description:
      'Disarms and parks only the selected browser tab while keeping other open wallet tabs running.',
    buttonLabel: 'Pause Tab',
    danger: false,
    icon: PauseCircle,
  },
  RESET_TAB_STEP: {
    title: 'Reset Tab Martingale Step',
    description:
      'Resets the selected tab’s Martingale ladder back to Step 1 after current round settlement.',
    buttonLabel: 'Reset Tab Step',
    danger: false,
    icon: RotateCcw,
  },
  FORCE_FLEET_PAUSE: {
    title: 'Force Fleet Pause Across All Tabs',
    description:
      'Immediately pauses every active tab in the multi-tab fleet on this device.',
    buttonLabel: 'Force Fleet Pause',
    danger: true,
    icon: ShieldAlert,
  },
};

export function RemoteCommandModal({
  open,
  username,
  deviceUuid,
  command,
  targetLabel,
  isSubmitting,
  onConfirm,
  onCancel,
}: RemoteCommandModalProps) {
  const [reason, setReason] = useState('');

  if (!open) return null;

  const meta = COMMAND_META[command];
  const Icon = meta.icon;

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/75 p-4 backdrop-blur-sm">
      <div className="w-full max-w-md rounded-2xl border border-slate-800 bg-surface p-6 shadow-2xl">
        <div className="flex items-start justify-between gap-3">
          <div className="flex items-center gap-3">
            <div
              className={`flex h-11 w-11 items-center justify-center rounded-xl border ${
                meta.danger
                  ? 'border-red-500/40 bg-red-600/15 text-red-400'
                  : 'border-emerald-500/40 bg-emerald-500/15 text-emerald-400'
              }`}
            >
              <Icon className="h-5 w-5" />
            </div>
            <div>
              <h3 className="text-base font-semibold text-white">{meta.title}</h3>
              <p className="font-mono text-xs text-slate-400">
                {username} • {deviceUuid.slice(0, 14)}
                {targetLabel ? ` • ${targetLabel}` : ''}
              </p>
            </div>
          </div>
          <button
            type="button"
            onClick={onCancel}
            disabled={isSubmitting}
            className="rounded-lg p-1.5 text-slate-400 hover:bg-slate-800 hover:text-white"
            aria-label="Close confirmation dialog"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        <p className="mt-4 text-sm leading-relaxed text-slate-300">{meta.description}</p>

        {meta.danger && (
          <div className="mt-4 flex items-center gap-2 rounded-xl border border-red-500/30 bg-red-950/40 px-3 py-2 text-xs text-red-200">
            <AlertTriangle className="h-4 w-4 shrink-0 text-red-400" />
            <span>This action is logged in RemoteCommandLog with your admin username.</span>
          </div>
        )}

        <div className="mt-4">
          <label
            htmlFor="command-reason"
            className="block text-xs font-medium uppercase tracking-wider text-slate-400"
          >
            Audit Note (optional)
          </label>
          <input
            id="command-reason"
            type="text"
            value={reason}
            onChange={(e) => setReason(e.target.value)}
            placeholder="e.g. Sportsbook DOM change detected"
            className="mt-1.5 w-full rounded-xl border border-slate-700 bg-obsidian px-3.5 py-2.5 text-sm text-slate-100 placeholder-slate-500 focus:border-emerald-500 focus:outline-none"
          />
        </div>

        <div className="mt-6 flex items-center justify-end gap-2.5">
          <button
            type="button"
            onClick={onCancel}
            disabled={isSubmitting}
            className="rounded-xl border border-slate-700 px-4 py-2 text-sm font-medium text-slate-300 hover:bg-slate-800 disabled:opacity-50"
          >
            Cancel
          </button>
          <button
            type="button"
            disabled={isSubmitting}
            onClick={() => onConfirm(reason.trim())}
            className={`inline-flex items-center gap-2 rounded-xl px-4 py-2 text-sm font-semibold text-white shadow-lg transition disabled:opacity-50 ${
              meta.danger
                ? 'bg-crimsonAlert hover:bg-red-700'
                : 'bg-emerald-600 hover:bg-emerald-500'
            }`}
          >
            {isSubmitting && <Loader2 className="h-4 w-4 animate-spin" />}
            {meta.buttonLabel}
          </button>
        </div>
      </div>
    </div>
  );
}
