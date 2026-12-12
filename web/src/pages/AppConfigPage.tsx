import { useEffect, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  CheckCircle2,
  Eye,
  EyeOff,
  Loader2,
  Save,
  Smartphone,
  Sparkles,
} from 'lucide-react';

import { fetchAdminAppConfig, updateAdminAppConfig } from '../api/endpoints';
import type { AdminAppClientConfig } from '../api/types';

export function AppConfigPage() {
  const queryClient = useQueryClient();
  const [showHomepage, setShowHomepage] = useState(true);
  const [headline, setHeadline] = useState('');
  const [announcement, setAnnouncement] = useState('');
  const [banner, setBanner] = useState<{
    kind: 'success' | 'error';
    message: string;
  } | null>(null);

  const configQuery = useQuery({
    queryKey: ['admin-app-config'],
    queryFn: fetchAdminAppConfig,
  });

  useEffect(() => {
    if (configQuery.data) {
      setShowHomepage(configQuery.data.show_homepage_on_app);
      setHeadline(configQuery.data.homepage_headline);
      setAnnouncement(configQuery.data.homepage_announcement);
    }
  }, [configQuery.data]);

  const saveMutation = useMutation({
    mutationFn: updateAdminAppConfig,
    onSuccess: (updated: AdminAppClientConfig) => {
      queryClient.setQueryData(['admin-app-config'], updated);
      setBanner({
        kind: 'success',
        message: updated.show_homepage_on_app
          ? 'Saved: Android app Homepage is now VISIBLE.'
          : 'Saved: Android app Homepage is now HIDDEN (users go straight to Sign In / Dashboard).',
      });
    },
    onError: (err: unknown) => {
      const msg = err instanceof Error ? err.message : 'Failed to update app configuration.';
      setBanner({ kind: 'error', message: msg });
    },
  });

  const handleSave = () => {
    setBanner(null);
    saveMutation.mutate({
      show_homepage_on_app: showHomepage,
      homepage_headline: headline.trim() || 'Precision Autonomous Trading Desk',
      homepage_announcement: announcement.trim(),
    });
  };

  if (configQuery.isLoading) {
    return (
      <div className="flex h-64 items-center justify-center text-emerald-400">
        <Loader2 className="h-6 w-6 animate-spin" />
      </div>
    );
  }

  return (
    <div className="space-y-6">
      <div className="flex flex-col gap-2 sm:flex-row sm:items-center sm:justify-between">
        <div>
          <h1 className="text-2xl font-bold tracking-tight text-white">
            Android App Settings
          </h1>
          <p className="text-sm text-slate-400">
            Remotely control whether the TerBet Android app displays or hides the interactive Homepage.
          </p>
        </div>

        <span
          className={`inline-flex items-center gap-2 self-start rounded-full border px-3 py-1 text-xs font-semibold ${
            showHomepage
              ? 'border-emerald-500/40 bg-emerald-500/15 text-emerald-300'
              : 'border-amber-500/40 bg-amber-500/15 text-amber-300'
          }`}
        >
          {showHomepage ? (
            <>
              <Eye className="h-3.5 w-3.5" />
              HOMEPAGE VISIBLE
            </>
          ) : (
            <>
              <EyeOff className="h-3.5 w-3.5" />
              HOMEPAGE HIDDEN
            </>
          )}
        </span>
      </div>

      {banner && (
        <div
          className={`flex items-center gap-2 rounded-xl border px-4 py-3 text-sm ${
            banner.kind === 'success'
              ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-200'
              : 'border-red-500/40 bg-red-500/10 text-red-200'
          }`}
        >
          <CheckCircle2 className="h-4 w-4 shrink-0" />
          <span>{banner.message}</span>
        </div>
      )}

      <div className="grid gap-6 lg:grid-cols-3">
        <div className="space-y-5 rounded-2xl border border-slate-800 bg-surface p-6 lg:col-span-2">
          <div className="flex items-start justify-between gap-4 rounded-xl border border-slate-800/90 bg-obsidian/70 p-4">
            <div className="space-y-1">
              <div className="flex items-center gap-2 text-sm font-semibold text-white">
                <Smartphone className="h-4 w-4 text-emerald-400" />
                Display Homepage on Android App
              </div>
              <p className="text-xs leading-relaxed text-slate-400">
                When enabled, signed-out users see the animated TerBet Homepage with Sign In &amp; Create Account buttons,
                and signed-in users see an auth-aware Command Briefing without login buttons. When disabled, the app opens
                directly to Sign In or the Trading Dashboard.
              </p>
            </div>

            <button
              type="button"
              role="switch"
              aria-checked={showHomepage}
              onClick={() => setShowHomepage((prev) => !prev)}
              className={`relative inline-flex h-7 w-12 shrink-0 cursor-pointer items-center rounded-full transition-colors ${
                showHomepage ? 'bg-emerald-500' : 'bg-slate-700'
              }`}
            >
              <span
                className={`inline-block h-5 w-5 transform rounded-full bg-white shadow transition-transform ${
                  showHomepage ? 'translate-x-6' : 'translate-x-1'
                }`}
              />
            </button>
          </div>

          <div className="space-y-2">
            <label
              htmlFor="homepage-headline"
              className="block text-xs font-semibold uppercase tracking-wider text-slate-400"
            >
              Homepage Editorial Headline
            </label>
            <input
              id="homepage-headline"
              type="text"
              maxLength={120}
              value={headline}
              onChange={(e) => setHeadline(e.target.value)}
              placeholder="Precision Autonomous Trading Desk"
              className="w-full rounded-xl border border-slate-700/90 bg-obsidian px-3.5 py-2.5 text-sm text-white placeholder-slate-500 focus:border-emerald-500 focus:outline-none"
            />
          </div>

          <div className="space-y-2">
            <label
              htmlFor="homepage-announcement"
              className="block text-xs font-semibold uppercase tracking-wider text-slate-400"
            >
              Optional Live Ticker Announcement
            </label>
            <input
              id="homepage-announcement"
              type="text"
              maxLength={240}
              value={announcement}
              onChange={(e) => setAnnouncement(e.target.value)}
              placeholder="e.g. Phase 6D AI Co-Pilot & 7-Day Free Trial Now Live"
              className="w-full rounded-xl border border-slate-700/90 bg-obsidian px-3.5 py-2.5 text-sm text-white placeholder-slate-500 focus:border-emerald-500 focus:outline-none"
            />
            <p className="text-xs text-slate-500">
              Leave blank to show the default live operational telemetry ticker.
            </p>
          </div>

          <div className="flex items-center justify-between border-t border-slate-800/80 pt-4">
            <div className="text-xs text-slate-500">
              {configQuery.data?.updated_at
                ? `Last updated: ${new Date(configQuery.data.updated_at).toLocaleString()}`
                : 'Default configuration'}
            </div>
            <button
              type="button"
              onClick={handleSave}
              disabled={saveMutation.isPending}
              className="inline-flex items-center gap-2 rounded-xl bg-emerald-500 px-4 py-2.5 text-sm font-semibold text-slate-950 transition hover:bg-emerald-400 disabled:opacity-60"
            >
              {saveMutation.isPending ? (
                <Loader2 className="h-4 w-4 animate-spin" />
              ) : (
                <Save className="h-4 w-4" />
              )}
              Save App Config
            </button>
          </div>
        </div>

        <div className="space-y-4 rounded-2xl border border-slate-800 bg-surface p-6">
          <div className="flex items-center gap-2 text-sm font-semibold text-white">
            <Sparkles className="h-4 w-4 text-emerald-400" />
            Live Sync Behavior
          </div>
          <ul className="space-y-3 text-xs leading-relaxed text-slate-400">
            <li className="rounded-xl border border-slate-800 bg-obsidian/60 p-3">
              <span className="font-semibold text-slate-200">Instant Propagation:</span>{' '}
              Android clients fetch <code className="text-emerald-300">/app/config/</code> on launch
              and resume, immediately showing or hiding the Homepage without requiring an APK update.
            </li>
            <li className="rounded-xl border border-slate-800 bg-obsidian/60 p-3">
              <span className="font-semibold text-slate-200">Auth-Aware UI:</span>{' '}
              Login &amp; Create Account buttons appear only when signed out. Signed-in accounts see
              Workspace entry, AI Co-Pilot, live telemetry, and Sign Out controls instead.
            </li>
            <li className="rounded-xl border border-slate-800 bg-obsidian/60 p-3">
              <span className="font-semibold text-slate-200">Django Admin Mirror:</span>{' '}
              This exact setting is also editable inside Django Unfold under <em>App client config</em>.
            </li>
          </ul>
        </div>
      </div>
    </div>
  );
}
