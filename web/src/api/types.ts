export type BotStatus =
  | 'ONLINE_IDLE'
  | 'RUNNING'
  | 'PAUSED'
  | 'DESYNC_HOLD'
  | 'ERROR'
  | 'OFFLINE';

export type RemoteCommandType =
  | 'REMOTE_PAUSE'
  | 'REMOTE_EMERGENCY_STOP'
  | 'PUSH_OTA_SELECTOR'
  | 'FORCE_LOGOUT';

export interface SubscriptionSummary {
  plan_name: string;
  status: 'ACTIVE' | 'GRACE_PERIOD' | 'EXPIRED' | 'SUSPENDED';
  is_entitled: boolean;
  current_period_start: string;
  current_period_end: string;
  max_devices: number;
  ai_daily_call_limit: number;
}

export interface UserDevice {
  id: string;
  device_uuid: string;
  device_model: string;
  android_version: string;
  app_version_code: number;
  is_active: boolean;
  last_active_at: string;
  created_at: string;
}

export interface AdminUser {
  id: number;
  username: string;
  email: string;
  phone_number: string;
  is_staff: boolean;
  is_superuser: boolean;
  subscription: SubscriptionSummary | null;
  devices: UserDevice[];
  ai_daily_call_limit: number;
  remaining_daily_ai_quota: number;
}

export interface AdminLoginResponse {
  access: string;
  refresh: string;
  user: AdminUser;
}

export interface BotLiveSession {
  id: number;
  user_id: number;
  username: string;
  email: string;
  device_uuid: string;
  device_model: string;
  android_version: string;
  app_version_code: number;
  subscription_status: string;
  plan_name: string;
  status: BotStatus;
  effective_status?: BotStatus;
  is_stale?: boolean;
  provider_id: string;
  game_id: string;
  strategy_name: string;
  execution_mode: 'REAL' | 'PAPER';
  current_step: number;
  max_steps: number;
  live_balance: string;
  session_profit: string;
  open_tabs_count: number;
  last_event_text: string;
  last_heartbeat_at: string;
}

export interface FleetSummary {
  total_sessions: number;
  running: number;
  online_idle: number;
  paused: number;
  desync_hold: number;
  error: number;
  offline: number;
  active_seats: number;
  max_seats: number;
  fleet_session_profit: string;
}

export interface FleetResponse {
  summary: FleetSummary;
  sessions: BotLiveSession[];
  server_time: string;
}

export interface CloudTarget {
  id: string;
  timeframe: string;
  target_amount: string;
  current_amount: string;
  global_stop_loss: string;
  start_time: number;
  end_time: number;
  status: string;
  updated_at: number;
}

export interface CloudTargetSplit {
  id: string;
  target_id: string;
  provider_id: string;
  game_id: string;
  allocated_amount: string;
  current_amount: string;
  strategy_id: string;
  status: string;
  auto_lock_on_hit: boolean;
  updated_at: number;
}

export interface CloudStrategy {
  id: string;
  name: string;
  strategy_type: string;
  config_json: Record<string, unknown>;
  is_deleted: boolean;
  updated_at: number;
}

export interface CloudBetLedger {
  id: string;
  tab_id: string;
  provider_id: string;
  game_id: string;
  strategy_id: string;
  strategy_name: string;
  target_split_id: string | null;
  execution_mode: 'REAL' | 'PAPER';
  timestamp: number;
  stake: string;
  target_odds: string;
  crash_multiplier: string;
  result: 'WIN' | 'LOSS';
  pnl: string;
  balance_after: string;
  martingale_step: number;
}

export interface UserPrivateFile {
  id: string;
  category: 'CSV_EXPORT' | 'STRATEGY_BACKUP' | 'DOM_DUMP';
  original_filename: string;
  mime_type: string;
  size_bytes: number;
  sha256: string;
  created_at: string;
  download_url: string;
}

export interface RemoteCommandLog {
  id: string;
  issued_by_username: string;
  device_uuid: string;
  command: RemoteCommandType;
  payload_json: Record<string, unknown>;
  acknowledged: boolean;
  created_at: string;
  tokens_blacklisted?: number;
}

export interface UserDetailResponse {
  user: {
    id: number;
    username: string;
    email: string;
    phone_number: string;
    is_active: boolean;
    date_joined: string;
    last_login: string | null;
  };
  subscription: SubscriptionSummary | null;
  devices: UserDevice[];
  live_sessions: BotLiveSession[];
  targets: CloudTarget[];
  target_splits: CloudTargetSplit[];
  strategies: CloudStrategy[];
  recent_ledger: CloudBetLedger[];
  private_files: UserPrivateFile[];
  recent_commands: RemoteCommandLog[];
}

export interface ProviderAnalyticsRow {
  provider_id: string;
  bets: number;
  wins: number;
  win_rate_pct: number;
  total_staked: string;
  net_pnl: string;
  roi_pct: number;
}

export interface DailyPnlPoint {
  date: string;
  bets: number;
  wins: number;
  net_pnl: number;
  cumulative_pnl: number;
}

export interface HeatmapDay {
  date: string;
  bets: number;
  net_pnl: number;
  status: 'HIT' | 'MISS' | 'FLAT' | 'NONE';
}

export interface AnalyticsOverviewResponse {
  window_days: number;
  execution_mode: string;
  active_seats: number;
  max_seats: number;
  total_bets: number;
  wins: number;
  losses: number;
  win_rate_pct: number;
  total_staked: string;
  net_pnl: string;
  roi_pct: number;
  max_drawdown: string;
  by_provider: ProviderAnalyticsRow[];
  daily_pnl: DailyPnlPoint[];
  monthly_heatmap: HeatmapDay[];
}

export interface RealtimeHealthResponse {
  driver: string;
  key_configured: boolean;
  key_name: string;
  server_time_ms: number;
  server_time_iso: string;
  ably_exchange_ok: boolean;
  ably_status_code: number | null;
  granted_capability: string;
  error: string | null;
}

export type AiProviderId = 'google' | 'openrouter' | 'tokenrouter';

export interface AdminAiProviderKeyStatus {
  configured: boolean;
  env_var: string;
  base_url?: string;
}

export interface AdminAiTodayStats {
  calls_today: number;
  blocked_today: number;
  estimated_cost_usd_today: string;
}

export interface AdminAiConfig {
  id: number;
  name: string;
  is_active: boolean;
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
  updated_at: string | null;
  providers: Record<AiProviderId, AdminAiProviderKeyStatus>;
  today_stats: AdminAiTodayStats;
}

export interface AdminAiConfigUpdate {
  name?: string;
  prefer_free_models?: boolean;
  fast_decision_primary?: string;
  fast_decision_fallback?: string;
  fast_decision_free_fallback?: string;
  vision_navigator_primary?: string;
  vision_navigator_fallback?: string;
  vision_navigator_free_fallback?: string;
  planner_primary?: string;
  planner_fallback?: string;
  planner_free_fallback?: string;
  planner_system_prompt?: string;
  decision_system_prompt?: string;
  vision_system_prompt?: string;
  min_dwell_rounds_before_switch?: number;
  max_wallet_risk_percent?: number;
}

export interface LiveProviderStatus {
  configured: boolean;
  ok: boolean;
  count: number;
  error: string | null;
  source: string;
}

export interface LiveProviderModel {
  spec: string;
  provider: AiProviderId;
  id: string;
  name: string;
  is_free: boolean;
  supports_vision: boolean;
  context_length: number | null;
  prompt_price_per_m: string | null;
  completion_price_per_m: string | null;
  description: string;
}

export interface AdminAiLiveModelsResponse {
  fetched_at: string;
  cached: boolean;
  provider_filter: string;
  providers: Partial<Record<AiProviderId, LiveProviderStatus>>;
  total_models: number;
  free_models_count: number;
  models: LiveProviderModel[];
}

export interface AdminAiDecisionLog {
  id: string;
  username: string;
  task_type: 'PLAN' | 'DECIDE' | 'VISION' | 'CHAT';
  model_used: string;
  was_blocked_by_risk_policy: boolean;
  risk_block_reason: string;
  prompt_tokens: number;
  completion_tokens: number;
  estimated_cost_usd: string;
  latency_ms: number;
  created_at: string;
}

export interface AdminAiLogsResponse {
  count: number;
  logs: AdminAiDecisionLog[];
}

export interface AdminAppClientConfig {
  show_homepage_on_app: boolean;
  homepage_headline: string;
  homepage_announcement: string;
  updated_at: string | null;
}

export interface AdminAppClientConfigUpdate {
  show_homepage_on_app?: boolean;
  homepage_headline?: string;
  homepage_announcement?: string;
}



