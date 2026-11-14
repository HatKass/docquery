import { InjectionToken, inject } from '@angular/core';
import { UserManager, UserManagerSettings, WebStorageStateStore } from 'oidc-client-ts';

export interface AuthConfig {
  /** Keycloak realm URL (the OIDC issuer). */
  authority: string;
  clientId: string;
  scope: string;
  /** Sign-in hint on the home page, e.g. "member, viewer (password demo123)"; empty hides it. */
  demoAccounts: string;
}

/**
 * Local defaults match compose.yaml and infra/keycloak/realm/docquery-realm.json. Deployed builds get
 * their values at runtime from /config.json (served by the frontend container from its environment,
 * see frontend/Caddyfile), so one image works on any domain.
 */
export const DEFAULT_AUTH_CONFIG: AuthConfig = {
  authority: 'http://localhost:8180/realms/docquery',
  clientId: 'docquery-frontend',
  scope: 'openid profile email',
  demoAccounts: 'owner, member, viewer (password demo123)',
};

export const AUTH_CONFIG = new InjectionToken<AuthConfig>('AUTH_CONFIG', {
  providedIn: 'root',
  factory: () => DEFAULT_AUTH_CONFIG,
});

export function userManagerSettings(config: AuthConfig, origin: string): UserManagerSettings {
  return {
    authority: config.authority,
    client_id: config.clientId,
    scope: config.scope,
    // Authorization code flow; oidc-client-ts always uses PKCE (S256), which the realm enforces.
    response_type: 'code',
    redirect_uri: `${origin}/auth/callback`,
    post_logout_redirect_uri: `${origin}/`,
    // Renews the access token shortly before it expires, using the refresh token.
    automaticSilentRenew: true,
    // Tokens live in sessionStorage: they survive a reload but not closing the tab,
    // and are never sent automatically like cookies (so no CSRF exposure).
    userStore: new WebStorageStateStore({ store: window.sessionStorage }),
  };
}

/** The oidc-client-ts UserManager, behind a token so tests can replace it with a fake. */
export const USER_MANAGER = new InjectionToken<UserManager>('USER_MANAGER', {
  providedIn: 'root',
  factory: () => new UserManager(userManagerSettings(inject(AUTH_CONFIG), window.location.origin)),
});

/**
 * Reads /config.json (deployments) and falls back to the local defaults when it is missing, as under
 * `ng serve`. Only known string fields are taken over.
 */
export async function loadAuthConfig(fetcher: typeof fetch = fetch): Promise<AuthConfig> {
  try {
    const response = await fetcher('/config.json', { cache: 'no-store' });
    if (!response.ok || !(response.headers.get('content-type') ?? '').includes('json')) {
      return DEFAULT_AUTH_CONFIG;
    }
    const runtime = (await response.json()) as Partial<Record<keyof AuthConfig, unknown>>;
    const pick = (key: keyof AuthConfig) =>
      typeof runtime[key] === 'string' && runtime[key] ? (runtime[key] as string) : DEFAULT_AUTH_CONFIG[key];
    return {
      authority: pick('authority'),
      clientId: pick('clientId'),
      scope: pick('scope'),
      // May be deliberately empty (a private installation has no demo accounts).
      demoAccounts:
        typeof runtime.demoAccounts === 'string' ? runtime.demoAccounts : DEFAULT_AUTH_CONFIG.demoAccounts,
    };
  } catch {
    return DEFAULT_AUTH_CONFIG;
  }
}
