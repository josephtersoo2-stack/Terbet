export const API_BASE_URL = (
  import.meta.env.VITE_API_BASE_URL || 'https://api.tersoo.name.ng/terbet-api/v1'
).replace(/\/+$/, '');

export const API_ORIGIN = (() => {
  try {
    return new URL(API_BASE_URL).origin;
  } catch {
    return 'https://api.tersoo.name.ng';
  }
})();

const ACCESS_KEY = 'terbet_admin_access';
const REFRESH_KEY = 'terbet_admin_refresh';

type UnauthorizedListener = () => void;
const unauthorizedListeners = new Set<UnauthorizedListener>();

export function onUnauthorized(listener: UnauthorizedListener): () => void {
  unauthorizedListeners.add(listener);
  return () => unauthorizedListeners.delete(listener);
}

export function getAccessToken(): string | null {
  return localStorage.getItem(ACCESS_KEY);
}

export function getRefreshToken(): string | null {
  return localStorage.getItem(REFRESH_KEY);
}

export function setAuthTokens(access: string, refresh?: string): void {
  localStorage.setItem(ACCESS_KEY, access);
  if (refresh) {
    localStorage.setItem(REFRESH_KEY, refresh);
  }
}

export function clearAuthTokens(): void {
  localStorage.removeItem(ACCESS_KEY);
  localStorage.removeItem(REFRESH_KEY);
}

export class ApiError extends Error {
  status: number;
  code?: string;

  constructor(message: string, status: number, code?: string) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
  }
}

let refreshPromise: Promise<string | null> | null = null;

async function refreshAccessToken(): Promise<string | null> {
  const refresh = getRefreshToken();
  if (!refresh) return null;

  if (!refreshPromise) {
    refreshPromise = (async () => {
      try {
        const res = await fetch(`${API_BASE_URL}/auth/refresh/`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ refresh }),
        });
        if (!res.ok) {
          clearAuthTokens();
          unauthorizedListeners.forEach((fn) => fn());
          return null;
        }
        const data = (await res.json()) as { access?: string; refresh?: string };
        if (!data.access) return null;
        setAuthTokens(data.access, data.refresh);
        return data.access;
      } catch {
        return null;
      } finally {
        refreshPromise = null;
      }
    })();
  }
  return refreshPromise;
}

export async function apiRequest<T>(
  path: string,
  options: RequestInit & { skipAuth?: boolean } = {}
): Promise<T> {
  const { skipAuth = false, headers, ...rest } = options;
  const fullUrl = path.startsWith('http')
    ? path
    : `${API_BASE_URL}${path.startsWith('/') ? path : `/${path}`}`;

  const buildHeaders = (token: string | null): HeadersInit => ({
    'Content-Type': 'application/json',
    ...(token && !skipAuth ? { Authorization: `Bearer ${token}` } : {}),
    ...(headers || {}),
  });

  let token = getAccessToken();
  let res = await fetch(fullUrl, {
    ...rest,
    headers: buildHeaders(token),
  });

  if (res.status === 401 && !skipAuth && getRefreshToken()) {
    const nextToken = await refreshAccessToken();
    if (nextToken) {
      res = await fetch(fullUrl, {
        ...rest,
        headers: buildHeaders(nextToken),
      });
    }
  }

  if (!res.ok) {
    let detail = `Request failed (${res.status})`;
    let code: string | undefined;
    try {
      const body = (await res.json()) as { detail?: string; code?: string };
      if (body.detail) detail = body.detail;
      if (body.code) code = body.code;
    } catch {
      // Ignore non-JSON error body
    }
    if (res.status === 401 && !skipAuth) {
      clearAuthTokens();
      unauthorizedListeners.forEach((fn) => fn());
    }
    throw new ApiError(detail, res.status, code);
  }

  if (res.status === 204) {
    return undefined as T;
  }
  return (await res.json()) as T;
}

export async function apiDownloadBlob(
  pathOrUrl: string,
  fallbackFilename: string
): Promise<void> {
  const fullUrl = pathOrUrl.startsWith('http')
    ? pathOrUrl
    : pathOrUrl.startsWith('/terbet-api/')
      ? `${API_ORIGIN}${pathOrUrl}`
      : `${API_BASE_URL}${pathOrUrl.startsWith('/') ? pathOrUrl : `/${pathOrUrl}`}`;

  let token = getAccessToken();
  let res = await fetch(fullUrl, {
    headers: token ? { Authorization: `Bearer ${token}` } : {},
  });

  if (res.status === 401 && getRefreshToken()) {
    token = await refreshAccessToken();
    if (token) {
      res = await fetch(fullUrl, {
        headers: { Authorization: `Bearer ${token}` },
      });
    }
  }

  if (!res.ok) {
    throw new ApiError(`Download failed (${res.status})`, res.status);
  }

  const blob = await res.blob();
  const objectUrl = URL.createObjectURL(blob);
  const anchor = document.createElement('a');
  anchor.href = objectUrl;
  anchor.download = fallbackFilename;
  document.body.appendChild(anchor);
  anchor.click();
  anchor.remove();
  URL.revokeObjectURL(objectUrl);
}
