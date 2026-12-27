import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Bike,
  Check,
  Navigation,
  Package,
  Radio,
  RefreshCw,
  X,
} from 'lucide-react';
import { Alert } from '../components/Alert';
import { Badge, StatusBadge } from '../components/Badge';
import { Button } from '../components/Button';
import { Card, CardBody, CardHeader } from '../components/Card';
import { LiveDeliveryMap, type MapMarker } from '../components/LiveDeliveryMap';
import { OrderTimeline } from '../components/OrderTimeline';
import { EmptyState, LoadingState, StatCard } from '../components/StateViews';
import { TrackedOrderLookup } from '../components/TrackedOrderLookup';
import { useAuth } from '../context/AuthContext';
import { useToast } from '../context/ToastContext';
import { useTrackedOrders } from '../hooks/useTrackedOrders';
import { DashboardLayout, type NavItem } from '../layouts/DashboardLayout';
import { DEMO_USERS, demoStore, subscribeDemo } from '../services/demoStore';
import { orderService } from '../services/orderService';
import { riderService } from '../services/riderService';
import type { OrderResponse, OrderStatus, PendingRiderOfferDto, RiderProfileResponse } from '../types/api';
import { formatCurrency, formatRelative, shortId } from '../utils/format';

const NAV_ITEMS: NavItem[] = [
  { id: 'dispatch', label: 'Offers & Delivery', icon: <Bike className="h-4 w-4" /> },
  { id: 'gps', label: 'GPS Telemetry', icon: <Navigation className="h-4 w-4" /> },
];

export function RiderDashboard() {
  const { user, isDemo } = useAuth();
  const { showToast } = useToast();
  const { orderIds, addOrderId } = useTrackedOrders(`rider_${user?.userId ?? 'anon'}`);

  const [section, setSection] = useState('dispatch');
  const [profile, setProfile] = useState<RiderProfileResponse | null>(null);
  const [offers, setOffers] = useState<PendingRiderOfferDto[]>([]);
  const [assignedOrders, setAssignedOrders] = useState<OrderResponse[]>([]);
  const [loading, setLoading] = useState(false);
  const [actionLoading, setActionLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // GPS simulation state (pings every 5s)
  const [simulatingGps, setSimulatingGps] = useState(false);
  const [coords, setCoords] = useState<{ lat: number; lng: number }>({ lat: 19.878, lng: 75.344 });
  const [lastPingAt, setLastPingAt] = useState<string | null>(null);
  const [pingCount, setPingCount] = useState(0);
  const [tick, setTick] = useState(0);
  const coordsRef = useRef(coords);
  coordsRef.current = coords;
  const primaryOrderRef = useRef<OrderResponse | null>(null);
  const sendPingRef = useRef<(lat: number, lng: number) => Promise<void>>(async () => {});

  const riderId = profile?.riderId ?? user?.profileId ?? (isDemo ? DEMO_USERS.RIDER.profileId! : null);
  const primaryOrder = assignedOrders[0] ?? null;
  primaryOrderRef.current = primaryOrder;

  const loadData = useCallback(async () => {
    setError(null);
    if (isDemo) {
      const rId = user?.profileId ?? DEMO_USERS.RIDER.profileId!;
      const r = demoStore.getRider(rId) ?? demoStore.getRiders()[0];
      setProfile(r);
      setCoords({ lat: r.lat, lng: r.lng });
      setOffers(demoStore.getOffersForRider(r.riderId));
      const actives = demoStore
        .getOrders()
        .filter((o) => o.assigned_rider_id === r.riderId && !['DELIVERED', 'CANCELLED'].includes(o.status));
      setAssignedOrders(actives);
      return;
    }

    setLoading(true);
    try {
      const prof = await riderService.getMyProfile();
      setProfile(prof);
      const offerRes = await riderService.getOffers(prof.riderId);
      setOffers(offerRes.offers ?? []);

      if (orderIds.length > 0) {
        const res = await Promise.allSettled(orderIds.map((id) => orderService.getOrder(id)));
        const actives = res
          .filter((x): x is PromiseFulfilledResult<OrderResponse> => x.status === 'fulfilled')
          .map((x) => x.value)
          .filter((o) => o.assigned_rider_id === prof.riderId && !['DELIVERED', 'CANCELLED'].includes(o.status));
        setAssignedOrders(actives);
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Unable to load rider workspace');
    } finally {
      setLoading(false);
    }
  }, [isDemo, user?.profileId, orderIds]);

  useEffect(() => {
    void loadData();
    if (isDemo) return subscribeDemo(() => void loadData());
  }, [loadData, isDemo]);

  // Countdown tick for offer expiry
  useEffect(() => {
    const id = window.setInterval(() => setTick((t) => t + 1), 1000);
    return () => window.clearInterval(id);
  }, []);

  // Poll live offers every 5s when online in Live Mode
  useEffect(() => {
    if (isDemo || !riderId) return;
    const id = window.setInterval(async () => {
      try {
        const res = await riderService.getOffers(riderId);
        setOffers(res.offers ?? []);
      } catch {
        // silent background poll
      }
    }, 5000);
    return () => window.clearInterval(id);
  }, [isDemo, riderId]);

  const sendLocationPing = useCallback(
    async (nextLat: number, nextLng: number) => {
      if (!riderId) return;
      try {
        const res = isDemo
          ? demoStore.updateRiderLocation(riderId, nextLat, nextLng)
          : await riderService.updateLocation(riderId, {
              lat: Number(nextLat.toFixed(6)),
              lng: Number(nextLng.toFixed(6)),
              accuracy: 6.5,
            });
        setCoords({ lat: nextLat, lng: nextLng });
        setLastPingAt(res.last_seen);
        setPingCount((c) => c + 1);
        setProfile((prev) =>
          prev
            ? {
                ...prev,
                availabilityStatus: res.status,
                lastSeenAt: res.last_seen,
              }
            : prev
        );
      } catch (err) {
        setSimulatingGps(false);
        showToast(err instanceof Error ? err.message : 'GPS ping failed', 'error');
      }
    },
    [isDemo, riderId, showToast]
  );

  sendPingRef.current = sendLocationPing;

  // 5-second GPS simulation loop using refs so state updates never re-trigger the effect.
  useEffect(() => {
    if (!simulatingGps || !riderId) return;

    const stepAndSend = () => {
      const curr = coordsRef.current;
      const targetOrder = primaryOrderRef.current;
      let nextLat = curr.lat + (Math.random() - 0.45) * 0.0012;
      let nextLng = curr.lng + (Math.random() - 0.45) * 0.0012;

      if (targetOrder) {
        const dLat = targetOrder.delivery_latitude - curr.lat;
        const dLng = targetOrder.delivery_longitude - curr.lng;
        if (Math.hypot(dLat, dLng) > 0.0008) {
          nextLat = curr.lat + dLat * 0.22;
          nextLng = curr.lng + dLng * 0.22;
        }
      }
      void sendPingRef.current(nextLat, nextLng);
    };

    stepAndSend();
    const timer = window.setInterval(stepAndSend, 5000);
    return () => window.clearInterval(timer);
  }, [simulatingGps, riderId]);

  const handleToggleAvailability = async () => {
    if (!profile) return;
    const nextStatus = profile.operationallyAvailable ? 'OFFLINE' : 'AVAILABLE';
    setActionLoading(true);
    try {
      const updated = isDemo
        ? demoStore.updateRiderAvailability(profile.riderId, nextStatus)
        : await riderService.updateAvailability(nextStatus);
      setProfile(updated);
      showToast(
        nextStatus === 'AVAILABLE'
          ? 'Marked AVAILABLE. Start GPS ping so Redis marks you online.'
          : 'Marked OFFLINE for dispatch.',
        'info'
      );
      if (nextStatus === 'OFFLINE') setSimulatingGps(false);
    } catch (err) {
      showToast(err instanceof Error ? err.message : 'Unable to update availability', 'error');
    } finally {
      setActionLoading(false);
    }
  };

  const handleAcceptOffer = async (offer: PendingRiderOfferDto) => {
    if (!riderId) return;
    setActionLoading(true);
    try {
      if (isDemo) {
        demoStore.acceptOffer(riderId, offer.offer_id);
        const ord = demoStore.getOrder(offer.order_id);
        if (ord) setAssignedOrders((prev) => [ord, ...prev.filter((x) => x.id !== ord.id)]);
      } else {
        await riderService.acceptOffer(riderId, offer.offer_id);
        addOrderId(offer.order_id);
        const ord = await orderService.getOrder(offer.order_id);
        setAssignedOrders((prev) => [ord, ...prev.filter((x) => x.id !== ord.id)]);
      }
      setOffers((prev) => prev.filter((o) => o.offer_id !== offer.offer_id));
      showToast(`Accepted order #${shortId(offer.order_id)}.`, 'success');
    } catch (err) {
      showToast(err instanceof Error ? err.message : 'Offer could not be accepted', 'error');
    } finally {
      setActionLoading(false);
    }
  };

  const handleRejectOffer = async (offer: PendingRiderOfferDto) => {
    if (!riderId) return;
    setActionLoading(true);
    try {
      if (isDemo) demoStore.rejectOffer(riderId, offer.offer_id);
      else await riderService.rejectOffer(riderId, offer.offer_id);
      setOffers((prev) => prev.filter((o) => o.offer_id !== offer.offer_id));
      showToast('Offer declined — dispatch will try the next nearest rider.', 'info');
    } catch (err) {
      showToast(err instanceof Error ? err.message : 'Unable to reject offer', 'error');
    } finally {
      setActionLoading(false);
    }
  };

  const handleDeliveryProgress = async (order: OrderResponse, nextStatus: OrderStatus) => {
    setActionLoading(true);
    try {
      const updated = isDemo
        ? demoStore.transitionOrder(order.id, nextStatus, user!.userId, `Rider marked ${nextStatus}`)
        : await orderService.updateStatus(order.id, {
            status: nextStatus,
            reason: `Rider updated status to ${nextStatus}`,
          });
      setAssignedOrders((prev) =>
        nextStatus === 'DELIVERED'
          ? prev.filter((o) => o.id !== order.id)
          : prev.map((o) => (o.id === order.id ? updated : o))
      );
      showToast(
        nextStatus === 'DELIVERED'
          ? `Order #${shortId(order.id)} delivered!`
          : `Order #${shortId(order.id)} picked up.`,
        'success'
      );
      void loadData();
    } catch (err) {
      showToast(err instanceof Error ? err.message : 'Status update failed', 'error');
    } finally {
      setActionLoading(false);
    }
  };

  const mapMarkers: MapMarker[] = useMemo(() => {
    const list: MapMarker[] = [
      {
        id: `rider-${riderId ?? 'me'}`,
        lat: coords.lat,
        lng: coords.lng,
        kind: 'rider',
        label: profile?.user.name ?? 'Your Location',
      },
    ];
    for (const ord of assignedOrders) {
      list.push({
        id: `dest-${ord.id}`,
        lat: ord.delivery_latitude,
        lng: ord.delivery_longitude,
        kind: 'delivery',
        label: `Drop-off #${shortId(ord.id)}`,
      });
    }
    return list;
  }, [riderId, coords, assignedOrders, profile?.user.name]);

  // Keep countdown recalculating on tick
  void tick;

  return (
    <DashboardLayout
      title="Rider Dashboard"
      subtitle={profile ? `${profile.user.name} · Capacity ${profile.assignedOrderCount}/${profile.capacity}` : 'Manage availability, offers & GPS updates'}
      navItems={NAV_ITEMS}
      activeSection={section}
      onSelectSection={setSection}
      headerAction={
        <div className="flex items-center gap-2">
          <Button
            variant={profile?.operationallyAvailable ? 'outline' : 'primary'}
            size="sm"
            loading={actionLoading}
            onClick={() => void handleToggleAvailability()}
          >
            {profile?.operationallyAvailable ? 'Go Offline' : 'Go Online'}
          </Button>
          <Button variant="outline" size="sm" onClick={() => void loadData()} icon={<RefreshCw className="h-3.5 w-3.5" />}>
            Refresh
          </Button>
        </div>
      }
    >
      <div className="mb-6 grid grid-cols-1 gap-4 sm:grid-cols-3">
        <StatCard
          label="Availability"
          value={profile?.availabilityStatus ?? '—'}
          hint={
            profile?.operationallyAvailable
              ? profile.availabilityStatus === 'OFFLINE'
                ? 'Op. available — send GPS ping to go live'
                : 'Live & eligible for dispatch'
              : 'Not receiving offers'
          }
          icon={<Radio className="h-4.5 w-4.5" />}
          accent={profile?.availabilityStatus === 'AVAILABLE'}
        />
        <StatCard
          label="Actionable Offers"
          value={offers.length}
          hint="Pending 30s dispatch offers"
          icon={<Package className="h-4.5 w-4.5" />}
        />
        <StatCard
          label="GPS Heartbeats Sent"
          value={pingCount}
          hint={lastPingAt ? `Last ping ${formatRelative(lastPingAt)}` : '5s simulator ready'}
          icon={<Navigation className="h-4.5 w-4.5" />}
        />
      </div>

      {error && (
        <Alert tone="error" className="mb-4">
          {error}
        </Alert>
      )}

      {loading && !profile ? (
        <LoadingState label="Loading rider profile…" />
      ) : (
        <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
          {/* Offers & Assigned Delivery */}
          <div className="space-y-4 lg:col-span-6">
            <Card>
              <CardHeader
                title="Pending Delivery Offers"
                subtitle="GET /api/riders/:id/offers — polled every 5s in Live Mode"
              />
              <CardBody className="space-y-3">
                {offers.length === 0 ? (
                  <EmptyState
                    icon={<Bike className="h-5 w-5" />}
                    title="No pending offers"
                    description={
                      profile?.operationallyAvailable
                        ? 'Send a GPS ping (or start the 5s simulator) so Redis GEO marks you online for dispatch.'
                        : 'Toggle Go Online above to become eligible for incoming offers.'
                    }
                  />
                ) : (
                  offers.map((offer) => {
                    const secsLeft = Math.max(
                      0,
                      Math.round((new Date(offer.expires_at).getTime() - Date.now()) / 1000)
                    );
                    return (
                      <div key={offer.offer_id} className="rounded-lg border border-slate-200 bg-slate-50/70 p-4">
                        <div className="flex items-start justify-between gap-2">
                          <div>
                            <p className="text-sm font-semibold text-slate-900">{offer.restaurant_name}</p>
                            <p className="font-mono text-[11px] text-slate-500">
                              Order #{shortId(offer.order_id)} · Attempt #{offer.attempt_number}
                            </p>
                          </div>
                          <Badge tone={secsLeft <= 10 ? 'red' : 'amber'}>{`${secsLeft}s left`}</Badge>
                        </div>
                        <div className="mt-3 flex flex-wrap items-center gap-2">
                          <Button
                            size="sm"
                            loading={actionLoading}
                            disabled={secsLeft === 0}
                            icon={<Check className="h-3.5 w-3.5" />}
                            onClick={() => void handleAcceptOffer(offer)}
                          >
                            {secsLeft === 0 ? 'Expired' : 'Accept Offer'}
                          </Button>
                          <Button
                            size="sm"
                            variant="outline"
                            loading={actionLoading}
                            disabled={secsLeft === 0}
                            icon={<X className="h-3.5 w-3.5" />}
                            onClick={() => void handleRejectOffer(offer)}
                          >
                            Reject
                          </Button>
                        </div>
                      </div>
                    );
                  })
                )}
              </CardBody>
            </Card>

            <Card>
              <CardHeader
                title={`Assigned Deliveries (${assignedOrders.length})`}
                subtitle="Progress accepted orders through PICKED_UP → DELIVERED"
              />
              <CardBody className="space-y-4">
                {!isDemo && (
                  <TrackedOrderLookup
                    onLookup={async (id) => {
                      try {
                        const ord = await orderService.getOrder(id);
                        addOrderId(ord.id);
                        setAssignedOrders((prev) => [ord, ...prev.filter((x) => x.id !== ord.id)]);
                      } catch (err) {
                        showToast(err instanceof Error ? err.message : 'Unable to load order', 'error');
                      }
                    }}
                    placeholder="Load assigned order UUID"
                  />
                )}
                {assignedOrders.length === 0 ? (
                  <EmptyState
                    icon={<Package className="h-5 w-5" />}
                    title="No active delivery"
                    description="Accept an incoming offer above to begin delivery."
                  />
                ) : (
                  <div className="space-y-4">
                    {assignedOrders.map((ord) => (
                      <div key={ord.id} className="space-y-3 rounded-lg border border-slate-200 p-4">
                        <div className="flex items-center justify-between gap-2">
                          <div className="min-w-0">
                            <p className="font-mono text-xs font-semibold text-slate-900">
                              Order #{shortId(ord.id)}
                            </p>
                            <p className="truncate text-xs text-slate-500">{ord.delivery_address}</p>
                          </div>
                          <StatusBadge status={ord.status} />
                        </div>
                        <OrderTimeline status={ord.status} />
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <p className="text-xs text-slate-600">
                            Total:{' '}
                            <strong className="text-slate-900 tabular-nums">
                              {formatCurrency(ord.total, ord.currency)}
                            </strong>
                          </p>
                          <div className="flex flex-wrap gap-2">
                            {ord.status === 'READY' && (
                              <Button
                                size="sm"
                                loading={actionLoading}
                                onClick={() => void handleDeliveryProgress(ord, 'PICKED_UP')}
                              >
                                Confirm Pickup
                              </Button>
                            )}
                            {ord.status === 'PICKED_UP' && (
                              <Button
                                size="sm"
                                loading={actionLoading}
                                onClick={() => void handleDeliveryProgress(ord, 'DELIVERED')}
                              >
                                Mark Delivered
                              </Button>
                            )}
                          </div>
                        </div>
                      </div>
                    ))}
                  </div>
                )}
              </CardBody>
            </Card>
          </div>

          {/* GPS Map & 5s Simulator */}
          <div className="lg:col-span-6">
            <Card>
              <CardHeader
                title={isDemo ? 'GPS Location Telemetry (5s Demo Simulator)' : 'GPS Location Telemetry'}
                subtitle="POST /api/riders/:id/location — updates Redis GEO & triggers live customer SSE"
                action={
                  <Badge tone={simulatingGps ? 'emerald' : 'neutral'}>
                    {simulatingGps ? 'Pinging every 5s' : 'Paused'}
                  </Badge>
                }
              />
              <CardBody className="space-y-4">
                <LiveDeliveryMap
                  markers={mapMarkers}
                  routePoints={
                    primaryOrder
                      ? [
                          [coords.lat, coords.lng],
                          [primaryOrder.delivery_latitude, primaryOrder.delivery_longitude],
                        ]
                      : undefined
                  }
                  heightClass="h-80"
                />
                <div className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-slate-200 bg-slate-50 p-3">
                  <div className="text-xs">
                    <p className="font-semibold text-slate-800">Current Coordinates</p>
                    <p className="font-mono text-[11px] text-slate-600">
                      {coords.lat.toFixed(5)}, {coords.lng.toFixed(5)}
                    </p>
                  </div>
                  <div className="flex items-center gap-2">
                    <Button
                      variant="outline"
                      size="sm"
                      onClick={() => void sendLocationPing(coords.lat, coords.lng)}
                    >
                      Send Single Ping
                    </Button>
                    <Button
                      variant={simulatingGps ? 'danger' : 'primary'}
                      size="sm"
                      onClick={() => setSimulatingGps((v) => !v)}
                    >
                      {simulatingGps ? 'Stop 5s Simulator' : 'Start 5s GPS Sim'}
                    </Button>
                  </div>
                </div>
                {lastPingAt && (
                  <p className="text-[11px] text-slate-500">
                    Last server-accepted heartbeat: <strong>{formatRelative(lastPingAt)}</strong> (total {pingCount} sent).
                  </p>
                )}
              </CardBody>
            </Card>
          </div>
        </div>
      )}
    </DashboardLayout>
  );
}
