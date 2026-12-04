import axios from 'axios';

export const apiClient = axios.create({
  baseURL: import.meta.env.VITE_API_BASE || '/api',
  withCredentials: true,
  headers: { 'Content-Type': 'application/json', 'ngrok-skip-browser-warning': 'true' },
});

const PRE_AUTH_PATHS = ['/auth/login', '/auth/refresh', '/auth/otp/', '/auth/admin/'];

let refreshPromise = null;
let onUnauthorized = null;

export function setOnUnauthorized(handler) {
  onUnauthorized = handler;
}

apiClient.interceptors.response.use(
  (response) => response,
  async (error) => {
    const original = error.config;
    if (!error.response || original?._retry) {
      return Promise.reject(error);
    }
    const url = original.url || '';
    // Sign-in endpoints answer 401 for a wrong password or code. That is not an expired session,
    // so it must reach the page as-is rather than set off a refresh that fails for want of a token.
    const isPreAuth = PRE_AUTH_PATHS.some((p) => url.includes(p));
    if (error.response.status === 401 && !isPreAuth) {
      original._retry = true;
      try {
        if (!refreshPromise) {
          refreshPromise = apiClient.post('/auth/refresh').finally(() => { refreshPromise = null; });
        }
        await refreshPromise;
        return apiClient(original);
      } catch (refreshErr) {
        if (onUnauthorized) onUnauthorized();
        return Promise.reject(refreshErr);
      }
    }
    return Promise.reject(error);
  },
);
