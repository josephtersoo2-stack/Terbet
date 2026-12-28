import { API_ORIGIN, apiRequest, getAccessToken } from './client';

export type WorkerProviderMode = 'OBSERVE_ONLY' | 'PAPER' | 'LIVE';

export interface WorkerPolicySummary {
  name: string;
  config_version: number;
  updated_at: string;
  effective_fleet_daily_stop_loss: string;
  effective_fleet_daily_profit_target: string;
  effective_per_provider_profit_lock: string;
  effective_account_daily_stop_loss: string;
  effective_max_steps: number;
  effective_schedule_ngn: string[];
  max_ladder_exposure_ngn: string;
  worker_offline_threshold_sec: number;
  ws_stale_threshold_sec: number;
  providers: Array<{
    provider: string;
    enabled: boolean;
    mode: WorkerProviderMode;
    game_1: string;
    game_2: string;
  }>;
}

export interface WorkerInstanceSummary {
  worker_id: string;
  hostname: string;
  git_commit: string;
  config_version: number;
  status: string;
  computed_status: string;
  is_online: boolean;
  heartbeat_age_sec: number | null;
  last_heartbeat_at: string | null;
  cpu_pct: string;
  ram_used_mb: number;
  disk_used_pct: string;
  uptime_sec: number;
  is_emergency_stopped: boolean;
}

export interface WorkerAccountSummary {
  worker_id: string;
  provider: string;
  mode: WorkerProviderMode;
  tab1_game: string;
  tab2_game: string;
  auth_ok: boolean;
  proxy_exit_ip: string;
  balance_ngn: string;
  daily_pnl_ngn: string;
  active_step: number;
  state: string;
  tab1_ws_age_sec: string | null;
  tab2_ws_age_sec: string | null;
  updated_at: string;
}

export interface WorkerCommandRecord {
  command_id: string;
  worker_id: string;
  command_type: string;
  payload_json: Record<string, unknown>;
  status: 'PENDING' | 'ACKED' | 'REJECTED' | 'EXPIRED';
  issued_by: string;
  issued_at: string | null;
  expires_at: string | null;
  acked_at: string | null;
  ack_payload_json: Record<string, unknown>;
  round_trip_ms: number | null;
}

export interface WorkerSnapshotMeta {
  id: number;
  worker_id: string;
  provider: string;
  game: string;
  trigger_reason: string;
  image_url: string;
  captured_at: string;
}

export interface WorkerDashboardOverview {
  server_time: string;
  policy: WorkerPolicySummary | null;
  fleet_summary: {
    fleet_daily_pnl_ngn: string;
    exposure_used_ngn: string;
  };
  workers: WorkerInstanceSummary[];
  accounts: WorkerAccountSummary[];
  commands: WorkerCommandRecord[];
  snapshots: WorkerSnapshotMeta[];
}

export type WorkerCommandType =
  | 'PING_WORKER'
  | 'PAUSE_SINGLE_TAB'
  | 'PAUSE_ACCOUNT'
  | 'RESET_TAB_STEP'
  | 'FORCE_FLEET_PAUSE'
  | 'EMERGENCY_STOP'
  | 'CAPTURE_SNAPSHOT'
  | 'SET_MODE'
  | 'RESUME'
  | 'CONFIG_UPDATED';

export function fetchWorkerDashboardOverview(): Promise<WorkerDashboardOverview> {
  return apiRequest<WorkerDashboardOverview>('/worker/dashboard/overview/');
}

export function sendWorkerDashboardCommand(params: {
  worker_id: string;
  command_type: WorkerCommandType;
  payload_json?: Record<string, unknown>;
  ttl_sec?: number;
}): Promise<WorkerCommandRecord> {
  return apiRequest<WorkerCommandRecord>('/worker/dashboard/commands/', {
    method: 'POST',
    body: JSON.stringify(params),
  });
}

export function fetchWorkerRealtimeToken(): Promise<Record<string, unknown>> {
  return apiRequest<Record<string, unknown>>('/worker/dashboard/realtime-token/', {
    method: 'POST',
    body: JSON.stringify({ exchange: true }),
  });
}

export async function fetchAuthorizedSnapshotBlobUrl(imageUrl: string): Promise<string> {
  const fullUrl = imageUrl.startsWith('http') ? imageUrl : `${API_ORIGIN}${imageUrl}`;
  const token = getAccessToken();
  const res = await fetch(fullUrl, {
    headers: token ? { Authorization: `Bearer ${token}` } : {},
  });
  if (!res.ok) {
    throw new Error(`Snapshot fetch failed (${res.status})`);
  }
  const blob = await res.blob();
  return URL.createObjectURL(blob);
}
