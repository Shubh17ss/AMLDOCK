import { Checkbox, FormControlLabel, Stack, TextField } from '@mui/material';
import { VETTING_CHECKS, otherUnspecified } from './vettingDraft.js';

/** The vetting checklist. `showErrors` turns on once a save was tried with "Others" left blank. */
export function VettingChecklist({ draft, onChange, showErrors = false, disabled = false }) {
  const unspecified = showErrors && otherUnspecified(draft);

  return (
    <Stack>
      {VETTING_CHECKS.map(({ key, label }) => (
        <FormControlLabel
          key={key}
          label={label}
          control={(
            <Checkbox size="small" checked={draft[key]} disabled={disabled}
                      onChange={(e) => onChange({ [key]: e.target.checked })} />
          )}
        />
      ))}
      <FormControlLabel
        label="Others"
        control={(
          <Checkbox size="small" checked={draft.otherChecked} disabled={disabled}
                    onChange={(e) => onChange({
                      otherChecked: e.target.checked,
                      ...(e.target.checked ? {} : { otherDetails: '' }),
                    })} />
        )}
      />
      {draft.otherChecked && (
        <TextField
          label="Please specify"
          size="small"
          value={draft.otherDetails}
          onChange={(e) => onChange({ otherDetails: e.target.value })}
          disabled={disabled}
          error={unspecified}
          helperText={unspecified ? 'Say what the other check was, or untick Others.' : undefined}
          inputProps={{ maxLength: 500 }}
          fullWidth
          sx={{ mt: 1 }}
        />
      )}
    </Stack>
  );
}
