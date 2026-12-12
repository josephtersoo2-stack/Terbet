import { apiDownloadBlob, apiRequest } from './client';
import type {
  AdminAiConfig,
  AdminAiConfigUpdate,
  AdminAiLiveModelsResponse,
  AdminAiLogsResponse,
  AdminAppClientConfig,
  AdminAppClientConfigUpdate,
  AdminLoginResponse,
  AdminUser,
  AnalyticsOverviewResponse,
  FleetResponse,
  RealtimeHealthResponse,
  RemoteCommandLog,
  RemoteCommandType,
  UserDetailResponse,
} from './types';

export function adminLogin(usernameOrEmail: string, password: string): Promise<AdminLoginResponse> {
  const isEmail = usernameOrEmail.includes('@');
  return apiRequest<AdminLoginResponse>('/admin-api/auth/login/', {
    method: 'POST',
    skipAuth: true,
    body: JSON.stringify(
      isEmail
        ? { email: usernameOrEmail, password }
        : { username: usernameOrEmail, password }
    ),
  });
}

export function fetchMe(): Promise<AdminUser> {
  return apiRequest<AdminUser>('/auth/me/');
}

export function fetchFleet(): Promise<FleetResponse> {
  return apiRequest<FleetResponse>('/admin-api/fleet/');
}

export function fetchUserDetail(userId: number | string): Promise<UserDetailResponse> {
  return apiRequest<UserDetailResponse>(`/admin-api/users/${userId}/detail/`);
}

export function sendDeviceCommand(
  deviceUuid: string,
  command: RemoteCommandType,
  payloadJson: Record<string, unknown> = {}
): Promise<RemoteCommandLog> {
  return apiRequest<RemoteCommandLog>(
    `/admin-api/devices/${encodeURIComponent(deviceUuid)}/command/`,
    {
      method: 'POST',
      body: JSON.stringify({
        command,
        payload_json: payloadJson,
      }),
    }
  );
}

export function fetchAnalyticsOverview(params: {
  executionMode: 'ALL' | 'REAL' | 'PAPER';
  days: number;
}): Promise<AnalyticsOverviewResponse> {
  const qs = new URLSearchParams({
    execution_mode: params.executionMode,
    days: String(params.days),
  });
  return apiRequest<AnalyticsOverviewResponse>(
    `/admin-api/analytics/overview/?${qs.toString()}`
  );
}

export function downloadAnalyticsCsv(params: {
  executionMode?: 'ALL' | 'REAL' | 'PAPER';
  days?: number;
  providerId?: string;
  userId?: number;
}): Promise<void> {
  const qs = new URLSearchParams();
  if (params.executionMode && params.executionMode !== 'ALL') {
    qs.set('execution_mode', params.executionMode);
  }
  if (params.days) qs.set('days', String(params.days));
  if (params.providerId) qs.set('provider_id', params.providerId);
  if (params.userId) qs.set('user_id', String(params.userId));
  const query = qs.toString();
  const suffix = query ? `?${query}` : '';
  return apiDownloadBlob(
    `/admin-api/analytics/export.csv${suffix}`,
    `terbet_ledger_${new Date().toISOString().slice(0, 10)}.csv`
  );
}

export function downloadPrivateFile(
  downloadUrl: string,
  originalFilename: string
): Promise<void> {
  return apiDownloadBlob(downloadUrl, originalFilename);
}

export function fetchRealtimeTokenRequest(): Promise<Record<string, unknown>> {
  return apiRequest<Record<string, unknown>>('/realtime/token/', {
    method: 'POST',
    body: JSON.stringify({ exchange: true }),
  });
}

export function fetchRealtimeHealth(): Promise<RealtimeHealthResponse> {
  return apiRequest<RealtimeHealthResponse>('/admin-api/realtime/health/');
}

export function fetchAdminAiConfig(): Promise<AdminAiConfig> {
  return apiRequest<AdminAiConfig>('/admin-api/ai/config/');
}

export function updateAdminAiConfig(patch: AdminAiConfigUpdate): Promise<AdminAiConfig> {
  return apiRequest<AdminAiConfig>('/admin-api/ai/config/', {
    method: 'PATCH',
    body: JSON.stringify(patch),
  });
}

export function fetchLiveAiModels(params?: {
  provider?: 'all' | 'google' | 'openrouter' | 'tokenrouter';
  refresh?: boolean;
}): Promise<AdminAiLiveModelsResponse> {
  const qs = new URLSearchParams();
  if (params?.provider) qs.set('provider', params.provider);
  if (params?.refresh) qs.set('refresh', 'true');
  const query = qs.toString();
  return apiRequest<AdminAiLiveModelsResponse>(
    `/admin-api/ai/models/live/${query ? `?${query}` : ''}`
  );
}

export function fetchAdminAiLogs(params?: {
  limit?: number;
  taskType?: '' | 'PLAN' | 'DECIDE' | 'VISION' | 'CHAT';
  blockedOnly?: boolean;
}): Promise<AdminAiLogsResponse> {
  const qs = new URLSearchParams();
  if (params?.limit) qs.set('limit', String(params.limit));
  if (params?.taskType) qs.set('task_type', params.taskType);
  if (params?.blockedOnly) qs.set('blocked_only', 'true');
  const query = qs.toString();
  return apiRequest<AdminAiLogsResponse>(
    `/admin-api/ai/logs/${query ? `?${query}` : ''}`
  );
}

export function fetchAdminAppConfig(): Promise<AdminAppClientConfig> {
  return apiRequest<AdminAppClientConfig>('/admin-api/app/config/');
}

export function updateAdminAppConfig(
  patch: AdminAppClientConfigUpdate
): Promise<AdminAppClientConfig> {
  return apiRequest<AdminAppClientConfig>('/admin-api/app/config/', {
    method: 'PATCH',
    body: JSON.stringify(patch),
  });
}

