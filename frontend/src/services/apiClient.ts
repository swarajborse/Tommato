import axios, { AxiosError, type AxiosInstance } from 'axios';
import type { ApiResponse } from '../types/api';
import { getStoredToken } from '../utils/storage';

// Leave empty in local dev so Vite's /api proxy handles requests without CORS.
export const API_BASE_URL = (import.meta.env.VITE_API_BASE_URL ?? '').replace(/\/+$/, '');

export class ApiRequestError extends Error {
  status: number;
  code: string;
  details: Array<{ field: string; message: string }>;

  constructor(
    message: string,
    status: number,
    code = 'REQUEST_FAILED',
    details: Array<{ field: string; message: string }> = []
  ) {
    super(message);
    this.name = 'ApiRequestError';
    this.status = status;
    this.code = code;
    this.details = details;
  }
}

let onUnauthorizedCallback: (() => void) | null = null;

export function setUnauthorizedHandler(cb: (() => void) | null): void {
  onUnauthorizedCallback = cb;
}

export const apiClient: AxiosInstance = axios.create({
  baseURL: API_BASE_URL,
  timeout: 20000,
  headers: {
    Accept: 'application/json',
    'Content-Type': 'application/json',
  },
});

apiClient.interceptors.request.use((config) => {
  const token = getStoredToken();
  if (token) {
    config.headers.Authorization = `Bearer ${token}`;
  }
  return config;
});

apiClient.interceptors.response.use(
  (response) => response,
  (error: AxiosError<ApiResponse<unknown>>) => {
    const status = error.response?.status ?? 0;
    const body = error.response?.data;
    const path = error.config?.url ?? '';

    if (status === 401 && !path.includes('/api/auth/login') && !path.includes('/api/auth/register')) {
      onUnauthorizedCallback?.();
    }

    if (body?.error) {
      const firstDetail = body.error.details?.[0]?.message;
      const msg = firstDetail ? `${body.error.message}: ${firstDetail}` : body.error.message;
      return Promise.reject(
        new ApiRequestError(msg, status, body.error.code, body.error.details ?? [])
      );
    }

    if (status === 0) {
      return Promise.reject(
        new ApiRequestError(
          'Unable to reach the backend API. Check VITE_API_BASE_URL / Vite proxy or switch to Demo Mode.',
          0,
          'NETWORK_ERROR'
        )
      );
    }

    return Promise.reject(
      new ApiRequestError(error.message || `Request failed with status ${status}`, status)
    );
  }
);

export function unwrapData<T>(payload: ApiResponse<T>): T {
  if (!payload.success || payload.data === undefined) {
    throw new ApiRequestError(
      payload.error?.message ?? 'Unexpected API response envelope',
      500,
      payload.error?.code ?? 'INVALID_ENVELOPE'
    );
  }
  return payload.data;
}
