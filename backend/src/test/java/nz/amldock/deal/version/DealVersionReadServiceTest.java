package nz.amldock.deal.version;

import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.deal.Deal;
import nz.amldock.deal.DealLifecycleService;
import nz.amldock.deal.DealRepository;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** Audit finding 37: a document taken from a past version leaves the same record as one from the live deal. */
@ExtendWith(MockitoExtension.class)
class DealVersionReadServiceTest {

    @Mock DealVersionRepository versions;
    @Mock DealVersionDocumentRepository versionDocuments;
    @Mock DealRepository deals;
    @Mock DealLifecycleService lifecycle;
    @Mock FirmBranchRepository branches;
    @Mock FileStorageService storage;
    @Mock AuditService audit;

    DealVersionReadService service;

    @BeforeEach
    void setUp() {
        service = new DealVersionReadService(versions, null, null, null, null, versionDocuments, null, null,
                deals, lifecycle, null, branches, null, null, storage, audit, 5);
        Deal deal = new Deal();
        ReflectionTestUtils.setField(deal, "id", 1L);
        deal.setPublicId("abcdefghjkmn");
        deal.setFirmBranchId(10L);
        lenient().when(deals.findById(1L)).thenReturn(Optional.of(deal));
        lenient().when(branches.findById(10L)).thenReturn(Optional.empty());
        DealVersion v = new DealVersion();
        ReflectionTestUtils.setField(v, "id", 70L);
        lenient().when(versions.findByDealIdAndVersionNo(1L, 2)).thenReturn(Optional.of(v));
        DealVersionDocument d = new DealVersionDocument();
        d.setS3Key("deals/1/passport.pdf");
        d.setOriginalFilename("passport.pdf");
        d.setContentType("application/pdf");
        lenient().when(versionDocuments.findByDealVersionIdAndSourceDocumentId(70L, 30L)).thenReturn(Optional.of(d));
        lenient().when(storage.presignDownload(any(), any(), any())).thenReturn("https://files.test/passport.pdf");
        UserPrincipal agent = new UserPrincipal(7L, "agent@firm.com", null, Role.AGENT, 1L, 10L, true);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(agent, null, agent.getAuthorities()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void aDownloadIsRecordedOnceNamingTheVersion() {
        assertThat(service.presignDownload(1L, 2, 30L).downloadUrl()).isEqualTo("https://files.test/passport.pdf");

        verify(audit).record(eq(AuditAction.DOCUMENT_DOWNLOADED), eq("Document"), eq(30L),
                eq("Download URL issued for passport.pdf from version 2 of deal abcdefghjkmn"));
        verifyNoMoreInteractions(audit);
    }

    @Test
    void aViewIsRecordedOnceNamingTheVersion() {
        when(storage.presignView(eq("deals/1/passport.pdf"), eq("passport.pdf"), eq("application/pdf"), any()))
                .thenReturn("https://files.test/view");
        assertThat(service.presignView(1L, 2, 30L).viewUrl()).isEqualTo("https://files.test/view");

        verify(audit).record(eq(AuditAction.DOCUMENT_VIEWED), eq("Document"), eq(30L),
                eq("View URL issued for passport.pdf from version 2 of deal abcdefghjkmn"));
        verifyNoMoreInteractions(audit);
    }

    @Test
    void nothingIsIssuedOrRecordedForSomeoneWhoMayNotReadTheDeal() {
        doThrow(new ForbiddenException("Not your deal")).when(lifecycle).assertCanRead(any(), any(), any());

        assertThatThrownBy(() -> service.presignDownload(1L, 2, 30L)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.presignView(1L, 2, 30L)).isInstanceOf(ForbiddenException.class);
        verifyNoInteractions(storage, audit);
    }

    @Test
    void norForADocumentTheVersionDoesNotHave() {
        assertThatThrownBy(() -> service.presignDownload(1L, 2, 31L)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.presignView(1L, 2, 31L)).isInstanceOf(NotFoundException.class);
        verifyNoInteractions(storage, audit);
    }
}
