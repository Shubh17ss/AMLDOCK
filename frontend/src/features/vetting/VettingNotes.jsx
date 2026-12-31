import { TextField } from '@mui/material';
import { formatDateTime } from '../../utils/formatters.js';

/** The one vetting note: added to or rewritten in place, and saved with the dialog. */
export function VettingNotes({ draft, saved, onChange, disabled = false }) {
  const editedAt = formatDateTime(saved?.notesUpdatedAt);
  return (
    <TextField
      label="Vetting notes"
      value={draft.notes}
      onChange={(e) => onChange({ notes: e.target.value })}
      disabled={disabled}
      multiline
      minRows={6}
      maxRows={16}
      fullWidth
      inputProps={{ maxLength: 10000 }}
      helperText={editedAt
        ? `Last edited by ${saved.notesUpdatedByName ?? 'a deleted user'} on ${editedAt}`
        : 'No notes yet.'}
    />
  );
}
