import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { authService } from '../services/authService';
import { setUnauthorizedHandler } from '../services/apiClient';
import { DEMO_USERS } from '../services/demoStore';
import type { RegisterRequest, Role } from '../types/api';
import {
  getStoredMode,
  getStoredToken,
  getStoredUser,
  setStoredMode,
  setStoredToken,
  setStoredUser,
  type StoredSessionUser,
} from '../utils/storage';

interface AuthContextValue {
  user: StoredSessionUser | null;
  token: string | null;
  isDemo: boolean;
  isAuthenticated: boolean;
  initializing: boolean;
  login: (email: string, password: string) => Promise<StoredSessionUser>;
  register: (payload: RegisterRequest) => Promise<void>;
  enterDemoMode: (role: Role) => StoredSessionUser;
  switchDemoRole: (role: Role) => void;
  setMode: (mode: 'live' | 'demo') => void;
  logout: () => void;
  refreshProfile: () => Promise<void>;
}

const AuthContext = createContext<AuthContextValue | null>(null);

const envDefaultDemo = import.meta.env.VITE_DEMO_MODE === 'true';

export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<StoredSessionUser | null>(() => getStoredUser());
  const [token, setToken] = useState<string | null>(() => getStoredToken());
  const [isDemo, setIsDemo] = useState<boolean>(() => {
    const stored = getStoredMode();
    if (stored) return stored === 'demo';
    return envDefaultDemo;
  });
  const [initializing, setInitializing] = useState<boolean>(() => {
    const t = getStoredToken();
    return Boolean(t && getStoredMode() !== 'demo');
  });

  const logout = useCallback(() => {
    setStoredToken(null);
    setStoredUser(null);
    setToken(null);
    setUser(null);
  }, []);

  useEffect(() => {
    setUnauthorizedHandler(() => {
      if (!isDemo) {
        logout();
      }
    });
    return () => setUnauthorizedHandler(null);
  }, [isDemo, logout]);

  const refreshProfile = useCallback(async () => {
    if (isDemo || !getStoredToken()) return;
    const me = await authService.me();
    let profileId: string | undefined;
    try {
      profileId = await authService.resolveProfileId(me.role);
    } catch {
      profileId = undefined;
    }
    const next: StoredSessionUser = {
      userId: me.id,
      name: me.name,
      email: me.email,
      role: me.role,
      profileId,
    };
    setUser(next);
    setStoredUser(next);
  }, [isDemo]);

  useEffect(() => {
    if (!initializing) return;
    let active = true;
    (async () => {
      try {
        await refreshProfile();
      } catch {
        if (active) logout();
      } finally {
        if (active) setInitializing(false);
      }
    })();
    return () => {
      active = false;
    };
  }, [initializing, refreshProfile, logout]);

  const login = useCallback(async (email: string, password: string): Promise<StoredSessionUser> => {
    setIsDemo(false);
    setStoredMode('live');
    const auth = await authService.login({ email: email.trim(), password });
    setStoredToken(auth.accessToken);
    setToken(auth.accessToken);

    let profileId: string | undefined;
    try {
      profileId = await authService.resolveProfileId(auth.role);
    } catch {
      profileId = undefined;
    }

    const sessionUser: StoredSessionUser = {
      userId: auth.userId,
      name: auth.name,
      email: auth.email,
      role: auth.role,
      profileId,
    };
    setUser(sessionUser);
    setStoredUser(sessionUser);
    return sessionUser;
  }, []);

  const register = useCallback(async (payload: RegisterRequest): Promise<void> => {
    setIsDemo(false);
    setStoredMode('live');
    await authService.register(payload);
  }, []);

  const enterDemoMode = useCallback((role: Role): StoredSessionUser => {
    setStoredToken(null);
    setToken(null);
    setIsDemo(true);
    setStoredMode('demo');
    const demoUser = { ...DEMO_USERS[role] };
    setUser(demoUser);
    setStoredUser(demoUser);
    return demoUser;
  }, []);

  const switchDemoRole = useCallback((role: Role) => {
    const demoUser = { ...DEMO_USERS[role] };
    setUser(demoUser);
    setStoredUser(demoUser);
  }, []);

  const setMode = useCallback(
    (mode: 'live' | 'demo') => {
      setIsDemo(mode === 'demo');
      setStoredMode(mode);
      if (mode === 'live') {
        logout();
      }
    },
    [logout]
  );

  const value = useMemo<AuthContextValue>(
    () => ({
      user,
      token,
      isDemo,
      isAuthenticated: Boolean(user && (isDemo || token)),
      initializing,
      login,
      register,
      enterDemoMode,
      switchDemoRole,
      setMode,
      logout,
      refreshProfile,
    }),
    [user, token, isDemo, initializing, login, register, enterDemoMode, switchDemoRole, setMode, logout, refreshProfile]
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthContextValue {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error('useAuth must be used inside AuthProvider');
  return ctx;
}
