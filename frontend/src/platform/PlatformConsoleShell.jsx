import { NavLink, Outlet, Link as RouterLink } from 'react-router-dom';
import { Box, Button, Stack, Typography } from '@mui/material';
import { useAuth } from '../auth/AuthContext.jsx';
import { tokens, fonts } from '../theme/theme.js';
import {
  PLATFORM_CONSOLE_PATH, PLATFORM_ISSUES_PATH, PLATFORM_NOTIFY_PATH, PLATFORM_TRAINING_PATH,
} from './paths.js';

const NAV = [
  { to: PLATFORM_CONSOLE_PATH, label: 'Overview', end: true },
  { to: PLATFORM_TRAINING_PATH, label: 'Training' },
  { to: PLATFORM_ISSUES_PATH, label: 'Issues' },
  { to: PLATFORM_NOTIFY_PATH, label: 'Notify' },
];

/**
 * The platform console's frame: AMLDOCK as a whole, opened in its own tab from ROOT's dashboard.
 *
 * <p>Deliberately outside AppShell — no DashboardScopeProvider, no scope selector, no
 * ScopeRequiredDialog — so nothing here is about one reporting entity or branch.
 */
export function PlatformConsoleShell() {
  const { user } = useAuth();
  return (
    <Box sx={{
      minHeight: '100vh',
      backgroundColor: tokens.canvas,
      backgroundImage: `radial-gradient(1200px 400px at 10% -10%, color-mix(in srgb, ${tokens.blue} 7%, transparent), transparent)`,
    }}>
      <Box component="header" sx={{ borderBottom: `1px solid ${tokens.hairline}`, backgroundColor: tokens.tile }}>
        <Stack direction="row" alignItems="center" spacing={3}
               sx={{ maxWidth: 1200, mx: 'auto', px: { xs: 2, md: 3 }, py: 1.5, flexWrap: 'wrap', rowGap: 1 }}>
          <Box>
            <Typography sx={{ fontFamily: fonts.mono, fontSize: '0.62rem', letterSpacing: '0.16em', color: tokens.blue }}>
              AMLDOCK
            </Typography>
            <Typography sx={{ fontFamily: fonts.display, fontSize: '1.15rem', fontWeight: 600, color: tokens.ink, letterSpacing: '-0.02em' }}>
              Platform console
            </Typography>
          </Box>
          <Stack component="nav" direction="row" spacing={0.5} sx={{ flex: 1 }}>
            {NAV.map((n) => (
              <Button key={n.to} component={NavLink} to={n.to} end={n.end} size="small"
                      sx={{
                        color: tokens.muted, borderRadius: 999, px: 1.75,
                        '&.active': { color: tokens.ink, backgroundColor: tokens.blueWash },
                      }}>
                {n.label}
              </Button>
            ))}
          </Stack>
          <Typography sx={{ fontSize: '0.82rem', color: tokens.muted }}>{user?.fullName || user?.email}</Typography>
          <Button component={RouterLink} to="/dashboard" size="small" variant="outlined">Back to the app</Button>
        </Stack>
      </Box>
      <Box component="main" sx={{ maxWidth: 1200, mx: 'auto', px: { xs: 2, md: 3 }, py: { xs: 3, md: 4 } }}>
        <Outlet />
      </Box>
    </Box>
  );
}
