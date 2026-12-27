// Exact TypeScript mirrors of com.tomato.* backend DTOs and ApiResponse<T> envelope.

export type Role = 'CUSTOMER' | 'RESTAURANT' | 'RIDER' | 'ADMIN';

export type OrderStatus =
  | 'PLACED'
  | 'ACCEPTED'
  | 'READY'
  | 'PICKED_UP'
  | 'DELIVERED'
  | 'CANCELLED';

export type PaymentStatus = 'PENDING' | 'SUCCEEDED' | 'FAILED';

export type RiderAvailabilityStatus = 'AVAILABLE' | 'BUSY' | 'OFFLINE';

export type DispatchOfferStatus =
  | 'PENDING'
  | 'ACCEPTED'
  | 'REJECTED'
  | 'EXPIRED'
  | 'CANCELLED';

export type DispatchWorkflowStatus =
  | 'PENDING'
  | 'OFFERING'
  | 'ASSIGNED'
  | 'EXHAUSTED'
  | 'CANCELLED';

export type DispatchHistoryEventType = string;

export type DelayClassification =
  | 'RESTAURANT_PREPARATION_DELAY'
  | 'DISPATCH_DELAY'
  | 'RIDER_UNAVAILABLE'
  | 'RIDER_ACCEPTANCE_DELAY'
  | 'RIDER_LOCATION_STALE'
  | 'DELIVERY_TRAVEL_DELAY'
  | 'UNKNOWN';

export type DelayConfidence = 'HIGH' | 'MEDIUM' | 'LOW' | string;

export type SupportIntent =
  | 'ORDER_STATUS'
  | 'ORDER_LOCATION'
  | 'ETA_QUERY'
  | 'DELAY_REASON'
  | 'UNKNOWN'
  | string;

export interface FieldErrorDetail {
  field: string;
  message: string;
}

export interface ApiError {
  code: string;
  message: string;
  details: FieldErrorDetail[];
  timestamp: string;
  path?: string;
}

export interface ApiResponse<T> {
  success: boolean;
  data?: T;
  error?: ApiError;
  timestamp?: string;
}

export interface UserResponse {
  id: string;
  name: string;
  email: string;
  phone: string | null;
  role: Role;
  active: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface AuthResponse {
  accessToken: string;
  tokenType: string;
  expiresIn: number;
  expiresAt: string;
  userId: string;
  name: string;
  email: string;
  role: Role;
}

export interface LoginRequest {
  email: string;
  password: string;
}

export interface RegisterRequest {
  name: string;
  email: string;
  password: string;
  phone: string;
  role: Exclude<Role, 'ADMIN'>;
  restaurantName?: string;
  address?: string;
  latitude?: number;
  longitude?: number;
  capacity?: number;
}

export interface CustomerProfileResponse {
  customerId: string;
  user: UserResponse;
  createdAt: string;
}

export interface RestaurantProfileResponse {
  restaurantId: string;
  restaurantName: string;
  address: string | null;
  latitude: number | null;
  longitude: number | null;
  active: boolean;
  owner: UserResponse;
  createdAt: string;
}

export interface RiderProfileResponse {
  riderId: string;
  capacity: number;
  assignedOrderCount: number;
  availabilityStatus: RiderAvailabilityStatus;
  operationallyAvailable: boolean;
  active: boolean;
  lastSeenAt: string | null;
  user: UserResponse;
  createdAt: string;
  updatedAt: string;
}

export interface CreateOrderItemRequest {
  item_name: string;
  quantity: number;
  unit_price: number;
}

export interface CreateOrderRequest {
  restaurant_id: string;
  items: CreateOrderItemRequest[];
  delivery_address: string;
  delivery_latitude: number;
  delivery_longitude: number;
  currency?: string;
}

export interface OrderItemResponse {
  id: string;
  item_name: string;
  quantity: number;
  unit_price: number;
  subtotal: number;
}

export interface OrderResponse {
  id: string;
  status: OrderStatus;
  total: number;
  customer_id: string;
  restaurant_id: string;
  currency: string;
  delivery_address: string;
  delivery_latitude: number;
  delivery_longitude: number;
  assigned_rider_id: string | null;
  assigned_at: string | null;
  items: OrderItemResponse[];
  created_at: string;
  updated_at: string;
}

export interface OrderStatusHistoryResponse {
  id: string;
  order_id: string;
  previous_status: OrderStatus | null;
  new_status: OrderStatus;
  changed_by: string | null;
  reason: string | null;
  created_at: string;
}

export interface UpdateOrderStatusRequest {
  status: OrderStatus;
  reason?: string;
}

export interface PaymentResponse {
  id: string;
  order_id: string;
  provider: string;
  provider_payment_id: string | null;
  amount: number;
  currency: string;
  status: PaymentStatus;
  created_at: string;
  updated_at: string;
  paid_at: string | null;
}

export interface RiderLocationUpdateRequest {
  lat: number;
  lng: number;
  accuracy?: number;
  timestamp?: string;
}

export interface RiderLocationUpdateResponse {
  rider_id: string;
  status: RiderAvailabilityStatus;
  location_updated: boolean;
  last_seen: string;
}

export interface PendingRiderOfferDto {
  offer_id: string;
  order_id: string;
  rider_id: string;
  restaurant_id: string;
  restaurant_name: string;
  restaurant_latitude: number | null;
  restaurant_longitude: number | null;
  delivery_latitude: number | null;
  delivery_longitude: number | null;
  status: DispatchOfferStatus;
  attempt_number: number;
  created_at: string;
  expires_at: string;
}

export interface RiderOffersResponse {
  offers: PendingRiderOfferDto[];
}

export interface RiderOfferActionResponse {
  offer_id: string;
  order_id: string;
  rider_id: string;
  status: DispatchOfferStatus;
  order_status: OrderStatus;
  responded_at: string;
}

export interface NearbyRiderCandidate {
  rider_id: string;
  user_id: string;
  rider_name: string;
  latitude: number;
  longitude: number;
  distance_km: number;
  last_seen_at: string | null;
  capacity: number;
  assigned_order_count: number;
  remaining_capacity: number;
  status: RiderAvailabilityStatus;
}

export interface RiderLocationSnapshot {
  riderId: string;
  latitude: number;
  longitude: number;
  lastSeenAt: string | null;
  status: RiderAvailabilityStatus;
  online: boolean;
}

export interface RiderEligibilityResult {
  riderId: string;
  eligible: boolean;
  status: RiderAvailabilityStatus;
  capacity: number;
  assignedOrderCount: number;
  remainingCapacity: number;
  online: boolean;
  lastSeenAt: string | null;
  reason: string | null;
}

export interface AdminDispatchOrderResponse {
  workflow_id: string;
  order_id: string;
  order_status: OrderStatus;
  workflow_status: DispatchWorkflowStatus;
  assigned_rider_id: string | null;
  current_attempt: number;
  max_attempts: number;
  next_retry_at: string | null;
  last_failure_reason: string | null;
  offers: Array<{
    offer_id: string;
    rider_id: string;
    status: DispatchOfferStatus;
    attempt_number: number;
    created_at: string;
    expires_at: string;
    responded_at: string | null;
  }>;
  history: Array<{
    id: string;
    offer_id: string | null;
    rider_id: string | null;
    event_type: DispatchHistoryEventType;
    details: string | null;
    created_at: string;
  }>;
}

export interface DelayAnalysisResponse {
  order_id: string;
  classification: DelayClassification;
  confidence: DelayConfidence;
  evidence: string[];
  limitations: string[];
  analyzed_at: string;
}

export interface SupportAskResponse {
  order_id: string;
  answer: string;
  intent: SupportIntent;
  order_status: OrderStatus;
  eta_minutes: number | null;
  eta_available: boolean;
  delay_classification: DelayClassification | null;
  response_source: string;
  sources: string[];
  warnings: string[];
}

export interface TrackedRiderDto {
  id: string;
  lat: number | null;
  lng: number | null;
  location_available: boolean;
  location_updated_at: string | null;
}

export interface TrackingEtaDto {
  available: boolean;
  minutes: number | null;
  distance_km: number | null;
  is_estimate: boolean;
  calculated_at: string | null;
  reason: string | null;
}

export interface TrackingSnapshotResponse {
  event_id: string;
  sequence: number;
  order_id: string;
  order_status: OrderStatus;
  rider: TrackedRiderDto | null;
  eta: TrackingEtaDto | null;
  recovery_mode?: string;
  timestamp: string;
}

export interface RiderLocationTrackingPayload {
  event_id: string;
  sequence: number;
  order_id: string;
  rider_id: string;
  lat: number;
  lng: number;
  location_updated_at: string;
}

export interface EtaUpdateTrackingPayload {
  event_id: string;
  sequence: number;
  order_id: string;
  eta_minutes: number | null;
  available: boolean;
  distance_km: number | null;
  is_estimate: boolean;
  calculated_at: string;
  reason: string | null;
}

export interface OrderStatusTrackingPayload {
  event_id: string;
  sequence: number;
  order_id: string;
  status: OrderStatus;
  reason?: string | null;
  timestamp: string;
}

export interface RiderAssignedTrackingPayload {
  event_id: string;
  sequence: number;
  order_id: string;
  rider_id: string;
  assigned_at: string;
  eta?: TrackingEtaDto | null;
  timestamp: string;
}

export interface TrackingEventEntry {
  id: string;
  event: string;
  timestamp: string;
  summary: string;
}
