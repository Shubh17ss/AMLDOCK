import { useEffect, useRef, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Box, Button, Dialog, DialogActions, DialogContent, DialogTitle, Stack, TextField, Typography,
} from '@mui/material';
import ContentCopyIcon from '@mui/icons-material/ContentCopy';
import LinkIcon from '@mui/icons-material/Link';
import SendIcon from '@mui/icons-material/Send';
import {
  createUploadLink, emailUploadLink, getUploadLink, stopUploadLink,
} from '../../../api/uploadLinks.js';
import { useToast } from '../../../components/ToastProvider.jsx';
import { tokens } from '../../../theme/theme.js';
import { emailFieldProps, isValidEmail } from '../../../utils/email.js';
import { formatDateTime } from '../../../utils/formatters.js';

const linkKey = (dealId) => ['uploadLink', dealId];
const messageOf = (err, fallback) => err.response?.data?.message || fallback;

/** "6 hours", "90 minutes". */
const duration = (minutes) => (minutes % 60 === 0
  ? `${minutes / 60} ${minutes === 60 ? 'hour' : 'hours'}` : `${minutes} minutes`);

/**
 * The deal's customer upload link: make one, send it, watch files arrive, stop it. One works at a
 * time. Shown only to someone who may add documents; the server holds the same rule.
 */
export function UploadLinkCard({ dealId }) {
  const qc = useQueryClient();
  const q = useQuery({
    queryKey: linkKey(dealId),
    queryFn: () => getUploadLink(dealId),
    enabled: Boolean(dealId),
    refetchInterval: (query) => (query.state.data?.link?.status === 'WORKING' ? 30_000 : false),
    refetchOnWindowFocus: true,
  });
  const link = q.data?.link;

  // A file that arrived while this was open belongs in the list below it.
  const seen = useRef(null);
  useEffect(() => {
    if (!link) return;
    const before = seen.current;
    seen.current = { id: link.id, received: link.received };
    if (before?.id === link.id && link.received > before.received) {
      qc.invalidateQueries({ queryKey: ['documents', dealId] });
    }
  }, [link, dealId, qc]);

  // The documents below don't depend on this, so a failure here says nothing rather than alarming.
  if (!q.data || !q.data.canCreate) return null;
  const { maxFiles, ttlMinutes } = q.data;
  const working = link?.status === 'WORKING';

  return (
    <Box
      component="section"
      aria-label="Customer upload link"
      sx={{ p: 2, borderRadius: '14px', border: `1px solid ${tokens.hairline}`, bgcolor: working ? tokens.blueWash : 'background.paper' }}
    >
      <Stack spacing={1.25}>
        <Typography sx={{ fontSize: '0.95rem', fontWeight: 600, color: tokens.ink }}>
          {working ? 'Customer upload link' : 'Ask your customer for documents'}
        </Typography>
        {working
          ? <WorkingLink key={link.id} dealId={dealId} link={link} />
          : (
            <>
              <Typography variant="body2" sx={{ color: tokens.muted }}>
                {link ? outcome(link) : `Send a link and they can upload up to ${maxFiles} files here, without an account. It works for ${duration(ttlMinutes)}.`}
              </Typography>
              <CreateButton dealId={dealId} again={Boolean(link)} ttlMinutes={ttlMinutes} />
            </>
          )}
      </Stack>
    </Box>
  );
}

function outcome(link) {
  const files = `${link.received} of ${link.maxFiles} files received.`;
  if (link.status === 'FULL') return `The last link is full: all ${link.maxFiles} files were received.`;
  if (link.status === 'STOPPED') return `The last link was stopped. ${files}`;
  return `The last link expired ${formatDateTime(link.expiresAt)}. ${files}`;
}

function useLinkMutation(dealId, mutationFn) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn,
    onSuccess: (view) => qc.setQueryData(linkKey(dealId), view),
    // Most refusals mean somebody else got there first: show what is true now.
    onError: () => qc.invalidateQueries({ queryKey: linkKey(dealId) }),
  });
}

function CreateButton({ dealId, again, ttlMinutes }) {
  const { showToast } = useToast();
  const create = useLinkMutation(dealId, () => createUploadLink(dealId));
  const submit = () => create.mutate(undefined, {
    onSuccess: () => showToast({ severity: 'success', message: `Link created. It works for ${duration(ttlMinutes)}.` }),
    onError: (err) => showToast({ severity: 'error', message: messageOf(err, 'Could not create the link') }),
  });
  return (
    <Box>
      <Button variant={again ? 'outlined' : 'contained'} startIcon={<LinkIcon />} disabled={create.isPending} onClick={submit}>
        {create.isPending ? 'Creating…' : again ? 'Create new link' : 'Create upload link'}
      </Button>
    </Box>
  );
}

function WorkingLink({ dealId, link }) {
  const { showToast } = useToast();
  const [stopping, setStopping] = useState(false);

  const copy = async () => {
    try {
      await navigator.clipboard.writeText(link.url);
      showToast({ severity: 'success', message: 'Link copied' });
    } catch {
      showToast({ severity: 'error', message: 'Could not copy. Select the link and copy it by hand.' });
    }
  };

  return (
    <>
      <Typography variant="body2" sx={{ color: tokens.ink }}>
        <strong>{link.received} of {link.maxFiles}</strong> files received. Works until {formatDateTime(link.expiresAt)}.
      </Typography>
      {link.url ? (
        <>
          <Stack direction="row" spacing={1}>
            <TextField size="small" fullWidth value={link.url} onFocus={(e) => e.target.select()}
              slotProps={{ htmlInput: { readOnly: true, 'aria-label': 'Customer upload link' } }} />
            <Button variant="contained" onClick={copy} startIcon={<ContentCopyIcon />} sx={{ flexShrink: 0 }}>Copy link</Button>
          </Stack>
          <EmailLink dealId={dealId} link={link} />
        </>
      ) : (
        <Typography variant="body2" sx={{ color: tokens.muted }}>
          This link can’t be shown again. Stop it to make a new one.
        </Typography>
      )}
      <Stack direction="row" alignItems="center" justifyContent="space-between" spacing={1}>
        <Typography variant="caption" sx={{ color: tokens.muted }}>
          Anyone with the link can upload, but not see or download anything.
          {link.createdBy && ` Created by ${link.createdBy}.`}
        </Typography>
        <Button size="small" color="error" onClick={() => setStopping(true)} sx={{ flexShrink: 0 }}>Stop link</Button>
      </Stack>
      {stopping && <StopDialog dealId={dealId} link={link} onClose={() => setStopping(false)} />}
    </>
  );
}

function EmailLink({ dealId, link }) {
  const { showToast } = useToast();
  const [typed, setTyped] = useState('');
  const send = useLinkMutation(dealId, (email) => emailUploadLink(dealId, link.id, email));
  const sent = Boolean(link.emailedAt);
  const email = sent ? link.emailedTo : typed;
  const blocked = sent || send.isPending;

  const submit = (e) => {
    e.preventDefault();
    const to = typed.trim();
    if (blocked || !isValidEmail(to)) return;
    send.mutate(to, {
      onSuccess: () => showToast({ severity: 'success', message: `Link emailed to ${to}` }),
      onError: (err) => showToast({ severity: 'error', message: messageOf(err, 'Could not send the email') }),
    });
  };

  const hint = sent
    ? `Sent ${formatDateTime(link.emailedAt)}. Wrong address? Stop the link and create a new one.`
    : 'AMLDOCK can email each link once.';
  return (
    <Stack component="form" noValidate direction="row" spacing={1} alignItems="flex-start" onSubmit={submit} sx={{ pt: 0.75 }}>
      <TextField size="small" fullWidth label="Customer’s email address" type="email" value={email}
        disabled={blocked} onChange={(e) => setTyped(e.target.value)} {...emailFieldProps(email, hint)} />
      <Button type="submit" variant="outlined" startIcon={<SendIcon />} sx={{ flexShrink: 0 }}
        disabled={blocked || !isValidEmail(typed)}>
        {sent ? 'Email sent' : send.isPending ? 'Sending…' : 'Send email'}
      </Button>
    </Stack>
  );
}

function StopDialog({ dealId, link, onClose }) {
  const { showToast } = useToast();
  const stop = useLinkMutation(dealId, () => stopUploadLink(dealId, link.id));
  const submit = () => stop.mutate(undefined, {
    onSuccess: () => showToast({ severity: 'success', message: 'Link stopped' }),
    onError: (err) => { showToast({ severity: 'error', message: messageOf(err, 'Could not stop the link') }); onClose(); },
  });
  return (
    <Dialog open onClose={stop.isPending ? undefined : onClose} maxWidth="xs" fullWidth>
      <DialogTitle>Stop this link?</DialogTitle>
      <DialogContent>
        <Typography variant="body2">
          Your customer won’t be able to upload with it any more. Files already received stay on the deal.
        </Typography>
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose} disabled={stop.isPending}>Cancel</Button>
        <Button color="error" variant="contained" onClick={submit} disabled={stop.isPending}>
          {stop.isPending ? 'Stopping…' : 'Stop link'}
        </Button>
      </DialogActions>
    </Dialog>
  );
}
