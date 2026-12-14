import { createContext, useContext, useEffect, useState, type ReactNode } from 'react';
import { ApiError, api, liveUpdates } from './api.ts';
import { listenForCaptures, tellAppSignedIn, tellAppSignedOut, unregisterDevice } from './device.ts';
import { clearOfflineData } from './offline.ts';
import { ACTION_FEATURE, FEATURE_DEFAULTS, effectiveFeatures, type Action, type FeatureKey, type FeatureSwitches, type Role } from '../../../shared/domain.ts';

export interface User {
  id: number;
  name: string;
  email: string;
  phone: string | null;
  role: Role;
  must_change_password: number;
  two_factor: boolean;
  project_ids: number[];
  permissions: Action[];
}

interface SessionData {
  user: User | null;
  demoMode: boolean;
  whatsappLive: boolean;
  telephonyLive: boolean;
  aiEnabled: boolean;
  mustSetupTwoFactor: boolean;
  features: FeatureSwitches;
  /** Screenshot protection, set by an admin in Settings, Security. */
  screen: { block: boolean; watermark: boolean };
  /** Whether call sync and recording upload apply to this person (the Android app's call sync screens). */
  callSync?: CallSyncInfo;
}

export interface CallSyncInfo {
  applies: boolean;
  reason: string;
  recordings_enabled: boolean;
  recordings_for_me: boolean;
  recordings_reason: string;
}

interface Session extends SessionData {
  loading: boolean;
  refresh: () => Promise<void>;
  logout: () => Promise<void>;
  can: (action: Action) => boolean;
  /** Whether the administrator has switched this feature on for the company. */
  on: (feature: FeatureKey) => boolean;
}

const Ctx = createContext<Session>(null as unknown as Session);
export const useAuth = () => useContext(Ctx);

const EMPTY: SessionData = {
  user: null, demoMode: false, whatsappLive: false, telephonyLive: false, aiEnabled: false, mustSetupTwoFactor: false, features: FEATURE_DEFAULTS,
  screen: { block: true, watermark: false },
};

export function AuthProvider({ children }: { children: ReactNode }) {
  const [state, setState] = useState({ ...EMPTY, loading: true });

  const refresh = async () => {
    try {
      const data = await api.get('/auth/me');
      setState({ ...EMPTY, ...data, loading: false });
      // In the Android app, follow the admin's screenshot switch. The app starts blocked and stays blocked unless told otherwise.
      window.ArchstoneApp?.setScreenProtection?.(data.screen?.block !== false);
      if (data.user) {
        listenForCaptures();
        // Android app 1.6+: its own alerts, follow-up reminders and permission screens follow who is signed in.
        tellAppSignedIn({ id: data.user.id, role: data.user.role, permissions: data.user.permissions, callSync: data.callSync, features: data.features, screen: data.screen });
      }
    } catch (e) {
      if (e instanceof ApiError && e.status === 401) {
        setState((s) => ({ ...s, user: null, loading: false }));
        // The session ended (expired, or signed out elsewhere): the Android app 1.6+ stops this person's alerts too.
        tellAppSignedOut();
      }
      else setState((s) => ({ ...s, loading: false }));
    }
  };

  useEffect(() => {
    void refresh();
  }, []);

  const logout = async () => {
    tellAppSignedOut(); // The app's own alerts and reminders stop at once (Android app 1.6+).
    try {
      await unregisterDevice(); // Alerts must not follow a shared phone to the next person.
      await api.post('/auth/logout');
    } finally {
      // Once more now the sign-in cookie is gone (or the request failed), so a check the app started meanwhile with the
      // old cookie cannot bring this person's alerts back.
      tellAppSignedOut();
    }
    await clearOfflineData(); // Customer data must not stay on a shared device.
    setState((s) => ({ ...s, user: null }));
  };

  // When an admin changes Settings → Features, everyone's menu follows at once.
  useEffect(() => {
    const handler = (e: Event) => { if ((e as CustomEvent).detail === 'features') void refresh(); };
    liveUpdates.addEventListener('change', handler);
    return () => liveUpdates.removeEventListener('change', handler);
  }, []);

  const on = (feature: FeatureKey) => Boolean(effectiveFeatures({ ...FEATURE_DEFAULTS, ...state.features })[feature]);
  // A permission that belongs to a switched-off part counts as not granted, so its buttons hide everywhere.
  const can = (action: Action) => {
    const feature = ACTION_FEATURE[action];
    return Boolean(state.user?.permissions?.includes(action)) && (!feature || on(feature));
  };
  // The AI assistant switch also hides every AI button that checks aiEnabled.
  return <Ctx.Provider value={{ ...state, aiEnabled: state.aiEnabled && on('ai'), refresh, logout, can, on }}>{children}</Ctx.Provider>;
}
