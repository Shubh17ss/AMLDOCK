import { useEffect, useState } from 'react';
import { useLocation } from 'react-router-dom';
import { useMutation } from '@tanstack/react-query';
import {
  Alert, Button, Dialog, DialogActions, DialogContent, DialogTitle, Stack, TextField, Typography,
} from '@mui/material';
import { reportIssue } from '../../api/platformIssues.js';
import { useToast } from '../../components/ToastProvider.jsx';
import { tokens } from '../../theme/theme.js';

const MAX_DESCRIPTION = 4000;
const MIN_DESCRIPTION = 3;

/**
 * Reports a problem with AMLDOCK to the platform team. Lands in Platform Console › Issues with the
 * page it was reported from; every platform admin is emailed, and so is the reporter, as an
 * acknowledgement.
 */
export function ReportIssueDialog({ open, onClose }) {
  const { showToast } = useToast();
  const { pathname } = useLocation();
  const [description, setDescription] = useState('');
  const [error, setError] = useState(null);

  useEffect(() => {
    if (open) { setDescription(''); setError(null); }
  }, [open]);

  const mut = useMutation({
    mutationFn: () => reportIssue({ description: description.trim(), pagePath: pathname }),
    onSuccess: () => {
      showToast({ severity: 'success', message: 'Issue reported — we’ve emailed you a confirmation' });
      onClose();
    },
    onError: (e) => setError(e.response?.data?.fieldErrors?.[0]?.message
      || e.response?.data?.message || 'That didn’t go through. Try again.'),
  });

  const tooShort = description.trim().length < MIN_DESCRIPTION;

  return (
    <Dialog open={open} onClose={mut.isPending ? undefined : onClose} maxWidth="sm" fullWidth>
      <DialogTitle component="div" sx={{ pb: 1 }}>
        <Typography variant="h6" component="h2">Report an issue</Typography>
        <Typography sx={{ fontSize: '0.85rem', color: tokens.muted, mt: 0.5 }}>
          Tell us what happened and what you expected instead. The AMLDOCK team is emailed straight
          away, and you’ll get a confirmation by email.
        </Typography>
      </DialogTitle>
      <DialogContent>
        <Stack spacing={2} sx={{ mt: 1 }}>
          <TextField
            label="Describe the issue"
            multiline
            minRows={5}
            fullWidth
            autoFocus
            value={description}
            onChange={(e) => { setDescription(e.target.value.slice(0, MAX_DESCRIPTION)); setError(null); }}
            helperText={`${description.length} / ${MAX_DESCRIPTION}`}
            slotProps={{ formHelperText: { sx: { textAlign: 'right' } } }}
          />
          {error && <Alert severity="error">{error}</Alert>}
        </Stack>
      </DialogContent>
      <DialogActions sx={{ px: 3, pb: 2.5 }}>
        <Button onClick={onClose} disabled={mut.isPending}>Cancel</Button>
        <Button variant="contained" disabled={tooShort || mut.isPending} onClick={() => mut.mutate()}>
          {mut.isPending ? 'Sending…' : 'Submit'}
        </Button>
      </DialogActions>
    </Dialog>
  );
}
