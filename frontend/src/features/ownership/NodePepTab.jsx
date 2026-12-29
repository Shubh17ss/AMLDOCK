import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import {
  Alert, Box, Button, ButtonBase, Chip, CircularProgress, Collapse, Link, Stack, Tooltip, Typography,
} from '@mui/material';
import CheckCircleIcon from '@mui/icons-material/CheckCircle';
import ErrorOutlineIcon from '@mui/icons-material/ErrorOutline';
import ReportProblemOutlinedIcon from '@mui/icons-material/ReportProblemOutlined';
import HourglassTopIcon from '@mui/icons-material/HourglassTop';
import ExpandMoreIcon from '@mui/icons-material/ExpandMore';
import OpenInNewIcon from '@mui/icons-material/OpenInNew';
import ReplayRoundedIcon from '@mui/icons-material/ReplayRounded';
import { getPepEntity } from '../../api/pep.js';
import { countryName } from '../../data/countries.js';
import { StatusNoteDialog } from '../deal/DecisionDialogs.jsx';
import { useToast } from '../../components/ToastProvider.jsx';
import { tokens, fonts } from '../../theme/theme.js';
import { formatDateTime } from '../../utils/formatters.js';
import {
  MISSING_FIELD_LABELS, isSeriousTopic, pepDisplay, topicLabel,
} from './pepDisplay.js';
import { pepInFlight, useOverridePep, usePepView, useRunPep } from './usePep.js';

/**
 * PEP screening for one owner.
 *
 * <p>The server screens an individual against OpenSanctions on its own, as soon as their name,
 * date of birth and country of residence are all on record and again whenever one changes. This
 * tab shows where that stands, what was matched and why, and every run before it. A reviewer can
 * clear a failed check by hand, with a reason; running one on demand lives in the drawer footer
 * ({@link NodePepFooter}).
 *
 * <p>Read-only for everyone else. On a past version of the deal ({@code versionNo}) it shows the one
 * result that version was verified with, whatever has happened since. An owner who was never screened reads "No PEP Check Done"; the error is kept for
 * when the check really could not be loaded.
 */
export function NodePepTab({ dealId, node, canAct = false, versionNo = null }) {
  const past = versionNo != null;
  const q = usePepView(dealId, node?.id, { enabled: node?.nodeType === 'INDIVIDUAL', versionNo });
  const [overriding, setOverriding] = useState(false);
  const override = useOverridePep(dealId, node?.id);
  const { showToast } = useToast();

  if (node?.nodeType !== 'INDIVIDUAL') {
    return (
      <Note>
        PEP screening applies to individuals. Each person in this owner&apos;s structure is screened
        on their own record.
      </Note>
    );
  }
  if (q.isLoading) return <Loading />;
  if (q.isError) {
    return <Alert severity="error">Could not load the PEP check for this owner. Try again shortly.</Alert>;
  }

  const view = q.data;
  const latest = view.latest;
  const missing = view.missingFields ?? [];

  const submitOverride = async (note) => {
    await override.mutateAsync({ checkId: latest.id, note });
    setOverriding(false);
    showToast({ severity: 'success', message: 'PEP check marked as passed' });
  };

  return (
    <Stack spacing={3} sx={{ minWidth: 0 }}>
      {!view.enabled && !past && (
        <Note>PEP screening is not switched on for this environment, so no new checks will run.</Note>
      )}

      {missing.length > 0 && !past && !view.limitReached && (
        <Alert severity="info" variant="outlined">
          Add this person&apos;s {joinWords(missing.map((f) => MISSING_FIELD_LABELS[f] ?? f))} on
          the Details tab. The PEP check runs on its own once all three are recorded.
        </Alert>
      )}

      {/* A change is normally checked at once. When it wasn't, because whoever made it had no checks
          left that day, an old pass must not read as covering the person as they are now. */}
      {!past && !pepInFlight(view) && view.outOfDate && !view.limitReached && missing.length === 0 && (
        <Alert severity="warning" variant="outlined">
          This person&apos;s details changed after their last PEP check and haven&apos;t been checked
          since. The result below does not cover them as they are now.
          {canAct && view.enabled && ' Run a new check from the button below.'}
        </Alert>
      )}

      {/* At the limit a change of details cannot be screened, so an old pass has to say so. */}
      {!past && !pepInFlight(view) && view.limitReached && (
        <Alert severity="warning" variant="outlined">
          {view.outOfDate
            ? `This person's details changed after their last PEP check, and all ${view.maxChecks} checks have been used. The result below does not cover them as they are now.`
            : `All ${view.maxChecks} PEP checks for this person have been used. If their details change, they will not be checked again.`}
        </Alert>
      )}

      {latest ? (
        <StatusCard
          check={latest}
          past={past}
          canOverride={canAct && latest.status === 'FAILED'}
          onOverride={() => setOverriding(true)}
        />
      ) : (
        <NoCheck
          title={view.resultRemoved ? 'PEP check result not available' : 'No PEP Check Done'}
          detail={view.resultRemoved
            ? 'This person was screened, but the result was deleted when they were removed from the deal. The outcome is in the audit log.'
            : (canAct && missing.length === 0 && view.enabled && 'Run one from the button below.')}
        />
      )}

      {latest && (latest.status === 'FAILED' || latest.status === 'OVERRIDDEN')
        && (latest.matches?.length ?? 0) > 0 && (
        <Box>
          <SectionTitle>Possible matches</SectionTitle>
          <Typography variant="caption" sx={{ display: 'block', color: tokens.muted, mb: 1.25 }}>
            Records OpenSanctions scored as this person. Open one to see why it was flagged.
          </Typography>
          <Stack spacing={1}>
            {latest.matches.map((m) => (
              <MatchCard key={m.id} match={m} dealId={dealId} nodeId={node.id} past={past} />
            ))}
          </Stack>
        </Box>
      )}

      {view.history.length > 1 && <History runs={view.history} />}

      <StatusNoteDialog
        open={overriding}
        title="Mark PEP check as passed"
        prompt="Say why none of the matches is this person, for example a different date of birth or country, or what was checked."
        confirmLabel="Mark as passed"
        label="Reason"
        onClose={() => setOverriding(false)}
        onSubmit={submitOverride}
        submitting={override.isPending}
      />
    </Stack>
  );
}

/**
 * The drawer footer on the PEP tab: Close, and Run PEP check for those who may run one.
 *
 * <p>Here rather than inside the tab because every drawer tab keeps its actions in the footer, which
 * stays put while the body scrolls.
 */
export function NodePepFooter({ dealId, node, canAct, onClose }) {
  const isIndividual = node?.nodeType === 'INDIVIDUAL';
  // Only for the Run button: without it there is nothing to ask, and on a past version the owner may
  // no longer be on the deal to ask about.
  const q = usePepView(dealId, node?.id, { enabled: isIndividual && canAct });
  const run = useRunPep(dealId, node?.id);
  const { showToast } = useToast();

  const view = q.data;
  const ready = isIndividual && view?.enabled && !view?.limitReached && (view?.missingFields?.length ?? 1) === 0;
  const busy = run.isPending || pepInFlight(view);

  const submit = async () => {
    try {
      await run.mutateAsync();
      showToast({ severity: 'success', message: 'PEP check started' });
    } catch (err) {
      showToast({ severity: 'error', message: err.response?.data?.message || 'Could not start the PEP check' });
    }
  };

  if (!canAct || !isIndividual) {
    return <Button fullWidth variant="outlined" onClick={onClose}>Close</Button>;
  }
  return (
    <Stack direction="row" spacing={1.5}>
      <Button fullWidth variant="outlined" onClick={onClose}>Close</Button>
      <Button fullWidth variant="contained" disabled={!ready || busy} onClick={submit}
        endIcon={busy ? null : <ReplayRoundedIcon />}>
        {busy ? 'Checking…' : 'Run Again'}
      </Button>
    </Stack>
  );
}

/* ---------- the standing result ---------- */

/** Where the result would be, when there is none. Neutral: nothing passed, failed or broke. */
function NoCheck({ title, detail }) {
  return (
    <Box sx={{ p: 2, borderRadius: 2, border: `1px solid ${tokens.hairline}` }}>
      <Typography sx={{ fontSize: '0.95rem', fontWeight: 600, color: tokens.ink }}>{title}</Typography>
      {detail && <Typography variant="body2" sx={{ color: tokens.muted, mt: 0.5 }}>{detail}</Typography>}
    </Box>
  );
}

function StatusCard({ check, past, canOverride, onOverride }) {
  const d = pepDisplay(check.status);
  // Frozen mid-run: it is not checking now, and this version will never have its answer.
  const unfinished = past && pepInFlight({ latest: check });
  const Icon = {
    PASSED: CheckCircleIcon,
    OVERRIDDEN: CheckCircleIcon,
    FAILED: ReportProblemOutlinedIcon,
    ERROR: ErrorOutlineIcon,
  }[check.status] ?? HourglassTopIcon;

  return (
    <Box sx={{ p: 2, borderRadius: 2, backgroundColor: d.wash, border: `1px solid ${d.border}` }}>
      <Stack direction="row" spacing={1.25} alignItems="flex-start">
        {pepInFlight({ latest: check }) && !past
          ? <CircularProgress size={18} thickness={5} sx={{ color: d.text, mt: 0.25 }} />
          : <Icon sx={{ fontSize: '1.2rem', color: d.text }} />}

        <Stack spacing={0.75} sx={{ minWidth: 0, flexGrow: 1 }}>
          <Typography sx={{ fontSize: '0.95rem', fontWeight: 600, color: d.text }}>
            {unfinished ? 'Not finished' : d.label}
          </Typography>

          <Typography variant="body2" sx={{ color: tokens.ink }}>{explain(check, past)}</Typography>

          <ScreenedAs check={check} />

          <Typography variant="caption" sx={{ fontFamily: fonts.mono, color: tokens.muted }}>
            {byline(check)}
          </Typography>

          {check.status === 'OVERRIDDEN' && (
            <Box sx={{ pt: 0.5 }}>
              <Typography variant="caption" sx={{ color: tokens.muted }}>
                Overridden by {check.overrideBy ?? 'a reviewer'} · {formatDateTime(check.overrideAt)}
              </Typography>
              {check.overrideNote && (
                <Typography sx={{ fontSize: '0.85rem', fontStyle: 'italic', color: tokens.ink, overflowWrap: 'anywhere' }}>
                  “{check.overrideNote}”
                </Typography>
              )}
            </Box>
          )}

          {canOverride && (
            <Box sx={{ pt: 0.5 }}>
              <Button size="small" variant="outlined" onClick={onOverride}>Mark as passed</Button>
            </Box>
          )}
        </Stack>
      </Stack>
    </Box>
  );
}

function explain(check, past) {
  switch (check.status) {
    case 'PASSED':
      return 'No politically exposed person, sanctions or crime record matched this person.';
    case 'FAILED': {
      const n = check.matchCount ?? check.matches?.length ?? 0;
      const found = `${n} possible match${n === 1 ? '' : 'es'} found.`;
      return past
        ? `${found} Not cleared when this version was verified.`
        : `${found} Review each one below. If none is this person, mark the check as passed with your reason.`;
    }
    case 'OVERRIDDEN':
      return 'Possible matches were found and a reviewer cleared them as not this person.';
    case 'ERROR':
      if (past) return 'The PEP check could not complete before this version was verified.';
      return check.error || 'Internal error while running the PEP check. Try running it again.';
    default:
      if (past) return 'Still running when this version was verified.';
      return 'Screening against OpenSanctions. This usually takes a few seconds.';
  }
}

function byline(check) {
  const how = check.trigger === 'MANUAL' ? 'Run by hand' : 'Run automatically';
  return [
    check.requestedBy ? `${how} · ${check.requestedBy}` : how,
    formatDateTime(check.completedAt ?? check.createdAt),
    check.cacheHit ? 'cached result' : null,
  ].filter(Boolean).join(' · ');
}

function ScreenedAs({ check }) {
  return (
    <Typography variant="caption" sx={{ color: tokens.muted }}>
      Screened as <strong>{check.queryName}</strong>, born {formatDay(check.queryDob)}, living in{' '}
      {countryName(check.queryCountry) ?? check.queryCountry}
    </Typography>
  );
}

/* ---------- one match ---------- */

/**
 * One match, and in plain words why that record is on a watchlist.
 *
 * <p>Opening it loads the record (free upstream, cached on the server) and leads with the server's
 * summary: what the record is listed as, the offices held, who listed or sanctioned it and for
 * what. Nothing about how it was matched is shown. A reviewer deciding whether this is their
 * client needs to know what the record says, not how the matcher scored it. The structured
 * detail sits under "More details" for whoever wants it.
 *
 * <p>On a past version ({@code past}) nothing is loaded: the record is OpenSanctions' as it is today,
 * so what the version kept of the match is shown instead.
 */
function MatchCard({ match: m, dealId, nodeId, past }) {
  const [open, setOpen] = useState(false);

  return (
    <Box sx={{ border: `1px solid ${tokens.hairline}`, borderRadius: '10px', overflow: 'hidden' }}>
      <ButtonBase
        onClick={() => setOpen((v) => !v)}
        aria-expanded={open}
        sx={{
          display: 'flex', width: '100%', p: 1.25, textAlign: 'left', alignItems: 'flex-start',
          '&:hover': { backgroundColor: tokens.hover },
        }}
      >
        <Box sx={{ flexGrow: 1, minWidth: 0 }}>
          <Typography sx={{ fontSize: '0.9rem', fontWeight: 600, color: tokens.ink, overflowWrap: 'anywhere' }}>
            {m.caption ?? m.id}
          </Typography>
          {(m.position ?? []).length > 0 && (
            <Typography variant="caption" sx={{ display: 'block', color: tokens.ink, mt: 0.25 }}>
              {m.position.slice(0, 2).join('; ')}
            </Typography>
          )}
          <Stack direction="row" spacing={0.5} useFlexGap flexWrap="wrap" alignItems="center" sx={{ mt: 0.75 }}>
            {(m.topics ?? []).map((t) => <TopicChip key={t} topic={t} />)}
            {m.firstSeen && (
              <Typography variant="caption" sx={{ color: tokens.muted, ml: 0.5 }}>
                Listed since {formatDateLoose(m.firstSeen)}
              </Typography>
            )}
          </Stack>
        </Box>
        <ExpandMoreIcon
          fontSize="small"
          sx={{ color: tokens.muted, transition: 'transform 160ms', transform: open ? 'rotate(180deg)' : 'none' }}
        />
      </ButtonBase>

      <Collapse in={open} unmountOnExit>
        <Box sx={{ px: 1.5, pb: 1.5, pt: 1.25, borderTop: `1px solid ${tokens.hairline}` }}>
          {past ? <SavedMatch match={m} /> : <MatchRecord match={m} dealId={dealId} nodeId={nodeId} />}
        </Box>
      </Collapse>
    </Box>
  );
}

/** What a verified version kept of a match. Older runs kept fewer fields, so any may be missing. */
function SavedMatch({ match: m }) {
  return (
    <Stack spacing={1}>
      <Facts rows={[
        ['Name', m.caption],
        ['Listed as', (m.topics ?? []).map(topicLabel).join(', ')],
        ['Positions', (m.position ?? []).join('; ')],
        ['Born', (m.birthDate ?? []).map(formatDateLoose).join(', ')],
        ['Nationality', countries(m.nationality)],
        ['Country', countries(m.country)],
        ['Sources', (m.datasets ?? []).join(', ')],
        ['First listed', m.firstSeen && formatDateLoose(m.firstSeen)],
        ['Last changed', m.lastChange && formatDateLoose(m.lastChange)],
      ]} />
      <Typography variant="caption" sx={{ color: tokens.muted }}>
        Saved when this version was verified. The full record isn&apos;t kept.
      </Typography>
    </Stack>
  );
}

function MatchRecord({ match: m, dealId, nodeId }) {
  const [details, setDetails] = useState(false);
  const q = useQuery({
    queryKey: ['pepEntity', dealId, nodeId, m.id],
    queryFn: () => getPepEntity(dealId, nodeId, m.id),
    staleTime: 60 * 60 * 1000,
  });

  if (q.isLoading) return <Loading />;
  if (q.isError) {
    // Still say what little the match itself carries, so the card is never blank.
    const listedAs = (m.topics ?? []).map(topicLabel).join(', ');
    return (
      <Stack spacing={1}>
        <Typography variant="body2" sx={{ color: tokens.ink }}>
          {[listedAs && `Listed as: ${listedAs}`, (m.datasets ?? []).length > 0 && `Source: ${m.datasets.join(', ')}`]
            .filter(Boolean).join(' · ') || 'This record appears on a watchlist.'}
        </Typography>
        <Alert severity="warning" action={<Button size="small" onClick={() => q.refetch()}>Retry</Button>}>
          {q.error?.response?.data?.message || 'Could not load the details of this record.'}
        </Alert>
      </Stack>
    );
  }

  const d = q.data;
  const links = d.links ?? [];
  return (
    <Stack spacing={1.5}>
      <Box>
        <Label>Why this person is listed</Label>
        <Stack spacing={0.75}>
          {(d.summary ?? []).map((line, i) => (
            <Typography key={i} variant="body2" sx={{ color: tokens.ink, lineHeight: 1.55, overflowWrap: 'anywhere' }}>
              {line}
            </Typography>
          ))}
        </Stack>
      </Box>

      {links.length > 0 && (
        <Stack direction="row" spacing={1.5} useFlexGap flexWrap="wrap">
          {links.map((l) => (
            <Link
              key={l.url} href={l.url} target="_blank" rel="noopener noreferrer" variant="caption"
              sx={{ display: 'inline-flex', alignItems: 'center', gap: 0.5 }}
            >
              {l.label} <OpenInNewIcon sx={{ fontSize: '0.8rem' }} />
            </Link>
          ))}
        </Stack>
      )}

      <Box>
        <Button size="small" variant="text" onClick={() => setDetails((v) => !v)} sx={{ px: 0 }}
          endIcon={<ExpandMoreIcon sx={{ transition: 'transform 160ms', transform: details ? 'rotate(180deg)' : 'none' }} />}
        >
          {details ? 'Fewer details' : 'More details'}
        </Button>
        <Collapse in={details} unmountOnExit>
          <Box sx={{ mt: 1 }}><PepDetails d={d} /></Box>
        </Collapse>
      </Box>
    </Stack>
  );
}

function TopicChip({ topic }) {
  return (
    <Chip
      size="small"
      label={topicLabel(topic)}
      sx={{
        height: 20, fontSize: '0.7rem',
        backgroundColor: isSeriousTopic(topic) ? 'var(--cl-err-wash)' : 'var(--cl-warn-wash)',
        color: isSeriousTopic(topic) ? 'var(--cl-err-text)' : 'var(--cl-warn-text)',
      }}
    />
  );
}

/** The structured record under "More details": offices, listings, relations, facts and sources. */
function PepDetails({ d }) {
  const id = d.identity ?? {};
  const prov = d.provenance ?? {};
  const from = (prop, value) => {
    const hit = (prov[prop] ?? []).find((p) => p.value === value);
    return hit?.sources?.length ? `from ${hit.sources.join(', ')}` : null;
  };
  const fromList = (sources) => (sources?.length ? `from ${sources.join(', ')}` : null);
  const relations = d.relations ?? [];

  return (
    <Stack spacing={2} sx={{ p: 1.5, borderRadius: '8px', backgroundColor: tokens.tileRaised, border: `1px solid ${tokens.hairline}` }}>
      {d.positions?.length > 0 && (
        <Box>
          <Label>Positions held</Label>
          <Stack spacing={1}>
            {d.positions.slice(0, 8).map((p, i) => (
              <Box key={`${p.title}-${i}`}>
                <Stack direction="row" spacing={1} alignItems="center" useFlexGap flexWrap="wrap">
                  <Typography variant="body2" sx={{ fontWeight: 600, color: tokens.ink }}>{p.title ?? 'Unnamed position'}</Typography>
                  {/* No chip when the record gives no dates: "current" would be a guess. */}
                  {p.current != null && (
                    <Chip
                      size="small"
                      label={p.current ? 'Current' : 'Former'}
                      sx={{
                        height: 18, fontSize: '0.68rem',
                        backgroundColor: p.current ? 'var(--cl-err-wash)' : tokens.hover,
                        color: p.current ? 'var(--cl-err-text)' : tokens.muted,
                      }}
                    />
                  )}
                </Stack>
                <Typography variant="caption" sx={{ display: 'block', color: tokens.muted }}>
                  {[p.organization, p.subnationalArea, countries(p.countries), span(p.startDate, p.endDate),
                    p.constituency && `for ${p.constituency}`, p.politicalGroup].filter(Boolean).join(' · ')}
                </Typography>
                {fromList(p.sources) && <SourceLine text={fromList(p.sources)} />}
              </Box>
            ))}
            {d.positions.length > 8 && (
              <Typography variant="caption" sx={{ color: tokens.muted }}>and {d.positions.length - 8} more on the full record</Typography>
            )}
          </Stack>
        </Box>
      )}

      {d.sanctions?.length > 0 && (
        <Box>
          <Label>Sanctions</Label>
          <Stack spacing={1}>
            {d.sanctions.map((s, i) => (
              <Box key={i} sx={{ pl: 1, borderLeft: '3px solid var(--cl-err-border)' }}>
                <Typography variant="body2" sx={{ fontWeight: 600, color: tokens.ink }}>
                  {[s.authority, s.program].filter(Boolean).join(' — ') || 'Sanction'}
                </Typography>
                <Typography variant="caption" sx={{ display: 'block', color: tokens.muted }}>
                  {[s.listingDate && `Listed ${formatDateLoose(s.listingDate)}`, span(s.startDate, s.endDate), s.status]
                    .filter(Boolean).join(' · ')}
                </Typography>
                {(s.reason || s.description) && (
                  <Typography variant="body2" sx={{ color: tokens.ink }}>{s.reason || s.description}</Typography>
                )}
                {(s.endDate || s.duration) && (
                  <Typography variant="caption" sx={{ display: 'block', color: tokens.muted }}>
                    {s.endDate ? `Ended ${formatDateLoose(s.endDate)}` : s.duration}
                  </Typography>
                )}
                {s.provisions && <Typography variant="caption" sx={{ display: 'block', color: tokens.muted }}>{s.provisions}</Typography>}
                {fromList(s.sources) && <SourceLine text={fromList(s.sources)} />}
                {s.sourceUrl && (
                  <Link href={s.sourceUrl} target="_blank" rel="noopener noreferrer" variant="caption" sx={{ display: 'block' }}>
                    Listing
                  </Link>
                )}
              </Box>
            ))}
          </Stack>
        </Box>
      )}

      {relations.length > 0 && (
        <Box>
          <Label>Relatives and associates</Label>
          <Stack spacing={0.5}>
            {relations.slice(0, 10).map((r, i) => (
              <Stack key={i} direction="row" spacing={0.75} alignItems="center" useFlexGap flexWrap="wrap">
                <Typography variant="body2" sx={{ color: tokens.ink }}>
                  {r.name}{r.relationship ? ` (${r.relationship})` : ''}
                </Typography>
                {(r.topics ?? []).map((t) => <TopicChip key={t} topic={t} />)}
              </Stack>
            ))}
            {relations.length > 10 && (
              <Typography variant="caption" sx={{ color: tokens.muted }}>and {relations.length - 10} more on the full record</Typography>
            )}
          </Stack>
        </Box>
      )}

      <Box>
        <Label>About this person</Label>
        <Facts rows={[
          ['Name', (id.names ?? []).join('; ')],
          ['Also known as', (id.aliases ?? []).slice(0, 6).join('; ')],
          ['Born', withSource([(id.birthDates ?? []).map(formatDateLoose).join(', '), (id.birthPlaces ?? [])[0]]
            .filter(Boolean).join(', '), (id.birthDates ?? []).map((b) => from('birthDate', b)).find(Boolean))],
          ['Nationality', withSource(countries([...(id.nationalities ?? []), ...(id.citizenships ?? [])]),
            (id.nationalities ?? []).map((n) => from('nationality', n)).find(Boolean))],
          ['Country', countries(id.countries)],
          ['Party', (id.political ?? []).join(', ')],
          ['Education', (id.education ?? []).slice(0, 3).join('; ')],
          ['Listed as', (id.topics ?? []).map(topicLabel).join(', ')],
          ['Notes', (id.notes ?? []).slice(0, 2).join(' ')],
        ]} />
      </Box>

      {d.sources?.length > 0 && (
        <Box>
          <Label>Sources</Label>
          <Stack spacing={0.5}>
            {d.sources.map((s) => (
              <Tooltip key={s.name} title={s.summary ?? ''} placement="top-start" disableHoverListener={!s.summary}>
                <Typography variant="body2" sx={{ color: tokens.ink }}>
                  {s.url
                    ? <Link href={s.url} target="_blank" rel="noopener noreferrer">{s.title ?? s.name}</Link>
                    : (s.title ?? s.name)}
                  {s.publisher && <Typography component="span" variant="caption" sx={{ color: tokens.muted }}> · {s.publisher}</Typography>}
                </Typography>
              </Tooltip>
            ))}
          </Stack>
        </Box>
      )}

    </Stack>
  );
}

function SourceLine({ text }) {
  return <Typography variant="caption" sx={{ display: 'block', color: tokens.muted, fontStyle: 'italic' }}>{text}</Typography>;
}

/** A fact with its sources underneath, for the Facts grid. */
function withSource(value, source) {
  if (!value) return '';
  if (!source) return value;
  return <>{value}<SourceLine text={source} /></>;
}

/** "2017 – 2020", "Since 2023", "Until 2020", or nothing. */
function span(start, end) {
  if (start && end) return `${formatDateLoose(start)} – ${formatDateLoose(end)}`;
  if (start) return `Since ${formatDateLoose(start)}`;
  if (end) return `Until ${formatDateLoose(end)}`;
  return null;
}

/* ---------- history ---------- */

function History({ runs }) {
  return (
    <Box>
      <SectionTitle>Past checks</SectionTitle>
      <Stack spacing={1}>
        {runs.map((r) => {
          const d = pepDisplay(r.status);
          return (
            <Box key={r.id} sx={{ p: 1.25, borderRadius: '10px', border: `1px solid ${tokens.hairline}` }}>
              <Stack direction="row" spacing={1} alignItems="baseline" justifyContent="space-between">
                <Typography sx={{ fontSize: '0.8rem', fontWeight: 700, color: d.text }}>
                  {d.label}
                  {(r.status === 'FAILED' || r.status === 'OVERRIDDEN') && r.matchCount != null
                    && ` · ${r.matchCount} match${r.matchCount === 1 ? '' : 'es'}`}
                </Typography>
                <Typography sx={{ fontFamily: fonts.mono, fontSize: '0.72rem', color: tokens.muted, flexShrink: 0 }}>
                  {formatDateTime(r.completedAt ?? r.createdAt)}
                </Typography>
              </Stack>
              <Typography variant="caption" sx={{ display: 'block', color: tokens.muted, mt: 0.25 }}>
                {r.queryName} · {formatDay(r.queryDob)} · {countryName(r.queryCountry) ?? r.queryCountry}
              </Typography>
              <Typography variant="caption" sx={{ display: 'block', color: tokens.muted }}>
                {[r.trigger === 'MANUAL' ? `By hand${r.requestedBy ? ` · ${r.requestedBy}` : ''}` : 'Automatic',
                  r.cacheHit ? 'cached result' : null].filter(Boolean).join(' · ')}
              </Typography>
            </Box>
          );
        })}
      </Stack>
    </Box>
  );
}

/* ---------- small pieces ---------- */

function Facts({ rows }) {
  const shown = rows.filter(([, v]) => v);
  if (shown.length === 0) return null;
  return (
    <Box component="dl" sx={{ m: 0, display: 'grid', gridTemplateColumns: 'minmax(90px, auto) 1fr', columnGap: 2, rowGap: 0.5 }}>
      {shown.map(([k, v]) => [
        <Typography key={`${k}-k`} component="dt" variant="caption" sx={{ color: tokens.muted }}>{k}</Typography>,
        <Typography key={`${k}-v`} component="dd" variant="body2" sx={{ m: 0, color: tokens.ink, overflowWrap: 'anywhere' }}>{v}</Typography>,
      ])}
    </Box>
  );
}

function SectionTitle({ children }) {
  return <Typography sx={{ fontSize: '0.9rem', fontWeight: 600, color: tokens.ink, mb: 0.5 }}>{children}</Typography>;
}

function Label({ children }) {
  return (
    <Typography sx={{
      fontFamily: fonts.mono, fontSize: '0.62rem', letterSpacing: '0.12em', textTransform: 'uppercase',
      color: tokens.muted, mb: 0.5,
    }}
    >
      {children}
    </Typography>
  );
}

function Note({ children }) {
  return <Typography variant="body2" sx={{ color: tokens.muted }}>{children}</Typography>;
}

function Loading() {
  return (
    <Stack alignItems="center" sx={{ py: 3 }}>
      <CircularProgress size={22} />
    </Stack>
  );
}

function countries(codes) {
  const list = [...new Set((codes ?? []).map((c) => String(c).toUpperCase()))];
  return list.map((c) => countryName(c) ?? c).join(', ');
}

/**
 * A calendar date ("1980-07-26") as "26 Jul 1980". Built as a local date: parsing the string
 * directly reads it as UTC midnight, which is the previous day anywhere west of Greenwich.
 */
function formatDay(s) {
  const m = /^(\d{4})-(\d{2})-(\d{2})/.exec(s ?? '');
  if (!m) return s ?? '—';
  return new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]))
    .toLocaleDateString('en-NZ', { day: 'numeric', month: 'short', year: 'numeric' });
}

/** OpenSanctions dates can be a year, a month or a full date; only the last is reformatted. */
function formatDateLoose(s) {
  return formatDay(String(s));
}

function joinWords(words) {
  if (words.length <= 1) return words.join('');
  return `${words.slice(0, -1).join(', ')} and ${words[words.length - 1]}`;
}
