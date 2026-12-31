/** The checklist, in the order it is shown. "Others" is separate: it needs saying what it was. */
export const VETTING_CHECKS = [
  { key: 'criminalHistoryChecked', label: 'Checked Criminal History' },
  { key: 'qualificationVerified', label: 'Verified Qualification/Licence' },
  { key: 'conflictOfInterest', label: 'Any Conflict of Interest' },
  { key: 'metInPerson', label: 'Met In Person' },
  { key: 'referencesVerified', label: 'Obtained and Verified References' },
  { key: 'applicationReviewed', label: 'Reviewed Application' },
];

/**
 * The editable part of a vetting record, with the version it was read at. The version stays with
 * the draft, not with the latest fetch: that is how the server can tell a save was based on
 * something older than what is there now.
 */
export const toDraft = (v) => ({
  ...Object.fromEntries(VETTING_CHECKS.map(({ key }) => [key, Boolean(v[key])])),
  otherChecked: Boolean(v.otherChecked),
  otherDetails: v.otherDetails ?? '',
  notes: v.notes ?? '',
  version: v.version,
});

/** Whether saving `draft` would change anything about `saved`. */
export function draftChanged(draft, saved) {
  if (!draft || !saved) return false;
  const was = toDraft(saved);
  return VETTING_CHECKS.some(({ key }) => draft[key] !== was[key])
    || draft.otherChecked !== was.otherChecked
    || (draft.otherChecked && draft.otherDetails.trim() !== was.otherDetails)
    || draft.notes.trim() !== was.notes;
}

/** "Others" ticked without saying what it was, which the server refuses. */
export const otherUnspecified = (draft) => Boolean(draft?.otherChecked) && !draft.otherDetails.trim();
