import { apiClient } from './client.js';
import { path } from './path.js';

export async function listUsers({ firmId, branchId } = {}) {
  const { data } = await apiClient.get('/users', {
    params: { firmId: firmId ?? undefined, branchId: branchId ?? undefined },
  });
  return data;
}

export async function createUser(payload) {
  const { data } = await apiClient.post('/users', payload);
  return data;
}

/**
 * The switched-off accounts already on `email` that adding it to `realEstateFirmId` could bring
 * back: `[{ id, publicId, fullName, lastRole, lastBranchName, deactivatedAt }]`. Empty when an
 * active account holds the address (that one is simply added) or nobody earlier had it. Asked
 * before a create, so the creator can choose between reactivating one and onboarding someone new.
 */
export async function findEmailMatches(email, realEstateFirmId) {
  const { data } = await apiClient.post('/users/email-matches', {
    email,
    realEstateFirmId: realEstateFirmId ?? undefined,
  });
  return data;
}

export async function bulkCreateUsers(payload) {
  const { data } = await apiClient.post('/users/bulk', payload);
  return data;
}

// `firmId` names the reporting entity the user is being managed in — the row's own
// `realEstateFirmId`. Someone can belong to several, and role, branch and status are per entity.
// The server reads it for ROOT only; everyone else always manages within their own entity.
// `membershipId` names the seat — the row's own — for someone seated in several branches of it.
export async function updateUser(id, payload, firmId, membershipId) {
  const { data } = await apiClient.patch(path`/users/${id}`, payload, {
    params: { firmId: firmId ?? undefined, membershipId: membershipId ?? undefined },
  });
  return data;
}

export async function deleteUser(id, firmId, membershipId) {
  await apiClient.delete(path`/users/${id}`, {
    params: { firmId: firmId ?? undefined, membershipId: membershipId ?? undefined },
  });
}

export async function resetUserPassword(id, newPassword) {
  await apiClient.post(path`/users/${id}/reset-password`, { newPassword });
}

/* ---------- your own account ---------- */
// Separate from updateUser above, which is a manager acting on somebody else. These need no id:
// the server takes the subject from the session, so there is nothing here to get wrong.

/**
 * Changes your own display name. Returns the refreshed session (the same shape as `/auth/me`),
 * so callers can hand it straight to the auth context instead of re-fetching.
 */
export async function updateMyProfile(payload) {
  const { data } = await apiClient.patch('/users/me', payload);
  return data;
}

/**
 * Step 1 of changing your sign-in email: sends one code to the current address and one to the new.
 *
 * Nothing on the account moves until {@link verifyEmailChange} succeeds — the current address goes
 * on working, so abandoning this halfway costs nothing.
 */
export async function requestEmailChange(newEmail) {
  await apiClient.post('/users/me/email-change', { newEmail });
}

/**
 * Step 2: both codes. The one from the current address shows it is really you, not just someone at
 * your signed-in browser. Every other device is signed out. The new address itself is deliberately not sent — the server
 * reads it from the code it issued, so a code earned on one address can't move you to another.
 */
export async function verifyEmailChange(currentCode, code) {
  const { data } = await apiClient.post('/users/me/email-change/verify', { currentCode, code });
  return data;
}
