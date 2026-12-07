import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Alert, Box, Button, Chip, Paper, Stack, Table, TableBody, TableCell, TableContainer, TableHead,
  TableRow, ToggleButton, ToggleButtonGroup, Typography,
} from '@mui/material';
import CheckCircleOutlineIcon from '@mui/icons-material/CheckCircleOutline';
import { listIssues, resolveIssue } from '../api/platformIssues.js';
import { roleLabel } from '../auth/roles.js';
import { useToast } from '../components/ToastProvider.jsx';
import { tokens } from '../theme/theme.js';
import { formatDateTime } from '../utils/formatters.js';

const FILTERS = { OPEN: 'Open', RESOLVED: 'Resolved', ALL: 'All' };

/**
 * Platform console › Issues: every issue reported through "Report issue !", from anyone in any
 * reporting entity, newest first — who reported it, from where, and what. Resolving marks one done.
 */
export function PlatformIssuesPage() {
  const qc = useQueryClient();
  const { showToast } = useToast();
  const [filter, setFilter] = useState('OPEN');
  const issuesQ = useQuery({ queryKey: ['platform-issues'], queryFn: listIssues });

  const all = issuesQ.data ?? [];
  const count = (s) => all.filter((i) => i.status === s).length;
  const rows = filter === 'ALL' ? all : all.filter((i) => i.status === filter);

  const resolveMut = useMutation({
    mutationFn: (id) => resolveIssue(id),
    onSuccess: () => {
      showToast({ severity: 'success', message: 'Marked as resolved' });
      qc.invalidateQueries({ queryKey: ['platform-issues'] });
    },
    onError: (e) => showToast({ severity: 'error', message: e.response?.data?.message || 'That didn’t go through. Try again.' }),
  });

  const label = { OPEN: `Open (${count('OPEN')})`, RESOLVED: `Resolved (${count('RESOLVED')})`, ALL: `All (${all.length})` };

  return (
    <Stack spacing={2.5}>
      <Box>
        <Typography variant="h4" sx={{ fontWeight: 800, letterSpacing: '-0.03em', color: tokens.ink }}>
          Issues
        </Typography>
        <Typography sx={{ fontSize: '0.9rem', color: tokens.muted, mt: 0.5 }}>
          Reported by anyone on the platform through “Report issue !”. Each report emails every
          platform admin, and the reporter gets an acknowledgement. Reply to that email to follow up.
        </Typography>
      </Box>

      <ToggleButtonGroup size="small" exclusive value={filter} onChange={(_, v) => v && setFilter(v)}
                         sx={{ alignSelf: 'flex-start' }}>
        {Object.keys(FILTERS).map((k) => (
          <ToggleButton key={k} value={k} sx={{ px: 2 }}>{label[k]}</ToggleButton>
        ))}
      </ToggleButtonGroup>

      {issuesQ.isError && <Alert severity="error">Failed to load issues.</Alert>}
      {issuesQ.isSuccess && rows.length === 0 && (
        <Alert severity="info">{filter === 'OPEN' ? 'No open issues.' : 'No issues to show.'}</Alert>
      )}

      {rows.length > 0 && (
        <TableContainer component={Paper}>
          <Table size="small">
            <TableHead>
              <TableRow>
                <TableCell>Reported</TableCell>
                <TableCell>Reported by</TableCell>
                <TableCell>Reporting entity</TableCell>
                <TableCell sx={{ minWidth: 300 }}>Issue</TableCell>
                <TableCell>Status</TableCell>
                <TableCell align="right">Actions</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {rows.map((i) => (
                <TableRow key={i.id} hover sx={{ verticalAlign: 'top' }}>
                  <TableCell sx={{ whiteSpace: 'nowrap' }}>
                    <Typography variant="body2">{formatDateTime(i.createdAt)}</Typography>
                    <Typography variant="caption" sx={{ color: tokens.muted }}>#{i.id}</Typography>
                  </TableCell>
                  <TableCell>
                    <Typography variant="body2">{i.raisedByName || '—'}</Typography>
                    <Typography variant="caption" component="div" sx={{ color: tokens.muted, overflowWrap: 'anywhere' }}>
                      {i.raisedByEmail}
                    </Typography>
                    <Typography variant="caption" component="div" sx={{ color: tokens.muted }}>
                      {roleLabel(i.raisedByRole)}
                    </Typography>
                  </TableCell>
                  <TableCell>
                    <Typography variant="body2">{i.realEstateFirmName || '—'}</Typography>
                    {i.firmBranchName && (
                      <Typography variant="caption" sx={{ color: tokens.muted }}>{i.firmBranchName}</Typography>
                    )}
                  </TableCell>
                  <TableCell>
                    <Typography variant="body2" sx={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>
                      {i.description}
                    </Typography>
                    {i.pagePath && (
                      <Typography variant="caption" sx={{ color: tokens.muted, fontFamily: 'monospace' }}>
                        on {i.pagePath}
                      </Typography>
                    )}
                  </TableCell>
                  <TableCell>
                    {i.status === 'RESOLVED'
                      ? <Chip size="small" color="success" variant="outlined" label="Resolved" />
                      : <Chip size="small" color="warning" variant="outlined" label="Open" />}
                  </TableCell>
                  <TableCell align="right" sx={{ whiteSpace: 'nowrap' }}>
                    {i.status === 'OPEN' && (
                      <Button size="small" startIcon={<CheckCircleOutlineIcon />}
                              disabled={resolveMut.isPending} onClick={() => resolveMut.mutate(i.id)}>
                        Mark resolved
                      </Button>
                    )}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </TableContainer>
      )}
    </Stack>
  );
}
