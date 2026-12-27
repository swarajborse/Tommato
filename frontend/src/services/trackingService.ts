import { API_BASE_URL, ApiRequestError } from './apiClient';
import { getStoredToken } from '../utils/storage';
import type { ApiResponse } from '../types/api';

export interface SseMessage {
  id?: string;
  event: string;
  data: string;
}

export interface StreamHandlers {
  onOpen?: () => void;
  onEvent: (message: SseMessage) => void;
  onError: (err: Error) => void;
  onClose?: () => void;
}

/**
 * Authenticated SSE client using fetch() + ReadableStream.
 * Standard browser EventSource cannot attach Authorization Bearer headers,
 * and sending JWTs via URL query parameters is avoided for security.
 */
export async function connectOrderTrackingStream(
  orderId: string,
  lastEventId: string | null,
  signal: AbortSignal,
  handlers: StreamHandlers
): Promise<void> {
  const token = getStoredToken();
  const headers: Record<string, string> = {
    Accept: 'text/event-stream',
    'Cache-Control': 'no-cache',
  };
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }
  if (lastEventId) {
    headers['Last-Event-ID'] = lastEventId;
  }

  const url = `${API_BASE_URL}/api/orders/${encodeURIComponent(orderId)}/track`;

  let response: Response;
  try {
    response = await fetch(url, {
      method: 'GET',
      headers,
      signal,
    });
  } catch (err) {
    if (signal.aborted) return;
    handlers.onError(err instanceof Error ? err : new Error('Failed to open tracking stream'));
    return;
  }

  if (!response.ok) {
    let message = `Tracking stream failed (${response.status})`;
    let code = 'STREAM_ERROR';
    try {
      const json = (await response.json()) as ApiResponse<unknown>;
      if (json.error?.message) {
        message = json.error.message;
        code = json.error.code;
      }
    } catch {
      // ignore non-JSON body
    }
    handlers.onError(new ApiRequestError(message, response.status, code));
    return;
  }

  if (!response.body) {
    handlers.onError(new Error('Streaming response body is unavailable in this browser.'));
    return;
  }

  handlers.onOpen?.();

  const reader = response.body.getReader();
  const decoder = new TextDecoder('utf-8');
  let buffer = '';

  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done || signal.aborted) break;

      buffer += decoder.decode(value, { stream: true });
      const blocks = buffer.split(/\r?\n\r?\n/);
      buffer = blocks.pop() ?? '';

      for (const block of blocks) {
        if (!block.trim() || block.startsWith(':')) continue;
        let eventName = 'message';
        let eventId: string | undefined;
        const dataLines: string[] = [];

        for (const rawLine of block.split(/\r?\n/)) {
          if (rawLine.startsWith(':')) continue;
          const idx = rawLine.indexOf(':');
          const field = idx === -1 ? rawLine : rawLine.slice(0, idx);
          let val = idx === -1 ? '' : rawLine.slice(idx + 1);
          if (val.startsWith(' ')) val = val.slice(1);

          if (field === 'event') eventName = val;
          else if (field === 'id') eventId = val;
          else if (field === 'data') dataLines.push(val);
        }

        if (dataLines.length > 0) {
          handlers.onEvent({
            id: eventId,
            event: eventName,
            data: dataLines.join('\n'),
          });
        }
      }
    }
  } catch (err) {
    if (!signal.aborted) {
      handlers.onError(err instanceof Error ? err : new Error('SSE stream disconnected'));
    }
  } finally {
    try {
      reader.releaseLock();
    } catch {
      // ignore
    }
    if (!signal.aborted) {
      handlers.onClose?.();
    }
  }
}
