package nz.amldock.document.uploadlink;

import nz.amldock.client.dto.ClientInput;
import nz.amldock.common.exception.ApiException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.deal.DealRepository;
import nz.amldock.deal.DealService;
import nz.amldock.deal.DealStatus;
import nz.amldock.deal.TransactionType;
import nz.amldock.deal.dto.CreateDealRequest;
import nz.amldock.deal.version.DealVersionService;
import nz.amldock.document.DocumentService;
import nz.amldock.document.DocumentType;
import nz.amldock.document.dto.DocumentDto;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.document.uploadlink.dto.GuestReceiptDto;
import nz.amldock.document.uploadlink.dto.GuestUploadDto;
import nz.amldock.document.uploadlink.dto.GuestUploadRequest;
import nz.amldock.document.uploadlink.dto.UploadLinkDto;
import nz.amldock.email.EmailMessage;
import nz.amldock.email.EmailService;
import nz.amldock.firm.FirmPublicIds;
import nz.amldock.property.dto.PropertyInput;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A customer upload link's whole life against a real database, with the file store and mail mocked. */
@SpringBootTest(properties = {
        "JWT_SECRET=test-only-secret-test-only-secret-0123456789",
        "amldock.mail.app-base-url=https://amldock.test/",
        "amldock.upload-links.links-per-user-per-day=4",
        "amldock.upload-links.max-attempts=13",
})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class UploadLinkDbTest {

    private static final byte[] PDF = "%PDF-1.7".getBytes(StandardCharsets.ISO_8859_1);

    @Autowired UploadLinkService links;
    @Autowired GuestUploadService guest;
    @Autowired DealService deals;
    @Autowired DealRepository dealRows;
    @Autowired DealVersionService versions;
    @Autowired DocumentService documents;
    @Autowired NamedParameterJdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @MockitoBean FileStorageService storage;
    @MockitoBean EmailService email;

    Long firm;
    Long deal;

    @BeforeEach
    void setUp() {
        reset(storage, email);
        when(storage.presignIncomingUpload(anyString(), anyString(), anyLong(), any())).thenReturn("https://s3.test/put");
        when(storage.promoteUpload(anyString())).thenReturn(OptionalLong.of(8));
        when(storage.readHead(anyString(), anyInt())).thenReturn(PDF);
        mailWorks(true);
        firm = newFirm();
        signIn(firm, Role.AML_COMPLIANCE_OFFICER);
        deal = newDeal();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        jdbc.getJdbcTemplate().queryForList("SELECT id FROM real_estate_firm WHERE name LIKE 'Upload link test %'", Long.class)
                .forEach(this::deleteFirm);
    }

    // --- The staff side ---

    @Test
    void aLinkIsShownAgainButNeverStored() {
        UploadLinkDto made = links.create(deal).link();
        assertThat(made.status()).isEqualTo(UploadLinkStatus.WORKING);
        assertThat(made.url()).matches("https://amldock\\.test/upload#[A-Za-z0-9_-]{43}");
        assertThat(made.maxFiles()).isEqualTo(10);
        assertThat(made.expiresAt()).isBetween(java.time.Instant.now().plusSeconds(21_500), java.time.Instant.now().plusSeconds(21_601));
        assertThat(links.view(deal).link().url()).isEqualTo(made.url());

        assertThat(jdbc.queryForMap("SELECT * FROM deal_upload_link WHERE id = :l", Map.of("l", made.id())).values())
                .noneMatch(v -> String.valueOf(v).contains(token(made)));
        assertThat(audits()).containsExactly("UPLOAD_LINK_CREATED");
        assertThat(jdbc.queryForList("SELECT summary FROM audit_log WHERE entity_type = 'Deal' AND entity_id = :d",
                Map.of("d", deal), String.class)).noneMatch(s -> s.contains(token(made)));
    }

    @Test
    void oneWorksAtATimeAndANewOneFollowsAUsedUpOne() {
        UploadLinkDto first = links.create(deal).link();
        assertThatThrownBy(() -> links.create(deal)).hasMessageContaining("already has a working upload link");

        links.stop(deal, first.id());
        assertThat(links.view(deal).link().status()).isEqualTo(UploadLinkStatus.STOPPED);
        assertThat(links.view(deal).link().url()).isNull();

        UploadLinkDto second = links.create(deal).link();
        assertThat(second.url()).isNotEqualTo(first.url());
        expire(second, "1 minute");
        assertThat(links.view(deal).link().status()).isEqualTo(UploadLinkStatus.EXPIRED);

        UploadLinkDto third = links.create(deal).link();
        jdbc.update("UPDATE deal_upload_link SET received_count = max_files WHERE id = :l", Map.of("l", third.id()));
        assertThat(links.view(deal).link().status()).isEqualTo(UploadLinkStatus.FULL);

        UploadLinkDto fourth = links.create(deal).link();
        assertThat(fourth.status()).isEqualTo(UploadLinkStatus.WORKING);
        // Replaced after they were used up, which is not the same as stopped.
        assertThat(guest.view(token(second)).status()).isEqualTo(UploadLinkStatus.EXPIRED);
        assertThat(guest.view(token(third)).status()).isEqualTo(UploadLinkStatus.FULL);

        links.stop(deal, fourth.id());
        assertThatThrownBy(() -> links.create(deal)).hasMessageContaining("4 upload links in the last 24 hours");
    }

    @Test
    void twoPeopleCreatingAtOnceMakeOneLink() throws Exception {
        AtomicInteger refused = new AtomicInteger();
        together(2, () -> {
            try {
                links.create(deal);
            } catch (ApiException e) {
                assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                refused.incrementAndGet();
            }
        });
        assertThat(refused).hasValue(1);
    }

    @Test
    void onlyThoseWhoMayAddDocumentsSeeOrMakeALink() {
        UploadLinkDto made = links.create(deal).link();
        var owner = SecurityContextHolder.getContext().getAuthentication();

        {
            signIn(null, Role.ROOT);
            assertThat(links.view(deal).canCreate()).isFalse();
            assertThat(links.view(deal).link().status()).isEqualTo(UploadLinkStatus.WORKING);
            assertThat(links.view(deal).link().url()).isNull();
            assertThatThrownBy(() -> links.create(deal)).isInstanceOf(ForbiddenException.class);
            assertThatThrownBy(() -> links.stop(deal, made.id())).isInstanceOf(ForbiddenException.class);
            assertThatThrownBy(() -> links.email(deal, made.id(), "a@test.invalid")).isInstanceOf(ForbiddenException.class);
        }
        signIn(newFirm(), Role.AML_COMPLIANCE_OFFICER);
        assertThatThrownBy(() -> links.view(deal)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> links.create(deal)).isInstanceOf(ForbiddenException.class);

        // A link is only reachable through its own deal.
        SecurityContextHolder.getContext().setAuthentication(owner);
        Long other = newDeal();
        assertThatThrownBy(() -> links.stop(other, made.id())).isInstanceOf(NotFoundException.class);

        setStatus("VERIFIED");
        assertThat(links.view(deal).canCreate()).isFalse();
        assertThat(links.view(deal).link().url()).isNull();
        assertThatThrownBy(() -> links.create(deal)).hasMessageContaining("cannot be added");
    }

    // --- The customer's side ---

    @Test
    void aFileLandsOnTheDealAsOtherAndSaysWhereItCameFrom() {
        UploadLinkDto link = links.create(deal).link();
        GuestReceiptDto receipt = send(token(link), "../Jane's passport.pdf");
        assertThat(receipt).isEqualTo(new GuestReceiptDto(1, 10));

        List<DocumentDto> onDeal = documents.listForDeal(deal);
        assertThat(onDeal).singleElement().satisfies(d -> {
            assertThat(d.originalFilename()).isEqualTo("Jane's passport.pdf");
            assertThat(d.documentType()).isEqualTo(DocumentType.OTHER);
            assertThat(d.contentType()).isEqualTo("application/pdf");
            assertThat(d.receivedByLink()).isTrue();
            assertThat(d.uploadedByName()).isEqualTo("Upload link test");
            assertThat(d.beneficialOwnerId()).isNull();
        });
        assertThat(links.view(deal).link().received()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action = 'DOCUMENT_RECEIVED' AND entity_id = :d"
                + " AND actor_user_id IS NOT NULL", Map.of("d", onDeal.getFirst().id()), Long.class)).isEqualTo(1);

        // Signed off, the version still says so.
        var row = dealRows.findById(deal).orElseThrow();
        row.setStatus(DealStatus.VERIFIED);
        versions.snapshotIfVerified(row, (UserPrincipal) SecurityContextHolder.getContext().getAuthentication()
                .getPrincipal(), "Verified", DealStatus.REVIEW);
        assertThat(jdbc.queryForObject("SELECT upload_link_id FROM deal_version_document WHERE source_document_id = :d",
                Map.of("d", onDeal.getFirst().id()), Long.class)).isEqualTo(link.id());
    }

    @Test
    void confirmingTwiceCountsOnceAndDeletingGivesNothingBack() {
        String token = token(links.create(deal).link());
        GuestUploadDto file = guest.start(token, pdf("a.pdf"));
        assertThat(guest.confirm(token, file.fileId()).received()).isEqualTo(1);
        assertThat(guest.confirm(token, file.fileId()).received()).isEqualTo(1);
        documents.delete(file.fileId());
        assertThat(guest.view(token).received()).isEqualTo(1);
        assertThatThrownBy(() -> guest.confirm(token, file.fileId())).isInstanceOf(NotFoundException.class);
    }

    @Test
    void theEleventhFileIsRefused() {
        String token = token(links.create(deal).link());
        for (int i = 1; i <= 9; i++) assertThat(send(token, i + ".pdf").received()).isEqualTo(i);

        // One place left: whoever started first holds it.
        GuestUploadDto last = guest.start(token, pdf("10.pdf"));
        assertThatThrownBy(() -> guest.start(token, pdf("11.pdf"))).hasMessageContaining("still being sent");
        // Never finished, it gives the place up, but the two cannot then both land.
        jdbc.update("UPDATE document SET created_at = now() - interval '6 minutes' WHERE id = :d", Map.of("d", last.fileId()));
        GuestUploadDto instead = guest.start(token, pdf("11.pdf"));
        assertThat(guest.confirm(token, instead.fileId()).received()).isEqualTo(10);

        assertGone(() -> guest.confirm(token, last.fileId()), "all 10 files");
        assertGone(() -> guest.start(token, pdf("12.pdf")), "all 10 files");
        assertThat(guest.view(token).status()).isEqualTo(UploadLinkStatus.FULL);
        assertThat(documents.listForDeal(deal)).hasSize(10);
    }

    @Test
    void parallelConfirmsCannotPassTheLimit() throws Exception {
        UploadLinkDto link = links.create(deal).link();
        String token = token(link);
        List<Long> started = new ArrayList<>();
        for (int i = 0; i < 6; i++) started.add(guest.start(token, pdf(i + ".pdf")).fileId());
        jdbc.update("UPDATE deal_upload_link SET received_count = 7 WHERE id = :l", Map.of("l", link.id()));

        AtomicInteger next = new AtomicInteger();
        AtomicInteger refused = new AtomicInteger();
        together(6, () -> {
            try {
                guest.confirm(token, started.get(next.getAndIncrement()));
            } catch (ApiException e) {
                refused.incrementAndGet();
            }
        });
        assertThat(refused).hasValue(3);
        assertThat(links.view(deal).link().received()).isEqualTo(10);
        assertThat(documents.listForDeal(deal)).hasSize(3);
    }

    @Test
    void unfinishedUploadsRunOutToo() {
        String token = token(links.create(deal).link());
        for (int i = 0; i < 13; i++) {
            guest.start(token, pdf(i + ".pdf"));
            jdbc.update("UPDATE document SET created_at = now() - interval '6 minutes' WHERE deal_id = :d", Map.of("d", deal));
        }
        assertThatThrownBy(() -> guest.start(token, pdf("more.pdf"))).hasMessageContaining("too many times");
    }

    @Test
    void aFileThatIsNotWhatItSaysIsDeleted() {
        String token = token(links.create(deal).link());
        assertThatThrownBy(() -> guest.start(token, pdf("run.exe"))).hasMessageContaining("can't be uploaded");
        assertThatThrownBy(() -> guest.start(token, new GuestUploadRequest("big.pdf", 26_214_401)))
                .hasMessageContaining("25 MB");

        GuestUploadDto renamed = guest.start(token, pdf("run.pdf"));
        when(storage.readHead(anyString(), anyInt())).thenReturn(new byte[]{'M', 'Z', 0, 0});
        assertThatThrownBy(() -> guest.confirm(token, renamed.fileId())).hasMessageContaining("isn't the type its name says");
        verify(storage).delete(anyString());
        assertThat(documents.listForDeal(deal)).isEmpty();
        assertThat(guest.view(token).received()).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM document WHERE id = :d", Map.of("d", renamed.fileId()),
                String.class)).isEqualTo("DELETED");
    }

    @Test
    void aFileOnItsWayAtExpiryMayFinishButNotAfterAStop() {
        UploadLinkDto link = links.create(deal).link();
        String token = token(link);
        Long onItsWay = guest.start(token, pdf("a.pdf")).fileId();
        Long late = guest.start(token, pdf("b.pdf")).fileId();
        expire(link, "1 minute");
        assertGone(() -> guest.start(token, pdf("c.pdf")), "expired");
        assertThat(guest.confirm(token, onItsWay).received()).isEqualTo(1);
        expire(link, "11 minutes");
        assertGone(() -> guest.confirm(token, late), "expired");

        UploadLinkDto next = links.create(deal).link();
        Long stopped = guest.start(token(next), pdf("d.pdf")).fileId();
        links.stop(deal, next.id());
        assertGone(() -> guest.confirm(token(next), stopped), "no longer in use");
        assertGone(() -> guest.start(token(next), pdf("e.pdf")), "no longer in use");
    }

    @Test
    void theLinkStopsWithItsDealItsBranchOrItsFirm() {
        String token = token(links.create(deal).link());
        Long started = guest.start(token, pdf("a.pdf")).fileId();
        List<String[]> closings = List.of(
                new String[]{"UPDATE deal SET status = 'VERIFIED' WHERE id = :d", "UPDATE deal SET status = 'REVIEW' WHERE id = :d"},
                new String[]{"UPDATE firm_branch SET is_active = false WHERE real_estate_firm_id = :f",
                        "UPDATE firm_branch SET is_active = true WHERE real_estate_firm_id = :f"},
                new String[]{"UPDATE real_estate_firm SET is_active = false WHERE id = :f",
                        "UPDATE real_estate_firm SET is_active = true WHERE id = :f"});
        for (String[] c : closings) {
            jdbc.update(c[0], Map.of("d", deal, "f", firm));
            assertThat(guest.view(token).status()).isEqualTo(UploadLinkStatus.STOPPED);
            assertThat(guest.view(token).firmName()).isNull();
            assertGone(() -> guest.start(token, pdf("b.pdf")), "no longer in use");
            assertGone(() -> guest.confirm(token, started), "no longer in use");
            jdbc.update(c[1], Map.of("d", deal, "f", firm));
        }
        verify(storage, never()).promoteUpload(anyString());
        assertThat(guest.confirm(token, started).received()).isEqualTo(1);
    }

    @Test
    void aLinkReachesOnlyItsOwnFiles() {
        String mine = token(links.create(deal).link());
        Long other = newDeal();
        String theirs = token(links.create(other).link());
        Long theirFile = guest.start(theirs, pdf("theirs.pdf")).fileId();
        assertThatThrownBy(() -> guest.confirm(mine, theirFile)).isInstanceOf(NotFoundException.class);
        guest.confirm(theirs, theirFile);
        assertThatThrownBy(() -> guest.confirm(mine, theirFile)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void theWebEndpointsNeedTheLinkAndNothingElse() throws Exception {
        String token = token(links.create(deal).link());
        SecurityContextHolder.clearContext();
        String at = "/api/public/upload-link";

        mvc.perform(get(at).header("Authorization", "UploadLink " + token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WORKING"))
                .andExpect(jsonPath("$.requestedBy").value("Upload link test"))
                .andExpect(jsonPath("$.length()").value(8));
        mvc.perform(get(at)).andExpect(status().isNotFound());
        mvc.perform(get(at).header("Authorization", "UploadLink " + "A".repeat(43))).andExpect(status().isNotFound());
        mvc.perform(get(at).header("Authorization", "Bearer " + token)).andExpect(status().isNotFound());
        mvc.perform(get(at).param("token", token)).andExpect(status().isNotFound());

        mvc.perform(post(at + "/files").header("Authorization", "UploadLink " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"filename\":\"a.pdf\",\"sizeBytes\":8}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.requiredContentType").value("application/pdf"));
        mvc.perform(post(at + "/files").header("Authorization", "UploadLink " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"filename\":\"a.pdf\",\"sizeBytes\":0}"))
                .andExpect(status().isBadRequest());

        // It opens nothing else.
        mvc.perform(get("/api/documents").header("Authorization", "UploadLink " + token)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/deals/abc/upload-link").header("Authorization", "UploadLink " + token))
                .andExpect(status().isUnauthorized());
    }

    // --- Emailing ---

    @Test
    void aLinkIsEmailedOnceAndAgainOnlyIfThatFailed() {
        UploadLinkDto link = links.create(deal).link();
        mailWorks(false);
        assertThatThrownBy(() -> links.email(deal, link.id(), "jane@test.invalid")).hasMessageContaining("Could not send");
        assertThat(links.view(deal).link().emailedAt()).isNull();

        mailWorks(true);
        UploadLinkDto sent = links.email(deal, link.id(), "jane@test.invalid").link();
        assertThat(sent.emailedTo()).isEqualTo("jane@test.invalid");
        ArgumentCaptor<EmailMessage> message = ArgumentCaptor.forClass(EmailMessage.class);
        verify(email, times(2)).send(message.capture());
        assertThat(message.getValue().textBody()).contains(link.url(), "Upload link test").doesNotContain("Queen St");
        assertThatThrownBy(() -> links.email(deal, link.id(), "other@test.invalid"))
                .hasMessageContaining("already been emailed to jane@test.invalid");
        assertThat(audits()).containsExactly("UPLOAD_LINK_CREATED", "UPLOAD_LINK_EMAILED");

        links.stop(deal, link.id());
        assertThatThrownBy(() -> links.email(deal, link.id(), "jane@test.invalid")).hasMessageContaining("no longer works");
    }

    // --- Deleting what a link hangs off ---

    @Test
    void dealsAndPeopleWithLinksCanBeDeleted() {
        String token = token(links.create(deal).link());
        send(token, "a.pdf");
        deals.delete(deal);
        assertThatThrownBy(() -> guest.view(token)).isInstanceOf(NotFoundException.class);

        deal = newDeal();
        var maker = (UserPrincipal) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        signIn(firm, Role.SENIOR_MANAGER);
        var second = (UserPrincipal) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        assertThat(second.id()).isNotEqualTo(maker.id());
        links.create(deal);
        jdbc.update("DELETE FROM app_user WHERE id = :u", Map.of("u", second.id()));
        assertThat(links.view(deal).link()).isNull();
    }

    // --- Helpers ---

    private static String token(UploadLinkDto link) {
        return link.url().substring(link.url().indexOf('#') + 1);
    }

    private static GuestUploadRequest pdf(String name) {
        return new GuestUploadRequest(name, 8);
    }

    private GuestReceiptDto send(String token, String name) {
        return guest.confirm(token, guest.start(token, pdf(name)).fileId());
    }

    private static void assertGone(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String says) {
        assertThatThrownBy(call).isInstanceOf(ApiException.class).hasMessageContaining(says)
                .extracting(e -> ((ApiException) e).getStatus()).isEqualTo(HttpStatus.GONE);
    }

    private void expire(UploadLinkDto link, String ago) {
        jdbc.update("UPDATE deal_upload_link SET expires_at = now() - CAST(:ago AS interval) WHERE id = :l",
                Map.of("ago", ago, "l", link.id()));
    }

    /** Runs it on several threads at once, each signed in as the caller. */
    private static void together(int threads, Runnable work) throws InterruptedException {
        var signedIn = SecurityContextHolder.getContext().getAuthentication();
        List<Thread> running = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            running.add(Thread.ofPlatform().start(() -> {
                var context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(signedIn);
                SecurityContextHolder.setContext(context);
                work.run();
            }));
        }
        for (Thread t : running) t.join();
    }

    private void mailWorks(boolean works) {
        when(email.send(any())).thenReturn(CompletableFuture.completedFuture(works));
    }

    private void setStatus(String status) {
        jdbc.update("UPDATE deal SET status = :s WHERE id = :d", Map.of("s", status, "d", deal));
    }

    private List<String> audits() {
        return jdbc.queryForList("SELECT action FROM audit_log WHERE entity_type = 'Deal' AND entity_id = :d"
                + " AND action LIKE 'UPLOAD_LINK%' ORDER BY id", Map.of("d", deal), String.class);
    }

    private Long newFirm() {
        Long id = jdbc.queryForObject("INSERT INTO real_estate_firm (name, country, public_id) VALUES (:n, 'NZ', :p) RETURNING id",
                Map.of("n", "Upload link test " + UUID.randomUUID(), "p", FirmPublicIds.newId()), Long.class);
        jdbc.update("INSERT INTO firm_branch (real_estate_firm_id, name, public_id) VALUES (:f, 'Ponsonby', :p)",
                Map.of("f", id, "p", FirmPublicIds.newId()));
        return id;
    }

    private void signIn(Long firmId, Role role) {
        String address = "uplink-" + UUID.randomUUID() + "@test.invalid";
        Map<String, Object> p = new HashMap<>(Map.of("e", address, "r", role.name()));
        p.put("f", firmId);
        Long id = jdbc.queryForObject("INSERT INTO app_user (email, full_name, role, real_estate_firm_id)"
                + " VALUES (:e, 'Upload link test', :r, :f) RETURNING id", p, Long.class);
        if (firmId != null) {
            jdbc.update("INSERT INTO firm_membership (app_user_id, real_estate_firm_id, role, is_active)"
                    + " VALUES (:u, :f, :r, true)", Map.of("u", id, "f", firmId, "r", role.name()));
        }
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new UserPrincipal(id, address, null, role, firmId, null, true), null,
                List.of(new SimpleGrantedAuthority("ROLE_" + role.name()))));
    }

    private Long newDeal() {
        Long branch = jdbc.queryForObject("SELECT id FROM firm_branch WHERE real_estate_firm_id = :f",
                Map.of("f", firm), Long.class);
        Long id = deals.create(new CreateDealRequest(
                branch, TransactionType.SALE, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null,
                new PropertyInput("12 Queen St", null, null, null, null, null, null, null, null, null, null),
                new ClientInput("Upload Client", null, null, null), null, null, null)).getId();
        jdbc.update("UPDATE deal SET status = 'REVIEW' WHERE id = :d", Map.of("d", id));
        return id;
    }

    private void deleteFirm(Long f) {
        Map<String, Object> p = Map.of("f", f);
        String ofFirm = "SELECT d.id FROM deal d JOIN firm_branch b ON b.id = d.firm_branch_id WHERE b.real_estate_firm_id = :f";
        List<Long> props = jdbc.queryForList("SELECT property_id FROM deal WHERE id IN (" + ofFirm + ")", p, Long.class);
        List<Long> clients = jdbc.queryForList("SELECT client_id FROM deal WHERE id IN (" + ofFirm + ")", p, Long.class);
        jdbc.update("DELETE FROM document WHERE deal_id IN (" + ofFirm + ")", p);
        jdbc.update("DELETE FROM deal WHERE id IN (" + ofFirm + ")", p);
        if (!props.isEmpty()) jdbc.update("DELETE FROM property WHERE id IN (:ids)", Map.of("ids", props));
        if (!clients.isEmpty()) jdbc.update("DELETE FROM client WHERE id IN (:ids)", Map.of("ids", clients));
        jdbc.update("DELETE FROM firm_membership WHERE real_estate_firm_id = :f", p);
        jdbc.update("DELETE FROM app_user WHERE email LIKE 'uplink-%@test.invalid'", p);
        jdbc.update("DELETE FROM firm_branch WHERE real_estate_firm_id = :f", p);
        jdbc.update("DELETE FROM real_estate_firm WHERE id = :f", p);
    }
}
