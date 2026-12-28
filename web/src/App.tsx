import { useEffect, useState } from 'react';
import {
  BrowserRouter,
  NavLink,
  Navigate,
  Route,
  Routes,
} from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import {
  BarChart3,
  Bot,
  ExternalLink,
  Loader2,
  LogOut,
  Menu,
  Radio,
  Server,
  ShieldCheck,
  Smartphone,
  X,
} from 'lucide-react';

import {
  API_ORIGIN,
  clearAuthTokens,
  getAccessToken,
  onUnauthorized,
} from './api/client';
import { fetchMe } from './api/endpoints';
import type { AdminUser } from './api/types';
import { RelayDiagnosticsModal } from './components/RelayDiagnosticsModal';
import { useAblyFleet, type RelayConnectionState } from './hooks/useAblyFleet';
import { AiSettingsPage } from './pages/AiSettingsPage';
import { AnalyticsPage } from './pages/AnalyticsPage';
import { AppConfigPage } from './pages/AppConfigPage';
import { FleetMonitorPage } from './pages/FleetMonitorPage';
import { LoginPage } from './pages/LoginPage';
import { UserDetailPage } from './pages/UserDetailPage';
import { VpsFleetPage } from './pages/VpsFleetPage';

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      retry: 1,
      staleTime: 10_000,
    },
  },
});

function RelayStatusPill({
  state,
  onClick,
}: {
  state: RelayConnectionState;
  onClick: () => void;
}) {
  if (state === 'connected') {
    return (
      <button
        type="button"
        onClick={onClick}
        className="inline-flex items-center gap-2 rounded-full border border-emerald-500/40 bg-emerald-500/15 px-3 py-1 text-[11px] font-semibold tracking-wider text-emerald-300 transition hover:bg-emerald-500/25"
      >
        <span className="relative flex h-2 w-2">
          <span className="absolute inline-flex h-full w-full animate-ping rounded-full bg-emerald-400 opacity-75" />
          <span className="relative inline-flex h-2 w-2 rounded-full bg-emerald-400" />
        </span>
        LIVE RELAY CONNECTED
      </button>
    );
  }
  if (state === 'connecting') {
    return (
      <button
        type="button"
        onClick={onClick}
        className="inline-flex items-center gap-2 rounded-full border border-amber-500/40 bg-amber-500/15 px-3 py-1 text-[11px] font-semibold tracking-wider text-amber-300 transition hover:bg-amber-500/25"
      >
        <Loader2 className="h-3 w-3 animate-spin" />
        CONNECTING RELAY
      </button>
    );
  }
  if (state === 'standby') {
    return (
      <button
        type="button"
        onClick={onClick}
        className="inline-flex items-center gap-2 rounded-full border border-sky-500/40 bg-sky-500/15 px-3 py-1 text-[11px] font-semibold tracking-wider text-sky-300 transition hover:bg-sky-500/25"
      >
        <span className="h-2 w-2 rounded-full bg-sky-400" />
        POLLING STANDBY
      </button>
    );
  }
  return (
    <button
      type="button"
      onClick={onClick}
      className="inline-flex items-center gap-2 rounded-full border border-slate-700 bg-slate-800/80 px-3 py-1 text-[11px] font-semibold tracking-wider text-slate-400 transition hover:border-slate-600 hover:text-slate-200"
    >
      <span className="h-2 w-2 rounded-full bg-slate-500" />
      RELAY OFFLINE
    </button>
  );
}

function AuthenticatedShell({
  user,
  onLogout,
}: {
  user: AdminUser;
  onLogout: () => void;
}) {
  const [sidebarOpen, setSidebarOpen] = useState(false);
  const [diagOpen, setDiagOpen] = useState(false);
  const { connectionState, lastEvent, lastError, reconnect } = useAblyFleet(true);

  const navLinkClass = ({ isActive }: { isActive: boolean }) =>
    `flex items-center gap-2.5 rounded-xl px-3.5 py-2.5 text-sm font-medium transition ${
      isActive
        ? 'bg-emerald-500/15 text-emerald-300 border border-emerald-500/30'
        : 'text-slate-400 hover:bg-slate-800/60 hover:text-slate-100 border border-transparent'
    }`;

  return (
    <div className="flex min-h-screen bg-obsidian text-slate-100">
      {/* Mobile Sidebar Backdrop */}
      {sidebarOpen && (
        <div
          className="fixed inset-0 z-30 bg-black/70 lg:hidden"
          onClick={() => setSidebarOpen(false)}
        />
      )}

      {/* Obsidian Sidebar */}
      <aside
        className={`fixed inset-y-0 left-0 z-40 flex w-64 flex-col border-r border-slate-800/90 bg-surface transition-transform lg:static lg:translate-x-0 ${
          sidebarOpen ? 'translate-x-0' : '-translate-x-full'
        }`}
      >
        <div className="flex h-16 items-center justify-between border-b border-slate-800/90 px-4">
          <div className="flex items-center gap-2.5">
            <div className="flex h-9 w-9 items-center justify-center rounded-xl bg-emerald-500/15 text-emerald-400 border border-emerald-500/30">
              <ShieldCheck className="h-5 w-5" />
            </div>
            <div>
              <div className="text-sm font-bold tracking-tight text-white">TerBet Admin</div>
              <div className="text-[11px] text-slate-400">Live Fleet &amp; Relay</div>
            </div>
          </div>
          <button
            type="button"
            onClick={() => setSidebarOpen(false)}
            className="rounded-lg p-1.5 text-slate-400 hover:bg-slate-800 lg:hidden"
            aria-label="Close navigation menu"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        <nav className="flex-1 space-y-1.5 p-3">
          <NavLink to="/" end className={navLinkClass} onClick={() => setSidebarOpen(false)}>
            <Radio className="h-4 w-4" />
            Live Fleet Monitor
          </NavLink>
          <NavLink to="/vps-fleet" className={navLinkClass} onClick={() => setSidebarOpen(false)}>
            <Server className="h-4 w-4" />
            VPS Worker Fleet
          </NavLink>
          <NavLink to="/analytics" className={navLinkClass} onClick={() => setSidebarOpen(false)}>
            <BarChart3 className="h-4 w-4" />
            Analytics &amp; CSV
          </NavLink>
          <NavLink to="/ai-settings" className={navLinkClass} onClick={() => setSidebarOpen(false)}>
            <Bot className="h-4 w-4" />
            AI Settings &amp; Models
          </NavLink>
          <NavLink to="/app-config" className={navLinkClass} onClick={() => setSidebarOpen(false)}>
            <Smartphone className="h-4 w-4" />
            App Homepage &amp; UI
          </NavLink>
          <a
            href={`${API_ORIGIN}/admin/`}
            target="_blank"
            rel="noreferrer"
            className="flex items-center justify-between rounded-xl border border-transparent px-3.5 py-2.5 text-sm font-medium text-slate-400 transition hover:bg-slate-800/60 hover:text-slate-100"
          >
            <span>Django Unfold Ops</span>
            <ExternalLink className="h-3.5 w-3.5" />
          </a>
        </nav>

        <div className="border-t border-slate-800/90 p-3">
          <div className="mb-2.5 rounded-xl bg-obsidian/70 px-3 py-2">
            <div className="truncate text-xs font-semibold text-white">{user.username}</div>
            <div className="truncate text-[11px] text-slate-400">
              {user.is_superuser ? 'Superuser' : 'Staff Admin'}
            </div>
          </div>
          <button
            type="button"
            onClick={onLogout}
            className="flex w-full items-center justify-center gap-2 rounded-xl border border-slate-700/80 px-3 py-2 text-xs font-semibold text-slate-300 transition hover:border-red-500/40 hover:bg-red-950/30 hover:text-red-300"
          >
            <LogOut className="h-3.5 w-3.5" />
            Sign Out
          </button>
        </div>
      </aside>

      {/* Main Content */}
      <div className="flex min-w-0 flex-1 flex-col">
        <header className="sticky top-0 z-20 flex h-16 items-center justify-between border-b border-slate-800/90 bg-obsidian/90 px-4 backdrop-blur-md lg:px-6">
          <button
            type="button"
            onClick={() => setSidebarOpen(true)}
            className="rounded-lg border border-slate-800 p-2 text-slate-300 hover:bg-surface lg:hidden"
            aria-label="Open navigation menu"
          >
            <Menu className="h-5 w-5" />
          </button>

          <div className="hidden text-xs font-medium text-slate-400 lg:block">
            Control Plane • <span className="font-mono text-slate-300">{API_ORIGIN}</span>
          </div>

          <RelayStatusPill
            state={connectionState}
            onClick={() => setDiagOpen(true)}
          />
        </header>

        <main className="mx-auto w-full max-w-7xl flex-1 p-4 lg:p-6">
          <Routes>
            <Route path="/" element={<FleetMonitorPage lastEvent={lastEvent} />} />
            <Route path="/vps-fleet" element={<VpsFleetPage />} />
            <Route path="/users/:userId" element={<UserDetailPage />} />
            <Route path="/analytics" element={<AnalyticsPage />} />
            <Route path="/ai-settings" element={<AiSettingsPage />} />
            <Route path="/app-config" element={<AppConfigPage />} />
            <Route path="*" element={<Navigate to="/" replace />} />
          </Routes>
        </main>
      </div>

      <RelayDiagnosticsModal
        open={diagOpen}
        onClose={() => setDiagOpen(false)}
        connectionState={connectionState}
        browserError={lastError}
        onReconnect={reconnect}
      />
    </div>
  );
}

function AppContent() {
  const [user, setUser] = useState<AdminUser | null>(null);
  const [booting, setBooting] = useState(true);

  useEffect(() => {
    const unsubscribe = onUnauthorized(() => {
      setUser(null);
      queryClient.clear();
    });

    const token = getAccessToken();
    if (!token) {
      setBooting(false);
      return unsubscribe;
    }

    fetchMe()
      .then((me) => {
        if (me.is_staff || me.is_superuser) {
          setUser(me);
        } else {
          clearAuthTokens();
          setUser(null);
        }
      })
      .catch(() => {
        clearAuthTokens();
        setUser(null);
      })
      .finally(() => setBooting(false));

    return unsubscribe;
  }, []);

  const handleLogout = () => {
    clearAuthTokens();
    queryClient.clear();
    setUser(null);
  };

  if (booting) {
    return (
      <div className="flex min-h-screen items-center justify-center bg-obsidian text-emerald-400">
        <Loader2 className="h-7 w-7 animate-spin" />
      </div>
    );
  }

  if (!user) {
    return <LoginPage onSuccess={(loggedIn) => setUser(loggedIn)} />;
  }

  return <AuthenticatedShell user={user} onLogout={handleLogout} />;
}

export function App() {
  return (
    <QueryClientProvider client={queryClient}>
      <BrowserRouter>
        <AppContent />
      </BrowserRouter>
    </QueryClientProvider>
  );
}

export default App;
