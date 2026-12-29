package nz.amldock.notification;

import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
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

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** Audit finding 44: a request can be no longer than the user's own grid of branches and events. */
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
}
