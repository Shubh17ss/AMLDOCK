package nz.amldock.notification;

import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.notification.dto.NotificationPreferenceDto;
import nz.amldock.notification.dto.UpdateNotificationPreferencesRequest;
import nz.amldock.notification.dto.UpdateNotificationPreferencesRequest.Entry;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Audit finding 44: a request can be no longer than the user's own grid of branches and events. And
 * that grid covers every branch the user holds a seat in, not only the session's.
 */
@ExtendWith(MockitoExtension.class)
class NotificationPreferenceServiceTest {

    static final Long FIRM = 1L;
    static final Long OFFICER = 5L;

    @Mock DealNotificationPreferenceRepository preferences;
    @Mock FirmBranchRepository branches;
    @Mock UserRepository users;
    @Mock AuditService audit;
    @Mock FirmMembershipRepository memberships;

    NotificationPreferenceService service;

    @BeforeEach
    void setUp() {
        service = new NotificationPreferenceService(preferences, branches, users, audit, memberships);
        User u = new User();
        ReflectionTestUtils.setField(u, "id", OFFICER);
        u.setEmail("officer@firm.com");
        u.setRole(Role.AML_COMPLIANCE_OFFICER);
        lenient().when(users.findById(OFFICER)).thenReturn(Optional.of(u));
        FirmMembership seat = new FirmMembership();
        seat.setUserId(OFFICER);
        seat.setRealEstateFirmId(FIRM);
        seat.setRole(Role.AML_COMPLIANCE_OFFICER);
        lenient().when(memberships.findByUserIdAndRealEstateFirmIdOrderByIdAsc(OFFICER, FIRM)).thenReturn(List.of(seat));
        lenient().when(branches.findById(anyLong())).thenAnswer(inv -> {
            FirmBranch b = new FirmBranch();
            ReflectionTestUtils.setField(b, "id", inv.getArgument(0));
            b.setRealEstateFirmId(FIRM);
            b.setName("Branch " + inv.getArgument(0));
            return Optional.of(b);
        });
        UserPrincipal p = new UserPrincipal(OFFICER, "officer@firm.com", null, Role.AML_COMPLIANCE_OFFICER, FIRM, null, true);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(p, null, p.getAuthorities()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void theSameSettingTwiceIsRefusedBeforeAnyIsLookedUp() {
        DealNotificationEvent event = DealNotificationEvent.values()[0];
        List<Entry> entries = List.of(new Entry(10L, event, true), new Entry(11L, event, true), new Entry(10L, event, false));

        assertThatThrownBy(() -> service.updateForCurrentUser(new UpdateNotificationPreferencesRequest(entries)))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("listed twice");

        verifyNoInteractions(preferences, branches, audit);
    }

    @Test
    void everyBranchAndEventAtOnceIsStillOneRequest() {
        List<Entry> entries = new ArrayList<>();
        for (long branch = 1; branch <= 60; branch++) {
            for (DealNotificationEvent e : DealNotificationEvent.values()) entries.add(new Entry(branch, e, true));
        }

        service.updateForCurrentUser(new UpdateNotificationPreferencesRequest(entries));

        verify(preferences, times(entries.size())).save(any());
        verify(audit, times(1)).record(eq(AuditAction.NOTIFICATION_PREFERENCE_UPDATED), eq("User"), eq(OFFICER), anyString());
        verify(audit, never()).recordFailure(any(), any(), any(), any(), any(), any());
    }

    @Test
    void anAgentInTwoBranchesChoosesForBoth() {
        signInToFirstOf(seat(10L, Role.AGENT), seat(11L, Role.AGENT));

        assertThat(service.forCurrentUser().preferences())
                .extracting(NotificationPreferenceDto::firmBranchId, NotificationPreferenceDto::eventType)
                .containsExactlyInAnyOrder(
                        tuple(10L, DealNotificationEvent.DEAL_CREATED),
                        tuple(10L, DealNotificationEvent.DEAL_STATUS_CHANGED),
                        tuple(11L, DealNotificationEvent.DEAL_CREATED),
                        tuple(11L, DealNotificationEvent.DEAL_STATUS_CHANGED));
    }

    @Test
    void anAgentMayChangeABranchOtherThanTheSessions() {
        signInToFirstOf(seat(10L, Role.AGENT), seat(11L, Role.AGENT));

        service.updateForCurrentUser(new UpdateNotificationPreferencesRequest(
                List.of(new Entry(11L, DealNotificationEvent.DEAL_CREATED, false))));

        verify(preferences).save(argThat(p -> p.getFirmBranchId().equals(11L) && !p.isEnabled()));
    }

    @Test
    void aFinanceSessionStillListsTheBranchTheUserIsAnAgentIn() {
        signInToFirstOf(seat(10L, Role.FINANCE), seat(11L, Role.AGENT));

        assertThat(service.forCurrentUser().preferences())
                .isNotEmpty()
                .allMatch(p -> p.firmBranchId().equals(11L));
    }

    /** Gives the user these branch seats, with the session in the first of them. */
    private void signInToFirstOf(FirmMembership... seats) {
        when(memberships.findByUserIdAndRealEstateFirmIdOrderByIdAsc(OFFICER, FIRM)).thenReturn(List.of(seats));
        when(branches.findAllById(any())).thenAnswer(inv -> {
            List<FirmBranch> found = new ArrayList<>();
            for (Long id : inv.<Iterable<Long>>getArgument(0)) found.add(branches.findById(id).orElseThrow());
            return found;
        });
        UserPrincipal p = new UserPrincipal(OFFICER, "officer@firm.com", null, seats[0].getRole(), FIRM,
                seats[0].getFirmBranchId(), true);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(p, null, p.getAuthorities()));
    }

    private static FirmMembership seat(Long branchId, Role role) {
        FirmMembership m = new FirmMembership();
        m.setUserId(OFFICER);
        m.setRealEstateFirmId(FIRM);
        m.setFirmBranchId(branchId);
        m.setRole(role);
        return m;
    }
}
