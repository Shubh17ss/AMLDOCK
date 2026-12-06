import { useEffect, useState } from 'react';
import {
  Alert, Box, Button, Dialog, DialogActions, DialogContent, DialogContentText,
  DialogTitle, TextField,
} from '@mui/material';

/**
 * Asks for the note a status change needs, then runs it.
 *
 * One component for hold / verify / revert — they differ only in wording and button colour, and
 * every one of them writes a note to the deal's timeline. The 3-character floor matches the
 * server's (DealLifecycleService.requireNote) so the dialog fails fast rather than round-tripping.
 */
export function StatusNoteDialog({
  open, title, prompt, confirmLabel, confirmColor = 'primary',
  label = 'Note', onClose, onSubmit, submitting,
}) {
  const [note, setNote] = useState('');
  const [error, setError] = useState(null);

  useEffect(() => {
    if (open) { setNote(''); setError(null); }
  }, [open]);

  const submit = async (e) => {
    e.preventDefault();
    if (note.trim().length < 3) { setError('Please write at least 3 characters'); return; }
    try {
      await onSubmit(note.trim());
    } catch (err) {
      setError(err.response?.data?.message || 'That didn’t go through. Try again.');
    }
  };

  return (
    <Dialog open={open} onClose={onClose} maxWidth="sm" fullWidth>
      <Box component="form" onSubmit={submit}>
        <DialogTitle>{title}</DialogTitle>
        <DialogContent>
          {prompt && <DialogContentText sx={{ mb: 2 }}>{prompt}</DialogContentText>}
          <TextField
            autoFocus
            label={label}
            value={note}
            onChange={(e) => setNote(e.target.value)}
            multiline
            minRows={4}
            fullWidth
            required
            helperText={`${note.length} characters`}
          />
          {error && <Alert severity="error" sx={{ mt: 2 }}>{error}</Alert>}
        </DialogContent>
        <DialogActions>
          <Button onClick={onClose} disabled={submitting}>Cancel</Button>
          <Button type="submit" variant="contained" color={confirmColor}
                  disabled={submitting || note.trim().length < 3}>
            {submitting ? 'Working…' : confirmLabel}
          </Button>
        </DialogActions>
      </Box>
    </Dialog>
  );
}
