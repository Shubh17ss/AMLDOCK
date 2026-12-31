import { tokens } from '../../theme/theme.js';

const INFO = { text: tokens.blue, wash: tokens.blueWash, border: 'var(--cl-info-border)' };
const OK = { text: 'var(--cl-ok-text)', wash: 'var(--cl-ok-wash)', border: 'var(--cl-ok-border)' };
const WARN = { text: 'var(--cl-warn-text)', wash: 'var(--cl-warn-wash)', border: 'var(--cl-warn-border)' };
const BAD = { text: 'var(--cl-err-text)', wash: 'var(--cl-err-wash)', border: 'var(--cl-err-border)' };
const QUIET = { text: tokens.muted, wash: 'transparent', border: tokens.hairline };

/**
 * How a check reads. Nothing here says "verified": the ID itself has not been checked with
 * whoever issued it, and the best a check can report is that the face matched.
 */
export function eivDisplay(check, now = Date.now()) {
  switch (check.status) {
    case 'PENDING':
      return new Date(check.linkExpiresAt).getTime() > now
        ? { ...INFO, label: 'Waiting for them to finish', detail: 'The result appears here on its own.' }
        : { ...INFO, label: 'Link expired', detail: 'Checking whether they finished in time.' };
    case 'EXPIRED':
      return { ...QUIET, label: 'Link expired', detail: 'They didn’t finish within the hour. Create a new link to try again.' };
    case 'CANCELLED':
      return { ...QUIET, label: 'Link cancelled', detail: 'It was replaced, or the deal was no longer open.' };
    default:
  }
  switch (check.outcome) {
    case 'MATCH':
      return { ...OK, label: 'Face check passed', detail: 'ID verification is still pending. Compare the name on the ID with this owner.' };
    case 'NO_MATCH':
      return { ...BAD, label: 'Face doesn’t match the ID', detail: 'Look at both photos in the report before deciding.' };
    case 'ALTERNATIVE_REQUESTED':
      return { ...WARN, label: 'Asked for another way', detail: 'They chose not to use the link. Identify them in person instead.' };
    default:
      return { ...WARN, label: 'Needs review', detail: (check.reasons ?? []).map(reason).join(' ') };
  }
}

const REASONS = {
  OVERSEAS_ID: 'They used an overseas passport.',
  FACE_MATCH_BORDERLINE: 'The face match was too close to call.',
  FACE_NOT_COMPARABLE: 'No face could be compared.',
  LIVENESS_LOW: 'The video didn’t clearly show a real person.',
  LIVENESS_NOT_COMPLETED: 'The face video wasn’t completed.',
  DOCUMENT_ATTEMPTS_EXCEEDED: 'Too many ID photos were refused.',
};

function reason(code) {
  return REASONS[code] ?? '';
}

const ID_TYPES = {
  NZ_PASSPORT: 'New Zealand passport',
  NZ_DRIVER_LICENCE: 'New Zealand driver licence',
  AU_PASSPORT: 'Australian passport',
  AU_DRIVER_LICENCE: 'Australian driver licence',
  OVERSEAS_PASSPORT: 'Overseas passport',
};

/** The lines under a completed check: [label, value, colour]. */
export function eivLines(check) {
  const score = (n) => ` (${Number(n).toFixed(1)} of 100)`;
  const compared = check.faceMatchBand != null;
  // A face is only ever compared once the video has shown a real person.
  const live = compared || (check.reasons ?? []).includes('FACE_NOT_COMPARABLE');
  const idRead = check.detectedIdType && !(check.reasons ?? []).includes('DOCUMENT_ATTEMPTS_EXCEEDED');
  const face = { STRONG: ['Match', OK.text], BORDERLINE: ['Needs review', WARN.text], WEAK: ['No match', BAD.text] };
  return [
    ['Live person', (live ? 'Passed' : 'Not passed') + (check.livenessScore != null ? score(check.livenessScore) : ''),
      live ? OK.text : WARN.text],
    ['Face matches ID', compared ? face[check.faceMatchBand][0] + score(check.faceMatchScore) : 'Not compared',
      compared ? face[check.faceMatchBand][1] : WARN.text],
    ['ID used', idRead ? `${ID_TYPES[check.detectedIdType] ?? check.detectedIdType}, in date` : 'Not read', tokens.ink],
    ['ID verification', 'Pending', WARN.text],
  ];
}
