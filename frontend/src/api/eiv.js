import { apiClient } from './client.js';
import { path } from './path.js';

/**
 * Remote identity checks of one owner, done by that person on their own phone. The server collects
 * the result in the background; the client only makes links and reads what came back.
 *
 * @returns {Promise<{ enabled: boolean, canCreateLink: boolean, latest: object|null, history: object[] }>}
 */
export async function getEiv(dealId, nodeId) {
  const { data } = await apiClient.get(path`/deals/${dealId}/ownership/nodes/${nodeId}/eiv`);
  return data;
}

/** Makes a one-hour link. Any earlier link for this owner stops working. Returns the refreshed view. */
export async function createEivLink(dealId, nodeId) {
  const { data } = await apiClient.post(path`/deals/${dealId}/ownership/nodes/${nodeId}/eiv/link`);
  return data;
}

/**
 * Emails one link to the person it was made for. Each link can be emailed once, and the address is
 * saved on the person's record. Returns the refreshed view.
 */
export async function emailEivLink(dealId, nodeId, checkId, email) {
  const { data } = await apiClient.post(
    path`/deals/${dealId}/ownership/nodes/${nodeId}/eiv/${checkId}/email`, { email },
  );
  return data;
}
