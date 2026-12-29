package nz.amldock.notification;

import nz.amldock.user.Role;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Who may be emailed about a deal is a security-adjacent boundary, so the matrix is pinned here
 * rather than left to be re-derived from the enum. Same discipline as {@code RoleTest}.
 */
class NotificationEligibilityTest {

    private static final Set<Role> ELIGIBLE = EnumSet.of(
            Role.AGENT, Role.AGENT_PA, Role.ADMIN, Role.SALES_MANAGER,
            Role.AML_COMPLIANCE_OFFICER, Role.AML_SUPPORT_OFFICER, Role.SENIOR_MANAGER,
            Role.AUDIT);

    @Test
    void everyRoleIsClassifiedExplicitly() {
        for (Role role : Role.values()) {
            assertThat(NotificationEligibility.isEligible(role))
                    .as("%s eligibility", role)
                    .isEqualTo(ELIGIBLE.contains(role));
        }
    }

    /**
     * This exclusion is a judgement rather than a consequence of read scope: assertCanRead
     * hands ROOT everything. If someone later decides the platform account should be mailed, this
     * test is where that argument has to be had.
     */
    @Test
    void thePlatformAccountIsNotARecipient() {
        assertThat(NotificationEligibility.isEligible(Role.ROOT)).isFalse();
    }

    /** Auditors may opt in for their branches; NotificationDefaults starts them off. */
    @Test
    void auditorsAreBranchScopedRecipients() {
        assertThat(NotificationEligibility.isEligible(Role.AUDIT)).isTrue();
        assertThat(NotificationEligibility.isFirmWide(Role.AUDIT)).isFalse();
        assertThat(NotificationEligibility.isOwnDealsOnly(Role.AUDIT)).isFalse();
    }

    /** assertCanRead refuses FINANCE every deal, and the email names the client and the property. */
    @Test
    void financeIsNeverToldAboutADeal() {
        assertThat(NotificationEligibility.isEligible(Role.FINANCE)).isFalse();
    }

    @Test
    void onlyBrokersAreLimitedToTheirOwnDeals() {
        for (Role role : Role.values()) {
            boolean expected = role == Role.AGENT || role == Role.AGENT_PA;
            assertThat(NotificationEligibility.isOwnDealsOnly(role))
                    .as("%s own-deals-only", role)
                    .isEqualTo(expected);
        }
    }

    /** Firm-wide is exactly the firm-level staff: the officers under either name, and managers. */
    @Test
    void onlyComplianceOfficersAndSeniorManagersChoosePerBranch() {
        for (Role role : Role.values()) {
            boolean expected = role == Role.AML_COMPLIANCE_OFFICER || role == Role.AML_SUPPORT_OFFICER
                    || role == Role.SENIOR_MANAGER;
            assertThat(NotificationEligibility.isFirmWide(role))
                    .as("%s firm-wide", role)
                    .isEqualTo(expected);
        }
        assertThat(NotificationEligibility.isFirmWide(Role.FINANCE)).isFalse();
    }

    @Test
    void everyFirmWideRoleIsAlsoEligible() {
        for (Role role : Role.values()) {
            if (NotificationEligibility.isFirmWide(role)) {
                assertThat(NotificationEligibility.isEligible(role))
                        .as("%s is firm-wide so must be eligible", role)
                        .isTrue();
            }
        }
    }
}
