package nz.amldock.issue;

import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.common.exception.ApiException;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.ratelimit.SupportRequestLimit;
import nz.amldock.email.EmailMessage;
import nz.amldock.email.EmailService;
import nz.amldock.email.PlatformIssueEmail;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.firm.RealEstateFirm;
import nz.amldock.firm.RealEstateFirmRepository;
import nz.amldock.issue.dto.PlatformIssueDto;
import nz.amldock.user.Role;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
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
import static org.mockito.Mockito.when;

/** Issues reported by anyone, emailed to every ROOT and acknowledged to the reporter. */
@ExtendWith(MockitoExtension.class)
class PlatformIssueServiceTest {

    static final Long FIRM_ID = 100L;
    static final Long BRANCH_ID = 200L;

    @Mock PlatformIssueRepository issues;
    @Mock RealEstateFirmRepository firms;
    @Mock FirmBranchRepository branches;
    @Mock UserRepository users;
    @Mock EmailService email;
    @Mock AuditService audit;

    PlatformIssueService service;

    @BeforeEach
    void setUp() {
        service = new PlatformIssueService(issues, firms, branches, users, email,
                new PlatformIssueEmail("https://app.amldock.nz"), audit, new SupportRequestLimit(5));

        RealEstateFirm firm = new RealEstateFirm();
        ReflectionTestUtils.setField(firm, "id", FIRM_ID);
        firm.setName("Harbour Realty");
        lenient().when(firms.findById(FIRM_ID)).thenReturn(Optional.of(firm));

        FirmBranch branch = new FirmBranch();
        ReflectionTestUtils.setField(branch, "id", BRANCH_ID);
        ReflectionTestUtils.setField(branch, "name", "Ponsonby");
        lenient().when(branches.findById(BRANCH_ID)).thenReturn(Optional.of(branch));

        User agent = new User();
        ReflectionTestUtils.setField(agent, "id", 7L);
        ReflectionTestUtils.setField(agent, "fullName", "Aaron Agent");
        lenient().when(users.findByIdForUpdate(7L)).thenReturn(Optional.of(agent));
        lenient().when(issues.save(any())).thenAnswer(inv -> {
            PlatformIssue i = inv.getArgument(0);
            ReflectionTestUtils.setField(i, "id", 900L);
            return i;
        });
        lenient().when(email.send(any())).thenReturn(CompletableFuture.completedFuture(true));

        actAs(Role.AGENT, 7L, FIRM_ID, BRANCH_ID);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void actAs(Role role, Long id, Long firmId, Long branchId) {
        var p = new UserPrincipal(id, "agent@harbour.nz", null, role, firmId, branchId, true);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(p, null, p.getAuthorities()));
    }

    private static User root(String address) {
        User u = new User();
        ReflectionTestUtils.setField(u, "email", address);
        return u;
    }

    @Test
    void savesTheReportersSnapshotAndEmailsEveryRootAndTheReporter() {
        when(users.findByRoleAndActiveTrue(Role.ROOT)).thenReturn(List.of(root("a@amldock.nz"), root("b@amldock.nz")));

        PlatformIssueDto dto = service.raise("  The PDF export hangs.\nEvery time.  ", "/reporting/management-reports");

        ArgumentCaptor<PlatformIssue> saved = ArgumentCaptor.forClass(PlatformIssue.class);
        verify(issues).save(saved.capture());
        PlatformIssue i = saved.getValue();
        assertThat(i.getDescription()).isEqualTo("The PDF export hangs.\nEvery time.");
        assertThat(i.getRaisedByName()).isEqualTo("Aaron Agent");
        assertThat(i.getRaisedByEmail()).isEqualTo("agent@harbour.nz");
        assertThat(i.getRaisedByRole()).isEqualTo(Role.AGENT);
        assertThat(i.getRealEstateFirmId()).isEqualTo(FIRM_ID);
        assertThat(i.getFirmBranchId()).isEqualTo(BRANCH_ID);
        assertThat(i.getPagePath()).isEqualTo("/reporting/management-reports");
        assertThat(dto.realEstateFirmName()).isEqualTo("Harbour Realty");
        assertThat(dto.firmBranchName()).isEqualTo("Ponsonby");
        verify(audit).record(eq(AuditAction.PLATFORM_ISSUE_RAISED), eq("PlatformIssue"), eq(900L), anyString());

        ArgumentCaptor<EmailMessage> sent = ArgumentCaptor.forClass(EmailMessage.class);
        verify(email, times(3)).send(sent.capture());
        List<EmailMessage> all = sent.getAllValues();
        assertThat(all).extracting(EmailMessage::to)
                .containsExactly("a@amldock.nz", "b@amldock.nz", "agent@harbour.nz");

        EmailMessage toAdmin = all.get(0);
        assertThat(toAdmin.subject()).isEqualTo("Issue #900 reported by Aaron Agent (Harbour Realty)");
        assertThat(toAdmin.replyTo()).isEqualTo("agent@harbour.nz");
        assertThat(toAdmin.textBody()).contains("Agent", "Harbour Realty, Ponsonby",
                "/reporting/management-reports", "The PDF export hangs.", "/platform-console/issues");

        EmailMessage ack = all.get(2);
        assertThat(ack.subject()).isEqualTo("We've received your issue report (#900)");
        assertThat(ack.textBody()).contains("Hi Aaron", "The PDF export hangs.");
    }

    @Test
    void aReporterWithNoEntityIsFine() {
        actAs(Role.ROOT, 7L, null, null);
        when(users.findByRoleAndActiveTrue(Role.ROOT)).thenReturn(List.of());

        PlatformIssueDto dto = service.raise("Console overview is slow", null);

        assertThat(dto.realEstateFirmName()).isNull();
        assertThat(dto.pagePath()).isNull();
        verify(email, times(1)).send(any());   // the acknowledgement only
    }

    @Test
    void descriptionIsHtmlEscapedInBothEmails() {
        when(users.findByRoleAndActiveTrue(Role.ROOT)).thenReturn(List.of(root("a@amldock.nz")));

        service.raise("<script>alert(1)</script>", "/x");

        ArgumentCaptor<EmailMessage> sent = ArgumentCaptor.forClass(EmailMessage.class);
        verify(email, times(2)).send(sent.capture());
        assertThat(sent.getAllValues()).allSatisfy(m ->
                assertThat(m.htmlBody()).doesNotContain("<script>").contains("&lt;script&gt;"));
    }

    @Test
    void aBlankOrTooLongDescriptionIsRefused() {
        assertThatThrownBy(() -> service.raise("   ", "/x")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.raise("ab", "/x")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.raise("x".repeat(4001), "/x")).isInstanceOf(BadRequestException.class);
        verify(issues, never()).save(any());
        verify(email, never()).send(any());
    }

    @Test
    void theLastOneWithinTheHourlyLimitIsAccepted() {
        when(issues.countByRaisedByUserIdAndCreatedAtAfter(eq(7L), any(Instant.class))).thenReturn(4L);

        service.raise("Export hangs", "/x");

        verify(issues).save(any());
    }

    @Test
    void pastTheHourlyLimitNothingIsSavedAuditedOrEmailed() {
        when(issues.countByRaisedByUserIdAndCreatedAtAfter(eq(7L), any(Instant.class))).thenReturn(5L);

        assertThatThrownBy(() -> service.raise("Export hangs", "/x"))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS))
                .hasMessage("You've sent 5 in the last hour. Try again later.");

        verify(issues, never()).save(any());
        verifyNoInteractions(audit, email);
    }

    @Test
    void resolveMarksItResolvedOnce() {
        actAs(Role.ROOT, 1L, null, null);
        PlatformIssue i = new PlatformIssue();
        ReflectionTestUtils.setField(i, "id", 900L);
        i.setRaisedByEmail("agent@harbour.nz");
        when(issues.findById(900L)).thenReturn(Optional.of(i));

        service.resolve(900L);
        service.resolve(900L);

        assertThat(i.getStatus()).isEqualTo(PlatformIssueStatus.RESOLVED);
        assertThat(i.getResolvedByUserId()).isEqualTo(1L);
        assertThat(i.getResolvedAt()).isNotNull();
        verify(audit, times(1)).record(eq(AuditAction.PLATFORM_ISSUE_RESOLVED), anyString(), anyLong(), anyString());
    }
}
