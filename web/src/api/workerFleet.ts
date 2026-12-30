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

export interface TabTelemetry {
  game: string;
  browser_running: boolean;
  game_open: boolean;
  ws_connected: boolean;
  ws_frame_count: number;
  ws_open_count: number;
  ws_age_sec: string | null;
  panel_ready: boolean;
  panel_status: string;
  panel_detail: string;
  panel_config_version?: number | null;
  balance_verified?: boolean;
  auth_verified?: boolean;
  detected_currency: string;
  rounds_captured: number;
  last_round_id: string | null;
  last_multiplier: string | null;
  last_feed_at: string | null;
  current_url: string;
  state: string;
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
  tab_telemetry_json?: Record<string, TabTelemetry>;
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
  | 'CONFIG_UPDATED'
  | 'LAUNCH_BROWSERS'
  | 'STOP_PROVIDER'
  | 'SETUP_PANELS'
  | 'START_WORKING';

export interface WorkerFeedSummary {
  provider: string;
  game: string;
  total_rounds: number;
  latest_round_id: string | null;
  latest_multiplier: string | null;
  last_seen_at: string | null;
}

export interface WorkerFeedRound {
  id: number;
  provider: string;
  game: string;
  round_id: string;
  crash_multiplier: string;
  source_ts: string;
  receive_ts: string;
  data_source: string;
  validity_status: string;
  created_at: string;
}

export interface WorkerFeedsResponse {
  server_time: string;
  total_matching: number;
  limit: number;
  summary: WorkerFeedSummary[];
  rounds: WorkerFeedRound[];
}

export interface WorkerFeedFilters {
  provider?: string;
  game?: string;
  date_from?: string;
  date_to?: string;
  limit?: number;
}

function buildFeedQueryString(filters: WorkerFeedFilters): string {
  const params = new URLSearchParams();
  if (filters.provider) params.set('provider', filters.provider);
  if (filters.game) params.set('game', filters.game);
  if (filters.date_from) params.set('date_from', filters.date_from);
  if (filters.date_to) params.set('date_to', filters.date_to);
  if (filters.limit) params.set('limit', String(filters.limit));
  return params.toString();
}

export function fetchWorkerFeeds(filters: WorkerFeedFilters = {}): Promise<WorkerFeedsResponse> {
  const qs = buildFeedQueryString(filters);
  return apiRequest<WorkerFeedsResponse>(`/worker/dashboard/feeds/${qs ? `?${qs}` : ''}`);
}

export async function downloadWorkerFeedsExport(
  exportFormat: 'csv' | 'json',
  filters: WorkerFeedFilters = {}
): Promise<string> {
  const params = new URLSearchParams(buildFeedQueryString(filters));
  params.set('export_format', exportFormat);
  const token = getAccessToken();
  const url = `${API_BASE_URL}/worker/dashboard/feeds/export/?${params.toString()}`;
  const res = await fetch(url, {
    headers: token ? { Authorization: `Bearer ${token}` } : {},
  });
  if (!res.ok) {
    throw new Error(`Export failed (${res.status})`);
  }
  const cd = res.headers.get('Content-Disposition') || '';
  const match = cd.match(/filename="([^"]+)"/i);
  const filename = match ? match[1] : `terbet_feeds.${exportFormat}`;
  const blob = await res.blob();
  const blobUrl = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = blobUrl;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  window.setTimeout(() => URL.revokeObjectURL(blobUrl), 2000);
  return filename;
}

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

import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { API_BASE_URL } from './client';

export interface DashboardFleetPolicy {
  name: string;
  base_stake: string;
  progression_multiplier: string;
  max_steps: number;
  per_provider_profit_lock: string;
  fleet_daily_profit_target: string;
  account_daily_stop_loss: string;
  fleet_daily_stop_loss: string;
  max_concurrent_ladders: number;
  max_deep_ladders_step4_plus: number;
  deep_ladder_start_step: number;
  trigger_threshold_multiplier: string;
  auto_cashout_multiplier: string;
  trigger_consecutive_rounds: number;
  snapshot_auto_step_threshold: number;
  timezone_name: string;
  max_base_stake: string;
  max_steps_ceiling: number;
  max_single_bet_cap: string;
  max_account_daily_stop_loss: string;
  max_fleet_daily_stop_loss: string;
  max_concurrent_ladders_ceiling: number;
  max_deep_ladders_ceiling: number;
  cold_wave_enabled: boolean;
  cold_wave_trigger_step: number;
  cold_wave_observation_window: number;
  cold_wave_threshold: string;
  cold_wave_min_cold_count: number;
  cold_wave_pause_sec: number;
  cold_wave_discard_triggers: boolean;
  cold_wave_require_manual_resume: boolean;
  heartbeat_interval_sec: number;
  worker_offline_threshold_sec: number;
  ws_stale_threshold_sec: number;
  connection_overlay_threshold_sec: number;
  max_tab_reload_attempts: number;
  reload_cooldown_sec: number;
  is_active?: boolean;
  config_version: number;
  updated_by: string;
  updated_at: string | null;
  effective_schedule: string[];
  max_single_ladder_exposure: string;
}

export type DashboardFleetPolicyInput = Omit<
  DashboardFleetPolicy,
  'is_active' | 'config_version' | 'updated_by' | 'updated_at' | 'effective_schedule' | 'max_single_ladder_exposure'
>;

export interface DashboardPolicyResponse {
  configured: boolean;
  policy: DashboardFleetPolicy | null;
  defaults?: DashboardFleetPolicy;
}

export interface DashboardProviderPolicy {
  provider: string;
  enabled: boolean;
  mode: WorkerProviderMode;
  game_1: string;
  game_2: string;
  override_base_stake: string | null;
  override_profit_lock: string | null;
  override_account_stop_loss: string | null;
  override_max_steps: number | null;
  proxy_enabled: boolean;
  proxy_server: string;
  proxy_username: string;
  proxy_bypass: string;
  proxy_configured: boolean;
  has_proxy_password: boolean;
  proxy_updated_at?: string | null;
  proxy_password?: string;
  clear_proxy_password?: boolean;
  proxy_quick_paste?: string;
  updated_at?: string | null;
}

export interface ParsedProxyFields {
  server: string;
  username: string;
  password: string;
}

export interface DashboardProvidersResponse {
  providers: DashboardProviderPolicy[];
  config_version: number | null;
}

export class PolicyValidationError extends Error {
  status: number;
  fieldErrors: Record<string, string[]>;

  constructor(message: string, status: number, fieldErrors: Record<string, string[]>) {
    super(message);
    this.name = 'PolicyValidationError';
    this.status = status;
    this.fieldErrors = fieldErrors;
  }
}

async function policyApiRequest<T>(path: string, options: RequestInit = {}): Promise<T> {
  const token = getAccessToken();
  const res = await fetch(`${API_BASE_URL}${path}`, {
    ...options,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(options.headers || {}),
    },
  });
  const text = await res.text();
  let body: Record<string, unknown> = {};
  try {
    body = text ? (JSON.parse(text) as Record<string, unknown>) : {};
  } catch {
    body = {};
  }

  if (!res.ok) {
    const fieldErrors: Record<string, string[]> = {};
    for (const [k, v] of Object.entries(body)) {
      if (Array.isArray(v)) {
        fieldErrors[k] = v.map((item) =>
          typeof item === 'string' ? item : JSON.stringify(item)
        );
      } else if (typeof v === 'string' && k !== 'detail') {
        fieldErrors[k] = [v];
      }
    }
    const detail =
      typeof body.detail === 'string'
        ? body.detail
        : fieldErrors.non_field_errors?.[0] || `Validation failed (${res.status})`;
    throw new PolicyValidationError(detail, res.status, fieldErrors);
  }
  return body as T;
}

export function fetchDashboardPolicy(): Promise<DashboardPolicyResponse> {
  return apiRequest<DashboardPolicyResponse>('/worker/dashboard/policy/');
}

export function saveDashboardPolicy(
  payload: Partial<DashboardFleetPolicyInput>,
  method: 'PUT' | 'PATCH' = 'PUT'
): Promise<DashboardPolicyResponse> {
  return policyApiRequest<DashboardPolicyResponse>('/worker/dashboard/policy/', {
    method,
    body: JSON.stringify(payload),
  });
}

export function fetchDashboardProviders(): Promise<DashboardProvidersResponse> {
  return apiRequest<DashboardProvidersResponse>('/worker/dashboard/providers/');
}

export function saveDashboardProviders(
  providers: DashboardProviderPolicy[]
): Promise<DashboardProvidersResponse> {
  return policyApiRequest<DashboardProvidersResponse>('/worker/dashboard/providers/', {
    method: 'PUT',
    body: JSON.stringify({ providers }),
  });
}

export function parseProxyQuickPaste(raw: string): Promise<ParsedProxyFields> {
  return policyApiRequest<ParsedProxyFields>('/worker/dashboard/providers/parse-proxy/', {
    method: 'POST',
    body: JSON.stringify({ raw }),
  });
}

export type LoginSessionStatus =
  | 'REQUESTED'
  | 'READY'
  | 'ACTIVE'
  | 'CLOSING'
  | 'CLOSED'
  | 'EXPIRED'
  | 'FAILED';

export interface LoginSessionMeta {
  session_id: string;
  provider: string;
  requested_by: string;
  status: LoginSessionStatus;
  claimed_at: string | null;
  expires_at: string;
  connect_deadline: string;
  auth_verified: boolean;
  status_note: string;
  created_at: string | null;
  closed_at: string | null;
}

export interface StartLoginSessionResponse {
  session_id: string;
  provider: string;
  status: LoginSessionStatus;
  ws_url: string;
  expires_at: string;
  connect_deadline: string;
}

export function startLoginSession(
  provider: string,
  options: { force_pause?: boolean; worker_id?: string } = {}
): Promise<StartLoginSessionResponse> {
  return policyApiRequest<StartLoginSessionResponse>(
    `/worker/dashboard/providers/${encodeURIComponent(provider)}/login-session/`,
    {
      method: 'POST',
      body: JSON.stringify(options),
    }
  );
}

export function fetchLoginSessionStatus(
  provider: string
): Promise<{ session: LoginSessionMeta | null }> {
  return apiRequest<{ session: LoginSessionMeta | null }>(
    `/worker/dashboard/providers/${encodeURIComponent(provider)}/login-session/`
  );
}

export function closeLoginSession(
  provider: string
): Promise<{ session: LoginSessionMeta | null; detail?: string }> {
  return policyApiRequest<{ session: LoginSessionMeta | null; detail?: string }>(
    `/worker/dashboard/providers/${encodeURIComponent(provider)}/login-session/close/`,
    { method: 'POST', body: JSON.stringify({}) }
  );
}

export function useDashboardPolicyQuery(enabled = true) {
  return useQuery({
    queryKey: ['worker-dashboard-policy'],
    queryFn: fetchDashboardPolicy,
    enabled,
  });
}

export function useSaveDashboardPolicyMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({
      payload,
      method = 'PUT',
    }: {
      payload: Partial<DashboardFleetPolicyInput>;
      method?: 'PUT' | 'PATCH';
    }) => saveDashboardPolicy(payload, method),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['worker-dashboard-policy'] });
      void queryClient.invalidateQueries({ queryKey: ['worker-dashboard-overview'] });
    },
  });
}

export function useDashboardProvidersQuery(enabled = true) {
  return useQuery({
    queryKey: ['worker-dashboard-providers'],
    queryFn: fetchDashboardProviders,
    enabled,
  });
}

export function useSaveDashboardProvidersMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (providers: DashboardProviderPolicy[]) => saveDashboardProviders(providers),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['worker-dashboard-providers'] });
      void queryClient.invalidateQueries({ queryKey: ['worker-dashboard-policy'] });
      void queryClient.invalidateQueries({ queryKey: ['worker-dashboard-overview'] });
    },
  });
}

export interface StreakRoundEntry {
  round_id: string;
  multiplier: string;
  at: string;
}

export interface ColdRoundEvent {
  provider: string;
  game: string;
  round_id: string;
  multiplier: string;
  at: string;
  date_wat: string;
  run_index: number;
  run_length: number;
  run_status: 'BROKEN_EVEN' | 'ONGOING' | 'GAP_BROKEN';
  break_even_round_id: string | null;
  break_even_multiplier: string | null;
  break_even_at: string | null;
}

export interface StreakRecord {
  provider: string;
  game: string;
  length: number;
  status: 'BROKEN_EVEN' | 'ONGOING' | 'GAP_BROKEN';
  start_round_id: string;
  end_round_id: string;
  start_at: string;
  end_at: string;
  date_wat: string;
  duration_sec: number;
  multipliers: string[];
  round_entries?: StreakRoundEntry[];
  min_multiplier: string;
  avg_multiplier: string;
  break_even_round_id: string | null;
  break_even_multiplier: string | null;
  break_even_at: string | null;
}

export interface StreakGameSummary {
  provider: string;
  game: string;
  total_rounds: number;
  cold_rounds: number;
  recovery_rounds: number;
  cold_rate_pct: string;
  hit_rate_pct: string;
  total_streaks: number;
  break_even_count: number;
  gap_count: number;
  max_streak: number;
  max_streak_detail: StreakRecord | null;
  avg_streak: string;
  current_streak: number;
  current_streak_multipliers: string[];
  last_streak?: StreakRecord | null;
  over_max_steps_count: number;
  last_round_id: string;
  last_multiplier: string;
  last_seen_at: string;
  distribution: Record<string, number>;
}

export interface StreakDistributionRow {
  bucket: string;
  count: number;
  pct: string;
  cumulative_pct: string;
}

export interface StreakStepSurvivalRow {
  step: number;
  stake_ngn: string | null;
  exact_count: number;
  reached_count: number;
  exceeded_count: number;
  clear_pct: string;
  exceed_pct: string;
}

export interface StreakDailyRow {
  date: string;
  total_rounds: number;
  cold_rounds: number;
  cold_rate_pct: string;
  streak_count: number;
  max_streak: number;
  avg_streak: string;
  over_max_steps_count: number;
}

export interface WorkerStreaksResponse {
  server_time: string;
  timezone: string;
  threshold: string;
  include_mock: boolean;
  min_streak: number;
  max_steps_policy: number;
  overview: {
    total_rounds: number;
    cold_rounds: number;
    recovery_rounds: number;
    cold_rate_pct: string;
    hit_rate_pct: string;
    total_streaks: number;
    break_even_count: number;
    gap_count: number;
    max_streak: number;
    max_streak_detail: StreakRecord | null;
    avg_streak: string;
    over_max_steps_count: number;
    matching_streak_rows: number;
    matching_cold_events?: number;
  };
  game_summaries: StreakGameSummary[];
  distribution: StreakDistributionRow[];
  step_survival: StreakStepSurvivalRow[];
  daily_breakdown: StreakDailyRow[];
  streaks: StreakRecord[];
  cold_events?: ColdRoundEvent[];
}

export interface WorkerStreakFilters {
  threshold?: string;
  provider?: string;
  game?: string;
  date_from?: string;
  date_to?: string;
  min_streak?: number;
  include_mock?: boolean;
  limit?: number;
}

function buildStreakQuery(filters: WorkerStreakFilters): string {
  const params = new URLSearchParams();
  if (filters.threshold) params.set('threshold', filters.threshold);
  if (filters.provider) params.set('provider', filters.provider);
  if (filters.game) params.set('game', filters.game);
  if (filters.date_from) params.set('date_from', filters.date_from);
  if (filters.date_to) params.set('date_to', filters.date_to);
  if (filters.min_streak && filters.min_streak > 1) params.set('min_streak', String(filters.min_streak));
  if (filters.include_mock) params.set('include_mock', '1');
  if (filters.limit) params.set('limit', String(filters.limit));
  const qs = params.toString();
  return qs ? `?${qs}` : '';
}

export function fetchWorkerStreaks(filters: WorkerStreakFilters = {}): Promise<WorkerStreaksResponse> {
  return apiRequest<WorkerStreaksResponse>(`/worker/dashboard/streaks/${buildStreakQuery(filters)}`);
}

export async function downloadWorkerStreaksCsv(filters: WorkerStreakFilters = {}): Promise<string> {
  const token = getAccessToken();
  const path = `/terbet-api/v1/worker/dashboard/streaks/export/${buildStreakQuery({ ...filters, limit: 500 })}`;
  const resp = await fetch(`${API_ORIGIN}${path}`, {
    headers: token ? { Authorization: `Bearer ${token}` } : {},
  });
  if (!resp.ok) {
    throw new Error(`Export failed (${resp.status})`);
  }
  const cd = resp.headers.get('Content-Disposition') || '';
  const match = cd.match(/filename="?([^"]+)"?/i);
  const filename = match ? match[1] : `terbet_streaks.csv`;
  const blob = await resp.blob();
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
  return filename;
}

