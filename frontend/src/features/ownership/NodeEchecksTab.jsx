import { useEffect, useState } from 'react';
import {
  Alert, Box, Button, CircularProgress, Stack, TextField, Typography,
} from '@mui/material';
import ContentCopyIcon from '@mui/icons-material/ContentCopy';
import DownloadIcon from '@mui/icons-material/Download';
import LinkIcon from '@mui/icons-material/Link';
import { fetchDownloadUrl } from '../../api/documents.js';
import { DocumentUploader } from '../../components/DocumentUploader.jsx';
import { useToast } from '../../components/ToastProvider.jsx';
import { tokens, fonts } from '../../theme/theme.js';
import { formatDateTime } from '../../utils/formatters.js';
import { eivDisplay, eivLines } from './eivDisplay.js';
import { useCreateEivLink, useEivView } from './useEiv.js';

/**
 * Remote identity checks for one owner: send a link, and read the result that comes back.
 *
 * <p>On a past version of the deal it lists the reports that version was signed off with, which are
 * kept with its documents. Nothing about links is shown there.
 */
export function NodeEchecksTab({ dealId, node, version = null }) {
  const individual = node?.nodeType === 'INDIVIDUAL';
  const q = useEivView(dealId, node?.id, { enabled: individual && !version });

  if (!individual) {
    return (
      <Note>
        Remote identity checks are for individuals. Open a person in this owner&apos;s structure to
        send them a link.
      </Note>
    );
  }
  if (version) return <VersionReports node={node} version={version} />;
  if (q.isLoading) return <Stack alignItems="center" sx={{ py: 3 }}><CircularProgress size={22} /></Stack>;
  if (q.isError) return <Alert severity="error">Could not load the identity checks for this owner. Try again shortly.</Alert>;

  const { enabled, canCreateLink, latest, history } = q.data;
  return (
    <Stack spacing={3} sx={{ minWidth: 0 }}>
      {!enabled && <Note>Remote identity checks are not switched on for this environment.</Note>}
      {enabled && !latest && (
        <Box sx={{ p: 2, borderRadius: 2, border: `1px solid ${tokens.hairline}` }}>
          <Typography sx={{ fontSize: '0.95rem', fontWeight: 600, color: tokens.ink }}>No remote identity check yet</Typography>
          <Typography variant="body2" sx={{ color: tokens.muted, mt: 0.5 }}>
            {canCreateLink
              ? 'Can’t meet this person? Send them a link to photograph their ID and record a short face video on their phone.'
              : 'A link can be sent while the deal is open, by the people working on it.'}
          </Typography>
        </Box>
      )}

      {latest && <CheckCard check={latest} />}
      {canCreateLink && <CreateLink dealId={dealId} node={node} latest={latest} />}

      {history.length > 1 && (
        <Box>
          <Typography sx={{ fontSize: '0.9rem', fontWeight: 600, color: tokens.ink, mb: 1 }}>Earlier checks</Typography>
          <Stack spacing={1}>
            {history.slice(1).map((c) => <PastCheck key={c.id} check={c} />)}
          </Stack>
        </Box>
      )}
    </Stack>
  );
}

function CheckCard({ check }) {
  useTickAt(check.status === 'PENDING' ? check.linkExpiresAt : null);
  const d = eivDisplay(check);
  const done = check.status === 'COMPLETED' && check.outcome !== 'ALTERNATIVE_REQUESTED';
  return (
    <Box sx={{ p: 2, borderRadius: 2, backgroundColor: d.wash, border: `1px solid ${d.border}` }}>
      <Stack spacing={1}>
        <Typography sx={{ fontSize: '0.95rem', fontWeight: 600, color: d.text }}>{d.label}</Typography>
        {d.detail && <Typography variant="body2" sx={{ color: tokens.ink }}>{d.detail}</Typography>}

        {check.linkUrl && <CopyLink url={check.linkUrl} expiresAt={check.linkExpiresAt} />}

        {done && (
          <Box component="dl" sx={{ m: 0, display: 'grid', gridTemplateColumns: 'minmax(110px, auto) 1fr', columnGap: 2, rowGap: 0.5 }}>
            {eivLines(check).map(([label, value, color]) => [
              <Typography key={`${label}-l`} component="dt" variant="body2" sx={{ color: tokens.muted }}>{label}</Typography>,
              <Typography key={`${label}-v`} component="dd" variant="body2" sx={{ m: 0, fontWeight: 600, color }}>{value}</Typography>,
            ])}
          </Box>
        )}
        {done && <ReportButton check={check} />}

        <Typography variant="caption" sx={{ fontFamily: fonts.mono, color: tokens.muted }}>
          {byline(check)}
        </Typography>
      </Stack>
    </Box>
  );
}

function CopyLink({ url, expiresAt }) {
  const { showToast } = useToast();
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(url);
      showToast({ severity: 'success', message: 'Link copied' });
    } catch {
      showToast({ severity: 'error', message: 'Could not copy. Select the link and copy it by hand.' });
    }
  };
  return (
    <Stack spacing={0.75}>
      <Stack direction="row" spacing={1}>
        <TextField size="small" fullWidth value={url} onFocus={(e) => e.target.select()}
          slotProps={{ htmlInput: { readOnly: true, 'aria-label': 'Identity check link' } }} />
        <Button variant="contained" onClick={copy} startIcon={<ContentCopyIcon />} sx={{ flexShrink: 0 }}>Copy link</Button>
      </Stack>
      <Typography variant="caption" sx={{ color: tokens.muted }}>
        They need to finish by {formatDateTime(expiresAt)}. Send it only to this person: anyone with the link can use it.
      </Typography>
    </Stack>
  );
}

function CreateLink({ dealId, node, latest }) {
  const create = useCreateEivLink(dealId, node.id);
  const { showToast } = useToast();
  const replaces = latest?.status === 'PENDING' && latest.linkUrl;
  const submit = async () => {
    try {
      await create.mutateAsync();
      showToast({ severity: 'success', message: 'Link created. It works for one hour.' });
    } catch (err) {
      showToast({ severity: 'error', message: err.response?.data?.message || 'Could not create the link' });
    }
  };
  return (
    <Box>
      <Button variant={latest ? 'outlined' : 'contained'} startIcon={<LinkIcon />} disabled={create.isPending} onClick={submit}>
        {create.isPending ? 'Creating…' : latest ? 'Create a new link' : 'Create link'}
      </Button>
      {replaces && (
        <Typography variant="caption" sx={{ display: 'block', color: tokens.muted, mt: 0.75 }}>
          The current link will stop working.
        </Typography>
      )}
    </Box>
  );
}

function ReportButton({ check }) {
  const { showToast } = useToast();
  if (check.documentId == null) return <Note>The report has been deleted.</Note>;
  const open = async () => {
    try {
      const { downloadUrl } = await fetchDownloadUrl(check.documentId);
      window.open(downloadUrl, '_blank', 'noopener,noreferrer');
    } catch (err) {
      showToast({ severity: 'error', message: err.response?.data?.message || 'Could not get the report' });
    }
  };
  return (
    <Box>
      <Button size="small" variant="outlined" startIcon={<DownloadIcon />} onClick={open}>Download report (PDF)</Button>
    </Box>
  );
}

function PastCheck({ check }) {
  const d = eivDisplay(check);
  return (
    <Box sx={{ p: 1.25, borderRadius: '10px', border: `1px solid ${tokens.hairline}` }}>
      <Typography sx={{ fontSize: '0.8rem', fontWeight: 700, color: d.text }}>{d.label}</Typography>
      <Typography variant="caption" sx={{ display: 'block', color: tokens.muted, mb: check.documentId != null ? 0.75 : 0 }}>
        {byline(check)}
      </Typography>
      {check.documentId != null && <ReportButton check={check} />}
    </Box>
  );
}

function VersionReports({ node, version }) {
  const reports = (version.documents ?? []).filter(
    (d) => d.ownershipNodeId === node.id && d.documentType === 'ELECTRONIC_ID_VERIFICATION_RESULT',
  );
  if (reports.length === 0) return <Note>This version was verified without an electronic identity check.</Note>;
  return (
    <DocumentUploader dealId={version.dealId} ownershipNodeId={node.id} canUpload={false}
      frozenDocuments={reports} version={version} />
  );
}

function byline(check) {
  return [
    check.requestedBy && `Link sent by ${check.requestedBy}`,
    `${check.completedAt ? 'finished' : 'created'} ${formatDateTime(check.completedAt ?? check.createdAt)}`,
  ].filter(Boolean).join(' · ');
}

/** Redraws once at `time`, so a link running out shows without waiting for the next poll. */
function useTickAt(time) {
  const [, tick] = useState(0);
  useEffect(() => {
    const wait = time ? new Date(time).getTime() - Date.now() : 0;
    if (wait <= 0) return undefined;
    const timer = setTimeout(() => tick((n) => n + 1), wait + 500);
    return () => clearTimeout(timer);
  }, [time]);
}

function Note({ children }) {
  return <Typography variant="body2" sx={{ color: tokens.muted }}>{children}</Typography>;
}
