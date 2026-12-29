package nz.amldock.training;

import nz.amldock.common.exception.BadRequestException;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.email.EmailService;
import nz.amldock.firm.FirmPublicIds;
import nz.amldock.training.dto.TrainingAttendeeDto;
import nz.amldock.training.dto.TrainingCourseDto;
import nz.amldock.training.dto.TrainingProviderDto;
import nz.amldock.training.dto.TrainingSessionDto;
import nz.amldock.training.dto.UpdateTrainingCourseRequest;
import nz.amldock.training.dto.UpdateTrainingSessionRequest;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Who sees whose training inside one entity, and what a refused roster gives away: an auditor
 * reads one branch's registers, and an account from outside the entity is never named. Needs the
 * dev Postgres; seeds its own entities and removes them afterwards.
 */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@ActiveProfiles("dev")
class TrainingBranchScopeDbTest {

    @Autowired TrainingCourseService courses;
    @Autowired TrainingSessionService sessions;
    @Autowired TrainingProviderService providers;
    @Autowired NamedParameterJdbcTemplate jdbc;
    @MockitoBean FileStorageService storage;
    @MockitoBean EmailService email;

    Long firm, otherFirm, branchA, branchB, otherBranch;
    Long officer, auditorA, agentA, agentB, leftAgent, outsider, root;
    Long providerA, providerB, sessionA, sessionB, courseA, courseB;

    @BeforeEach
    void seed() {
        firm = firm();
        otherFirm = firm();
        branchA = branch(firm);
        branchB = branch(firm);
        otherBranch = branch(otherFirm);
        officer = user("AML_COMPLIANCE_OFFICER", firm, null, true);
        auditorA = user("AUDIT", firm, branchA, true);
        agentA = user("AGENT", firm, branchA, true);
        agentB = user("AGENT", firm, branchB, true);
        leftAgent = user("AGENT", firm, branchA, false);
        outsider = user("AGENT", otherFirm, otherBranch, true);
        root = user("ROOT", null, null, false);
        providerA = provider(branchA);
        providerB = provider(branchB);
        sessionA = session(branchA, providerA, agentA);
        sessionB = session(branchB, providerB, agentB);
        courseA = course(branchA, agentA);
        courseB = course(branchB, agentB);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        Map<String, Object> f = Map.of("f", List.of(firm, otherFirm));
        for (String table : List.of("training_session", "training_course", "training_provider", "firm_membership")) {
            jdbc.update("DELETE FROM " + table + " WHERE real_estate_firm_id IN (:f)", f);
        }
        jdbc.update("DELETE FROM app_user WHERE real_estate_firm_id IN (:f)", f);
        jdbc.update("DELETE FROM app_user WHERE id = :u", Map.of("u", root));
        jdbc.update("DELETE FROM firm_branch WHERE real_estate_firm_id IN (:f)", f);
        jdbc.update("DELETE FROM real_estate_firm WHERE id IN (:f)", f);
    }

    /* ---------- an auditor reads one branch ---------- */

    @Test
    void anAuditorReadsOnlyTheirOwnBranchWhateverTheyAskFor() {
        signIn(auditorA, Role.AUDIT, branchA);

        for (Long asked : new Long[]{null, branchB, branchA}) {
            // The dev data's AMLDOCK training is listed too, so compare the entity's own rows.
            List<TrainingSessionDto> s = sessions.list(null, asked, false);
            assertThat(s).filteredOn(x -> !x.platform()).extracting(TrainingSessionDto::id).containsExactly(sessionA);
            assertThat(s).flatExtracting(TrainingSessionDto::attendees)
                    .extracting(TrainingAttendeeDto::userId).doesNotContain(agentB);
            List<TrainingCourseDto> c = courses.list(null, asked, false);
            assertThat(c).filteredOn(x -> !x.platform()).extracting(TrainingCourseDto::id).containsExactly(courseA);
            assertThat(c).flatExtracting(TrainingCourseDto::assignees)
                    .extracting(TrainingAttendeeDto::userId).doesNotContain(agentB);
            assertThat(providers.list(null, asked)).extracting(TrainingProviderDto::id).containsExactly(providerA);
        }
    }

    @Test
    void anOfficerStillReadsEveryBranch() {
        signIn(officer, Role.AML_COMPLIANCE_OFFICER, null);

        assertThat(sessions.list(null, null, false)).extracting(TrainingSessionDto::id).contains(sessionA, sessionB);
        assertThat(courses.list(null, null, false)).extracting(TrainingCourseDto::id).contains(courseA, courseB);
        assertThat(providers.list(null, null)).extracting(TrainingProviderDto::id).contains(providerA, providerB);
        assertThat(sessions.list(null, branchB, false)).filteredOn(x -> !x.platform())
                .extracting(TrainingSessionDto::id).containsExactly(sessionB);
    }

    /* ---------- a refused roster names nobody from outside ---------- */

    /** Ids are sequential: naming an outsider here listed every email on the platform. */
    @Test
    void anAccountFromOutsideTheEntityIsNeverNamed() {
        signIn(officer, Role.AML_COMPLIANCE_OFFICER, null);

        for (Long id : new Long[]{outsider, root, 999_999_999L}) {
            assertThatThrownBy(() -> assignToSession(id)).isInstanceOf(BadRequestException.class)
                    .hasMessage("User " + id + " is not in this reporting entity");
            assertThatThrownBy(() -> assignToCourse(id)).isInstanceOf(BadRequestException.class)
                    .hasMessage("User " + id + " is not in this reporting entity");
        }
    }

    @Test
    void theEntitysOwnPeopleAreStillNamed() {
        signIn(officer, Role.AML_COMPLIANCE_OFFICER, null);

        assertThatThrownBy(() -> assignToSession(agentB)).hasMessage(emailOf(agentB) + " is not in this branch");
        assertThatThrownBy(() -> assignToSession(auditorA)).hasMessage(emailOf(auditorA) + " cannot be assigned training");
        assertThatThrownBy(() -> assignToSession(leftAgent))
                .hasMessage(emailOf(leftAgent) + " is no longer active in this reporting entity");
    }

    /* ---------- helpers ---------- */

    private void assignToSession(Long userId) {
        sessions.update(sessionA, new UpdateTrainingSessionRequest(null, null, null, null, null, null, null, List.of(userId)));
    }

    private void assignToCourse(Long userId) {
        courses.update(courseA, new UpdateTrainingCourseRequest(null, null, null, null, null, List.of(userId)));
    }

    private void signIn(Long id, Role role, Long branch) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new UserPrincipal(id, "user" + id + "@test.invalid", null, role, firm, branch, true), null, List.of()));
    }

    private String emailOf(Long id) {
        return jdbc.queryForObject("SELECT email FROM app_user WHERE id = :u", Map.of("u", id), String.class);
    }

    private Long firm() {
        return insert("INSERT INTO real_estate_firm (name, country, public_id) VALUES (:n, 'NZ', :p) RETURNING id",
                Map.of("n", "Training scope " + UUID.randomUUID(), "p", FirmPublicIds.newId()));
    }

    private Long branch(Long ofFirm) {
        return insert("INSERT INTO firm_branch (real_estate_firm_id, name, public_id) VALUES (:f, :n, :p) RETURNING id",
                Map.of("f", ofFirm, "n", "Branch " + UUID.randomUUID(), "p", FirmPublicIds.newId()));
    }

    private Long user(String role, Long ofFirm, Long branch, boolean active) {
        Map<String, Object> p = new HashMap<>();
        p.put("e", "training-scope-" + UUID.randomUUID() + "@test.invalid");
        p.put("r", role);
        p.put("f", ofFirm);
        p.put("b", branch);
        p.put("a", active);
        Long id = insert("INSERT INTO app_user (email, full_name, role, real_estate_firm_id, firm_branch_id)"
                + " VALUES (:e, 'Scope Tester', :r, :f, :b) RETURNING id", p);
        p.put("u", id);
        if (ofFirm != null) {
            jdbc.update("INSERT INTO firm_membership (app_user_id, real_estate_firm_id, firm_branch_id, role, is_active)"
                    + " VALUES (:u, :f, :b, :r, :a)", p);
        }
        return id;
    }

    private Long provider(Long branch) {
        return insert("INSERT INTO training_provider (name, real_estate_firm_id, firm_branch_id, created_by_user_id)"
                + " VALUES ('Provider', :f, :b, :u) RETURNING id", Map.of("f", firm, "b", branch, "u", officer));
    }

    private Long session(Long branch, Long provider, Long attendee) {
        Long id = insert("INSERT INTO training_session (name, location, training_provider_id, session_date,"
                + " total_minutes, real_estate_firm_id, firm_branch_id, created_by_user_id)"
                + " VALUES ('Session', 'Office', :p, now(), 60, :f, :b, :u) RETURNING id",
                Map.of("p", provider, "f", firm, "b", branch, "u", officer));
        jdbc.update("INSERT INTO training_session_attendee (training_session_id, user_id) VALUES (:s, :u)",
                Map.of("s", id, "u", attendee));
        return id;
    }

    private Long course(Long branch, Long assignee) {
        Long id = insert("INSERT INTO training_course (name, pass_mark_percent, real_estate_firm_id, firm_branch_id,"
                + " created_by_user_id) VALUES ('Course', 80, :f, :b, :u) RETURNING id",
                Map.of("f", firm, "b", branch, "u", officer));
        jdbc.update("INSERT INTO training_course_assignee (training_course_id, user_id) VALUES (:c, :u)",
                Map.of("c", id, "u", assignee));
        return id;
    }

    private Long insert(String sql, Map<String, ?> p) {
        return jdbc.queryForObject(sql, p, Long.class);
    }
}
