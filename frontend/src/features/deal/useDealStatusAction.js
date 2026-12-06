import { useMutation, useQueryClient } from '@tanstack/react-query';
import {
  closeDeal, holdDeal, reopenDeal, resumeDeal, revertDeal, submitDealForReview,
  uncloseDeal, verifyDeal,
} from '../../api/deals.js';
import { useToast } from '../../components/ToastProvider.jsx';

/** What each move is called once it has happened, and how loudly to say it. */
const SAID = {
  submit:   { message: 'Marked ready for review', severity: 'success' },
  verify:   { message: 'Deal verified', severity: 'success' },
  hold:     { message: 'Deal put on hold', severity: 'warning' },
  resume:   { message: 'Back in review', severity: 'success' },
  revert:   { message: 'Moved back to New', severity: 'warning' },
  close:    { message: 'Deal closed', severity: 'success' },
  reopen:   { message: 'Reopened for changes — the signed-off version is saved', severity: 'warning' },
  unclose:  { message: 'Reopened from closed — close it again to record the new figures', severity: 'warning' },
};

/**
 * Every status change a deal can be put through, from wherever it is asked for.
 *
 * <p>One mutation for all eight verbs: they only ever differ in which endpoint they hit, so
 * `DealStatusDialog` picks a row out of `STATUS_TRANSITIONS` and this reads the row's `action`.
 * Callers pass the status the deal is leaving as `from`, so a revert out of VERIFIED can say that
 * the signed-off version is kept.
 *
 * <p>A hook rather than code on the review screen, because the deals register now offers the
 * same dialog from a row menu. A second copy of the switch would be a second thing to remember:
 * `unclose` was added to it when closing became reversible, and a copy made before that would
 * still be missing it today.
 *
 * <p>`onDone(transition)` is the one thing that differs between the two callers. The review
 * screen navigates back to the list after verifying or sending back, because both end that
 * reviewer's involvement; a row menu is already on the list and stays where it is.
 *
 * <p>A failure still rejects the promise, so the dialog that asked shows it inline where the
 * click was. `onFailed` is for a caller that also keeps a banner of its own.
 *
 * @param dealId   the deal being moved
 * @param onDone   called after a successful move, with the transition that was applied
 * @param onFailed called with a human-readable message when the move is refused
 */
export function useDealStatusAction(dealId, { onDone, onFailed } = {}) {
  const qc = useQueryClient();
  const { showToast } = useToast();

  return useMutation({
    mutationFn: ({ transition, reason }) => {
      switch (transition.action) {
        case 'submit': return submitDealForReview(dealId);
        case 'hold':   return holdDeal(dealId, reason);
        case 'resume': return resumeDeal(dealId, reason);
        case 'verify': return verifyDeal(dealId, reason);
        case 'revert': return revertDeal(dealId, reason);
        case 'close':  return closeDeal(dealId, transition.sale);
        case 'reopen': return reopenDeal(dealId, reason);
        case 'unclose': return uncloseDeal(dealId, reason);
        default:       throw new Error(`Unknown status move: ${transition.action}`);
      }
    },
    onSuccess: (_, vars) => {
      // One prefix, every deals query. This used to name four keys and still missed
      // ['deals','list'] — the register's — so acting on a deal left the list you came from
      // showing the old status. TanStack matches key prefixes, so the root covers the detail,
      // the queues and the register at once.
      qc.invalidateQueries({ queryKey: ['deals'] });
      qc.invalidateQueries({ queryKey: ['dealNotes', dealId] });
      // Verifying writes a version, and reopening or reverting a verified deal stamps one, so the
      // menu is stale after any of them. Named unconditionally rather than per action: working out
      // which is exactly the sort of thing that goes wrong later.
      qc.invalidateQueries({ queryKey: ['dealVersions', dealId] });
      // The Transaction Monitoring tab and the close dialog both read this, and closing is
      // exactly when it changes.
      qc.invalidateQueries({ queryKey: ['dealSale', dealId] });

      const leftSignOff = vars.transition.action === 'revert' && vars.from === 'VERIFIED';
      showToast(leftSignOff
        ? { message: 'Moved back to New — the signed-off version is saved', severity: 'warning' }
        : SAID[vars.transition.action]);

      onDone?.(vars.transition);
    },
    onError: (e) => onFailed?.(e.response?.data?.message || 'Could not update the status'),
  });
}
