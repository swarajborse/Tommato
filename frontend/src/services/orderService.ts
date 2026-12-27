import type {
  ApiResponse,
  CreateOrderRequest,
  OrderResponse,
  OrderStatusHistoryResponse,
  PaymentResponse,
  UpdateOrderStatusRequest,
} from '../types/api';
import { apiClient, unwrapData } from './apiClient';

export const orderService = {
  async createOrder(payload: CreateOrderRequest, idempotencyKey: string): Promise<OrderResponse> {
    const res = await apiClient.post<ApiResponse<OrderResponse>>('/api/orders', payload, {
      headers: {
        'Idempotency-Key': idempotencyKey,
      },
    });
    return unwrapData(res.data);
  },

  async getOrder(orderId: string): Promise<OrderResponse> {
    const res = await apiClient.get<ApiResponse<OrderResponse>>(`/api/orders/${encodeURIComponent(orderId)}`);
    return unwrapData(res.data);
  },

  async getOrderHistory(orderId: string): Promise<OrderStatusHistoryResponse[]> {
    const res = await apiClient.get<ApiResponse<OrderStatusHistoryResponse[]>>(
      `/api/orders/${encodeURIComponent(orderId)}/history`
    );
    return unwrapData(res.data);
  },

  async updateStatus(orderId: string, payload: UpdateOrderStatusRequest): Promise<OrderResponse> {
    const res = await apiClient.post<ApiResponse<OrderResponse>>(
      `/api/orders/${encodeURIComponent(orderId)}/status`,
      payload
    );
    return unwrapData(res.data);
  },

  async initiatePayment(orderId: string): Promise<PaymentResponse> {
    const res = await apiClient.post<ApiResponse<PaymentResponse>>('/api/payments/initiate', {
      order_id: orderId,
    });
    return unwrapData(res.data);
  },

  async getPaymentForOrder(orderId: string): Promise<PaymentResponse> {
    const res = await apiClient.get<ApiResponse<PaymentResponse>>(
      `/api/payments/orders/${encodeURIComponent(orderId)}`
    );
    return unwrapData(res.data);
  },
};
