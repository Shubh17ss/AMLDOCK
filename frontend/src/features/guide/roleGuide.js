/**
 * The User Guide's content: what each role may and may not do, one entry per role, highest first.
 *
 * <p>Written in plain words from the rules in src/auth/roles.js and the server rules they mirror
 * (Role.java, DealLifecycleService, DealService, DealUserService, UserService, MembershipService,
 * SecurityConfig and the controllers' @PreAuthorize gates). When one of those rules changes, change
 * the sentence here too — this file is what a user reads to learn the rule, and a guide that
 * disagrees with the app is worse than none.
 *
 * <p>Four levels: level 1 (Senior Manager, AML Compliance Officer, AML Support Officer) and level 2
 * (Branch Admin, Sales Manager) are identical within the level — except that the Sales Manager also
 * reads its branch's Management Report — as are the two level-3 roles (Agent, Agent PA); level 4 is
 * the Auditor and Finance, each its own.
 *
 * <p>Every firm user sees every role, so a manager can see what their staff can and can't do, and
 * an agent can see who to ask for what. ROOT is deliberately absent: the platform administrator is
 * not a firm user and has no guide.
 */

const LEVEL_1_CAN = [
  'Use the full workspace for every branch of your reporting entity: Documents, CDD, AML Training, Reporting and Settings',
  'Start a deal for any branch of your reporting entity',
  'Change a deal’s details and add documents while it is New, In review or On hold',
  'Build and check a deal’s ownership structure, verifying each owner against their documents',
  'Verify a deal straight from New or from In review; put it on hold, resume it, or close it once verified',
  'Take a verified deal back to In review or to New, with a note — the signed-off version is kept',
  'Approve a deal’s risk rating, or override it with a written reason',
  'Mark CDD Assurance on signed-off deals',
  'Delay CDD on a deal before it is verified',
  'Delete deals that have never been signed off, and register records: document versions, suspicious activity reports, fund transactions, training courses, providers and sessions',
  'Upload compliance documents, and set and complete their review dates',
  'Record suspicious activity reports and international fund transactions',
  'Add, edit, suspend and remove any user in your reporting entity — Senior Managers, compliance and support officers included',
  'Change anyone’s role or branch: moving someone to an Entity Access role covers every branch, moving them to a branch role asks which branch',
  'Record how each person was vetted — checklist, documents and notes — when editing them in Settings › Users',
  'Run staff training, and complete your own in My Training',
  'See AMLDOCK training in Staff Training, tagged AMLDOCK, and record your own people’s attendance on AMLDOCK sessions',
  'Add branches, up to the number declared for your reporting entity, and edit their details and the entity’s liaison and compliance contacts',
  'Choose who is emailed about deal activity, branch by branch (Settings › Notifications)',
  'Grant or revoke an agent’s access to any deal in your reporting entity',
  'Raise a query with AMLDOCK support about locked entity details (Contact Support)',
];

const LEVEL_1_CANNOT = [
  'Change your own role or branch, suspend yourself or delete yourself — a Level 1 colleague does that',
  'Force a deal into a status outside the normal moves — there is no status override',
  'Delete a deal that has been signed off, even if it was reopened — only AMLDOCK can',
  'Edit or delete AMLDOCK training, or see its answers — it is set by AMLDOCK for every reporting entity',
  'Change a verified or closed deal without taking it back to In review or New first',
  'Edit locked entity details (name, NZBN/ABN, country) yourself — use Contact Support',
  'Open the Audit Log, or the activity log on compliance documents — those are the platform administrator’s',
];

const LEVEL_2_CAN = [
  'See every deal in your branch, and the branch’s CDD registers, CDD Assurance included',
  'Start a new deal for your branch',
  'Change any of your branch’s deals and add documents while it is New, In review or On hold',
  'Build and check a deal’s ownership structure, verifying each owner against their documents',
  'Verify a deal straight from New or from In review; put it on hold, resume it, or close it once verified',
  'Take a verified deal back to In review or to New, with a note — the signed-off version is kept',
  'Approve a deal’s risk rating, or override it with a written reason',
  'Mark CDD Assurance on your branch’s signed-off deals',
  'Delay CDD on a branch deal before it is verified',
  'Delete any deal in your branch that has never been signed off',
  'Grant or revoke an agent’s access to any deal in your branch',
  'Add notes to your branch’s deals',
  'Complete your training in My Training — AMLDOCK training included — and choose your email notifications on your Profile',
];

const LEVEL_2_CANNOT = [
  'See or work on another branch’s deals',
  'Add, edit, suspend or remove users, or change anyone’s role — ask a compliance officer, support officer or Senior Manager',
  'Change a verified or closed deal without taking it back to In review or New first',
  'Open Documents, AML Training, Reporting or Settings',
];

const AGENT_CAN = [
  'Create a deal: choose the client and record the property address, then fill in the rest on the deal page',
  'Upload ID documents, or capture them with your phone camera',
  'Change your deal — or one you were given access to — and add documents, until it is verified (New, In review or On hold)',
  'Build the ownership structure on your deal — add the people and entities behind the client — until it is verified',
  'Submit your deal for review from the deal page when it is ready',
  'Delete a deal you created while it is New or In review',
  'Give other agents in your branch access to deals you created',
  'Delay CDD on a deal when the rules allow it, until it is verified',
  'Add notes to the deals you can see',
  'Complete your training in My Training — AMLDOCK training included — and choose your email notifications on your Profile',
];

const AGENT_CANNOT = [
  'See another agent’s deals unless they give you access',
  'Open a branch’s deals once you have left it, including ones you created — if you work in several branches, switch branch to see each one’s deals',
  'Change a deal once it is verified — a branch admin, sales manager or compliance officer can reopen it',
  'Delete a deal that is on hold, verified or closed, or one somebody else created',
  'Verify the owners in the ownership structure — a branch admin, sales manager or compliance officer checks them',
  'Verify a deal, put it on hold or set its risk rating',
  'Create or manage users',
  'Open Documents, AML Training, Reporting or Settings',
];

export const ROLE_GUIDES = [
  {
    role: 'SENIOR_MANAGER',
    label: 'Senior Manager',
    level: 'Level 1 · Entity Access',
    accent: '#6D3FD1',
    summary: 'One of the reporting entity’s three Entity Access roles, which carry the same rights.',
    sameAs: 'AML_COMPLIANCE_OFFICER',
    can: LEVEL_1_CAN,
    cannot: LEVEL_1_CANNOT,
  },
  {
    role: 'AML_COMPLIANCE_OFFICER',
    label: 'AML Compliance Officer',
    level: 'Level 1 · Entity Access',
    accent: 'var(--cl-blue)',
    summary: 'Runs the compliance programme and decides deals across every branch of the reporting entity.',
    can: LEVEL_1_CAN,
    cannot: LEVEL_1_CANNOT,
  },
  {
    role: 'AML_SUPPORT_OFFICER',
    label: 'AML Support Officer',
    level: 'Level 1 · Entity Access',
    accent: '#2F6FB5',
    summary: 'Supports the compliance programme across the reporting entity.',
    sameAs: 'AML_COMPLIANCE_OFFICER',
    can: LEVEL_1_CAN,
    cannot: LEVEL_1_CANNOT,
  },
  {
    role: 'SALES_MANAGER',
    label: 'Sales Manager',
    level: 'Level 2 · Branch',
    accent: '#0E8A7B',
    summary: 'Runs CDD for their branch, with the same powers compliance has in the CDD section, and reads the branch’s Management Report.',
    can: [...LEVEL_2_CAN, 'Read the Management Report for your branch, and export it as a PDF'],
    cannot: [
      ...LEVEL_2_CANNOT.filter((line) => !line.startsWith('Open Documents')),
      'See another branch in the Management Report',
      'Open Documents, AML Training or Settings, or any Reporting module but the Management Report',
    ],
  },
  {
    role: 'ADMIN',
    label: 'Branch Admin',
    level: 'Level 2 · Branch',
    accent: '#3E8E41',
    summary: 'Runs CDD for their branch, with the same powers compliance has in the CDD section.',
    can: LEVEL_2_CAN,
    cannot: LEVEL_2_CANNOT,
  },
  {
    role: 'AGENT',
    label: 'Agent',
    level: 'Level 3 · Branch',
    accent: '#D9761A',
    summary: 'Starts the file where the listing starts, on the web or the mobile app, and works it until it is verified.',
    can: AGENT_CAN,
    cannot: AGENT_CANNOT,
  },
  {
    role: 'AGENT_PA',
    label: 'Agent PA',
    level: 'Level 3 · Branch',
    accent: '#C2560F',
    summary: 'Works deals alongside an agent, on the web or the mobile app.',
    sameAs: 'AGENT',
    can: AGENT_CAN,
    cannot: AGENT_CANNOT,
  },
  {
    role: 'AUDIT',
    label: 'Auditor',
    level: 'Level 4 · Branch',
    accent: '#64748B',
    summary: 'Reads everything in the branches they audit, and changes nothing.',
    can: [
      'Read every section for the branch you are signed in to: Documents, CDD (every deal and CDD Assurance), AML Training and Reporting',
      'Read the Management Report across every branch you hold an Auditor seat in',
      'Hold Auditor seats in several branches and reporting entities, and switch between them',
      'Manage your own profile, and opt in to deal emails — they start switched off',
    ],
    cannot: [
      'Change anything — every section is read-only: no deals, notes, uploads or records',
      'Open Settings, the Audit Log or Contact Support',
      'Create or manage users',
      'Be assigned training — there is no My Training for this role',
    ],
  },
  {
    role: 'FINANCE',
    label: 'Finance',
    level: 'Level 4 · Branch',
    accent: '#8A6D0E',
    summary: 'Keeps the record of international fund transfers for their branches.',
    can: [
      'Add entries to your branch’s International Fund Transaction Register, with supporting evidence',
      'Delete an entry of your own branch',
      'Read the Management Report across every branch you hold a Finance seat in, and export it as a PDF',
      'Hold Finance seats in several branches of one reporting entity, and switch between them',
      'Manage your own profile, and opt in to deal emails — they start switched off',
    ],
    cannot: [
      'Delete a firm-wide entry, or another branch’s — ask a compliance officer',
      'Open deals or any CDD register',
      'Open Documents, AML Training, Suspicious Activities, Regulatory - Annual Report or Settings',
      'Delay CDD on a deal',
      'Create or manage users',
      'Be assigned training — there is no My Training for this role',
    ],
  },
];

const byRole = (role) => ROLE_GUIDES.find((g) => g.role === role);

/** The guide entry for a role, or undefined for ROOT or an unknown role. */
export const guideFor = (role) => byRole(role);

/** Whether `role` has a guide at all — decides whether the link is offered. */
export const hasUserGuide = (role) => Boolean(byRole(role));
