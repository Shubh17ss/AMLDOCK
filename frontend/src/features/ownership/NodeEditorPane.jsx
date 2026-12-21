import { useEffect, useMemo, useState } from 'react';
import { createPortal } from 'react-dom';
import {
  Alert, Box, Button, Divider, Stack, TextField, Typography,
} from '@mui/material';
import DeleteOutlineIcon from '@mui/icons-material/DeleteOutline';
import { ACCEPTED_DOCUMENT_TYPES } from '../../api/ownership.js';
import { NodeFormFields, buildNodePayload } from './NodeFormFields.jsx';
import { DocumentUploader } from '../../components/DocumentUploader.jsx';
import { useToast } from '../../components/ToastProvider.jsx';
import { ParkedPanel } from '../deal/review/ParkedPanel.jsx';
import { isVerified } from './verificationDisplay.js';

/**
 * Editor for a selected ownership node. Lets the user:
 *   - rename / patch type-specific fields
 *   - inspect the incoming edge and edit its percentage / role
 *   - delete the node (with cascade confirm if it has edges)
 * Documents is a placeholder for M8. Verification has its own component - the drawer renders
 * NodeVerificationTab instead of this pane on that tab. The Details actions are portalled into
 * the drawer footer (see `actionsContainer`) so they stay in view while the form scrolls.
 */
export function NodeEditorPane({
  tree, selectedNodeId, useTree, onRequestDelete, dealId,
  /** Whether the owner is on the other party's structure. Its evidence stays on that side. */
  onCounterparty = false,
  /** Which panel to show. Owned by NodeDrawer, which draws the tab strip. */
  tab = 'details',
  /**
   * Read-only viewers still see the whole owner — what has been recorded about them and what
   * evidence is filed — they just cannot change any of it.
   */
  readOnly = false,
  /**
   * Whether this viewer may add evidence. Separate from readOnly because the upload rule is wider
   * than the edit rule (DealLifecycleService.canUploadDocuments): branch staff add documents to a
   * deal they cannot otherwise change. Defaults to !readOnly.
   */
  canUpload,
  /**
   * Set when the screen is showing a past version of the deal: `{ dealId, versionNo, documents }`.
   * Everything document-shaped below then reads from the snapshot rather than from the live deal,
   * so a version does not quietly show files added — or hide files deleted — since it was signed
   * off. Null on the live deal.
   */
  version = null,
  /**
   * The drawer footer's slot for the Details actions. Remove and Update are drawn there rather
   * than under the form, so a long form never has to be scrolled to its end to save it. Null
   * leaves them out, as on every tab but an editable Details.
   */
  actionsContainer = null,
  /** Closes the drawer. Shown beside Update, because the footer it replaces held the only Close. */
  onClose,
}) {
  const [form, setForm] = useState(null);
  const [edgeForm, setEdgeForm] = useState({ percentage: '' });
  const [error, setError] = useState(null);
  const { showToast } = useToast();

  const selected = useMemo(
    () => tree?.nodes?.find((n) => n.id === selectedNodeId) ?? null,
    [tree, selectedNodeId],
  );

  const incomingEdge = useMemo(
    () => tree?.edges?.find((e) => e.childNodeId === selectedNodeId) ?? null,
    [tree, selectedNodeId],
  );

  // Hydrate the form when selection changes
  useEffect(() => {
    if (selected) {
      setForm({
        nodeType: selected.nodeType,
        displayName: selected.displayName,
        dateOfBirth: selected.dateOfBirth ?? '',
        idDocumentType: selected.idDocumentType ?? '',
        idDocumentNumber: selected.idDocumentNumber ?? '',
        idDocumentCountry: selected.idDocumentCountry ?? '',
        businessNumber: selected.businessNumber ?? '',
        jurisdictionCountry: selected.jurisdictionCountry ?? null,
        companyHasConstitution: selected.companyHasConstitution ?? false,
        nomineeStatus: selected.nomineeStatus ?? 'NOT_ASKED',
        sourceOfFunds: selected.sourceOfFunds ?? '',
        // null, not false: these four feed the risk score, and a defaulted No is a negative
        // answer nobody gave sitting in a record that says the risk was assessed. The Risk tab
        // lists an unanswered one as outstanding and refuses the approval until it is answered.
        companyComplexOwnership: selected.companyComplexOwnership ?? null,
        companyPersonalAssets: selected.companyPersonalAssets ?? null,
        companyNewDeveloper: selected.companyNewDeveloper ?? null,
        companyNumber: selected.companyNumber ?? '',
        incorporationDate: selected.incorporationDate ?? '',
        registeredOffice: selected.registeredOffice ?? '',
        trustType: selected.trustType ?? '',
        trustDiscretionary: selected.trustDiscretionary ?? null,
        trustHoldingComplexity: selected.trustHoldingComplexity ?? '',
        personRoles: selected.personRoles ?? [],
        propertyPercentage: selected.propertyPercentage ?? '',
        reference: selected.reference ?? '',
        notes: selected.notes ?? '',
        // The shared record behind an individual. Absent on every entity type.
        person: selected.person
          ? {
            email: selected.person.email ?? '',
            phoneCountry: selected.person.phoneCountry ?? null,
            phoneNumber: selected.person.phoneNumber ?? '',
            occupation: selected.person.occupation ?? '',
            sourceOfFunds: selected.person.sourceOfFunds ?? '',
            countryOfResidence: selected.person.countryOfResidence ?? null,
            physicalAddress: selected.person.physicalAddress ?? '',
          }
          : null,
      });
      setError(null);
    } else {
      setForm(null);
    }
  }, [selected?.id]);

  // A version carries the deal's whole document set; this node's share of it is that set filtered
  // the way the server filters the live one — the node's own files, plus the ID scans of the
  // person behind it, which hang off the person rather than the node. Null on the live deal,
  // where DocumentUploader fetches for itself.
  const versionNodeDocs = version && selected
    ? (version.documents ?? []).filter((d) => d.ownershipNodeId === selected.id
        || (selected.beneficialOwnerId != null && d.beneficialOwnerId === selected.beneficialOwnerId))
    : null;

  useEffect(() => {
    setEdgeForm({ percentage: incomingEdge?.percentage ?? '' });
  }, [incomingEdge?.id]);

  if (!selected || !form) return null;

  const saveDetails = async () => {
    setError(null);
    try {
      // The deal is refetched too — useOwnershipTree invalidates it on every node write, since
      // the answers on this form feed its risk rating.
      await useTree.updateNode.mutateAsync({ nodeId: selected.id, payload: buildNodePayload(form) });
      // The share held in the parent rides on the same Update. Only written when it changed, so a
      // plain details edit costs one request.
      const percentage = edgeForm.percentage === '' ? null : Number(edgeForm.percentage);
      if (incomingEdge && percentage !== (incomingEdge.percentage ?? null)) {
        await useTree.updateEdge.mutateAsync({
          edgeId: incomingEdge.id,
          // No role in the payload. updateEdge reads a null role as "leave alone".
          payload: { percentage },
        });
      }
      showToast({ severity: 'success', message: 'Deal updated' });
    } catch (err) {
      setError(err.response?.data?.message || 'Failed to save');
    }
  };

  const saving = useTree.updateNode.isPending || useTree.updateEdge.isPending;

  // Hands off to the same dialog the row's kebab opens, rather than deleting from here.
  //
  // This used to attempt the delete, read the server's "node has N edges" refusal, and escalate to
  // a window.confirm offering to force it. That warned about the wrong thing: the edges were never
  // the cost, the nodes underneath were — and forcing it left them behind as orphans anyway. The
  // dialog counts what is actually going before anything is attempted.
  const handleDelete = () => onRequestDelete?.(selected.id);

  return (
    <Box>
      {error && <Alert severity="error" sx={{ mb: 2 }} onClose={() => setError(null)}>{error}</Alert>}

      {/* None of the tabs below scrolls on its own. This pane used to be a fixed-height panel and
          kept the scrolling; inside the drawer the body already scrolls, and an `overflow` box here
          clips whatever sits above its content edge — which is exactly where an outlined field
          draws its floating label. That was the chopped heading on each tab's first field. */}
      {tab === 'details' && (
        // A disabled <fieldset> natively disables every control inside it. That reaches
        // NodeFormFields' inputs without threading a `disabled` prop through each of them, and
        // it cannot be got around by a control this file does not know about.
        <Stack
          spacing={3}
          component="fieldset"
          disabled={readOnly}
          sx={{ border: 0, p: 0, m: 0, minWidth: 0 }}
        >
          <NodeFormFields
            value={form}
            onChange={setForm}
            includeTypeSelector={false}
            nested={Boolean(incomingEdge)}
          />

          {/* Top of the chain — nothing owns it, so its share is of the property itself. Drawn at
              the foot of the form like the nested owner's shareholding below, so the two
              ownership figures sit in the same place whichever one a node has.

              Nothing checks that the top-level shares add up to 100. A structure under review is
              routinely part-answered, and refusing to record what the client actually said would
              be worse than a register that does not balance. */}
          {!incomingEdge && (
            <>
              <Divider />
              <Typography variant="subtitle2">Beneficial Ownership</Typography>
              <TextField label="Percentage" type="number" inputProps={{ min: 0, max: 100, step: 0.01 }}
                value={form.propertyPercentage ?? ''}
                onChange={(e) => setForm((f) => ({ ...f, propertyPercentage: e.target.value }))}
                sx={{ width: 180 }} />
            </>
          )}

          {incomingEdge && (
            <>
              <Divider />
              {/* Named for what it records rather than for the edge that holds it: the share
                  this node holds in the parent above. "Link from parent" described the data
                  model, which is not the question anyone is answering here. */}
              <Typography variant="subtitle2">Voting Rights / Shareholding</Typography>
              {/* Percentage only. The edge used to carry a Link role as well, which was a second
                  answer to the question Type already asks on the node itself. */}
              <TextField label="Percentage" type="number" inputProps={{ min: 0, max: 100, step: 0.01 }}
                value={edgeForm.percentage}
                onChange={(e) => setEdgeForm((p) => ({ ...p, percentage: e.target.value }))}
                sx={{ width: 180 }} />
            </>
          )}
        </Stack>
      )}

      {tab === 'details' && !readOnly && actionsContainer && createPortal(
        <>
          {/* Type and the shareholding % don't count — they say where the owner sits, not
              who they are — hence "details" rather than "anything". */}
          {isVerified(selected.verificationStatus) && (
            <Typography variant="caption" component="p" sx={{ color: 'var(--cl-warn-text)', mb: 1 }}>
              Saving changes to this owner&apos;s details will clear their verification.
            </Typography>
          )}
          <Stack direction="row" spacing={1.5} alignItems="center">
            <Button variant="outlined" color="error" startIcon={<DeleteOutlineIcon />}
              onClick={handleDelete} sx={{ flex: { xs: 1, sm: 'none' } }}>
              Remove from structure
            </Button>
            <Box sx={{ flexGrow: 1, display: { xs: 'none', sm: 'block' } }} />
            <Button variant="outlined" onClick={onClose} sx={{ flex: { xs: 1, sm: 'none' } }}>
              Close
            </Button>
            <Button variant="contained" onClick={saveDetails}
              disabled={saving} sx={{ flex: { xs: 1, sm: 'none' }, minWidth: 110 }}>
              {saving ? 'Saving…' : 'Update'}
            </Button>
          </Stack>
        </>,
        actionsContainer,
      )}

      {tab === 'documents' && (
        <Stack spacing={1.5}>
          {/* This tab is the node's own file and nothing else. The deal's whole document set used
              to sit underneath it, which meant reading about one party showed you every file on
              the deal; it now lives on the deal, where a reader already goes to ask what the deal
              is. The ID scans below are the exception that proves the rule — they are linked to
              the person rather than to this node, and they are still this node's evidence. This
              is the only place they are listed, so it is also where they are deleted. */}
          <DocumentUploader
            dealId={dealId}
            ownershipNodeId={selected.id}
            beneficialOwnerId={selected.beneficialOwnerId ?? null}
            allowedTypes={ACCEPTED_DOCUMENT_TYPES[selected.nodeType]}
            canUpload={canUpload ?? !readOnly}
            frozenDocuments={versionNodeDocs}
            version={version}
            // Every other owner on this deal; the uploader narrows it to those whose type takes
            // the document. Not on a version, which already turns off every write.
            moveTargets={versionNodeDocs ? null
              : (tree?.nodes ?? []).filter((n) => n.id !== selected.id)}
            // The property's documents are the client's side of the file; the server refuses a
            // move across, so it is not offered from the other party.
            canMoveToProperty={!versionNodeDocs && !onCounterparty}
          />
        </Stack>
      )}

      {/* PEP has its own tab component, drawn by NodeDrawer. */}
      {tab === 'echecks' && (
        <ParkedPanel title="Electronic checks">
          Identity and address verification against external registers will run from here, with each result kept against this node as evidence.
        </ParkedPanel>
      )}

    </Box>
  );
}
