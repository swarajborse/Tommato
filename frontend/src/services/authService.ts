import type {
  ApiResponse,
  AuthResponse,
  CustomerProfileResponse,
  LoginRequest,
  RegisterRequest,
  RestaurantProfileResponse,
  RiderProfileResponse,
  Role,
  UserResponse,
} from '../types/api';
import { apiClient, unwrapData } from './apiClient';

export const authService = {
  async login(payload: LoginRequest): Promise<AuthResponse> {
    const res = await apiClient.post<ApiResponse<AuthResponse>>('/api/auth/login', payload);
    return unwrapData(res.data);
  },

  async register(payload: RegisterRequest): Promise<UserResponse> {
    const res = await apiClient.post<ApiResponse<UserResponse>>('/api/auth/register', payload);
    return unwrapData(res.data);
  },

  async me(): Promise<UserResponse> {
    const res = await apiClient.get<ApiResponse<UserResponse>>('/api/auth/me');
    return unwrapData(res.data);
  },

  async getCustomerProfile(): Promise<CustomerProfileResponse> {
    const res = await apiClient.get<ApiResponse<CustomerProfileResponse>>('/api/customers/me');
    return unwrapData(res.data);
  },

  async getRestaurantProfile(): Promise<RestaurantProfileResponse> {
    const res = await apiClient.get<ApiResponse<RestaurantProfileResponse>>('/api/restaurants/me');
    return unwrapData(res.data);
  },

  async getRiderProfile(): Promise<RiderProfileResponse> {
    const res = await apiClient.get<ApiResponse<RiderProfileResponse>>('/api/riders/me');
    return unwrapData(res.data);
  },

  async resolveProfileId(role: Role): Promise<string | undefined> {
    if (role === 'CUSTOMER') {
      const profile = await this.getCustomerProfile();
      return profile.customerId;
    }
    if (role === 'RESTAURANT') {
      const profile = await this.getRestaurantProfile();
      return profile.restaurantId;
    }
    if (role === 'RIDER') {
      const profile = await this.getRiderProfile();
      return profile.riderId;
    }
    return undefined;
  },
};
