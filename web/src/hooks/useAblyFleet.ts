import { useEffect, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import {
  createClient,
  type PubSubClient,
  type TokenDetails,
} from '@ably/pubsub-device';

import { fetchRealtimeTokenRequest } from '../api/endpoints';
import type { BotLiveSession, BotStatus, FleetResponse } from '../api/types';

export type RelayConnectionState =
  | 'connected'
  | 'connecting'
  | 'disconnected'
  | 'standby';

export interface LiveEventNotification {
  id: string;
  username: string;
  eventType: string;
  message: string;
  timestamp: string;
}

function recalculateSummary(
  prevSummary: FleetResponse['summary'],
  sessions: BotLiveSession[]
): FleetResponse['summary'] {
  const counts: Record<BotStatus, number> = {
    RUNNING: 0,
    ONLINE_IDLE: 0,
    PAUSED: 0,
    DESYNC_HOLD: 0,
    ERROR: 0,
    OFFLINE: 0,
  };
  let totalProfit = 0;

  for (const s of sessions) {
    const st = (s.effective_status || s.status) as BotStatus;
    counts[st] = (counts[st] || 0) + 1;
    totalProfit += Number.parseFloat(s.session_profit || '0') || 0;
  }

  return {
    ...prevSummary,
    total_sessions: sessions.length,
    running: counts.RUNNING,
    online_idle: counts.ONLINE_IDLE,
    paused: counts.PAUSED,
    desync_hold: counts.DESYNC_HOLD,
    error: counts.ERROR,
    offline: counts.OFFLINE,
    fleet_session_profit: totalProfit.toFixed(2),
  };
}

export function useAblyFleet(enabled: boolean) {
  const queryClient = useQueryClient();
  const [connectionState, setConnectionState] =
    useState<RelayConnectionState>('disconnected');
  const [lastEvent, setLastEvent] = useState<LiveEventNotification | null>(null);
  const [lastError, setLastError] = useState<string | null>(null);
  const [retryNonce, setRetryNonce] = useState(0);

  const reconnect = () => setRetryNonce((n) => n + 1);

  useEffect(() => {
    if (!enabled) {
      setConnectionState('disconnected');
      setLastError(null);
      return;
    }

    let cancelled = false;
    let client: PubSubClient | null = null;

    setConnectionState('connecting');
    setLastError(null);

    const formatAblyReason = (
      reason: unknown,
      fallback: string
    ): string => {
      if (!reason || typeof reason !== 'object') return fallback;
      const err = reason as {
        code?: number;
        message?: string;
        cause?: { code?: number; message?: string } | string;
      };
      const base = err.code
        ? `[${err.code}] ${err.message || fallback}`
        : err.message || fallback;
      if (err.cause) {
        if (typeof err.cause === 'string') return `${base} — ${err.cause}`;
        const causeText = err.cause.code
          ? `[${err.cause.code}] ${err.cause.message || ''}`
          : err.cause.message || '';
        if (causeText) return `${base} — ${causeText}`;
      }
      return base;
    };

    const realtime = createClient({
      autoConnect: true,
      authCallback: async (_tokenParams, callback) => {
        try {
          const tokenPayload = await fetchRealtimeTokenRequest();
          if (tokenPayload && (tokenPayload as { mock?: boolean }).mock) {
            if (!cancelled) {
              setConnectionState('standby');
              setLastError('Server is in standby polling mode (ABLY_API_KEY not active).');
            }
            callback('Ably API key not configured on server (standby polling mode).', null);
            return;
          }
          callback(null, tokenPayload as unknown as TokenDetails);
        } catch (err) {
          const msg = err instanceof Error ? err.message : 'Unable to fetch Ably token';
          if (!cancelled) setLastError(`Token endpoint error: ${msg}`);
          console.warn('[TerBet Ably] authCallback error:', msg);
          callback(msg, null);
        }
      },
    });
    client = realtime;

    realtime.connection.on('connected', () => {
      if (!cancelled) {
        setConnectionState('connected');
        setLastError(null);
      }
    });
    realtime.connection.on('connecting', () => {
      if (!cancelled) setConnectionState('connecting');
    });
    realtime.connection.on(['disconnected', 'suspended', 'failed', 'closed'], (stateChange) => {
      const formatted = formatAblyReason(
        stateChange?.reason,
        stateChange?.current || 'Disconnected'
      );
      console.warn('[TerBet Ably] connection state:', stateChange?.current, formatted);
      if (!cancelled) {
        setLastError(formatted);
        setConnectionState((prev) => (prev === 'standby' ? 'standby' : 'disconnected'));
      }
    });

    const channel = realtime.channels.get('admin:fleet');
    channel.on('failed', (stateChange) => {
      const formatted = formatAblyReason(stateChange?.reason, 'Channel attach failed');
      console.warn('[TerBet Ably] channel failed:', formatted);
      if (!cancelled) setLastError(`Channel admin:fleet: ${formatted}`);
    });

    const mergeIntoFleetCache = (incoming: Partial<BotLiveSession> & { event_type?: string; message?: string; timestamp?: string }) => {
      const deviceUuid = incoming.device_uuid;
      if (!deviceUuid) return;

      queryClient.setQueryData<FleetResponse>(['fleet'], (old) => {
        if (!old) return old;
        const idx = old.sessions.findIndex(
          (item) => item.device_uuid === deviceUuid
        );
        const nowIso = incoming.last_heartbeat_at || incoming.timestamp || new Date().toISOString();
        let nextSessions: BotLiveSession[];

        if (idx >= 0) {
          const prev = old.sessions[idx];
          const updated: BotLiveSession = {
            ...prev,
            ...incoming,
            device_uuid: deviceUuid,
            arbitration_mode: incoming.arbitration_mode ?? prev.arbitration_mode,
            fleet_pnl: incoming.fleet_pnl ?? prev.fleet_pnl,
            fleet_stop_loss_remaining:
              incoming.fleet_stop_loss_remaining ?? prev.fleet_stop_loss_remaining,
            tab_summaries: Array.isArray(incoming.tab_summaries)
              ? incoming.tab_summaries
              : prev.tab_summaries,
            effective_status: (incoming.status || prev.status) as BotStatus,
            is_stale: false,
            last_heartbeat_at: nowIso,
          };
          nextSessions = [...old.sessions];
          nextSessions[idx] = updated;
        } else if (incoming.user_id && incoming.username) {
          const created: BotLiveSession = {
            id: incoming.id || Date.now(),
            user_id: incoming.user_id,
            username: incoming.username,
            email: incoming.email || '',
            device_uuid: deviceUuid,
            device_model: incoming.device_model || 'Android Device',
            android_version: incoming.android_version || '',
            app_version_code: incoming.app_version_code || 1,
            subscription_status: incoming.subscription_status || 'ACTIVE',
            plan_name: incoming.plan_name || 'Pro Monthly',
            status: (incoming.status || 'RUNNING') as BotStatus,
            effective_status: (incoming.status || 'RUNNING') as BotStatus,
            is_stale: false,
            provider_id: incoming.provider_id || '',
            game_id: incoming.game_id || '',
            strategy_name: incoming.strategy_name || '',
            execution_mode: incoming.execution_mode || 'PAPER',
            current_step: incoming.current_step ?? 1,
            max_steps: incoming.max_steps ?? 6,
            live_balance: incoming.live_balance || '0.00',
            session_profit: incoming.session_profit || '0.00',
            open_tabs_count: incoming.open_tabs_count ?? 1,
            arbitration_mode: incoming.arbitration_mode || 'PARALLEL_PER_WALLET',
            fleet_pnl: incoming.fleet_pnl || incoming.session_profit || '0.00',
            fleet_stop_loss_remaining: incoming.fleet_stop_loss_remaining || '37000.00',
            tab_summaries: Array.isArray(incoming.tab_summaries) ? incoming.tab_summaries : [],
            last_event_text: incoming.last_event_text || incoming.message || '',
            last_heartbeat_at: nowIso,
          };
          nextSessions = [created, ...old.sessions];
        } else {
          return old;
        }

        return {
          ...old,
          sessions: nextSessions,
          summary: recalculateSummary(old.summary, nextSessions),
          server_time: nowIso,
        };
      });

      if (incoming.event_type && incoming.username && !cancelled) {
        setLastEvent({
          id: `${incoming.device_uuid}-${Date.now()}`,
          username: incoming.username,
          eventType: incoming.event_type,
          message: incoming.message || incoming.last_event_text || incoming.event_type,
          timestamp: incoming.timestamp || new Date().toISOString(),
        });
      }
    };

    channel.subscribe('HEARTBEAT', (msg) => {
      if (msg.data && typeof msg.data === 'object') {
        mergeIntoFleetCache(msg.data as Partial<BotLiveSession>);
      }
    });

    channel.subscribe('STATE_EVENT', (msg) => {
      if (msg.data && typeof msg.data === 'object') {
        mergeIntoFleetCache(
          msg.data as Partial<BotLiveSession> & {
            event_type?: string;
            message?: string;
            timestamp?: string;
          }
        );
      }
    });

    return () => {
      cancelled = true;
      channel.unsubscribe();
      client?.close();
    };
  }, [enabled, queryClient, retryNonce]);

  return { connectionState, lastEvent, lastError, reconnect };
}
