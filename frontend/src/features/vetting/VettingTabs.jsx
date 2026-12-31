import { Alert, Box, CircularProgress, Tab, Tabs } from '@mui/material';
import { VettingChecklist } from './VettingChecklist.jsx';
import { VettingDocuments } from './VettingDocuments.jsx';
import { VettingNotes } from './VettingNotes.jsx';

const TABS = [
  { value: 'details', label: 'Vetting Details' },
  { value: 'documents', label: 'Vetting Documents' },
  { value: 'notes', label: 'Vetting Notes' },
];

/**
 * How someone was vetted, inside the Edit user dialog. The dialog owns the checklist and note
 * (`draft`) because its Save button saves them; documents look after themselves.
 *
 * `query` is the record's useQuery result. Panels stay mounted with the inactive ones hidden, so
 * an upload in progress still shows when its tab is come back to.
 */
export function VettingTabs({
  tab, onTabChange, query, queryKey, subject, draft, onDraftChange, showErrors, disabled,
}) {
  if (query.isError) {
    return (
      <Alert severity="error">
        {query.error?.response?.data?.message || 'Couldn’t load this person’s vetting details.'}
      </Alert>
    );
  }

  const panel = (value, children) => (
    <Box role="tabpanel" id={`vetting-panel-${value}`} aria-labelledby={`vetting-tab-${value}`}
         hidden={tab !== value} sx={{ pt: 2 }}>
      {children}
    </Box>
  );

  return (
    <Box>
      <Tabs value={tab} onChange={(_, v) => onTabChange(v)} variant="scrollable" aria-label="Vetting">
        {TABS.map((t) => (
          <Tab key={t.value} value={t.value} label={t.label}
               id={`vetting-tab-${t.value}`} aria-controls={`vetting-panel-${t.value}`} />
        ))}
      </Tabs>
      {!draft ? (
        <Box sx={{ display: 'flex', justifyContent: 'center', py: 4 }}><CircularProgress size={22} /></Box>
      ) : (
        // Tall enough for the checklist, so the dialog doesn't jump between tabs.
        <Box sx={{ minHeight: 300 }}>
          {panel('details', (
            <VettingChecklist draft={draft} onChange={onDraftChange} showErrors={showErrors} disabled={disabled} />
          ))}
          {panel('documents', (
            <VettingDocuments subject={subject} queryKey={queryKey} documents={query.data?.documents ?? []} />
          ))}
          {panel('notes', (
            <VettingNotes draft={draft} saved={query.data} onChange={onDraftChange} disabled={disabled} />
          ))}
        </Box>
      )}
    </Box>
  );
}
