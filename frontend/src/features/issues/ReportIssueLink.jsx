import { useState } from 'react';
import { Link } from '@mui/material';
import { ReportIssueDialog } from './ReportIssueDialog.jsx';

/**
 * "Report issue" — small, light red, pinned to the bottom-right corner of every app page and
 * underlined only on hover. On a phone it sits just above the bottom nav (`bottomOffset`).
 */
export function ReportIssueLink({ bottomOffset }) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <Link
        component="button"
        type="button"
        onClick={() => setOpen(true)}
        underline="hover"
        sx={{
          position: 'fixed',
          right: { xs: 12, md: 20 },
          bottom: { xs: `calc(${bottomOffset} - 12px)`, md: 14 },
          zIndex: (t) => t.zIndex.appBar - 1,
          color: 'error.light',
          fontSize: '0.75rem',
          fontWeight: 500,
          whiteSpace: 'nowrap',
          px: 0.75,
          py: 0.25,
          borderRadius: 1,
          textUnderlineOffset: '2px',
          '&:hover': { color: 'error.main' },
          '&:focus-visible': { outline: '2px solid', outlineColor: 'error.light', outlineOffset: 2 },
        }}
      >
        Report issue
      </Link>
      <ReportIssueDialog open={open} onClose={() => setOpen(false)} />
    </>
  );
}
