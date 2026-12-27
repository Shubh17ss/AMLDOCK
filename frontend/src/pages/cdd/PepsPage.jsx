import { keepPreviousData, useQuery } from '@tanstack/react-query';
import {
  Alert, Box, Button, Paper, Stack, Table, TableBody, TableCell, TableContainer,
  TableHead, TableRow,
} from '@mui/material';
import TableViewIcon from '@mui/icons-material/TableView';
import { listIndividuals } from '../../api/individuals.js';
import { useDashboardScope } from '../../dashboard/DashboardScope.jsx';
import { PageHeader } from '../../components/PageHeader.jsx';
import { SearchField } from '../../components/SearchField.jsx';
import { ListPagination, countText } from '../../components/ListPagination.jsx';
import { usePagedList } from '../../hooks/usePagedList.js';
import { SkeletonTable } from '../../components/SkeletonTable.jsx';
import { useToast } from '../../components/ToastProvider.jsx';
import { pepDisplay } from '../../features/ownership/pepDisplay.js';
import { tokens, fonts } from '../../theme/theme.js';
import { CountryCell, PropertyLink, formatListDate } from './IndividualsTable.jsx';
import { exportIndividualsCsv } from './BeneficialOwnersPage.jsx';
import { VersionChip } from '../../features/deal/assurance/AssuranceDialog.jsx';

/**
 * Every individual whose PEP check failed, on the scoped deals or in a verified version of one.
 *
 * <p>That includes failures a reviewer has since overridden to passed. An override is a decision
 * taken over a match, so it stays on the register beside the failures still standing rather than
 * disappearing from view once cleared.
 *
 * <p>What counts is each owner's latest completed check (`pepFlagged`, decided on the server). A
 * re-check still in flight does not hide a standing failure. An owner who no longer has one, because
 * they left the deal or a later check passed, is listed from the newest verified version that does,
 * and their row opens that version. Scope and role narrowing are the same
 * as the other CDD registers, through `listIndividuals`.
 */
export function PepsPage() {
  const { firm, branch } = useDashboardScope();
  const { showToast } = useToast();
  const paged = usePagedList({ resetOn: [firm?.id, branch?.id] });
  const query = paged.search;
  const filters = { firmId: firm?.id, branchId: branch?.id, pepFlagged: true, q: paged.params.q };

  const q = useQuery({
    queryKey: ['individuals', 'peps', firm?.id ?? null, branch?.id ?? null, paged.params],
    queryFn: () => listIndividuals({ ...filters, page: paged.page, size: paged.size }),
    placeholderData: keepPreviousData,
  });

  const rows = q.data?.items ?? [];
  const total = q.data?.totalElements ?? 0;

  return (
    <Stack spacing={2.5}>
      <PageHeader
        eyebrow={[
          `${countText(q.data)} ${total === 1 ? 'person' : 'people'} flagged`,
          firm?.name,
          branch?.name,
        ].filter(Boolean).join(' · ')}
        title="PEPs"
        actions={(
          <Button
            variant="outlined"
            startIcon={<TableViewIcon />}
            disabled={total === 0}
            onClick={() => exportIndividualsCsv({
              params: filters, total: countText(q.data), prefix: 'peps', firm, branch, showToast,
              noun: ['person', 'people'],
            })}
          >
            Download CSV
          </Button>
        )}
      />

      <SearchField value={query} onChange={paged.setSearch} placeholder="Search name…" />

      {q.isError && (
        <Alert severity="error">Failed to load the register. Refresh to try again.</Alert>
      )}

      {q.isLoading
        ? <SkeletonTable rows={6} columns={6} />
        : (
          <PepTable
            rows={rows}
            emptyMessage={query.trim()
              ? 'Nobody matches that search.'
              : 'No PEP check has failed on these deals or their verified versions.'}
          />
        )}
      <ListPagination data={q.data} paged={paged} />
    </Stack>
  );
}

/** The check's outcome in the PEP tab's own words and colours: red for failed, green edged amber for an override. */
function PepResultChip({ status }) {
  const d = pepDisplay(status);
  return (
    <Box
      component="span"
      sx={{
        display: 'inline-block', px: 1, py: 0.25, borderRadius: '999px', whiteSpace: 'nowrap',
        fontSize: '0.75rem', fontWeight: 700,
        color: d.text, backgroundColor: d.wash, border: `1px solid ${d.border}`,
      }}
    >
      {d.label}
    </Box>
  );
}

/**
 * Its own table, like the Exceptions register's: this one is about a screening decision, so it
 * carries the result beside the person. The matches and any override note are on the owner's PEP
 * tab, one click away through the deal.
 */
function PepTable({ rows, emptyMessage }) {
  return (
    <TableContainer component={Paper} sx={{ overflowX: 'auto' }}>
      <Table size="small" sx={{ minWidth: 860 }}>
        <TableHead>
          <TableRow>
            <TableCell sx={{ minWidth: 220 }}>Name</TableCell>
            <TableCell sx={{ minWidth: 130, whiteSpace: 'nowrap' }}>Date of birth</TableCell>
            <TableCell>Country of residence</TableCell>
            <TableCell>PEP result</TableCell>
            <TableCell>Screened</TableCell>
            <TableCell>Property</TableCell>
          </TableRow>
        </TableHead>
        <TableBody>
          {rows.map((r) => (
            <TableRow key={r.versionNodeId != null ? `v${r.versionNodeId}` : `n${r.nodeId}`} hover>
              <TableCell sx={{ minWidth: 220 }}>{r.displayName}</TableCell>
              <TableCell sx={{ fontFamily: fonts.mono, fontSize: '0.8rem', whiteSpace: 'nowrap' }}>
                {formatListDate(r.dateOfBirth)}
              </TableCell>
              <TableCell><CountryCell code={r.countryOfResidence} /></TableCell>
              <TableCell>{r.pep ? <PepResultChip status={r.pep.status} /> : '—'}</TableCell>
              <TableCell sx={{ fontFamily: fonts.mono, fontSize: '0.8rem', whiteSpace: 'nowrap' }}>
                {formatListDate(r.pep?.completedAt)}
              </TableCell>
              <TableCell>
                {/* The way through to the file, where the owner's PEP tab holds the matches. A result
                    only an older version holds opens that version. */}
                <Stack direction="row" spacing={1} alignItems="center">
                  <PropertyLink dealId={r.dealId} address={r.propertyAddress} versionNo={r.versionNo} />
                  {r.versionNo != null && <VersionChip no={r.versionNo} />}
                </Stack>
              </TableCell>
            </TableRow>
          ))}
          {rows.length === 0 && (
            <TableRow>
              <TableCell colSpan={6} align="center" sx={{ py: 5, color: tokens.muted }}>
                {emptyMessage}
              </TableCell>
            </TableRow>
          )}
        </TableBody>
      </Table>
    </TableContainer>
  );
}
