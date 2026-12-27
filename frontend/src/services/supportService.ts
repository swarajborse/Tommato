import type { ApiResponse, SupportAskResponse } from '../types/api';
import { apiClient, unwrapData } from './apiClient';

export const supportService = {
  async ask(orderId: string, question: string): Promise<SupportAskResponse> {
    const res = await apiClient.post<ApiResponse<SupportAskResponse>>('/api/support/ask', {
      order_id: orderId,
      question,
    });
    return unwrapData(res.data);
  },
};
