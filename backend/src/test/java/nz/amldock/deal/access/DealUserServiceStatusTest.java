package nz.amldock.deal.access;

import nz.amldock.firm.ScopeStatusGuard;
import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.deal.Deal;
import nz.amldock.deal.DealRepository;
import nz.amldock.deal.DealService;
import nz.amldock.deal.DealStatus;
import nz.amldock.deal.access.dto.DealUserDto;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.user.FirmMembership;
import nz.amldock.user.FirmMembershipRepository;
import nz.amldock.user.Role;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.mockito.Mockito.mock;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Access to a deal can be granted and revoked whatever the deal's status. */
@ExtendWith(MockitoExtension.class)
class DealUserServiceStatusTest {

    static final Long DEAL_ID = 1L;
    static final Long BRANCH_ID = 10L;
    static final Long AUTHOR_ID = 7L;
    static final Long GRANTEE_ID = 8L;

    @Mock DealUserRepository dealUsers;
    @Mock DealRepository deals;
    @Mock UserRepository users;
    @Mock FirmMembershipRepository memberships;
    @Mock FirmBranchRepository branches;
    @Mock DealService dealService;
    @Mock AuditService audit;

    DealUserService service;
    Deal deal;
    User grantee;

    @BeforeEach
    void setUp() {
        service = new DealUserService(dealUsers, deals, users, memberships, branches, dealService, audit, mock(ScopeStatusGuard.class));

        deal = new Deal();
        ReflectionTestUtils.setField(deal, "id", DEAL_ID);
        deal.setFirmBranchId(BRANCH_ID);
        deal.setCreatedByUserId(AUTHOR_ID);
        deal.setStatus(DealStatus.CLOSED);
        when(deals.findById(DEAL_ID)).thenReturn(Optional.of(deal));

        grantee = new User();
        ReflectionTestUtils.setField(grantee, "id", GRANTEE_ID);
        grantee.setFullName("Second Agent");
        grantee.setRole(Role.AGENT);
        grantee.setFirmBranchId(BRANCH_ID);
        grantee.setActive(true);
        lenient().when(users.findAllById(any())).thenReturn(List.of(grantee));
        lenient().when(users.findById(GRANTEE_ID)).thenReturn(Optional.of(grantee));

        seatedInBranch(seat(GRANTEE_ID, Role.AGENT, BRANCH_ID, true));
        FirmBranch branch = new FirmBranch();
        branch.setRealEstateFirmId(1L);
        lenient().when(branches.findById(BRANCH_ID)).thenReturn(Optional.of(branch));

        UserPrincipal amlco = new UserPrincipal(5L, "amlco@firm.com", null,
                Role.AML_COMPLIANCE_OFFICER, 1L, BRANCH_ID, true);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(amlco, null, amlco.getAuthorities()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void accessCanBeGrantedOnAVerifiedOrClosedDeal() {
        for (DealStatus s : List.of(DealStatus.VERIFIED, DealStatus.CLOSED)) {
            deal.setStatus(s);
            service.add(DEAL_ID, Set.of(GRANTEE_ID));
        }
        verify(dealUsers, org.mockito.Mockito.times(2)).save(any(DealUser.class));
        verify(audit, org.mockito.Mockito.times(2))
                .record(eq(AuditAction.DEAL_USER_ADDED), eq("Deal"), eq(DEAL_ID), anyString());
    }

    /**
     * Level 2 manages who sees its own branch's deals — the branch admin now as much as the sales
     * manager, since the two carry the same rights. Another branch's deal is not theirs to share.
     */
    @Test
    void aBranchAdminManagesAccessToAnyDealOfTheirBranch() {
        signedInAs(new UserPrincipal(6L, "admin@firm.com", null, Role.ADMIN, 1L, BRANCH_ID, true));
        deal.setStatus(DealStatus.REVIEW);

        service.add(DEAL_ID, Set.of(GRANTEE_ID));

        verify(dealUsers).save(any(DealUser.class));
    }

    @Test
    void butNotToAnotherBranchsDeal() {
        signedInAs(new UserPrincipal(6L, "admin@firm.com", null, Role.ADMIN, 1L, 11L, true));

        assertThatThrownBy(() -> service.add(DEAL_ID, Set.of(GRANTEE_ID)))
                .isInstanceOf(nz.amldock.common.exception.ForbiddenException.class);
        verify(dealUsers, org.mockito.Mockito.never()).save(any(DealUser.class));
    }

    /**
     * Audit finding 34. Whoever the id belongs to, and whether it belongs to anyone, the answer is
     * the same and names only the id.
     */
    @Test
    void anIdThatCannotBeAddedGetsOneAnswerWhateverTheReason() {
        String refusal = "User " + GRANTEE_ID + " cannot be added to this deal";
        Set<Long> both = new java.util.LinkedHashSet<>(List.of(9L, GRANTEE_ID));
        User fine = user(9L, "Fine Agent");
        List<Runnable> reasons = List.of(
                () -> when(users.findAllById(any())).thenReturn(List.of(fine)),                  // no such account
                () -> grantee.setActive(false),                                                  // switched off
                () -> seatedInBranch(seat(9L, Role.AGENT, BRANCH_ID, true)),                     // seated elsewhere
                () -> seatedInBranch(seat(9L, Role.AGENT, BRANCH_ID, true),
                        seat(GRANTEE_ID, Role.AGENT, BRANCH_ID, false)),                         // seat switched off
                () -> seatedInBranch(seat(9L, Role.AGENT, BRANCH_ID, true),
                        seat(GRANTEE_ID, Role.SALES_MANAGER, BRANCH_ID, true)));                 // nothing to grant
        for (Runnable reason : reasons) {
            grantee.setActive(true);
            when(users.findAllById(any())).thenReturn(List.of(fine, grantee));
            seatedInBranch(seat(9L, Role.AGENT, BRANCH_ID, true), seat(GRANTEE_ID, Role.AGENT, BRANCH_ID, true));
            reason.run();

            assertThatThrownBy(() -> service.add(DEAL_ID, both))
                    .isInstanceOf(nz.amldock.common.exception.BadRequestException.class)
                    .hasMessage(refusal);
        }
        // Not even the one that could have been added.
        verify(dealUsers, org.mockito.Mockito.never()).save(any(DealUser.class));
        org.mockito.Mockito.verifyNoInteractions(audit);
    }

    /** What counts is a working seat in the deal's branch, not which branch is the account's home. */
    @Test
    void anAgentWhoseHomeIsAnotherBranchButIsSeatedHereCanBeAdded() {
        grantee.setFirmBranchId(11L);

        assertThat(service.candidates(DEAL_ID)).extracting(DealUserDto::userId).containsExactly(GRANTEE_ID);
        service.add(DEAL_ID, Set.of(GRANTEE_ID));

        verify(dealUsers).save(any(DealUser.class));
    }

    @Test
    void theListSaysWhoIsNoLongerInTheBranch() {
        User author = user(AUTHOR_ID, "Officer Author");
        when(dealUsers.findAllByDealIdOrderByIdAsc(DEAL_ID)).thenReturn(List.of(new DealUser(DEAL_ID, GRANTEE_ID, 5L)));
        when(users.findAllById(any())).thenReturn(List.of(author, grantee));
        // An officer's firm-level seat covers every branch; the agent has moved to another one.
        when(memberships.findByUserIdIn(any())).thenReturn(List.of(
                seat(AUTHOR_ID, Role.AML_COMPLIANCE_OFFICER, null, true),
                seat(GRANTEE_ID, Role.AGENT, BRANCH_ID, false),
                seat(GRANTEE_ID, Role.AGENT, 11L, true)));

        assertThat(service.list(DEAL_ID)).extracting(DealUserDto::userId, DealUserDto::inBranch)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(AUTHOR_ID, true),
                        org.assertj.core.groups.Tuple.tuple(GRANTEE_ID, false));
    }

    private void seatedInBranch(FirmMembership... seats) {
        lenient().when(memberships.findByFirmBranchIdOrderByUserIdAsc(BRANCH_ID)).thenReturn(List.of(seats));
    }

    private static FirmMembership seat(Long userId, Role role, Long branchId, boolean active) {
        FirmMembership m = new FirmMembership();
        m.setUserId(userId);
        m.setRealEstateFirmId(1L);
        m.setFirmBranchId(branchId);
        m.setRole(role);
        m.setActive(active);
        return m;
    }

    private static User user(Long id, String name) {
        User u = new User();
        ReflectionTestUtils.setField(u, "id", id);
        u.setFullName(name);
        u.setRole(Role.AGENT);
        u.setActive(true);
        return u;
    }

    private static void signedInAs(UserPrincipal who) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(who, null, who.getAuthorities()));
    }

    @Test
    void accessCanBeRevokedOnAClosedDeal() {
        DealUser grant = new DealUser(DEAL_ID, GRANTEE_ID, 5L);
        when(dealUsers.findByDealIdAndUserId(DEAL_ID, GRANTEE_ID)).thenReturn(Optional.of(grant));

        service.remove(DEAL_ID, GRANTEE_ID);

        verify(dealUsers).delete(grant);
        verify(audit).record(eq(AuditAction.DEAL_USER_REMOVED), eq("Deal"), eq(DEAL_ID), anyString());
    }
}
