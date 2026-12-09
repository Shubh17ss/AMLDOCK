import { useEffect, useState } from 'react';
import { useLocation, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Alert, Box, Button, Chip, CircularProgress, Stack, Tab, Tabs,
} from '@mui/material';
import ArrowBackIcon from '@mui/icons-material/ArrowBack';
import { delayCdd, getDeal, undoCddDelay } from '../api/deals.js';
import { getDealVersion, listDealVersions } from '../api/dealVersions.js';
import { useAuth } from '../auth/AuthContext.jsx';
import { useDealScopeGuard } from '../dashboard/useDealScopeGuard.jsx';
import { NotFoundPage } from './NotFoundPage.jsx';
import {
  canDelayCdd, canManageDealAccess, canWrite, isDealAuthor, isDealReviewer,
} from '../auth/roles.js';
import { useToast } from '../components/ToastProvider.jsx';
import { DelayCddDialog } from '../features/deal/DelayCddDialog.jsx';
import { DealStatusChip } from '../components/DealStatusChip.jsx';
import { RiskRatingChip } from '../components/RiskRatingChip.jsx';
import { OwnershipTreeBuilder } from '../features/ownership/OwnershipTreeBuilder.jsx';
import { AddNodeDialog } from '../features/ownership/AddNodeDialog.jsx';
import { AttachToParentDialog } from '../features/ownership/AttachToParentDialog.jsx';
import { DeleteNodeDialog } from '../features/ownership/DeleteNodeDialog.jsx';
import { useOwnershipTree } from '../features/ownership/useOwnershipTree.js';
import { NodeDrawer } from '../features/deal/review/NodeDrawer.jsx';
import { DealDrawer } from '../features/deal/review/DealDrawer.jsx';
import { ReviewTabPanel } from '../features/deal/review/ReviewTabPanel.jsx';
import { ParkedPanel } from '../features/deal/review/ParkedPanel.jsx';
import { RiskPanel } from '../features/deal/review/RiskPanel.jsx';
import { DealStatusDialog } from '../features/deal/DealStatusDialog.jsx';
import { CloseDealDialog } from '../features/deal/CloseDealDialog.jsx';
import { useDealStatusAction } from '../features/deal/useDealStatusAction.js';
import { TransactionMonitoringView } from '../features/deal/TransactionMonitoringView.jsx';
import ReceiptLongOutlinedIcon from '@mui/icons-material/ReceiptLongOutlined';
import HistoryOutlinedIcon from '@mui/icons-material/HistoryOutlined';
import { ASSURANCE_META, AssuranceDialog } from '../features/deal/assurance/AssuranceDialog.jsx';
import { formatPropertyAddressShort } from '../data/addressFinderMeta.js';
import { DealVersionBanner } from '../features/deal/DealVersionBanner.jsx';
import { tokens, fonts } from '../theme/theme.js';
import { useCurrency } from '../dashboard/useCurrency.js';
import { useDashboardScope } from '../dashboard/DashboardScope.jsx';
import { dealsListHref } from './DealsPage.jsx';
import {
  canEditContent, canSubmit, canUploadDocuments, dealStatusLabel, isOpen, isCounterpartyOpen, clientSideOf, counterpartySideOf, transitionsFrom,
} from '../data/dealStatus.js';

/**
 * The three faces of a deal under review.
 *
 * <p>Order is the reviewer's order: the structure is the work, so it opens first; the two parked
 * sections sit next to it because that is where they will belong; and the three reference
 * surfaces — what was captured, what was said, what happened — come after.
 */
const TABS = [
  { value: 'structure', label: 'Structure' },
  { value: 'echecks', label: 'eChecks' },
  { value: 'risk', label: 'Risk' },
];

const TAB_VALUES = TABS.map((t) => t.value);

/**
 * The Update Assurance button, in the colours of the verdict the current version carries — green
 * once it has passed, red while action is required — so the deal says where its assurance stands
 * without opening the dialog. Unreviewed keeps the plain outline. Colours come from ASSURANCE_META,
 * the same table the chips read.
 */
function assuranceButtonSx(status) {
  const meta = ASSURANCE_META[status];
  if (!meta) return undefined;
  return {
    color: meta.ink,
    backgroundColor: meta.wash,
    borderColor: meta.ink,
    // A slightly deeper wash on hover, as AssuranceChip does, rather than the outline's blue.
    '&:hover': {
      backgroundColor: `color-mix(in srgb, ${meta.wash} 88%, ${meta.ink})`,
      borderColor: meta.ink,
    },
  };
}

export function DealReviewScreen() {
  const { id } = useParams();
  // The deal's public id, as it appears in the URL. Never a number.
  const dealId = id;
  const navigate = useNavigate();
  const location = useLocation();
  const { pathname } = location;
  const { user } = useAuth();

  // This screen answers to two addresses. Sending a firm-level viewer back to the CDD register
  // would drop them into a list they did not come from.
  // The CDD register comes back on the tab and client filter it was left on.
  const listPath = pathname.startsWith('/firm/') ? '/firm/deals' : dealsListHref();
  const money = useCurrency();

  // The tab lives in the URL so a reload keeps your place and a link can point at one. An
  // unknown or missing value falls back rather than rendering nothing.
  const [params, setParams] = useSearchParams();
  const requested = params.get('tab');
  const tab = TAB_VALUES.includes(requested) ? requested : 'structure';
  const setTab = (next) => {
    const merged = new URLSearchParams(params);
    merged.set('tab', next);
    setParams(merged, { replace: true });
  };

  const [selectedNodeId, setSelectedNodeId] = useState(null);
  // The deal's own record — Details, Notes and the audit trail — opened from the property at the
  // head of the structure rather than from a tab beside it.
  const [dealDrawerOpen, setDealDrawerOpen] = useState(false);
  const [addDialog, setAddDialog]           = useState(null);
  const [attachNodeId, setAttachNodeId]     = useState(null);
  const [changeOwner, setChangeOwner]       = useState(null);   // { nodeId, edge }
  const [deleteNodeId, setDeleteNodeId]     = useState(null);
  // Whose structure the Structure tab shows, null for the client's. Only a choice once the deal
  // has closed as completed — see `side` below, which is what everything actually reads.
  const [structureSide, setStructureSide]   = useState(null);
  const [statusOpen, setStatusOpen]         = useState(false);
  // Closing asks a second set of questions, so the status list hands over to its own dialog
  // rather than growing a branch for the one verb that records an outcome as well as a position.
  const [closeOpen, setCloseOpen]           = useState(false);
  const [assuranceOpen, setAssuranceOpen]   = useState(false);
  const [actionError, setActionError]       = useState(null);
  const [delayOpen, setDelayOpen]           = useState(false);
  const { showToast } = useToast();
  const qc = useQueryClient();

  /*
   * Which version is on screen, or null for the live deal.
   *
   * In the URL beside ?tab= and for the same reasons: a reload keeps your place, and a link can
   * point at one. It matters more here than for the tab — "the ownership structure we signed off
   * in August" is a thing reviewers send each other.
   */
  const versionParam = params.get('version');
  const viewingVersion = versionParam ? Number(versionParam) : null;
  const setViewingVersion = (next) => {
    const merged = new URLSearchParams(params);
    if (next == null) merged.delete('version');
    else merged.set('version', String(next));
    setParams(merged, { replace: true });
  };

  /*
   * Transaction monitoring, shown in place of the tabs at ?view=transactions.
   *
   * Pushed rather than replaced, unlike ?tab= and ?version=: it is a different view of the deal,
   * and the browser's Back should return to the details it was opened from. The state flag says
   * so, letting the Deal details button go back to that same entry rather than stacking another
   * copy of the details on top of it — and fall back to a replace when the view was reached by a
   * reload or a pasted link, where there is no such entry behind it.
   */
  const showingTransactions = params.get('view') === 'transactions';
  const openTransactions = () => {
    const merged = new URLSearchParams(params);
    merged.set('view', 'transactions');
    merged.delete('version');
    setSelectedNodeId(null);
    setDealDrawerOpen(false);
    setParams(merged, { state: { fromDetails: true } });
  };
  const backToDetails = () => {
    if (location.state?.fromDetails) {
      navigate(-1);
      return;
    }
    const merged = new URLSearchParams(params);
    merged.delete('view');
    setParams(merged, { replace: true });
  };
  /** From a row of the history to the version it names — pushed, so Back returns to the table. */
  const openVersionFromHistory = (versionNo) => {
    const merged = new URLSearchParams(params);
    merged.delete('view');
    merged.set('version', String(versionNo));
    setSelectedNodeId(null);
    setDealDrawerOpen(false);
    setParams(merged);
  };

  const { branch: scopeBranch } = useDashboardScope();
  const dealQ = useQuery({
    queryKey: ['deals', dealId],
    queryFn: () => getDeal(dealId),
    // A deal that is missing or not this viewer's will not appear on a second try.
    retry: (count, err) => ![403, 404].includes(err?.response?.status) && count < 3,
  });

  // A deal outside the current scope is not shown under it — see useDealScopeGuard.
  const scopeGuard = useDealScopeGuard(dealQ.data);
  // Whose deal this is: the vendor's on a sale, the purchaser's on a purchase. Everything the
  // compliance checks read is on the client's side; the other party is recorded after closing.
  const clientSide = clientSideOf(dealQ.data?.transactionType);
  const counterpartySide = counterpartySideOf(dealQ.data?.transactionType);
  // The other party's side opens once the deal has closed as completed, on the live deal only: a
  // version records the client's structure at sign-off, and the other party was never part of
  // that. Leaving that state (unclosed, re-closed as not completed) keeps what was recorded but
  // takes the toggle away.
  const counterpartyAvailable = isCounterpartyOpen(dealQ.data?.status, dealQ.data?.propertySold)
    && viewingVersion == null;
  const side = counterpartyAvailable ? (structureSide ?? clientSide) : clientSide;
  const onCounterparty = side === counterpartySide;
  // No side named: the server answers with the client's, whichever that is on this deal.
  const clientTree = useOwnershipTree(dealId);
  // Not fetched at all until the side can be shown.
  const counterpartyTree = useOwnershipTree(counterpartyAvailable ? dealId : null, counterpartySide);
  const liveTree = onCounterparty ? counterpartyTree : clientTree;

  const versionsQ = useQuery({
    queryKey: ['dealVersions', dealId],
    queryFn: () => listDealVersions(dealId),
    enabled: Boolean(dealId),
  });

  const versionQ = useQuery({
    queryKey: ['dealVersions', dealId, viewingVersion],
    queryFn: () => getDealVersion(dealId, viewingVersion),
    enabled: Boolean(dealId) && viewingVersion != null,
  });

  /*
   * Every status change, through the shared hook.
   *
   * The switch, the toasts and the invalidations moved to useDealStatusAction when the deals
   * register grew a row menu offering the same dialog — one copy, so the two cannot drift.
   * What stays here is the part that is only true of this screen: closing the dialogs, and
   * leaving for the list afterwards.
   */
  const statusMut = useDealStatusAction(dealId, {
    onDone: (transition) => {
      setStatusOpen(false);
      setCloseOpen(false);
      setActionError(null);
      // Verifying and sending back both end this reviewer's involvement for now; a hold does not,
      // so it stays on the deal. Neither does a reopen, and emphatically so — it was asked for in
      // order to change something, and dropping the reviewer back on the queue would put the deal
      // they just unlocked one navigation away from where they meant to be.
      if (transition.action === 'verify' || transition.action === 'revert') {
        navigate(listPath);
      }
    },
    onFailed: setActionError,
  });

  // Delay CDD and its undo. Both refresh the deal, which is what drives the banner.
  const delayMut = useMutation({
    mutationFn: (delayed) => (delayed ? delayCdd(dealId) : undoCddDelay(dealId)),
    onSuccess: (_, delayed) => {
      qc.invalidateQueries({ queryKey: ['deals'] });
      setDelayOpen(false);
      setActionError(null);
      showToast({ severity: 'success', message: delayed ? 'CDD delayed' : 'CDD delay undone' });
    },
    onError: (err) => {
      setDelayOpen(false);
      setActionError(err.response?.data?.message || 'That didn’t go through. Try again.');
    },
  });

  if (dealQ.isLoading) {
    return <Box sx={{ display: 'flex', justifyContent: 'center', py: 8 }}><CircularProgress /></Box>;
  }
  if (dealQ.isError) {
    const status = dealQ.error?.response?.status;
    if (status === 403 || status === 404) {
      return (
        <NotFoundPage
          embedded
          title="Deal not found"
          message="This deal doesn't exist, or you don't have access to it."
        />
      );
    }
    return <Alert severity="error">Failed to load deal.</Alert>;
  }
  if (scopeGuard.blocked) return scopeGuard.element;

  const liveDeal    = dealQ.data;
  // An agent can open a deal only if they created it or were added to it (assertCanRead), and the
  // server lets them work either kind (assertEditable). So any agent looking at this deal works it —
  // the author and an added colleague alike. Only the author may delete it or share it on.
  const isWorkingAgent = isDealAuthor(user?.role);

  // A NEW deal opens here for its author too, exactly as it does once it is in review. The web
  // create form ends at the address; everything after that is filled in from this screen — the
  // property card's drawer for the deal record and its documents — and the agent submits from the
  // header below.

  /*
   * The whole screen, from one source or the other.
   *
   * A version answers in exactly the payloads the live deal does — that is the point of the
   * server returning DealDto / TreeDto / documents / people rather than a shape of its own — so
   * everything below this line is written once and draws either. `tree` is shaped like
   * useOwnershipTree's return but carries no mutations: there is nothing to mutate on a snapshot,
   * and the components already treat a missing callback as "not offered".
   */
  const snapshot = viewingVersion != null ? versionQ.data : null;
  const versionFailed = viewingVersion != null && versionQ.isError;
  const versionLoading = viewingVersion != null && versionQ.isLoading;

  const deal = snapshot?.deal ?? liveDeal;
  const tree = snapshot
    ? { tree: snapshot.ownership, loading: false, error: null }
    : liveTree;

  // What the document surfaces need to read from the snapshot instead of the deal — the list, and
  // the route a file is fetched by, since a document deleted since the sign-off is served only
  // through the version that still names it.
  const documentScope = snapshot
    ? { dealId, versionNo: viewingVersion, documents: snapshot.documents }
    : null;

  /**
   * Whether this viewer may change anything on this deal.
   *
   * Until now the answer was "you reached this URL, so yes" — the route was reviewer-only and
   * the screen carried no check of its own. Now that a deal has one address, everyone arrives
   * here and the question has to be asked properly: the author or a decider (level 1 of the firm,
   * level 2 of the branch), while the deal is open — NEW, in review or on hold — and never the
   * auditor, who reads every screen in the product and writes to none.
   */
  // A deactivated branch is read-only to everyone, platform administrators included, until its
  // retention period has passed (ScopeStatusGuard on the server). Folded into every write
  // predicate below rather than tested by each control.
  const branchClosed = liveDeal.branchActive === false;
  // The shell already says so when this deal's branch is the one in view (AppShell.ScopedOutlet).
  const sayBranchClosed = branchClosed && scopeBranch?.id !== liveDeal.firmBranchId;

  const mayEdit = (isWorkingAgent || isDealReviewer(user?.role))
    && canEditContent(liveDeal.status, user?.role)
    && canWrite(user?.role)
    // A version is a record of a past moment, so nothing on it is editable by anyone — regardless
    // of what the live deal's status would otherwise allow. Folded into the one predicate the
    // whole screen already reads, rather than added as a second test each consumer must remember.
    && !snapshot
    && !branchClosed;

  // The other party's side answers to its own status rule — open exactly while the deal stands
  // closed as completed, when the client's is shut — for the same people. Uploading on it follows
  // the same rule as editing it (DealLifecycleService.assertCounterpartyEditable).
  const mayEditCounterparty = (isWorkingAgent || isDealReviewer(user?.role))
    && counterpartyAvailable
    && canWrite(user?.role)
    && !snapshot
    && !branchClosed;

  // Adding evidence (canUploadDocuments) has the same open window as editing. The server holds
  // the scope; this only decides whether to show the upload control.
  const mayUpload = canUploadDocuments(liveDeal.status, user?.role)
    && canWrite(user?.role)
    && !snapshot
    && !branchClosed;

  // The client's ownership structure is built by whoever may edit the deal: its agents as well as
  // the deciders, while it is open (OwnershipController's BUILDER_ROLES, held to the deal by
  // assertEditable). The other party's side, recorded after closing, stays the deciders' work;
  // what the agent keeps there is adding evidence.
  const mayEditStructure = mayEdit;
  const mayEditCounterpartyStructure = mayEditCounterparty && isDealReviewer(user?.role);
  // Saying an owner has been checked is compliance's call alone (the verification endpoint admits
  // only the deciders), so an agent who builds the structure does not get the Verify action.
  const mayVerifyOwners = isDealReviewer(user?.role);

  // The agent's "this is ready": NEW → REVIEW. Their only submit path, now that the web form ends at
  // the address. A decider moves the deal through Update Transaction instead, which offers the same
  // step alongside the others.
  const maySubmit = isWorkingAgent && mayEdit && canSubmit(liveDeal.status);
  const submitTransition = transitionsFrom(liveDeal.status).find((t) => t.action === 'submit');

  // What the Structure tab and its owner drawer may do, for whichever side is on screen. The deal
  // drawer keeps the client's rules: the deal's own record is not the other party's to change.
  const structureMayEdit = onCounterparty ? mayEditCounterpartyStructure : mayEditStructure;
  const structureMayUpload = onCounterparty ? mayEditCounterparty : mayUpload;

  const selectedNode = tree.tree?.nodes.find((n) => n.id === selectedNodeId) ?? null;

  // The people on this deal, for the key-contact picker in the deal drawer. Read off the tree
  // already in hand rather than fetched again, so the list cannot lag a node edit.
  // Always the client's: the key contact is someone on our client's side.
  const clientNodes = (snapshot ? tree.tree?.nodes : clientTree.tree?.nodes) ?? [];
  const individuals = clientNodes
    .filter((n) => n.nodeType === 'INDIVIDUAL')
    .map((n) => ({ id: n.id, displayName: n.displayName }));

  // Whether the deal has anywhere to go, and whether this viewer is the one to take it there.
  // The role test used to be the router's job. Asked of the *live* status: the moves offered are
  // moves of the deal, and looking at v1 does not make them moves of v1.
  const canUpdateStatus = isDealReviewer(user?.role)
    && !snapshot
    && !branchClosed
    && transitionsFrom(liveDeal.status).length > 0;

  /*
   * Who may approve or override the risk.
   *
   * Narrower than canUpdateStatus in one way and wider in another, deliberately. It does not
   * depend on the deal having a transition available — rating a deal is not a move along the
   * lifecycle — and it is not gated on canEditContent either, because setting a risk level is a
   * compliance act on a deal under review, which is exactly when the deal itself is closed to
   * content changes. A verified or closed deal is different: its risk is part of the sign-off,
   * so it is locked until the deal is reopened. The server checks the same thing, scoped to the
   * deal's own firm.
   */
  const signedOff = liveDeal.status === 'VERIFIED' || liveDeal.status === 'CLOSED';
  const canDecideRisk = isDealReviewer(user?.role) && canWrite(user?.role) && !snapshot
    && !signedOff && !branchClosed;

  // Delay CDD: any role that writes except finance, while the deal is still being worked. The
  // flag itself stays visible after verify or close; only changing it is closed off.
  const canToggleDelay = canDelayCdd(user?.role) && !snapshot && !signedOff && !branchClosed;

  const versions = versionsQ.data ?? [];
  // The version the deal stands on: newest first, and not yet worked past.
  const currentVersion = versions.find((v) => v.reopenedAt == null) ?? null;
  // Same gate as the Assurance register's menu; the server only accepts verified or closed deals.
  const canUpdateAssurance = isDealReviewer(user?.role) && canWrite(user?.role)
    && !snapshot && !branchClosed && currentVersion != null
    && (liveDeal.status === 'VERIFIED' || liveDeal.status === 'CLOSED');
  const showVersionLinks = versions.length > 0 && !showingTransactions;

  return (
    <Stack spacing={2}>
      {/* ── Header ──────────────────────────────────────────────────────── */}
      <Stack spacing={1.5}>
        <Stack direction="row" alignItems="center" spacing={1} flexWrap="wrap" useFlexGap>
          {showingTransactions ? (
            <Button startIcon={<ArrowBackIcon />} onClick={backToDetails} size="small">
              Deal details
            </Button>
          ) : (
            <Button startIcon={<ArrowBackIcon />} onClick={() => navigate(listPath)} size="small">
              Listing Register
            </Button>
          )}
          <Box sx={{ flexGrow: 1 }} />
          {/* The reference used to lead this row. It is not how anyone identifies a deal — the
              property is, and that now sits in the app bar above, where it stays visible
              whichever tab is open. */}
          <DealStatusChip status={deal.status} />
          <RiskRatingChip rating={deal.riskRating} hideWhenUnset />
          {(deal.valuationMin != null || deal.valuationMax != null || deal.transactionValue != null) && (
            <Chip label={`${money.code} ${money.dealRange(deal)}`} size="small" variant="outlined" />
          )}
        </Stack>

        {/* History on the left — where the deal has been (transaction monitoring) and what was
            signed off (CDD versions). Absent until the deal has been verified once. Actions on the
            right: compliance's assurance verdict, then the deal's next move. */}
        {(canUpdateStatus || canUpdateAssurance || showVersionLinks || canToggleDelay || maySubmit) && (
          <Stack direction="row" justifyContent="space-between" alignItems="center"
            spacing={1} flexWrap="wrap" useFlexGap sx={{ py: 1.5 }}>
            <Stack direction="row" spacing={1}>
              {showVersionLinks && (
                <>
                  <Button size="small" startIcon={<ReceiptLongOutlinedIcon />} onClick={openTransactions}>
                    Transaction monitoring
                  </Button>
                  <Button size="small" startIcon={<HistoryOutlinedIcon />}
                    onClick={() => navigate(`${pathname.replace(/\/$/, '')}/versions`)}>
                    CDD Versions
                  </Button>
                </>
              )}
            </Stack>
            <Stack direction="row" spacing={1}>
              {canToggleDelay && !liveDeal.cddDelayed && (
                <Button variant="outlined" size="small" onClick={() => setDelayOpen(true)}>
                  Delay CDD
                </Button>
              )}
              {canUpdateAssurance && (
                <Button
                  variant="outlined"
                  size="small"
                  onClick={() => setAssuranceOpen(true)}
                  sx={assuranceButtonSx(currentVersion?.assuranceStatus)}
                >
                  Update Assurance
                </Button>
              )}
              {canUpdateStatus && (
                <Button variant="contained" size="small" onClick={() => setStatusOpen(true)}>
                  Update Transaction
                </Button>
              )}
              {maySubmit && submitTransition && (
                <Button
                  variant="contained"
                  size="small"
                  disabled={statusMut.isPending}
                  onClick={() => statusMut.mutateAsync({
                    transition: submitTransition, reason: null, from: liveDeal.status,
                  }).catch(() => {})}
                >
                  Submit for review
                </Button>
              )}
            </Stack>
          </Stack>
        )}
      </Stack>

      {actionError && (
        <Alert severity="error" onClose={() => setActionError(null)}>{actionError}</Alert>
      )}

      {showingTransactions ? (
        <TransactionMonitoringView
          dealId={dealId}
          onOpenVersion={openVersionFromHistory}
          canEditNotes={isDealReviewer(user?.role) && canWrite(user?.role) && !branchClosed}
        />
      ) : (
      <>
      {versionFailed && (
        <Alert severity="error" onClose={() => setViewingVersion(null)}>
          Couldn’t load version {viewingVersion} of this deal.
        </Alert>
      )}

      <DealVersionBanner
        summary={snapshot?.summary}
        onBackToCurrent={() => setViewingVersion(null)}
      />

      {/* Shown whatever the status, so a verified or closed deal still says CDD was delayed.
          Undo only while the delay can still be changed. */}
      {deal.cddDelayed && (
        <Alert
          severity="info"
          sx={{ py: 0.5, alignItems: 'center' }}
          action={canToggleDelay ? (
            <Button
              color="inherit"
              size="small"
              disabled={delayMut.isPending}
              onClick={() => delayMut.mutate(false)}
              sx={{ textDecoration: 'underline', textTransform: 'none', fontWeight: 600 }}
            >
              Undo
            </Button>
          ) : null}
        >
          CDD has been <strong>delayed</strong> on this transaction.
        </Alert>
      )}

      {/* The version banner already says the page is read-only and why, so this one would be a
          second answer to a question the reader has stopped asking. */}
      {sayBranchClosed && !snapshot && (
        <Alert severity="warning" sx={{ py: 0.5 }}>
          The <strong>{deal.branchName ?? 'branch'}</strong> branch is deactivated, so this deal is
          read-only. It is kept unchanged for its retention period.
        </Alert>
      )}
      {/* Only a signed-off deal is closed to changes. Someone who simply may not change an open
          deal — an auditor, say — is not told it needs reopening. */}
      {!mayEdit && !snapshot && !branchClosed && !isOpen(liveDeal.status) && (
        <Alert severity="info" sx={{ py: 0.5 }}>
          This deal is <strong>{dealStatusLabel(deal.status)}</strong>.
          It has to be reopened before it can change.
          {mayEditCounterpartyStructure && (counterpartySide === 'PURCHASER'
            ? ' The purchaser can still be recorded on the Purchaser side of the structure.'
            : ' The vendor can still be recorded on the Vendor side of the structure.')}
        </Alert>
      )}

      {/* ── Tabs ────────────────────────────────────────────────────────── */}
      <Tabs
        value={tab}
        onChange={(_, v) => setTab(v)}
        variant="scrollable"
        scrollButtons="auto"
        allowScrollButtonsMobile
        sx={{
          borderBottom: `1px solid ${tokens.hairline}`,
          minHeight: 44,
          '& .MuiTab-root': {
            minHeight: 44,
            textTransform: 'none',
            fontSize: '0.9rem',
            fontFamily: fonts.body,
          },
        }}
      >
        {TABS.map((t) => (
          <Tab
            key={t.value}
            value={t.value}
            label={t.label}
            id={`deal-tab-${t.value}`}
            aria-controls={`deal-panel-${t.value}`}
          />
        ))}
      </Tabs>

      {/* ── Panels ──────────────────────────────────────────────────────── */}
      <ReviewTabPanel value="structure" current={tab}>
        {versionLoading ? (
          <Box sx={{ display: 'flex', justifyContent: 'center', py: 8 }}><CircularProgress /></Box>
        ) : tree.loading ? (
          <Box sx={{ display: 'flex', justifyContent: 'center', py: 8 }}><CircularProgress /></Box>
        ) : tree.error ? (
          <Alert severity="error">Failed to load the ownership structure.</Alert>
        ) : (
          <OwnershipTreeBuilder
            tree={tree.tree}
            deal={deal}
            selectedNodeId={selectedNodeId}
            onSelectNode={(nodeId) => { setDealDrawerOpen(false); setSelectedNodeId(nodeId); }}
            onAddRoot={() => setAddDialog({ parentNodeId: null })}
            onAddChild={(parentNodeId) => setAddDialog({ parentNodeId })}
            onAttachDetached={setAttachNodeId}
            onChangeOwner={structureMayEdit ? (nodeId, edge) => setChangeOwner({ nodeId, edge }) : undefined}
            onDetachFromParent={structureMayEdit ? (edgeId) => tree.deleteEdge.mutate(edgeId) : undefined}
            onDeleteNode={structureMayEdit ? setDeleteNodeId : undefined}
            readOnly={!structureMayEdit}
            side={side}
            clientSide={clientSide}
            counterpartyAvailable={counterpartyAvailable}
            // A node id means nothing on the other side, so the drawer and any dialog close.
            onSideChange={(next) => {
              setSelectedNodeId(null);
              setAddDialog(null);
              setAttachNodeId(null);
              setChangeOwner(null);
              setDeleteNodeId(null);
              setStructureSide(next);
            }}
            // The live mutations, for dragging a row onto a new owner. Always the live tree,
            // even when a version is on screen: readOnly is what turns dragging off there, and
            // a snapshot has nothing to move.
            useTree={liveTree}
            // Two right-hand drawers open at once would stack two backdrops on each other, so
            // opening either closes the other.
            onOpenDeal={() => { setSelectedNodeId(null); setDealDrawerOpen(true); }}
            dealSelected={dealDrawerOpen}
          />
        )}
      </ReviewTabPanel>

      <ReviewTabPanel value="echecks" current={tab}>
        <ParkedPanel title="Electronic checks">
          Identity, address and register checks for every party on this deal will run here, with
          each result kept as evidence against the party it belongs to.
        </ParkedPanel>
      </ReviewTabPanel>

      <ReviewTabPanel value="risk" current={tab}>
        {snapshot ? (
          // A version records what the deal said when it was signed off; the risk endpoint
          // answers for the live deal only, and showing today's workings under a v1 heading
          // would be a claim about the past that nothing behind it supports.
          <ParkedPanel title="Risk assessment">
            Switch back to the live deal to see the risk workings. This version records the
            rating it was signed off with, which is shown in the header.
          </ParkedPanel>
        ) : (
          <RiskPanel
            dealId={dealId}
            canDecide={canDecideRisk}
            // A factor or a gap names an owner; clicking it opens that owner, so the field
            // that answers the question is one step from the list that asked for it.
            onSelectNode={(nodeId) => {
              setDealDrawerOpen(false);
              setSelectedNodeId(nodeId);
              setTab('structure');
            }}
            // A gap on the deal itself is answered in the deal drawer. It opens over this tab, so
            // closing it lands back on the list, refreshed by the save. One drawer at a time.
            onOpenDeal={() => { setSelectedNodeId(null); setDealDrawerOpen(true); }}
          />
        )}
      </ReviewTabPanel>
      </>
      )}

      {/* ── The deal itself ─────────────────────────────────────────────── */}
      <DealDrawer
        open={dealDrawerOpen}
        deal={deal}
        dealId={dealId}
        onClose={() => setDealDrawerOpen(false)}
        readOnly={!mayEdit}
        canUpload={mayUpload}
        // Commenting is not editing — a reviewer may still add a note to a deal they can no
        // longer change. Only the auditor, who writes nothing anywhere, is kept out.
        canComment={canWrite(user?.role) && !branchClosed}
        // Granting and revoking access is open in every status, to the roles the server allows.
        canManageAccess={canManageDealAccess(user, liveDeal) && !snapshot && !branchClosed}
        // The thread as it stood at the sign-off, which also turns off the composer and the live
        // audit tab. Null on the live deal, where the drawer fetches its own.
        frozenNotes={snapshot?.notes ?? null}
        // The same snapshot scope NodeDrawer gets, for the same reason: the Documents tab must
        // show the files this version was signed off with, not the deal's current ones.
        version={documentScope}
        individuals={individuals}
        // The client's live owners, for moving a property document onto one. Never the other
        // party's: evidence does not cross sides. A version turns moving off.
        owners={clientTree.tree?.nodes ?? []}
      />

      {/* ── The selected owner ──────────────────────────────────────────── */}
      <NodeDrawer
        open={Boolean(selectedNode)}
        node={selectedNode}
        tree={tree.tree}
        useTree={liveTree}
        dealId={dealId}
        onClose={() => setSelectedNodeId(null)}
        onRequestDelete={structureMayEdit ? setDeleteNodeId : undefined}
        readOnly={!structureMayEdit}
        canVerify={mayVerifyOwners}
        canUpload={structureMayUpload}
        version={documentScope}
        onCounterparty={onCounterparty}
      />

      {/* ── Dialogs ─────────────────────────────────────────────────────── */}
      <AddNodeDialog
        open={Boolean(addDialog)}
        onClose={() => setAddDialog(null)}
        parentNodeId={addDialog?.parentNodeId ?? null}
        parentLabel={addDialog?.parentNodeId != null
          ? tree.tree?.nodes.find((n) => n.id === addDialog.parentNodeId)?.displayName
          : null}
        useTree={liveTree}
        // Straight into the panel that asks for everything the picker no longer does.
        onCreated={setSelectedNodeId}
      />

      {canUpdateAssurance && (
        <AssuranceDialog
          open={assuranceOpen}
          deal={{ ...liveDeal, propertyAddress: formatPropertyAddressShort(liveDeal.property) || null }}
          version={currentVersion}
          onClose={() => setAssuranceOpen(false)}
        />
      )}

      <DelayCddDialog
        open={delayOpen}
        submitting={delayMut.isPending}
        onConfirm={() => delayMut.mutate(true)}
        onClose={() => setDelayOpen(false)}
      />

      <DealStatusDialog
        open={statusOpen}
        // The live deal, never a version on screen: its status picks the moves and its id is
        // what the readiness check asks about.
        deal={liveDeal}
        onClose={() => setStatusOpen(false)}
        submitting={statusMut.isPending}
        onSubmit={(transition, reason) => {
          // Closing records an outcome as well as a position, so it hands over to the dialog
          // that asks for it. Every other verb goes straight through as before.
          if (transition.action === 'close') {
            setStatusOpen(false);
            setCloseOpen(true);
            return Promise.resolve();
          }
          return statusMut.mutateAsync({ transition, reason, from: liveDeal.status });
        }}
      />

      <CloseDealDialog
        open={closeOpen}
        dealId={dealId}
        isDevelopment={deal?.property?.propertyType === 'DEVELOPMENT'}
        isPurchase={deal?.transactionType === 'PURCHASE'}
        onClose={() => setCloseOpen(false)}
        submitting={statusMut.isPending}
        onSubmit={(sale) => statusMut.mutateAsync({
          transition: { action: 'close', to: 'CLOSED', sale },
          reason: null,
        })}
      />

      {/* One dialog, two jobs: attaching a node that has no owner, and moving one that has.
          `replaceEdge` is what tells them apart — see AttachToParentDialog. */}
      <AttachToParentDialog
        open={attachNodeId != null || changeOwner != null}
        node={tree.tree?.nodes.find(
          (n) => n.id === (changeOwner ? changeOwner.nodeId : attachNodeId)) ?? null}
        replaceEdge={changeOwner?.edge ?? null}
        tree={tree.tree}
        useTree={liveTree}
        onClose={() => { setAttachNodeId(null); setChangeOwner(null); }}
      />

      {/* One dialog for both entry points — the row's kebab and the drawer's Remove button — so
          "delete this node" cannot come to mean two different things. */}
      <DeleteNodeDialog
        open={deleteNodeId != null}
        tree={tree.tree}
        nodeId={deleteNodeId}
        useTree={liveTree}
        onClose={() => setDeleteNodeId(null)}
        onDeleted={() => {
          // The drawer may be showing a node that no longer exists.
          if (selectedNodeId != null) setSelectedNodeId(null);
          setDeleteNodeId(null);
        }}
      />
      {/* The switch overlay, so a switch made from the guard's panel finishes on screen. */}
      {scopeGuard.element}
    </Stack>
  );
}
