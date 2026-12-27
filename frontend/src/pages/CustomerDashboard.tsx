import { useCallback, useEffect, useMemo, useState, type FormEvent } from 'react';
import {
  Bot,
  CreditCard,
  MapPin,
  Plus,
  RefreshCw,
  ShoppingBag,
  Trash2,
  XCircle,
  Clock,
  Radio,
} from 'lucide-react';
import { Alert } from '../components/Alert';
import { Badge, StatusBadge } from '../components/Badge';
import { Button } from '../components/Button';
import { Card, CardBody, CardHeader } from '../components/Card';
import { Field, Input, Select } from '../components/Input';
import { LiveDeliveryMap, type MapMarker } from '../components/LiveDeliveryMap';
import { OrderTimeline } from '../components/OrderTimeline';
import { EmptyState, LoadingState, StatCard } from '../components/StateViews';
import { SupportChatPanel } from '../components/SupportChatPanel';
import { TrackedOrderLookup } from '../components/TrackedOrderLookup';
import { useAuth } from '../context/AuthContext';
import { useToast } from '../context/ToastContext';
import { useOrderTracking } from '../hooks/useOrderTracking';
import { useTrackedOrders } from '../hooks/useTrackedOrders';
import { DashboardLayout, type NavItem } from '../layouts/DashboardLayout';
import { DEMO_RESTAURANTS, demoStore, subscribeDemo } from '../services/demoStore';
import { orderService } from '../services/orderService';
import type {
  CreateOrderItemRequest,
  OrderResponse,
  OrderStatusHistoryResponse,
  PaymentResponse,
} from '../types/api';
import { formatCurrency, formatDateTime, formatRelative, shortId } from '../utils/format';
import { getAllowedNextStatuses } from '../utils/orderRules';

const NAV_ITEMS: NavItem[] = [
  { id: 'orders', label: 'Orders & Tracking', icon: <ShoppingBag className="h-4 w-4" /> },
  { id: 'place', label: 'Place Order', icon: <Plus className="h-4 w-4" /> },
  { id: 'support', label: 'Support Chat', icon: <Bot className="h-4 w-4" /> },
];

export function CustomerDashboard() {
  const { user, isDemo } = useAuth();
  const { showToast } = useToast();
  const { orderIds, addOrderId } = useTrackedOrders(`customer_${user?.userId ?? 'anon'}`);

  const [section, setSection] = useState('orders');
  const [orders, setOrders] = useState<OrderResponse[]>([]);
  const [loadingOrders, setLoadingOrders] = useState(false);
  const [ordersError, setOrdersError] = useState<string | null>(null);
  const [selectedOrderId, setSelectedOrderId] = useState<string | null>(null);

  const [payment, setPayment] = useState<PaymentResponse | null>(null);
  const [history, setHistory] = useState<OrderStatusHistoryResponse[]>([]);
  const [actionLoading, setActionLoading] = useState(false);

  // Order placement form
  const [restaurantId, setRestaurantId] = useState(isDemo ? DEMO_RESTAURANTS[0].id : '');
  const [deliveryAddress, setDeliveryAddress] = useState('Flat 402, Emerald Heights, Kranti Chowk');
  const [deliveryLat, setDeliveryLat] = useState('19.8884');
  const [deliveryLng, setDeliveryLng] = useState('75.3318');
  const [items, setItems] = useState<CreateOrderItemRequest[]>([
    { item_name: 'Paneer Tikka Pizza', quantity: 2, unit_price: 280 },
  ]);
  const [placingOrder, setPlacingOrder] = useState(false);
  const [placeError, setPlaceError] = useState<string | null>(null);

  const tracking = useOrderTracking(selectedOrderId, isDemo);

  const selectedOrder = useMemo(
    () => orders.find((o) => o.id === selectedOrderId) ?? null,
    [orders, selectedOrderId]
  );

  const loadOrders = useCallback(async () => {
    setOrdersError(null);
    if (isDemo) {
      const list = demoStore.getOrders();
      setOrders(list);
      setSelectedOrderId((prev) => (prev && list.some((o) => o.id === prev) ? prev : list[0]?.id ?? null));
      return;
    }

    if (orderIds.length === 0) {
      setOrders([]);
      return;
    }

    setLoadingOrders(true);
    try {
      const results = await Promise.allSettled(orderIds.map((id) => orderService.getOrder(id)));
      const loaded: OrderResponse[] = [];
      for (const res of results) {
        if (res.status === 'fulfilled') loaded.push(res.value);
      }
      setOrders(loaded);
      setSelectedOrderId((prev) => (prev && loaded.some((o) => o.id === prev) ? prev : loaded[0]?.id ?? null));
      if (loaded.length === 0 && results.length > 0) {
        setOrdersError('Could not load saved order IDs with the current account.');
      }
    } catch (err) {
      setOrdersError(err instanceof Error ? err.message : 'Failed to load orders');
    } finally {
      setLoadingOrders(false);
    }
  }, [isDemo, orderIds]);

  useEffect(() => {
    void loadOrders();
    if (isDemo) {
      return subscribeDemo(() => {
        setOrders(demoStore.getOrders());
      });
    }
  }, [loadOrders, isDemo]);

  useEffect(() => {
    if (!selectedOrderId) {
      setPayment(null);
      setHistory([]);
      return;
    }
    if (isDemo) {
      setPayment(demoStore.getPayment(selectedOrderId) ?? null);
      setHistory(demoStore.getHistory(selectedOrderId));
      return subscribeDemo(() => {
        setPayment(demoStore.getPayment(selectedOrderId) ?? null);
        setHistory(demoStore.getHistory(selectedOrderId));
      });
    }
    let active = true;
    (async () => {
      try {
        const [payRes, histRes] = await Promise.allSettled([
          orderService.getPaymentForOrder(selectedOrderId),
          orderService.getOrderHistory(selectedOrderId),
        ]);
        if (!active) return;
        setPayment(payRes.status === 'fulfilled' ? payRes.value : null);
        setHistory(histRes.status === 'fulfilled' ? histRes.value : []);
      } catch {
        if (!active) return;
        setPayment(null);
        setHistory([]);
      }
    })();
    return () => {
      active = false;
    };
  }, [selectedOrderId, isDemo, tracking.orderStatus]);

  // Keep selected order status fresh when SSE pushes a transition
  useEffect(() => {
    if (!selectedOrderId || !tracking.orderStatus) return;
    setOrders((prev) =>
      prev.map((o) =>
        o.id === selectedOrderId && o.status !== tracking.orderStatus
          ? { ...o, status: tracking.orderStatus! }
          : o
      )
    );
  }, [selectedOrderId, tracking.orderStatus]);

  const handleLookupOrder = async (orderId: string) => {
    if (isDemo) {
      const found = demoStore.getOrder(orderId);
      if (!found) {
        showToast('Order UUID not found in demo dataset.', 'error');
        return;
      }
      setSelectedOrderId(found.id);
      return;
    }
    try {
      const order = await orderService.getOrder(orderId);
      addOrderId(order.id);
      setOrders((prev) => [order, ...prev.filter((o) => o.id !== order.id)]);
      setSelectedOrderId(order.id);
      showToast(`Loaded order ${shortId(order.id)}.`, 'success');
    } catch (err) {
      showToast(err instanceof Error ? err.message : 'Order not found', 'error');
    }
  };

  const handlePlaceOrder = async (e: FormEvent) => {
    e.preventDefault();
    setPlaceError(null);
    if (!restaurantId.trim()) {
      setPlaceError('Enter a valid restaurant UUID.');
      return;
    }
    setPlacingOrder(true);
    try {
      const payload = {
        restaurant_id: restaurantId.trim(),
        items: items.map((it) => ({
          item_name: it.item_name.trim(),
          quantity: Number(it.quantity),
          unit_price: Number(it.unit_price),
        })),
        delivery_address: deliveryAddress.trim(),
        delivery_latitude: Number(deliveryLat),
        delivery_longitude: Number(deliveryLng),
        currency: 'INR',
      };
      const created = isDemo
        ? demoStore.createOrder(payload)
        : await orderService.createOrder(payload, `ui-${crypto.randomUUID()}`);
      if (!isDemo) addOrderId(created.id);
      setOrders((prev) => [created, ...prev.filter((o) => o.id !== created.id)]);
      setSelectedOrderId(created.id);
      setSection('orders');
      showToast(`Order ${shortId(created.id)} placed (${formatCurrency(created.total)}).`, 'success');
    } catch (err) {
      setPlaceError(err instanceof Error ? err.message : 'Failed to place order');
    } finally {
      setPlacingOrder(false);
    }
  };

  const handleInitiatePayment = async () => {
    if (!selectedOrder) return;
    setActionLoading(true);
    try {
      const pay = isDemo
        ? demoStore.initiateAndSettleDemoPayment(selectedOrder.id)
        : await orderService.initiatePayment(selectedOrder.id);
      setPayment(pay);
      showToast(
        isDemo
          ? 'Demo payment marked SUCCEEDED (simulated webhook).'
          : 'Pending payment initiated. Complete via signed POST /api/payments/webhook.',
        'success'
      );
    } catch (err) {
      showToast(err instanceof Error ? err.message : 'Payment initiation failed', 'error');
    } finally {
      setActionLoading(false);
    }
  };

  const handleCancelOrder = async () => {
    if (!selectedOrder) return;
    setActionLoading(true);
    try {
      const updated = isDemo
        ? demoStore.transitionOrder(selectedOrder.id, 'CANCELLED', user!.userId, 'Customer cancelled')
        : await orderService.updateStatus(selectedOrder.id, {
            status: 'CANCELLED',
            reason: 'Cancelled from customer dashboard',
          });
      setOrders((prev) => prev.map((o) => (o.id === updated.id ? updated : o)));
      showToast('Order cancelled.', 'info');
    } catch (err) {
      showToast(err instanceof Error ? err.message : 'Unable to cancel order', 'error');
    } finally {
      setActionLoading(false);
    }
  };

  const orderTotalPreview = items.reduce(
    (sum, it) => sum + (Number(it.quantity) || 0) * (Number(it.unit_price) || 0),
    0
  );

  const mapMarkers: MapMarker[] = useMemo(() => {
    if (!selectedOrder) return [];
    const list: MapMarker[] = [
      {
        id: `dest-${selectedOrder.id}`,
        lat: selectedOrder.delivery_latitude,
        lng: selectedOrder.delivery_longitude,
        kind: 'delivery',
        label: 'Delivery Destination',
      },
    ];
    const demoRest = isDemo ? demoStore.getRestaurantById(selectedOrder.restaurant_id) : undefined;
    if (demoRest) {
      list.push({
        id: `rest-${demoRest.id}`,
        lat: demoRest.latitude,
        lng: demoRest.longitude,
        kind: 'restaurant',
        label: demoRest.name,
      });
    }
    if (tracking.rider?.lat != null && tracking.rider?.lng != null) {
      list.push({
        id: `rider-${tracking.rider.id}`,
        lat: tracking.rider.lat,
        lng: tracking.rider.lng,
        kind: 'rider',
        label: `Rider ${shortId(tracking.rider.id)}`,
      });
    }
    return list;
  }, [selectedOrder, tracking.rider, isDemo]);

  const routePoints: Array<[number, number]> | undefined = useMemo(() => {
    if (!selectedOrder || tracking.rider?.lat == null || tracking.rider?.lng == null) return undefined;
    return [
      [tracking.rider.lat, tracking.rider.lng],
      [selectedOrder.delivery_latitude, selectedOrder.delivery_longitude],
    ];
  }, [selectedOrder, tracking.rider]);

  const activeCount = orders.filter((o) => !['DELIVERED', 'CANCELLED'].includes(o.status)).length;
  const deliveredCount = orders.filter((o) => o.status === 'DELIVERED').length;
  const canCancel = selectedOrder
    ? getAllowedNextStatuses(selectedOrder.status, 'CUSTOMER').some((a) => a.status === 'CANCELLED')
    : false;

  return (
    <DashboardLayout
      title="Customer Dashboard"
      subtitle="Place orders, follow live delivery telemetry, and chat with grounded support"
      navItems={NAV_ITEMS}
      activeSection={section}
      onSelectSection={setSection}
      headerAction={
        <div className="flex items-center gap-2">
          <Button variant="outline" size="sm" onClick={() => void loadOrders()} icon={<RefreshCw className="h-3.5 w-3.5" />}>
            Refresh
          </Button>
          <Button size="sm" onClick={() => setSection('place')} icon={<Plus className="h-3.5 w-3.5" />}>
            New Order
          </Button>
        </div>
      }
    >
      {/* KPI Row */}
      <div className="mb-6 grid grid-cols-1 gap-4 sm:grid-cols-3">
        <StatCard
          label={isDemo ? 'Total Orders (Mock)' : 'Tracked Orders'}
          value={orders.length}
          hint={isDemo ? 'Sample customer history' : 'Saved locally + looked up via UUID'}
          icon={<ShoppingBag className="h-4.5 w-4.5" />}
        />
        <StatCard
          label="Active Deliveries"
          value={activeCount}
          hint="Placed, accepted, ready, or picked up"
          icon={<Radio className="h-4.5 w-4.5" />}
          accent
        />
        <StatCard
          label="Delivered"
          value={deliveredCount}
          hint="Completed orders"
          icon={<Clock className="h-4.5 w-4.5" />}
        />
      </div>

      {section === 'place' && (
        <Card>
          <CardHeader
            title="Place a New Order"
            subtitle="POST /api/orders with client-generated Idempotency-Key. Server recalculates authoritative total."
          />
          <CardBody>
            {placeError && (
              <Alert tone="error" className="mb-4">
                {placeError}
              </Alert>
            )}
            <form onSubmit={handlePlaceOrder} className="space-y-5">
              <div className="grid grid-cols-1 gap-4 md:grid-cols-2">
                {isDemo ? (
                  <Field label="Restaurant (Demo)">
                    <Select
                      value={restaurantId}
                      onChange={(e) => {
                        setRestaurantId(e.target.value);
                        const rest = DEMO_RESTAURANTS.find((r) => r.id === e.target.value);
                        if (rest && rest.menu[0]) {
                          setItems([{ item_name: rest.menu[0].item_name, quantity: 1, unit_price: rest.menu[0].unit_price }]);
                        }
                      }}
                    >
                      {DEMO_RESTAURANTS.map((r) => (
                        <option key={r.id} value={r.id}>
                          {r.name} — {r.cuisine}
                        </option>
                      ))}
                    </Select>
                  </Field>
                ) : (
                  <Field
                    label="Restaurant UUID"
                    hint="The backend does not expose a public restaurant list route; paste an active restaurant UUID."
                  >
                    <Input
                      required
                      value={restaurantId}
                      onChange={(e) => setRestaurantId(e.target.value)}
                      placeholder="550e8400-e29b-41d4-a716-446655440000"
                      className="font-mono text-xs"
                    />
                  </Field>
                )}
                <Field label="Delivery Address">
                  <Input
                    required
                    minLength={5}
                    maxLength={500}
                    value={deliveryAddress}
                    onChange={(e) => setDeliveryAddress(e.target.value)}
                    placeholder="Street, apartment, landmark"
                  />
                </Field>
                <Field label="Delivery Latitude (-90 to 90)">
                  <Input
                    type="number"
                    step="any"
                    min={-90}
                    max={90}
                    required
                    value={deliveryLat}
                    onChange={(e) => setDeliveryLat(e.target.value)}
                  />
                </Field>
                <Field label="Delivery Longitude (-180 to 180)">
                  <Input
                    type="number"
                    step="any"
                    min={-180}
                    max={180}
                    required
                    value={deliveryLng}
                    onChange={(e) => setDeliveryLng(e.target.value)}
                  />
                </Field>
              </div>

              <div className="space-y-2.5">
                <div className="flex items-center justify-between">
                  <p className="text-xs font-semibold text-slate-800">Order Items</p>
                  <Button
                    variant="outline"
                    size="sm"
                    icon={<Plus className="h-3.5 w-3.5" />}
                    onClick={() =>
                      setItems((prev) => [...prev, { item_name: '', quantity: 1, unit_price: 100 }])
                    }
                  >
                    Add Item
                  </Button>
                </div>
                <div className="hidden grid-cols-12 gap-2 px-3 text-[10px] font-semibold uppercase tracking-wider text-slate-500 sm:grid">
                  <span className="col-span-6">Item name</span>
                  <span className="col-span-2">Qty</span>
                  <span className="col-span-3">Unit price</span>
                  <span className="col-span-1" />
                </div>
                {items.map((item, idx) => (
                  <div
                    key={idx}
                    className="grid grid-cols-1 gap-2 rounded-lg border border-slate-200 bg-slate-50/70 p-3 sm:grid-cols-12"
                  >
                    <div className="sm:col-span-6">
                      <Input
                        required
                        placeholder="Item name"
                        value={item.item_name}
                        onChange={(e) =>
                          setItems((prev) =>
                            prev.map((row, i) => (i === idx ? { ...row, item_name: e.target.value } : row))
                          )
                        }
                      />
                    </div>
                    <div className="sm:col-span-2">
                      <Input
                        type="number"
                        min={1}
                        max={20}
                        required
                        placeholder="Qty"
                        value={item.quantity}
                        onChange={(e) =>
                          setItems((prev) =>
                            prev.map((row, i) => (i === idx ? { ...row, quantity: Number(e.target.value) } : row))
                          )
                        }
                      />
                    </div>
                    <div className="sm:col-span-3">
                      <Input
                        type="number"
                        step="0.01"
                        min={0.01}
                        required
                        placeholder="Unit price"
                        value={item.unit_price}
                        onChange={(e) =>
                          setItems((prev) =>
                            prev.map((row, i) => (i === idx ? { ...row, unit_price: Number(e.target.value) } : row))
                          )
                        }
                      />
                    </div>
                    <div className="flex items-center justify-end sm:col-span-1">
                      <button
                        type="button"
                        disabled={items.length === 1}
                        onClick={() => setItems((prev) => prev.filter((_, i) => i !== idx))}
                        className="rounded-md p-2 text-slate-400 hover:bg-red-50 hover:text-red-600 disabled:opacity-40"
                        aria-label="Remove item"
                      >
                        <Trash2 className="h-4 w-4" />
                      </button>
                    </div>
                  </div>
                ))}
              </div>

              <div className="flex flex-wrap items-center justify-between gap-3 border-t border-slate-100 pt-4">
                <div>
                  <p className="text-xs text-slate-500">Estimated Total (server-authoritative)</p>
                  <p className="text-lg font-semibold text-slate-900 tabular-nums">
                    {formatCurrency(orderTotalPreview)}
                  </p>
                </div>
                <div className="flex items-center gap-2">
                  <Button variant="outline" onClick={() => setSection('orders')}>
                    Cancel
                  </Button>
                  <Button type="submit" loading={placingOrder}>
                    Place Order
                  </Button>
                </div>
              </div>
            </form>
          </CardBody>
        </Card>
      )}

      {section === 'support' && (
        <Card>
          <CardHeader
            title="Grounded Order Support Assistant"
            subtitle="POST /api/support/ask — backed by live OrderLookup, Timeline, RiderLocation, ETA & Dispatch tools"
          />
          <CardBody className="space-y-4">
            {orders.length > 0 && (
              <Field label="Order context">
                <Select
                  value={selectedOrderId ?? ''}
                  onChange={(e) => setSelectedOrderId(e.target.value || null)}
                >
                  {orders.map((o) => (
                    <option key={o.id} value={o.id}>
                      {shortId(o.id)} — {o.status} — {formatCurrency(o.total, o.currency)}
                    </option>
                  ))}
                </Select>
              </Field>
            )}
            <SupportChatPanel orderId={selectedOrderId} isDemo={isDemo} />
          </CardBody>
        </Card>
      )}

      {section === 'orders' && (
        <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
          {/* Order History List */}
          <div className="space-y-4 lg:col-span-5">
            <Card>
              <CardHeader
                title={isDemo ? 'Order History (Mock)' : 'Tracked Orders'}
                subtitle={
                  isDemo
                    ? 'Click any order to view live tracking & ETA'
                    : 'Lookup by UUID (GET /api/orders/:id) — saved locally'
                }
              />
              <CardBody className="space-y-3">
                {!isDemo && <TrackedOrderLookup onLookup={handleLookupOrder} />}
                {ordersError && <Alert tone="error">{ordersError}</Alert>}
                {loadingOrders ? (
                  <LoadingState label="Fetching orders…" />
                ) : orders.length === 0 ? (
                  <EmptyState
                    icon={<ShoppingBag className="h-5 w-5" />}
                    title="No orders tracked yet"
                    description="Place a new order or paste an existing order UUID above to track its real-time status."
                    action={
                      <Button size="sm" onClick={() => setSection('place')}>
                        Place First Order
                      </Button>
                    }
                  />
                ) : (
                  <div className="space-y-2">
                    {orders.map((order) => {
                      const active = order.id === selectedOrderId;
                      return (
                        <button
                          key={order.id}
                          type="button"
                          onClick={() => setSelectedOrderId(order.id)}
                          className={`w-full rounded-lg border p-3.5 text-left transition-colors ${
                            active
                              ? 'border-tomato-300 bg-tomato-50/50'
                              : 'border-slate-200 bg-white hover:border-slate-300 hover:bg-slate-50'
                          }`}
                        >
                          <div className="flex items-start justify-between gap-2">
                            <span className="font-mono text-xs font-semibold text-slate-900">
                              #{shortId(order.id)}
                            </span>
                            <StatusBadge status={order.status} />
                          </div>
                          <p className="mt-1.5 truncate text-xs text-slate-600">
                            {order.items.map((it) => `${it.quantity}× ${it.item_name}`).join(', ')}
                          </p>
                          <div className="mt-2 flex items-center justify-between text-[11px] text-slate-500">
                            <span className="font-semibold text-slate-900 tabular-nums">
                              {formatCurrency(order.total, order.currency)}
                            </span>
                            <span>{formatRelative(order.created_at)}</span>
                          </div>
                        </button>
                      );
                    })}
                  </div>
                )}
              </CardBody>
            </Card>
          </div>

          {/* Detail + Live Tracking + Support */}
          <div className="space-y-4 lg:col-span-7">
            {!selectedOrder ? (
              <Card>
                <EmptyState
                  icon={<MapPin className="h-5 w-5" />}
                  title="Select an order"
                  description="Choose an order from the list to inspect items, payment status, live SSE map tracking, and ETA."
                />
              </Card>
            ) : (
              <>
                <Card>
                  <CardHeader
                    title={`Order #${shortId(selectedOrder.id)}`}
                    subtitle={`Placed ${formatDateTime(selectedOrder.created_at)} · Full ID: ${selectedOrder.id}`}
                    action={
                      <div className="flex items-center gap-2">
                        <Badge
                          tone={
                            tracking.connectionState === 'live'
                              ? 'emerald'
                              : tracking.connectionState === 'error'
                              ? 'red'
                              : 'amber'
                          }
                        >
                          {tracking.connectionState === 'live'
                            ? isDemo
                              ? 'Demo Stream'
                              : 'SSE Live'
                            : tracking.connectionState.toUpperCase()}
                        </Badge>
                        <StatusBadge status={selectedOrder.status} />
                      </div>
                    }
                  />
                  <CardBody className="space-y-5">
                    <OrderTimeline status={selectedOrder.status} />

                    {tracking.error && (
                      <Alert tone="warning" title="Live stream notice">
                        {tracking.error}
                      </Alert>
                    )}

                    {/* Payment & Rider summary */}
                    <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
                      <div className="rounded-lg border border-slate-100 bg-slate-50 p-3">
                        <p className="text-[11px] font-medium text-slate-500">Order Total</p>
                        <p className="mt-1 text-base font-semibold text-slate-900 tabular-nums">
                          {formatCurrency(selectedOrder.total, selectedOrder.currency)}
                        </p>
                      </div>
                      <div className="rounded-lg border border-slate-100 bg-slate-50 p-3">
                        <p className="text-[11px] font-medium text-slate-500">Payment</p>
                        <div className="mt-1">
                          {payment ? (
                            <StatusBadge status={payment.status} />
                          ) : (
                            <Badge tone="neutral">Not initiated</Badge>
                          )}
                        </div>
                      </div>
                      <div className="rounded-lg border border-slate-100 bg-slate-50 p-3">
                        <p className="text-[11px] font-medium text-slate-500">Estimated Arrival</p>
                        <p className="mt-1 text-base font-semibold text-slate-900 tabular-nums">
                          {tracking.eta?.available && tracking.eta.minutes !== null
                            ? `~${tracking.eta.minutes} min`
                            : 'Unavailable'}
                        </p>
                        {tracking.eta?.distance_km != null && (
                          <p className="text-[10px] text-slate-500">
                            {tracking.eta.distance_km.toFixed(2)} km remaining
                          </p>
                        )}
                      </div>
                    </div>

                    {/* Actions */}
                    <div className="flex flex-wrap gap-2">
                      {(!payment || payment.status !== 'SUCCEEDED') &&
                        selectedOrder.status === 'PLACED' && (
                          <Button
                            size="sm"
                            loading={actionLoading}
                            icon={<CreditCard className="h-3.5 w-3.5" />}
                            onClick={() => void handleInitiatePayment()}
                          >
                            {isDemo ? 'Pay (Simulate Webhook)' : 'Initiate Payment'}
                          </Button>
                        )}
                      {canCancel && (
                        <Button
                          size="sm"
                          variant="danger"
                          loading={actionLoading}
                          icon={<XCircle className="h-3.5 w-3.5" />}
                          onClick={() => void handleCancelOrder()}
                        >
                          Cancel Order
                        </Button>
                      )}
                    </div>

                    {!isDemo && payment?.status === 'PENDING' && (
                      <Alert tone="info" title="Awaiting signed payment webhook">
                        Mock payment record <code className="font-mono">{shortId(payment.id)}</code> is{' '}
                        <strong>PENDING</strong>. Complete it using{' '}
                        <code>POST /api/payments/webhook</code> signed with your backend webhook secret.
                      </Alert>
                    )}

                    {/* Live Map */}
                    <div>
                      <div className="mb-2 flex items-center justify-between">
                        <p className="text-xs font-semibold text-slate-800">Live Delivery Map</p>
                        {tracking.rider ? (
                          <span className="text-[11px] text-slate-500">
                            Rider <code className="font-mono">{shortId(tracking.rider.id)}</code> ·{' '}
                            {tracking.rider.location_available && tracking.rider.location_updated_at
                              ? `updated ${formatRelative(tracking.rider.location_updated_at)}`
                              : 'location unavailable'}
                          </span>
                        ) : (
                          <span className="text-[11px] text-slate-400">No rider assigned yet</span>
                        )}
                      </div>
                      <LiveDeliveryMap markers={mapMarkers} routePoints={routePoints} heightClass="h-64" />
                    </div>

                    {/* Items */}
                    <div>
                      <p className="mb-2 text-xs font-semibold text-slate-800">Items</p>
                      <div className="divide-y divide-slate-100 rounded-lg border border-slate-200">
                        {selectedOrder.items.map((item) => (
                          <div key={item.id} className="flex items-center justify-between px-3 py-2 text-xs">
                            <span className="text-slate-700">
                              <strong className="font-semibold text-slate-900">{item.quantity}×</strong>{' '}
                              {item.item_name}
                            </span>
                            <span className="font-medium text-slate-900 tabular-nums">
                              {formatCurrency(item.subtotal, selectedOrder.currency)}
                            </span>
                          </div>
                        ))}
                      </div>
                    </div>

                    {/* History + SSE Event Log */}
                    {history.length > 0 && (
                      <div>
                        <p className="mb-2 text-xs font-semibold text-slate-800">Status History</p>
                        <ul className="space-y-1.5 text-xs">
                          {history.map((h) => (
                            <li
                              key={h.id}
                              className="flex items-center justify-between gap-2 rounded-md border border-slate-100 bg-slate-50 px-3 py-1.5"
                            >
                              <span>
                                {h.previous_status ? `${h.previous_status} → ` : ''}
                                <strong>{h.new_status}</strong>
                                {h.reason ? ` · ${h.reason}` : ''}
                              </span>
                              <span className="shrink-0 text-[11px] text-slate-500">
                                {formatDateTime(h.created_at)}
                              </span>
                            </li>
                          ))}
                        </ul>
                      </div>
                    )}
                  </CardBody>
                </Card>

                <Card>
                  <CardHeader
                    title="Order Support Chat"
                    subtitle="Ask where your order is, when it will arrive, or why it may be delayed"
                  />
                  <CardBody>
                    <SupportChatPanel orderId={selectedOrder.id} isDemo={isDemo} />
                  </CardBody>
                </Card>
              </>
            )}
          </div>
        </div>
      )}
    </DashboardLayout>
  );
}
