// The deal lifecycle, as the frontend needs to know it.
//
// Keep in sync with DealStatus and DealLifecycleService.RULES in the backend
// (backend/src/main/java/nz/amldock/deal/). The server is authoritative and rejects anything
// these predicates let through — they exist only to decide which buttons render.
//
//                 ┌──────────reopen──────────┐
//                 ▼                          │
//   NEW ──submit──▶ REVIEW ──verify──▶ VERIFIED ──close──▶ CLOSED
//                                          ▲                │
//                                          └─────unclose────┘
//    ▲                │
//    │                └──hold──▶ ON_HOLD
//    └──────revert────┴──────────────┘
//
// There is no staging status between the broker and compliance: submitting hands the deal
// straight to review. There is no rejected state either — a deal that cannot pass sits in
// ON_HOLD, or goes back to NEW for the broker to fix. ON_HOLD's only exit is back to NEW.
//
// Reopening is the newest edge and the only one that runs backwards from a sign-off. It is safe
// because verifying writes a *version* first: what was signed off is a copy, so the live deal can
// move without rewriting it. See DealVersion on the backend.

import { tokens } from '../theme/theme.js';
import { isDealAuthor } from '../auth/roles.js';

export const DEAL_STATUSES = ['NEW', 'REVIEW', 'ON_HOLD', 'VERIFIED', 'CLOSED'];

/**
 * Status filter options, in lifecycle order with the all-statuses sentinel last.
 *
 * New comes first because it is where work starts and where a reviewer opening the list is most
 * often headed; All sits at the end as the widening escape hatch rather than the default view.
 */
export const DEAL_STATUS_FILTERS = [...DEAL_STATUSES, 'ALL'];

/**
 * Status → presentation. One map; there were three.
 *
 * The colour tokens are GENERIC semantic colours shared with ~25 unrelated screens (training
 * pages, document registers, RiskRatingChip, VoiceRecorderField). Their names are historical
 * and must not be renamed to match these statuses — only this mapping changes.
 *
 *   chip → MUI Chip `color`        dot → raw colour for pills and dashboard tiles
 */
export const DEAL_STATUS_META = {
  NEW:      { label: 'New',       chip: 'default', dot: tokens.draft },
  REVIEW:   { label: 'In review', chip: 'warning', dot: tokens.review },
  ON_HOLD:  { label: 'On hold',   chip: 'error',   dot: tokens.rejected },
  VERIFIED: { label: 'Verified',  chip: 'success', dot: tokens.approved },
  CLOSED:   { label: 'Closed',    chip: 'info',    dot: tokens.muted },
};

export const dealStatusLabel = (s) =>
  (s === 'ALL' ? 'All' : DEAL_STATUS_META[s]?.label ?? s ?? '—');
export const dealStatusColor = (s) => DEAL_STATUS_META[s]?.chip ?? 'default';
export const dealStatusDot = (s) => (s === 'ALL' ? tokens.muted : DEAL_STATUS_META[s]?.dot ?? tokens.muted);

/* ---------- lifecycle predicates ---------- */

/** Content may only be changed while the deal is NEW. */
export const isEditable = (s) => s === 'NEW';

/**
 * Whether this role may change a deal's content in this status.
 *
 * Mirrors `DealLifecycleService.canEditContent`. The broker who authored it edits while it
 * is still theirs (NEW); a firm-level reviewer edits throughout the states where the deal
 * sits with compliance, because that is when they are working on it. VERIFIED and CLOSED
 * carry a sign-off and are closed to both — revert or override first.
 */
const REVIEWER_EDITABLE = ['NEW', 'REVIEW', 'ON_HOLD'];

export const canEditContent = (status, role) =>
  (role === 'AML_COMPLIANCE_OFFICER' || role === 'AML_SUPPORT_OFFICER' || role === 'SENIOR_MANAGER')
    ? REVIEWER_EDITABLE.includes(status)
    : isEditable(status);

/**
 * Whether this role may add documents to a deal in this status.
 *
 * Mirrors `DealLifecycleService.canUploadDocuments`. Wider than canEditContent: the broker adds
 * evidence while the deal is NEW; branch staff (admin, sales manager) and firm-level reviewers add
 * it through NEW, REVIEW and ON_HOLD. Nobody adds to a VERIFIED or CLOSED deal.
 */
export const canUploadDocuments = (status, role) => {
  if (role === 'AGENT' || role === 'AGENT_PA') return isEditable(status);
  if (['ADMIN', 'SALES_MANAGER', 'AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER', 'SENIOR_MANAGER'].includes(role)) {
    return REVIEWER_EDITABLE.includes(status);
  }
  return false;
};

/**
 * The client's side of a deal — the one its compliance checks are about: the vendor's on a sale,
 * the purchaser's on a purchase. A deal with no type predates purchasers and is a sale.
 *
 * Mirrors `StructureSide.subjectOf`.
 */
export const clientSideOf = (transactionType) =>
  (transactionType === 'PURCHASE' ? 'PURCHASER' : 'VENDOR');

/** Who the client is, for a list: 'Vendor' on a sale, 'Purchaser' on a purchase. */
export const clientRoleLabel = (transactionType) =>
  (clientSideOf(transactionType) === 'PURCHASER' ? 'Purchaser' : 'Vendor');

/** The other party's side: the purchaser's on a sale, the vendor's on a purchase. */
export const counterpartySideOf = (transactionType) =>
  (clientSideOf(transactionType) === 'VENDOR' ? 'PURCHASER' : 'VENDOR');

/**
 * Whether the counterparty's side of the structure is open on a deal in this state: only once it
 * has closed as completed, and only while it stays there. Who may write is the same as for the
 * client's side; this is the status half alone.
 *
 * Mirrors `DealLifecycleService.canEditCounterparty`.
 */
export const isCounterpartyOpen = (status, propertySold) =>
  status === 'CLOSED' && propertySold === true;

/**
 * Every status change a reviewer can make, as a table.
 *
 * <p>Mirrors `DealLifecycleService.RULES`, `noteRequired` included — that is the server's own
 * column, and the Update status dialog reads it to decide whether to ask for a reason. Submit was
 * once absent, on the grounds that it belonged to the broker's create form rather than to a list a
 * reviewer picks from. That stopped being true when a reviewer's NEW deals started opening on the
 * review screen instead of in the form: without this row the deal has nowhere to go, and a
 * compliance officer gets no Update status button at all.
 *
 * <p>The table says where a deal may go, not who may take it there. DealReviewScreen gates the
 * whole dialog on `isDealReviewer`, and the broker's own Submit is section 5 of their form. Drop
 * that role gate on the grounds that "the table already knows" and a broker gets a second submit
 * path beside the wizard's — one that skips the section validation the wizard runs first.
 */
export const STATUS_TRANSITIONS = [
  { to: 'REVIEW', from: ['NEW'], action: 'submit', noteRequired: false },
  // A note is optional when verifying: the readiness check covers what it used to vouch for.
  { to: 'VERIFIED', from: ['REVIEW'], action: 'verify', noteRequired: false, noteOptional: true },
  { to: 'ON_HOLD', from: ['REVIEW'], action: 'hold', noteRequired: true },
  // Compliance picks a parked deal back up without sending it to the broker.
  { to: 'REVIEW', from: ['ON_HOLD'], action: 'resume', noteRequired: true },
  { to: 'NEW', from: ['REVIEW', 'ON_HOLD'], action: 'revert', noteRequired: true },
  { to: 'REVIEW', from: ['VERIFIED'], action: 'reopen', noteRequired: true },
  { to: 'CLOSED', from: ['VERIFIED'], action: 'close', noteRequired: false },
  {
    // Lands on VERIFIED rather than REVIEW: nothing about the sign-off is in question, only the
    // sale detail recorded on the way out, and correcting that means closing again.
    to: 'VERIFIED', from: ['CLOSED'], action: 'unclose', noteRequired: true,
  },
];

/** Where a deal in this status can go next, in the order a reviewer should read them. */
export const transitionsFrom = (status) =>
  STATUS_TRANSITIONS.filter((t) => t.from.includes(status));

/** Whether the table holds this move. The predicates below are all this question, narrowed. */
const allows = (action, status) =>
  STATUS_TRANSITIONS.some((t) => t.action === action && t.from.includes(status));

/** The broker's own action: hand the finished deal to compliance. */
export const canSubmit = (s) => allows('submit', s);
export const canHold = (s) => allows('hold', s);
export const canVerify = (s) => allows('verify', s);
export const canClose = (s) => allows('close', s);
export const canRevert = (s) => allows('revert', s);

/** Whether a signed-off deal can be taken back for changes. Its version is written first. */
export const canReopen = (s) => allows('reopen', s);

/** The reviewer workspace is useful from submission onward, decided or not. */
export const isReviewable = (s) => Boolean(s) && s !== 'NEW';

/** Deals still needing compliance attention — what a reviewer's queue tiles count. */
export const isOpenForReview = (s) => s === 'REVIEW' || s === 'ON_HOLD';

/**
 * Whether *this* viewer opens *this* deal in the form rather than on the read-only deal page.
 *
 * Finishing their own half-written deal is the one thing a broker wants with it, and the form opens
 * at the first unanswered section. Everyone else — reviewers included — wants the deal page, where
 * the ownership structure is. The author test carries the owner check the page guards already make:
 * without it, opening a colleague's NEW deal links to a form that bounces you straight back.
 *
 * Lives here because both remaining deal lists ask it — DealsTable (Firm deals) and DealsPage (the
 * register) — and each used to hold its own copy. A third list had none, which is how a broker
 * tapping their own NEW deal on a phone reached the read-only page while the desktop table beside
 * it opened the form. One predicate, so they cannot drift again.
 */
export const opensDealForm = (deal, user) =>
  isEditable(deal.status) && isDealAuthor(user?.role) && user?.userId === deal.createdByUserId;
