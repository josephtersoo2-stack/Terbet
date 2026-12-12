import { useEffect, useMemo, useState } from 'react';
import {
  Check,
  ChevronDown,
  Eye,
  Loader2,
  Search,
  Sparkles,
  X,
} from 'lucide-react';

import type { AiProviderId, LiveProviderModel } from '../api/types';

interface LiveModelSelectorProps {
  label: string;
  helperText?: string;
  value: string;
  onChange: (nextSpec: string) => void;
  models: LiveProviderModel[];
  loadingModels: boolean;
  allowEmpty?: boolean;
  defaultFreeOnly?: boolean;
  defaultVisionOnly?: boolean;
  errorText?: string;
}

const PROVIDER_META: Record<
  AiProviderId | 'unknown',
  { label: string; badgeClass: string }
> = {
  google: {
    label: 'Google',
    badgeClass: 'border-sky-500/40 bg-sky-500/15 text-sky-300',
  },
  openrouter: {
    label: 'OpenRouter',
    badgeClass: 'border-violet-500/40 bg-violet-500/15 text-violet-300',
  },
  tokenrouter: {
    label: 'TokenRouter',
    badgeClass: 'border-emerald-500/40 bg-emerald-500/15 text-emerald-300',
  },
  unknown: {
    label: 'Custom',
    badgeClass: 'border-slate-600/60 bg-slate-800 text-slate-300',
  },
};

function getProviderFromSpec(spec: string): AiProviderId | 'unknown' {
  const first = (spec || '').split(',')[0]?.trim().toLowerCase() || '';
  if (first.startsWith('google:')) return 'google';
  if (first.startsWith('openrouter:')) return 'openrouter';
  if (first.startsWith('tokenrouter:')) return 'tokenrouter';
  return 'unknown';
}

function formatContextLength(tokens: number | null): string {
  if (!tokens || tokens <= 0) return '';
  if (tokens >= 1_000_000) {
    return `${(tokens / 1_000_000).toFixed(tokens % 1_000_000 === 0 ? 0 : 1)}M ctx`;
  }
  if (tokens >= 1_000) {
    return `${Math.round(tokens / 1_000)}K ctx`;
  }
  return `${tokens} ctx`;
}

export function LiveModelSelector({
  label,
  helperText,
  value,
  onChange,
  models,
  loadingModels,
  allowEmpty = false,
  defaultFreeOnly = false,
  defaultVisionOnly = false,
  errorText,
}: LiveModelSelectorProps) {
  const [open, setOpen] = useState(false);
  const [search, setSearch] = useState('');
  const [providerTab, setProviderTab] = useState<'all' | AiProviderId>('all');
  const [freeOnly, setFreeOnly] = useState(defaultFreeOnly);
  const [visionOnly, setVisionOnly] = useState(defaultVisionOnly);
  const [customDraft, setCustomDraft] = useState(value);

  useEffect(() => {
    if (open) {
      setSearch('');
      setProviderTab('all');
      setFreeOnly(defaultFreeOnly);
      setVisionOnly(defaultVisionOnly);
      setCustomDraft(value);
    }
  }, [open, defaultFreeOnly, defaultVisionOnly, value]);

  const matchedModel = useMemo(
    () => models.find((m) => m.spec === value.trim()) || null,
    [models, value]
  );

  const providerCounts = useMemo(() => {
    const counts: Record<'all' | AiProviderId, number> = {
      all: models.length,
      google: 0,
      openrouter: 0,
      tokenrouter: 0,
    };
    for (const m of models) {
      counts[m.provider] = (counts[m.provider] || 0) + 1;
    }
    return counts;
  }, [models]);

  const filteredModels = useMemo(() => {
    const q = search.trim().toLowerCase();
    return models.filter((m) => {
      if (providerTab !== 'all' && m.provider !== providerTab) return false;
      if (freeOnly && !m.is_free) return false;
      if (visionOnly && !m.supports_vision) return false;
      if (!q) return true;
      return (
        m.spec.toLowerCase().includes(q) ||
        m.name.toLowerCase().includes(q) ||
        m.id.toLowerCase().includes(q) ||
        m.provider.toLowerCase().includes(q)
      );
    });
  }, [models, search, providerTab, freeOnly, visionOnly]);

  const visibleModels = filteredModels.slice(0, 150);
  const selectedProvider = getProviderFromSpec(value);
  const providerMeta = PROVIDER_META[selectedProvider];
  const isSpecFree =
    matchedModel?.is_free ||
    value.toLowerCase().includes(':free') ||
    value.toLowerCase().includes('-free') ||
    value.toLowerCase().includes('openrouter/free');

  return (
    <div className="space-y-1.5">
      <div className="flex items-center justify-between gap-2">
        <label className="text-xs font-semibold text-slate-200">{label}</label>
        {allowEmpty && value.trim() && (
          <button
            type="button"
            onClick={() => onChange('')}
            className="text-[11px] font-medium text-slate-400 transition hover:text-red-300"
          >
            Clear
          </button>
        )}
      </div>

      <button
        type="button"
        onClick={() => setOpen(true)}
        className={`group flex w-full items-center justify-between gap-3 rounded-xl border px-3.5 py-2.5 text-left transition ${
          errorText
            ? 'border-red-500/60 bg-red-950/20'
            : 'border-slate-700/80 bg-obsidian/80 hover:border-emerald-500/50 hover:bg-obsidian'
        }`}
      >
        <div className="min-w-0 flex-1">
          {value.trim() ? (
            <>
              <div className="flex flex-wrap items-center gap-1.5">
                <span
                  className={`inline-flex items-center rounded-md border px-1.5 py-0.5 text-[10px] font-semibold uppercase tracking-wide ${providerMeta.badgeClass}`}
                >
                  {providerMeta.label}
                </span>
                {isSpecFree && (
                  <span className="inline-flex items-center gap-0.5 rounded-md border border-emerald-500/40 bg-emerald-500/15 px-1.5 py-0.5 text-[10px] font-semibold text-emerald-300">
                    $0.00 FREE
                  </span>
                )}
                {matchedModel?.supports_vision && (
                  <span className="inline-flex items-center gap-0.5 rounded-md border border-amber-500/40 bg-amber-500/15 px-1.5 py-0.5 text-[10px] font-semibold text-amber-300">
                    <Eye className="h-2.5 w-2.5" />
                    VISION
                  </span>
                )}
                {matchedModel && (
                  <span className="truncate text-xs font-medium text-slate-200">
                    {matchedModel.name}
                  </span>
                )}
              </div>
              <div className="mt-1 truncate font-mono text-[11px] text-slate-400">
                {value}
              </div>
            </>
          ) : (
            <div className="text-xs italic text-slate-500">
              Not set — click to pick a live model...
            </div>
          )}
        </div>
        <ChevronDown className="h-4 w-4 shrink-0 text-slate-400 transition group-hover:text-emerald-400" />
      </button>

      {helperText && !errorText && (
        <p className="text-[11px] text-slate-400">{helperText}</p>
      )}
      {errorText && <p className="text-[11px] text-red-400">{errorText}</p>}

      {open && (
        <div
          className="fixed inset-0 z-50 flex items-center justify-center bg-black/80 p-3 backdrop-blur-sm sm:p-6"
          onClick={() => setOpen(false)}
        >
          <div
            className="flex max-h-[88vh] w-full max-w-2xl flex-col overflow-hidden rounded-2xl border border-slate-700/90 bg-surface shadow-2xl"
            onClick={(e) => e.stopPropagation()}
          >
            {/* Modal Header */}
            <div className="flex items-center justify-between border-b border-slate-800 px-4 py-3.5">
              <div>
                <div className="flex items-center gap-2 text-sm font-bold text-white">
                  <Sparkles className="h-4 w-4 text-emerald-400" />
                  Select Live Model — {label}
                </div>
                <p className="mt-0.5 text-[11px] text-slate-400">
                  Pulled live from configured provider APIs ({models.length} total models)
                </p>
              </div>
              <button
                type="button"
                onClick={() => setOpen(false)}
                className="rounded-lg p-1.5 text-slate-400 transition hover:bg-slate-800 hover:text-white"
                aria-label="Close model picker"
              >
                <X className="h-4 w-4" />
              </button>
            </div>

            {/* Search & Filters */}
            <div className="space-y-2.5 border-b border-slate-800 bg-obsidian/50 p-3.5">
              <div className="relative">
                <Search className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-slate-400" />
                <input
                  type="text"
                  value={search}
                  onChange={(e) => setSearch(e.target.value)}
                  placeholder="Search live models by name, org, or slug (e.g. gemini, deepseek, qwen, glm, free)..."
                  autoFocus
                  className="w-full rounded-xl border border-slate-700 bg-obsidian py-2 pl-9 pr-3 text-xs text-white placeholder-slate-500 outline-none focus:border-emerald-500"
                />
              </div>

              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="flex flex-wrap items-center gap-1.5">
                  {(['all', 'google', 'openrouter', 'tokenrouter'] as const).map(
                    (tab) => {
                      const active = providerTab === tab;
                      const tabLabel =
                        tab === 'all'
                          ? `All (${providerCounts.all})`
                          : `${PROVIDER_META[tab].label} (${providerCounts[tab]})`;
                      return (
                        <button
                          key={tab}
                          type="button"
                          onClick={() => setProviderTab(tab)}
                          className={`rounded-lg border px-2.5 py-1 text-[11px] font-semibold transition ${
                            active
                              ? 'border-emerald-500/50 bg-emerald-500/20 text-emerald-300'
                              : 'border-slate-700/80 bg-obsidian/70 text-slate-400 hover:text-slate-200'
                          }`}
                        >
                          {tabLabel}
                        </button>
                      );
                    }
                  )}
                </div>

                <div className="flex items-center gap-1.5">
                  <button
                    type="button"
                    onClick={() => setFreeOnly((prev) => !prev)}
                    className={`rounded-lg border px-2.5 py-1 text-[11px] font-semibold transition ${
                      freeOnly
                        ? 'border-emerald-500/60 bg-emerald-500/20 text-emerald-300'
                        : 'border-slate-700/80 bg-obsidian/70 text-slate-400 hover:text-slate-200'
                    }`}
                  >
                    $0.00 Free Only
                  </button>
                  <button
                    type="button"
                    onClick={() => setVisionOnly((prev) => !prev)}
                    className={`inline-flex items-center gap-1 rounded-lg border px-2.5 py-1 text-[11px] font-semibold transition ${
                      visionOnly
                        ? 'border-amber-500/60 bg-amber-500/20 text-amber-300'
                        : 'border-slate-700/80 bg-obsidian/70 text-slate-400 hover:text-slate-200'
                    }`}
                  >
                    <Eye className="h-3 w-3" />
                    Vision
                  </button>
                </div>
              </div>
            </div>

            {/* Live Models List */}
            <div className="flex-1 overflow-y-auto p-2.5">
              {loadingModels && models.length === 0 ? (
                <div className="flex flex-col items-center justify-center py-12 text-slate-400">
                  <Loader2 className="h-6 w-6 animate-spin text-emerald-400" />
                  <p className="mt-2 text-xs">Fetching live catalogs from providers...</p>
                </div>
              ) : visibleModels.length === 0 ? (
                <div className="py-10 text-center text-xs text-slate-400">
                  No live models match your current filter. Try clearing the search or toggles.
                </div>
              ) : (
                <div className="space-y-1.5">
                  {visibleModels.map((model) => {
                    const isSelected = model.spec === value.trim();
                    const pMeta = PROVIDER_META[model.provider];
                    const ctxLabel = formatContextLength(model.context_length);
                    return (
                      <button
                        key={model.spec}
                        type="button"
                        onClick={() => {
                          onChange(model.spec);
                          setOpen(false);
                        }}
                        className={`flex w-full items-start justify-between gap-3 rounded-xl border px-3 py-2.5 text-left transition ${
                          isSelected
                            ? 'border-emerald-500/70 bg-emerald-500/15'
                            : 'border-slate-800/90 bg-obsidian/60 hover:border-slate-600 hover:bg-obsidian'
                        }`}
                      >
                        <div className="min-w-0 flex-1">
                          <div className="flex flex-wrap items-center gap-1.5">
                            <span
                              className={`inline-flex items-center rounded-md border px-1.5 py-0.5 text-[10px] font-semibold uppercase ${pMeta.badgeClass}`}
                            >
                              {pMeta.label}
                            </span>
                            <span className="truncate text-xs font-semibold text-white">
                              {model.name}
                            </span>
                            {model.is_free && (
                              <span className="rounded-md border border-emerald-500/40 bg-emerald-500/15 px-1.5 py-0.5 text-[10px] font-bold text-emerald-300">
                                $0.00 FREE
                              </span>
                            )}
                            {model.supports_vision && (
                              <span className="inline-flex items-center gap-0.5 rounded-md border border-amber-500/40 bg-amber-500/15 px-1.5 py-0.5 text-[10px] font-semibold text-amber-300">
                                <Eye className="h-2.5 w-2.5" />
                                VISION
                              </span>
                            )}
                          </div>
                          <div className="mt-1 flex flex-wrap items-center gap-x-3 gap-y-0.5 font-mono text-[11px] text-slate-400">
                            <span className="truncate">{model.spec}</span>
                            {ctxLabel && (
                              <span className="text-slate-500">{ctxLabel}</span>
                            )}
                            {!model.is_free &&
                              model.prompt_price_per_m &&
                              model.completion_price_per_m && (
                                <span className="text-slate-400">
                                  ${model.prompt_price_per_m} in / $
                                  {model.completion_price_per_m} out per 1M
                                </span>
                              )}
                          </div>
                        </div>
                        {isSelected && (
                          <Check className="mt-0.5 h-4 w-4 shrink-0 text-emerald-400" />
                        )}
                      </button>
                    );
                  })}
                  {filteredModels.length > visibleModels.length && (
                    <div className="py-2 text-center text-[11px] text-slate-400">
                      Showing {visibleModels.length} of {filteredModels.length} matching live
                      models. Type in search to narrow results.
                    </div>
                  )}
                </div>
              )}
            </div>

            {/* Custom Spec / Multi-Fallback Entry Footer */}
            <div className="border-t border-slate-800 bg-obsidian/70 p-3">
              <div className="mb-1 text-[11px] font-medium text-slate-400">
                Or enter a custom spec / comma-separated fallback chain (google:, openrouter:, tokenrouter:)
              </div>
              <div className="flex items-center gap-2">
                <input
                  type="text"
                  value={customDraft}
                  onChange={(e) => setCustomDraft(e.target.value)}
                  placeholder="provider:model-slug"
                  className="flex-1 rounded-lg border border-slate-700 bg-obsidian px-3 py-1.5 font-mono text-xs text-white placeholder-slate-500 outline-none focus:border-emerald-500"
                />
                <button
                  type="button"
                  onClick={() => {
                    onChange(customDraft.trim());
                    setOpen(false);
                  }}
                  className="rounded-lg bg-emerald-500 px-3 py-1.5 text-xs font-semibold text-obsidian transition hover:bg-emerald-400"
                >
                  Apply Spec
                </button>
              </div>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
