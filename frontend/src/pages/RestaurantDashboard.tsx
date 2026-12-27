import { useCallback, useEffect, useMemo, useState } from 'react';
import { CheckCircle2, ChefHat, Clock, PackageCheck, RefreshCw } from 'lucide-react';
import { Alert } from '../components/Alert';
import { Badge, StatusBadge } from '../components/Badge';
import { Button } from '../components/Button';
import { Card, CardBody, CardHeader } from '../components/Card';
import { OrderTimeline } from '../components/OrderTimeline';
import { EmptyState, LoadingState, StatCard } from '../components/StateViews';
import { TrackedOrderLookup } from '../components/TrackedOrderLookup';
import { useAuth } from '../context/AuthContext';
import { useToast } from '../context/ToastContext';
import { useTrackedOrders } from '../hooks/useTrackedOrders';
import { DashboardLayout, type NavItem } from '../layouts/DashboardLayout';
import { authService } from '../services/authService';
import { demoStore, subscribeDemo } from '../services/demoStore';
import { orderService } from '../services/orderService';
import type { OrderResponse, OrderStatus, PaymentResponse, RestaurantProfileResponse } from '../types/api';
import { formatCurrency, formatDateTime, formatRelative, shortId } from '../utils/format';
import { getAllowedNextStatuses } from '../utils/orderRules';

const NAV_ITEMS: NavItem[] = [
  { id: 'queue', label: 'Incoming Orders', icon: <ChefHat className="h-4 w-4" /> },
  { id: 'profile', label: 'Kitchen Profile', icon: <PackageCheck className="h-4 w-4" /> },
];

export function RestaurantDashboard() {
  const { user, isDemo } = useAuth();
  const { showToast } = useToast();
  const { orderIds, addOrderId } = useTrackedOrders(`restaurant_${user?.userId ?? 'anon'}`);

  const [section, setSection] = useState('queue');
  const [profile, setProfile] = useState<RestaurantProfileResponse | null>(null);
  const [orders, setOrders] = useState<OrderResponse[]>([]);
  const [payments, setPayments] = useState<Record<string, PaymentResponse | null>>({});
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const [actionLoading, setActionLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const loadData = useCallback(async () => {
    setError(null);
    if (isDemo) {
      const rest = demoStore.getRestaurantById(user?.profileId ?? '') ?? demoStore.getRestaurants()[0];
      setProfile({
        restaurantId: rest.id,
        restaurantName: rest.name,
        address: rest.address,
        latitude: rest.latitude,
        longitude: rest.longitude,
        active: true,
        owner: {
          id: user?.userId ?? '',
          name: user?.name ?? '',
          email: user?.email ?? '',
          phone: '9876543211',
          role: 'RESTAURANT',
          active: true,
          createdAt: new Date().toISOString(),
          updatedAt: new Date().toISOString(),
        },
        createdAt: new Date().toISOString(),
      });
      const list = demoStore.getOrders().filter((o) => o.restaurant_id === rest.id);
      setOrders(list);
      const payMap: Record<string, PaymentResponse | null> = {};
      for (const o of list) payMap[o.id] = demoStore.getPayment(o.id) ?? null;
      setPayments(payMap);
      setSelectedId((prev) => (prev && list.some((o) => o.id === prev) ? prev : list[0]?.id ?? null));
      return;
    }

    setLoading(true);
    try {
      const restProfile = await authService.getRestaurantProfile();
      setProfile(restProfile);
      if (orderIds.length > 0) {
        const ordResults = await Promise.allSettled(orderIds.map((id) => orderService.getOrder(id)));
        const loaded: OrderResponse[] = [];
        for (const r of ordResults) {
          if (r.status === 'fulfilled') loaded.push(r.value);
        }
        setOrders(loaded);
        setSelectedId((prev) => (prev && loaded.some((o) => o.id === prev) ? prev : loaded[0]?.id ?? null));

        const payEntries = await Promise.all(
          loaded.map(async (o) => {
            try {
              const p = await orderService.getPaymentForOrder(o.id);
              return [o.id, p] as const;
            } catch {
              return [o.id, null] as const;
            }
          })
        );
        setPayments(Object.fromEntries(payEntries));
      } else {
        setOrders([]);
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Unable to load restaurant data');
    } finally {
      setLoading(false);
    }
  }, [isDemo, orderIds, user]);

  useEffect(() => {
    void loadData();
    if (isDemo) return subscribeDemo(() => void loadData());
  }, [loadData, isDemo]);

  const handleLookup = async (orderId: string) => {
    if (isDemo) {
      const found = demoStore.getOrder(orderId);
      if (found) setSelectedId(found.id);
      else showToast('Order not found in demo dataset.', 'error');
      return;
    }
    try {
      const order = await orderService.getOrder(orderId);
      addOrderId(order.id);
      setOrders((prev) => [order, ...prev.filter((o) => o.id !== order.id)]);
      setSelectedId(order.id);
      try {
        const pay = await orderService.getPaymentForOrder(order.id);
        setPayments((prev) => ({ ...prev, [order.id]: pay }));
      } catch {
        setPayments((prev) => ({ ...prev, [order.id]: null }));
      }
      showToast(`Loaded order #${shortId(order.id)}.`, 'success');
    } catch (err) {
      showToast(err instanceof Error ? err.message : 'Order not found or not owned by your kitchen', 'error');
    }
  };

  const handleTransition = async (order: OrderResponse, nextStatus: OrderStatus) => {
    setActionLoading(true);
    try {
      const updated = isDemo
        ? demoStore.transitionOrder(
            order.id,
            nextStatus,
            user!.userId,
            nextStatus === 'ACCEPTED' ? 'Kitchen accepted order' : 'Order packed and ready'
          )
        : await orderService.updateStatus(order.id, {
            status: nextStatus,
            reason: nextStatus === 'ACCEPTED' ? 'Accepted by restaurant UI' : 'Marked ready for dispatch',
          });
      setOrders((prev) => prev.map((o) => (o.id === updated.id ? updated : o)));
      showToast(
        nextStatus === 'READY'
          ? `Order #${shortId(order.id)} marked READY — async dispatch triggered.`
          : `Order #${shortId(order.id)} updated to ${nextStatus}.`,
        'success'
      );
    } catch (err) {
      showToast(err instanceof Error ? err.message : 'Transition rejected by backend', 'error');
    } finally {
      setActionLoading(false);
    }
  };

  const selectedOrder = useMemo(
    () => orders.find((o) => o.id === selectedId) ?? null,
    [orders, selectedId]
  );

  const placedCount = orders.filter((o) => o.status === 'PLACED').length;
  const acceptedCount = orders.filter((o) => o.status === 'ACCEPTED').length;
  const readyCount = orders.filter((o) => o.status === 'READY').length;

  return (
    <DashboardLayout
      title="Restaurant Dashboard"
      subtitle={profile ? `${profile.restaurantName} · ${profile.restaurantId}` : 'Manage incoming kitchen orders'}
      navItems={NAV_ITEMS}
      activeSection={section}
      onSelectSection={setSection}
      headerAction={
        <Button variant="outline" size="sm" onClick={() => void loadData()} icon={<RefreshCw className="h-3.5 w-3.5" />}>
          Refresh
        </Button>
      }
    >
      <div className="mb-6 grid grid-cols-1 gap-4 sm:grid-cols-3">
        <StatCard label="Awaiting Acceptance" value={placedCount} hint="PLACED orders" icon={<Clock className="h-4.5 w-4.5" />} accent />
        <StatCard label="Preparing" value={acceptedCount} hint="ACCEPTED orders" icon={<ChefHat className="h-4.5 w-4.5" />} />
        <StatCard label="Ready for Pickup" value={readyCount} hint="Dispatch triggered" icon={<CheckCircle2 className="h-4.5 w-4.5" />} />
      </div>

      {error && (
        <Alert tone="error" className="mb-4">
          {error}
        </Alert>
      )}

      {section === 'profile' ? (
        <Card>
          <CardHeader title="Kitchen Profile" subtitle="GET /api/restaurants/me" />
          <CardBody>
            {profile ? (
              <dl className="grid grid-cols-1 gap-4 text-sm sm:grid-cols-2">
                <div>
                  <dt className="text-xs font-medium text-slate-500">Restaurant Name</dt>
                  <dd className="mt-0.5 font-semibold text-slate-900">{profile.restaurantName}</dd>
                </div>
                <div>
                  <dt className="text-xs font-medium text-slate-500">Restaurant UUID</dt>
                  <dd className="mt-0.5 font-mono text-xs text-slate-700">{profile.restaurantId}</dd>
                </div>
                <div>
                  <dt className="text-xs font-medium text-slate-500">Address</dt>
                  <dd className="mt-0.5 text-slate-700">{profile.address ?? 'Not set'}</dd>
                </div>
                <div>
                  <dt className="text-xs font-medium text-slate-500">Coordinates</dt>
                  <dd className="mt-0.5 font-mono text-xs text-slate-700">
                    {profile.latitude ?? '—'}, {profile.longitude ?? '—'}
                  </dd>
                </div>
              </dl>
            ) : (
              <LoadingState />
            )}
          </CardBody>
        </Card>
      ) : (
        <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
          <div className="lg:col-span-5">
            <Card>
              <CardHeader
                title={isDemo ? 'Incoming Order Queue (Mock)' : 'Tracked Kitchen Orders'}
                subtitle={isDemo ? 'Accept paid orders and mark ready for dispatch' : 'Load orders by UUID (no bulk list endpoint in backend)'}
              />
              <CardBody className="space-y-3">
                {!isDemo && <TrackedOrderLookup onLookup={handleLookup} placeholder="Order UUID belonging to this restaurant" />}
                {loading ? (
                  <LoadingState label="Loading orders…" />
                ) : orders.length === 0 ? (
                  <EmptyState
                    icon={<ChefHat className="h-5 w-5" />}
                    title="No incoming orders loaded"
                    description="In Live Mode, paste an order UUID above to inspect payment status, accept it, and mark it READY."
                  />
                ) : (
                  <div className="space-y-2">
                    {orders.map((order) => {
                      const pay = payments[order.id];
                      const active = order.id === selectedId;
                      return (
                        <button
                          key={order.id}
                          type="button"
                          onClick={() => setSelectedId(order.id)}
                          className={`w-full rounded-lg border p-3.5 text-left transition-colors ${
                            active
                              ? 'border-tomato-300 bg-tomato-50/50'
                              : 'border-slate-200 bg-white hover:border-slate-300 hover:bg-slate-50'
                          }`}
                        >
                          <div className="flex items-center justify-between gap-2">
                            <span className="font-mono text-xs font-semibold text-slate-900">
                              #{shortId(order.id)}
                            </span>
                            <div className="flex items-center gap-1.5">
                              {pay ? <StatusBadge status={pay.status} label={`Pay: ${pay.status}`} /> : <Badge tone="neutral">Unpaid</Badge>}
                              <StatusBadge status={order.status} />
                            </div>
                          </div>
                          <p className="mt-1.5 truncate text-xs text-slate-600">
                            {order.items.map((it) => `${it.quantity}× ${it.item_name}`).join(', ')}
                          </p>
                          <div className="mt-2 flex items-center justify-between text-[11px] text-slate-500">
                            <span className="font-semibold text-slate-900 tabular-nums">
                              {formatCurrency(order.total, order.currency)}
                            </span>
                            <span>{formatRelative(order.updated_at)}</span>
                          </div>
                        </button>
                      );
                    })}
                  </div>
                )}
              </CardBody>
            </Card>
          </div>

          <div className="lg:col-span-7">
            <Card>
              {!selectedOrder ? (
                <EmptyState
                  icon={<PackageCheck className="h-5 w-5" />}
                  title="Select an order"
                  description="Review items, payment eligibility, timestamps, and valid kitchen actions."
                />
              ) : (
                <>
                  <CardHeader
                    title={`Order #${shortId(selectedOrder.id)}`}
                    subtitle={`Created ${formatDateTime(selectedOrder.created_at)} · Updated ${formatDateTime(selectedOrder.updated_at)}`}
                    action={<StatusBadge status={selectedOrder.status} />}
                  />
                  <CardBody className="space-y-5">
                    <OrderTimeline status={selectedOrder.status} />

                    <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
                      <div className="rounded-lg border border-slate-100 bg-slate-50 p-3">
                        <p className="text-[11px] font-medium text-slate-500">Total</p>
                        <p className="mt-1 text-base font-semibold text-slate-900 tabular-nums">
                          {formatCurrency(selectedOrder.total, selectedOrder.currency)}
                        </p>
                      </div>
                      <div className="rounded-lg border border-slate-100 bg-slate-50 p-3">
                        <p className="text-[11px] font-medium text-slate-500">Payment Status</p>
                        <div className="mt-1">
                          {payments[selectedOrder.id] ? (
                            <StatusBadge status={payments[selectedOrder.id]!.status} />
                          ) : (
                            <Badge tone="neutral">No payment record</Badge>
                          )}
                        </div>
                      </div>
                      <div className="rounded-lg border border-slate-100 bg-slate-50 p-3">
                        <p className="text-[11px] font-medium text-slate-500">Assigned Rider</p>
                        <p className="mt-1 font-mono text-xs text-slate-800">
                          {selectedOrder.assigned_rider_id ? shortId(selectedOrder.assigned_rider_id) : 'Unassigned'}
                        </p>
                      </div>
                    </div>

                    {/* Items */}
                    <div>
                      <p className="mb-2 text-xs font-semibold text-slate-800">Line Items</p>
                      <div className="divide-y divide-slate-100 rounded-lg border border-slate-200">
                        {selectedOrder.items.map((item) => (
                          <div key={item.id} className="flex items-center justify-between px-3 py-2 text-xs">
                            <span>
                              <strong>{item.quantity}×</strong> {item.item_name}
                            </span>
                            <span className="font-medium tabular-nums">
                              {formatCurrency(item.subtotal, selectedOrder.currency)}
                            </span>
                          </div>
                        ))}
                      </div>
                    </div>

                    {/* Valid State Machine Actions */}
                    <div className="space-y-2 border-t border-slate-100 pt-4">
                      <p className="text-xs font-semibold text-slate-800">Kitchen Actions</p>
                      {(() => {
                        const payStatus = payments[selectedOrder.id]?.status ?? null;
                        const actions = getAllowedNextStatuses(selectedOrder.status, 'RESTAURANT', {
                          paymentStatus: payStatus,
                          hasAssignedRider: Boolean(selectedOrder.assigned_rider_id),
                        });
                        if (actions.length === 0) {
                          return (
                            <p className="text-xs text-slate-500">
                              No restaurant transitions are valid from <strong>{selectedOrder.status}</strong>. Invalid transitions are blocked by both UI and backend row-locked validation.
                            </p>
                          );
                        }
                        return (
                          <div className="space-y-2">
                            <div className="flex flex-wrap gap-2">
                              {actions.map((act) => (
                                <Button
                                  key={act.status}
                                  loading={actionLoading}
                                  disabled={Boolean(act.disabledReason)}
                                  onClick={() => void handleTransition(selectedOrder, act.status)}
                                >
                                  {act.label}
                                </Button>
                              ))}
                            </div>
                            {actions.some((a) => a.disabledReason) && (
                              <Alert tone="warning">
                                {actions.find((a) => a.disabledReason)?.disabledReason}
                              </Alert>
                            )}
                          </div>
                        );
                      })()}
                    </div>
                  </CardBody>
                </>
              )}
            </Card>
          </div>
        </div>
      )}
    </DashboardLayout>
  );
}
