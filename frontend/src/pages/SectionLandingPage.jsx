import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Box, Button, Stack, Tooltip, Typography } from '@mui/material';
import { useNavigate } from 'react-router-dom';
import { PageHeader } from '../components/PageHeader.jsx';
import { BentoTile, Eyebrow } from '../components/bento/BentoTile.jsx';
import { ReviewDialog } from '../components/documents/ReviewDialog.jsx';
import { reviewMetaFor } from '../components/documents/reviewStatus.jsx';
import { listDocumentReviews, reviewStatusOf } from '../api/documentReviews.js';
import { isReviewableModule, visibleGroupsFor } from '../navigation/moduleRegistry.jsx';
import { useDashboardScope } from '../dashboard/DashboardScope.jsx';
import { useAuth } from '../auth/AuthContext.jsx';
import { canAccessAllModules, canManageReview } from '../auth/roles.js';
import { tokens, fonts } from '../theme/theme.js';

const dateFmt = (iso) =>
  iso ? new Date(iso + 'T00:00:00').toLocaleDateString('en-NZ', { day: '2-digit', month: 'short', year: 'numeric' }) : '—';

/**
 * The landing page behind every menu section header: one card per module in the section,
 * each showing its review status and due date, with a Review action for the roles that may
 * manage it. Replaces the old "Coming soon" placeholder on the group routes.
 *
 * Driven entirely by the module registry, so a new module appears here automatically.
 */
export function SectionLandingPage({ group }) {
  const { user } = useAuth();
  const { firm, branch } = useDashboardScope();
  const [reviewing, setReviewing] = useState(null);
  const navigate = useNavigate();

  const mayReview = canManageReview(user?.role);

  // The router hands this page the registry group unfiltered, so the role narrowing that the
  // sidebar and the dashboard already apply has to be repeated here — otherwise FINANCE, who may
  // open this landing for its one module, sees a card per module in the whole section.
  const items = visibleGroupsFor(user?.role).find((g) => g.to === group.to)?.items ?? group.items;

  const sectionHasReviews = items.some((i) => isReviewableModule(i.id));

  // One fetch for the whole section; every card reads its own row out of the result.
  const reviewsQ = useQuery({
    queryKey: ['documentReviews', firm?.id ?? null, branch?.id ?? null],
    queryFn: () => listDocumentReviews({ firmId: firm?.id, branchId: branch?.id }),
    // Only the full-workspace roles may read review schedules; FINANCE and the Sales Manager
    // reach this landing for their Reporting modules but would be refused.
    enabled: sectionHasReviews && canAccessAllModules(user?.role),
  });
  const reviewByModule = Object.fromEntries((reviewsQ.data ?? []).map((r) => [r.moduleKey, r]));

  const count = items.length;

  return (
    <Stack spacing={2.5}>
      <PageHeader
        eyebrow={[
          `${count} ${count === 1 ? 'module' : 'modules'}`,
          firm?.name,
          branch?.name,
        ].filter(Boolean).join(' · ')}
        title={group.title}
      />

      <Box sx={{
        display: 'grid',
        gap: { xs: 1.5, md: 2 },
        gridTemplateColumns: { xs: '1fr', sm: 'repeat(auto-fill, minmax(280px, 1fr))' },
      }}>
        {items.map((item, i) => {
          const reviewable = isReviewableModule(item.id);
          const review = reviewable ? reviewByModule[item.id] ?? null : null;
          const meta = reviewable ? reviewMetaFor(reviewStatusOf(review)) : null;
          const StatusIcon = meta?.Icon;

          return (
            // The whole card opens the module. A click handler rather than `to`: a link would wrap
            // the Review button below, which must open its dialog without leaving the page.
            <BentoTile
              key={item.id}
              index={i}
              onClick={() => navigate(item.to)}
              ariaLabel={`Open ${item.label}`}
              sx={{ p: 2.75 }}
            >
              {/* Icon + review status */}
              <Box sx={{ display: 'flex', alignItems: 'flex-start', justifyContent: 'space-between', gap: 1, mb: 2 }}>
                <Box sx={{
                  width: 44, height: 44, borderRadius: '13px', flexShrink: 0,
                  display: 'flex', alignItems: 'center', justifyContent: 'center',
                  backgroundColor: tokens.blueWash, color: tokens.blue,
                }}>
                  {item.icon}
                </Box>
                {meta && (
                  <Tooltip title={meta.label}>
                    <Box sx={{
                      width: 30, height: 30, borderRadius: '10px', flexShrink: 0,
                      display: 'flex', alignItems: 'center', justifyContent: 'center',
                      backgroundColor: `color-mix(in srgb, ${meta.color} 11%, transparent)`,
                      boxShadow: `inset 0 0 0 1px color-mix(in srgb, ${meta.color} 15%, transparent)`,
                    }}>
                      <StatusIcon sx={{ fontSize: 18, color: meta.color }} />
                    </Box>
                  </Tooltip>
                )}
              </Box>

              <Typography sx={{
                fontFamily: fonts.display, fontWeight: 500, fontSize: '1.12rem',
                letterSpacing: '-0.02em', color: tokens.ink,
              }}>
                {item.label}
              </Typography>
              <Typography sx={{ mt: 0.75, mb: 1.75, fontSize: '0.84rem', color: tokens.muted, lineHeight: 1.45 }}>
                {item.blurb}
              </Typography>


              {/* Review footer — date, plus the action for roles that may manage it */}
              {reviewable && (
                // Pinned to the foot of the card, so footers line up across a row of cards.
                <Box sx={{
                  mt: 'auto', pt: 1.25, borderTop: `1px solid ${tokens.hairline}`,
                  display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 1,
                }}>
                  <Box sx={{ minWidth: 0 }}>
                    <Eyebrow>Review date</Eyebrow>
                    <Typography sx={{
                      mt: 0.4, fontFamily: fonts.mono, fontSize: '0.78rem', whiteSpace: 'nowrap',
                      color: meta.color, fontWeight: 700,
                    }}>
                      {dateFmt(review?.nextReviewDate)}
                    </Typography>
                  </Box>
                  {mayReview && (
                    <Button
                      size="small"
                      variant="outlined"
                      startIcon={<StatusIcon sx={{ color: `${meta.color} !important` }} />}
                      // Kept to itself: neither the click nor Enter/Space should reach the card.
                      onClick={(e) => { e.stopPropagation(); setReviewing(item); }}
                      onKeyDown={(e) => e.stopPropagation()}
                      sx={{ flexShrink: 0 }}
                    >
                      Review
                    </Button>
                  )}
                </Box>
              )}
            </BentoTile>
          );
        })}
      </Box>

      <ReviewDialog
        open={Boolean(reviewing)}
        onClose={() => setReviewing(null)}
        moduleKey={reviewing?.id}
        title={reviewing?.label ?? ''}
        review={reviewing ? reviewByModule[reviewing.id] ?? null : null}
      />
    </Stack>
  );
}
