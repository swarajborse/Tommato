import type {
  ApiResponse,
  RiderAvailabilityStatus,
  RiderLocationUpdateRequest,
  RiderLocationUpdateResponse,
  RiderOfferActionResponse,
  RiderOffersResponse,
  RiderProfileResponse,
} from '../types/api';
import { apiClient, unwrapData } from './apiClient';

export const riderService = {
  async getMyProfile(): Promise<RiderProfileResponse> {
    const res = await apiClient.get<ApiResponse<RiderProfileResponse>>('/api/riders/me');
    return unwrapData(res.data);
  },

  async updateAvailability(status: RiderAvailabilityStatus): Promise<RiderProfileResponse> {
    const res = await apiClient.patch<ApiResponse<RiderProfileResponse>>('/api/riders/me/availability', {
      status,
    });
    return unwrapData(res.data);
  },

  async updateCapacity(capacity: number): Promise<RiderProfileResponse> {
    const res = await apiClient.put<ApiResponse<RiderProfileResponse>>('/api/riders/me', {
      capacity,
    });
    return unwrapData(res.data);
  },

  async updateLocation(
    riderId: string,
    payload: RiderLocationUpdateRequest
  ): Promise<RiderLocationUpdateResponse> {
    const res = await apiClient.post<ApiResponse<RiderLocationUpdateResponse>>(
      `/api/riders/${encodeURIComponent(riderId)}/location`,
      payload
    );
    return unwrapData(res.data);
  },

  async getOffers(riderId: string): Promise<RiderOffersResponse> {
    const res = await apiClient.get<ApiResponse<RiderOffersResponse>>(
      `/api/riders/${encodeURIComponent(riderId)}/offers`
    );
    return unwrapData(res.data);
  },

  async acceptOffer(riderId: string, offerId: string): Promise<RiderOfferActionResponse> {
    const res = await apiClient.post<ApiResponse<RiderOfferActionResponse>>(
      `/api/riders/${encodeURIComponent(riderId)}/offers/${encodeURIComponent(offerId)}/accept`
    );
    return unwrapData(res.data);
  },

  async rejectOffer(riderId: string, offerId: string): Promise<RiderOfferActionResponse> {
    const res = await apiClient.post<ApiResponse<RiderOfferActionResponse>>(
      `/api/riders/${encodeURIComponent(riderId)}/offers/${encodeURIComponent(offerId)}/reject`
    );
    return unwrapData(res.data);
  },
};
