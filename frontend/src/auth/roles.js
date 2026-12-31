// Central role model — mirrors backend nz.amldock.user.Role.
// Keep this in sync with Role.java / RoleRules.
// The User Guide (features/guide/roleGuide.js) describes these rules in plain words, one tab per role — update it too.
//
// Four levels of access inside a reporting entity, below the platform administrator (ROOT):
//   1  AML_COMPLIANCE_OFFICER, AML_SUPPORT_OFFICER, SENIOR_MANAGER — identical; everything in the
//      firm, including managing users (adding, removing, suspending, changing role or branch).
//   2  ADMIN (Branch Admin), SALES_MANAGER — identical; everything in the CDD section compliance
//      does, for their own branch, plus their own training. No user management.
//   3  AGENT, AGENT_PA — create deals and work their own until verified.
//   4  AUDIT (reads everything, writes nothing), FINANCE (fund register + management report).
//   SALES_MANAGER (level 2) also reads the management report for its own branch.

export const ROLES = [
  'ROOT',
  'AML_COMPLIANCE_OFFICER',
  'AML_SUPPORT_OFFICER',
  'SENIOR_MANAGER',
  'SALES_MANAGER',
  'AGENT',
  'AGENT_PA',
  'ADMIN',
  'AUDIT',
  'FINANCE',
];

export const ROLE_LABELS = {
  ROOT: 'Platform Administrator',
  AML_COMPLIANCE_OFFICER: 'AML Compliance Officer',
  AML_SUPPORT_OFFICER: 'AML Support Officer',
  SENIOR_MANAGER: 'Senior Manager',
  SALES_MANAGER: 'Sales Manager',
  AGENT: 'Agent',
  AGENT_PA: 'Agent PA',
  ADMIN: 'Branch Admin',
  AUDIT: 'Auditor',
  FINANCE: 'Finance',
};

export function roleLabel(role) {
  return ROLE_LABELS[role] || role || '';
}

// The access level each role sits at (above). Mirrors Role.level(). A description, not a rank to
// compare: who may create or manage whom is canCreateRole / canManageMember.
export const ROLE_LEVEL = {
  ROOT: 0,
  AML_COMPLIANCE_OFFICER: 1,
  AML_SUPPORT_OFFICER: 1,
  SENIOR_MANAGER: 1,
  ADMIN: 2,
  SALES_MANAGER: 2,
  AGENT: 3,
  AGENT_PA: 3,
  AUDIT: 4,
  FINANCE: 4,
};
export const roleLevel = (role) => ROLE_LEVEL[role] ?? null;

// Tier helpers (match the backend firm/branch linkage rules).
// AML_SUPPORT_OFFICER is the compliance officer under another name: every rule naming one names both.
const FIRM_LEVEL = new Set(['AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER', 'SENIOR_MANAGER']);
const BRANCH_LEVEL = new Set(['SALES_MANAGER', 'AGENT', 'AGENT_PA', 'ADMIN']);

export const isFirmLevel = (role) => FIRM_LEVEL.has(role);
export const isBranchLevel = (role) => BRANCH_LEVEL.has(role);
export const isComplianceOfficer = (role) =>
  role === 'AML_COMPLIANCE_OFFICER' || role === 'AML_SUPPORT_OFFICER';
/** Level 2: the branch's own decision-makers. Mirrors Role.isBranchManager. */
export const BRANCH_MANAGER_ROLES = ['ADMIN', 'SALES_MANAGER'];
export const isBranchManager = (role) => BRANCH_MANAGER_ROLES.includes(role);
/** ROOT and level 1 manage users; nobody else does. Mirrors Role.managesUsers. */
export const managesUsers = (role) => role === 'ROOT' || isFirmLevel(role);
/** AUDIT and FINANCE: held per branch, working one branch (the session's) at a time. */
export const isBranchSpecialist = (role) => role === 'AUDIT' || role === 'FINANCE';

// Mirrors Role.canCreate: ROOT and level 1 create every role but ROOT, level 1 its own peers
// included; nobody else creates anyone.
export function canCreateRole(role, target) {
  return managesUsers(role) && target !== 'ROOT';
}

export function creatableRoles(role) {
  return ROLES.filter((target) => canCreateRole(role, target));
}
export const requiresFirm = (role) => Boolean(role) && role !== 'ROOT';
export const requiresBranch = (role) => BRANCH_LEVEL.has(role) || isBranchSpecialist(role);

/**
 * Whether `actor` may edit, suspend or remove `target` (a user row: { userId, role }). Mirrors
 * UserService.assertCanManage, within what the server already scoped the list to:
 *   ROOT     → anyone but another ROOT
 *   level 1  → every member of their firm, compliance officers, support officers and senior
 *              managers included — the three are equals
 *   everyone else → no one
 * Nobody may remove, suspend or re-role themselves; that is checked where those actions are offered.
 */
export function canManageMember(actor, target) {
  if (!actor || !target) return false;
  if (!managesUsers(actor.role)) return false;
  return target.role !== 'ROOT';
}

/**
 * Whether `actor` may mark `target` active or inactive: the same people as canManageMember. Kept as
 * its own name because the switch is offered separately from the edit and delete controls.
 */
export function canChangeMemberStatus(actor, target) {
  return canManageMember(actor, target);
}

/**
 * Whether `actor` may move `target` to another role or branch: whoever manages them, but never on
 * their own row — a compliance officer who demoted themselves would leave the firm with nobody to
 * undo it. Mirrors UserService.changeSeat.
 */
export function canChangeMemberRole(actor, target) {
  if (!canManageMember(actor, target)) return false;
  return target.id !== actor.userId;
}

/** The roles `actor` may move someone into: every role they could create. */
export const assignableRoles = (role) => creatableRoles(role);

// ── The two specialist roles ────────────────────────────────────────────────
// Mirrors nz.amldock.user.Role. Both are held per branch — one account may hold them in several
// branches (and an auditor in several entities) — but neither is line staff: isBranchLevel carries
// meaning beyond linkage (training assignability, deal work) these roles have no part in.

/**
 * Reads every section of its branch, writes nothing but its own settings. The server enforces
 * this in AuditReadOnlyFilter.
 */
export const READ_ONLY_ROLES = ['AUDIT'];
export const isReadOnly = (role) => READ_ONLY_ROLES.includes(role);
/** Gate for action controls the allow-list helpers below don't already cover. */
export const canWrite = (role) => Boolean(role) && !isReadOnly(role);

/** Sees every reporting entity rather than one — a visibility question, not a write grant. */
export const seesAllFirms = (role) => role === 'ROOT';

/**
 * FINANCE sees these Reporting modules and nothing else in the workspace: the fund register for
 * its branch, and the management report over the branches it holds FINANCE in.
 */
export const FINANCE_MODULE_IDS = ['management-reports', 'intl-fund-transfers'];

/**
 * The one Reporting module a Sales Manager sees beside its CDD section: the management report for
 * its own branch. Branch Admin, the other level-2 role, does not get it.
 */
export const SALES_MANAGER_MODULE_IDS = ['management-reports'];

// Privilege groups used by route guards / page checks.
// Level 3: the agents. Authorship carries rights over their own deal (and one they were added to)
// that the rest of the branch's deals do not give them. Mirrors DealLifecycleService.isDealAuthor.
export const DEAL_AUTHOR_ROLES = ['AGENT', 'AGENT_PA'];
// The deciders: level 1 across the firm, level 2 within its branch — verify, hold, revert, reopen,
// close, rate the risk, build the ownership structure, mark assurance. The server holds each to
// its scope. Mirrors DealLifecycleService.isDecider.
export const DEAL_REVIEWER_ROLES = [
  'AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER', 'SENIOR_MANAGER', ...BRANCH_MANAGER_ROLES,
];
// Who may *open* a deal: the agents and every decider. Mirrors DealLifecycleService.canCreateDeal.
// ROOT is absent because it belongs to no firm, AUDIT because it writes nothing anywhere, and
// FINANCE because deals are outside its role.
export const DEAL_CREATOR_ROLES = [...DEAL_AUTHOR_ROLES, ...DEAL_REVIEWER_ROLES];
// Who may delete a record from a register — a compliance document version, a register entry, a
// training course, provider or session. The firm's compliance staff plus the platform owner.
//
// Mirrors Role.canDeleteRecords(); the server is the authority and enforces it twice, at the
// controller and again in each service. Deleting a *deal* is a separate rule — its author may
// delete their own — and does not read this: see canDeleteDeal below.
export const DELETE_ROLES = ['ROOT', 'SENIOR_MANAGER', 'AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER'];
// Who may set a document register's review date / mark it complete.
export const REVIEW_MANAGER_ROLES = ['ROOT', 'SENIOR_MANAGER', 'AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER'];
// ROOT and level 1. Mirrors USER_MANAGER_ROLES on UserController.
export const USER_MANAGER_ROLES = ['ROOT', 'AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER', 'SENIOR_MANAGER'];
// Settings › Users and Settings › Reporting Entities. ROOT sees the platform; firm-level staff
// see the same screens scoped by the API to their own reporting entity. AUDIT has no Settings
// section: its own settings (profile, notifications) are on the Profile page.
export const SETTINGS_ROLES = ['ROOT', 'AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER', 'SENIOR_MANAGER'];
// Settings › Reporting Entities — the register of every entity, and each one's full edit. ROOT only.
export const ENTITY_ADMIN_ROLES = ['ROOT'];
// Settings › Reporting Entity — everyone else who could read entity and branch details, on their
// own entity only: identity and branch count read-only, contacts and branches editable. The server
// holds the same lines in FirmService.update and assertVisible.
export const REPORTING_ENTITY_ROLES = SETTINGS_ROLES.filter((r) => r !== 'ROOT');
// Workspace › Queries. Who may ask the AMLDOCK admin team for a change to their entity's locked
// details (AUDIT reads only, so it may not), and who works through what they ask.
export const QUERY_RAISER_ROLES = ['AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER', 'SENIOR_MANAGER'];
export const QUERY_ADMIN_ROLES = ['ROOT'];
// Who can repair a dead-ended dashboard scope themselves, as opposed to merely reading the screen
// where it is repaired. SETTINGS_ROLES opens Settings › Reporting Entities; only these three may
// write there — FirmController gates POST /firms on ROOT and POST /firms/{id}/branches on all
// three, and AuditReadOnlyFilter refuses AUDIT's writes everywhere regardless. Derived rather than
// listed so it cannot drift from SETTINGS_ROLES or from the read-only set.
export const SCOPE_SETUP_ROLES = SETTINGS_ROLES.filter((r) => canWrite(r));
// Settings › Audit Log. ROOT only — the server enforces the same on /api/audit.
export const AUDIT_LOG_ROLES = ['ROOT'];
// CDD › Assurance. The deciders' second look at their own sign-offs, so it is theirs to work —
// level 1 across the firm, level 2 for its branch; ROOT and AUDIT read it, because checking that
// assurance is being done is what they are there for. Who may actually mark a version is narrower
// again — isDealReviewer — and the server holds that line.
export const ASSURANCE_ROLES = [
  'ROOT', 'AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER', 'SENIOR_MANAGER', ...BRANCH_MANAGER_ROLES, 'AUDIT',
];
// Settings › Notifications. Who may open the firm-wide matrix and change someone else's toggles.
// Not AUDIT: an auditor manages only its own, on the Profile page.
export const NOTIFICATION_ADMIN_ROLES = ['ROOT', 'AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER', 'SENIOR_MANAGER'];

// ── Deal email notifications ────────────────────────────────────────────────
// Mirrors nz.amldock.notification.NotificationEligibility — keep the two in step. Everyone else
// manages their own toggles on the Profile page, so this is about who has any to manage.
//
// ROOT is excluded: it belongs to no firm. So is FINANCE: it may not open any deal. AUDIT may opt
// in for its own branches, but starts with everything off (NotificationDefaults).
export const NOTIFIABLE_ROLES = [
  'AGENT', 'AGENT_PA', 'ADMIN', 'SALES_MANAGER', 'AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER',
  'SENIOR_MANAGER', 'AUDIT',
];
export const canReceiveDealNotifications = (role) => NOTIFIABLE_ROLES.includes(role);
/**
 * Firm-level staff have no branch of their own, so they always choose branch by branch. Branch staff
 * do too once they hold a seat in more than one branch, which the role alone cannot say.
 */
export const choosesNotificationsPerBranch = (role) => isFirmLevel(role);

// Labels for nz.amldock.notification.DealNotificationEvent, in the order the columns render.
export const DEAL_NOTIFICATION_EVENTS = [
  { id: 'DEAL_CREATED', label: 'Deal created' },
  { id: 'DEAL_STATUS_CHANGED', label: 'Status changed' },
];

// Roles with the full compliance workspace. Everyone else is confined to the CDD section:
// only CDD modules are visible in the sidebar / dashboard hub and only those routes resolve.
export const FULL_WORKSPACE_ROLES = ['ROOT', 'AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER', 'SENIOR_MANAGER'];

// Who may reach a section at all. AUDIT sees every section but Settings (read-only); FINANCE is
// narrowed to its Reporting modules by visibleGroupsFor, not by this list.
export const SECTION_READ_ROLES = [...FULL_WORKSPACE_ROLES, 'AUDIT'];
export const canAccessAllModules = (role) => SECTION_READ_ROLES.includes(role);
/** Route guard for FINANCE_MODULE_IDS and the Reporting landing they sit under. */
export const FINANCE_SECTION_ROLES = [...SECTION_READ_ROLES, 'FINANCE'];
/** Route guard for Reporting › Management Reports: FINANCE's roles plus the Sales Manager. */
export const MANAGEMENT_REPORT_ROLES = [...FINANCE_SECTION_ROLES, 'SALES_MANAGER'];

// Branch-level staff, as a route-guard list.
export const BRANCH_LEVEL_ROLES = ['SALES_MANAGER', 'AGENT', 'AGENT_PA', 'ADMIN'];

// AML Training › Staff Training: who runs training (creates sessions, manages providers).
export const TRAINING_MANAGER_ROLES = FULL_WORKSPACE_ROLES;
export const canManageTraining = (role) => TRAINING_MANAGER_ROLES.includes(role);
// Who may *see* the whole training register, as opposed to write to it — the managers plus the
// auditor. Mirrors TrainingSessionService.canViewWholeRegister; keep the two questions separate,
// or an auditor gets an empty register.
export const TRAINING_VIEWER_ROLES = [...TRAINING_MANAGER_ROLES, 'AUDIT'];

// Who can be *assigned* training, and so who the personal My Training page is for: a branch's
// own staff, plus the firm's compliance officers and senior managers — they run training and
// still have their own obligations to meet. ROOT is a platform account with no firm and never
// holds an assignment. Mirrored server-side in TrainingScope.assertAssignable.
export const TRAINING_ASSIGNABLE_ROLES = [
  ...BRANCH_LEVEL_ROLES, 'AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER', 'SENIOR_MANAGER',
];
export const canBeAssignedTraining = (role) => TRAINING_ASSIGNABLE_ROLES.includes(role);

export const isDealAuthor = (role) => DEAL_AUTHOR_ROLES.includes(role);
export const canCreateDeal = (role) => DEAL_CREATOR_ROLES.includes(role);
export const isDealReviewer = (role) => DEAL_REVIEWER_ROLES.includes(role);
export const canDelete = (role) => DELETE_ROLES.includes(role);
export const canManageReview = (role) => REVIEW_MANAGER_ROLES.includes(role);
export const canManageUsers = (role) => USER_MANAGER_ROLES.includes(role);

/**
 * Whether this user may delete this deal, as far as the browser can tell.
 *
 * Mirrors `DealService.assertCanDelete`: ROOT deletes anything, level 1 within its own firm and
 * level 2 within its own branch, and the agent who filed it may discard it while it is NEW or in
 * review — not once it is on hold. A deal that has been signed off is ROOT's alone to delete. One
 * reopened since then looks like any other here, so the server's refusal is what stops it.
 *
 * One half of the server's rule cannot be repeated here — a list row carries `firmBranchId`,
 * not the firm behind it, so the client cannot check "same firm". It does not need to: every
 * row in a list the server returned is already inside the caller's scope. This decides what to
 * offer; the server decides what happens, and a disagreement surfaces as the 403 the delete
 * dialog shows.
 */
export const canDeleteDeal = (user, deal) => {
  if (!user || !deal) return false;
  if (user.role === 'ROOT') return true;
  if (deal.status === 'VERIFIED' || deal.status === 'CLOSED') return false;
  if (isDealReviewer(user.role)) return true;
  // An agent discarding their own deal. NEW and REVIEW are the same as far as their rights go; on
  // hold, the deciders have parked it, and it must not disappear from under them.
  return isDealAuthor(user.role)
    && user.userId === deal.createdByUserId
    && (deal.status === 'NEW' || deal.status === 'REVIEW');
};

// The phone-first roles. An agent's whole mobile job is: start a deal, check my deals, do my
// training — so on a phone they get a home screen built around those three and nothing else.
// The same list as DEAL_AUTHOR_ROLES today, but kept separate: this is about the shape of
// someone's day, not about what they may write. Kept apart from navProfileFor for the same reason —
// that function shapes the mobile nav for every role, which this must not disturb.
export const BROKER_ROLES = ['AGENT', 'AGENT_PA'];
export const isBroker = (role) => BROKER_ROLES.includes(role);

/**
 * Coarse navigation/home profile a role maps to:
 *   'agent'         → AGENT / AGENT_PA (author & view their own deals)
 *   'branchManager' → ADMIN / SALES_MANAGER (their branch's deals and their own training)
 *   'firmReviewer'  → AML_COMPLIANCE_OFFICER / AML_SUPPORT_OFFICER / SENIOR_MANAGER (firm scope)
 *   'root'          → ROOT (platform admin)
 */
export function navProfileFor(role) {
  if (isDealAuthor(role)) return 'agent';
  if (isBranchManager(role)) return 'branchManager';
  if (isFirmLevel(role)) return 'firmReviewer';
  if (role === 'ROOT') return 'root';
  return 'agent';
}

/** Who may delay CDD on a deal: every role that writes, except finance. Mirrors DealService.setCddDelayed. */
export const canDelayCdd = (role) => canWrite(role) && role !== 'FINANCE';

/**
 * Who may grant or revoke access to a deal. Mirrors DealUserService.mustManage, and like it does
 * not depend on the deal's status: access can change whether the deal is new or closed.
 */
export function canManageDealAccess(user, deal) {
  if (!user || !deal) return false;
  switch (user.role) {
    case 'ROOT':
    case 'AML_COMPLIANCE_OFFICER':
    case 'AML_SUPPORT_OFFICER':
    case 'SENIOR_MANAGER':
      return true;
    case 'ADMIN':
    case 'SALES_MANAGER':
      return user.firmBranchId != null && user.firmBranchId === deal.firmBranchId;
    case 'AGENT':
    case 'AGENT_PA':
      return user.userId === deal.createdByUserId;
    default:
      return false;
  }
}
