import { useEffect, useState } from 'react';
import {
  Alert, Box, Button, CircularProgress, Stack, TextField, Typography,
} from '@mui/material';
import ContentCopyIcon from '@mui/icons-material/ContentCopy';
import DownloadIcon from '@mui/icons-material/Download';
import LinkIcon from '@mui/icons-material/Link';
import SendIcon from '@mui/icons-material/Send';
import { fetchDownloadUrl } from '../../api/documents.js';
import { DocumentUploader } from '../../components/DocumentUploader.jsx';
import { useToast } from '../../components/ToastProvider.jsx';
import { tokens, fonts } from '../../theme/theme.js';
import { emailFieldProps, isValidEmail } from '../../utils/email.js';
import { formatDateTime } from '../../utils/formatters.js';
import { eivDisplay, eivLines } from './eivDisplay.js';
import { useCreateEivLink, useEivView, useEmailEivLink } from './useEiv.js';

/**
 * Remote identity checks for one individual: send a link, and read the result that comes back.
 *
 * <p>On a past version of the deal it lists the reports that version was signed off with, which are
 * kept with its documents. Nothing about links is shown there.
 */
export function NodeEchecksTab({ dealId, node, version = null }) {
  const q = useEivView(dealId, node?.id, { enabled: !version });

  if (version) return <VersionReports node={node} version={version} />;
  if (q.isLoading) return <Stack alignItems="center" sx={{ py: 3 }}><CircularProgress size={22} /></Stack>;
  if (q.isError) return <Alert severity="error">Could not load the identity checks for this owner. Try again shortly.</Alert>;

  const { enabled, canCreateLink, latest, history } = q.data;
  // A replaced link never led to anything, so it says nothing about this person.
  const earlier = history.slice(1).filter((c) => c.status !== 'CANCELLED');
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

      {latest && <CheckCard check={latest} dealId={dealId} node={node} />}
      {canCreateLink && <CreateLink dealId={dealId} node={node} latest={latest} />}

      {earlier.length > 0 && (
        <Box>
          <Typography sx={{ fontSize: '0.9rem', fontWeight: 600, color: tokens.ink, mb: 1 }}>Earlier checks</Typography>
          <Stack spacing={1}>
            {earlier.map((c) => <PastCheck key={c.id} check={c} />)}
          </Stack>
        </Box>
      )}
    </Stack>
  );
}

function CheckCard({ check, dealId, node }) {
  useTickAt(check.status === 'PENDING' ? check.linkExpiresAt : null);
  const d = eivDisplay(check);
  const done = check.status === 'COMPLETED' && check.outcome !== 'ALTERNATIVE_REQUESTED';
  return (
    <Box sx={{ p: 2, borderRadius: 2, backgroundColor: d.wash, border: `1px solid ${d.border}` }}>
      <Stack spacing={1}>
        <Typography sx={{ fontSize: '0.95rem', fontWeight: 600, color: d.text }}>{d.label}</Typography>
        {d.detail && <Typography variant="body2" sx={{ color: tokens.ink }}>{d.detail}</Typography>}

        {check.linkUrl && <CopyLink url={check.linkUrl} expiresAt={check.linkExpiresAt} />}
        {/* Keyed on the check: a new link starts from the person's address again. */}
        {check.linkUrl && <EmailLink key={check.id} check={check} dealId={dealId} node={node} />}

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

/** Sends the link to the person from AMLDOCK. Once per link: after that only a new link can be sent. */
function EmailLink({ check, dealId, node }) {
  const saved = node.person?.email ?? '';
  const [typed, setTyped] = useState(saved);
  const send = useEmailEivLink(dealId, node.id);
  const { showToast } = useToast();
  const sent = Boolean(check.emailedAt);
  const email = sent ? check.emailedTo : typed;

  const submit = async (e) => {
    e.preventDefault();
    if (sent || send.isPending || !isValidEmail(typed)) return;
    try {
      await send.mutateAsync({ checkId: check.id, email: typed.trim() });
      showToast({ severity: 'success', message: `Link emailed to ${typed.trim()}` });
    } catch (err) {
      showToast({ severity: 'error', message: err.response?.data?.message || 'Could not send the email' });
    }
  };

  const hint = sent
    ? `Sent ${formatDateTime(check.emailedAt)}. Create a new link to send another.`
    : typed.trim() && typed.trim() !== saved
      ? 'This address will also be saved to their details.'
      : 'AMLDOCK can email each link once.';
  return (
    <Stack component="form" noValidate direction="row" spacing={1} alignItems="flex-start" onSubmit={submit} sx={{ pt: 1 }}>
      <TextField size="small" fullWidth label="Email address" type="email" value={email}
        disabled={sent || send.isPending} onChange={(e) => setTyped(e.target.value)}
        {...emailFieldProps(email, hint)} />
      <Button type="submit" variant="contained" startIcon={<SendIcon />} sx={{ flexShrink: 0 }}
        disabled={sent || send.isPending || !isValidEmail(typed)}>
        {sent ? 'Email sent' : send.isPending ? 'Sending…' : 'Send email'}
      </Button>
    </Stack>
  );
}

function CreateLink({ dealId, node, latest }) {
  const create = useCreateEivLink(dealId, node.id);
  const { showToast } = useToast();
  const replaces = latest?.status === 'PENDING' && latest.linkUrl;
  const submit = async () => {
    try {
      const { latest: made } = await create.mutateAsync();
      showToast({ severity: 'success', message: `Link created. It works until ${formatDateTime(made.linkExpiresAt)}.` });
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
    check.requestedBy && `Link created by ${check.requestedBy}`,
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
