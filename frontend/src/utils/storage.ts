import type { Role } from '../types/api';

const TOKEN_KEY = 'tomato_live_jwt';
const USER_KEY = 'tomato_live_user';
const MODE_KEY = 'tomato_live_mode';
const TRACKED_PREFIX = 'tomato_live_tracked_orders_';

export interface StoredSessionUser {
  userId: string;
  name: string;
  email: string;
  role: Role;
  profileId?: string;
}

// Store JWT in sessionStorage (cleared automatically on tab/browser close;
// never written to localStorage, cookies without HttpOnly, or console logs).
export function getStoredToken(): string | null {
  try {
    return window.sessionStorage.getItem(TOKEN_KEY);
  } catch {
    return null;
  }
}

export function setStoredToken(token: string | null): void {
  try {
    if (token) {
      window.sessionStorage.setItem(TOKEN_KEY, token);
    } else {
      window.sessionStorage.removeItem(TOKEN_KEY);
    }
  } catch {
    // ignore storage errors in restricted contexts
  }
}

export function getStoredUser(): StoredSessionUser | null {
  try {
    const raw = window.sessionStorage.getItem(USER_KEY);
    return raw ? (JSON.parse(raw) as StoredSessionUser) : null;
  } catch {
    return null;
  }
}

export function setStoredUser(user: StoredSessionUser | null): void {
  try {
    if (user) {
      window.sessionStorage.setItem(USER_KEY, JSON.stringify(user));
    } else {
      window.sessionStorage.removeItem(USER_KEY);
    }
  } catch {
    // ignore
  }
}

export function getStoredMode(): 'live' | 'demo' | null {
  try {
    const val = window.sessionStorage.getItem(MODE_KEY);
    return val === 'demo' || val === 'live' ? val : null;
  } catch {
    return null;
  }
}

export function setStoredMode(mode: 'live' | 'demo'): void {
  try {
    window.sessionStorage.setItem(MODE_KEY, mode);
  } catch {
    // ignore
  }
}

export function getTrackedOrderIds(scope: string): string[] {
  try {
    const raw = window.localStorage.getItem(`${TRACKED_PREFIX}${scope}`);
    const parsed = raw ? (JSON.parse(raw) as unknown) : [];
    return Array.isArray(parsed) ? parsed.filter((x): x is string => typeof x === 'string') : [];
  } catch {
    return [];
  }
}

export function saveTrackedOrderIds(scope: string, ids: string[]): void {
  try {
    window.localStorage.setItem(`${TRACKED_PREFIX}${scope}`, JSON.stringify(ids.slice(0, 50)));
  } catch {
    // ignore
  }
}
