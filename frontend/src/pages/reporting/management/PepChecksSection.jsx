import { Typography } from '@mui/material';
import { tokens } from '../../../theme/theme.js';
import { FigureRow, Footnote } from './ReportSection.jsx';
import { individualOwners, pepErrorNote } from './reportPalette.js';

/**
 * PEP screening on the window's deals: the people who could be screened, then the checks run on
 * them and how they came out. Reads the owners answer, so both are counted over the same deals.
 */
export function PepChecksSection({ data }) {
  const individuals = individualOwners(data);
  const { total, passed, failed, errors } = data.pepChecks;
  if (individuals === 0 && total === 0 && errors === 0) {
    return (
      <Typography variant="body2" sx={{ color: tokens.muted, py: 3 }}>
        No individual owners have been recorded on deals created in this window yet.
      </Typography>
    );
  }
  const n = (v) => v.toLocaleString('en-NZ');

  return (
    <>
      <FigureRow figures={[
        { label: 'Individual owners', value: n(individuals) },
        { label: 'PEP checks run', value: n(total) },
        { label: 'Passed', value: n(passed) },
        { label: 'Failed', value: n(failed), alert: failed > 0 },
      ]} />
      <Footnote>
        Each person is counted once, but every check run on them counts, so checks can outnumber
        people. A failed check that a reviewer has overridden counts as passed. People missing a
        name, date of birth or country of residence are not checked until it is added.
        {errors > 0 && ` ${pepErrorNote(errors)}`}
      </Footnote>
    </>
  );
}
