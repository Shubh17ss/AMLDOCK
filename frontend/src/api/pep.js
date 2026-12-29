import { apiClient } from './client.js';
import { path } from './path.js';

/**
 * PEP screening of one owner (OpenSanctions). The server runs every screen in the background; the
 * client only reads the result, asks for a run, or clears a failed one.
 *
 * `versionNo` asks for the one result that verified version of the deal kept.
 *
 * @returns {Promise<{ enabled: boolean, individual: boolean, missingFields: string[],
 *   latest: object|null, history: object[], resultRemoved: boolean }>} `resultRemoved`: an
 *   older version whose result was deleted with the owner; not the same as never screened.
 */
export async function getPep(dealId, nodeId, versionNo = null) {
  const { data } = await apiClient.get(path`/deals/${dealId}/ownership/nodes/${nodeId}/pep`,
    versionNo == null ? undefined : { params: { version: versionNo } });
  return data;
}

/** Queues a screen now. Reviewer roles only. Returns the refreshed view. */
export async function runPep(dealId, nodeId) {
  const { data } = await apiClient.post(path`/deals/${dealId}/ownership/nodes/${nodeId}/pep/run`);
  return data;
}

/** Marks the latest failed screen as passed, with the reviewer's reason. Returns the refreshed view. */
export async function overridePep(dealId, nodeId, checkId, note) {
  const { data } = await apiClient.post(
    path`/deals/${dealId}/ownership/nodes/${nodeId}/pep/${checkId}/override`, { note },
  );
  return data;
}

/** The full OpenSanctions record behind one of this owner's matches (cached on the server). */
export async function getPepEntity(dealId, nodeId, entityId) {
  const { data } = await apiClient.get(
    path`/deals/${dealId}/ownership/nodes/${nodeId}/pep/entities/${entityId}`,
  );
  return data;
}
