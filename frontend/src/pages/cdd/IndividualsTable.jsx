import {
  Box, Chip, Paper, Stack, Table, TableBody, TableCell, TableContainer, TableHead, TableRow, Tooltip, Typography,
} from '@mui/material';
import { Link as RouterLink } from 'react-router-dom';
import { countryName, flagClass } from '../../data/countries.js';
import { nodeTypeLabel } from '../../api/ownership.js';
import { tokens, fonts } from '../../theme/theme.js';
import { dealName } from '../../utils/dealName.js';
import { VersionChip } from '../../features/deal/assurance/AssuranceDialog.jsx';

const dateFmt = new Intl.DateTimeFormat('en-NZ', { day: '2-digit', month: 'short', year: 'numeric' });

/**
 * A date in a register column: "27 Sep 2026", or an em dash for one nobody has recorded.
 *
 * <p>Takes a date or an instant — every register renders both the same way, and a second
 * Intl.DateTimeFormat elsewhere would be the same format written twice.
 */
export function formatListDate(iso) {
  if (!iso) return '—';
  const d = new Date(iso);
  return Number.isNaN(d.getTime()) ? '—' : dateFmt.format(d);
}

/** ISO alpha-2 with its flag, or an em dash. Shared so both registers spell "unanswered" alike. */
export function CountryCell({ code }) {
  if (!code) return <Typography component="span" sx={{ color: tokens.muted }}>—</Typography>;
  return (
    <Box component="span" sx={{ display: 'inline-flex', alignItems: 'center', gap: 0.75 }}>
      <span className={flagClass(code)} />
      <span>{countryName(code) ?? code}</span>
    </Box>
  );
}

/**
 * A row's way through to its deal: the property address as a blue link, cut short with the full
 * address on hover. Every CDD register uses it so they read alike.
 */
export function PropertyLink({ dealId, address, versionNo = null }) {
  return (
    <Tooltip title={address ?? ''}>
      <Box
        component={RouterLink}
        to={versionNo != null ? `/deals/${dealId}?version=${versionNo}&tab=structure` : `/deals/${dealId}`}
        sx={{
          display: 'block', maxWidth: 320, color: tokens.blue,
          overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap',
        }}
      >
        {dealName(address)}
      </Box>
    </Tooltip>
  );
}

/**
 * The rows both CDD registers show.
 *
 * <p>The same person on two deals is two rows on purpose. These registers answer "who has this
 * branch done diligence on, and against which file" — the file is half the answer, and collapsing
 * the duplicates would hide the more interesting fact, that someone turned up twice.
 *
 * <p>`showDateOfBirth={false}` drops the birthday column; Beneficial Owners does, Overseas
 * Residents keeps it.
 */
export function IndividualsTable({ rows, loading, emptyMessage, showDateOfBirth = true }) {
  return (
    <TableContainer component={Paper}>
      <Table size="small">
        <TableHead>
          <TableRow>
            <TableCell>Name</TableCell>
            <TableCell>Type</TableCell>
            {showDateOfBirth && <TableCell>Date of birth</TableCell>}
            <TableCell>Country of residence / incorporation</TableCell>
            <TableCell>Property</TableCell>
            <TableCell>Party</TableCell>
          </TableRow>
        </TableHead>
        <TableBody>
          {rows.map((r) => (
            <TableRow key={r.versionNodeId != null ? `v${r.versionNodeId}` : `n${r.nodeId}`} hover>
              <TableCell>{r.displayName}</TableCell>
              {/* A trust and the person behind it are two rows that otherwise look alike and read
                  very differently. The columns after this one are person-shaped and show a dash
                  for an entity — a company has an incorporation date, not a birthday. */}
              <TableCell sx={{ color: tokens.muted }}>{nodeTypeLabel(r.nodeType)}</TableCell>
              {showDateOfBirth && (
                <TableCell sx={{ fontFamily: fonts.mono, fontSize: '0.8rem' }}>
                  {/* A birthday nobody recorded reads as a gap, not as a blank cell. */}
                  {formatListDate(r.dateOfBirth)}
                </TableCell>
              )}
              <TableCell><CountryCell code={r.countryOfResidence} /></TableCell>
              <TableCell>
                {/* Straight to the deal the person stands on — the register is a way in, not a
                    dead end. Someone no longer on the deal opens the version they were last in. */}
                <Stack direction="row" spacing={1} alignItems="center">
                  <PropertyLink dealId={r.dealId} address={r.propertyAddress} versionNo={r.versionNo} />
                  {r.versionNo != null && <VersionChip no={r.versionNo} />}
                </Stack>
              </TableCell>
              <TableCell>
                {/* Which side of the deal they stand on. A purchaser is recorded after the deal
                    closed as sold, outside the sign-off, so it is the one worth marking. */}
                {r.side === 'PURCHASER' ? (
                  <Chip label="Purchaser" size="small" color="primary" variant="outlined" />
                ) : (
                  <Typography component="span" variant="body2" sx={{ color: tokens.muted }}>
                    Vendor
                  </Typography>
                )}
              </TableCell>
            </TableRow>
          ))}
          {!loading && rows.length === 0 && (
            <TableRow>
              <TableCell colSpan={showDateOfBirth ? 6 : 5} align="center" sx={{ py: 5, color: tokens.muted }}>
                {emptyMessage}
              </TableCell>
            </TableRow>
          )}
        </TableBody>
      </Table>
    </TableContainer>
  );
}
