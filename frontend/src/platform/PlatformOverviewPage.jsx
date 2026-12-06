import { useQuery } from '@tanstack/react-query';
import {
  Alert, Box, Chip, Paper, Skeleton, Stack, Table, TableBody, TableCell, TableContainer,
  TableHead, TableRow, Tooltip, Typography,
} from '@mui/material';
import { getPlatformOverview } from '../api/platform.js';
import { ROLES, roleLabel } from '../auth/roles.js';
import { DEAL_STATUSES, dealStatusLabel } from '../data/dealStatus.js';
import { tokens, fonts } from '../theme/theme.js';

const compact = new Intl.NumberFormat('en-NZ', { notation: 'compact', maximumFractionDigits: 1 });
const n = (v) => (v >= 10000 ? compact.format(v) : (v ?? 0).toLocaleString('en-NZ'));

/**
 * Platform console › Overview: AMLDOCK as a whole. A KPI row of stat tiles, then meters for the
 * shares (one hue, a lighter track of the same ramp), then a table of every reporting entity.
 */
export function PlatformOverviewPage() {
  const q = useQuery({ queryKey: ['platformOverview'], queryFn: getPlatformOverview });
  if (q.isError) return <Alert severity="error">Could not load the overview. Refresh to try again.</Alert>;
  const o = q.data;
  const openDeals = o ? ['NEW', 'REVIEW', 'ON_HOLD'].reduce((s, k) => s + (o.dealsByStatus?.[k] ?? 0), 0) : 0;

  return (
    <Stack spacing={3}>
      <Typography variant="h4" sx={{ fontWeight: 800, letterSpacing: '-0.03em', color: tokens.ink }}>Overview</Typography>

      <Box sx={{ display: 'grid', gap: 2, gridTemplateColumns: { xs: '1fr 1fr', md: 'repeat(4, 1fr)' } }}>
        <StatTile label="Reporting entities" value={o?.entities.active}
                  detail={o && `of ${n(o.entities.total)} · ${n(o.entities.activeBranches)} active branches`} />
        <StatTile label="Active users" value={o?.users.activeAccounts} detail={o && `of ${n(o.users.accounts)} accounts`} />
        <StatTile label="Deals" value={o?.dealsTotal} detail={o && `${n(openDeals)} not yet signed off`} />
        <StatTile label="Open queries" value={o?.openQueries} detail="from reporting entities" />
      </Box>

      <Box sx={{ display: 'grid', gap: 2, gridTemplateColumns: { xs: '1fr', md: '1fr 1fr' } }}>
        <Panel title="Deals by status">
          {DEAL_STATUSES.map((s) => (
            <Meter key={s} label={dealStatusLabel(s)} value={o?.dealsByStatus?.[s] ?? 0} total={o?.dealsTotal ?? 0} />
          ))}
        </Panel>
        <Panel title="AMLDOCK training">
          <Typography sx={{ fontSize: '0.82rem', color: tokens.muted }}>
            {o ? `${n(o.training.courses)} courses · ${n(o.training.sessions)} sessions` : ' '}
          </Typography>
          <Meter label="Course assignments passed" value={o?.training.coursesPassed ?? 0} total={o?.training.courseAssignments ?? 0} />
          <Meter label="Session places attended" value={o?.training.sessionsAttended ?? 0} total={o?.training.sessionAssignments ?? 0} />
          <Typography sx={{ fontSize: '0.82rem', color: tokens.muted, pt: 1 }}>People by role</Typography>
          {ROLES.filter((r) => (o?.users.activeSeatsByRole?.[r] ?? 0) > 0).map((r) => (
            <Stack key={r} direction="row" justifyContent="space-between">
              <Typography sx={{ fontSize: '0.85rem', color: tokens.ink }}>{roleLabel(r)}</Typography>
              <Typography sx={{ fontFamily: fonts.mono, fontSize: '0.8rem', color: tokens.ink }}>{n(o.users.activeSeatsByRole[r])}</Typography>
            </Stack>
          ))}
        </Panel>
      </Box>

      <TableContainer component={Paper}>
        <Table size="small">
          <TableHead>
            <TableRow>
              <TableCell>Reporting entity</TableCell><TableCell>Country</TableCell><TableCell>Status</TableCell>
              <TableCell align="right">Active branches</TableCell><TableCell align="right">Active users</TableCell>
              <TableCell align="right">Deals</TableCell><TableCell align="right">Not signed off</TableCell>
            </TableRow>
          </TableHead>
          <TableBody>
            {(o?.entityRows ?? []).map((e) => (
              <TableRow key={e.id}>
                <TableCell sx={{ fontWeight: 600, color: tokens.ink }}>{e.name}</TableCell>
                <TableCell>{e.country}</TableCell>
                <TableCell><Chip size="small" label={e.active ? 'Active' : 'Deactivated'} color={e.active ? 'success' : 'default'} /></TableCell>
                {[e.activeBranches, e.activeUsers, e.deals, e.openDeals].map((v, i) => (
                  <TableCell key={i} align="right" sx={{ fontFamily: fonts.mono, fontSize: '0.8rem' }}>{n(v)}</TableCell>
                ))}
              </TableRow>
            ))}
            {o && o.entityRows.length === 0 && (
              <TableRow><TableCell colSpan={7} align="center" sx={{ py: 4, color: tokens.muted }}>No reporting entities yet.</TableCell></TableRow>
            )}
          </TableBody>
        </Table>
      </TableContainer>
    </Stack>
  );
}

function StatTile({ label, value, detail }) {
  return (
    <Paper sx={{ p: 2.25, borderRadius: '16px' }}>
      <Typography sx={{ fontSize: '0.82rem', color: tokens.muted }}>{label}</Typography>
      {value == null
        ? <Skeleton width={80} height={44} />
        : <Typography sx={{ fontFamily: fonts.display, fontSize: '2rem', fontWeight: 600, color: tokens.ink, letterSpacing: '-0.03em' }}>{n(value)}</Typography>}
      <Typography sx={{ fontSize: '0.78rem', color: tokens.muted }}>{detail || ' '}</Typography>
    </Paper>
  );
}

function Panel({ title, children }) {
  return (
    <Paper sx={{ p: 2.5, borderRadius: '16px' }}>
      <Typography sx={{ fontWeight: 700, color: tokens.ink, mb: 1.5 }}>{title}</Typography>
      <Stack spacing={1.25}>{children}</Stack>
    </Paper>
  );
}

/** One share against its whole: name and figure above, a blue fill on a lighter blue track. */
function Meter({ label, value, total }) {
  const pct = total > 0 ? Math.round((value / total) * 100) : 0;
  return (
    <Tooltip title={`${value.toLocaleString('en-NZ')} of ${total.toLocaleString('en-NZ')}`} placement="top-start">
      <Box>
        <Stack direction="row" justifyContent="space-between">
          <Typography sx={{ fontSize: '0.85rem', color: tokens.ink }}>{label}</Typography>
          <Typography sx={{ fontFamily: fonts.mono, fontSize: '0.8rem', color: tokens.ink }}>{n(value)} · {pct}%</Typography>
        </Stack>
        <Box sx={{ mt: 0.5, height: 6, borderRadius: '4px', backgroundColor: tokens.blueWash, overflow: 'hidden' }}>
          <Box sx={{ width: `${pct}%`, height: '100%', borderRadius: '4px', backgroundColor: tokens.blue }} />
        </Box>
      </Box>
    </Tooltip>
  );
}
