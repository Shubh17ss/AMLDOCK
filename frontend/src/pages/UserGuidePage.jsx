import { useState } from 'react';
import { Navigate } from 'react-router-dom';
import { Box, Chip, Link, Stack, Typography } from '@mui/material';
import CheckCircleRoundedIcon from '@mui/icons-material/CheckCircleRounded';
import CancelRoundedIcon from '@mui/icons-material/CancelRounded';
import { useAuth } from '../auth/AuthContext.jsx';
import { QUERY_RAISER_ROLES, roleLabel } from '../auth/roles.js';
import { PageHeader } from '../components/PageHeader.jsx';
import { ContactAdminDialog } from '../features/firm/ContactAdminDialog.jsx';
import { guideTiersFor, isOwnRole } from '../features/guide/roleGuide.js';
import { tokens, fonts, shadows } from '../theme/theme.js';

/** How far each lower tier steps in from the one above it — the indentation is the hierarchy. */
const STEP = { xs: 1.25, sm: 3 };

/**
 * Help › User guide: what the signed-in user's role may and may not do, followed by every role
 * below theirs, so a manager can see what their staff can and can't do too.
 *
 * <p>Content lives in features/guide/roleGuide.js. Contact Support raises the same query the
 * Reporting Entity page does, and is offered to the same roles.
 */
export function UserGuidePage() {
  const { user } = useAuth();
  const [contactOpen, setContactOpen] = useState(false);
  const tiers = guideTiersFor(user?.role);
  const mayContact = QUERY_RAISER_ROLES.includes(user?.role);

  if (tiers.length === 0) return <Navigate to="/dashboard" replace />;

  return (
    <Stack spacing={3} sx={{ width: '100%', maxWidth: 960, mx: 'auto' }}>
      <PageHeader
        eyebrow="help · user guide"
        title="User guide"
        subtitle={`You are signed in as ${roleLabel(user?.role)}. Your role comes first, then each role below it.`}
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

      <Legend />

      <Stack spacing={2}>
        {tiers.map((tier, depth) => (
          <TierCard key={tier.id} tier={tier} depth={depth} role={user?.role} />
        ))}
      </Stack>

      {mayContact && <ContactAdminDialog open={contactOpen} onClose={() => setContactOpen(false)} />}
    </Stack>
  );
}

function Legend() {
  return (
    <Stack direction="row" spacing={2.5} sx={{ flexWrap: 'wrap', rowGap: 1 }}>
      <LegendItem Icon={CheckCircleRoundedIcon} color="var(--cl-ok-text)" label="What you can do" />
      <LegendItem Icon={CancelRoundedIcon} color="var(--cl-err-text)" label="What you can’t do" />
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

/** One tier: a card indented by its depth, ruled and washed in the tier's colour. */
function TierCard({ tier, depth, role }) {
  const own = tier.roles.some((r) => isOwnRole(r, role));
  return (
    <Box
      sx={{
        ml: { xs: depth * STEP.xs, sm: depth * STEP.sm },
        borderRadius: '16px',
        border: `1px solid ${tokens.hairline}`,
        borderLeft: `4px solid ${tier.accent}`,
        background: `linear-gradient(90deg, color-mix(in srgb, ${tier.accent} 9%, ${tokens.tile}) 0%, ${tokens.tile} 55%)`,
        boxShadow: own ? shadows.md : shadows.sm,
        p: { xs: 2, sm: 2.5 },
        opacity: 0,
        animation: 'guideRise 0.5s cubic-bezier(0.22,1,0.36,1) forwards',
        animationDelay: `${depth * 70}ms`,
        '@keyframes guideRise': {
          from: { opacity: 0, transform: 'translateY(8px)' },
          to: { opacity: 1, transform: 'translateY(0)' },
        },
        '@media (prefers-reduced-motion: reduce)': { opacity: 1, animation: 'none' },
      }}
    >
      <Stack direction="row" spacing={1.25} alignItems="center" sx={{ flexWrap: 'wrap', rowGap: 0.75 }}>
        <Box sx={{
          width: 26, height: 26, borderRadius: '8px', flexShrink: 0,
          display: 'grid', placeItems: 'center',
          backgroundColor: tier.accent, color: '#fff',
          fontFamily: fonts.mono, fontSize: '0.75rem', fontWeight: 600,
        }}>
          {depth + 1}
        </Box>
        <Typography component="h2" sx={{
          fontFamily: fonts.display, fontWeight: 600, fontSize: '1.15rem',
          letterSpacing: '-0.02em', color: tokens.ink,
        }}>
          {tier.title}
        </Typography>
      </Stack>
      <Typography sx={{ fontSize: '0.9rem', color: tokens.muted, mt: 0.75 }}>{tier.summary}</Typography>

      <Stack spacing={2} sx={{ mt: 2 }}>
        {tier.roles.map((entry) => (
          <RoleBlock key={entry.role} entry={entry} accent={tier.accent} own={isOwnRole(entry, role)} />
        ))}
      </Stack>
    </Box>
  );
}

/** One role inside a tier: its name, then the can and can't lists side by side (stacked on a phone). */
function RoleBlock({ entry, accent, own }) {
  return (
    <Box sx={{
      pl: { xs: 1.25, sm: 2 },
      borderLeft: `2px dashed color-mix(in srgb, ${accent} 45%, transparent)`,
    }}>
      <Stack direction="row" spacing={1} alignItems="center" sx={{ mb: 1.25, flexWrap: 'wrap', rowGap: 0.5 }}>
        <Typography sx={{ fontWeight: 700, fontSize: '0.95rem', color: tokens.ink }}>{entry.label}</Typography>
        {own && (
          <Chip
            size="small"
            label="You"
            sx={{ height: 20, fontSize: '0.7rem', fontWeight: 700, backgroundColor: accent, color: '#fff' }}
          />
        )}
      </Stack>
      <Box sx={{
        display: 'grid',
        gap: { xs: 1.5, md: 2.5 },
        gridTemplateColumns: { xs: '1fr', md: '1fr 1fr' },
      }}>
        <PointList
          heading="Can"
          items={entry.can}
          Icon={CheckCircleRoundedIcon}
          color="var(--cl-ok-text)"
          wash="var(--cl-ok-wash)"
          border="var(--cl-ok-border)"
        />
        <PointList
          heading="Can’t"
          items={entry.cannot}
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
