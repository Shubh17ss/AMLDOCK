// Central role model — mirrors backend nz.amldock.user.Role.
// Keep this in sync with Role.java / RoleRules.
// The User Guide (features/guide/roleGuide.js) describes these rules in plain words — update it too.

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

// Privilege rank — a user may create any role ranked strictly below their own
// (i.e. any user can create users with lower privileges; ROOT can create everyone).
export const PRIVILEGE_RANK = {
  ROOT: 4,
  AML_COMPLIANCE_OFFICER: 3,
  AML_SUPPORT_OFFICER: 3,
  SENIOR_MANAGER: 3,
  SALES_MANAGER: 2,
  // Specialists rank alongside the sales manager so ROOT and firm-level staff may appoint them.
  // canCreateRole stops them appointing anyone in turn.
  AUDIT: 2,
  FINANCE: 2,
  AGENT: 1,
  AGENT_PA: 1,
  ADMIN: 1,
};

// Tier helpers (match the backend firm/branch linkage rules).
// AML_SUPPORT_OFFICER is the compliance officer under another name: every rule naming one names both.
const FIRM_LEVEL = new Set(['AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER', 'SENIOR_MANAGER']);
const BRANCH_LEVEL = new Set(['SALES_MANAGER', 'AGENT', 'AGENT_PA', 'ADMIN']);

export const isFirmLevel = (role) => FIRM_LEVEL.has(role);
export const isBranchLevel = (role) => BRANCH_LEVEL.has(role);
export const isComplianceOfficer = (role) =>
  role === 'AML_COMPLIANCE_OFFICER' || role === 'AML_SUPPORT_OFFICER';
/** AUDIT and FINANCE: held per branch, working one branch (the session's) at a time. */
export const isBranchSpecialist = (role) => role === 'AUDIT' || role === 'FINANCE';

// Mirrors Role.canCreate: strictly-lower rank, plus firm-level staff appointing firm-level
// peers within their own reporting entity. The specialists manage nobody.
export function canCreateRole(role, target) {
  if (role === 'AUDIT' || role === 'FINANCE') return false;
  if (isFirmLevel(role) && isFirmLevel(target)) return true;
  return (PRIVILEGE_RANK[role] ?? 0) > (PRIVILEGE_RANK[target] ?? 0);
}

export function creatableRoles(role) {
  return ROLES.filter((target) => canCreateRole(role, target));
}
export const requiresFirm = (role) => Boolean(role) && role !== 'ROOT';
export const requiresBranch = (role) => BRANCH_LEVEL.has(role) || isBranchSpecialist(role);

/**
 * Whether `actor` may edit, suspend or remove `target` (a user row: { userId, role }). Mirrors
 * UserService.assertCanManage, within what the server already scoped the list to:
 *   ROOT          → anyone but another ROOT
 *   firm-level    → their firm's members, except firm-level peers — but a senior manager may
 *                   manage compliance and support officers
 *   sales manager → the branch staff they can create
 * Nobody may remove or suspend themselves; that is checked where those actions are offered.
 */
export function canManageMember(actor, target) {
  if (!actor || !target) return false;
  if (actor.role === 'ROOT') return target.role !== 'ROOT';
  if (isFirmLevel(actor.role)) {
    if (!isFirmLevel(target.role)) return true;
    return actor.role === 'SENIOR_MANAGER' && isComplianceOfficer(target.role);
  }
  if (actor.role === 'SALES_MANAGER') return canCreateRole(actor.role, target.role);
  return false;
}

/**
 * Whether `actor` may mark `target` active or inactive. Mirrors UserService.assertCanChangeStatus:
 * everyone canManageMember allows, plus firm-level peers. Compliance officers, support officers
 * and senior managers may switch each other on and off, but not edit or delete each other.
 * Nobody may change their own status; that is checked where the switch is offered.
 */
export function canChangeMemberStatus(actor, target) {
  if (!actor || !target) return false;
  if (isFirmLevel(actor.role) && isFirmLevel(target.role)) return true;
  return canManageMember(actor, target);
}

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

// Privilege groups used by route guards / page checks.
export const DEAL_AUTHOR_ROLES = ['AGENT', 'AGENT_PA', 'ADMIN'];
export const DEAL_REVIEWER_ROLES = ['AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER', 'SENIOR_MANAGER'];
// Who may *open* a deal, which is wider than who authors one and deliberately a separate list.
// Authorship carries rights that outlive creation — editing a NEW deal, submitting it, deleting
// your own — and a sales manager or compliance officer starting a file does not acquire those.
// Mirrors DealLifecycleService.canCreateDeal. ROOT is absent because it belongs to no firm, and
// AUDIT because it writes nothing anywhere.
export const DEAL_CREATOR_ROLES = [
  ...DEAL_AUTHOR_ROLES, 'SALES_MANAGER', ...DEAL_REVIEWER_ROLES,
];
// Who may delete a record from a register — a compliance document version, a register entry, a
// training course, provider or session. The firm's compliance staff plus the platform owner.
//
// Mirrors Role.canDeleteRecords(); the server is the authority and enforces it twice, at the
// controller and again in each service. Deleting a *deal* is a separate rule — its author may
// delete their own — and does not read this: see canDeleteDeal below.
export const DELETE_ROLES = ['ROOT', 'SENIOR_MANAGER', 'AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER'];
// Who may set a document register's review date / mark it complete.
export const REVIEW_MANAGER_ROLES = ['ROOT', 'SENIOR_MANAGER', 'AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER'];
export const USER_MANAGER_ROLES = [
  'ROOT', 'AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER', 'SENIOR_MANAGER', 'SALES_MANAGER',
];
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
// CDD › Assurance. Compliance's second look at its own sign-offs, so it is theirs to work; ROOT and
// AUDIT read it, because checking that assurance is being done is what they are there for. Who may
// actually mark a version is narrower again — isDealReviewer — and the server holds that line.
export const ASSURANCE_ROLES = [
  'ROOT', 'AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER', 'SENIOR_MANAGER', 'AUDIT',
];
// Settings › Notifications. Who may open the firm-wide matrix and change someone else's toggles.
// Not AUDIT: an auditor manages only its own, on the Profile page.
export const NOTIFICATION_ADMIN_ROLES = ['ROOT', 'AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER', 'SENIOR_MANAGER'];

// ── Deal email notifications ────────────────────────────────────────────────
// Mirrors nz.amldock.notification.NotificationEligibility — keep the two in step. Everyone else
// manages their own toggles on the Profile page, so this is about who has any to manage.
//
// ROOT is excluded: it belongs to no firm. AUDIT and FINANCE may opt in for their own branches,
// but start with everything off (NotificationDefaults).
export const NOTIFIABLE_ROLES = [
  'AGENT', 'AGENT_PA', 'ADMIN', 'SALES_MANAGER', 'AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER',
  'SENIOR_MANAGER', 'AUDIT', 'FINANCE',
];
export const canReceiveDealNotifications = (role) => NOTIFIABLE_ROLES.includes(role);
/** Firm-level staff have no branch of their own, so they choose branch by branch. */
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
export const canOverride = (role) => role === 'SENIOR_MANAGER';

/**
 * Whether this user may delete this deal, as far as the browser can tell.
 *
 * Mirrors `DealService.assertCanDelete`: ROOT deletes anything, the two firm-level deciders
 * delete within their own firm, and the broker who filed it may discard it while it is still
 * theirs to finish.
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
  if (isDealReviewer(user.role)) return true;
  // A broker discarding their own unfinished deal. Submitting is the handover, so after it the
  // file is compliance's to judge and no longer the author's to withdraw.
  return isDealAuthor(user.role)
    && user.userId === deal.createdByUserId
    && deal.status === 'NEW';
};

// The phone-first roles. An agent's whole mobile job is: start a deal, check my deals, do my
// training — so on a phone they get a home screen built around those three and nothing else.
// ADMIN shares their permissions and their nav profile but works at a desk, so it keeps the full
// mobile nav. Deliberately narrower than DEAL_AUTHOR_ROLES: this is about the shape of someone's
// day, not about what they may write. Kept separate from navProfileFor for the same reason — that
// function shapes the mobile nav for every role, which this must not disturb.
export const BROKER_ROLES = ['AGENT', 'AGENT_PA'];
export const isBroker = (role) => BROKER_ROLES.includes(role);

/**
 * Coarse navigation/home profile a role maps to:
 *   'agent'        → AGENT / AGENT_PA / ADMIN (author & view their own deals)
 *   'salesManager' → SALES_MANAGER (branch CDD view, creates branch users)
 *   'firmReviewer' → AML_COMPLIANCE_OFFICER / AML_SUPPORT_OFFICER / SENIOR_MANAGER (review queue, firm scope)
 *   'root'         → ROOT (platform admin)
 */
export function navProfileFor(role) {
  if (isDealAuthor(role)) return 'agent';
  if (role === 'SALES_MANAGER') return 'salesManager';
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
    case 'SALES_MANAGER':
      return user.firmBranchId != null && user.firmBranchId === deal.firmBranchId;
    case 'AGENT':
    case 'AGENT_PA':
    case 'ADMIN':
      return user.userId === deal.createdByUserId;
    default:
      return false;
  }
}
