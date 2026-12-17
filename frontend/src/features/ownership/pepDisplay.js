import { tokens } from '../../theme/theme.js';

/**
 * How each PEP check status reads, in one table so the status card and the history agree.
 *
 * <p>An override reads as passed, because that is what the reviewer decided. The amber border is
 * what marks it as a decision taken by hand over a match, the same way an exception is marked on
 * a verification.
 */
export const PEP_DISPLAY = {
  PENDING: {
    label: 'Checking…', text: tokens.blue, wash: tokens.blueWash, border: 'var(--cl-info-border)',
  },
  IN_PROGRESS: {
    label: 'Checking…', text: tokens.blue, wash: tokens.blueWash, border: 'var(--cl-info-border)',
  },
  PASSED: {
    label: 'Passed', text: 'var(--cl-ok-text)', wash: 'var(--cl-ok-wash)', border: 'var(--cl-ok-border)',
  },
  OVERRIDDEN: {
    label: 'Passed (manual override)', text: 'var(--cl-ok-text)', wash: 'var(--cl-ok-wash)',
    border: 'var(--cl-warn-border)',
  },
  FAILED: {
    label: 'Failed', text: 'var(--cl-err-text)', wash: 'var(--cl-err-wash)', border: 'var(--cl-err-border)',
  },
  ERROR: {
    label: 'Internal error', text: 'var(--cl-warn-text)', wash: 'var(--cl-warn-wash)',
    border: 'var(--cl-warn-border)',
  },
};

export function pepDisplay(status) {
  return PEP_DISPLAY[status] ?? PEP_DISPLAY.PENDING;
}

/** OpenSanctions topic tags, in words. Anything not listed shows as sent. */
const TOPIC_LABELS = {
  'role.pep': 'PEP',
  'role.rca': 'Relative / close associate',
  'role.judge': 'Judge',
  'role.civil': 'Civil servant',
  'role.diplo': 'Diplomat',
  'role.oligarch': 'Oligarch',
  'gov.national': 'National government',
  'gov.state': 'State government',
  'gov.muni': 'Local government',
  'gov.soe': 'State-owned enterprise',
  sanction: 'Sanctioned',
  'sanction.linked': 'Sanctions-linked',
  'sanction.counter': 'Counter-sanctioned',
  debarment: 'Debarred',
  'reg.warn': 'Regulatory warning',
  'reg.action': 'Regulatory action',
  'export.control': 'Export controls',
  'corp.disqual': 'Disqualified director',
  crime: 'Crime',
  'crime.fin': 'Financial crime',
  'crime.fraud': 'Fraud',
  'crime.terror': 'Terrorism',
  wanted: 'Wanted',
  poi: 'Person of interest',
};

export function topicLabel(topic) {
  return TOPIC_LABELS[topic] ?? topic;
}

/** Topics that should read as the most serious kind of hit. */
export function isSeriousTopic(topic) {
  return topic === 'sanction' || topic === 'wanted' || topic?.startsWith('crime');
}

export const MISSING_FIELD_LABELS = {
  name: 'name',
  dateOfBirth: 'date of birth',
  countryOfResidence: 'country of residence',
};
