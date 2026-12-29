package nz.amldock.user;

import nz.amldock.auth.RefreshTokenRepository;
import nz.amldock.auth.TokenStateCache;
import nz.amldock.common.exception.ApiException;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.InactiveAccountExistsException;
import nz.amldock.firm.DeactivationSource;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.firm.RealEstateFirm;
import nz.amldock.firm.RealEstateFirmRepository;
import nz.amldock.user.dto.BulkCreateUsersRequest;
import nz.amldock.user.dto.BulkCreateUsersRequest.Row;
import nz.amldock.user.dto.CreateUserRequest;
import nz.amldock.user.dto.EmailMatchDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V78: an address may sit on several accounts, at most one of them active. Onboarding an address
 * that only switched-off accounts hold asks whether it is one of them coming back or someone new.
 */
@ExtendWith(MockitoExtension.class)
class UserEmailReuseTest {

    @Mock UserRepository users;
    @Mock RealEstateFirmRepository firms;
    @Mock FirmBranchRepository branches;
    @Mock PasswordEncoder encoder;
    @Mock RefreshTokenRepository refreshTokens;
    @Mock TokenStateCache tokenStates;
    @Mock nz.amldock.auth.otp.OtpCodeRepository otpCodes;

    UserService service;
    MembershipService membershipService;
    MembershipFixture memberships;

    /** Compliance officer of entity 1. */
    final UserPrincipal co = new UserPrincipal(98L, "co@firm.com", null, Role.AML_COMPLIANCE_OFFICER, 1L, null, true);
    /** Compliance officer of entity 2. */
    final UserPrincipal otherCo = new UserPrincipal(97L, "co@other.com", null, Role.AML_COMPLIANCE_OFFICER, 2L, null, true);
    final UserPrincipal root = new UserPrincipal(1L, "root@amldock.nz", null, Role.ROOT, null, null, true);

    @BeforeEach
    void setUp() {
        memberships = new MembershipFixture();
        membershipService = new MembershipService(memberships.repo, users, firms);
        service = new UserService(users, firms, branches, encoder, refreshTokens, tokenStates, otpCodes,
                memberships.repo, membershipService);

        for (long firmId : new long[] {1L, 2L}) {
            RealEstateFirm firm = new RealEstateFirm();
            firm.setActive(true);
            lenient().when(firms.findById(firmId)).thenReturn(Optional.of(firm));
        }
        for (long[] b : new long[][] {{10L, 1L}, {20L, 2L}}) {
            FirmBranch branch = new FirmBranch();
            branch.setRealEstateFirmId(b[1]);
            branch.setActive(true);
            branch.setName("Branch " + b[0]);
            lenient().when(branches.findById(b[0])).thenReturn(Optional.of(branch));
        }
        AtomicLong ids = new AtomicLong(500);
        lenient().when(users.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            if (u.getId() == null) ReflectionTestUtils.setField(u, "id", ids.incrementAndGet());
            return u;
        });
    }

    /** A switched-off agent of {@code firmId}/{@code branchId} who has {@code email}. */
    private User leaver(long id, String email, long firmId, long branchId) {
        User u = new User();
        ReflectionTestUtils.setField(u, "id", id);
        u.setPublicId("4" + String.format("%05d", id));
        u.setEmail(email);
        u.setFullName("Leaver " + id);
        u.setRole(Role.AGENT);
        u.setRealEstateFirmId(firmId);
        u.setFirmBranchId(branchId);
        u.setActive(false);
        memberships.addHome(u);
        return u;
    }

    private static CreateUserRequest agent(String email, Long reactivate, Boolean asNew) {
        return new CreateUserRequest(email, "New Person", Role.AGENT, 1L, 10L, reactivate, asNew);
    }

    @Test
    void anAddressOnlyALeaverHeldIsQuestionedRatherThanSilentlyReused() {
        User old = leaver(7L, "sales@firm.com", 1L, 10L);
        when(users.findAllByEmail("sales@firm.com")).thenReturn(List.of(old));

        assertThatThrownBy(() -> service.create(co, agent("sales@firm.com", null, null)))
                .isInstanceOf(InactiveAccountExistsException.class)
                .hasMessageContaining("ID " + old.getPublicId());
        verify(users, never()).save(any(User.class));
    }

    @Test
    void asNewUserGivesTheReplacementTheirOwnAccountAndUserId() {
        User old = leaver(7L, "sales@firm.com", 1L, 10L);
        when(users.findAllByEmail("sales@firm.com")).thenReturn(List.of(old));

        UserService.Created created = service.create(co, agent("sales@firm.com", null, true));

        User fresh = created.member().user();
        assertThat(created.existingAccount()).isFalse();
        assertThat(fresh.getId()).isNotEqualTo(old.getId());
        assertThat(fresh.getFullName()).isEqualTo("New Person");
        assertThat(UserPublicIds.isWellFormed(fresh.getPublicId())).isTrue();
        assertThat(fresh.isActive()).isTrue();
        assertThat(old.isActive()).isFalse();
        assertThat(memberships.in(7L, 1L)).get().matches(m -> !m.isActive());
    }

    @Test
    void reactivateBringsTheSamePersonBackUnderTheirOldUserId() {
        User old = leaver(7L, "sales@firm.com", 1L, 10L);
        when(users.findAllByEmail("sales@firm.com")).thenReturn(List.of(old));

        UserService.Created created = service.create(co, agent("sales@firm.com", 7L, null));

        assertThat(created.existingAccount()).isTrue();
        assertThat(created.member().user()).isSameAs(old);
        assertThat(old.isActive()).isTrue();
        assertThat(old.getFullName()).isEqualTo("Leaver 7");
        verify(users, never()).save(any(User.class));
    }

    @Test
    void anAccountTheCreatorCannotSeeCannotBeNamedForReactivation() {
        User old = leaver(7L, "sales@firm.com", 2L, 20L);
        when(users.findAllByEmail("sales@firm.com")).thenReturn(List.of(old));

        assertThatThrownBy(() -> service.create(co, agent("sales@firm.com", 7L, null)))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void aLeaverFromAnotherEntityIsNeverMentionedAndANewAccountIsMade() {
        User old = leaver(7L, "sales@firm.com", 2L, 20L);
        when(users.findAllByEmail("sales@firm.com")).thenReturn(List.of(old));

        assertThat(service.emailMatches(co, "sales@firm.com", null)).isEmpty();
        UserService.Created created = service.create(co, agent("sales@firm.com", null, null));

        assertThat(created.existingAccount()).isFalse();
        assertThat(created.member().user().getId()).isNotEqualTo(7L);
    }

    @Test
    void emailMatchesListsTheLeaversTheCreatorMayBringBack() {
        User old = leaver(7L, "sales@firm.com", 1L, 10L);
        when(users.findAllByEmail("sales@firm.com")).thenReturn(List.of(old));

        List<EmailMatchDto> matches = service.emailMatches(co, "sales@firm.com", null);

        assertThat(matches).singleElement().satisfies(m -> {
            assertThat(m.id()).isEqualTo(7L);
            assertThat(m.publicId()).isEqualTo(old.getPublicId());
            assertThat(m.lastRole()).isEqualTo(Role.AGENT);
            assertThat(m.lastBranchName()).isEqualTo("Branch 10");
        });
        // ROOT sees a leaver whichever entity they were in.
        assertThat(service.emailMatches(otherCo, "sales@firm.com", null)).isEmpty();
        assertThat(service.emailMatches(root, "sales@firm.com", 2L)).hasSize(1);
    }

    @Test
    void anAddressAnActiveAccountHoldsListsNoMatches() {
        when(users.existsActiveByEmail("sales@firm.com")).thenReturn(true);
        assertThat(service.emailMatches(co, "sales@firm.com", null)).isEmpty();
    }

    @Test
    void aBulkImportMakesNewPeopleOfAddressesOnlyLeaversHeld() {
        User old = leaver(7L, "sales@firm.com", 1L, 10L);
        when(users.findAllByEmail("sales@firm.com")).thenReturn(List.of(old));

        List<UserService.Created> created = service.createBulk(co,
                new BulkCreateUsersRequest(1L, 10L, List.of(new Row("New Person", "sales@firm.com", "AGENT"))));

        assertThat(created).singleElement().satisfies(c -> {
            assertThat(c.existingAccount()).isFalse();
            assertThat(c.member().user().getId()).isNotEqualTo(7L);
        });
    }

    @Test
    void aLeaverCannotBeSwitchedBackOnWhileSomeoneElseIsLiveOnTheirAddress() {
        User old = leaver(7L, "sales@firm.com", 1L, 10L);
        User replacement = new User();
        replacement.setPublicId("123456");
        when(users.existsActiveByEmailAndIdNot("sales@firm.com", 7L)).thenReturn(true);
        when(users.findActiveByEmail("sales@firm.com")).thenReturn(Optional.of(replacement));

        FirmMembership seat = memberships.in(7L, 1L).orElseThrow();
        assertThatThrownBy(() -> membershipService.setActive(old, seat, true, false))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("123456")
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(seat.isActive()).isFalse();
        assertThat(old.isActive()).isFalse();
    }

    @Test
    void aBranchComingBackLeavesALeaverOffWhoseAddressIsTaken() {
        User old = new User();
        ReflectionTestUtils.setField(old, "id", 7L);
        old.setEmail("sales@firm.com");
        old.setRole(Role.AGENT);
        old.setRealEstateFirmId(1L);
        old.setFirmBranchId(10L);
        old.setActive(true);
        memberships.addHome(old);
        when(users.findByIdForUpdate(7L)).thenReturn(Optional.of(old));
        membershipService.deactivateInBranch(10L, DeactivationSource.BRANCH);
        assertThat(old.isActive()).isFalse();

        when(users.existsActiveByEmailAndIdNot("sales@firm.com", 7L)).thenReturn(true);
        int restored = membershipService.reactivateInBranch(10L, DeactivationSource.BRANCH);

        assertThat(restored).isZero();
        assertThat(old.isActive()).isFalse();
    }

    @Test
    void userIdsAreSixDigitsNeverLeadingWithZero() {
        for (int i = 0; i < 1000; i++) {
            String id = UserPublicIds.newId();
            assertThat(UserPublicIds.isWellFormed(id)).as(id).isTrue();
        }
        assertThat(UserPublicIds.isWellFormed("012345")).isFalse();
        assertThat(UserPublicIds.isWellFormed("12345")).isFalse();
        assertThat(UserPublicIds.isWellFormed("12345a")).isFalse();
        assertThat(UserPublicIds.isWellFormed(null)).isFalse();
    }
}
