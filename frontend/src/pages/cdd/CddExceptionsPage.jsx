import { keepPreviousData, useQuery } from '@tanstack/react-query';
import {
  Alert, Box, Button, Paper, Stack, Table, TableBody, TableCell, TableContainer,
  TableHead, TableRow, Tooltip,
} from '@mui/material';
import { Link as RouterLink } from 'react-router-dom';
import TableViewIcon from '@mui/icons-material/TableView';
import { listIndividuals } from '../../api/individuals.js';
import { nodeTypeLabel } from '../../api/ownership.js';
import { useDashboardScope } from '../../dashboard/DashboardScope.jsx';
import { PageHeader } from '../../components/PageHeader.jsx';
import { SearchField } from '../../components/SearchField.jsx';
import { ListPagination, countText } from '../../components/ListPagination.jsx';
import { usePagedList } from '../../hooks/usePagedList.js';
import { SkeletonTable } from '../../components/SkeletonTable.jsx';
import { useToast } from '../../components/ToastProvider.jsx';
import { tokens, fonts } from '../../theme/theme.js';
import { formatListDate } from './IndividualsTable.jsx';
import { exportIndividualsCsv } from './BeneficialOwnersPage.jsx';
import { dealName } from '../../utils/dealName.js';
import { VersionChip } from '../../features/deal/assurance/AssuranceDialog.jsx';

/**
 * Every owner cleared on an exception, across the deals in scope.
 *
 * <p>An exception is a decision to accept an owner despite a gap in the evidence. Recorded on the
 * owner, it is only visible to somebody who already thought to open that owner on that deal —
 * which is no use to the person who has to answer what the branch has accepted and why. This is
 * that list.
 *
 * <p>Once a deal has been verified with an exception on it, the exception stays on this list, because
 * the law requires a record of it. If it is no longer the owner's status — they were removed,
 * verified outright, or edited since — the row comes from the latest verified version that holds
 * it, and links to that version. One withdrawn before the deal was ever verified is in no version,
 * so it is not listed here; the audit log has it.
 *
 * <p>The filter runs on the server (`verification=VERIFIED_WITH_EXCEPTION`), as does the scope —
 * `listIndividuals` returns only owners behind deals the caller may read, so an agent sees their
 * own deals here and a compliance officer the whole firm. The CSV is built on the server from the
 * same filter, dated by verification.
 *
 * <p>Every owner type, not just people: an exception can be granted on a company or a trust just
 * as easily, and leaving entities out would make the register quietly incomplete.
 */
export function CddExceptionsPage() {
  const { firm, branch } = useDashboardScope();
  const { showToast } = useToast();
  const paged = usePagedList({ resetOn: [firm?.id, branch?.id] });
  const query = paged.search;
  const filters = {
    firmId: firm?.id, branchId: branch?.id, allTypes: true,
    verification: 'VERIFIED_WITH_EXCEPTION', q: paged.params.q,
  };

  const q = useQuery({
    queryKey: ['individuals', 'exceptions', firm?.id ?? null, branch?.id ?? null, paged.params],
    queryFn: () => listIndividuals({ ...filters, page: paged.page, size: paged.size }),
    placeholderData: keepPreviousData,
  });

  const rows = q.data?.items ?? [];
  const total = q.data?.totalElements ?? 0;

  return (
    <Stack spacing={2.5}>
      <PageHeader
        eyebrow={[
          `${countText(q.data)} ${total === 1 ? 'owner' : 'owners'} cleared by exception`,
          firm?.name,
          branch?.name,
        ].filter(Boolean).join(' · ')}
        title="CDD Exceptions"
        actions={(
          <Button
            variant="outlined"
            startIcon={<TableViewIcon />}
            disabled={total === 0}
            onClick={() => exportIndividualsCsv({
              params: filters, total: countText(q.data), prefix: 'cdd-exceptions', firm, branch, showToast,
            })}
          >
            Download CSV
          </Button>
        )}
      />

      <SearchField value={query} onChange={paged.setSearch} placeholder="Search owner name…" />

      {q.isError && (
        <Alert severity="error">Failed to load the register. Refresh to try again.</Alert>
      )}

      {q.isLoading
        ? <SkeletonTable rows={6} columns={4} />
        : (
          <ExceptionsTable
            rows={rows}
            emptyMessage={query.trim()
              ? 'No exception matches that search.'
              : 'No owner on this branch’s deals has been cleared by exception, now or in an earlier version.'}
          />
        )}
      <ListPagination data={q.data} paged={paged} />
    </Stack>
  );
}

/**
 * The four columns the register answers with.
 *
 * <p>Its own table rather than a wider `IndividualsTable`: that one is shared by the two people
 * registers and is person-shaped — date of birth, country of residence — where this one is about
 * a decision. Bending it into both with a columns prop would make three screens share one
 * component and agree on none of it.
 */
function ExceptionsTable({ rows, emptyMessage }) {
  return (
    <TableContainer component={Paper}>
      <Table size="small">
        <TableHead>
          <TableRow>
            <TableCell>Name</TableCell>
            <TableCell>Type</TableCell>
            <TableCell>Verified</TableCell>
            <TableCell>Property</TableCell>
            <TableCell>Notes</TableCell>
          </TableRow>
        </TableHead>
        <TableBody>
          {rows.map((r) => (
            <TableRow key={r.versionNodeId != null ? `v${r.versionNodeId}` : `n${r.nodeId}`} hover>
              <TableCell>{r.displayName}</TableCell>
              <TableCell sx={{ color: tokens.muted }}>{nodeTypeLabel(r.nodeType)}</TableCell>
              <TableCell sx={{ fontFamily: fonts.mono, fontSize: '0.8rem' }}>
                {formatListDate(r.verifiedAt)}
              </TableCell>
              <TableCell>
                {/* The address is the way through to the file. The register is where a reviewer
                    notices an exception; the deal is where they can do anything about it. An
                    exception only an older version holds opens that version, where it can be seen. */}
                <Stack direction="row" spacing={1} alignItems="center">
                  <Tooltip title={r.propertyAddress ?? ''}>
                    <Box
                      component={RouterLink}
                      to={r.versionNo != null
                        ? `/deals/${r.dealId}?version=${r.versionNo}&tab=structure`
                        : `/deals/${r.dealId}`}
                      sx={{
                        display: 'block', maxWidth: 420, color: tokens.blue,
                        overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap',
                      }}
                    >
                      {dealName(r.propertyAddress)}
                    </Box>
                  </Tooltip>
                  {r.versionNo != null && <VersionChip no={r.versionNo} />}
                </Stack>
              </TableCell>
              <TableCell>
                {/* Fixed box so a long note scrolls in place rather than stretching the row. */}
                {r.verificationNotes ? (
                  <Box
                    sx={{
                      width: 260, maxHeight: 72, overflowY: 'auto',
                      whiteSpace: 'pre-wrap', wordBreak: 'break-word',
                      fontSize: '0.8rem', color: tokens.ink, pr: 0.5,
                    }}
                  >
                    {r.verificationNotes}
                  </Box>
                ) : (
                  <Box sx={{ width: 260, color: tokens.muted }}>—</Box>
                )}
              </TableCell>
            </TableRow>
          ))}
          {rows.length === 0 && (
            <TableRow>
              <TableCell colSpan={5} align="center" sx={{ py: 5, color: tokens.muted }}>
                {emptyMessage}
              </TableCell>
            </TableRow>
          )}
        </TableBody>
      </Table>
    </TableContainer>
  );
}
