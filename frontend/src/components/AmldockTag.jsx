import { Chip, Tooltip } from '@mui/material';
import { tokens, fonts } from '../theme/theme.js';

/**
 * Marks AMLDOCK training — a course or session set by the platform for every reporting entity —
 * wherever it sits beside an entity's own. A short mono label in the brand blue, quiet enough to
 * sit inside a table cell next to the name.
 */
export function AmldockTag({ sx }) {
  return (
    <Tooltip title="Set by AMLDOCK for every reporting entity — it can't be edited here">
      <Chip
        size="small"
        label="AMLDOCK"
        sx={{
          height: 20,
          fontFamily: fonts.mono,
          fontSize: '0.62rem',
          fontWeight: 700,
          letterSpacing: '0.08em',
          color: tokens.blue,
          backgroundColor: tokens.blueWash,
          border: `1px solid color-mix(in srgb, ${tokens.blue} 30%, transparent)`,
          ...sx,
        }}
      />
    </Tooltip>
  );
}
