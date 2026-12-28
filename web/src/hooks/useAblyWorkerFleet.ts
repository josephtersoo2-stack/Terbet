import { useEffect, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { createClient, type PubSubClient, type TokenDetails } from '@ably/pubsub-device';

import { fetchWorkerRealtimeToken } from '../api/workerFleet';

export interface LiveTabTick {
  provider: string;
  game: string;
  round_id: string;
  crash_multiplier: string;
  state: string;
  ws_age_sec: string;
  timestamp: string;
}

export interface CommandAckToast {
  command_id: string;
  command_type: string;
  status: string;
  round_trip_ms: number | null;
  reason?: string;
}

const WORKER_FLEET_CHANNEL = 'terbet:worker-fleet';

const INVALIDATING_EVENTS = [
  'WORKER_ONLINE',
  'WORKER_OFFLINE',
  'TRIGGER_READY',
  'TRIGGER_EXPIRED',
  'WIN',
  'LOSS',
  'SLICE_LOCKED',
  'FLEET_LOCKED',
  'STALE_FEED',
  'AUTH_REQUIRED',
  'BET_UNKNOWN',
  'RECONCILIATION_REQUIRED',
  'EMERGENCY_STOP',
  'CONFIG_UPDATED',
];

export function useAblyWorkerFleet(enabled: boolean) {
  const queryClient = useQueryClient();
  const [relayMode, setRelayMode] = useState<'connected' | 'standby' | 'connecting' | 'offline'>(
    'offline'
  );
  const [presentWorkers, setPresentWorkers] = useState<string[]>([]);
  const [liveTicks, setLiveTicks] = useState<Record<string, LiveTabTick>>({});
  const [lastAck, setLastAck] = useState<CommandAckToast | null>(null);

  useEffect(() => {
    if (!enabled) {
      setRelayMode('offline');
      return;
    }

    let cancelled = false;
    let client: PubSubClient | null = null;
    setRelayMode('connecting');

    const realtime = createClient({
      autoConnect: true,
      authCallback: async (_params, callback) => {
        try {
          const payload = await fetchWorkerRealtimeToken();
          if (payload && (payload as { mock?: boolean }).mock) {
            if (!cancelled) setRelayMode('standby');
            callback('Ably standby polling mode', null);
            return;
          }
          callback(null, payload as unknown as TokenDetails);
        } catch (err) {
          const msg = err instanceof Error ? err.message : 'Unable to get worker Ably token';
          if (!cancelled) setRelayMode('standby');
          callback(msg, null);
        }
      },
    });
    client = realtime;

    realtime.connection.on('connected', () => {
      if (!cancelled) setRelayMode('connected');
    });
    realtime.connection.on(['disconnected', 'failed', 'suspended', 'closed'], () => {
      if (!cancelled) {
        setRelayMode((prev) => (prev === 'standby' ? 'standby' : 'offline'));
      }
    });

    const channel = realtime.channels.get(WORKER_FLEET_CHANNEL);

    const refreshPresence = async () => {
      try {
        const members = await channel.presence.get();
        if (!cancelled) {
          const ids = members
            .map((m) => (m.clientId || '').trim())
            .filter((id) => Boolean(id) && !id.startsWith('admin-vps:'));
          setPresentWorkers(Array.from(new Set(ids)));
        }
      } catch {
        // Ignore transient presence errors during polling standby
      }
    };

    channel.presence.subscribe(() => {
      void refreshPresence();
    });
    void refreshPresence();

    channel.subscribe('MULTIPLIER_TICK', (msg) => {
      if (!msg.data || typeof msg.data !== 'object' || cancelled) return;
      const d = msg.data as Partial<LiveTabTick>;
      if (!d.provider || !d.game) return;
      const key = `${d.provider}:${d.game}`;
      setLiveTicks((prev) => ({
        ...prev,
        [key]: {
          provider: d.provider!,
          game: d.game!,
          round_id: String(d.round_id || ''),
          crash_multiplier: String(d.crash_multiplier || '—'),
          state: String(d.state || 'OBSERVING'),
          ws_age_sec: String(d.ws_age_sec || '0.00'),
          timestamp: String(d.timestamp || new Date().toISOString()),
        },
      }));
    });

    channel.subscribe('COMMAND_ACK', (msg) => {
      if (!msg.data || typeof msg.data !== 'object' || cancelled) return;
      const d = msg.data as {
        command_id?: string;
        command_type?: string;
        status?: string;
        round_trip_ms?: number | null;
        ack_payload?: { reason?: string };
      };
      setLastAck({
        command_id: String(d.command_id || ''),
        command_type: String(d.command_type || ''),
        status: String(d.status || 'ACKED'),
        round_trip_ms: typeof d.round_trip_ms === 'number' ? d.round_trip_ms : null,
        reason: d.ack_payload?.reason,
      });
      void queryClient.invalidateQueries({ queryKey: ['worker-dashboard-overview'] });
    });

    for (const evName of INVALIDATING_EVENTS) {
      channel.subscribe(evName, () => {
        if (!cancelled) {
          void queryClient.invalidateQueries({ queryKey: ['worker-dashboard-overview'] });
        }
      });
    }

    return () => {
      cancelled = true;
      channel.unsubscribe();
      channel.presence.unsubscribe();
      client?.close();
    };
  }, [enabled, queryClient]);

  return { relayMode, presentWorkers, liveTicks, lastAck, clearLastAck: () => setLastAck(null) };
}
