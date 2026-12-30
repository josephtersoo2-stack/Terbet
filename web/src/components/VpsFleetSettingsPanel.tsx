import { useEffect, useId, useMemo, useState, type ReactNode } from 'react';
import {
  AlertTriangle,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Eye,
  EyeOff,
  Globe,
  Loader2,
  Save,
  ShieldAlert,
  SlidersHorizontal,
  X,
} from 'lucide-react';

import {
  PolicyValidationError,
  parseProxyQuickPaste,
  useDashboardPolicyQuery,
  useDashboardProvidersQuery,
  useSaveDashboardPolicyMutation,
  useSaveDashboardProvidersMutation,
  type DashboardFleetPolicy,
  type DashboardFleetPolicyInput,
  type DashboardProviderPolicy,
  type WorkerProviderMode,
} from '../api/workerFleet';

function computeSchedulePreview(draft: DashboardFleetPolicyInput): {
  steps: string[];
  total: string;
  warning: string | null;
} {
  const baseRaw = Number.parseFloat(draft.base_stake);
  const maxBaseRaw = Number.parseFloat(draft.max_base_stake);
  const multRaw = Number.parseFloat(draft.progression_multiplier);
  const capRaw = Number.parseFloat(draft.max_single_bet_cap);
  const stepsCount = Math.min(Math.max(1, draft.max_steps || 1), Math.max(1, draft.max_steps_ceiling || 1));

  if (!Number.isFinite(baseRaw) || baseRaw <= 0 || !Number.isFinite(multRaw) || multRaw <= 0) {
    return { steps: [], total: '0.00', warning: 'Enter positive base stake and multiplier.' };
  }

  const effectiveBase = Number.isFinite(maxBaseRaw) && maxBaseRaw > 0 ? Math.min(baseRaw, maxBaseRaw) : baseRaw;
  const steps: string[] = [];
  let sumCents = 0;
  let warning: string | null = null;

  for (let i = 1; i <= stepsCount; i += 1) {
    const val = effectiveBase * Math.pow(multRaw, i - 1);
    const cents = Math.round(val * 100);
    sumCents += cents;
    const formatted = (cents / 100).toFixed(2);
    steps.push(formatted);
    if (Number.isFinite(capRaw) && capRaw > 0 && cents / 100 > capRaw && !warning) {
      warning = `Step ${i} (₦${formatted}) exceeds max single bet cap (₦${capRaw.toFixed(2)})`;
    }
  }

  return { steps, total: (sumCents / 100).toFixed(2), warning };
}

function toEditableDraft(policy: DashboardFleetPolicy): DashboardFleetPolicyInput {
  return {
    name: policy.name,
    base_stake: policy.base_stake,
    progression_multiplier: policy.progression_multiplier,
    max_steps: policy.max_steps,
    per_provider_profit_lock: policy.per_provider_profit_lock,
    fleet_daily_profit_target: policy.fleet_daily_profit_target,
    account_daily_stop_loss: policy.account_daily_stop_loss,
    fleet_daily_stop_loss: policy.fleet_daily_stop_loss,
    max_concurrent_ladders: policy.max_concurrent_ladders,
    max_deep_ladders_step4_plus: policy.max_deep_ladders_step4_plus,
    deep_ladder_start_step: policy.deep_ladder_start_step,
    trigger_threshold_multiplier: policy.trigger_threshold_multiplier,
    auto_cashout_multiplier: policy.auto_cashout_multiplier,
    trigger_consecutive_rounds: policy.trigger_consecutive_rounds,
    snapshot_auto_step_threshold: policy.snapshot_auto_step_threshold,
    timezone_name: policy.timezone_name,
    max_base_stake: policy.max_base_stake,
    max_steps_ceiling: policy.max_steps_ceiling,
    max_single_bet_cap: policy.max_single_bet_cap,
    max_account_daily_stop_loss: policy.max_account_daily_stop_loss,
    max_fleet_daily_stop_loss: policy.max_fleet_daily_stop_loss,
    max_concurrent_ladders_ceiling: policy.max_concurrent_ladders_ceiling,
    max_deep_ladders_ceiling: policy.max_deep_ladders_ceiling,
    cold_wave_enabled: policy.cold_wave_enabled,
    cold_wave_trigger_step: policy.cold_wave_trigger_step,
    cold_wave_observation_window: policy.cold_wave_observation_window,
    cold_wave_threshold: policy.cold_wave_threshold,
    cold_wave_min_cold_count: policy.cold_wave_min_cold_count,
    cold_wave_pause_sec: policy.cold_wave_pause_sec,
    cold_wave_discard_triggers: policy.cold_wave_discard_triggers,
    cold_wave_require_manual_resume: policy.cold_wave_require_manual_resume,
    heartbeat_interval_sec: policy.heartbeat_interval_sec,
    worker_offline_threshold_sec: policy.worker_offline_threshold_sec,
    ws_stale_threshold_sec: policy.ws_stale_threshold_sec,
    connection_overlay_threshold_sec: policy.connection_overlay_threshold_sec,
    max_tab_reload_attempts: policy.max_tab_reload_attempts,
    reload_cooldown_sec: policy.reload_cooldown_sec,
  };
}

function CollapsibleSection({
  title,
  subtitle,
  open,
  onToggle,
  hasError,
  children,
}: {
  title: string;
  subtitle?: string;
  open: boolean;
  onToggle: () => void;
  hasError?: boolean;
  children: ReactNode;
}) {
  return (
    <div
      className={`rounded-2xl border bg-surface transition ${
        hasError ? 'border-red-500/50' : 'border-slate-800'
      }`}
    >
      <button
        type="button"
        onClick={onToggle}
        className="flex w-full items-center justify-between gap-3 px-4 py-3.5 text-left"
      >
        <div className="min-w-0">
          <div className="flex items-center gap-2 text-sm font-bold text-white">
            {open ? (
              <ChevronDown className="h-4 w-4 shrink-0 text-emerald-400" />
            ) : (
              <ChevronRight className="h-4 w-4 shrink-0 text-slate-500" />
            )}
            <span>{title}</span>
            {hasError && (
              <span className="rounded bg-red-500/20 px-1.5 py-0.5 text-[10px] font-semibold text-red-300">
                Needs fix
              </span>
            )}
          </div>
          {subtitle && <div className="mt-0.5 pl-6 text-xs text-slate-400">{subtitle}</div>}
        </div>
      </button>
      {open && <div className="border-t border-slate-800/80 p-4">{children}</div>}
    </div>
  );
}

function FieldInput({
  label,
  value,
  onChange,
  error,
  type = 'text',
  hint,
}: {
  label: string;
  value: string | number;
  onChange: (val: string) => void;
  error?: string[];
  type?: 'text' | 'number';
  hint?: string;
}) {
  return (
    <label className="block space-y-1">
      <span className="text-xs font-medium text-slate-300">{label}</span>
      <input
        type={type}
        value={value}
        onChange={(e) => onChange(e.target.value)}
        className={`w-full rounded-xl border bg-obsidian px-3 py-2 font-mono text-xs text-white outline-none transition focus:border-emerald-500 ${
          error?.length ? 'border-red-500/70' : 'border-slate-700'
        }`}
      />
      {hint && !error?.length && <span className="block text-[10px] text-slate-500">{hint}</span>}
      {error?.length ? (
        <span className="block text-[11px] text-red-400">{error.join(' ')}</span>
      ) : null}
    </label>
  );
}

function ToggleField({
  label,
  checked,
  onChange,
  description,
}: {
  label: string;
  checked: boolean;
  onChange: (next: boolean) => void;
  description?: string;
}) {
  return (
    <button
      type="button"
      onClick={() => onChange(!checked)}
      className="flex items-center justify-between gap-3 rounded-xl border border-slate-800 bg-obsidian/70 px-3 py-2.5 text-left transition hover:border-slate-700"
    >
      <div>
        <div className="text-xs font-medium text-slate-200">{label}</div>
        {description && <div className="text-[10px] text-slate-500">{description}</div>}
      </div>
      <span
        className={`relative inline-flex h-5 w-9 shrink-0 rounded-full transition ${
          checked ? 'bg-emerald-500' : 'bg-slate-700'
        }`}
      >
        <span
          className={`absolute top-0.5 h-4 w-4 rounded-full bg-white transition-transform ${
            checked ? 'translate-x-4' : 'translate-x-0.5'
          }`}
        />
      </span>
    </button>
  );
}

function ProviderProxySection({
  provider,
  onChange,
}: {
  provider: DashboardProviderPolicy;
  onChange: (patch: Partial<DashboardProviderPolicy>) => void;
}) {
  const uid = useId();
  const [open, setOpen] = useState(false);
  const [showPassword, setShowPassword] = useState(false);
  const [parsing, setParsing] = useState(false);
  const [parseMessage, setParseMessage] = useState<{ kind: 'ok' | 'error'; text: string } | null>(null);

  const handleParseQuickPaste = async () => {
    const raw = (provider.proxy_quick_paste || '').trim();
    if (!raw) {
      setParseMessage({ kind: 'error', text: 'Paste host:port:user:pass or http://user:pass@host:port first.' });
      return;
    }
    setParsing(true);
    setParseMessage(null);
    try {
      const parsed = await parseProxyQuickPaste(raw);
      onChange({
        proxy_enabled: true,
        proxy_server: parsed.server,
        proxy_username: parsed.username,
        proxy_password: parsed.password || provider.proxy_password || '',
        clear_proxy_password: false,
        proxy_quick_paste: '',
      });
      setParseMessage({
        kind: 'ok',
        text: 'Parsed into server, username, and password fields. Click Save Provider Settings to encrypt & apply.',
      });
    } catch (err) {
      setParseMessage({
        kind: 'error',
        text: err instanceof Error ? err.message : 'Could not parse proxy format.',
      });
    } finally {
      setParsing(false);
    }
  };

  const statusBadge = provider.proxy_enabled
    ? provider.proxy_configured
      ? 'Configured'
      : 'Enabled (incomplete)'
    : 'Direct / .env';

  return (
    <div className="rounded-xl border border-slate-800 bg-surface/60">
      <button
        type="button"
        aria-expanded={open}
        aria-controls={`${uid}-proxy-body`}
        onClick={() => setOpen((prev) => !prev)}
        className="flex w-full items-center justify-between gap-2 px-3 py-2 text-left text-xs"
      >
        <span className="flex items-center gap-1.5 font-semibold text-slate-200">
          {open ? (
            <ChevronDown className="h-3.5 w-3.5 text-emerald-400" />
          ) : (
            <ChevronRight className="h-3.5 w-3.5 text-slate-500" />
          )}
          <Globe className="h-3.5 w-3.5 text-sky-400" />
          Proxy
        </span>
        <span
          className={`rounded-full border px-2 py-0.5 text-[10px] font-semibold ${
            provider.proxy_enabled && provider.proxy_configured
              ? 'border-sky-500/40 bg-sky-500/15 text-sky-300'
              : 'border-slate-700 bg-obsidian text-slate-400'
          }`}
        >
          {statusBadge}
        </span>
      </button>

      {open && (
        <div id={`${uid}-proxy-body`} className="space-y-2.5 border-t border-slate-800 p-3">
          <ToggleField
            label="Use DB Proxy"
            description="Overrides VPS .env proxy for this provider"
            checked={Boolean(provider.proxy_enabled)}
            onChange={(next) => onChange({ proxy_enabled: next })}
          />

          <div className="space-y-1">
            <label htmlFor={`${uid}-quick`} className="block text-[11px] font-medium text-slate-300">
              Paste quick format
            </label>
            <div className="flex gap-1.5">
              <input
                id={`${uid}-quick`}
                type="text"
                autoCorrect="off"
                autoCapitalize="none"
                spellCheck={false}
                placeholder="host:port:user:pass or http://user:pass@host:port"
                value={provider.proxy_quick_paste ?? ''}
                onChange={(e) => onChange({ proxy_quick_paste: e.target.value })}
                className="min-w-0 flex-1 rounded-xl border border-slate-700 bg-obsidian px-2.5 py-1.5 font-mono text-[11px] text-white outline-none focus:border-emerald-500"
              />
              <button
                type="button"
                onClick={handleParseQuickPaste}
                disabled={parsing}
                className="inline-flex shrink-0 items-center gap-1 rounded-xl border border-sky-500/40 bg-sky-950/40 px-2.5 py-1.5 text-[11px] font-semibold text-sky-200 hover:bg-sky-900/50 disabled:opacity-50"
              >
                {parsing ? <Loader2 className="h-3 w-3 animate-spin" /> : null}
                Parse
              </button>
            </div>
            {parseMessage && (
              <div
                role="status"
                aria-live="polite"
                className={`text-[10px] ${
                  parseMessage.kind === 'ok' ? 'text-emerald-300' : 'text-red-400'
                }`}
              >
                {parseMessage.text}
              </div>
            )}
          </div>

          <div className="space-y-1">
            <label htmlFor={`${uid}-server`} className="block text-[11px] font-medium text-slate-300">
              Server
            </label>
            <input
              id={`${uid}-server`}
              type="text"
              autoCorrect="off"
              autoCapitalize="none"
              spellCheck={false}
              placeholder="http://host:port"
              value={provider.proxy_server ?? ''}
              onChange={(e) => onChange({ proxy_server: e.target.value })}
              className="w-full rounded-xl border border-slate-700 bg-obsidian px-2.5 py-1.5 font-mono text-[11px] text-white outline-none focus:border-emerald-500"
            />
          </div>

          <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
            <div className="space-y-1">
              <label htmlFor={`${uid}-user`} className="block text-[11px] font-medium text-slate-300">
                Username
              </label>
              <input
                id={`${uid}-user`}
                type="text"
                autoComplete="off"
                autoCorrect="off"
                autoCapitalize="none"
                spellCheck={false}
                value={provider.proxy_username ?? ''}
                onChange={(e) => onChange({ proxy_username: e.target.value })}
                className="w-full rounded-xl border border-slate-700 bg-obsidian px-2.5 py-1.5 font-mono text-[11px] text-white outline-none focus:border-emerald-500"
              />
            </div>

            <div className="space-y-1">
              <div className="flex items-center justify-between gap-2">
                <label htmlFor={`${uid}-pw`} className="text-[11px] font-medium text-slate-300">
                  Password
                </label>
                <button
                  type="button"
                  aria-pressed={showPassword}
                  aria-label={showPassword ? 'Hide proxy password' : 'Show proxy password'}
                  onClick={() => setShowPassword((prev) => !prev)}
                  className="inline-flex items-center gap-1 text-[10px] text-slate-400 hover:text-white"
                >
                  {showPassword ? <EyeOff className="h-3 w-3" /> : <Eye className="h-3 w-3" />}
                  {showPassword ? 'Hide' : 'Show'}
                </button>
              </div>
              <input
                id={`${uid}-pw`}
                type={showPassword ? 'text' : 'password'}
                autoComplete="new-password"
                autoCorrect="off"
                autoCapitalize="none"
                spellCheck={false}
                disabled={Boolean(provider.clear_proxy_password)}
                placeholder={
                  provider.has_proxy_password
                    ? 'Saved — leave blank to keep'
                    : 'Enter proxy password'
                }
                value={provider.proxy_password ?? ''}
                onChange={(e) => onChange({ proxy_password: e.target.value, clear_proxy_password: false })}
                className="w-full rounded-xl border border-slate-700 bg-obsidian px-2.5 py-1.5 font-mono text-[11px] text-white outline-none focus:border-emerald-500 disabled:opacity-50"
              />
            </div>
          </div>

          {provider.has_proxy_password && (
            <label className="flex cursor-pointer items-center gap-2 text-[11px] text-slate-300">
              <input
                type="checkbox"
                checked={Boolean(provider.clear_proxy_password)}
                onChange={(e) =>
                  onChange({
                    clear_proxy_password: e.target.checked,
                    proxy_password: e.target.checked ? '' : provider.proxy_password ?? '',
                  })
                }
                className="h-3.5 w-3.5 accent-red-500"
              />
              <span>Clear saved password on save</span>
            </label>
          )}

          <div className="space-y-1">
            <label htmlFor={`${uid}-bypass`} className="block text-[11px] font-medium text-slate-300">
              Bypass (optional)
            </label>
            <input
              id={`${uid}-bypass`}
              type="text"
              autoCorrect="off"
              autoCapitalize="none"
              spellCheck={false}
              placeholder="127.0.0.1,localhost"
              value={provider.proxy_bypass ?? ''}
              onChange={(e) => onChange({ proxy_bypass: e.target.value })}
              className="w-full rounded-xl border border-slate-700 bg-obsidian px-2.5 py-1.5 font-mono text-[11px] text-white outline-none focus:border-emerald-500"
            />
          </div>

          <p className="rounded-lg border border-amber-500/20 bg-amber-950/20 p-2 text-[10px] leading-relaxed text-amber-200/90">
            Chromium requires authenticated <strong>HTTP</strong> proxies (or IP-whitelisted SOCKS5 without credentials). Changing a proxy triggers a safe restart of this provider only once any open ladder finishes.
          </p>
        </div>
      )}
    </div>
  );
}

const SECTION_FIELDS = {
  progression: ['name', 'base_stake', 'progression_multiplier', 'max_steps', 'timezone_name'],
  ceilings: [
    'max_base_stake',
    'max_steps_ceiling',
    'max_single_bet_cap',
    'max_account_daily_stop_loss',
    'max_fleet_daily_stop_loss',
    'max_concurrent_ladders_ceiling',
    'max_deep_ladders_ceiling',
  ],
  targets: [
    'per_provider_profit_lock',
    'fleet_daily_profit_target',
    'account_daily_stop_loss',
    'fleet_daily_stop_loss',
    'max_concurrent_ladders',
    'max_deep_ladders_step4_plus',
    'deep_ladder_start_step',
  ],
  coldWave: [
    'trigger_threshold_multiplier',
    'auto_cashout_multiplier',
    'trigger_consecutive_rounds',
    'snapshot_auto_step_threshold',
    'cold_wave_trigger_step',
    'cold_wave_observation_window',
    'cold_wave_threshold',
    'cold_wave_min_cold_count',
    'cold_wave_pause_sec',
  ],
  watchdog: [
    'heartbeat_interval_sec',
    'worker_offline_threshold_sec',
    'ws_stale_threshold_sec',
    'connection_overlay_threshold_sec',
    'max_tab_reload_attempts',
    'reload_cooldown_sec',
  ],
};

export function VpsFleetSettingsPanel() {
  const policyQuery = useDashboardPolicyQuery(true);
  const providersQuery = useDashboardProvidersQuery(true);
  const savePolicyMutation = useSaveDashboardPolicyMutation();
  const saveProvidersMutation = useSaveDashboardProvidersMutation();

  const [draft, setDraft] = useState<DashboardFleetPolicyInput | null>(null);
  const [providersDraft, setProvidersDraft] = useState<DashboardProviderPolicy[]>([]);
  const [initialProviderModes, setInitialProviderModes] = useState<Record<string, WorkerProviderMode>>({});

  const [openSections, setOpenSections] = useState({
    progression: true,
    ceilings: false,
    targets: false,
    coldWave: false,
    watchdog: false,
    providers: true,
  });

  const [fieldErrors, setFieldErrors] = useState<Record<string, string[]>>({});
  const [providerError, setProviderError] = useState<string | null>(null);
  const [toast, setToast] = useState<{ kind: 'success' | 'error'; text: string } | null>(null);
  const [confirmLiveProviders, setConfirmLiveProviders] = useState<string[] | null>(null);

  useEffect(() => {
    const src = policyQuery.data?.policy ?? policyQuery.data?.defaults;
    if (src) {
      setDraft(toEditableDraft(src));
    }
  }, [policyQuery.data]);

  useEffect(() => {
    if (providersQuery.data?.providers) {
      setProvidersDraft(
        providersQuery.data.providers.map((p) => ({
          ...p,
          proxy_enabled: Boolean(p.proxy_enabled),
          proxy_server: p.proxy_server ?? '',
          proxy_username: p.proxy_username ?? '',
          proxy_bypass: p.proxy_bypass ?? '',
          proxy_password: '',
          clear_proxy_password: false,
          proxy_quick_paste: '',
        }))
      );
      const map: Record<string, WorkerProviderMode> = {};
      for (const p of providersQuery.data.providers) {
        map[p.provider] = p.mode;
      }
      setInitialProviderModes(map);
    }
  }, [providersQuery.data]);

  const schedulePreview = useMemo(
    () => (draft ? computeSchedulePreview(draft) : { steps: [], total: '0.00', warning: null }),
    [draft]
  );

  const toggle = (key: keyof typeof openSections) =>
    setOpenSections((prev) => ({ ...prev, [key]: !prev[key] }));

  const hasSectionError = (fields: string[]) =>
    fields.some((f) => Boolean(fieldErrors[f]?.length));

  const setStr = (key: keyof DashboardFleetPolicyInput, val: string) => {
    setDraft((prev) => (prev ? { ...prev, [key]: val } : prev));
    if (fieldErrors[key]) {
      setFieldErrors((prev) => {
        const next = { ...prev };
        delete next[key];
        return next;
      });
    }
  };

  const setInt = (key: keyof DashboardFleetPolicyInput, val: string) => {
    const parsed = Number.parseInt(val, 10);
    setDraft((prev) => (prev ? { ...prev, [key]: Number.isNaN(parsed) ? 0 : parsed } : prev));
    if (fieldErrors[key]) {
      setFieldErrors((prev) => {
        const next = { ...prev };
        delete next[key];
        return next;
      });
    }
  };

  const handleSavePolicy = () => {
    if (!draft) return;
    setFieldErrors({});
    setToast(null);
    const method = policyQuery.data?.configured ? 'PATCH' : 'PUT';
    savePolicyMutation.mutate(
      { payload: draft, method },
      {
        onSuccess: (res) => {
          const ver = res.policy?.config_version ?? '?';
          setToast({
            kind: 'success',
            text: `Fleet policy saved & published (config_version v${ver}).`,
          });
        },
        onError: (err) => {
          if (err instanceof PolicyValidationError) {
            setFieldErrors(err.fieldErrors);
            setToast({
              kind: 'error',
              text: err.message || 'Policy validation failed. Check highlighted fields.',
            });
            setOpenSections((prev) => ({
              ...prev,
              progression: prev.progression || SECTION_FIELDS.progression.some((f) => err.fieldErrors[f]?.length),
              ceilings: prev.ceilings || SECTION_FIELDS.ceilings.some((f) => err.fieldErrors[f]?.length),
              targets: prev.targets || SECTION_FIELDS.targets.some((f) => err.fieldErrors[f]?.length),
              coldWave: prev.coldWave || SECTION_FIELDS.coldWave.some((f) => err.fieldErrors[f]?.length),
              watchdog: prev.watchdog || SECTION_FIELDS.watchdog.some((f) => err.fieldErrors[f]?.length),
            }));
          } else {
            setToast({
              kind: 'error',
              text: err instanceof Error ? err.message : 'Failed to save fleet policy.',
            });
          }
        },
      }
    );
  };

  const commitProvidersSave = () => {
    setConfirmLiveProviders(null);
    setProviderError(null);
    setToast(null);
    const payload = providersDraft.map((p) => ({
      ...p,
      proxy_password: p.proxy_password || '',
      clear_proxy_password: Boolean(p.clear_proxy_password),
      proxy_quick_paste: p.proxy_quick_paste || '',
    }));
    saveProvidersMutation.mutate(payload, {
      onSuccess: (res) => {
        const map: Record<string, WorkerProviderMode> = {};
        for (const p of res.providers) map[p.provider] = p.mode;
        setInitialProviderModes(map);
        setProvidersDraft(
          res.providers.map((p) => ({
            ...p,
            proxy_enabled: Boolean(p.proxy_enabled),
            proxy_server: p.proxy_server ?? '',
            proxy_username: p.proxy_username ?? '',
            proxy_bypass: p.proxy_bypass ?? '',
            proxy_password: '',
            clear_proxy_password: false,
            proxy_quick_paste: '',
          }))
        );
        setToast({
          kind: 'success',
          text:
            res.config_version !== null
              ? `Provider policies saved & published (config_version v${res.config_version}).`
              : 'Provider policies saved.',
        });
      },
      onError: (err) => {
        if (err instanceof PolicyValidationError) {
          const fieldMsg = Object.entries(err.fieldErrors)
            .map(([k, vals]) => `${k}: ${vals.join(' ')}`)
            .join(' | ');
          const text = fieldMsg || err.message;
          setProviderError(text);
          setToast({ kind: 'error', text });
        } else {
          const msg = err instanceof Error ? err.message : 'Failed to save providers.';
          setProviderError(msg);
          setToast({ kind: 'error', text: msg });
        }
      },
    });
  };

  const handleSaveProvidersClick = () => {
    const promotedToLive = providersDraft
      .filter((p) => p.mode === 'LIVE' && initialProviderModes[p.provider] !== 'LIVE')
      .map((p) => p.provider);
    if (promotedToLive.length > 0) {
      setConfirmLiveProviders(promotedToLive);
      return;
    }
    commitProvidersSave();
  };

  const updateProvider = (index: number, patch: Partial<DashboardProviderPolicy>) => {
    setProvidersDraft((prev) =>
      prev.map((item, idx) => (idx === index ? { ...item, ...patch } : item))
    );
  };

  if (policyQuery.isLoading || !draft) {
    return (
      <div className="rounded-2xl border border-slate-800 bg-surface p-8 text-center text-sm text-slate-400">
        Loading fleet policy &amp; provider settings...
      </div>
    );
  }

  return (
    <div className="space-y-4">
      {/* Header Banner */}
      <div className="flex flex-col gap-3 rounded-2xl border border-slate-800 bg-surface p-4 sm:flex-row sm:items-center sm:justify-between">
        <div className="space-y-1">
          <div className="flex flex-wrap items-center gap-2">
            <SlidersHorizontal className="h-4 w-4 text-emerald-400" />
            <h2 className="text-sm font-bold text-white">Fleet Risk &amp; Provider Settings</h2>
            <span className="rounded-full border border-slate-700 bg-obsidian px-2 py-0.5 font-mono text-[10px] text-slate-300">
              {policyQuery.data?.configured
                ? `v${policyQuery.data.policy?.config_version}`
                : 'NOT SAVED YET'}
            </span>
          </div>
          <p className="text-xs text-slate-400">
            Zero hardcoded limits — every save writes an audit log, increments{' '}
            <code className="font-mono text-slate-300">config_version</code>, and pushes{' '}
            <code className="font-mono text-slate-300">CONFIG_UPDATED</code> to the VPS worker.
          </p>
        </div>
        <button
          type="button"
          onClick={handleSavePolicy}
          disabled={savePolicyMutation.isPending}
          className="inline-flex items-center justify-center gap-1.5 rounded-xl bg-emerald-600 px-4 py-2 text-xs font-semibold text-white transition hover:bg-emerald-500 disabled:opacity-50"
        >
          <Save className="h-3.5 w-3.5" />
          {savePolicyMutation.isPending ? 'Saving...' : 'Save Fleet Policy'}
        </button>
      </div>

      {/* Feedback Toast */}
      {toast && (
        <div
          className={`flex items-center justify-between gap-3 rounded-xl border px-4 py-2.5 text-xs ${
            toast.kind === 'success'
              ? 'border-emerald-500/40 bg-emerald-950/30 text-emerald-200'
              : 'border-red-500/40 bg-red-950/30 text-red-200'
          }`}
        >
          <div className="flex items-center gap-2">
            {toast.kind === 'success' ? (
              <CheckCircle2 className="h-4 w-4 shrink-0 text-emerald-400" />
            ) : (
              <AlertTriangle className="h-4 w-4 shrink-0 text-red-400" />
            )}
            <span>{toast.text}</span>
          </div>
          <button type="button" onClick={() => setToast(null)} className="text-slate-400 hover:text-white">
            <X className="h-3.5 w-3.5" />
          </button>
        </div>
      )}

      {fieldErrors.non_field_errors?.length ? (
        <div className="rounded-xl border border-red-500/40 bg-red-950/30 p-3 text-xs text-red-300">
          {fieldErrors.non_field_errors.join(' ')}
        </div>
      ) : null}

      {/* 1. Progression & Stakes */}
      <CollapsibleSection
        title="1. Progression & Stakes"
        subtitle="Base stake, multiplier, max steps, timezone, and live ladder schedule preview"
        open={openSections.progression}
        onToggle={() => toggle('progression')}
        hasError={hasSectionError(SECTION_FIELDS.progression)}
      >
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
          <FieldInput label="Policy Name" value={draft.name} onChange={(v) => setStr('name', v)} error={fieldErrors.name} />
          <FieldInput label="Base Stake (₦)" value={draft.base_stake} onChange={(v) => setStr('base_stake', v)} error={fieldErrors.base_stake} />
          <FieldInput label="Progression Multiplier" value={draft.progression_multiplier} onChange={(v) => setStr('progression_multiplier', v)} error={fieldErrors.progression_multiplier} />
          <FieldInput label="Max Steps" type="number" value={draft.max_steps} onChange={(v) => setInt('max_steps', v)} error={fieldErrors.max_steps} />
          <FieldInput label="Timezone (IANA)" value={draft.timezone_name} onChange={(v) => setStr('timezone_name', v)} error={fieldErrors.timezone_name} />
        </div>

        {/* Live Step Preview */}
        <div className="mt-4 rounded-xl border border-slate-800 bg-obsidian/70 p-3">
          <div className="mb-2 flex flex-wrap items-center justify-between gap-2 text-xs">
            <span className="font-semibold text-slate-300">Live Schedule Preview</span>
            <span className="rounded-full border border-emerald-500/40 bg-emerald-500/15 px-2.5 py-0.5 font-mono text-[11px] font-semibold text-emerald-300">
              Max Single-Ladder Exposure: ₦{schedulePreview.total}
            </span>
          </div>
          <div className="flex flex-wrap gap-2">
            {schedulePreview.steps.map((stake, idx) => (
              <span
                key={idx}
                className="rounded-lg border border-slate-700 bg-surface px-2.5 py-1 font-mono text-[11px] text-slate-200"
              >
                S{idx + 1}: ₦{stake}
              </span>
            ))}
          </div>
          {schedulePreview.warning && (
            <div className="mt-2 text-[11px] text-amber-300">{schedulePreview.warning}</div>
          )}
        </div>
      </CollapsibleSection>

      {/* 2. Hard Risk Ceilings */}
      <CollapsibleSection
        title="2. Hard Risk Ceilings"
        subtitle="Upper bounds enforced via min(local, ceiling) before any entry"
        open={openSections.ceilings}
        onToggle={() => toggle('ceilings')}
        hasError={hasSectionError(SECTION_FIELDS.ceilings)}
      >
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
          <FieldInput label="Max Base Stake (₦)" value={draft.max_base_stake} onChange={(v) => setStr('max_base_stake', v)} error={fieldErrors.max_base_stake} />
          <FieldInput label="Max Steps Ceiling" type="number" value={draft.max_steps_ceiling} onChange={(v) => setInt('max_steps_ceiling', v)} error={fieldErrors.max_steps_ceiling} />
          <FieldInput label="Max Single Bet Cap (₦)" value={draft.max_single_bet_cap} onChange={(v) => setStr('max_single_bet_cap', v)} error={fieldErrors.max_single_bet_cap} />
          <FieldInput label="Max Account Daily Stop-Loss (₦)" value={draft.max_account_daily_stop_loss} onChange={(v) => setStr('max_account_daily_stop_loss', v)} error={fieldErrors.max_account_daily_stop_loss} />
          <FieldInput label="Max Fleet Daily Stop-Loss (₦)" value={draft.max_fleet_daily_stop_loss} onChange={(v) => setStr('max_fleet_daily_stop_loss', v)} error={fieldErrors.max_fleet_daily_stop_loss} />
          <FieldInput label="Max Concurrent Ladders Ceiling" type="number" value={draft.max_concurrent_ladders_ceiling} onChange={(v) => setInt('max_concurrent_ladders_ceiling', v)} error={fieldErrors.max_concurrent_ladders_ceiling} />
          <FieldInput label="Max Deep Ladders Ceiling" type="number" value={draft.max_deep_ladders_ceiling} onChange={(v) => setInt('max_deep_ladders_ceiling', v)} error={fieldErrors.max_deep_ladders_ceiling} />
        </div>
      </CollapsibleSection>

      {/* 3. Targets & Concurrency */}
      <CollapsibleSection
        title="3. Targets & Concurrency"
        subtitle="Daily profit locks, stop-losses, and concurrent/deep ladder limits"
        open={openSections.targets}
        onToggle={() => toggle('targets')}
        hasError={hasSectionError(SECTION_FIELDS.targets)}
      >
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
          <FieldInput label="Per-Provider Profit Lock (₦)" value={draft.per_provider_profit_lock} onChange={(v) => setStr('per_provider_profit_lock', v)} error={fieldErrors.per_provider_profit_lock} />
          <FieldInput label="Fleet Daily Profit Target (₦)" value={draft.fleet_daily_profit_target} onChange={(v) => setStr('fleet_daily_profit_target', v)} error={fieldErrors.fleet_daily_profit_target} />
          <FieldInput label="Account Daily Stop-Loss (₦)" value={draft.account_daily_stop_loss} onChange={(v) => setStr('account_daily_stop_loss', v)} error={fieldErrors.account_daily_stop_loss} />
          <FieldInput label="Fleet Daily Stop-Loss (₦)" value={draft.fleet_daily_stop_loss} onChange={(v) => setStr('fleet_daily_stop_loss', v)} error={fieldErrors.fleet_daily_stop_loss} />
          <FieldInput label="Max Concurrent Ladders" type="number" value={draft.max_concurrent_ladders} onChange={(v) => setInt('max_concurrent_ladders', v)} error={fieldErrors.max_concurrent_ladders} />
          <FieldInput label="Max Deep Ladders (Step 4+)" type="number" value={draft.max_deep_ladders_step4_plus} onChange={(v) => setInt('max_deep_ladders_step4_plus', v)} error={fieldErrors.max_deep_ladders_step4_plus} />
          <FieldInput label="Deep Ladder Start Step" type="number" value={draft.deep_ladder_start_step} onChange={(v) => setInt('deep_ladder_start_step', v)} error={fieldErrors.deep_ladder_start_step} />
        </div>
      </CollapsibleSection>

      {/* 4. Entry & Cold-Wave Rules */}
      <CollapsibleSection
        title="4. Entry Odds, Auto Cash Out & Cold-Wave"
        subtitle="Entry crash odds (<), Auto Cash Out target, consecutive trigger count, and cold-wave pause"
        open={openSections.coldWave}
        onToggle={() => toggle('coldWave')}
        hasError={hasSectionError(SECTION_FIELDS.coldWave)}
      >
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
          <FieldInput
            label="Entry Odds (< x)"
            hint="Triggers Step 1 after consecutive crashes strictly below this odd (e.g. 2.00 = enter after crashes < 2.00x)."
            value={draft.trigger_threshold_multiplier}
            onChange={(v) => setStr('trigger_threshold_multiplier', v)}
            error={fieldErrors.trigger_threshold_multiplier}
          />
          <FieldInput
            label="Auto Cash Out Odds (x)"
            hint="Target auto cash out multiplier placed on the game panel (e.g. 1.50 = cash out at 1.50x). Must be > 1.00."
            value={draft.auto_cashout_multiplier}
            onChange={(v) => setStr('auto_cashout_multiplier', v)}
            error={fieldErrors.auto_cashout_multiplier}
          />
          <FieldInput
            label="Consecutive Low Rounds to Enter"
            hint="Rounds in a row that must crash below Entry Odds before placing Step 1."
            type="number"
            value={draft.trigger_consecutive_rounds}
            onChange={(v) => setInt('trigger_consecutive_rounds', v)}
            error={fieldErrors.trigger_consecutive_rounds}
          />
          <FieldInput
            label="Auto-Screenshot From Step"
            hint="Automatically capture a diagnostic screenshot at this step or higher."
            type="number"
            value={draft.snapshot_auto_step_threshold}
            onChange={(v) => setInt('snapshot_auto_step_threshold', v)}
            error={fieldErrors.snapshot_auto_step_threshold}
          />
          <FieldInput
            label="Cold-Wave Check From Step"
            hint="Martingale step where the cold-wave pause guard activates."
            type="number"
            value={draft.cold_wave_trigger_step}
            onChange={(v) => setInt('cold_wave_trigger_step', v)}
            error={fieldErrors.cold_wave_trigger_step}
          />
          <FieldInput
            label="Cold-Wave Lookback (rounds)"
            hint="How many recent rounds are checked for a cold streak."
            type="number"
            value={draft.cold_wave_observation_window}
            onChange={(v) => setInt('cold_wave_observation_window', v)}
            error={fieldErrors.cold_wave_observation_window}
          />
          <FieldInput
            label="Cold Round Odds (< x)"
            hint="Rounds crashing below this odd count as cold rounds."
            value={draft.cold_wave_threshold}
            onChange={(v) => setStr('cold_wave_threshold', v)}
            error={fieldErrors.cold_wave_threshold}
          />
          <FieldInput
            label="Cold Rounds Needed to Pause"
            hint="Minimum cold rounds inside the lookback window to trigger a pause."
            type="number"
            value={draft.cold_wave_min_cold_count}
            onChange={(v) => setInt('cold_wave_min_cold_count', v)}
            error={fieldErrors.cold_wave_min_cold_count}
          />
          <FieldInput
            label="Cold-Wave Pause Duration (sec)"
            hint="Pause duration before resuming (when manual resume is off)."
            type="number"
            value={draft.cold_wave_pause_sec}
            onChange={(v) => setInt('cold_wave_pause_sec', v)}
            error={fieldErrors.cold_wave_pause_sec}
          />
        </div>
        <div className="mt-3 grid gap-2 sm:grid-cols-3">
          <ToggleField
            label="Cold-Wave Guard Enabled"
            checked={draft.cold_wave_enabled}
            onChange={(v) => setDraft((prev) => (prev ? { ...prev, cold_wave_enabled: v } : prev))}
          />
          <ToggleField
            label="Discard Triggers on Resume"
            checked={draft.cold_wave_discard_triggers}
            onChange={(v) => setDraft((prev) => (prev ? { ...prev, cold_wave_discard_triggers: v } : prev))}
          />
          <ToggleField
            label="Require Manual Resume"
            checked={draft.cold_wave_require_manual_resume}
            onChange={(v) => setDraft((prev) => (prev ? { ...prev, cold_wave_require_manual_resume: v } : prev))}
          />
        </div>
      </CollapsibleSection>

      {/* 5. Watchdog & Telemetry Timers */}
      <CollapsibleSection
        title="5. Watchdog & Telemetry Timers"
        subtitle="Heartbeat interval, offline detection, WS staleness, and reload backoff"
        open={openSections.watchdog}
        onToggle={() => toggle('watchdog')}
        hasError={hasSectionError(SECTION_FIELDS.watchdog)}
      >
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
          <FieldInput label="Heartbeat Interval (sec)" type="number" value={draft.heartbeat_interval_sec} onChange={(v) => setInt('heartbeat_interval_sec', v)} error={fieldErrors.heartbeat_interval_sec} />
          <FieldInput label="Offline Threshold (sec)" type="number" value={draft.worker_offline_threshold_sec} onChange={(v) => setInt('worker_offline_threshold_sec', v)} error={fieldErrors.worker_offline_threshold_sec} />
          <FieldInput label="WS Stale Threshold (sec)" type="number" value={draft.ws_stale_threshold_sec} onChange={(v) => setInt('ws_stale_threshold_sec', v)} error={fieldErrors.ws_stale_threshold_sec} />
          <FieldInput label="Connection Overlay Threshold (sec)" type="number" value={draft.connection_overlay_threshold_sec} onChange={(v) => setInt('connection_overlay_threshold_sec', v)} error={fieldErrors.connection_overlay_threshold_sec} />
          <FieldInput label="Max Tab Reload Attempts" type="number" value={draft.max_tab_reload_attempts} onChange={(v) => setInt('max_tab_reload_attempts', v)} error={fieldErrors.max_tab_reload_attempts} />
          <FieldInput label="Reload Cooldown (sec)" type="number" value={draft.reload_cooldown_sec} onChange={(v) => setInt('reload_cooldown_sec', v)} error={fieldErrors.reload_cooldown_sec} />
        </div>
      </CollapsibleSection>

      {/* 6. Providers */}
      <CollapsibleSection
        title="Providers (bcgame, football, ilotbet)"
        subtitle="Execution modes, tab game assignments, and optional per-provider overrides"
        open={openSections.providers}
        onToggle={() => toggle('providers')}
        hasError={Boolean(providerError)}
      >
        {providerError && (
          <div className="mb-3 rounded-xl border border-red-500/40 bg-red-950/30 p-2.5 text-xs text-red-300">
            {providerError}
          </div>
        )}
        <div className="grid gap-4 lg:grid-cols-3">
          {providersDraft.map((prov, idx) => (
            <div key={prov.provider} className="space-y-3 rounded-xl border border-slate-800 bg-obsidian/60 p-3.5">
              <div className="flex items-center justify-between gap-2">
                <span className="text-sm font-bold uppercase tracking-wide text-white">{prov.provider}</span>
                <select
                  value={prov.mode}
                  onChange={(e) => updateProvider(idx, { mode: e.target.value as WorkerProviderMode })}
                  className={`rounded-lg border px-2 py-1 text-[11px] font-semibold outline-none ${
                    prov.mode === 'LIVE'
                      ? 'border-red-500/50 bg-red-950/60 text-red-300'
                      : prov.mode === 'PAPER'
                        ? 'border-sky-500/50 bg-sky-950/60 text-sky-300'
                        : 'border-slate-700 bg-surface text-slate-200'
                  }`}
                >
                  <option value="OBSERVE_ONLY">OBSERVE_ONLY</option>
                  <option value="PAPER">PAPER</option>
                  <option value="LIVE">LIVE</option>
                </select>
              </div>

              <ToggleField
                label="Enabled"
                checked={prov.enabled}
                onChange={(next) => updateProvider(idx, { enabled: next })}
              />

              <div className="grid grid-cols-2 gap-2">
                <FieldInput
                  label="Game 1"
                  value={prov.game_1}
                  onChange={(v) => updateProvider(idx, { game_1: v })}
                />
                <FieldInput
                  label="Game 2 (optional)"
                  value={prov.game_2}
                  onChange={(v) => updateProvider(idx, { game_2: v })}
                />
              </div>
              {!prov.game_2.trim() && (
                <div className="text-[10px] text-slate-500">
                  Single-tab provider: leave Game 2 blank to save RAM and skip a second WebSocket.
                </div>
              )}

              <div className="border-t border-slate-800 pt-2">
                <div className="mb-2 text-[10px] font-semibold uppercase tracking-wider text-slate-500">
                  Optional Overrides (blank = inherit policy)
                </div>
                <div className="grid grid-cols-2 gap-2">
                  <FieldInput
                    label="Base Stake (₦)"
                    value={prov.override_base_stake ?? ''}
                    onChange={(v) => updateProvider(idx, { override_base_stake: v || null })}
                  />
                  <FieldInput
                    label="Profit Lock (₦)"
                    value={prov.override_profit_lock ?? ''}
                    onChange={(v) => updateProvider(idx, { override_profit_lock: v || null })}
                  />
                  <FieldInput
                    label="Acct Stop-Loss (₦)"
                    value={prov.override_account_stop_loss ?? ''}
                    onChange={(v) => updateProvider(idx, { override_account_stop_loss: v || null })}
                  />
                  <FieldInput
                    label="Max Steps"
                    type="number"
                    value={prov.override_max_steps ?? ''}
                    onChange={(v) =>
                      updateProvider(idx, {
                        override_max_steps: v.trim() === '' ? null : Number.parseInt(v, 10) || null,
                      })
                    }
                  />
                </div>
              </div>

              <ProviderProxySection
                provider={prov}
                onChange={(patch) => updateProvider(idx, patch)}
              />
            </div>
          ))}
        </div>

        <div className="mt-4 flex justify-end">
          <button
            type="button"
            onClick={handleSaveProvidersClick}
            disabled={saveProvidersMutation.isPending}
            className="inline-flex items-center gap-1.5 rounded-xl bg-emerald-600 px-4 py-2 text-xs font-semibold text-white transition hover:bg-emerald-500 disabled:opacity-50"
          >
            <Save className="h-3.5 w-3.5" />
            {saveProvidersMutation.isPending ? 'Saving Providers...' : 'Save Provider Settings'}
          </button>
        </div>
      </CollapsibleSection>

      {/* LIVE Promotion Confirmation Dialog */}
      {confirmLiveProviders && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/75 p-4">
          <div className="w-full max-w-md rounded-2xl border border-red-500/50 bg-surface p-5 space-y-4">
            <div className="flex items-start gap-3">
              <ShieldAlert className="mt-0.5 h-6 w-6 shrink-0 text-red-400" />
              <div className="space-y-1">
                <h3 className="text-sm font-bold text-white">Confirm LIVE Betting Promotion</h3>
                <p className="text-xs text-slate-300">
                  You are promoting{' '}
                  <span className="font-mono font-bold text-red-300">
                    {confirmLiveProviders.join(', ')}
                  </span>{' '}
                  to <span className="font-bold text-red-300">LIVE</span> mode. Real wagers will be placed once the VPS worker picks up the updated policy.
                </p>
              </div>
            </div>
            <div className="flex justify-end gap-2">
              <button
                type="button"
                onClick={() => setConfirmLiveProviders(null)}
                className="rounded-xl border border-slate-700 px-3 py-2 text-xs font-semibold text-slate-300 hover:bg-slate-800"
              >
                Cancel
              </button>
              <button
                type="button"
                onClick={commitProvidersSave}
                className="rounded-xl bg-red-600 px-3 py-2 text-xs font-semibold text-white hover:bg-red-500"
              >
                Confirm &amp; Enable LIVE
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
