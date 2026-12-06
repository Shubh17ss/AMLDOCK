import { useState } from 'react';
import { Navigate, useSearchParams } from 'react-router-dom';
import { Box, Chip, Link, Stack, Tab, Tabs, Typography } from '@mui/material';
import CheckCircleRoundedIcon from '@mui/icons-material/CheckCircleRounded';
import CancelRoundedIcon from '@mui/icons-material/CancelRounded';
import { useAuth } from '../auth/AuthContext.jsx';
import { QUERY_RAISER_ROLES, roleLabel } from '../auth/roles.js';
import { PageHeader } from '../components/PageHeader.jsx';
import { ContactAdminDialog } from '../features/firm/ContactAdminDialog.jsx';
import { ROLE_GUIDES, guideFor, hasUserGuide } from '../features/guide/roleGuide.js';
import { tokens, fonts, shadows } from '../theme/theme.js';

/**
 * Help › User guide: what every firm role may and may not do, one tab per role.
 *
 * <p>Every firm user sees every role, so a manager can check what their staff can do and anyone
 * can see who to ask for what. The page opens on the signed-in user's own role; the chosen tab
 * lives in `?role=` so a link can point straight at one.
 *
 * <p>Content lives in features/guide/roleGuide.js. Contact Support raises the same query the
 * Reporting Entity page does, and is offered to the same roles.
 */
export function UserGuidePage() {
  const { user } = useAuth();
  const [params, setParams] = useSearchParams();
  const [contactOpen, setContactOpen] = useState(false);
  const mayContact = QUERY_RAISER_ROLES.includes(user?.role);

  if (!hasUserGuide(user?.role)) return <Navigate to="/dashboard" replace />;

  const requested = params.get('role');
  const selected = guideFor(requested) ? requested : user.role;
  const guide = guideFor(selected);

  const select = (role) => {
    const next = new URLSearchParams(params);
    if (role === user.role) next.delete('role'); else next.set('role', role);
    setParams(next, { replace: true });
  };

  return (
    <Stack spacing={3} sx={{ width: '100%', maxWidth: 960, mx: 'auto' }}>
      <PageHeader
        eyebrow="help · user guide"
        title="User guide"
        subtitle={`You are signed in as ${roleLabel(user.role)}. Pick any role to see what it can and can’t do.`}
        actions={mayContact && (
          <Link
            component="button"
            type="button"
            underline="always"
            onClick={() => setContactOpen(true)}
            sx={{ color: tokens.blue, fontWeight: 400, fontSize: '0.92rem' }}
          >
            Contact Support
          </Link>
        )}
      />

      <Tabs
        value={selected}
        onChange={(_, v) => select(v)}
        variant="scrollable"
        scrollButtons="auto"
        allowScrollButtonsMobile
        aria-label="Roles"
        sx={{
          borderBottom: `1px solid ${tokens.hairline}`,
          '& .MuiTab-root': { fontSize: '0.82rem' },
        }}
      >
        {ROLE_GUIDES.map((g) => (
          <Tab
            key={g.role}
            value={g.role}
            id={`guide-tab-${g.role}`}
            aria-controls={`guide-panel-${g.role}`}
            label={g.role === user.role ? `${g.label} (you)` : g.label}
          />
        ))}
      </Tabs>

      <Legend />

      <RolePanel key={guide.role} guide={guide} own={guide.role === user.role} />

      {mayContact && <ContactAdminDialog open={contactOpen} onClose={() => setContactOpen(false)} />}
    </Stack>
  );
}

function Legend() {
  return (
    <Stack direction="row" spacing={2.5} sx={{ flexWrap: 'wrap', rowGap: 1 }}>
      <LegendItem Icon={CheckCircleRoundedIcon} color="var(--cl-ok-text)" label="What this role can do" />
      <LegendItem Icon={CancelRoundedIcon} color="var(--cl-err-text)" label="What this role can’t do" />
    </Stack>
  );
}

function LegendItem({ Icon, color, label }) {
  return (
    <Stack direction="row" spacing={0.75} alignItems="center">
      <Icon sx={{ fontSize: 18, color }} />
      <Typography sx={{ fontSize: '0.85rem', color: tokens.muted }}>{label}</Typography>
    </Stack>
  );
}

/** One role's tab panel: a card ruled and washed in the role's colour, then the two lists. */
function RolePanel({ guide, own }) {
  const twin = guide.sameAs ? guideFor(guide.sameAs) : null;
  return (
    <Box
      role="tabpanel"
      id={`guide-panel-${guide.role}`}
      aria-labelledby={`guide-tab-${guide.role}`}
      sx={{
        borderRadius: '16px',
        border: `1px solid ${tokens.hairline}`,
        borderLeft: `4px solid ${guide.accent}`,
        background: `linear-gradient(90deg, color-mix(in srgb, ${guide.accent} 9%, ${tokens.tile}) 0%, ${tokens.tile} 55%)`,
        boxShadow: own ? shadows.md : shadows.sm,
        p: { xs: 2, sm: 2.5 },
        opacity: 0,
        animation: 'guideRise 0.4s cubic-bezier(0.22,1,0.36,1) forwards',
        '@keyframes guideRise': {
          from: { opacity: 0, transform: 'translateY(8px)' },
          to: { opacity: 1, transform: 'translateY(0)' },
        },
        '@media (prefers-reduced-motion: reduce)': { opacity: 1, animation: 'none' },
      }}
    >
      <Stack direction="row" spacing={1} alignItems="center" sx={{ flexWrap: 'wrap', rowGap: 0.75 }}>
        <Typography component="h2" sx={{
          fontFamily: fonts.display, fontWeight: 600, fontSize: '1.15rem',
          letterSpacing: '-0.02em', color: tokens.ink, mr: 0.5,
        }}>
          {guide.label}
        </Typography>
        <Chip
          size="small"
          label={guide.level}
          variant="outlined"
          sx={{
            height: 20, fontSize: '0.68rem', fontFamily: fonts.mono, letterSpacing: '0.06em',
            textTransform: 'uppercase', borderColor: guide.accent, color: tokens.ink,
          }}
        />
        {own && (
          <Chip
            size="small"
            label="You"
            sx={{ height: 20, fontSize: '0.7rem', fontWeight: 700, backgroundColor: guide.accent, color: '#fff' }}
          />
        )}
      </Stack>
      <Typography sx={{ fontSize: '0.9rem', color: tokens.muted, mt: 0.75 }}>{guide.summary}</Typography>
      {twin && (
        <Typography sx={{ fontSize: '0.85rem', color: tokens.ink, mt: 0.75 }}>
          Same rights as {twin.label} — only the title differs.
        </Typography>
      )}

      <Box sx={{
        mt: 2,
        display: 'grid',
        gap: { xs: 1.5, md: 2.5 },
        gridTemplateColumns: { xs: '1fr', md: '1fr 1fr' },
        alignItems: 'start',
      }}>
        <PointList
          heading="Can"
          items={guide.can}
          Icon={CheckCircleRoundedIcon}
          color="var(--cl-ok-text)"
          wash="var(--cl-ok-wash)"
          border="var(--cl-ok-border)"
        />
        <PointList
          heading="Can’t"
          items={guide.cannot}
          Icon={CancelRoundedIcon}
          color="var(--cl-err-text)"
          wash="var(--cl-err-wash)"
          border="var(--cl-err-border)"
        />
      </Box>
    </Box>
  );
}

function PointList({ heading, items, Icon, color, wash, border }) {
  return (
    <Box sx={{ borderRadius: '12px', backgroundColor: wash, border: `1px solid ${border}`, p: 1.5 }}>
      <Typography sx={{
        fontFamily: fonts.mono, fontSize: '0.66rem', letterSpacing: '0.14em',
        textTransform: 'uppercase', fontWeight: 600, color, mb: 1,
      }}>
        {heading}
      </Typography>
      <Stack component="ul" spacing={0.9} sx={{ listStyle: 'none', m: 0, p: 0 }}>
        {items.map((text) => (
          <Stack component="li" key={text} direction="row" spacing={1} alignItems="flex-start">
            <Icon sx={{ fontSize: 17, color, mt: '2px', flexShrink: 0 }} />
            <Typography sx={{ fontSize: '0.875rem', lineHeight: 1.45, color: tokens.ink }}>{text}</Typography>
          </Stack>
        ))}
      </Stack>
    </Box>
  );
}
