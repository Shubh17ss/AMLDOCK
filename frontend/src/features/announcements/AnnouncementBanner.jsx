import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Alert, AlertTitle, Stack, alpha } from '@mui/material';
import CampaignRoundedIcon from '@mui/icons-material/CampaignRounded';
import { activeAnnouncements, dismissAnnouncement } from '../../api/announcements.js';

const KEY = ['announcements', 'active'];

/**
 * Notices from the AMLDOCK team (Platform Console › Notify) — a known bug, planned maintenance —
 * shown at the top of every app page until the user closes them or the team ends them. Closing is
 * remembered on the server, so it holds on every device.
 */
export function AnnouncementBanner() {
  const qc = useQueryClient();
  const q = useQuery({
    queryKey: KEY,
    queryFn: activeAnnouncements,
    staleTime: 5 * 60 * 1000,
    refetchOnWindowFocus: true,
    // A banner is a courtesy: never let a failure here disturb the page.
    retry: false,
  });

  const dismiss = useMutation({
    mutationFn: (id) => dismissAnnouncement(id),
    // Gone at once; the refetch confirms it.
    onMutate: (id) => qc.setQueryData(KEY, (list) => (list ?? []).filter((a) => a.id !== id)),
    onSettled: () => qc.invalidateQueries({ queryKey: KEY }),
  });

  const notices = q.data ?? [];
  if (notices.length === 0) return null;

  return (
    <Stack spacing={1} sx={{ mb: { xs: 2, md: 3 } }} role="region" aria-label="Notices from AMLDOCK">
      {notices.map((n) => (
        <Alert
          key={n.id}
          severity="error"
          variant="outlined"
          icon={<CampaignRoundedIcon fontSize="inherit" />}
          onClose={() => dismiss.mutate(n.id)}
          slotProps={{ closeButton: { 'aria-label': `Dismiss notice: ${n.title}` } }}
          sx={(t) => ({
            alignItems: 'flex-start',
            color: t.palette.text.primary,
            bgcolor: alpha(t.palette.error.main, 0.07),
            border: `1px solid ${alpha(t.palette.error.main, 0.35)}`,
            '& .MuiAlert-icon': { color: t.palette.error.main },
          })}
        >
          <AlertTitle sx={{ fontWeight: 700, mb: 0.25 }}>{n.title}</AlertTitle>
          <span style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{n.message}</span>
        </Alert>
      ))}
    </Stack>
  );
}
