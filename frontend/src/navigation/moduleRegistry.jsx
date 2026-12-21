import AssessmentIcon from '@mui/icons-material/Assessment';
import PolicyIcon from '@mui/icons-material/Policy';
import SummarizeIcon from '@mui/icons-material/Summarize';
import BusinessCenterIcon from '@mui/icons-material/BusinessCenter';
import AccountTreeIcon from '@mui/icons-material/AccountTree';
import ReportProblemIcon from '@mui/icons-material/ReportProblem';
import RuleIcon from '@mui/icons-material/Rule';
import FactCheckIcon from '@mui/icons-material/FactCheck';
import GavelIcon from '@mui/icons-material/Gavel';
import SchoolIcon from '@mui/icons-material/School';
import FlagIcon from '@mui/icons-material/Flag';
import InsightsIcon from '@mui/icons-material/Insights';
import PeopleIcon from '@mui/icons-material/People';
import BusinessIcon from '@mui/icons-material/Business';
import CurrencyExchangeIcon from '@mui/icons-material/CurrencyExchange';
import PublicIcon from '@mui/icons-material/Public';
import FolderRoundedIcon from '@mui/icons-material/FolderRounded';
import VerifiedUserRoundedIcon from '@mui/icons-material/VerifiedUserRounded';
import WorkspacePremiumRoundedIcon from '@mui/icons-material/WorkspacePremiumRounded';
import LeaderboardRoundedIcon from '@mui/icons-material/LeaderboardRounded';
import SettingsRoundedIcon from '@mui/icons-material/SettingsRounded';
import HistoryIcon from '@mui/icons-material/History';
import NotificationsActiveRoundedIcon from '@mui/icons-material/NotificationsActiveRounded';
import QuestionAnswerRoundedIcon from '@mui/icons-material/QuestionAnswerRounded';
import ForumRoundedIcon from '@mui/icons-material/ForumRounded';
import {
  canAccessAllModules, FINANCE_MODULE_IDS, SALES_MANAGER_MODULE_IDS, AUDIT_LOG_ROLES, NOTIFICATION_ADMIN_ROLES, ASSURANCE_ROLES,
  ENTITY_ADMIN_ROLES, REPORTING_ENTITY_ROLES, QUERY_ADMIN_ROLES,
} from '../auth/roles.js';

// ── Compliance module registry ──────────────────────────────────────────────
// Single source of truth for the workspace surface: the sidebar, the dashboard
// card hub, the placeholder routes, and the page titles all read from here so
// they can never drift.
//
// Each GROUP has a clickable landing route (`to`) that shows a section view; the
// CDD group's landing (CDD_REGISTER_PATH) redirects to the deal list.
// Each ITEM is a module — all placeholders we fill in later.

export const DASHBOARD_PATH = '/dashboard';
export const CDD_REGISTER_PATH = '/cdd';
export const DEALS_PATH = '/cdd/deals';
export const BENEFICIAL_OWNERS_PATH = '/cdd/beneficial-owners';
export const OVERSEAS_RESIDENTS_PATH = '/cdd/overseas-residents';
export const CDD_EXCEPTIONS_PATH = '/cdd/cdd-exceptions';
export const PEPS_PATH = '/cdd/peps';
export const CDD_ASSURANCE_PATH = '/cdd/assurance';
export const WORKSPACE_PATH = '/workspace';
export const QUERIES_PATH = '/workspace/queries';
export const MANAGEMENT_REPORTS_PATH = '/reporting/reports';
export const INTL_FUND_TRANSACTIONS_PATH = '/reporting/international-fund-transaction-register';
export const SUSPICIOUS_ACTIVITIES_PATH = '/reporting/suspicious-activities';
export const STAFF_TRAINING_PATH = '/aml-training/staff-training';
// The personal training view for branch staff. Not a module — it sits beside Dashboard in the
// sidebar rather than inside the AML Training section, which stays privileged.
export const MY_TRAINING_PATH = '/my-training';
export const AUDIT_LOG_PATH = '/settings/audit-log';

export const MODULE_GROUPS = [
  {
    group: 'Governance', slug: 'documents', to: '/documents', title: 'Governance',
    icon: <FolderRoundedIcon />,
    items: [
      { id: 'risk-assessment',      label: 'Risk Assessment',      to: '/documents/risk-assessment',      icon: <AssessmentIcon />,
        blurb: 'Upload risk assessment revisions and keep every past version on record.' },
      { id: 'compliance-programme', label: 'Compliance Programme', to: '/documents/compliance-programme', icon: <PolicyIcon />,
        blurb: 'Keep your AML compliance programme current with a full version history.' },
    ],
  },
  {
    // The CDD header opens /cdd, which redirects to the deal list (the stats that used to live
    // there are in Management Reports). `to` stays /cdd rather than the deal list itself, so the
    // deal list keeps its own title and no section landing is registered over it. `title` is the
    // heading the dashboard rail and the app bar both show; `group` stays the short sidebar label.
    group: 'CDD', slug: 'cdd', to: CDD_REGISTER_PATH, title: 'Client due diligence',
    icon: <VerifiedUserRoundedIcon />,
    items: [
      { id: 'deals',             label: 'Listing Register',  to: DEALS_PATH,               icon: <BusinessCenterIcon />,
        blurb: 'Every listing and its customer due diligence, from capture through approval.' },
      { id: 'beneficial-owners', label: 'Beneficial Owners', to: BENEFICIAL_OWNERS_PATH, icon: <AccountTreeIcon />,
        blurb: 'Map ownership structures and identify who ultimately controls each customer.' },
      { id: 'cdd-exceptions',    label: 'CDD Exceptions',    to: CDD_EXCEPTIONS_PATH,      icon: <RuleIcon />,
        blurb: 'Every owner cleared despite a gap in the evidence, and the file it was on.' },
      { id: 'assurance',         label: 'Assurance',         to: CDD_ASSURANCE_PATH,       icon: <FactCheckIcon />,
        roles: ASSURANCE_ROLES,
        blurb: 'A second look at every signed-off deal, version by version.' },
      { id: 'peps',              label: 'PEPs',              to: PEPS_PATH,                icon: <GavelIcon />,
        blurb: 'Every person whose PEP check failed, including those cleared by override.' },
      { id: 'overseas-residents', label: 'Overseas Residents Register', to: OVERSEAS_RESIDENTS_PATH, icon: <PublicIcon />,
        blurb: 'Enhanced due diligence for customers residing outside New Zealand.' },
    ],
  },
  {
    group: 'AML Training', slug: 'aml-training', to: '/aml-training', title: 'AML Training',
    icon: <WorkspacePremiumRoundedIcon />,
    items: [
      { id: 'staff-training', label: 'Staff Training', to: STAFF_TRAINING_PATH, icon: <SchoolIcon />,
        blurb: 'AML training records for every staff member, with completion dates.' },
    ],
  },
  {
    group: 'Reporting', slug: 'reporting', to: '/reporting', title: 'Reporting',
    icon: <LeaderboardRoundedIcon />,
    items: [
      { id: 'management-reports',    label: 'Management Reports',                    to: MANAGEMENT_REPORTS_PATH,                          icon: <InsightsIcon />,
        blurb: 'Deals, owners and staff training for any period, firm-wide or by branch, as a PDF.' },
      // The annual report is a periodic filing rather than a living policy document, so it sits
      // here with the other things you file — not beside the risk assessment and the compliance
      // programme, which are documents you keep current.
      { id: 'annual-report',         label: 'Regulatory - Annual Report',            to: '/reporting/annual-report',                       icon: <SummarizeIcon />,
        blurb: 'File each year’s annual report and track prior submissions.' },
      { id: 'suspicious-activities', label: 'Suspicious Activities',                to: SUSPICIOUS_ACTIVITIES_PATH,                       icon: <FlagIcon />,
        blurb: 'Record suspicious activity reports and their submission to the FIU.' },
      { id: 'intl-fund-transfers',   label: 'International Fund Transaction Register', to: INTL_FUND_TRANSACTIONS_PATH,                      icon: <CurrencyExchangeIcon />,
        blurb: 'Log international fund transfers tied to a listing, with supporting evidence.' },
    ],
  },
  {
    // Admin configuration, not reviewable compliance artefacts — hence `reviewable: false`.
    group: 'Settings', slug: 'settings', to: '/settings', title: 'Settings',
    icon: <SettingsRoundedIcon />, reviewable: false,
    items: [
      { id: 'users',              label: 'Users',              to: '/settings/users',              icon: <PeopleIcon />,
        blurb: 'Invite staff, set roles and manage access to the workspace.' },
      { id: 'reporting-entities', label: 'Reporting Entities', to: '/settings/reporting-entities', icon: <BusinessIcon />,
        roles: ENTITY_ADMIN_ROLES,
        blurb: 'Manage reporting entities, their branches and reporting entity details.' },
      { id: 'reporting-entity', label: 'Reporting Entity', to: '/reporting-entity', icon: <BusinessIcon />,
        roles: REPORTING_ENTITY_ROLES,
        blurb: "Your reporting entity's details and branches." },
      // `roles` narrows an item within an otherwise-visible section. The trail is the record of
      // who changed what, so it stays with the people accountable for it — not the auditor,
      // whose own reads would otherwise be the thing being audited.
      { id: 'notifications', label: 'Notifications', to: '/settings/notifications',
        icon: <NotificationsActiveRoundedIcon />, roles: NOTIFICATION_ADMIN_ROLES,
        blurb: 'Choose who is emailed about deal activity, branch by branch.' },
      { id: 'audit-log', label: 'Audit Log', to: AUDIT_LOG_PATH, icon: <HistoryIcon />,
        roles: AUDIT_LOG_ROLES,
        blurb: 'Every recorded action across the workspace, with who did it and when.' },
    ],
  },
  {
    // The AMLDOCK admin team's own work, not a compliance artefact. ROOT only: every item is
    // role-narrowed, and visibleGroupsFor drops a section left with nothing in it.
    group: 'Workspace', slug: 'workspace', to: WORKSPACE_PATH, title: 'Workspace',
    icon: <ForumRoundedIcon />, reviewable: false,
    items: [
      { id: 'queries', label: 'Queries', to: QUERIES_PATH, icon: <QuestionAnswerRoundedIcon />,
        roles: QUERY_ADMIN_ROLES,
        blurb: "Change requests from reporting entities for details only you can edit." },
    ],
  },
];

/** Flattened list of every module item, in group order. */
export const MODULES = MODULE_GROUPS.flatMap((g) => g.items);

/**
 * Modules that carry a review schedule — every compliance module, i.e. everything outside
 * the Settings section (`reviewable: false`). The module `id` is the review key persisted
 * as document_review.module_key.
 *
 * Keep in sync with ReviewableModules.KEYS in the backend
 * (backend/src/main/java/nz/amldock/compliancedoc/ReviewableModules.java).
 */
export const REVIEWABLE_MODULE_KEYS = new Set(
  MODULE_GROUPS.filter((g) => g.reviewable !== false).flatMap((g) => g.items.map((i) => i.id)),
);

export const isReviewableModule = (id) => REVIEWABLE_MODULE_KEYS.has(id);

/** The CDD section — the only group visible to non-privileged roles. */
export const CDD_GROUP = MODULE_GROUPS.find((g) => g.slug === 'cdd');

/**
 * Groups a role may see in the sidebar / dashboard hub.
 *
 *   ROOT / AML CO / AML SO / Senior Manager → the whole workspace
 *   AUDIT                                   → the whole workspace but Settings, read-only — its
 *                                             own settings are on the Profile page
 *   FINANCE                                 → Reporting, narrowed to its modules
 *   SALES_MANAGER                           → CDD, plus Reporting narrowed to Management Reports
 *   everyone else                           → the CDD section
 */
export function visibleGroupsFor(role) {
  // Item-level `roles` narrows within a visible section; applied to every branch below.
  const allowed = (g) => ({ ...g, items: g.items.filter((i) => !i.roles || i.roles.includes(role)) });

  // A section whose items are all role-narrowed away is not shown as an empty heading.
  if (canAccessAllModules(role)) {
    return MODULE_GROUPS
      .filter((g) => !(role === 'AUDIT' && g.slug === 'settings'))
      .map(allowed)
      .filter((g) => g.items.length > 0);
  }
  if (role === 'FINANCE') {
    return MODULE_GROUPS
      .filter((g) => g.slug === 'reporting')
      .map((g) => ({ ...g, items: g.items.filter((i) => FINANCE_MODULE_IDS.includes(i.id)) }));
  }
  if (role === 'SALES_MANAGER') {
    return MODULE_GROUPS
      .filter((g) => g.slug === 'cdd' || g.slug === 'reporting')
      .map((g) => (g.slug === 'reporting'
        ? { ...g, items: g.items.filter((i) => SALES_MANAGER_MODULE_IDS.includes(i.id)) }
        : allowed(g)));
  }
  return MODULE_GROUPS.filter((g) => g.slug === 'cdd').map(allowed);
}

/** The routes FINANCE may open: the Reporting landing plus its modules. */
export const FINANCE_PATHS = [
  MODULE_GROUPS.find((g) => g.slug === 'reporting').to,
  ...MODULE_GROUPS.find((g) => g.slug === 'reporting').items
    .filter((i) => FINANCE_MODULE_IDS.includes(i.id))
    .map((i) => i.to),
];

/** The routes a Sales Manager may open outside CDD: the Reporting landing plus Management Reports. */
export const SALES_MANAGER_PATHS = [
  MODULE_GROUPS.find((g) => g.slug === 'reporting').to,
  ...MODULE_GROUPS.find((g) => g.slug === 'reporting').items
    .filter((i) => SALES_MANAGER_MODULE_IDS.includes(i.id))
    .map((i) => i.to),
];

/**
 * Paths inside the CDD section (its landing + items). Used to keep those routes open to
 * everyone while non-CDD module routes are gated to the full-workspace roles.
 */
export const CDD_SECTION_PATHS = new Set([CDD_GROUP.to, ...CDD_GROUP.items.map((i) => i.to)]);

/**
 * Groups whose landing route renders the generic section page (a card per module). Every
 * group except CDD, whose landing (CDD_REGISTER_PATH) redirects to the deal list. Keep the
 * exclusion: without it a section page would be registered at /cdd too.
 */
export const SECTION_LANDING_GROUPS = MODULE_GROUPS.filter((g) => g.to !== CDD_REGISTER_PATH);

/** Module paths that render real pages — everything else gets a placeholder. */
export const IMPLEMENTED_PATHS = [
  // A redirect, not a page, but listed so no placeholder is registered at the same address.
  CDD_REGISTER_PATH,
  DEALS_PATH,
  BENEFICIAL_OWNERS_PATH,
  OVERSEAS_RESIDENTS_PATH,
  CDD_EXCEPTIONS_PATH,
  PEPS_PATH,
  CDD_ASSURANCE_PATH,
  '/documents/risk-assessment',
  '/documents/compliance-programme',
  '/reporting/annual-report',
  '/settings/users',
  '/settings/reporting-entities',
  '/reporting-entity',
  QUERIES_PATH,
  AUDIT_LOG_PATH,
  MANAGEMENT_REPORTS_PATH,
  INTL_FUND_TRANSACTIONS_PATH,
  SUSPICIOUS_ACTIVITIES_PATH,
  STAFF_TRAINING_PATH,
  // Group landings — all handled by SectionLandingPage.
  ...SECTION_LANDING_GROUPS.map((g) => g.to),
];

/**
 * Every placeholder route to register: group landings + module items, deduped by
 * path, excluding routes that render real pages. Titles come from the group/item label.
 */
export function placeholderRoutes() {
  const seen = new Set(IMPLEMENTED_PATHS);
  const out = [];
  const add = (to, title) => { if (!seen.has(to)) { seen.add(to); out.push({ to, title }); } };
  MODULE_GROUPS.forEach((g) => add(g.to, g.title));
  MODULES.forEach((m) => add(m.to, m.label));
  return out;
}

/** Longest-prefix page-title lookup for the app bar (group landings + items). */
export function moduleTitleFor(pathname) {
  const titled = [
    ...MODULE_GROUPS.map((g) => ({ to: g.to, title: g.title })),
    ...MODULES.map((m) => ({ to: m.to, title: m.label })),
  ];
  const match = titled
    .filter((t) => pathname === t.to || pathname.startsWith(t.to + '/'))
    .sort((a, b) => b.to.length - a.to.length)[0];
  return match?.title ?? null;
}
