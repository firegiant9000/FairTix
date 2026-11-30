import { refreshSession } from '../api/client';

const API_BASE = process.env.REACT_APP_API_URL || '';

const getMe = () => fetch(API_BASE + '/auth/me', {
  method: 'GET',
  credentials: 'include',
});

const isUnauthenticated = (response) => response.status === 401 || response.status === 403;

/**
 * Fetches the current user from /auth/me using the HTTP-only cookie.
 * Returns { userId, email, role } or null if not authenticated.
 *
 * The access cookie lasts 15 minutes and the refresh cookie much longer, so on a
 * page load after the access cookie expires this refreshes once and retries,
 * instead of showing a signed-in user as signed out. It deliberately doesn't use
 * the api client: a failed refresh here just means a signed-out visitor, not an
 * expired session, so it must not fire auth:session-expired.
 */
export async function fetchCurrentUser() {
  try {
    let response = await getMe();
    if (isUnauthenticated(response)) {
      const refreshed = await refreshSession();
      if (!refreshed.ok) return null;
      response = await getMe();
    }
    if (!response.ok) return null;
    return await response.json();
  } catch {
    return null;
  }
}
