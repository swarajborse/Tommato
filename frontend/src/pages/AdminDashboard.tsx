import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Activity,
  AlertTriangle,
  Bike,
  CheckCircle2,
  Clock,
  RefreshCw,
  ShieldCheck,
  ShoppingBag,
  Users,
} from 'lucide-react';
import { Alert } from '../components/Alert';
import { Badge, StatusBadge } from '../components/Badge';
import { Button } from '../components/Button';
import { Card, CardBody, CardHeader } from '../components/Card';
import { Field, Input } from '../components/Input';
import { LiveDeliveryMap, type MapMarker } from '../components/LiveDeliveryMap';
import { EmptyState, LoadingState, StatCard } from '../components/StateViews';
import { TrackedOrderLookup } from '../components/TrackedOrderLookup';
import { useAuth } from '../context/AuthContext';
import { useToast } from '../context/ToastContext';
import { useTrackedOrders } from '../hooks/useTrackedOrders';
import { DashboardLayout, type NavItem } from '../layouts/DashboardLayout';
import { adminService } from '../services/adminService';
import { demoStore, subscribeDemo } from '../services/demoStore';
import { orderService } from '../services/orderService';
import type {
  AdminDispatchOrderResponse,
  DelayAnalysisResponse,
  NearbyRiderCandidate,
  OrderResponse,
  UserResponse,
} from '../types/api';
import { formatCurrency, formatDateTime, formatRelative, shortId } from '../utils/format';

const NAV_ITEMS: NavItem[] = [
  { id: 'overview', label: 'Overview & Orders', icon: <ShoppingBag className="h-4 w-4" /> },
  { id: 'riders', label: 'Riders & GEO Map', icon: <Bike className="h-4 w-4" /> },
  { id: 'dispatch', label: 'Dispatch Monitor', icon: <Activity className="h-4 w-4" /> },
  { id: 'users', label: 'User Governance', icon: <Users className="h-4 w-4" /> },
];

export function AdminDashboard() {
  const { user, isDemo } = useAuth();
  const { showToast } = useToast();
  const { orderIds, addOrderId } = useTrackedOrders(`admin_${user?.userId ?? 'anon'}`);

  const [section, setSection] = useState('overview');
  const [users, setUsers] = useState<UserResponse[]>([]);
  const [riders, setRiders] = useState<NearbyRiderCandidate[]>([]);
  const [orders, setOrders] = useState<OrderResponse[]>([]);
  const [selectedOrderId, setSelectedOrderId] = useState<string | null>(null);
  const [dispatchInfo, setDispatchInfo] = useState<AdminDispatchOrderResponse | null>(null);
  const [delayInfo, setDelayInfo] = useState<DelayAnalysisResponse | null>(null);

  const [searchLat, setSearchLat] = useState('19.8762');
  const [searchLng, setSearchLng] = useState('75.3433');
  const [radiusKm, setRadiusKm] = useState('10');

  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const loadAll = useCallback(async () => {
    setError(null);
    if (isDemo) {
      const demoOrders = demoStore.getOrders();
      setOrders(demoOrders);
      setUsers(demoStore.getUsers());
      setRiders(demoStore.getNearbyRiders(Number(searchLat), Number(searchLng), Number(radiusKm)));
      setSelectedOrderId((prev) => (prev && demoOrders.some((o) => o.id === prev) ? prev : demoOrders[1]?.id ?? demoOrders[0]?.id ?? null));
      return;
    }

    setLoading(true);
    try {
      const [usersRes, ridersRes] = await Promise.allSettled([
        adminService.listUsers(),
        adminService.findNearbyRiders({
          lat: Number(searchLat),
          lng: Number(searchLng),
          radiusKm: Number(radiusKm),
          limit: 50,
        }),
      ]);
      if (usersRes.status === 'fulfilled') setUsers(usersRes.value);
      if (ridersRes.status === 'fulfilled') setRiders(ridersRes.value);
      if (usersRes.status === 'rejected' && ridersRes.status === 'rejected') {
        setError('Unable to load admin endpoints. Verify ADMIN JWT and backend availability.');
      }

      if (orderIds.length > 0) {
        const ordRes = await Promise.allSettled(orderIds.map((id) => orderService.getOrder(id)));
        const loaded = ordRes
          .filter((x): x is PromiseFulfilledResult<OrderResponse> => x.status === 'fulfilled')
          .map((x) => x.value);
        setOrders(loaded);
        setSelectedOrderId((prev) => (prev && loaded.some((o) => o.id === prev) ? prev : loaded[0]?.id ?? null));
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to refresh admin data');
    } finally {
      setLoading(false);
    }
  }, [isDemo, searchLat, searchLng, radiusKm, orderIds]);

  useEffect(() => {
    void loadAll();
    if (isDemo) return subscribeDemo(() => void loadAll());
  }, [loadAll, isDemo]);

  useEffect(() => {
    if (!selectedOrderId) {
      setDispatchInfo(null);
      setDelayInfo(null);
      return;
    }
    if (isDemo) {
      setDispatchInfo(demoStore.getDispatch(selectedOrderId) ?? null);
      setDelayInfo(demoStore.getDelayAnalysis(selectedOrderId));
      return;
    }
    let active = true;
    (async () => {
      const [dRes, aRes] = await Promise.allSettled([
        adminService.getOrderDispatch(selectedOrderId),
        adminService.getDelayAnalysis(selectedOrderId),
      ]);
      if (!active) return;
      setDispatchInfo(dRes.status === 'fulfilled' ? dRes.value : null);
      setDelayInfo(aRes.status === 'fulfilled' ? aRes.value : null);
    })();
    return () => {
      active = false;
    };
  }, [selectedOrderId, isDemo]);

  const handleLookupOrder = async (orderId: string) => {
    if (isDemo) {
      const found = demoStore.getOrder(orderId);
      if (found) {
        setSelectedOrderId(found.id);
        setSection('dispatch');
      } else showToast('Order not found in demo dataset.', 'error');
      return;
    }
    try {
      const ord = await orderService.getOrder(orderId);
      addOrderId(ord.id);
      setOrders((prev) => [ord, ...prev.filter((o) => o.id !== ord.id)]);
      setSelectedOrderId(ord.id);
      showToast(`Loaded order #${shortId(ord.id)}.`, 'success');
    } catch (err) {
      showToast(err instanceof Error ? err.message : 'Order not found', 'error');
    }
  };

  const handleToggleUser = async (target: UserResponse) => {
    try {
      const updated = isDemo
        ? demoStore.toggleUserActive(target.id, !target.active)
        : await adminService.setUserActive(target.id, !target.active);
      setUsers((prev) => prev.map((u) => (u.id === updated.id ? updated : u)));
      showToast(`${updated.email} marked ${updated.active ? 'active' : 'inactive'}.`, 'success');
    } catch (err) {
      showToast(err instanceof Error ? err.message : 'Unable to update user status', 'error');
    }
  };

  const completedCount = orders.filter((o) => o.status === 'DELIVERED').length;
  const pendingCount = orders.filter((o) => ['PLACED', 'ACCEPTED', 'READY'].includes(o.status)).length;
  const delayedCount = orders.filter((o) => {
    if (['DELIVERED', 'CANCELLED'].includes(o.status)) return false;
    const ageMin = (Date.now() - new Date(o.created_at).getTime()) / 60_000;
    return o.status === 'READY' && !o.assigned_rider_id ? ageMin >= 5 : ageMin >= 35;
  }).length;

  const mapMarkers: MapMarker[] = useMemo(
    () =>
      riders.map((r) => ({
        id: r.rider_id,
        lat: r.latitude,
        lng: r.longitude,
        kind: 'rider',
        label: `${r.rider_name} (${r.distance_km.toFixed(2)} km)`,
      })),
    [riders]
  );

  return (
    <DashboardLayout
      title="Admin Operations"
      subtitle="Monitor orders, live Redis GEO riders, dispatch workflows, and account status"
      navItems={NAV_ITEMS}
      activeSection={section}
      onSelectSection={setSection}
      headerAction={
        <Button variant="outline" size="sm" onClick={() => void loadAll()} icon={<RefreshCw className="h-3.5 w-3.5" />}>
          Refresh
        </Button>
      }
    >
      {/* 5 Required KPI Cards */}
      <div className="mb-6 grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-5">
        <StatCard
          label={isDemo ? 'Total Orders (Mock)' : 'Tracked Orders'}
          value={orders.length}
          hint={isDemo ? 'Demo dataset' : 'Looked up via UUID'}
          icon={<ShoppingBag className="h-4.5 w-4.5" />}
        />
        <StatCard
          label="Active Riders"
          value={riders.length}
          hint={`Within ${radiusKm} km (Redis GEO)`}
          icon={<Bike className="h-4.5 w-4.5" />}
        />
        <StatCard
          label="Completed"
          value={completedCount}
          hint="DELIVERED"
          icon={<CheckCircle2 className="h-4.5 w-4.5" />}
        />
        <StatCard
          label="Pending Orders"
          value={pendingCount}
          hint="PLACED / ACCEPTED / READY"
          icon={<Clock className="h-4.5 w-4.5" />}
        />
        <StatCard
          label="Delayed Orders"
          value={orders.length === 0 ? '—' : delayedCount}
          hint={orders.length === 0 ? 'Load orders to inspect' : 'Client age threshold heuristic'}
          icon={<AlertTriangle className="h-4.5 w-4.5" />}
          accent={delayedCount > 0}
        />
      </div>

      {!isDemo && (
        <Alert tone="info" title="Live API coverage note" className="mb-4">
          Users (<code>GET /api/admin/users</code>) and live online riders (
          <code>GET /api/admin/riders/nearby</code>) load directly from the backend. Because the
          backend has no bulk <code>GET /api/orders</code> route, paste order UUIDs below to inspect
          orders, dispatch workflows, and delay analyses without inventing fake data.
        </Alert>
      )}

      {error && (
        <Alert tone="error" className="mb-4">
          {error}
        </Alert>
      )}

      {section === 'overview' && (
        <Card>
          <CardHeader
            title="Order Management"
            subtitle="Select an order to inspect its dispatch workflow and delay classification"
            action={
              !isDemo ? (
                <div className="w-full sm:w-80">
                  <TrackedOrderLookup onLookup={handleLookupOrder} buttonLabel="Inspect" />
                </div>
              ) : undefined
            }
          />
          <CardBody>
            {orders.length === 0 ? (
              <EmptyState
                icon={<ShoppingBag className="h-5 w-5" />}
                title="No orders loaded"
                description="Paste an order UUID in the field above to load live order, dispatch, and delay analysis details."
              />
            ) : (
              <div className="overflow-x-auto">
                <table className="w-full min-w-[680px] text-left text-xs">
                  <thead className="border-b border-slate-200 text-[11px] uppercase tracking-wider text-slate-500">
                    <tr>
                      <th className="py-2.5 pr-4 font-semibold">Order ID</th>
                      <th className="py-2.5 pr-4 font-semibold">Status</th>
                      <th className="py-2.5 pr-4 font-semibold">Total</th>
                      <th className="py-2.5 pr-4 font-semibold">Assigned Rider</th>
                      <th className="py-2.5 pr-4 font-semibold">Created</th>
                      <th className="py-2.5 text-right font-semibold">Action</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-100">
                    {orders.map((ord) => (
                      <tr key={ord.id} className="hover:bg-slate-50">
                        <td className="py-3 pr-4 font-mono font-medium text-slate-900">
                          #{shortId(ord.id)}
                        </td>
                        <td className="py-3 pr-4">
                          <StatusBadge status={ord.status} />
                        </td>
                        <td className="py-3 pr-4 font-medium tabular-nums">
                          {formatCurrency(ord.total, ord.currency)}
                        </td>
                        <td className="py-3 pr-4 font-mono text-slate-600">
                          {ord.assigned_rider_id ? shortId(ord.assigned_rider_id) : 'Unassigned'}
                        </td>
                        <td className="py-3 pr-4 text-slate-500">{formatDateTime(ord.created_at)}</td>
                        <td className="py-3 text-right">
                          <Button
                            variant="outline"
                            size="sm"
                            onClick={() => {
                              setSelectedOrderId(ord.id);
                              setSection('dispatch');
                            }}
                          >
                            Dispatch Panel
                          </Button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </CardBody>
        </Card>
      )}

      {section === 'riders' && (
        <div className="space-y-4">
          <Card>
            <CardHeader
              title="Nearby Active Riders (Redis GEO)"
              subtitle="GET /api/admin/riders/nearby — filters out offline and inactive riders"
            />
            <CardBody className="space-y-4">
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-4">
                <Field label="Latitude">
                  <Input value={searchLat} onChange={(e) => setSearchLat(e.target.value)} type="number" step="any" />
                </Field>
                <Field label="Longitude">
                  <Input value={searchLng} onChange={(e) => setSearchLng(e.target.value)} type="number" step="any" />
                </Field>
                <Field label="Radius (km)">
                  <Input value={radiusKm} onChange={(e) => setRadiusKm(e.target.value)} type="number" min={1} max={100} />
                </Field>
                <div className="flex items-end">
                  <Button className="w-full" onClick={() => void loadAll()} loading={loading}>
                    Query GEO Index
                  </Button>
                </div>
              </div>

              <LiveDeliveryMap markers={mapMarkers} heightClass="h-72" />

              {riders.length === 0 ? (
                <EmptyState
                  icon={<Bike className="h-5 w-5" />}
                  title="No online riders in radius"
                  description="Only riders with a fresh Redis heartbeat (<60s) and AVAILABLE status appear here."
                />
              ) : (
                <div className="overflow-x-auto">
                  <table className="w-full min-w-[640px] text-left text-xs">
                    <thead className="border-b border-slate-200 text-[11px] uppercase tracking-wider text-slate-500">
                      <tr>
                        <th className="py-2.5 pr-4 font-semibold">Rider</th>
                        <th className="py-2.5 pr-4 font-semibold">Status</th>
                        <th className="py-2.5 pr-4 font-semibold">Capacity</th>
                        <th className="py-2.5 pr-4 font-semibold">Distance</th>
                        <th className="py-2.5 font-semibold">Last Seen</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-slate-100">
                      {riders.map((r) => (
                        <tr key={r.rider_id} className="hover:bg-slate-50">
                          <td className="py-3 pr-4">
                            <p className="font-medium text-slate-900">{r.rider_name}</p>
                            <p className="font-mono text-[10px] text-slate-500">{shortId(r.rider_id)}</p>
                          </td>
                          <td className="py-3 pr-4">
                            <StatusBadge status={r.status} />
                          </td>
                          <td className="py-3 pr-4 tabular-nums">
                            {r.assigned_order_count} / {r.capacity} ({r.remaining_capacity} free)
                          </td>
                          <td className="py-3 pr-4 tabular-nums">{r.distance_km.toFixed(2)} km</td>
                          <td className="py-3 text-slate-500">{formatRelative(r.last_seen_at)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </CardBody>
          </Card>
        </div>
      )}

      {section === 'dispatch' && (
        <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
          <div className="space-y-4 lg:col-span-7">
            <Card>
              <CardHeader
                title="Dispatch Monitoring Panel"
                subtitle="GET /api/admin/dispatch/orders/:orderId — workflow, offers & audit history"
                action={
                  <div className="w-full sm:w-80">
                    <TrackedOrderLookup onLookup={handleLookupOrder} placeholder="Paste order UUID" buttonLabel="Inspect" />
                  </div>
                }
              />
              <CardBody>
                {!dispatchInfo ? (
                  <EmptyState
                    icon={<Activity className="h-5 w-5" />}
                    title="No dispatch workflow selected"
                    description="Pick an order from Overview or paste an order UUID to view offer attempts and transitions."
                  />
                ) : (
                  <div className="space-y-4">
                    <div className="flex flex-wrap items-center gap-2">
                      <Badge tone="neutral">{`Order #${shortId(dispatchInfo.order_id)}`}</Badge>
                      <StatusBadge status={dispatchInfo.order_status} />
                      <StatusBadge status={dispatchInfo.workflow_status} />
                      <Badge tone="sky">{`Attempt ${dispatchInfo.current_attempt}/${dispatchInfo.max_attempts}`}</Badge>
                    </div>
                    {dispatchInfo.last_failure_reason && (
                      <Alert tone="warning">{dispatchInfo.last_failure_reason}</Alert>
                    )}

                    <div>
                      <p className="mb-2 text-xs font-semibold text-slate-800">Offer Attempts</p>
                      <div className="overflow-x-auto rounded-lg border border-slate-200">
                        <table className="w-full text-left text-xs">
                          <thead className="bg-slate-50 text-[10px] uppercase tracking-wider text-slate-500">
                            <tr>
                              <th className="px-3 py-2">#</th>
                              <th className="px-3 py-2">Rider</th>
                              <th className="px-3 py-2">Status</th>
                              <th className="px-3 py-2">Expires</th>
                            </tr>
                          </thead>
                          <tbody className="divide-y divide-slate-100">
                            {dispatchInfo.offers.map((o) => (
                              <tr key={o.offer_id}>
                                <td className="px-3 py-2 tabular-nums">{o.attempt_number}</td>
                                <td className="px-3 py-2 font-mono">{shortId(o.rider_id)}</td>
                                <td className="px-3 py-2">
                                  <StatusBadge status={o.status} />
                                </td>
                                <td className="px-3 py-2 text-slate-500">{formatDateTime(o.expires_at)}</td>
                              </tr>
                            ))}
                          </tbody>
                        </table>
                      </div>
                    </div>

                    <div>
                      <p className="mb-2 text-xs font-semibold text-slate-800">Dispatch History</p>
                      <ul className="space-y-1.5 text-xs">
                        {dispatchInfo.history.map((h) => (
                          <li
                            key={h.id}
                            className="flex items-start justify-between gap-3 rounded-md border border-slate-100 bg-slate-50 px-3 py-2"
                          >
                            <div>
                              <span className="font-semibold text-slate-900">{h.event_type}</span>
                              {h.details && <span className="text-slate-600"> · {h.details}</span>}
                            </div>
                            <span className="shrink-0 text-[11px] text-slate-500">
                              {formatDateTime(h.created_at)}
                            </span>
                          </li>
                        ))}
                      </ul>
                    </div>
                  </div>
                )}
              </CardBody>
            </Card>
          </div>

          <div className="lg:col-span-5">
            <Card>
              <CardHeader
                title="Delay Classification"
                subtitle="GET /api/admin/orders/:id/delay-analysis"
              />
              <CardBody>
                {!delayInfo ? (
                  <EmptyState
                    icon={<AlertTriangle className="h-5 w-5" />}
                    title="Select an order"
                    description="Deterministic delay analysis over order timeline, dispatch history, and rider freshness."
                  />
                ) : (
                  <div className="space-y-3 text-xs">
                    <div className="flex flex-wrap items-center gap-2">
                      <StatusBadge status={delayInfo.classification} />
                      <Badge tone="neutral">{`Confidence: ${delayInfo.confidence}`}</Badge>
                    </div>
                    <div>
                      <p className="mb-1 font-semibold text-slate-800">Evidence</p>
                      <ul className="list-inside list-disc space-y-1 text-slate-600">
                        {delayInfo.evidence.map((e, i) => (
                          <li key={i}>{e}</li>
                        ))}
                      </ul>
                    </div>
                    {delayInfo.limitations.length > 0 && (
                      <Alert tone="info">
                        {delayInfo.limitations.join(' ')}
                      </Alert>
                    )}
                    <p className="text-[11px] text-slate-400">
                      Analyzed {formatDateTime(delayInfo.analyzed_at)}
                    </p>
                  </div>
                )}
              </CardBody>
            </Card>
          </div>
        </div>
      )}

      {section === 'users' && (
        <Card>
          <CardHeader
            title="Registered Users"
            subtitle="GET /api/admin/users · Toggle active state via PATCH /api/admin/users/:userId/active"
          />
          <CardBody>
            {loading && users.length === 0 ? (
              <LoadingState label="Loading users…" />
            ) : users.length === 0 ? (
              <EmptyState
                icon={<ShieldCheck className="h-5 w-5" />}
                title="No users returned"
                description="Sign in as ADMIN against a running backend or use Demo Mode."
              />
            ) : (
              <div className="overflow-x-auto">
                <table className="w-full min-w-[640px] text-left text-xs">
                  <thead className="border-b border-slate-200 text-[11px] uppercase tracking-wider text-slate-500">
                    <tr>
                      <th className="py-2.5 pr-4 font-semibold">User</th>
                      <th className="py-2.5 pr-4 font-semibold">Role</th>
                      <th className="py-2.5 pr-4 font-semibold">Status</th>
                      <th className="py-2.5 pr-4 font-semibold">Created</th>
                      <th className="py-2.5 text-right font-semibold">Action</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-100">
                    {users.map((u) => (
                      <tr key={u.id} className="hover:bg-slate-50">
                        <td className="py-3 pr-4">
                          <p className="font-medium text-slate-900">{u.name}</p>
                          <p className="text-[11px] text-slate-500">{u.email}</p>
                        </td>
                        <td className="py-3 pr-4">
                          <StatusBadge status={u.role} />
                        </td>
                        <td className="py-3 pr-4">
                          <Badge tone={u.active ? 'emerald' : 'red'}>
                            {u.active ? 'Active' : 'Inactive'}
                          </Badge>
                        </td>
                        <td className="py-3 pr-4 text-slate-500">{formatDateTime(u.createdAt)}</td>
                        <td className="py-3 text-right">
                          <Button
                            variant={u.active ? 'outline' : 'primary'}
                            size="sm"
                            disabled={u.id === user?.userId}
                            onClick={() => void handleToggleUser(u)}
                          >
                            {u.active ? 'Deactivate' : 'Activate'}
                          </Button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </CardBody>
        </Card>
      )}
    </DashboardLayout>
  );
}
