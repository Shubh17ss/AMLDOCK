import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Alert, Box, Button, Chip, Dialog, DialogActions, DialogContent, DialogTitle, Paper, Stack,
  Table, TableBody, TableCell, TableContainer, TableHead, TableRow, TextField, Typography,
} from '@mui/material';
import SendRoundedIcon from '@mui/icons-material/SendRounded';
import {
  announcementAudienceCount, createAnnouncement, endAnnouncementBanner, listAnnouncements,
} from '../api/announcements.js';
import { useToast } from '../components/ToastProvider.jsx';
import { tokens } from '../theme/theme.js';
import { formatDateTime } from '../utils/formatters.js';

const MAX_TITLE = 150;
const MAX_MESSAGE = 5000;
const EMPTY = { title: '', message: '', until: '' };

const BANNER = {
  LIVE: { label: 'Banner live', color: 'success' },
  ENDED: { label: 'Banner ended', color: 'default' },
  EXPIRED: { label: 'Banner expired', color: 'default' },
};

/**
 * Platform console › Notify: one notice to every active AMLDOCK user — a known bug, planned
 * maintenance — emailed to each of them and shown as a banner in the app until they close it.
 */
export function PlatformNotifyPage() {
  const qc = useQueryClient();
  const { showToast } = useToast();
  const [form, setForm] = useState(EMPTY);
  const [confirming, setConfirming] = useState(false);
  const [error, setError] = useState(null);

  const historyQ = useQuery({
    queryKey: ['announcements', 'history'],
    queryFn: listAnnouncements,
    // Keep the delivery counts moving while emails are still going out.
    refetchInterval: (query) => ((query.state.data ?? []).some((a) => a.pending > 0) ? 10_000 : false),
  });
  const audienceQ = useQuery({
    queryKey: ['announcements', 'audience'],
    queryFn: announcementAudienceCount,
    enabled: confirming,
    staleTime: 0,
  });

  const set = (k, max) => (e) => { setForm((f) => ({ ...f, [k]: max ? e.target.value.slice(0, max) : e.target.value })); setError(null); };
  const ready = form.title.trim().length >= 3 && form.message.trim().length >= 3;
  const untilIso = form.until ? new Date(form.until).toISOString() : null;

  const sendMut = useMutation({
    mutationFn: () => createAnnouncement({ title: form.title.trim(), message: form.message.trim(), bannerUntil: untilIso }),
    onSuccess: (a) => {
      showToast({ severity: 'success', message: `Notice sent — emailing ${a.recipientCount} user${a.recipientCount === 1 ? '' : 's'}` });
      setConfirming(false);
      setForm(EMPTY);
      qc.invalidateQueries({ queryKey: ['announcements'] });
    },
    onError: (e) => {
      setConfirming(false);
      setError(e.response?.data?.fieldErrors?.[0]?.message || e.response?.data?.message || 'That didn’t go through. Try again.');
    },
  });

  const endMut = useMutation({
    mutationFn: (id) => endAnnouncementBanner(id),
    onSuccess: () => { showToast({ severity: 'success', message: 'Banner ended' }); qc.invalidateQueries({ queryKey: ['announcements'] }); },
    onError: (e) => showToast({ severity: 'error', message: e.response?.data?.message || 'That didn’t go through. Try again.' }),
  });

  const history = historyQ.data ?? [];

  return (
    <Stack spacing={3}>
      <Box>
        <Typography variant="h4" sx={{ fontWeight: 800, letterSpacing: '-0.03em', color: tokens.ink }}>
          Notify everyone
        </Typography>
        <Typography sx={{ fontSize: '0.9rem', color: tokens.muted, mt: 0.5 }}>
          A known bug, planned maintenance, anything every user should hear about. Each active user is
          emailed, and the notice shows as a banner at the top of the app until they close it.
        </Typography>
      </Box>

      <Paper variant="outlined" sx={{ p: { xs: 2, md: 3 }, borderRadius: 3 }}>
        <Stack spacing={2}>
          <TextField
            label="Title"
            required
            fullWidth
            value={form.title}
            onChange={set('title', MAX_TITLE)}
            placeholder="e.g. Planned maintenance on Saturday 9–10pm"
            helperText={`${form.title.length} / ${MAX_TITLE}`}
            slotProps={{ formHelperText: { sx: { textAlign: 'right' } } }}
          />
          <TextField
            label="Message"
            required
            fullWidth
            multiline
            minRows={5}
            value={form.message}
            onChange={set('message', MAX_MESSAGE)}
            placeholder="What is happening, when, and what users should do."
            helperText={`${form.message.length} / ${MAX_MESSAGE}`}
            slotProps={{ formHelperText: { sx: { textAlign: 'right' } } }}
          />
          <TextField
            label="Show the banner until (optional)"
            type="datetime-local"
            value={form.until}
            onChange={set('until')}
            helperText="Leave empty to keep the banner up until you end it."
            slotProps={{ inputLabel: { shrink: true } }}
            sx={{ maxWidth: 320 }}
          />
          {error && <Alert severity="error">{error}</Alert>}
          <Box>
            <Button variant="contained" startIcon={<SendRoundedIcon />} disabled={!ready || sendMut.isPending}
                    onClick={() => setConfirming(true)}>
              Send to everyone
            </Button>
          </Box>
        </Stack>
      </Paper>

      <Box>
        <Typography variant="h6" sx={{ fontWeight: 700, color: tokens.ink, mb: 1.5 }}>Sent notices</Typography>
        {historyQ.isError && <Alert severity="error">Failed to load sent notices.</Alert>}
        {historyQ.isSuccess && history.length === 0 && <Alert severity="info">Nothing sent yet.</Alert>}
        {history.length > 0 && (
          <TableContainer component={Paper}>
            <Table size="small">
              <TableHead>
                <TableRow>
                  <TableCell>Sent</TableCell>
                  <TableCell sx={{ minWidth: 280 }}>Notice</TableCell>
                  <TableCell>Emails</TableCell>
                  <TableCell>Banner</TableCell>
                  <TableCell align="right">Actions</TableCell>
                </TableRow>
              </TableHead>
              <TableBody>
                {history.map((a) => (
                  <TableRow key={a.id} hover sx={{ verticalAlign: 'top' }}>
                    <TableCell sx={{ whiteSpace: 'nowrap' }}>
                      <Typography variant="body2">{formatDateTime(a.createdAt)}</Typography>
                      <Typography variant="caption" sx={{ color: tokens.muted }}>{a.createdByName}</Typography>
                    </TableCell>
                    <TableCell>
                      <Typography variant="body2" sx={{ fontWeight: 700 }}>{a.title}</Typography>
                      <Typography variant="body2" sx={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere', color: tokens.muted }}>
                        {a.message}
                      </Typography>
                    </TableCell>
                    <TableCell sx={{ whiteSpace: 'nowrap' }}>
                      <Typography variant="body2">{a.sent} of {a.recipientCount} sent</Typography>
                      {a.pending > 0 && <Typography variant="caption" component="div" sx={{ color: tokens.muted }}>{a.pending} sending…</Typography>}
                      {a.failed > 0 && <Typography variant="caption" component="div" sx={{ color: 'error.main' }}>{a.failed} failed</Typography>}
                    </TableCell>
                    <TableCell sx={{ whiteSpace: 'nowrap' }}>
                      <Chip size="small" variant="outlined" color={BANNER[a.bannerStatus]?.color} label={BANNER[a.bannerStatus]?.label} />
                      {a.bannerStatus === 'LIVE' && a.bannerUntil && (
                        <Typography variant="caption" component="div" sx={{ color: tokens.muted, mt: 0.5 }}>
                          until {formatDateTime(a.bannerUntil)}
                        </Typography>
                      )}
                    </TableCell>
                    <TableCell align="right" sx={{ whiteSpace: 'nowrap' }}>
                      {a.bannerStatus === 'LIVE' && (
                        <Button size="small" color="error" disabled={endMut.isPending} onClick={() => endMut.mutate(a.id)}>
                          End banner
                        </Button>
                      )}
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </TableContainer>
        )}
      </Box>

      <Dialog open={confirming} onClose={sendMut.isPending ? undefined : () => setConfirming(false)} maxWidth="xs" fullWidth>
        <DialogTitle>Send this notice to everyone?</DialogTitle>
        <DialogContent>
          <Typography variant="body2">
            {audienceQ.isSuccess
              ? `${audienceQ.data} active user${audienceQ.data === 1 ? '' : 's'} will be emailed “${form.title.trim()}”, and it will show as a banner in the app${untilIso ? ` until ${formatDateTime(untilIso)}` : ' until you end it'}.`
              : 'Counting active users…'}
          </Typography>
          <Typography variant="body2" sx={{ color: tokens.muted, mt: 1.5 }}>
            An email can’t be recalled once it has gone out.
          </Typography>
        </DialogContent>
        <DialogActions sx={{ px: 3, pb: 2.5 }}>
          <Button onClick={() => setConfirming(false)} disabled={sendMut.isPending}>Cancel</Button>
          <Button variant="contained" disabled={sendMut.isPending || !audienceQ.isSuccess} onClick={() => sendMut.mutate()}>
            {sendMut.isPending ? 'Sending…' : 'Send'}
          </Button>
        </DialogActions>
      </Dialog>
    </Stack>
  );
}
