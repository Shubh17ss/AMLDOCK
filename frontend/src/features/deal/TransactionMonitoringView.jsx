import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Alert, Box, Button, Chip, Dialog, DialogActions, DialogContent, DialogTitle, IconButton, Paper,
  Stack, Table, TableBody, TableCell, TableContainer, TableHead, TableRow, TextField, Tooltip,
  Typography,
} from '@mui/material';
import ArrowForwardIcon from '@mui/icons-material/ArrowForward';
import EditOutlinedIcon from '@mui/icons-material/EditOutlined';
import AddIcon from '@mui/icons-material/Add';
import { editTransactionNote, getTransactionMonitoring } from '../../api/deals.js';
import { VersionChip } from './assurance/AssuranceDialog.jsx';
import { SkeletonTable } from '../../components/SkeletonTable.jsx';
import { useCurrency } from '../../dashboard/useCurrency.js';
import { dealStatusDot, dealStatusLabel } from '../../data/dealStatus.js';
import { tokens, fonts } from '../../theme/theme.js';
import { formatDateTimeNumeric } from '../../utils/formatters.js';

const VARIANCE = {
  WITHIN: { label: 'Within value', color: 'success' },
  BEYOND: { label: 'Beyond value', color: 'error' },
};

/**
 * The deal's transaction history: every move between Verified and Closed, newest first.
 *
 * <p>Driven by the moves, not the versions. A deal closed, unclosed to correct the sale and closed
 * again is three rows here and one version, and the version list could never say what each close
 * was worth. Each row carries the figures as they were at that moment — the server copies them
 * when the move is made — so a later re-close cannot rewrite an earlier one.
 *
 * <p>Both ends of a move open the version the deal stood on, which is where its evidence lives.
 *
 * <p>Rendered in place of the deal page's tabs, at `?view=transactions`, rather than over them: it
 * is a view of the deal in its own right, and having it in the URL lets the browser's Back return
 * to the deal details.
 *
 * <p>A reviewer may add a note to a move, or correct the one it was made with. The row then says
 * who last changed it; the text it replaced is in the audit log.
 *
 * Props: dealId, onOpenVersion(versionNo), canEditNotes
 */
export function TransactionMonitoringView({ dealId, onOpenVersion, canEditNotes = false }) {
  const money = useCurrency();
  const queryKey = ['deals', dealId, 'transaction-monitoring'];
  const q = useQuery({
    // Under ['deals', id] so the invalidations a close or unclose already makes refresh it.
    queryKey,
    queryFn: () => getTransactionMonitoring(dealId),
    enabled: Boolean(dealId),
  });
  const rows = q.data ?? [];
  // The row whose note is open for editing, or null.
  const [editing, setEditing] = useState(null);

  return (
    <Stack spacing={2}>
      <Box>
        <Typography sx={{ fontFamily: fonts.display, fontSize: '1.3rem', color: tokens.ink }}>
          Transaction monitoring
        </Typography>
        <Typography sx={{ fontSize: '0.88rem', color: tokens.muted, mt: 0.25 }}>
          Every move between Verified and Closed, newest first. Select a status to open the version
          the deal stood on.
        </Typography>
      </Box>

      <Box>
        {q.isError && <Alert severity="error">Couldn’t load the history. Try again.</Alert>}
        {q.isLoading && <SkeletonTable rows={3} columns={6} />}
        {q.isSuccess && rows.length === 0 && (
          <Paper variant="outlined" sx={{ py: 6, textAlign: 'center', color: tokens.muted }}>
            This deal hasn’t been closed yet.
          </Paper>
        )}
        {q.isSuccess && rows.length > 0 && (
          // Scrolls sideways on a phone rather than squeezing six columns into one.
          <TableContainer component={Paper} sx={{ overflowX: 'auto' }}>
            <Table size="small" sx={{ minWidth: 900 }}>
              <TableHead>
                <TableRow>
                  <TableCell>Transaction Version</TableCell>
                  <TableCell>Movement</TableCell>
                  <TableCell>Appraised value</TableCell>
                  <TableCell>Closing value</TableCell>
                  <TableCell>Variance</TableCell>
                  <TableCell>Notes</TableCell>
                </TableRow>
              </TableHead>
              <TableBody>
                {rows.map((r) => (
                  <TableRow key={r.id} sx={{ verticalAlign: 'top' }}>
                    {/* The version the deal stood on for this move. Absent for a move recorded
                        without one — an override close, say. */}
                    <TableCell sx={{ whiteSpace: 'nowrap' }}>
                      {r.versionNo != null
                        ? <VersionChip no={r.versionNo}
                                       onClick={onOpenVersion ? () => onOpenVersion(r.versionNo) : undefined} />
                        : <Typography component="span" sx={{ color: tokens.muted }}>—</Typography>}
                    </TableCell>
                    <TableCell sx={{ whiteSpace: 'nowrap' }}>
                      <Stack direction="row" spacing={1.25} alignItems="flex-start">
                        <StatusStamp status={r.fromStatus} at={r.fromAt} versionNo={r.versionNo} onOpen={onOpenVersion} />
                        <ArrowForwardIcon sx={{ fontSize: '1rem', color: tokens.muted, mt: 0.25 }} />
                        <StatusStamp status={r.toStatus} at={r.occurredAt} versionNo={r.versionNo} onOpen={onOpenVersion} />
                      </Stack>
                    </TableCell>
                    <TableCell sx={{ whiteSpace: 'nowrap' }}>
                      {r.valuationMin != null || r.valuationMax != null
                        ? money.dealRange({ valuationMin: r.valuationMin, valuationMax: r.valuationMax })
                        : '—'}
                    </TableCell>
                    <TableCell sx={{ whiteSpace: 'nowrap' }}>
                      <ClosingValue row={r} format={money.format} />
                    </TableCell>
                    <TableCell>
                      {VARIANCE[r.variance]
                        ? <Chip size="small" label={VARIANCE[r.variance].label} color={VARIANCE[r.variance].color} />
                        : <Typography component="span" sx={{ color: tokens.muted }}>—</Typography>}
                    </TableCell>
                    <TableCell sx={{ maxWidth: 320 }}>
                      <Stack direction="row" spacing={0.5} alignItems="flex-start">
                        <Box sx={{ flex: 1, minWidth: 0 }}>
                          <Notes row={r} />
                        </Box>
                        {canEditNotes && (
                          <Tooltip title={r.note ? 'Edit note' : 'Add note'}>
                            <IconButton size="small" aria-label={r.note ? 'Edit note' : 'Add note'}
                                        onClick={() => setEditing(r)} sx={{ mt: -0.5 }}>
                              {r.note
                                ? <EditOutlinedIcon sx={{ fontSize: '1rem' }} />
                                : <AddIcon sx={{ fontSize: '1rem' }} />}
                            </IconButton>
                          </Tooltip>
                        )}
                      </Stack>
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </TableContainer>
        )}
      </Box>

      {editing && (
        <EditNoteDialog dealId={dealId} row={editing} queryKey={queryKey} onClose={() => setEditing(null)} />
      )}
    </Stack>
  );
}

/**
 * Adds or corrects a move's note. Saving an empty note clears it. The endpoint returns the
 * refreshed history, so the cache is seeded rather than refetched.
 */
function EditNoteDialog({ dealId, row, queryKey, onClose }) {
  const qc = useQueryClient();
  const [text, setText] = useState(row.note ?? '');
  const [error, setError] = useState(null);
  const mut = useMutation({
    mutationFn: () => editTransactionNote(dealId, row.id, text),
    onSuccess: (list) => {
      qc.setQueryData(queryKey, list);
      onClose();
    },
    onError: (e) => setError(e.response?.data?.message || 'The note didn’t save. Try again.'),
  });
  const unchanged = text.trim() === (row.note ?? '').trim();

  return (
    // Closing mid-save would leave the reviewer unsure whether it happened.
    <Dialog open onClose={mut.isPending ? undefined : onClose} maxWidth="sm" fullWidth>
      <DialogTitle>{row.note ? 'Edit note' : 'Add note'}</DialogTitle>
      <DialogContent>
        <Typography variant="body2" sx={{ color: tokens.muted, mb: 1.5 }}>
          {dealStatusLabel(row.fromStatus)} → {dealStatusLabel(row.toStatus)},{' '}
          {formatDateTimeNumeric(row.occurredAt) ?? '—'}. The text it replaces is kept in the audit log.
        </Typography>
        <TextField
          autoFocus
          fullWidth
          multiline
          minRows={3}
          maxRows={10}
          value={text}
          onChange={(e) => setText(e.target.value)}
          placeholder="Leave empty to clear the note"
          inputProps={{ maxLength: 4000 }}
          helperText={`${text.length}/4000`}
          disabled={mut.isPending}
        />
        {error && <Alert severity="error" sx={{ mt: 2 }}>{error}</Alert>}
      </DialogContent>
      <DialogActions sx={{ px: 3, pb: 2 }}>
        <Button onClick={onClose} disabled={mut.isPending}>Cancel</Button>
        <Button
          variant="contained"
          onClick={() => { setError(null); mut.mutate(); }}
          disabled={mut.isPending || unchanged}
        >
          {mut.isPending ? 'Saving…' : 'Save'}
        </Button>
      </DialogActions>
    </Dialog>
  );
}

/**
 * A status label and the moment the deal reached it. The label opens the version, styled like the
 * register's links: ink at rest, the status colour and an underline on hover.
 */
function StatusStamp({ status, at, versionNo, onOpen }) {
  const clickable = versionNo != null && onOpen;
  return (
    <Box>
      <Stack direction="row" spacing={0.75} alignItems="center">
        <Box sx={{ width: 7, height: 7, borderRadius: '50%', backgroundColor: dealStatusDot(status) }} />
        <Box
          component={clickable ? 'button' : 'span'}
          type={clickable ? 'button' : undefined}
          onClick={clickable ? () => onOpen(versionNo) : undefined}
          title={clickable ? `Open v${versionNo}` : undefined}
          sx={{
            p: 0, border: 0, background: 'none', font: 'inherit',
            fontWeight: 700, fontSize: '0.88rem', color: tokens.ink,
            cursor: clickable ? 'pointer' : 'default',
            '&:hover': clickable ? { color: tokens.blue, textDecoration: 'underline' } : {},
            '&:focus-visible': { outline: `2px solid ${tokens.blue}`, outlineOffset: 2 },
          }}
        >
          {dealStatusLabel(status)}
        </Box>
      </Stack>
      <Typography sx={{ fontFamily: fonts.mono, fontSize: '0.74rem', color: tokens.muted, mt: 0.25, pl: 1.75 }}>
        {formatDateTimeNumeric(at) ?? '—'}
      </Typography>
    </Box>
  );
}

function ClosingValue({ row, format }) {
  if (row.kind !== 'CLOSE') return <Typography component="span" sx={{ color: tokens.muted }}>—</Typography>;
  if (row.propertySold === false) {
    return <Typography component="span" sx={{ color: tokens.muted }}>Not completed</Typography>;
  }
  // A close forced by an override (a status override existed until the role redesign) records no
  // outcome at all.
  if (row.saleTotal == null) return <Typography component="span" sx={{ color: tokens.muted }}>—</Typography>;
  return <Typography component="span" sx={{ fontWeight: 600 }}>{format(row.saleTotal)}</Typography>;
}

/** Two lines at most in the row; the whole note on hover. Says so if it was changed after the move. */
function Notes({ row }) {
  const { note: text, actorName: by, noteEditedAt, noteEditorName } = row;
  const edited = noteEditedAt && (
    <Typography variant="caption" sx={{ display: 'block', color: tokens.muted, fontStyle: 'italic' }}>
      Edited{noteEditorName ? ` by ${noteEditorName}` : ''} · {formatDateTimeNumeric(noteEditedAt)}
    </Typography>
  );
  if (!text) {
    return (
      <Box>
        <Typography component="span" sx={{ color: tokens.muted }}>—</Typography>
        {edited}
      </Box>
    );
  }
  return (
    <Tooltip title={<Box sx={{ whiteSpace: 'pre-wrap' }}>{text}</Box>}>
      <Box>
        <Typography
          sx={{
            fontSize: '0.85rem', color: tokens.ink, overflowWrap: 'anywhere',
            display: '-webkit-box', WebkitLineClamp: 2, WebkitBoxOrient: 'vertical', overflow: 'hidden',
          }}
        >
          {text}
        </Typography>
        {by && <Typography variant="caption" sx={{ display: 'block', color: tokens.muted }}>{by}</Typography>}
        {edited}
      </Box>
    </Tooltip>
  );
}
