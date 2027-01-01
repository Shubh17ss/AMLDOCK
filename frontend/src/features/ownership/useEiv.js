import { useEffect, useRef } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { createEivLink, emailEivLink, getEiv } from '../../api/eiv.js';

const eivKey = (dealId, nodeId) => ['eiv', dealId, nodeId];

/**
 * One owner's remote identity checks. Polls while a link is out, and not otherwise. When a result
 * lands, the deal's documents and structure are refreshed too: the report is filed as a document,
 * and it clears a verification that never saw it.
 */
export function useEivView(dealId, nodeId, { enabled = true } = {}) {
  const qc = useQueryClient();
  const q = useQuery({
    queryKey: eivKey(dealId, nodeId),
    queryFn: () => getEiv(dealId, nodeId),
    enabled: Boolean(enabled && dealId && nodeId),
    refetchInterval: (query) => (query.state.data?.latest?.status === 'PENDING' ? 5000 : false),
  });

  const latest = q.data?.latest;
  const waitingFor = useRef(null);
  useEffect(() => {
    if (!latest) return;
    if (latest.status === 'COMPLETED' && waitingFor.current === latest.id) {
      qc.invalidateQueries({ queryKey: ['documents'] });
      qc.invalidateQueries({ queryKey: ['ownership', dealId] });
    }
    waitingFor.current = latest.status === 'PENDING' ? latest.id : null;
  }, [latest, dealId, qc]);
  return q;
}

export function useCreateEivLink(dealId, nodeId) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: () => createEivLink(dealId, nodeId),
    onSuccess: (view) => qc.setQueryData(eivKey(dealId, nodeId), view),
  });
}

export function useEmailEivLink(dealId, nodeId) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ checkId, email }) => emailEivLink(dealId, nodeId, checkId, email),
    onSuccess: (view) => {
      qc.setQueryData(eivKey(dealId, nodeId), view);
      qc.invalidateQueries({ queryKey: ['individuals'] });
      qc.invalidateQueries({ queryKey: ['verificationTrail'] });
      // Waited for: the address was saved on the person, and a Details form opened on the old
      // structure would put the previous one back.
      return qc.invalidateQueries({ queryKey: ['ownership', dealId] });
    },
  });
}
