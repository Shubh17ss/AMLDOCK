import { apiClient } from './client.js';

// Both routes: step 1 answers with a challenge that step 2 must send back with the emailed code. A
// code only works for the request that asked for it, so nobody else can use up its attempts.

// --- Email + OTP login (all roles except ROOT) ---
/** @returns {Promise<string>} the challenge for {@link verifyOtp} */
export async function requestOtp(email) {
  const { data } = await apiClient.post('/auth/otp/request', { email });
  return data?.challenge;
}

export async function verifyOtp(email, code, challenge) {
  const { data } = await apiClient.post('/auth/otp/verify', { email, code, challenge });
  return data;
}

// --- ROOT password + OTP login (dedicated route) ---
/** @returns {Promise<string>} the challenge for {@link adminVerify} */
export async function adminLogin(email, password) {
  const { data } = await apiClient.post('/auth/admin/login', { email, password });
  return data?.challenge;
}

export async function adminVerify(email, code, challenge) {
  const { data } = await apiClient.post('/auth/admin/verify', { email, code, challenge });
  return data;
}

export async function logout() {
  await apiClient.post('/auth/logout');
}

/**
 * Moves this browser's session into another reporting entity the user belongs to. The server
 * re-issues the cookies, so every request after this is authorised as a member of that entity.
 */
export async function switchEntity(membershipId) {
  const { data } = await apiClient.post('/auth/switch-entity', { membershipId });
  return data;
}

export async function fetchMe() {
  const { data } = await apiClient.get('/auth/me');
  return data;
}

export async function changePassword(currentPassword, newPassword) {
  await apiClient.post('/users/me/change-password', { currentPassword, newPassword });
}
