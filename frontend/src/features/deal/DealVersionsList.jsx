import {
  Alert, Box, Paper, Stack, Table, TableBody, TableCell, TableContainer, TableHead, TableRow,
  Tooltip, Typography,
} from '@mui/material';
import { SkeletonTable } from '../../components/SkeletonTable.jsx';
import { VersionChip } from './assurance/AssuranceDialog.jsx';
import { tokens, fonts } from '../../theme/theme.js';
import { formatDateTimeNumeric } from '../../utils/formatters.js';

/**
 * CDD Versions: every signed-off version of one deal, newest first.
 *
 * <p>The deal page's CDD Versions tab. It reads the versions query the page already runs, so
 * opening the tab costs no request. Each row opens that version on the Structure tab, which
 * renders a snapshot read-only.
 *
 * Props: query (the react-query result for ['dealVersions', dealId]), onOpenVersion(versionNo)
 */
export function DealVersionsList({ query, onOpenVersion }) {
  const versions = query.data ?? [];

  return (
    <Stack spacing={2}>
      <Box>
        <Typography sx={{ fontFamily: fonts.display, fontSize: '1.3rem', color: tokens.ink }}>
          CDD Versions
        </Typography>
        {/* <Typography sx={{ fontSize: '0.88rem', color: tokens.muted, mt: 0.25 }}>
          Each time this deal was verified, its file was frozen as a version. Open one to see it as
          it was signed off.
        </Typography> */}
      </Box>

      {query.isError && <Alert severity="error">Failed to load versions.</Alert>}

      {query.isLoading ? (
        <SkeletonTable rows={4} />
      ) : (
        <TableContainer component={Paper} sx={{ overflowX: 'auto' }}>
          <Table size="small">
            <TableHead>
              <TableRow>
                <TableCell>Version</TableCell>
                <TableCell>Verified by</TableCell>
                <TableCell>Verified at</TableCell>
                <TableCell>Note</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {versions.map((v) => (
                <TableRow
                  key={v.versionNo}
                  hover
                  onClick={() => onOpenVersion(v.versionNo)}
                  sx={{ cursor: 'pointer' }}
                >
                  <TableCell><VersionChip no={v.versionNo} /></TableCell>
                  <TableCell sx={{ fontSize: '0.85rem' }}>
                    {v.verifiedByName ?? v.verifiedByEmail ?? '—'}
                  </TableCell>
                  <TableCell sx={{ fontFamily: fonts.mono, fontSize: '0.8rem' }}>
                    {formatDateTimeNumeric(v.verifiedAt) ?? '—'}
                  </TableCell>
                  <TableCell>
                    <Tooltip title={v.verifyNote ?? ''}>
                      <Box
                        sx={{
                          maxWidth: 320, fontSize: '0.85rem',
                          color: v.verifyNote ? tokens.ink : tokens.muted,
                          overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap',
                        }}
                      >
                        {v.verifyNote || '—'}
                      </Box>
                    </Tooltip>
                  </TableCell>
                </TableRow>
              ))}
              {versions.length === 0 && !query.isError && (
                <TableRow>
                  <TableCell colSpan={4} align="center" sx={{ py: 5, color: tokens.muted }}>
                    This deal has not been verified yet, so it has no versions.
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
        </TableContainer>
      )}
    </Stack>
  );
}
