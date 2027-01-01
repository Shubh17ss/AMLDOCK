import { Stack, Typography } from '@mui/material';
import { DEAL_DOCUMENT_TYPES } from '../../../api/documents.js';
import { DocumentUploader } from '../../../components/DocumentUploader.jsx';
import { UploadLinkCard } from './UploadLinkCard.jsx';
import { tokens } from '../../../theme/theme.js';

/**
 * The deal's own documents — the title, the agreement, what the property was valued at.
 *
 * <p>The counterpart to a node's Documents tab, and deliberately the same component underneath.
 * The deal used to have no document surface of its own: its whole file was bolted onto the bottom
 * of <em>every</em> party's tab as "Documents in this deal", so a reviewer reading about one owner
 * was shown everything on the deal, and a title document had nowhere of its own to go.
 *
 * <p>Scoped with `dealOnly`, which is what keeps the two surfaces from being the same list twice.
 * A party's evidence belongs on that party; what is left over is the deal's.
 *
 * @param version set when the screen is showing a past version: `{ dealId, versionNo, documents }`.
 *                The list is then the snapshot's rather than the live deal's, uploading is off —
 *                a file added into a version now was not part of the moment it records — and
 *                downloads go through the version, which is the only route that still serves a
 *                document deleted from the live deal since.
 * @param canUpload whether this viewer may add files; wider than the edit rule (branch staff may
 *                  add evidence to a deal they cannot otherwise change). Defaults to !readOnly.
 */
export function DealDocumentsPanel({ dealId, readOnly = false, canUpload, version = null, owners = [] }) {
  const mayUpload = canUpload ?? !readOnly;
  return (
    <Stack spacing={2.5}>
      {/* <Typography variant="caption" sx={{ color: tokens.muted }}>
        Files that belong to the deal itself rather than to any one party. A party's own evidence
        is filed against them, in the ownership structure.
      </Typography> */}

      {/* Not on a version: a link adds to the live deal. */}
      {mayUpload && !version && <UploadLinkCard dealId={dealId} />}

      <DocumentUploader
        dealId={dealId}
        dealOnly
        allowedTypes={DEAL_DOCUMENT_TYPES}
        canUpload={mayUpload}
        // `dealOnly` narrows this the same way it narrows the live list, so a version shows the
        // deal's own files rather than the whole snapshot.
        frozenDocuments={version?.documents ?? null}
        version={version}
        // The agent's recordings are notes, not evidence: they live in the Notes timeline.
        hideVoiceNotes
        // A property document can be moved onto one owner. Not on a version, which is read-only.
        moveTargets={version ? null : owners}
      />
    </Stack>
  );
}
