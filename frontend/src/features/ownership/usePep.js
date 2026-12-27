import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { getPep, overridePep, runPep } from '../../api/pep.js';

export const pepKey = (dealId, nodeId) => ['pep', dealId, nodeId];

/** Whether a screen is still waiting or running, so the view should keep asking. */
export function pepInFlight(view) {
  const s = view?.latest?.status;
  return s === 'PENDING' || s === 'IN_PROGRESS';
}

/**
 * One owner's PEP view. Polls every few seconds while a screen is in flight, and not otherwise:
 * a settled result does not change until the owner's details do, and saving those invalidates this.
 * With `versionNo`, the result that version kept, which never changes and is never polled.
 */
export function usePepView(dealId, nodeId, { enabled = true, versionNo = null } = {}) {
  return useQuery({
    queryKey: versionNo == null ? pepKey(dealId, nodeId) : [...pepKey(dealId, nodeId), 'version', versionNo],
    queryFn: () => getPep(dealId, nodeId, versionNo),
    enabled: Boolean(enabled && dealId && nodeId),
    refetchInterval: (query) => (versionNo == null && pepInFlight(query.state.data) ? 2500 : false),
  });
}

export function useRunPep(dealId, nodeId) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: () => runPep(dealId, nodeId),
    onSuccess: (view) => qc.setQueryData(pepKey(dealId, nodeId), view),
  });
}

export function useOverridePep(dealId, nodeId) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ checkId, note }) => overridePep(dealId, nodeId, checkId, note),
    onSuccess: (view) => qc.setQueryData(pepKey(dealId, nodeId), view),
  });
}
