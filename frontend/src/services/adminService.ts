import type {
  AdminDispatchOrderResponse,
  ApiResponse,
  DelayAnalysisResponse,
  NearbyRiderCandidate,
  RiderEligibilityResult,
  RiderLocationSnapshot,
  UserResponse,
} from '../types/api';
import { apiClient, unwrapData } from './apiClient';

export const adminService = {
  async listUsers(): Promise<UserResponse[]> {
    const res = await apiClient.get<ApiResponse<UserResponse[]>>('/api/admin/users');
    return unwrapData(res.data);
  },

  async setUserActive(userId: string, active: boolean): Promise<UserResponse> {
    const res = await apiClient.patch<ApiResponse<UserResponse>>(
      `/api/admin/users/${encodeURIComponent(userId)}/active`,
      { active }
    );
    return unwrapData(res.data);
  },

  async findNearbyRiders(params: {
    lat: number;
    lng: number;
    radiusKm?: number;
    limit?: number;
  }): Promise<NearbyRiderCandidate[]> {
    const res = await apiClient.get<ApiResponse<NearbyRiderCandidate[]>>('/api/admin/riders/nearby', {
      params,
    });
    return unwrapData(res.data);
  },

  async getRiderLocation(riderId: string): Promise<RiderLocationSnapshot> {
    const res = await apiClient.get<ApiResponse<RiderLocationSnapshot>>(
      `/api/admin/riders/${encodeURIComponent(riderId)}/location`
    );
    return unwrapData(res.data);
  },

  async getRiderEligibility(riderId: string): Promise<RiderEligibilityResult> {
    const res = await apiClient.get<ApiResponse<RiderEligibilityResult>>(
      `/api/admin/riders/${encodeURIComponent(riderId)}/eligibility`
    );
    return unwrapData(res.data);
  },

  async getOrderDispatch(orderId: string): Promise<AdminDispatchOrderResponse> {
    const res = await apiClient.get<ApiResponse<AdminDispatchOrderResponse>>(
      `/api/admin/dispatch/orders/${encodeURIComponent(orderId)}`
    );
    return unwrapData(res.data);
  },

  async getDelayAnalysis(orderId: string): Promise<DelayAnalysisResponse> {
    const res = await apiClient.get<ApiResponse<DelayAnalysisResponse>>(
      `/api/admin/orders/${encodeURIComponent(orderId)}/delay-analysis`
    );
    return unwrapData(res.data);
  },
};
