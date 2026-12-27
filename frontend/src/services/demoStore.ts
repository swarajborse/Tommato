import type {
  AdminDispatchOrderResponse,
  CreateOrderRequest,
  DelayAnalysisResponse,
  NearbyRiderCandidate,
  OrderResponse,
  OrderStatus,
  OrderStatusHistoryResponse,
  PaymentResponse,
  PendingRiderOfferDto,
  RiderAvailabilityStatus,
  RiderLocationUpdateResponse,
  RiderProfileResponse,
  Role,
  SupportAskResponse,
  UserResponse,
} from '../types/api';
import { haversineKm } from '../utils/format';

// Clear, realistic mock dataset used ONLY when DEMO_MODE is explicitly enabled.
// Zero live API calls are mixed with demo state.

export const DEMO_USERS: Record<Role, { userId: string; name: string; email: string; role: Role; profileId?: string }> = {
  CUSTOMER: {
    userId: 'a0100001-1111-4111-8111-111111111101',
    name: 'Aarav Kulkarni',
    email: 'aarav.demo@tomatolive.local',
    role: 'CUSTOMER',
    profileId: 'c0100001-2222-4222-8222-222222222201',
  },
  RESTAURANT: {
    userId: 'a0100002-1111-4111-8111-111111111102',
    name: 'Priya Deshmukh (Spice Craft)',
    email: 'kitchen.demo@tomatolive.local',
    role: 'RESTAURANT',
    profileId: 'b0100001-3333-4333-8333-333333333301',
  },
  RIDER: {
    userId: 'a0100003-1111-4111-8111-111111111103',
    name: 'Rohan Patil',
    email: 'rohan.demo@tomatolive.local',
    role: 'RIDER',
    profileId: 'f1000001-4444-4444-8444-444444444401',
  },
  ADMIN: {
    userId: 'a0100004-1111-4111-8111-111111111104',
    name: 'Meera Joshi (Ops)',
    email: 'ops.demo@tomatolive.local',
    role: 'ADMIN',
  },
};

export interface DemoRestaurant {
  id: string;
  name: string;
  address: string;
  latitude: number;
  longitude: number;
  cuisine: string;
  menu: Array<{ item_name: string; unit_price: number }>;
}

export const DEMO_RESTAURANTS: DemoRestaurant[] = [
  {
    id: 'b0100001-3333-4333-8333-333333333301',
    name: 'Spice Craft Kitchen',
    address: 'Connaught Place, CIDCO N-5, Chhatrapati Sambhajinagar',
    latitude: 19.8762,
    longitude: 75.3433,
    cuisine: 'North Indian & Pizza',
    menu: [
      { item_name: 'Paneer Tikka Pizza', unit_price: 280 },
      { item_name: 'Butter Garlic Naan', unit_price: 65 },
      { item_name: 'Cold Coffee', unit_price: 110 },
      { item_name: 'Dal Makhani Bowl', unit_price: 240 },
    ],
  },
  {
    id: 'b0200002-3333-4333-8333-333333333302',
    name: 'Urban Wok Express',
    address: 'Prozone Mall Road, Chikalthana',
    latitude: 19.8712,
    longitude: 75.3671,
    cuisine: 'Pan-Asian Bowls',
    menu: [
      { item_name: 'Hakka Veg Noodles', unit_price: 210 },
      { item_name: 'Crispy Chilli Paneer', unit_price: 260 },
      { item_name: 'Iced Lemon Tea', unit_price: 90 },
    ],
  },
];

interface DemoState {
  orders: OrderResponse[];
  payments: Record<string, PaymentResponse>;
  histories: Record<string, OrderStatusHistoryResponse[]>;
  riders: Array<RiderProfileResponse & { lat: number; lng: number }>;
  offers: PendingRiderOfferDto[];
  dispatch: Record<string, AdminDispatchOrderResponse>;
  users: UserResponse[];
  seq: number;
}

const nowMinus = (minutes: number) => new Date(Date.now() - minutes * 60_000).toISOString();
const nowPlus = (seconds: number) => new Date(Date.now() + seconds * 1000).toISOString();

function createInitialState(): DemoState {
  const r1Id = 'f1000001-4444-4444-8444-444444444401';
  const r2Id = 'f2000002-4444-4444-8444-444444444402';
  const r3Id = 'f3000003-4444-4444-8444-444444444403';

  const users: UserResponse[] = [
    {
      id: DEMO_USERS.CUSTOMER.userId,
      name: DEMO_USERS.CUSTOMER.name,
      email: DEMO_USERS.CUSTOMER.email,
      phone: '9876543210',
      role: 'CUSTOMER',
      active: true,
      createdAt: nowMinus(1800),
      updatedAt: nowMinus(40),
    },
    {
      id: DEMO_USERS.RESTAURANT.userId,
      name: DEMO_USERS.RESTAURANT.name,
      email: DEMO_USERS.RESTAURANT.email,
      phone: '9876543211',
      role: 'RESTAURANT',
      active: true,
      createdAt: nowMinus(4320),
      updatedAt: nowMinus(20),
    },
    {
      id: DEMO_USERS.RIDER.userId,
      name: DEMO_USERS.RIDER.name,
      email: DEMO_USERS.RIDER.email,
      phone: '9876543212',
      role: 'RIDER',
      active: true,
      createdAt: nowMinus(3200),
      updatedAt: nowMinus(1),
    },
    {
      id: 'a0100005-1111-4111-8111-111111111105',
      name: 'Siddharth Shinde',
      email: 'sid.rider.demo@tomatolive.local',
      phone: '9876543213',
      role: 'RIDER',
      active: true,
      createdAt: nowMinus(2500),
      updatedAt: nowMinus(2),
    },
    {
      id: 'a0100006-1111-4111-8111-111111111106',
      name: 'Nikhil Pawar',
      email: 'nikhil.rider.demo@tomatolive.local',
      phone: '9876543214',
      role: 'RIDER',
      active: true,
      createdAt: nowMinus(2400),
      updatedAt: nowMinus(18),
    },
    {
      id: DEMO_USERS.ADMIN.userId,
      name: DEMO_USERS.ADMIN.name,
      email: DEMO_USERS.ADMIN.email,
      phone: '9876543299',
      role: 'ADMIN',
      active: true,
      createdAt: nowMinus(10000),
      updatedAt: nowMinus(5),
    },
  ];

  const ordActive = 'd1a4c801-9999-4999-8999-999999999901';
  const ordReady = 'e2b5d902-9999-4999-8999-999999999902';
  const ordPlaced = 'c3c6ea03-9999-4999-8999-999999999903';
  const ordDelivered = 'a4d7fb04-9999-4999-8999-999999999904';

  const orders: OrderResponse[] = [
    {
      id: ordActive,
      status: 'PICKED_UP',
      total: 670,
      customer_id: DEMO_USERS.CUSTOMER.profileId!,
      restaurant_id: DEMO_RESTAURANTS[0].id,
      currency: 'INR',
      delivery_address: 'Flat 402, Emerald Heights, Kranti Chowk',
      delivery_latitude: 19.8884,
      delivery_longitude: 75.3318,
      assigned_rider_id: r1Id,
      assigned_at: nowMinus(11),
      items: [
        { id: 'i1', item_name: 'Paneer Tikka Pizza', quantity: 2, unit_price: 280, subtotal: 560 },
        { id: 'i2', item_name: 'Cold Coffee', quantity: 1, unit_price: 110, subtotal: 110 },
      ],
      created_at: nowMinus(24),
      updated_at: nowMinus(6),
    },
    {
      id: ordReady,
      status: 'READY',
      total: 470,
      customer_id: DEMO_USERS.CUSTOMER.profileId!,
      restaurant_id: DEMO_RESTAURANTS[0].id,
      currency: 'INR',
      delivery_address: '21, Bansilal Nagar, Station Road',
      delivery_latitude: 19.8665,
      delivery_longitude: 75.3198,
      assigned_rider_id: null,
      assigned_at: null,
      items: [
        { id: 'i3', item_name: 'Dal Makhani Bowl', quantity: 1, unit_price: 240, subtotal: 240 },
        { id: 'i4', item_name: 'Butter Garlic Naan', quantity: 2, unit_price: 65, subtotal: 130 },
        { id: 'i5', item_name: 'Cold Coffee', quantity: 1, unit_price: 100, subtotal: 100 },
      ],
      created_at: nowMinus(18),
      updated_at: nowMinus(3),
    },
    {
      id: ordPlaced,
      status: 'PLACED',
      total: 470,
      customer_id: DEMO_USERS.CUSTOMER.profileId!,
      restaurant_id: DEMO_RESTAURANTS[0].id,
      currency: 'INR',
      delivery_address: 'Plot 18, Nirala Bazar',
      delivery_latitude: 19.882,
      delivery_longitude: 75.3245,
      assigned_rider_id: null,
      assigned_at: null,
      items: [
        { id: 'i6', item_name: 'Hakka Veg Noodles', quantity: 1, unit_price: 210, subtotal: 210 },
        { id: 'i7', item_name: 'Crispy Chilli Paneer', quantity: 1, unit_price: 260, subtotal: 260 },
      ],
      created_at: nowMinus(4),
      updated_at: nowMinus(4),
    },
    {
      id: ordDelivered,
      status: 'DELIVERED',
      total: 390,
      customer_id: DEMO_USERS.CUSTOMER.profileId!,
      restaurant_id: DEMO_RESTAURANTS[1].id,
      currency: 'INR',
      delivery_address: 'Flat 402, Emerald Heights, Kranti Chowk',
      delivery_latitude: 19.8884,
      delivery_longitude: 75.3318,
      assigned_rider_id: r2Id,
      assigned_at: nowMinus(52),
      items: [
        { id: 'i8', item_name: 'Hakka Veg Noodles', quantity: 1, unit_price: 210, subtotal: 210 },
        { id: 'i9', item_name: 'Iced Lemon Tea', quantity: 2, unit_price: 90, subtotal: 180 },
      ],
      created_at: nowMinus(70),
      updated_at: nowMinus(36),
    },
  ];

  const payments: Record<string, PaymentResponse> = {
    [ordActive]: {
      id: 'pay-demo-1',
      order_id: ordActive,
      provider: 'MOCK',
      provider_payment_id: 'mock_demo_001',
      amount: 670,
      currency: 'INR',
      status: 'SUCCEEDED',
      created_at: nowMinus(24),
      updated_at: nowMinus(23),
      paid_at: nowMinus(23),
    },
    [ordReady]: {
      id: 'pay-demo-2',
      order_id: ordReady,
      provider: 'MOCK',
      provider_payment_id: 'mock_demo_002',
      amount: 470,
      currency: 'INR',
      status: 'SUCCEEDED',
      created_at: nowMinus(18),
      updated_at: nowMinus(17),
      paid_at: nowMinus(17),
    },
    [ordPlaced]: {
      id: 'pay-demo-3',
      order_id: ordPlaced,
      provider: 'MOCK',
      provider_payment_id: null,
      amount: 470,
      currency: 'INR',
      status: 'SUCCEEDED',
      created_at: nowMinus(4),
      updated_at: nowMinus(3),
      paid_at: nowMinus(3),
    },
    [ordDelivered]: {
      id: 'pay-demo-4',
      order_id: ordDelivered,
      provider: 'MOCK',
      provider_payment_id: 'mock_demo_004',
      amount: 390,
      currency: 'INR',
      status: 'SUCCEEDED',
      created_at: nowMinus(70),
      updated_at: nowMinus(69),
      paid_at: nowMinus(69),
    },
  };

  const histories: Record<string, OrderStatusHistoryResponse[]> = {
    [ordActive]: [
      { id: 'h1', order_id: ordActive, previous_status: null, new_status: 'PLACED', changed_by: DEMO_USERS.CUSTOMER.userId, reason: 'Order placed', created_at: nowMinus(24) },
      { id: 'h2', order_id: ordActive, previous_status: 'PLACED', new_status: 'ACCEPTED', changed_by: DEMO_USERS.RESTAURANT.userId, reason: 'Accepted by kitchen', created_at: nowMinus(22) },
      { id: 'h3', order_id: ordActive, previous_status: 'ACCEPTED', new_status: 'READY', changed_by: DEMO_USERS.RESTAURANT.userId, reason: 'Ready for pickup', created_at: nowMinus(12) },
      { id: 'h4', order_id: ordActive, previous_status: 'READY', new_status: 'PICKED_UP', changed_by: DEMO_USERS.RIDER.userId, reason: 'Rider picked up order', created_at: nowMinus(6) },
    ],
    [ordReady]: [
      { id: 'h5', order_id: ordReady, previous_status: null, new_status: 'PLACED', changed_by: DEMO_USERS.CUSTOMER.userId, reason: 'Order placed', created_at: nowMinus(18) },
      { id: 'h6', order_id: ordReady, previous_status: 'PLACED', new_status: 'ACCEPTED', changed_by: DEMO_USERS.RESTAURANT.userId, reason: 'Accepted by kitchen', created_at: nowMinus(16) },
      { id: 'h7', order_id: ordReady, previous_status: 'ACCEPTED', new_status: 'READY', changed_by: DEMO_USERS.RESTAURANT.userId, reason: 'Packed at counter', created_at: nowMinus(3) },
    ],
    [ordPlaced]: [
      { id: 'h8', order_id: ordPlaced, previous_status: null, new_status: 'PLACED', changed_by: DEMO_USERS.CUSTOMER.userId, reason: 'Order placed', created_at: nowMinus(4) },
    ],
    [ordDelivered]: [
      { id: 'h9', order_id: ordDelivered, previous_status: null, new_status: 'PLACED', changed_by: DEMO_USERS.CUSTOMER.userId, reason: 'Order placed', created_at: nowMinus(70) },
      { id: 'h10', order_id: ordDelivered, previous_status: 'PLACED', new_status: 'ACCEPTED', changed_by: DEMO_USERS.RESTAURANT.userId, reason: null, created_at: nowMinus(67) },
      { id: 'h11', order_id: ordDelivered, previous_status: 'ACCEPTED', new_status: 'READY', changed_by: DEMO_USERS.RESTAURANT.userId, reason: null, created_at: nowMinus(55) },
      { id: 'h12', order_id: ordDelivered, previous_status: 'READY', new_status: 'PICKED_UP', changed_by: '11111111-1111-4111-8111-111111111105', reason: null, created_at: nowMinus(49) },
      { id: 'h13', order_id: ordDelivered, previous_status: 'PICKED_UP', new_status: 'DELIVERED', changed_by: '11111111-1111-4111-8111-111111111105', reason: 'Delivered to door', created_at: nowMinus(36) },
    ],
  };

  const riders: Array<RiderProfileResponse & { lat: number; lng: number }> = [
    {
      riderId: r1Id,
      capacity: 2,
      assignedOrderCount: 1,
      availabilityStatus: 'AVAILABLE',
      operationallyAvailable: true,
      active: true,
      lastSeenAt: nowMinus(0.1),
      user: users[2],
      createdAt: users[2].createdAt,
      updatedAt: nowMinus(0.1),
      lat: 19.8812,
      lng: 75.3388,
    },
    {
      riderId: r2Id,
      capacity: 3,
      assignedOrderCount: 0,
      availabilityStatus: 'AVAILABLE',
      operationallyAvailable: true,
      active: true,
      lastSeenAt: nowMinus(0.3),
      user: users[3],
      createdAt: users[3].createdAt,
      updatedAt: nowMinus(0.3),
      lat: 19.8745,
      lng: 75.3512,
    },
    {
      riderId: r3Id,
      capacity: 2,
      assignedOrderCount: 0,
      availabilityStatus: 'OFFLINE',
      operationallyAvailable: false,
      active: true,
      lastSeenAt: nowMinus(18),
      user: users[4],
      createdAt: users[4].createdAt,
      updatedAt: nowMinus(18),
      lat: 19.8691,
      lng: 75.3292,
    },
  ];

  const offers: PendingRiderOfferDto[] = [
    {
      offer_id: '7a1b2c3d-7777-4777-8777-777777777701',
      order_id: ordReady,
      rider_id: r1Id,
      restaurant_id: DEMO_RESTAURANTS[0].id,
      restaurant_name: DEMO_RESTAURANTS[0].name,
      restaurant_latitude: DEMO_RESTAURANTS[0].latitude,
      restaurant_longitude: DEMO_RESTAURANTS[0].longitude,
      delivery_latitude: 19.8665,
      delivery_longitude: 75.3198,
      status: 'PENDING',
      attempt_number: 2,
      created_at: nowMinus(0.1),
      expires_at: nowPlus(120),
    },
  ];

  const dispatch: Record<string, AdminDispatchOrderResponse> = {
    [ordActive]: {
      workflow_id: 'dw-1',
      order_id: ordActive,
      order_status: 'PICKED_UP',
      workflow_status: 'ASSIGNED',
      assigned_rider_id: r1Id,
      current_attempt: 1,
      max_attempts: 10,
      next_retry_at: null,
      last_failure_reason: null,
      offers: [
        { offer_id: 'off-1', rider_id: r1Id, status: 'ACCEPTED', attempt_number: 1, created_at: nowMinus(12), expires_at: nowMinus(11.5), responded_at: nowMinus(11) },
      ],
      history: [
        { id: 'dh1', offer_id: null, rider_id: null, event_type: 'OUTBOX_CLAIMED', details: 'Worker claimed READY event', created_at: nowMinus(12) },
        { id: 'dh2', offer_id: 'off-1', rider_id: r1Id, event_type: 'OFFER_CREATED', details: 'Nearest rider at 0.7 km', created_at: nowMinus(12) },
        { id: 'dh3', offer_id: 'off-1', rider_id: r1Id, event_type: 'OFFER_ACCEPTED', details: 'Rider accepted atomically', created_at: nowMinus(11) },
      ],
    },
    [ordReady]: {
      workflow_id: 'dw-2',
      order_id: ordReady,
      order_status: 'READY',
      workflow_status: 'OFFERING',
      assigned_rider_id: null,
      current_attempt: 2,
      max_attempts: 10,
      next_retry_at: nowPlus(28),
      last_failure_reason: 'Previous offer expired after 30s timeout',
      offers: [
        { offer_id: 'off-old', rider_id: r3Id, status: 'EXPIRED', attempt_number: 1, created_at: nowMinus(2.5), expires_at: nowMinus(2), responded_at: null },
        { offer_id: offers[0].offer_id, rider_id: r1Id, status: 'PENDING', attempt_number: 2, created_at: offers[0].created_at, expires_at: offers[0].expires_at, responded_at: null },
      ],
      history: [
        { id: 'dh4', offer_id: 'off-old', rider_id: r3Id, event_type: 'OFFER_EXPIRED', details: '30s timeout reached', created_at: nowMinus(2) },
        { id: 'dh5', offer_id: offers[0].offer_id, rider_id: r1Id, event_type: 'OFFER_CREATED', details: 'Re-dispatched to next nearest rider', created_at: offers[0].created_at },
      ],
    },
  };

  return { orders, payments, histories, riders, offers, dispatch, users, seq: 100 };
}

let state: DemoState = createInitialState();
const listeners = new Set<() => void>();

function emit(): void {
  listeners.forEach((fn) => fn());
}

export function subscribeDemo(fn: () => void): () => void {
  listeners.add(fn);
  return () => listeners.delete(fn);
}

export function resetDemoState(): void {
  state = createInitialState();
  emit();
}

export const demoStore = {
  getOrders(): OrderResponse[] {
    return state.orders.map((o) => ({ ...o, items: [...o.items] }));
  },
  getOrder(orderId: string): OrderResponse | undefined {
    const found = state.orders.find((o) => o.id === orderId);
    return found ? { ...found, items: [...found.items] } : undefined;
  },
  getHistory(orderId: string): OrderStatusHistoryResponse[] {
    return [...(state.histories[orderId] ?? [])];
  },
  getPayment(orderId: string): PaymentResponse | undefined {
    return state.payments[orderId] ? { ...state.payments[orderId] } : undefined;
  },
  getRestaurants(): DemoRestaurant[] {
    return DEMO_RESTAURANTS;
  },
  getRestaurantById(id: string): DemoRestaurant | undefined {
    return DEMO_RESTAURANTS.find((r) => r.id === id);
  },
  getRiders(): Array<RiderProfileResponse & { lat: number; lng: number }> {
    return state.riders.map((r) => ({ ...r }));
  },
  getRider(riderId: string): (RiderProfileResponse & { lat: number; lng: number }) | undefined {
    const r = state.riders.find((item) => item.riderId === riderId);
    return r ? { ...r } : undefined;
  },
  getUsers(): UserResponse[] {
    return state.users.map((u) => ({ ...u }));
  },
  getOffersForRider(riderId: string): PendingRiderOfferDto[] {
    return state.offers.filter((o) => o.rider_id === riderId && o.status === 'PENDING');
  },
  getDispatch(orderId: string): AdminDispatchOrderResponse | undefined {
    return state.dispatch[orderId];
  },
  getNearbyRiders(lat: number, lng: number, radiusKm = 5): NearbyRiderCandidate[] {
    return state.riders
      .filter((r) => r.active && r.availabilityStatus === 'AVAILABLE')
      .map((r) => ({
        rider_id: r.riderId,
        user_id: r.user.id,
        rider_name: r.user.name,
        latitude: r.lat,
        longitude: r.lng,
        distance_km: Number(haversineKm(lat, lng, r.lat, r.lng).toFixed(2)),
        last_seen_at: r.lastSeenAt,
        capacity: r.capacity,
        assigned_order_count: r.assignedOrderCount,
        remaining_capacity: Math.max(0, r.capacity - r.assignedOrderCount),
        status: r.availabilityStatus,
      }))
      .filter((r) => r.distance_km <= radiusKm)
      .sort((a, b) => a.distance_km - b.distance_km);
  },

  createOrder(req: CreateOrderRequest): OrderResponse {
    const id = crypto.randomUUID();
    const now = new Date().toISOString();
    const items = req.items.map((it, idx) => ({
      id: `di-${++state.seq}-${idx}`,
      item_name: it.item_name,
      quantity: it.quantity,
      unit_price: it.unit_price,
      subtotal: Number((it.quantity * it.unit_price).toFixed(2)),
    }));
    const total = Number(items.reduce((acc, it) => acc + it.subtotal, 0).toFixed(2));
    const order: OrderResponse = {
      id,
      status: 'PLACED',
      total,
      customer_id: DEMO_USERS.CUSTOMER.profileId!,
      restaurant_id: req.restaurant_id,
      currency: req.currency ?? 'INR',
      delivery_address: req.delivery_address,
      delivery_latitude: req.delivery_latitude,
      delivery_longitude: req.delivery_longitude,
      assigned_rider_id: null,
      assigned_at: null,
      items,
      created_at: now,
      updated_at: now,
    };
    state.orders = [order, ...state.orders];
    state.histories[id] = [
      { id: `dh-${++state.seq}`, order_id: id, previous_status: null, new_status: 'PLACED', changed_by: DEMO_USERS.CUSTOMER.userId, reason: 'Order placed (Demo)', created_at: now },
    ];
    emit();
    return order;
  },

  initiateAndSettleDemoPayment(orderId: string): PaymentResponse {
    const order = state.orders.find((o) => o.id === orderId);
    if (!order) throw new Error('Order not found');
    const now = new Date().toISOString();
    const pay: PaymentResponse = {
      id: `pay-${++state.seq}`,
      order_id: orderId,
      provider: 'DEMO_MOCK',
      provider_payment_id: `demo_txn_${state.seq}`,
      amount: order.total,
      currency: order.currency,
      status: 'SUCCEEDED',
      created_at: now,
      updated_at: now,
      paid_at: now,
    };
    state.payments[orderId] = pay;
    emit();
    return pay;
  },

  transitionOrder(orderId: string, status: OrderStatus, actorId: string, reason?: string): OrderResponse {
    const order = state.orders.find((o) => o.id === orderId);
    if (!order) throw new Error('Order not found');
    const prev = order.status;
    const now = new Date().toISOString();
    order.status = status;
    order.updated_at = now;
    if (status === 'DELIVERED' || status === 'CANCELLED') {
      if (order.assigned_rider_id) {
        const rider = state.riders.find((r) => r.riderId === order.assigned_rider_id);
        if (rider && rider.assignedOrderCount > 0) {
          rider.assignedOrderCount -= 1;
        }
      }
    }
    state.histories[orderId] = [
      ...(state.histories[orderId] ?? []),
      { id: `h-${++state.seq}`, order_id: orderId, previous_status: prev, new_status: status, changed_by: actorId, reason: reason ?? null, created_at: now },
    ];
    if (status === 'READY' && !order.assigned_rider_id) {
      const rest = DEMO_RESTAURANTS.find((r) => r.id === order.restaurant_id) ?? DEMO_RESTAURANTS[0];
      const rider = state.riders.find((r) => r.riderId === DEMO_USERS.RIDER.profileId) ?? state.riders[0];
      const offerId = crypto.randomUUID();
      state.offers = [
        {
          offer_id: offerId,
          order_id: order.id,
          rider_id: rider.riderId,
          restaurant_id: rest.id,
          restaurant_name: rest.name,
          restaurant_latitude: rest.latitude,
          restaurant_longitude: rest.longitude,
          delivery_latitude: order.delivery_latitude,
          delivery_longitude: order.delivery_longitude,
          status: 'PENDING',
          attempt_number: 1,
          created_at: now,
          expires_at: nowPlus(30),
        },
        ...state.offers,
      ];
      state.dispatch[order.id] = {
        workflow_id: `dw-${++state.seq}`,
        order_id: order.id,
        order_status: 'READY',
        workflow_status: 'OFFERING',
        assigned_rider_id: null,
        current_attempt: 1,
        max_attempts: 10,
        next_retry_at: nowPlus(30),
        last_failure_reason: null,
        offers: [{ offer_id: offerId, rider_id: rider.riderId, status: 'PENDING', attempt_number: 1, created_at: now, expires_at: nowPlus(30), responded_at: null }],
        history: [{ id: `dh-${++state.seq}`, offer_id: offerId, rider_id: rider.riderId, event_type: 'OFFER_CREATED', details: 'Simulated async dispatch offer', created_at: now }],
      };
    }
    emit();
    return { ...order };
  },

  acceptOffer(riderId: string, offerId: string): void {
    const offer = state.offers.find((o) => o.offer_id === offerId && o.rider_id === riderId);
    if (!offer || offer.status !== 'PENDING') throw new Error('Offer is no longer actionable');
    if (new Date(offer.expires_at).getTime() <= Date.now()) {
      offer.status = 'EXPIRED';
      emit();
      throw new Error('Offer has expired');
    }
    const order = state.orders.find((o) => o.id === offer.order_id);
    const rider = state.riders.find((r) => r.riderId === riderId);
    if (!order || !rider) throw new Error('Order or rider missing');
    if (rider.assignedOrderCount >= rider.capacity) throw new Error('Rider capacity full');
    const now = new Date().toISOString();
    offer.status = 'ACCEPTED';
    order.assigned_rider_id = riderId;
    order.assigned_at = now;
    order.updated_at = now;
    rider.assignedOrderCount += 1;
    if (state.dispatch[order.id]) {
      state.dispatch[order.id].workflow_status = 'ASSIGNED';
      state.dispatch[order.id].assigned_rider_id = riderId;
      state.dispatch[order.id].offers = state.dispatch[order.id].offers.map((x) =>
        x.offer_id === offerId ? { ...x, status: 'ACCEPTED', responded_at: now } : x
      );
      state.dispatch[order.id].history.push({
        id: `dh-${++state.seq}`,
        offer_id: offerId,
        rider_id: riderId,
        event_type: 'OFFER_ACCEPTED',
        details: 'Accepted in Demo Mode',
        created_at: now,
      });
    }
    emit();
  },

  rejectOffer(riderId: string, offerId: string): void {
    const offer = state.offers.find((o) => o.offer_id === offerId && o.rider_id === riderId);
    if (!offer) return;
    offer.status = 'REJECTED';
    emit();
  },

  updateRiderAvailability(riderId: string, status: RiderAvailabilityStatus): RiderProfileResponse {
    const rider = state.riders.find((r) => r.riderId === riderId);
    if (!rider) throw new Error('Rider not found');
    rider.availabilityStatus = status;
    rider.operationallyAvailable = status === 'AVAILABLE';
    rider.updatedAt = new Date().toISOString();
    emit();
    return { ...rider };
  },

  updateRiderLocation(riderId: string, lat: number, lng: number): RiderLocationUpdateResponse {
    const rider = state.riders.find((r) => r.riderId === riderId);
    if (!rider) throw new Error('Rider not found');
    const now = new Date().toISOString();
    rider.lat = lat;
    rider.lng = lng;
    rider.lastSeenAt = now;
    rider.updatedAt = now;
    emit();
    return {
      rider_id: riderId,
      status: rider.availabilityStatus,
      location_updated: true,
      last_seen: now,
    };
  },

  toggleUserActive(userId: string, active: boolean): UserResponse {
    const user = state.users.find((u) => u.id === userId);
    if (!user) throw new Error('User not found');
    user.active = active;
    user.updatedAt = new Date().toISOString();
    emit();
    return { ...user };
  },

  askSupport(orderId: string, question: string): SupportAskResponse {
    const order = state.orders.find((o) => o.id === orderId);
    if (!order) throw new Error('Order not found');
    const rider = order.assigned_rider_id ? state.riders.find((r) => r.riderId === order.assigned_rider_id) : undefined;
    const dist = rider ? haversineKm(rider.lat, rider.lng, order.delivery_latitude, order.delivery_longitude) : null;
    const eta =
      dist !== null && (order.status === 'PICKED_UP' || order.status === 'READY')
        ? Math.max(2, Math.round((dist / 25) * 60 + (order.status === 'READY' ? 3 : 0)))
        : null;
    const lower = question.toLowerCase();
    const isDelay = lower.includes('late') || lower.includes('delay');

    let answer = `Your order is currently ${order.status}.`;
    if (order.status === 'PICKED_UP' && eta !== null) {
      answer = `Your order has been picked up by ${rider?.user.name ?? 'your rider'} and is about ${dist!.toFixed(2)} km away. Estimated arrival: ~${eta} min (Demo Mode).`;
    } else if (order.status === 'READY') {
      answer = `Your order is packed and ready at the restaurant while dispatch assigns the nearest eligible rider.`;
    } else if (order.status === 'DELIVERED') {
      answer = `This order has been marked DELIVERED.`;
    } else if (isDelay) {
      answer = 'Based on the demo timeline, no confirmed delay is detected for the current status.';
    }

    return {
      order_id: orderId,
      answer,
      intent: isDelay ? 'DELAY_REASON' : lower.includes('eta') || lower.includes('when') ? 'ETA_QUERY' : 'ORDER_LOCATION',
      order_status: order.status,
      eta_minutes: eta,
      eta_available: eta !== null,
      delay_classification: order.status === 'READY' ? 'DISPATCH_DELAY' : 'UNKNOWN',
      response_source: 'DEMO_MODE_MOCK',
      sources: ['order_lookup', 'rider_location', 'eta_calculation'],
      warnings: ['Simulated Demo Mode response (no backend call made).'],
    };
  },

  getDelayAnalysis(orderId: string): DelayAnalysisResponse {
    const order = state.orders.find((o) => o.id === orderId);
    const isReadyUnassigned = order?.status === 'READY' && !order.assigned_rider_id;
    return {
      order_id: orderId,
      classification: isReadyUnassigned ? 'DISPATCH_DELAY' : 'UNKNOWN',
      confidence: isReadyUnassigned ? 'MEDIUM' : 'HIGH',
      evidence: isReadyUnassigned
        ? ['Order has been READY while awaiting rider acceptance.', 'Offer attempt #1 expired after 30s timeout; re-offered to next nearest rider.']
        : ['All recorded status transitions fall within configured thresholds.'],
      limitations: ['Demo Mode mock evidence — connect to live backend for real timeline diagnostics.'],
      analyzed_at: new Date().toISOString(),
    };
  },
};
