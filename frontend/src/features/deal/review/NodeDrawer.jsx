import { useEffect, useState } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import {
  Box, Button, Drawer, IconButton, Stack, Tab, Tabs, Tooltip, Typography,
} from '@mui/material';
import CloseIcon from '@mui/icons-material/Close';
import { NodeEditorPane } from '../../ownership/NodeEditorPane.jsx';
import { NodeVerificationTab } from '../../ownership/NodeVerificationTab.jsx';
import { NodeEchecksTab } from '../../ownership/NodeEchecksTab.jsx';
import { NodePepFooter, NodePepTab } from '../../ownership/NodePepTab.jsx';
import { isVerified } from '../../ownership/verificationDisplay.js';
import { useToast } from '../../../components/ToastProvider.jsx';
import { nodeTypeLabel } from '../../../api/ownership.js';
import { tokens, fonts, motion } from '../../../theme/theme.js';

/** The faces of one owner. Only a person can be identified remotely or screened as a PEP. */
const TABS = [
  { value: 'details', label: 'Details' },
  { value: 'documents', label: 'Documents' },
  { value: 'echecks', label: 'eChecks', individualOnly: true },
  { value: 'pep', label: 'PEP', individualOnly: true },
  { value: 'verification', label: 'Verification' },
];

/**
 * One owner, opened from the structure.
 *
 * <p>A drawer rather than a third panel: the tree is the subject of this screen and deserves the
 * width, and a reviewer works one owner at a time. It comes in over the tree so the chain stays
 * visible behind it — you can still see where in the structure you are.
 *
 * <p>The panel is temporary and dismissible in every way a panel should be: Escape, the close
 * button, the footer, or clicking the tree behind it. Nothing here is a commit, so leaving costs
 * nothing — each tab saves its own work with its own button.
 */
export function NodeDrawer({ open, node, tree, useTree, dealId, onClose, onRequestDelete,
                            readOnly = false, canVerify: mayVerify = true, canUpload, version = null,
                            onCounterparty = false }) {
  const [chosenTab, setTab] = useState('details');
  const tabs = TABS.filter((t) => !t.individualOnly || node?.nodeType === 'INDIVIDUAL');
  // The chosen tab can be one this owner doesn't have, for the render before a new owner resets it.
  const tab = tabs.some((t) => t.value === chosenTab) ? chosenTab : 'details';
  const { showToast } = useToast();
  const navigate = useNavigate();
  const { pathname } = useLocation();

  // From this owner's verification trail to another deal: its latest state, or the version that has
  // them if they are no longer on it, under the same list this deal was opened from. The deal
  // screen switches the scope to its branch.
  const openDeal = (otherDealId, versionNo) => {
    onClose?.();
    navigate(`${pathname.startsWith('/firm/') ? '/firm/deals' : '/deals'}/${otherDealId}`
      + (versionNo != null ? `?version=${versionNo}&tab=structure` : ''));
  };

  /*
   * The verification form, held here rather than in the tab.
   *
   * Its Verify button lives in the footer below, and a button can only know whether a form is
   * answered if it can see the answer. The alternative - the footer reaching into the tab
   * through a ref - is the same coupling, pointed the harder way round.
   *
   * Seeded from what the owner already has, so re-verifying starts from the standing decision
   * rather than from nothing. An owner with none starts on a plain verification — the usual
   * answer — so Verify is one click rather than a choice and then a click. An exception is still
   * one tap away, and the field can still be cleared.
   */
  const [verification, setVerification] = useState({ outcome: 'VERIFIED', notes: '' });

  // The footer's slot for the Details actions, which NodeEditorPane portals into. A callback ref
  // held in state, so the pane re-renders once the slot exists rather than missing it.
  const [actionsEl, setActionsEl] = useState(null);
  const detailsActionsInFooter = Boolean(node) && tab === 'details' && !readOnly;

  // A different owner opens on Details. Landing on whichever tab the last one was left on would
  // mean opening a person and being shown an empty documents list for no reason.
  useEffect(() => {
    if (!node?.id) return;
    setTab('details');
    setVerification({
      outcome: isVerified(node.verificationStatus) ? node.verificationStatus : 'VERIFIED',
      notes: node.verificationNotes ?? '',
    });
  }, [node?.id]);

  const typeLabel = node ? nodeTypeLabel(node.nodeType) : '';

  // An exception owes a reason, and the server refuses one without it. The button is disabled
  // rather than the request rejected, so the rule is visible before it is broken.
  const verifyPending = Boolean(useTree?.verifyNode?.isPending);
  const canVerify = Boolean(verification.outcome)
    && (verification.outcome !== 'VERIFIED_WITH_EXCEPTION' || verification.notes.trim().length > 0);

  const submitVerification = async () => {
    try {
      await useTree.verifyNode.mutateAsync({
        nodeId: node.id,
        payload: {
          outcome: verification.outcome,
          // Only ever sent with an exception. The server clears the stored note on a plain
          // verification, so passing one here would be a value it is about to throw away.
          notes: verification.outcome === 'VERIFIED_WITH_EXCEPTION'
            ? verification.notes.trim()
            : undefined,
        },
      });
      showToast({
        severity: 'success',
        message: verification.outcome === 'VERIFIED_WITH_EXCEPTION'
          ? 'Owner verified with exception'
          : 'Owner verified',
      });
      onClose();
    } catch (err) {
      showToast({
        severity: 'error',
        message: err.response?.data?.message || 'Could not verify this owner',
      });
    }
  };

  return (
    <Drawer
      anchor="right"
      open={open}
      onClose={onClose}
      transitionDuration={{ enter: parseInt(motion.enter, 10), exit: 200 }}
      slotProps={{
        backdrop: { sx: { backgroundColor: 'rgba(15, 23, 42, 0.32)' } },
      }}
      PaperProps={{
        sx: motion.respectful({
          width: { xs: '100%', sm: 560, md: 640 },
          maxWidth: '100%',
          display: 'flex',
          flexDirection: 'column',
          backgroundColor: tokens.tile,
          backgroundImage: 'none',
          borderLeft: `1px solid ${tokens.hairline}`,
          transitionTimingFunction: motion.ease,
        }),
      }}
    >
      {/* ── Header ─────────────────────────────────────────────────────── */}
      <Stack
        direction="row"
        alignItems="flex-start"
        spacing={1}
        sx={{ px: 2.5, pt: 2.5, pb: 1.5 }}
      >
        <Box sx={{ minWidth: 0, flexGrow: 1 }}>
          <Typography
            sx={{
              fontFamily: fonts.mono,
              fontSize: '0.62rem',
              letterSpacing: '0.14em',
              textTransform: 'uppercase',
              color: tokens.blue,
            }}
          >
            Update {typeLabel}
          </Typography>
          <Typography
            sx={{
              fontFamily: fonts.display,
              fontSize: '1.25rem',
              lineHeight: 1.25,
              color: tokens.ink,
              wordBreak: 'break-word',
            }}
          >
            {node?.displayName ?? ''}
          </Typography>
        </Box>
        <Tooltip title="Close">
          <IconButton onClick={onClose} size="small" aria-label="Close owner panel">
            <CloseIcon fontSize="small" />
          </IconButton>
        </Tooltip>
      </Stack>

      {/* ── Tabs ───────────────────────────────────────────────────────── */}
      <Tabs
        value={tab}
        onChange={(_, v) => setTab(v)}
        variant="scrollable"
        scrollButtons={false}
        sx={{
          px: 1,
          borderBottom: `1px solid ${tokens.hairline}`,
          // No minHeight here or on the tab. The theme's track carries 5px of padding around the
          // pill, so its height and the tab's are one sum — 5 + 38 + 5 — and overriding half of it
          // left the pill sitting off-centre in its own highlight.
          '& .MuiTab-root': {
            textTransform: 'none',
            fontSize: '0.78rem',
            fontFamily: fonts.body,
            // Horizontal padding still comes down: the theme's 18px is sized for a page-width
            // strip, and five tabs have to fit a panel without the last one clipping.
            minWidth: 0,
            px: 1.25,
          },
        }}
      >
        {tabs.map((t) => (
          <Tab key={t.value} value={t.value} label={t.label} id={`node-tab-${t.value}`} />
        ))}
      </Tabs>

      {/* ── Body ───────────────────────────────────────────────────────── */}
      <Box
        sx={motion.respectful({
          flexGrow: 1,
          overflowY: 'auto',
          px: 2.5,
          // Every tab opens on a field or a heading, and a label sitting tight under the tab strip
          // reads as part of it. The top gets more room than the bottom needs.
          pt: 4,
          pb: 2.5,
          // Keyed on the tab so switching re-runs the entrance — the same quiet rise the deal
          // panels use, so the two tab strips behave alike.
          animation: `nodePanelIn ${motion.swift} ${motion.ease} both`,
          '@keyframes nodePanelIn': {
            from: { opacity: 0, transform: 'translateY(4px)' },
            to: { opacity: 1, transform: 'none' },
          },
        })}
        key={tab}
      >
        {node && tab === 'verification' && (
          <NodeVerificationTab
            node={node}
            value={verification}
            onChange={setVerification}
            // Agents build the structure but do not verify the people in it.
            readOnly={readOnly || !mayVerify}
            // Not on a version: a snapshot shows the owner as signed off, not where else they went.
            dealId={version ? null : dealId}
            onOpenDeal={version ? null : openDeal}
          />
        )}

        {node && tab === 'pep' && (
          <NodePepTab
            dealId={dealId}
            node={node}
            // The roles that verify owners clear a failed screen. Not on a version, which turns
            // off every write.
            canAct={mayVerify && !version}
            versionNo={version?.versionNo ?? null}
          />
        )}

        {node && tab === 'echecks' && (
          <NodeEchecksTab dealId={dealId} node={node} version={version} />
        )}

        {node && (tab === 'details' || tab === 'documents') && (
          <NodeEditorPane
            readOnly={readOnly}
            canUpload={canUpload}
            tree={tree}
            selectedNodeId={node.id}
            useTree={useTree}
            dealId={dealId}
            tab={tab}
            onRequestDelete={onRequestDelete}
            version={version}
            onCounterparty={onCounterparty}
            actionsContainer={detailsActionsInFooter ? actionsEl : null}
            onClose={onClose}
          />
        )}
      </Box>

      {/* ── Footer ─────────────────────────────────────────────────────── */}
      <Box
        sx={{
          px: 2.5,
          py: 2,
          borderTop: `1px solid ${tokens.hairline}`,
          backgroundColor: tokens.tileRaised,
        }}
      >
        {/* The footer stays put while the body scrolls, so a tab's actions belong down here
            rather than at the end of a form someone has to scroll through to reach them.
            Verification draws its own Close and Verify. Details lends this slot to
            NodeEditorPane, which holds the form, for Remove, Close and Update. Every other tab
            has nothing to save and keeps the single way out. */}
        {detailsActionsInFooter ? (
          <Box ref={setActionsEl} />
        ) : tab === 'pep' ? (
          // Run is open to the verifying roles even when the structure itself is locked: screening
          // an owner again changes nothing about the deal.
          <NodePepFooter dealId={dealId} node={node} canAct={mayVerify && !version} onClose={onClose} />
        ) : tab === 'verification' && !readOnly && mayVerify ? (
          <Stack direction="row" spacing={1.5}>
            <Button fullWidth variant="outlined" onClick={onClose}>Close</Button>
            <Button
              fullWidth
              variant="contained"
              disabled={!canVerify || verifyPending}
              onClick={submitVerification}
            >
              {verifyPending ? 'Verifying…' : 'Verify'}
            </Button>
          </Stack>
        ) : (
          <Button fullWidth variant="outlined" onClick={onClose}>Close</Button>
        )}
      </Box>
    </Drawer>
  );
}
