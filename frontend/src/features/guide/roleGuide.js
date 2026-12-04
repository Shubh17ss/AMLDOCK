/**
 * The User Guide's content: what each role may and may not do, tier by tier, highest first.
 *
 * <p>Written in plain words from the rules in src/auth/roles.js (and the server rules they mirror).
 * When one of those rules changes, change the sentence here too — this file is what a user reads
 * to learn the rule, and a guide that disagrees with the app is worse than none.
 *
 * <p>ROOT is deliberately absent: the platform administrator is not a firm user and has no guide.
 */

export const GUIDE_TIERS = [
  {
    id: 'senior-manager',
    title: 'Senior Manager',
    accent: '#6D3FD1',
    summary: 'The firm’s most senior compliance decision-maker.',
    roles: [
      {
        role: 'SENIOR_MANAGER',
        label: 'Senior Manager',
        can: [
          'Everything an AML Compliance Officer can do, across the whole reporting entity',
          'Override a deal’s risk rating, with a written reason — no other role can',
          'Edit, suspend or remove AML Compliance and Support Officers',
          'Raise a query with AMLDOCK support for changes to locked entity details',
        ],
        cannot: [
          'Edit locked entity details (name, NZBN/ABN, country) yourself — use Contact Support',
          'Edit or remove another Senior Manager (you can only switch them active or inactive)',
        ],
      },
    ],
  },
  {
    id: 'compliance',
    title: 'AML Compliance Officer / AML Support Officer',
    accent: 'var(--cl-blue)',
    summary: 'Runs the compliance programme and decides on every deal. The two roles have identical rights.',
    roles: [
      {
        role: 'AML_COMPLIANCE_OFFICER',
        alsoRoles: ['AML_SUPPORT_OFFICER'],
        label: 'AML Compliance Officer · AML Support Officer',
        can: [
          'Use the full workspace: Documents, CDD, AML Training, Reporting and Settings',
          'Review deals: check each owner against their documents, set the risk rating, put a deal on hold, send it back, or verify it',
          'Delete records from registers (document versions, register entries, training courses and sessions)',
          'Set and complete review dates on compliance documents',
          'Create and manage users below you, and appoint other firm-level staff',
          'Edit branch details and the entity’s liaison and compliance contacts',
          'Run staff training, manage firm-wide deal notifications and work CDD Assurance',
          'Grant or revoke access to any deal in the firm',
        ],
        cannot: [
          'Override a risk rating — only a Senior Manager can',
          'Edit or remove other firm-level staff (you can only switch them active or inactive)',
          'Edit locked entity details yourself — use Contact Support',
        ],
      },
    ],
  },
  {
    id: 'branch-lead',
    title: 'Branch Admin / Sales Manager',
    accent: '#0E8A7B',
    summary: 'Look after a branch: its people and the deals coming out of it.',
    roles: [
      {
        role: 'SALES_MANAGER',
        label: 'Sales Manager',
        can: [
          'See your branch’s deals and CDD registers',
          'Start a new deal for the branch',
          'Create and manage Agents, Agent PAs and Branch Admins in your branch',
          'Grant or revoke access to deals in your branch',
          'Complete your assigned training in My Training',
        ],
        cannot: [
          'Verify, hold or send back a deal — that is compliance’s decision',
          'Edit or submit a deal you opened as if you were its author',
          'Open Documents, Reporting or Settings',
          'Delete register records',
        ],
      },
      {
        role: 'ADMIN',
        label: 'Branch Admin',
        can: [
          'Author deals the way an agent does: record the property, the clients and their IDs',
          'Submit your deals for compliance review',
          'Delete your own deals while they are still New',
          'Grant access to deals you created',
          'Complete your assigned training in My Training',
        ],
        cannot: [
          'Create or manage users',
          'Edit a deal after you have submitted it',
          'Verify deals or set risk ratings',
          'Open Documents, Reporting or Settings',
        ],
      },
    ],
  },
  {
    id: 'agent',
    title: 'Agent / Agent PA',
    accent: '#D9761A',
    summary: 'Start the file where the listing starts. The two roles have identical rights.',
    roles: [
      {
        role: 'AGENT',
        alsoRoles: ['AGENT_PA'],
        label: 'Agent · Agent PA',
        can: [
          'Create a deal and record the property and the client',
          'Upload ID documents, or capture them with your phone camera',
          'Build the ownership structure behind the client',
          'Submit the deal for compliance review',
          'Delete your own deal while it is still New',
          'Grant colleagues access to deals you created',
          'Delay CDD on a deal when the rules allow it',
          'Complete your training in My Training, and choose your email notifications on your Profile',
        ],
        cannot: [
          'Edit a deal after submitting it — compliance may send it back to you for changes',
          'Verify a deal or set its risk rating',
          'See other agents’ deals unless they grant you access',
          'Create or manage users',
        ],
      },
    ],
  },
  {
    id: 'specialist',
    title: 'Auditor / Finance',
    accent: '#64748B',
    summary: 'Specialist roles held per branch, with a narrow and fixed view.',
    roles: [
      {
        role: 'AUDIT',
        label: 'Auditor',
        can: [
          'Read every section of your branch: Documents, CDD, AML Training and Reporting',
          'Review CDD Assurance and the training register',
          'Manage your own profile and email notifications',
        ],
        cannot: [
          'Change anything — every section is read-only for you',
          'Open Settings',
          'Raise queries or delete records',
        ],
      },
      {
        role: 'FINANCE',
        label: 'Finance',
        can: [
          'Keep your branch’s International Fund Transaction Register',
          'Read the Management Report for the branches you hold Finance in',
        ],
        cannot: [
          'Open any other section or register',
          'Delay CDD on a deal',
          'Manage users or settings',
        ],
      },
    ],
  },
];

const tierIndexOf = (role) =>
  GUIDE_TIERS.findIndex((t) => t.roles.some((r) => r.role === role || r.alsoRoles?.includes(role)));

/** The tiers a user should read: their own and every one below it. Empty for ROOT or an unknown role. */
export function guideTiersFor(role) {
  const i = tierIndexOf(role);
  return i < 0 ? [] : GUIDE_TIERS.slice(i);
}

/** Whether `role` has a guide at all — decides whether the link is offered. */
export const hasUserGuide = (role) => tierIndexOf(role) >= 0;

/** Whether this role entry describes the user's own role. */
export const isOwnRole = (entry, role) => entry.role === role || Boolean(entry.alsoRoles?.includes(role));
