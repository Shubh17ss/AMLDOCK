import { useState } from 'react';
import { Box, Button, Stack, Tab, Tabs, Typography } from '@mui/material';
import AddIcon from '@mui/icons-material/Add';
import { SessionsTab } from '../pages/training/SessionsTab.jsx';
import { CoursesTab } from '../pages/training/CoursesTab.jsx';
import { ProvidersTab } from '../pages/training/ProvidersTab.jsx';
import { PLATFORM_SCOPE } from '../pages/training/trainingScope.js';
import { tokens } from '../theme/theme.js';

/**
 * Platform console › Training: AMLDOCK's own register, with the same tabs as Staff Training. A
 * course or session made here goes to everyone who takes training in every reporting entity —
 * and to everyone who joins later — tagged AMLDOCK, and only this console can change it.
 */
export function PlatformTrainingPage() {
  const [tab, setTab] = useState('sessions');
  const [open, setOpen] = useState(null);
  const create = { sessions: 'Create session', courses: 'Create course', providers: 'Add provider' }[tab];

  return (
    <Stack spacing={2.5}>
      <Box>
        <Typography variant="h4" sx={{ fontWeight: 800, letterSpacing: '-0.03em', color: tokens.ink }}>
          AMLDOCK training
        </Typography>
        <Typography sx={{ fontSize: '0.9rem', color: tokens.muted, mt: 0.5 }}>
          Assigned automatically to everyone who takes training, in every reporting entity. Nobody is
          emailed; it appears in their My Training, tagged AMLDOCK.
        </Typography>
      </Box>
      <Stack direction="row" alignItems="center" justifyContent="space-between" sx={{ flexWrap: 'wrap', gap: 2 }}>
        <Tabs value={tab} onChange={(_, v) => setTab(v)}>
          <Tab value="sessions" label="Sessions" />
          <Tab value="courses" label="Courses" />
          <Tab value="providers" label="Providers" />
        </Tabs>
        <Button variant="contained" startIcon={<AddIcon />} onClick={() => setOpen(tab)}>{create}</Button>
      </Stack>
      {tab === 'sessions' && (
        <SessionsTab scope={PLATFORM_SCOPE} createOpen={open === 'sessions'} onCloseCreate={() => setOpen(null)} />
      )}
      {tab === 'courses' && (
        <CoursesTab scope={PLATFORM_SCOPE} createOpen={open === 'courses'} onCloseCreate={() => setOpen(null)} />
      )}
      {tab === 'providers' && (
        <ProvidersTab scope={PLATFORM_SCOPE} addOpen={open === 'providers'} onCloseAdd={() => setOpen(null)} />
      )}
    </Stack>
  );
}
