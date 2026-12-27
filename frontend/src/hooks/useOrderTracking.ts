import { useEffect, useRef, useState } from 'react';
import { ApiRequestError } from '../services/apiClient';
import { demoStore, subscribeDemo } from '../services/demoStore';
import { connectOrderTrackingStream } from '../services/trackingService';
import type {
  EtaUpdateTrackingPayload,
  OrderStatus,
  OrderStatusTrackingPayload,
  RiderAssignedTrackingPayload,
  RiderLocationTrackingPayload,
  TrackedRiderDto,
  TrackingEtaDto,
  TrackingEventEntry,
  TrackingSnapshotResponse,
} from '../types/api';
import { haversineKm } from '../utils/format';

export type StreamConnectionState = 'idle' | 'connecting' | 'live' | 'reconnecting' | 'error';

export interface TrackingState {
  connectionState: StreamConnectionState;
  orderStatus: OrderStatus | null;
  rider: TrackedRiderDto | null;
  eta: TrackingEtaDto | null;
  events: TrackingEventEntry[];
  error: string | null;
  lastHeartbeatAt: string | null;
}

const INITIAL: TrackingState = {
  connectionState: 'idle',
  orderStatus: null,
  rider: null,
  eta: null,
  events: [],
  error: null,
  lastHeartbeatAt: null,
};

function appendEvent(prev: TrackingEventEntry[], event: string, summary: string, id?: string): TrackingEventEntry[] {
  const entry: TrackingEventEntry = {
    id: id ?? `${event}-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
    event,
    timestamp: new Date().toISOString(),
    summary,
  };
  return [entry, ...prev].slice(0, 25);
}

export function useOrderTracking(orderId: string | null, isDemo: boolean): TrackingState {
  const [state, setState] = useState<TrackingState>(INITIAL);
  const lastEventIdRef = useRef<string | null>(null);

  useEffect(() => {
    if (!orderId) {
      setState(INITIAL);
      return;
    }

    if (isDemo) {
      const syncDemo = () => {
        const ord = demoStore.getOrder(orderId);
        if (!ord) {
          setState({ ...INITIAL, connectionState: 'error', error: 'Demo order not found' });
          return;
        }
        const riderRecord = ord.assigned_rider_id ? demoStore.getRider(ord.assigned_rider_id) : undefined;
        const dist = riderRecord
          ? haversineKm(riderRecord.lat, riderRecord.lng, ord.delivery_latitude, ord.delivery_longitude)
          : null;
        const etaAvailable = Boolean(riderRecord && (ord.status === 'PICKED_UP' || ord.status === 'READY'));
        setState((prev) => ({
          connectionState: 'live',
          orderStatus: ord.status,
          rider: riderRecord
            ? {
                id: riderRecord.riderId,
                lat: riderRecord.lat,
                lng: riderRecord.lng,
                location_available: riderRecord.availabilityStatus !== 'OFFLINE',
                location_updated_at: riderRecord.lastSeenAt,
              }
            : null,
          eta: etaAvailable && dist !== null
            ? {
                available: true,
                minutes: Math.max(2, Math.round((dist / 25) * 60 + (ord.status === 'READY' ? 3 : 0))),
                distance_km: Number(dist.toFixed(2)),
                is_estimate: true,
                calculated_at: new Date().toISOString(),
                reason: null,
              }
            : {
                available: false,
                minutes: null,
                distance_km: null,
                is_estimate: true,
                calculated_at: new Date().toISOString(),
                reason: ord.assigned_rider_id ? 'No live ETA for current order stage' : 'Waiting for rider assignment',
              },
          events: appendEvent(
            prev.events,
            riderRecord ? 'rider_location' : 'snapshot',
            riderRecord
              ? `Order ${ord.status} · rider at ${riderRecord.lat.toFixed(4)}, ${riderRecord.lng.toFixed(4)}`
              : `Order snapshot: ${ord.status}`
          ),
          error: null,
          lastHeartbeatAt: new Date().toISOString(),
        }));
      };
      syncDemo();
      return subscribeDemo(syncDemo);
    }

    let cancelled = false;
    let retryTimer: number | null = null;
    let controller = new AbortController();
    let attempt = 0;
    lastEventIdRef.current = null;

    const connect = () => {
      if (cancelled) return;
      controller = new AbortController();
      setState((prev) => ({
        ...prev,
        connectionState: attempt === 0 ? 'connecting' : 'reconnecting',
        error: null,
      }));

      void connectOrderTrackingStream(orderId, lastEventIdRef.current, controller.signal, {
        onOpen: () => {
          attempt = 0;
          setState((prev) => ({ ...prev, connectionState: 'live', error: null }));
        },
        onEvent: (msg) => {
          if (cancelled) return;
          if (msg.id) lastEventIdRef.current = msg.id;
          let parsed: unknown;
          try {
            parsed = JSON.parse(msg.data);
          } catch {
            return;
          }

          setState((prev) => {
            if (msg.event === 'snapshot') {
              const s = parsed as TrackingSnapshotResponse;
              return {
                ...prev,
                connectionState: 'live',
                orderStatus: s.order_status,
                rider: s.rider ?? prev.rider,
                eta: s.eta ?? prev.eta,
                lastHeartbeatAt: s.timestamp,
                events: appendEvent(prev.events, 'snapshot', `Status: ${s.order_status}`, msg.id),
              };
            }
            if (msg.event === 'order_status' || msg.event === 'order_delivered' || msg.event === 'order_cancelled') {
              const s = parsed as OrderStatusTrackingPayload;
              const nextStatus =
                msg.event === 'order_delivered'
                  ? 'DELIVERED'
                  : msg.event === 'order_cancelled'
                  ? 'CANCELLED'
                  : s.status;
              return {
                ...prev,
                orderStatus: nextStatus,
                events: appendEvent(prev.events, msg.event, `Status changed to ${nextStatus}`, msg.id),
              };
            }
            if (msg.event === 'rider_assigned') {
              const s = parsed as RiderAssignedTrackingPayload;
              return {
                ...prev,
                rider: {
                  id: s.rider_id,
                  lat: prev.rider?.lat ?? null,
                  lng: prev.rider?.lng ?? null,
                  location_available: prev.rider?.location_available ?? false,
                  location_updated_at: prev.rider?.location_updated_at ?? null,
                },
                eta: s.eta ?? prev.eta,
                events: appendEvent(prev.events, 'rider_assigned', `Rider ${s.rider_id.slice(0, 8)} assigned`, msg.id),
              };
            }
            if (msg.event === 'rider_location') {
              const s = parsed as RiderLocationTrackingPayload;
              return {
                ...prev,
                rider: {
                  id: s.rider_id,
                  lat: s.lat,
                  lng: s.lng,
                  location_available: true,
                  location_updated_at: s.location_updated_at,
                },
                events: appendEvent(
                  prev.events,
                  'rider_location',
                  `Rider at ${s.lat.toFixed(4)}, ${s.lng.toFixed(4)}`,
                  msg.id
                ),
              };
            }
            if (msg.event === 'eta_update') {
              const s = parsed as EtaUpdateTrackingPayload;
              return {
                ...prev,
                eta: {
                  available: s.available,
                  minutes: s.eta_minutes,
                  distance_km: s.distance_km,
                  is_estimate: s.is_estimate,
                  calculated_at: s.calculated_at,
                  reason: s.reason,
                },
                events: appendEvent(
                  prev.events,
                  'eta_update',
                  s.available && s.eta_minutes !== null
                    ? `ETA updated: ${s.eta_minutes} min (${s.distance_km?.toFixed(2) ?? '—'} km)`
                    : `ETA unavailable${s.reason ? `: ${s.reason}` : ''}`,
                  msg.id
                ),
              };
            }
            if (msg.event === 'heartbeat') {
              return { ...prev, lastHeartbeatAt: new Date().toISOString() };
            }
            return prev;
          });
        },
        onError: (err) => {
          if (cancelled) return;
          setState((prev) => ({
            ...prev,
            connectionState: 'error',
            error: err.message,
          }));
          // Do not retry permanent client/auth rejections.
          if (err instanceof ApiRequestError && [401, 403, 404].includes(err.status)) {
            return;
          }
          if (attempt < 3) {
            if (retryTimer) window.clearTimeout(retryTimer);
            attempt += 1;
            retryTimer = window.setTimeout(connect, 2500 * attempt);
          }
        },
        onClose: () => {
          if (!cancelled && attempt < 3) {
            if (retryTimer) window.clearTimeout(retryTimer);
            attempt += 1;
            retryTimer = window.setTimeout(connect, 2000 * attempt);
          }
        },
      });
    };

    connect();

    return () => {
      cancelled = true;
      if (retryTimer) window.clearTimeout(retryTimer);
      controller.abort();
    };
  }, [orderId, isDemo]);

  return state;
}
