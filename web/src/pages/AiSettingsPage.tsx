import { useEffect, useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  AlertTriangle,
  Bot,
  CheckCircle2,
  Cpu,
  Eye,
  Loader2,
  RefreshCw,
  Save,
  ShieldAlert,
  ShieldCheck,
  Sparkles,
  Target,
  Zap,
} from 'lucide-react';

import {
  fetchAdminAiConfig,
  fetchAdminAiLogs,
  fetchLiveAiModels,
  updateAdminAiConfig,
} from '../api/endpoints';
import type {
  AdminAiConfig,
  AdminAiConfigUpdate,
  AiProviderId,
} from '../api/types';
import { LiveModelSelector } from '../components/LiveModelSelector';

interface FormDraft {
  prefer_free_models: boolean;
  fast_decision_primary: string;
  fast_decision_fallback: string;
  fast_decision_free_fallback: string;
  vision_navigator_primary: string;
  vision_navigator_fallback: string;
  vision_navigator_free_fallback: string;
  planner_primary: string;
  planner_fallback: string;
  planner_free_fallback: string;
  planner_system_prompt: string;
  decision_system_prompt: string;
  vision_system_prompt: string;
  min_dwell_rounds_before_switch: number;
  max_wallet_risk_percent: number;
}

function configToDraft(cfg: AdminAiConfig): FormDraft {
  return {
    prefer_free_models: cfg.prefer_free_models,
    fast_decision_primary: cfg.fast_decision_primary,
    fast_decision_fallback: cfg.fast_decision_fallback,
    fast_decision_free_fallback: cfg.fast_decision_free_fallback,
    vision_navigator_primary: cfg.vision_navigator_primary,
    vision_navigator_fallback: cfg.vision_navigator_fallback,
    vision_navigator_free_fallback: cfg.vision_navigator_free_fallback,
    planner_primary: cfg.planner_primary,
    planner_fallback: cfg.planner_fallback,
    planner_free_fallback: cfg.planner_free_fallback,
    planner_system_prompt: cfg.planner_system_prompt,
    decision_system_prompt: cfg.decision_system_prompt,
    vision_system_prompt: cfg.vision_system_prompt,
    min_dwell_rounds_before_switch: cfg.min_dwell_rounds_before_switch,
    max_wallet_risk_percent: cfg.max_wallet_risk_percent,
  };
}

const PROVIDER_DISPLAY: Record<
  AiProviderId,
  { title: string; prefix: string; accent: string }
> = {
  google: {
    title: 'Direct Gemini API',
    prefix: 'google:',
    accent: 'text-sky-300',
  },
  openrouter: {
    title: 'OpenRouter',
    prefix: 'openrouter:',
    accent: 'text-violet-300',
  },
  tokenrouter: {
    title: 'TokenRouter',
    prefix: 'tokenrouter:',
    accent: 'text-emerald-300',
  },
};

export function AiSettingsPage() {
  const queryClient = useQueryClient();
  const [draft, setDraft] = useState<FormDraft | null>(null);
  const [saveBanner, setSaveBanner] = useState<{
    kind: 'success' | 'error';
    message: string;
  } | null>(null);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [promptTab, setPromptTab] = useState<'decision' | 'planner' | 'vision'>(
    'decision'
  );
  const [logTaskFilter, setLogTaskFilter] = useState<
    '' | 'PLAN' | 'DECIDE' | 'VISION' | 'CHAT'
  >('');
  const [logBlockedOnly, setLogBlockedOnly] = useState(false);
  const [refreshingLive, setRefreshingLive] = useState(false);

  const configQuery = useQuery({
    queryKey: ['admin-ai-config'],
    queryFn: fetchAdminAiConfig,
  });

  const liveModelsQuery = useQuery({
    queryKey: ['admin-ai-live-models'],
    queryFn: () => fetchLiveAiModels({ provider: 'all', refresh: false }),
    staleTime: 60_000,
  });

  const logsQuery = useQuery({
    queryKey: ['admin-ai-logs', logTaskFilter, logBlockedOnly],
    queryFn: () =>
      fetchAdminAiLogs({
        limit: 40,
        taskType: logTaskFilter,
        blockedOnly: logBlockedOnly,
      }),
    refetchInterval: 30_000,
  });

  useEffect(() => {
    if (configQuery.data && !draft) {
      setDraft(configToDraft(configQuery.data));
    }
  }, [configQuery.data, draft]);

  const isDirty = useMemo(() => {
    if (!configQuery.data || !draft) return false;
    const baseline = configToDraft(configQuery.data);
    return JSON.stringify(baseline) !== JSON.stringify(draft);
  }, [configQuery.data, draft]);

  const saveMutation = useMutation({
    mutationFn: (payload: AdminAiConfigUpdate) => updateAdminAiConfig(payload),
    onSuccess: (updated) => {
      queryClient.setQueryData(['admin-ai-config'], updated);
      setDraft(configToDraft(updated));
      setFieldErrors({});
      setSaveBanner({
        kind: 'success',
        message: 'AI routing, prompts, and safety guardrails saved live.',
      });
    },
    onError: (err: unknown) => {
      const apiErr = err as {
        message?: string;
        payload?: { detail?: string; errors?: Record<string, string> };
      };
      if (apiErr?.payload?.errors) {
        setFieldErrors(apiErr.payload.errors);
      }
      setSaveBanner({
        kind: 'error',
        message:
          apiErr?.payload?.detail ||
          apiErr?.message ||
          'Unable to save AI settings.',
      });
    },
  });

  const handleForceRefreshModels = async () => {
    setRefreshingLive(true);
    try {
      const fresh = await fetchLiveAiModels({ provider: 'all', refresh: true });
      queryClient.setQueryData(['admin-ai-live-models'], fresh);
    } finally {
      setRefreshingLive(false);
    }
  };

  const handleSave = () => {
    if (!draft) return;
    setSaveBanner(null);
    setFieldErrors({});
    saveMutation.mutate(draft);
  };

  if (configQuery.isLoading || !draft) {
    return (
      <div className="flex min-h-[50vh] items-center justify-center text-emerald-400">
        <Loader2 className="h-7 w-7 animate-spin" />
      </div>
    );
  }

  if (configQuery.isError || !configQuery.data) {
    return (
      <div className="rounded-2xl border border-red-500/40 bg-red-950/30 p-6 text-sm text-red-200">
        Failed to load AI Agent configuration. Please verify your staff session and
        try again.
      </div>
    );
  }

  const cfg = configQuery.data;
  const liveModels = liveModelsQuery.data?.models ?? [];
  const liveProviders = liveModelsQuery.data?.providers ?? {};

  return (
    <div className="space-y-6">
      {/* Page Header */}
      <div className="flex flex-col gap-4 sm:flex-row sm:items-center sm:justify-between">
        <div>
          <div className="flex items-center gap-2">
            <Bot className="h-5 w-5 text-emerald-400" />
            <h1 className="text-xl font-bold tracking-tight text-white">
              AI Agent &amp; Live Model Routing
            </h1>
          </div>
          <p className="mt-1 text-xs text-slate-400">
            Pulls available models directly from Google Gemini, OpenRouter, and
            TokenRouter APIs — zero hardcoded model lists.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2.5">
          <button
            type="button"
            onClick={handleForceRefreshModels}
            disabled={refreshingLive || liveModelsQuery.isFetching}
            className="inline-flex items-center gap-2 rounded-xl border border-slate-700 bg-surface px-3.5 py-2 text-xs font-semibold text-slate-200 transition hover:border-emerald-500/50 hover:text-white disabled:opacity-60"
          >
            <RefreshCw
              className={`h-3.5 w-3.5 ${
                refreshingLive || liveModelsQuery.isFetching ? 'animate-spin' : ''
              }`}
            />
            Refresh Live Models
          </button>

          <button
            type="button"
            onClick={handleSave}
            disabled={!isDirty || saveMutation.isPending}
            className="inline-flex items-center gap-2 rounded-xl bg-emerald-500 px-4 py-2 text-xs font-bold text-obsidian transition hover:bg-emerald-400 disabled:cursor-not-allowed disabled:opacity-45"
          >
            {saveMutation.isPending ? (
              <Loader2 className="h-3.5 w-3.5 animate-spin" />
            ) : (
              <Save className="h-3.5 w-3.5" />
            )}
            {isDirty ? 'Save Changes' : 'Saved'}
          </button>
        </div>
      </div>

      {/* Feedback Banner */}
      {saveBanner && (
        <div
          className={`flex items-center gap-2.5 rounded-xl border px-4 py-3 text-xs font-medium ${
            saveBanner.kind === 'success'
              ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-200'
              : 'border-red-500/40 bg-red-950/40 text-red-200'
          }`}
        >
          {saveBanner.kind === 'success' ? (
            <CheckCircle2 className="h-4 w-4 shrink-0 text-emerald-400" />
          ) : (
            <AlertTriangle className="h-4 w-4 shrink-0 text-red-400" />
          )}
          <span>{saveBanner.message}</span>
        </div>
      )}

      {/* Live Provider Status Cards */}
      <div className="grid grid-cols-1 gap-3 md:grid-cols-3">
        {(['google', 'openrouter', 'tokenrouter'] as const).map((providerId) => {
          const meta = PROVIDER_DISPLAY[providerId];
          const keyInfo = cfg.providers[providerId];
          const liveInfo = liveProviders[providerId];
          const configured = keyInfo?.configured ?? false;

          return (
            <div
              key={providerId}
              className="rounded-2xl border border-slate-800/90 bg-surface p-4"
            >
              <div className="flex items-start justify-between gap-2">
                <div>
                  <div className={`text-sm font-bold ${meta.accent}`}>
                    {meta.title}
                  </div>
                  <div className="mt-0.5 font-mono text-[11px] text-slate-500">
                    prefix: {meta.prefix}
                  </div>
                </div>
                <span
                  className={`inline-flex items-center gap-1 rounded-full border px-2.5 py-0.5 text-[10px] font-semibold ${
                    configured
                      ? 'border-emerald-500/40 bg-emerald-500/15 text-emerald-300'
                      : 'border-amber-500/40 bg-amber-500/15 text-amber-300'
                  }`}
                >
                  {configured ? 'KEY SET' : 'KEY MISSING'}
                </span>
              </div>

              <div className="mt-3 flex items-center justify-between text-xs">
                <span className="text-slate-400">Live models discovered</span>
                <span className="font-mono font-bold text-white">
                  {liveModelsQuery.isLoading ? (
                    <Loader2 className="h-3.5 w-3.5 animate-spin text-emerald-400" />
                  ) : (
                    liveInfo?.count ?? 0
                  )}
                </span>
              </div>

              {liveInfo?.error && (
                <p className="mt-2 rounded-lg border border-amber-500/30 bg-amber-950/25 px-2.5 py-1.5 text-[11px] text-amber-200/90">
                  {liveInfo.error}
                </p>
              )}
            </div>
          );
        })}
      </div>

      {/* Cost Mode Toggle + Today AI KPIs */}
      <div className="grid grid-cols-1 gap-4 lg:grid-cols-12">
        <div className="flex items-center justify-between gap-4 rounded-2xl border border-emerald-500/30 bg-surface p-4 lg:col-span-7">
          <div className="space-y-1">
            <div className="flex items-center gap-2 text-sm font-bold text-white">
              <Sparkles className="h-4 w-4 text-emerald-400" />
              Prefer Free Models ($0.00 First)
            </div>
            <p className="text-xs text-slate-400">
              When enabled, your configured Free Fallback ($0.00) model is tried
              first on every request before falling back to paid primary/fallback
              providers.
            </p>
          </div>
          <button
            type="button"
            role="switch"
            aria-checked={draft.prefer_free_models}
            onClick={() =>
              setDraft((prev) =>
                prev
                  ? { ...prev, prefer_free_models: !prev.prefer_free_models }
                  : prev
              )
            }
            className={`relative inline-flex h-7 w-12 shrink-0 cursor-pointer items-center rounded-full border transition ${
              draft.prefer_free_models
                ? 'border-emerald-400 bg-emerald-500'
                : 'border-slate-700 bg-obsidian'
            }`}
          >
            <span
              className={`inline-block h-5 w-5 transform rounded-full bg-white shadow transition ${
                draft.prefer_free_models ? 'translate-x-6' : 'translate-x-1'
              }`}
            />
          </button>
        </div>

        <div className="grid grid-cols-3 gap-2.5 lg:col-span-5">
          <div className="rounded-2xl border border-slate-800/90 bg-surface p-3.5">
            <div className="text-[11px] text-slate-400">Calls Today</div>
            <div className="mt-1 font-mono text-lg font-bold text-white">
              {cfg.today_stats.calls_today}
            </div>
          </div>
          <div className="rounded-2xl border border-slate-800/90 bg-surface p-3.5">
            <div className="text-[11px] text-slate-400">Est. USD Today</div>
            <div className="mt-1 font-mono text-lg font-bold text-emerald-400">
              ${Number(cfg.today_stats.estimated_cost_usd_today).toFixed(4)}
            </div>
          </div>
          <div className="rounded-2xl border border-slate-800/90 bg-surface p-3.5">
            <div className="text-[11px] text-slate-400">Risk Blocks</div>
            <div className="mt-1 font-mono text-lg font-bold text-amber-300">
              {cfg.today_stats.blocked_today}
            </div>
          </div>
        </div>
      </div>

      {/* Live Model Routing Matrix (3 Tiers) */}
      <div className="grid grid-cols-1 gap-4 xl:grid-cols-3">
        {/* Tier 1: Fast Mid-Game Decisions */}
        <section className="space-y-4 rounded-2xl border border-slate-800/90 bg-surface p-5">
          <div className="flex items-center gap-2.5 border-b border-slate-800 pb-3">
            <div className="flex h-8 w-8 items-center justify-center rounded-xl bg-emerald-500/15 text-emerald-400">
              <Zap className="h-4 w-4" />
            </div>
            <div>
              <h2 className="text-sm font-bold text-white">
                Fast Mid-Game Decisions
              </h2>
              <p className="text-[11px] text-slate-400">
                Used by /agent/decide/ &amp; /agent/chat/
              </p>
            </div>
          </div>

          <LiveModelSelector
            label="Primary Model"
            value={draft.fast_decision_primary}
            onChange={(spec) =>
              setDraft((p) => (p ? { ...p, fast_decision_primary: spec } : p))
            }
            models={liveModels}
            loadingModels={liveModelsQuery.isLoading}
            errorText={fieldErrors.fast_decision_primary}
          />
          <LiveModelSelector
            label="Fallback Model"
            value={draft.fast_decision_fallback}
            onChange={(spec) =>
              setDraft((p) => (p ? { ...p, fast_decision_fallback: spec } : p))
            }
            models={liveModels}
            loadingModels={liveModelsQuery.isLoading}
            errorText={fieldErrors.fast_decision_fallback}
          />
          <LiveModelSelector
            label="Free Tier Fallback ($0.00)"
            helperText="Optional. Prioritized first when 'Prefer Free Models' is ON."
            value={draft.fast_decision_free_fallback}
            onChange={(spec) =>
              setDraft((p) =>
                p ? { ...p, fast_decision_free_fallback: spec } : p
              )
            }
            models={liveModels}
            loadingModels={liveModelsQuery.isLoading}
            allowEmpty
            defaultFreeOnly
            errorText={fieldErrors.fast_decision_free_fallback}
          />
        </section>

        {/* Tier 2: Vision Lobby Navigator */}
        <section className="space-y-4 rounded-2xl border border-slate-800/90 bg-surface p-5">
          <div className="flex items-center gap-2.5 border-b border-slate-800 pb-3">
            <div className="flex h-8 w-8 items-center justify-center rounded-xl bg-amber-500/15 text-amber-300">
              <Eye className="h-4 w-4" />
            </div>
            <div>
              <h2 className="text-sm font-bold text-white">
                Vision Lobby Navigator
              </h2>
              <p className="text-[11px] text-slate-400">
                Used by /agent/vision/ screenshot navigation
              </p>
            </div>
          </div>

          <LiveModelSelector
            label="Primary Vision Model"
            value={draft.vision_navigator_primary}
            onChange={(spec) =>
              setDraft((p) =>
                p ? { ...p, vision_navigator_primary: spec } : p
              )
            }
            models={liveModels}
            loadingModels={liveModelsQuery.isLoading}
            defaultVisionOnly
            errorText={fieldErrors.vision_navigator_primary}
          />
          <LiveModelSelector
            label="Fallback Vision Model"
            value={draft.vision_navigator_fallback}
            onChange={(spec) =>
              setDraft((p) =>
                p ? { ...p, vision_navigator_fallback: spec } : p
              )
            }
            models={liveModels}
            loadingModels={liveModelsQuery.isLoading}
            defaultVisionOnly
            errorText={fieldErrors.vision_navigator_fallback}
          />
          <LiveModelSelector
            label="Free Vision Fallback ($0.00)"
            helperText="Pick a multimodal/vision-capable $0.00 model."
            value={draft.vision_navigator_free_fallback}
            onChange={(spec) =>
              setDraft((p) =>
                p ? { ...p, vision_navigator_free_fallback: spec } : p
              )
            }
            models={liveModels}
            loadingModels={liveModelsQuery.isLoading}
            allowEmpty
            defaultFreeOnly
            defaultVisionOnly
            errorText={fieldErrors.vision_navigator_free_fallback}
          />
        </section>

        {/* Tier 3: Goal Portfolio Planner */}
        <section className="space-y-4 rounded-2xl border border-slate-800/90 bg-surface p-5">
          <div className="flex items-center gap-2.5 border-b border-slate-800 pb-3">
            <div className="flex h-8 w-8 items-center justify-center rounded-xl bg-sky-500/15 text-sky-300">
              <Target className="h-4 w-4" />
            </div>
            <div>
              <h2 className="text-sm font-bold text-white">
                Goal Portfolio Planner
              </h2>
              <p className="text-[11px] text-slate-400">
                Used by /agent/plan/ multi-game target splits
              </p>
            </div>
          </div>

          <LiveModelSelector
            label="Primary Planner Model"
            value={draft.planner_primary}
            onChange={(spec) =>
              setDraft((p) => (p ? { ...p, planner_primary: spec } : p))
            }
            models={liveModels}
            loadingModels={liveModelsQuery.isLoading}
            errorText={fieldErrors.planner_primary}
          />
          <LiveModelSelector
            label="Fallback Planner Model"
            value={draft.planner_fallback}
            onChange={(spec) =>
              setDraft((p) => (p ? { ...p, planner_fallback: spec } : p))
            }
            models={liveModels}
            loadingModels={liveModelsQuery.isLoading}
            errorText={fieldErrors.planner_fallback}
          />
          <LiveModelSelector
            label="Free Planner Fallback ($0.00)"
            helperText="Optional high-reasoning zero-cost model."
            value={draft.planner_free_fallback}
            onChange={(spec) =>
              setDraft((p) => (p ? { ...p, planner_free_fallback: spec } : p))
            }
            models={liveModels}
            loadingModels={liveModelsQuery.isLoading}
            allowEmpty
            defaultFreeOnly
            errorText={fieldErrors.planner_free_fallback}
          />
        </section>
      </div>

      {/* Safety Guardrails + Editable System Prompts */}
      <div className="grid grid-cols-1 gap-4 lg:grid-cols-12">
        <section className="space-y-4 rounded-2xl border border-slate-800/90 bg-surface p-5 lg:col-span-4">
          <div className="flex items-center gap-2 border-b border-slate-800 pb-3">
            <ShieldCheck className="h-4 w-4 text-emerald-400" />
            <h2 className="text-sm font-bold text-white">
              Global Safety Guardrails
            </h2>
          </div>

          <div className="space-y-1.5">
            <label
              htmlFor="min-dwell-rounds"
              className="text-xs font-semibold text-slate-200"
            >
              Min Dwell Rounds Before Tab Switch
            </label>
            <input
              id="min-dwell-rounds"
              type="number"
              min={0}
              max={100}
              value={draft.min_dwell_rounds_before_switch}
              onChange={(e) =>
                setDraft((p) =>
                  p
                    ? {
                        ...p,
                        min_dwell_rounds_before_switch: Math.max(
                          0,
                          Math.min(100, Number(e.target.value) || 0)
                        ),
                      }
                    : p
                )
              }
              className="w-full rounded-xl border border-slate-700 bg-obsidian px-3.5 py-2 font-mono text-sm text-white outline-none focus:border-emerald-500"
            />
            <p className="text-[11px] text-slate-400">
              Prevents AI flip-flopping between games before this many rounds
              elapse (0–100).
            </p>
            {fieldErrors.min_dwell_rounds_before_switch && (
              <p className="text-[11px] text-red-400">
                {fieldErrors.min_dwell_rounds_before_switch}
              </p>
            )}
          </div>

          <div className="space-y-1.5">
            <label
              htmlFor="max-wallet-risk"
              className="text-xs font-semibold text-slate-200"
            >
              Max Wallet Risk Percent (%)
            </label>
            <input
              id="max-wallet-risk"
              type="number"
              min={1}
              max={100}
              value={draft.max_wallet_risk_percent}
              onChange={(e) =>
                setDraft((p) =>
                  p
                    ? {
                        ...p,
                        max_wallet_risk_percent: Math.max(
                          1,
                          Math.min(100, Number(e.target.value) || 1)
                        ),
                      }
                    : p
                )
              }
              className="w-full rounded-xl border border-slate-700 bg-obsidian px-3.5 py-2 font-mono text-sm text-white outline-none focus:border-emerald-500"
            />
            <p className="text-[11px] text-slate-400">
              Hard server-side ceiling on daily stop-loss vs total wallet
              balance (1–100%).
            </p>
            {fieldErrors.max_wallet_risk_percent && (
              <p className="text-[11px] text-red-400">
                {fieldErrors.max_wallet_risk_percent}
              </p>
            )}
          </div>
        </section>

        <section className="space-y-3 rounded-2xl border border-slate-800/90 bg-surface p-5 lg:col-span-8">
          <div className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-800 pb-3">
            <div className="flex items-center gap-2">
              <Cpu className="h-4 w-4 text-emerald-400" />
              <h2 className="text-sm font-bold text-white">
                Editable System Prompts
              </h2>
            </div>

            <div className="flex items-center gap-1.5">
              {(
                [
                  { id: 'decision', label: 'Mid-Game Decision' },
                  { id: 'planner', label: 'Goal Planner' },
                  { id: 'vision', label: 'Vision Navigator' },
                ] as const
              ).map((tab) => (
                <button
                  key={tab.id}
                  type="button"
                  onClick={() => setPromptTab(tab.id)}
                  className={`rounded-lg border px-2.5 py-1 text-[11px] font-semibold transition ${
                    promptTab === tab.id
                      ? 'border-emerald-500/50 bg-emerald-500/15 text-emerald-300'
                      : 'border-slate-700/80 bg-obsidian/60 text-slate-400 hover:text-slate-200'
                  }`}
                >
                  {tab.label}
                </button>
              ))}
            </div>
          </div>

          {promptTab === 'decision' && (
            <div className="space-y-1.5">
              <textarea
                rows={6}
                value={draft.decision_system_prompt}
                onChange={(e) =>
                  setDraft((p) =>
                    p ? { ...p, decision_system_prompt: e.target.value } : p
                  )
                }
                className="w-full rounded-xl border border-slate-700 bg-obsidian p-3 font-mono text-xs leading-relaxed text-slate-100 outline-none focus:border-emerald-500"
              />
              {fieldErrors.decision_system_prompt && (
                <p className="text-[11px] text-red-400">
                  {fieldErrors.decision_system_prompt}
                </p>
              )}
            </div>
          )}

          {promptTab === 'planner' && (
            <div className="space-y-1.5">
              <textarea
                rows={6}
                value={draft.planner_system_prompt}
                onChange={(e) =>
                  setDraft((p) =>
                    p ? { ...p, planner_system_prompt: e.target.value } : p
                  )
                }
                className="w-full rounded-xl border border-slate-700 bg-obsidian p-3 font-mono text-xs leading-relaxed text-slate-100 outline-none focus:border-emerald-500"
              />
              {fieldErrors.planner_system_prompt && (
                <p className="text-[11px] text-red-400">
                  {fieldErrors.planner_system_prompt}
                </p>
              )}
            </div>
          )}

          {promptTab === 'vision' && (
            <div className="space-y-1.5">
              <textarea
                rows={6}
                value={draft.vision_system_prompt}
                onChange={(e) =>
                  setDraft((p) =>
                    p ? { ...p, vision_system_prompt: e.target.value } : p
                  )
                }
                className="w-full rounded-xl border border-slate-700 bg-obsidian p-3 font-mono text-xs leading-relaxed text-slate-100 outline-none focus:border-emerald-500"
              />
              {fieldErrors.vision_system_prompt && (
                <p className="text-[11px] text-red-400">
                  {fieldErrors.vision_system_prompt}
                </p>
              )}
            </div>
          )}
        </section>
      </div>

      {/* Recent AI Decision Audit Logs */}
      <section className="rounded-2xl border border-slate-800/90 bg-surface p-5">
        <div className="flex flex-col gap-3 border-b border-slate-800 pb-4 sm:flex-row sm:items-center sm:justify-between">
          <div>
            <h2 className="text-sm font-bold text-white">
              Recent AI Decision Audit Log
            </h2>
            <p className="mt-0.5 text-[11px] text-slate-400">
              Live trace of routed models, token counts, USD spend, latency, and
              HardRiskValidator interventions.
            </p>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            {(['', 'DECIDE', 'PLAN', 'VISION', 'CHAT'] as const).map((task) => (
              <button
                key={task || 'ALL'}
                type="button"
                onClick={() => setLogTaskFilter(task)}
                className={`rounded-lg border px-2.5 py-1 text-[11px] font-semibold transition ${
                  logTaskFilter === task
                    ? 'border-emerald-500/50 bg-emerald-500/15 text-emerald-300'
                    : 'border-slate-700/80 bg-obsidian/60 text-slate-400 hover:text-slate-200'
                }`}
              >
                {task || 'All'}
              </button>
            ))}

            <button
              type="button"
              onClick={() => setLogBlockedOnly((v) => !v)}
              className={`inline-flex items-center gap-1 rounded-lg border px-2.5 py-1 text-[11px] font-semibold transition ${
                logBlockedOnly
                  ? 'border-amber-500/50 bg-amber-500/20 text-amber-300'
                  : 'border-slate-700/80 bg-obsidian/60 text-slate-400 hover:text-slate-200'
              }`}
            >
              <ShieldAlert className="h-3 w-3" />
              Blocked Only
            </button>
          </div>
        </div>

        <div className="mt-4 overflow-x-auto">
          {logsQuery.isLoading ? (
            <div className="flex justify-center py-8 text-emerald-400">
              <Loader2 className="h-5 w-5 animate-spin" />
            </div>
          ) : (logsQuery.data?.logs.length ?? 0) === 0 ? (
            <div className="py-8 text-center text-xs text-slate-400">
              No AI decision logs recorded for this filter yet.
            </div>
          ) : (
            <table className="w-full text-left text-xs">
              <thead>
                <tr className="border-b border-slate-800 text-[11px] uppercase tracking-wider text-slate-400">
                  <th className="py-2 pr-3">Time</th>
                  <th className="py-2 pr-3">User</th>
                  <th className="py-2 pr-3">Task</th>
                  <th className="py-2 pr-3">Model Used</th>
                  <th className="py-2 pr-3 text-right">Tokens</th>
                  <th className="py-2 pr-3 text-right">Est. USD</th>
                  <th className="py-2 pr-3 text-right">Latency</th>
                  <th className="py-2">Risk Guard</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800/70">
                {logsQuery.data?.logs.map((row) => (
                  <tr key={row.id} className="hover:bg-obsidian/40">
                    <td className="whitespace-nowrap py-2.5 pr-3 font-mono text-[11px] text-slate-400">
                      {new Date(row.created_at).toLocaleString()}
                    </td>
                    <td className="py-2.5 pr-3 font-medium text-slate-200">
                      {row.username}
                    </td>
                    <td className="py-2.5 pr-3">
                      <span className="rounded-md border border-slate-700 bg-obsidian px-1.5 py-0.5 font-mono text-[10px] font-semibold text-slate-300">
                        {row.task_type}
                      </span>
                    </td>
                    <td className="max-w-[220px] truncate py-2.5 pr-3 font-mono text-[11px] text-emerald-300">
                      {row.model_used}
                    </td>
                    <td className="whitespace-nowrap py-2.5 pr-3 text-right font-mono text-[11px] text-slate-300">
                      {row.prompt_tokens}/{row.completion_tokens}
                    </td>
                    <td className="whitespace-nowrap py-2.5 pr-3 text-right font-mono text-[11px] text-slate-200">
                      ${Number(row.estimated_cost_usd).toFixed(6)}
                    </td>
                    <td className="whitespace-nowrap py-2.5 pr-3 text-right font-mono text-[11px] text-slate-400">
                      {row.latency_ms}ms
                    </td>
                    <td className="py-2.5">
                      {row.was_blocked_by_risk_policy ? (
                        <span
                          title={row.risk_block_reason}
                          className="inline-flex items-center gap-1 rounded-md border border-amber-500/40 bg-amber-500/15 px-2 py-0.5 text-[10px] font-semibold text-amber-300"
                        >
                          BLOCKED
                        </span>
                      ) : (
                        <span className="inline-flex items-center rounded-md border border-emerald-500/30 bg-emerald-500/10 px-2 py-0.5 text-[10px] font-semibold text-emerald-300">
                          ALLOWED
                        </span>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>
      </section>
    </div>
  );
}
