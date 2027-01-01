import { lazy, Suspense } from 'react';
import { Navigate, Route, Routes, useParams } from 'react-router-dom';
import { LinearProgress } from '@mui/material';
import { AppShell } from '../components/AppShell.jsx';
import { ProtectedRoute } from '../auth/ProtectedRoute.jsx';
import { PlatformConsoleShell } from '../platform/PlatformConsoleShell.jsx';
import { PlatformOverviewPage } from '../platform/PlatformOverviewPage.jsx';
import { PlatformTrainingPage } from '../platform/PlatformTrainingPage.jsx';
import { PlatformIssuesPage } from '../platform/PlatformIssuesPage.jsx';
import { PlatformNotifyPage } from '../platform/PlatformNotifyPage.jsx';
import {
  PLATFORM_CONSOLE_PATH, PLATFORM_ISSUES_PATH, PLATFORM_NOTIFY_PATH, PLATFORM_TRAINING_PATH,
} from '../platform/paths.js';
import { LandingPage } from '../pages/LandingPage.jsx';
import { PricingPage } from '../pages/PricingPage.jsx';
import { ContactPage } from '../pages/ContactPage.jsx';
import { PlatformPage } from '../pages/PlatformPage.jsx';
import { SecurityPage } from '../pages/SecurityPage.jsx';
import { AboutPage } from '../pages/AboutPage.jsx';
import { PrivacyPage, TermsPage } from '../pages/LegalPages.jsx';
import { CustomerUploadPage } from '../pages/CustomerUploadPage.jsx';
import { LoginPage } from '../pages/LoginPage.jsx';
import { AdminLoginPage } from '../pages/AdminLoginPage.jsx';
import { ProfilePage } from '../pages/ProfilePage.jsx';
import { UserGuidePage } from '../pages/UserGuidePage.jsx';
import { FirmAdminDetailPage } from '../pages/admin/FirmAdminDetailPage.jsx';
import { ReportingEntityPage, ReportingEntityRedirect } from '../pages/ReportingEntityPage.jsx';
import { QueriesAdminPage } from '../pages/admin/QueriesAdminPage.jsx';
import {
  DEAL_CREATOR_ROLES, DEAL_REVIEWER_ROLES, SETTINGS_ROLES, SECTION_READ_ROLES,
  NOTIFICATION_ADMIN_ROLES,
  FINANCE_SECTION_ROLES, MANAGEMENT_REPORT_ROLES, AUDIT_LOG_ROLES, ASSURANCE_ROLES,
  TRAINING_ASSIGNABLE_ROLES, ENTITY_ADMIN_ROLES, REPORTING_ENTITY_ROLES, QUERY_ADMIN_ROLES,
} from '../auth/roles.js';
import { HomeRedirect } from '../pages/HomeRedirect.jsx';
import { DashboardPage } from '../pages/DashboardPage.jsx';
import { PlaceholderPage } from '../pages/PlaceholderPage.jsx';
import {
  placeholderRoutes, CDD_REGISTER_PATH, DEALS_PATH, CDD_SECTION_PATHS, INTL_FUND_TRANSACTIONS_PATH,
  MANAGEMENT_REPORTS_PATH,
  BENEFICIAL_OWNERS_PATH, OVERSEAS_RESIDENTS_PATH, CDD_EXCEPTIONS_PATH, CDD_ASSURANCE_PATH, PEPS_PATH,
  SUSPICIOUS_ACTIVITIES_PATH, STAFF_TRAINING_PATH, MY_TRAINING_PATH, SECTION_LANDING_GROUPS,
  FINANCE_PATHS, SALES_MANAGER_PATHS, AUDIT_LOG_PATH, WORKSPACE_PATH, QUERIES_PATH,
} from '../navigation/moduleRegistry.jsx';
import { DocumentModulePage, DOCUMENT_MODULES } from '../pages/documents/DocumentModulePage.jsx';
import { SectionLandingPage } from '../pages/SectionLandingPage.jsx';
import { InternationalFundTransactionRegisterPage } from '../pages/reporting/InternationalFundTransactionRegisterPage.jsx';
import { SuspiciousActivityRegisterPage } from '../pages/reporting/SuspiciousActivityRegisterPage.jsx';

// Loaded on first visit: its chart library is only for the four roles that read the report, and
// would otherwise sit in the bundle every agent's phone downloads.
const ManagementReportPage = lazy(() => import('../pages/reporting/ManagementReportPage.jsx')
  .then((m) => ({ default: m.ManagementReportPage })));
import { StaffTrainingPage } from '../pages/training/StaffTrainingPage.jsx';
import { MyTrainingPage } from '../pages/training/MyTrainingPage.jsx';
import { UsersAdminPage } from '../pages/admin/UsersAdminPage.jsx';
import { NotificationsAdminPage } from '../pages/admin/NotificationsAdminPage.jsx';
import { FirmsAdminPage } from '../pages/admin/FirmsAdminPage.jsx';
import { AuditAdminPage } from '../pages/admin/AuditAdminPage.jsx';
import { DealsPage } from '../pages/DealsPage.jsx';
import { BeneficialOwnersPage } from '../pages/cdd/BeneficialOwnersPage.jsx';
import { OverseasResidentsPage } from '../pages/cdd/OverseasResidentsPage.jsx';
import { CddExceptionsPage } from '../pages/cdd/CddExceptionsPage.jsx';
import { PepsPage } from '../pages/cdd/PepsPage.jsx';
import { CddAssurancePage } from '../pages/cdd/CddAssurancePage.jsx';
import { FirmDealsPage } from '../pages/FirmDealsPage.jsx';
import { NewDealPage } from '../pages/NewDealPage.jsx';
import { DealReviewScreen } from '../pages/DealReviewScreen.jsx';
import { NotFoundPage } from '../pages/NotFoundPage.jsx';
import { FlatSurface } from '../components/FlatSurface.jsx';

/**
 * Who may open a section landing or module route. Everything is section-read except the two
 * Reporting modules FINANCE works in, plus the landing they sit under, and the Workspace section,
 * which is ROOT's.
 */
// Every route reachable from the sidebar menu, and the profile, is on the flat theme. The deal
// screens and the branch/firm lists outside the menu are not yet.
const flat = (page) => <FlatSurface>{page}</FlatSurface>;

const rolesFor = (path) => {
  if (path === WORKSPACE_PATH || path.startsWith(`${WORKSPACE_PATH}/`)) return QUERY_ADMIN_ROLES;
  // The Sales Manager's paths (the Reporting landing, Management Reports) are a subset of FINANCE's.
  if (SALES_MANAGER_PATHS.includes(path)) return MANAGEMENT_REPORT_ROLES;
  return FINANCE_PATHS.includes(path) ? FINANCE_SECTION_ROLES : SECTION_READ_ROLES;
};

/** /deals/:id/edit → /deals/:id. See the route below. */
function EditDealRedirect() {
  const { id } = useParams();
  return <Navigate to={`/deals/${id}`} replace />;
}

/** CDD Versions used to be its own page; it is now a tab on the deal page. Keeps old links working. */
function DealVersionsRedirect({ base }) {
  const { id } = useParams();
  return <Navigate to={`${base}/${id}?tab=versions`} replace />;
}

export function AppRoutes() {
  return (
    <Routes>
      <Route path="/" element={<LandingPage />} />
      <Route path="/platform" element={<PlatformPage />} />
      <Route path="/security" element={<SecurityPage />} />
      <Route path="/about" element={<AboutPage />} />
      <Route path="/privacy" element={<PrivacyPage />} />
      <Route path="/terms" element={<TermsPage />} />
      <Route path="/pricing" element={<PricingPage />} />
      <Route path="/contact" element={<ContactPage />} />
      {/* A customer's upload link, its secret after the #. Never behind a sign-in. */}
      <Route path="/upload" element={<CustomerUploadPage />} />
      <Route path="/login" element={<LoginPage />} />
      <Route path="/admin-login" element={<AdminLoginPage />} />

      {/* The platform console: ROOT only, outside AppShell so no firm or branch is in scope. */}
      <Route element={<ProtectedRoute roles={['ROOT']}><PlatformConsoleShell /></ProtectedRoute>}>
        <Route path={PLATFORM_CONSOLE_PATH} element={<PlatformOverviewPage />} />
        <Route path={PLATFORM_TRAINING_PATH} element={<PlatformTrainingPage />} />
        <Route path={PLATFORM_ISSUES_PATH} element={<PlatformIssuesPage />} />
        <Route path={PLATFORM_NOTIFY_PATH} element={<PlatformNotifyPage />} />
      </Route>

      <Route element={<ProtectedRoute><AppShell /></ProtectedRoute>}>
        <Route path="/app" element={<HomeRedirect />} />
        <Route path="/dashboard" element={flat(<DashboardPage />)} />
        <Route path="/profile" element={flat(<ProfilePage />)} />
        <Route path="/user-guide" element={flat(<UserGuidePage />)} />

        {/* The CDD group's own address. It used to be a stats dashboard; the figures now live in
            Reporting › Management Reports, so the header goes straight to the deal list. */}
        <Route path={CDD_REGISTER_PATH} element={<Navigate to={DEALS_PATH} replace />} />

        {/* Deals — the full deal list with filters (formerly the /queue compliance queue) */}
        <Route path={DEALS_PATH} element={flat(<DealsPage />)} />
        {/* The CDD registers. Unguarded like the rest of the CDD section: who may see
            which individuals is decided by the server narrowing the deals behind them, not by
            which roles can open the page. */}
        <Route path={BENEFICIAL_OWNERS_PATH} element={flat(<BeneficialOwnersPage />)} />
        <Route path={OVERSEAS_RESIDENTS_PATH} element={flat(<OverseasResidentsPage />)} />
        <Route path={CDD_EXCEPTIONS_PATH} element={flat(<CddExceptionsPage />)} />
        <Route path={PEPS_PATH} element={flat(<PepsPage />)} />
        {/* Guarded, unlike its neighbours: it is compliance's own workspace, and the server
            refuses the list to every other role (AssuranceController). */}
        <Route path={CDD_ASSURANCE_PATH} element={
          <ProtectedRoute roles={ASSURANCE_ROLES}>
            {flat(<CddAssurancePage />)}
          </ProtectedRoute>
        } />

        {/* Section landings — clicking a menu section header shows a card per module in it,
            each with its review status. The CDD header redirects to the deal list instead, so
            it isn't in SECTION_LANDING_GROUPS. Only CDD is open to everyone. */}
        {SECTION_LANDING_GROUPS.map((g) => {
          const page = flat(<SectionLandingPage group={g} />);
          return (
            <Route
              key={g.to}
              path={g.to}
              element={CDD_SECTION_PATHS.has(g.to)
                ? page
                : <ProtectedRoute roles={rolesFor(g.to)}>{page}</ProtectedRoute>}
            />
          );
        })}

        {/* Versioned compliance document registers (upload + history) — two under Documents,
            the annual report under Reporting. Outside the CDD section, so restricted to the
            full-workspace roles. */}
        {DOCUMENT_MODULES.map((m) => (
          <Route
            key={m.path}
            path={m.path}
            element={
              <ProtectedRoute roles={SECTION_READ_ROLES}>
                {flat(<DocumentModulePage category={m.category} title={m.title} moduleKey={m.id} />)}
              </ProtectedRoute>
            }
          />
        ))}

        {/* Reporting › Management Reports — the firm's deals, owners and training over a window.
            Firm-level staff over their firm; AUDIT and FINANCE over the branches they hold seats
            in; the Sales Manager over its own branch; no other branch line staff — as on the
            server. */}
        <Route path={MANAGEMENT_REPORTS_PATH} element={
          <ProtectedRoute roles={MANAGEMENT_REPORT_ROLES}>
            {flat(
              <Suspense fallback={<LinearProgress sx={{ maxWidth: 240, height: 3, borderRadius: 2 }} />}>
                <ManagementReportPage />
              </Suspense>,
            )}
          </ProtectedRoute>
        } />

        {/* Reporting › International Fund Transaction Register. Outside the CDD section, so
            restricted to the full-workspace roles like the document registers. */}
        <Route path={INTL_FUND_TRANSACTIONS_PATH} element={
          <ProtectedRoute roles={FINANCE_SECTION_ROLES}>
            {flat(<InternationalFundTransactionRegisterPage />)}
          </ProtectedRoute>
        } />

        {/* Reporting › Suspicious Activity Register — same gating as the register above. */}
        <Route path={SUSPICIOUS_ACTIVITIES_PATH} element={
          <ProtectedRoute roles={SECTION_READ_ROLES}>
            {flat(<SuspiciousActivityRegisterPage />)}
          </ProtectedRoute>
        } />

        {/* AML Training › Staff Training — the workspace for whoever runs training. */}
        <Route path={STAFF_TRAINING_PATH} element={
          <ProtectedRoute roles={SECTION_READ_ROLES}>
            {flat(<StaffTrainingPage />)}
          </ProtectedRoute>
        } />

        {/* My Training — the personal view, for everyone who can hold an assignment: branch
            staff plus the firm's compliance officers and senior managers. */}
        <Route path={MY_TRAINING_PATH} element={
          <ProtectedRoute roles={TRAINING_ASSIGNABLE_ROLES}>
            {flat(<MyTrainingPage />)}
          </ProtectedRoute>
        } />

        {/* Settings › Users — user admin. ROOT sees every firm; compliance officers and senior
            managers see the same screen, scoped by the API to their own reporting entity. */}
        <Route path="/settings/users" element={
          <ProtectedRoute roles={SETTINGS_ROLES}>
            {flat(<UsersAdminPage />)}
          </ProtectedRoute>
        } />

        {/* Settings › Notifications — who is emailed about deal activity, branch by branch. Every
            user manages their own on /profile; this is the firm-wide override. */}
        <Route path="/settings/notifications" element={
          <ProtectedRoute roles={NOTIFICATION_ADMIN_ROLES}>
            {flat(<NotificationsAdminPage />)}
          </ProtectedRoute>
        } />

        {/* Settings › Reporting Entities — the register of every entity. ROOT only. */}
        <Route path="/settings/reporting-entities" element={
          <ProtectedRoute roles={ENTITY_ADMIN_ROLES}>
            {flat(<FirmsAdminPage />)}
          </ProtectedRoute>
        } />
        <Route path="/settings/reporting-entities/:id" element={
          <ProtectedRoute roles={ENTITY_ADMIN_ROLES}>
            {flat(<FirmAdminDetailPage />)}
          </ProtectedRoute>
        } />
        {/* Settings › Reporting Entity — everyone else's view of their own entity. The bare path
            is what the menu links to; it forwards to the entity's own address. */}
        <Route path="/reporting-entity" element={
          <ProtectedRoute roles={REPORTING_ENTITY_ROLES}>
            {flat(<ReportingEntityRedirect />)}
          </ProtectedRoute>
        } />
        <Route path="/reporting-entity/:id" element={
          <ProtectedRoute roles={REPORTING_ENTITY_ROLES}>
            {flat(<ReportingEntityPage />)}
          </ProtectedRoute>
        } />
        {/* Workspace › Queries — change requests raised from Settings › Reporting Entity. */}
        <Route path={QUERIES_PATH} element={
          <ProtectedRoute roles={QUERY_ADMIN_ROLES}>
            {flat(<QueriesAdminPage />)}
          </ProtectedRoute>
        } />

        {/* Compliance modules + group landings — placeholders until each is built out.
            Only the CDD section is open to everyone; other sections need the full-workspace roles. */}
        {placeholderRoutes().map((r) => {
          const page = flat(<PlaceholderPage title={r.title} detail="Coming soon — this module will be built out." />);
          return (
            <Route
              key={r.to}
              path={r.to}
              element={CDD_SECTION_PATHS.has(r.to)
                ? page
                : <ProtectedRoute roles={rolesFor(r.to)}>{page}</ProtectedRoute>}
            />
          );
        })}

        {/* The agents and every decider. See roles.js DEAL_CREATOR_ROLES. */}
        <Route path="/deals/new" element={
          <ProtectedRoute roles={DEAL_CREATOR_ROLES}>
            <NewDealPage />
          </ProtectedRoute>
        } />
        {/* One address for a deal. No role guard: every authenticated role may look at a deal,
            and what they may *change* is decided inside DealReviewScreen by role and status —
            a guard here could only answer the coarser question of who gets to read it. */}
        <Route path="/deals/:id" element={<DealReviewScreen />} />
        {/* CDD Versions is a tab on the deal page now; the old address lands on it. */}
        <Route path="/deals/:id/versions" element={<DealVersionsRedirect base="/deals" />} />
        {/* The old address of the deal form. The web form now ends at the address and every deal is
            finished from its own page, so this only keeps old links and bookmarks working. */}
        <Route path="/deals/:id/edit" element={<EditDealRedirect />} />

        <Route path="/firm/deals" element={
          <ProtectedRoute roles={[...DEAL_REVIEWER_ROLES, 'ROOT']}>
            <FirmDealsPage />
          </ProtectedRoute>
        } />
        <Route path="/firm/deals/:id" element={
          <ProtectedRoute roles={[...DEAL_REVIEWER_ROLES, 'ROOT']}>
            <DealReviewScreen />
          </ProtectedRoute>
        } />
        <Route path="/firm/deals/:id/versions" element={
          <ProtectedRoute roles={[...DEAL_REVIEWER_ROLES, 'ROOT']}>
            <DealVersionsRedirect base="/firm/deals" />
          </ProtectedRoute>
        } />

        {/* Settings › Audit Log. ROOT only; the server enforces the same on /api/audit. */}
        <Route path={AUDIT_LOG_PATH} element={
          <ProtectedRoute roles={AUDIT_LOG_ROLES}>
            {flat(<AuditAdminPage />)}
          </ProtectedRoute>
        } />
        {/* The trail used to live under /admin; keep old links and bookmarks working. */}
        <Route path="/admin/audit" element={<Navigate to={AUDIT_LOG_PATH} replace />} />
        {/* The annual report moved out of Documents when Monitoring became Reporting — it is a
            periodic filing, not a living policy document. Same reason as the redirect above. */}
        <Route path="/documents/annual-report"
               element={<Navigate to="/reporting/annual-report" replace />} />
      </Route>

      <Route path="*" element={<NotFoundPage />} />
    </Routes>
  );
}
