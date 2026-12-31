package nz.amldock.user.vetting;

import nz.amldock.common.exception.ApiException;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.document.dto.UploadUrlResponse;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.email.EmailService;
import nz.amldock.firm.FirmPublicIds;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserService;
import nz.amldock.user.dto.UpdateUserRequest;
import nz.amldock.user.vetting.dto.SaveUserVettingRequest;
import nz.amldock.user.vetting.dto.UserVettingDocumentDto;
import nz.amldock.user.vetting.dto.UserVettingDto;
import nz.amldock.user.vetting.dto.VettingUploadUrlRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Staff vetting against the real schema. Needs the dev Postgres; storage is a mock. */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@ActiveProfiles("dev")
class UserVettingDbTest {

    @Autowired UserVettingService vetting;
    @Autowired UserService users;
    @Autowired NamedParameterJdbcTemplate jdbc;
    @MockitoBean FileStorageService storage;
    @MockitoBean EmailService email;

    final List<Long> firmIds = new ArrayList<>();
    final List<Long> userIds = new ArrayList<>();

    Long firm;
    Long branch;
    Long branch2;
    Long agent;
    Long agentSeat;
    UserPrincipal officer;

    @BeforeEach
    void setUp() {
        firm = firm();
        branch = branch(firm);
        branch2 = branch(firm);
        officer = officerOf(firm);
        agent = account(Role.AGENT, firm, branch);
        agentSeat = seat(agent, firm, branch, Role.AGENT);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(officer, null, List.of()));
        when(storage.promoteUpload(anyString())).thenReturn(OptionalLong.of(42));
        when(storage.presignIncomingUpload(anyString(), anyString(), anyLong(), any())).thenReturn("https://put");
        when(storage.presignDownload(anyString(), anyString(), any())).thenReturn("https://get");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        // A role change enrols the account in any AMLDOCK training the dev database holds.
        jdbc.update("DELETE FROM training_course_assignee WHERE user_id IN (:u)", Map.of("u", userIds));
        jdbc.update("DELETE FROM training_session_attendee WHERE user_id IN (:u)", Map.of("u", userIds));
        jdbc.update("DELETE FROM app_user WHERE id IN (:u)", Map.of("u", userIds));
        jdbc.update("DELETE FROM firm_branch WHERE real_estate_firm_id IN (:f)", Map.of("f", firmIds));
        jdbc.update("DELETE FROM real_estate_firm WHERE id IN (:f)", Map.of("f", firmIds));
    }

    @Test
    void someoneNeverVettedReadsAsEmptyAndReadingWritesNothing() {
        assertThat(read(officer)).isEqualTo(UserVettingDto.empty());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM user_vetting WHERE app_user_id = :u",
                Map.of("u", agent), Long.class)).isZero();
    }

    @Test
    void theChecklistAndNoteAreKept() {
        UserVettingDto saved = save(officer, request(true, "  Credit check ", " Called both referees. ", 0));
        assertThat(saved.version()).isEqualTo(1);

        UserVettingDto read = read(officer);
        assertThat(read.criminalHistoryChecked()).isTrue();
        assertThat(read.metInPerson()).isFalse();
        assertThat(read.otherChecked()).isTrue();
        assertThat(read.otherDetails()).isEqualTo("Credit check");
        assertThat(read.notes()).isEqualTo("Called both referees.");
        assertThat(read.notesUpdatedByName()).isEqualTo("Vetting test");
        assertThat(read.notesUpdatedAt()).isNotNull();

        // Unticking Others drops what it said, even if the client still sends it.
        UserVettingDto cleared = save(officer, new SaveUserVettingRequest(true, false, false, false, false,
                false, false, "Credit check", null, saved.version()));
        assertThat(cleared.otherChecked()).isFalse();
        assertThat(cleared.otherDetails()).isNull();
        assertThat(cleared.notes()).isNull();
    }

    @Test
    void theTrailSaysTheNoteChangedButNotWhatItSays() {
        save(officer, request(true, null, "Very private remark", 0));
        List<String> summaries = jdbc.queryForList("SELECT summary FROM audit_log WHERE action = 'USER_VETTING_UPDATED'"
                + " AND entity_id = :u", Map.of("u", agent), String.class);
        assertThat(summaries).singleElement().asString()
                .contains("ticked Checked Criminal History", "note updated")
                .doesNotContain("private remark");
    }

    @Test
    void othersNeedsSaying() {
        assertThatThrownBy(() -> save(officer, new SaveUserVettingRequest(false, false, false, false, false,
                false, true, "  ", null, 0))).isInstanceOf(BadRequestException.class);
    }

    @Test
    void aSaveOverSomeoneElsesIsRefused() {
        save(officer, request(true, null, "First", 0));
        assertThatThrownBy(() -> save(officer, request(false, null, "Second", 0)))
                .isInstanceOf(ApiException.class).hasMessageContaining("Someone else has changed");
        assertThat(read(officer).notes()).isEqualTo("First");
    }

    @Test
    void everySeatInTheEntitySharesOneRecordAndARoleChangeKeepsIt() {
        Long secondSeat = seat(agent, firm, branch2, Role.AGENT);
        save(officer, request(true, null, "Vetted once", 0));
        assertThat(vetting.get(officer, agent, null, secondSeat).notes()).isEqualTo("Vetted once");

        // Up to firm level folds the other seat away.
        users.update(officer, agent, null, agentSeat,
                new UpdateUserRequest(null, null, Role.SENIOR_MANAGER, null, null, null));
        assertThat(vetting.get(officer, agent, null, null).notes()).isEqualTo("Vetted once");
    }

    @Test
    void anotherEntityNeitherSeesNorSharesIt() {
        save(officer, request(true, null, "Ours", 0));
        Long other = firm();
        UserPrincipal otherOfficer = officerOf(other);
        // Naming the first entity gets them nowhere: it is read for ROOT only.
        assertThatThrownBy(() -> vetting.get(otherOfficer, agent, firm, agentSeat))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> vetting.save(otherOfficer, agent, firm, agentSeat, request(false, null, null, 1)))
                .isInstanceOf(NotFoundException.class);

        // Someone in both has a separate record in each.
        Long auditor = account(Role.AUDIT, firm, branch);
        seat(auditor, firm, branch, Role.AUDIT);
        seat(auditor, other, branch(other), Role.AUDIT);
        vetting.save(officer, auditor, null, null, request(true, null, "Ours", 0));
        assertThat(vetting.get(otherOfficer, auditor, null, null)).isEqualTo(UserVettingDto.empty());
    }

    @Test
    void anOfficerMayKeepTheirOwn() {
        assertThat(vetting.save(officer, officer.id(), null, null, request(true, null, "Self", 0)).notes())
                .isEqualTo("Self");
    }

    @Test
    void aDocumentIsListedOnceConfirmedAndGoneOnceRemoved() {
        UploadUrlResponse up = vetting.presignUpload(officer, agent, null, agentSeat, pdf());
        assertThat(read(officer).documents()).isEmpty();
        // An upload is not an edit of the checklist, so it must not make an open dialog stale.
        assertThat(read(officer).version()).isZero();

        vetting.confirmUpload(officer, agent, null, agentSeat, up.documentId());
        assertThat(read(officer).documents()).singleElement().satisfies(d -> {
            assertThat(d.originalFilename()).isEqualTo("police check.pdf");
            assertThat(d.sizeBytes()).isEqualTo(42);
            assertThat(d.uploadedByName()).isEqualTo("Vetting test");
        });
        assertThat(vetting.presignDownload(officer, agent, null, agentSeat, up.documentId()).downloadUrl())
                .isEqualTo("https://get");

        vetting.deleteDocument(officer, agent, null, agentSeat, up.documentId());
        assertThat(read(officer).documents()).isEmpty();
        verify(storage).delete(up.s3Key());
    }

    @Test
    void aDocumentIsReachedOnlyThroughThePersonItIsAbout() {
        Long doc = attach();
        assertThatThrownBy(() -> vetting.presignDownload(officer, officer.id(), null, null, doc))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> vetting.deleteDocument(officer, officer.id(), null, null, doc))
                .isInstanceOf(NotFoundException.class);
        verify(storage, never()).delete(anyString());
    }

    @Test
    void anOversizedFileIsRefused() {
        assertThatThrownBy(() -> vetting.presignUpload(officer, agent, null, agentSeat,
                new VettingUploadUrlRequest("big.zip", "application/zip", 1L << 40)))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void aDeactivatedEntityIsReadOnly() {
        Long doc = attach();
        jdbc.update("UPDATE real_estate_firm SET is_active = false, deactivated_at = now() WHERE id = :f",
                Map.of("f", firm));
        UserPrincipal root = new UserPrincipal(1L, "root@test.invalid", null, Role.ROOT, null, null, true);

        assertThat(vetting.get(root, agent, firm, agentSeat).documents()).extracting(UserVettingDocumentDto::id)
                .containsExactly(doc);
        assertThatThrownBy(() -> vetting.save(root, agent, firm, agentSeat, request(true, null, null, 0)))
                .hasMessageContaining("read-only");
        assertThatThrownBy(() -> vetting.presignUpload(root, agent, firm, agentSeat, pdf()))
                .hasMessageContaining("read-only");
        assertThatThrownBy(() -> vetting.deleteDocument(root, agent, firm, agentSeat, doc))
                .hasMessageContaining("read-only");
    }

    @Test
    void deletingTheAccountTakesItsStoredFiles() {
        attach();
        String key = jdbc.queryForObject("SELECT d.s3_key FROM user_vetting_document d JOIN user_vetting v"
                + " ON v.id = d.user_vetting_id WHERE v.app_user_id = :u", Map.of("u", agent), String.class);
        users.delete(officer, agent, null, agentSeat);
        verify(storage).delete(key);
    }

    /* ---------- helpers ---------- */

    private UserVettingDto read(UserPrincipal actor) {
        return vetting.get(actor, agent, null, agentSeat);
    }

    private UserVettingDto save(UserPrincipal actor, SaveUserVettingRequest req) {
        return vetting.save(actor, agent, null, agentSeat, req);
    }

    private static SaveUserVettingRequest request(boolean criminal, String other, String notes, long version) {
        return new SaveUserVettingRequest(criminal, false, false, false, false, false,
                other != null, other, notes, version);
    }

    private static VettingUploadUrlRequest pdf() {
        return new VettingUploadUrlRequest("police check.pdf", "application/pdf", 10);
    }

    private Long attach() {
        Long id = vetting.presignUpload(officer, agent, null, agentSeat, pdf()).documentId();
        vetting.confirmUpload(officer, agent, null, agentSeat, id);
        return id;
    }

    private Long firm() {
        Long id = insert("INSERT INTO real_estate_firm (name, country, public_id) VALUES (:n, 'NZ', :p) RETURNING id",
                Map.of("n", "Vetting test " + UUID.randomUUID(), "p", FirmPublicIds.newId()));
        firmIds.add(id);
        return id;
    }

    private Long branch(Long firmId) {
        return insert("INSERT INTO firm_branch (real_estate_firm_id, name, public_id) VALUES (:f, :n, :p) RETURNING id",
                Map.of("f", firmId, "n", "Branch " + UUID.randomUUID(), "p", FirmPublicIds.newId()));
    }

    private UserPrincipal officerOf(Long firmId) {
        Long id = account(Role.AML_COMPLIANCE_OFFICER, firmId, null);
        seat(id, firmId, null, Role.AML_COMPLIANCE_OFFICER);
        return new UserPrincipal(id, "officer@test.invalid", null, Role.AML_COMPLIANCE_OFFICER, firmId, null, true);
    }

    private Long account(Role role, Long firmId, Long branchId) {
        Map<String, Object> p = new HashMap<>();
        p.put("e", "vet-" + UUID.randomUUID() + "@test.invalid");
        p.put("r", role.name());
        p.put("f", firmId);
        p.put("b", branchId);
        Long id = insert("INSERT INTO app_user (email, full_name, role, real_estate_firm_id, firm_branch_id)"
                + " VALUES (:e, 'Vetting test', :r, :f, :b) RETURNING id", p);
        userIds.add(id);
        return id;
    }

    private Long seat(Long userId, Long firmId, Long branchId, Role role) {
        Map<String, Object> p = new HashMap<>();
        p.put("u", userId);
        p.put("f", firmId);
        p.put("b", branchId);
        p.put("r", role.name());
        return insert("INSERT INTO firm_membership (app_user_id, real_estate_firm_id, firm_branch_id, role, is_active)"
                + " VALUES (:u, :f, :b, :r, true) RETURNING id", p);
    }

    private Long insert(String sql, Map<String, ?> params) {
        return jdbc.queryForObject(sql, params, Long.class);
    }
}
