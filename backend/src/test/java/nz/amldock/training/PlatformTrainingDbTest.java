package nz.amldock.training;

import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.email.EmailService;
import nz.amldock.firm.FirmPublicIds;
import nz.amldock.training.dto.CreateTrainingCourseRequest;
import nz.amldock.training.dto.CreateTrainingCourseRequest.OptionInput;
import nz.amldock.training.dto.CreateTrainingCourseRequest.QuestionInput;
import nz.amldock.training.dto.CreateTrainingProviderRequest;
import nz.amldock.training.dto.CreateTrainingSessionRequest;
import nz.amldock.training.dto.SubmitCourseAttemptRequest;
import nz.amldock.training.dto.TrainingAttendeeDto;
import nz.amldock.training.dto.TrainingCourseDto;
import nz.amldock.training.dto.TrainingSessionDto;
import nz.amldock.training.dto.UpdateTrainingCourseRequest;
import nz.amldock.user.MembershipService;
import nz.amldock.user.Role;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * AMLDOCK training — courses and sessions with no reporting entity, set from the platform
 * console — against the real schema: who it reaches, how an entity sees it, and who may change it.
 * Needs the dev Postgres, like the other {@code @SpringBootTest} classes. Seeds its own entities
 * with random names and removes them afterwards.
 *
 * <p>Creating AMLDOCK training enrols every eligible account in the database, the dev data's
 * included; the assertions only look at the accounts seeded here, and the training rows go with
 * the course and session at the end.
 */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@ActiveProfiles("dev")
class PlatformTrainingDbTest {

    @Autowired TrainingCourseService courses;
    @Autowired TrainingSessionService sessions;
    @Autowired TrainingProviderService providers;
    @Autowired PlatformTrainingEnrolment enrolment;
    @Autowired MembershipService memberships;
    @Autowired nz.amldock.user.UserService userService;
    @Autowired UserRepository users;
    @Autowired NamedParameterJdbcTemplate jdbc;
    @MockBean FileStorageService storage;
    @MockBean EmailService email;

    /** Firm A and B are active; C is switched off. */
    Long firmA, firmB, firmC, branchA, branchB, branchC;
    Long root, officerA, agentA, agentB, financeA, auditorA, offAgentA, agentC;
    final List<Long> seededUsers = new ArrayList<>();
    Long courseId, sessionId, providerId;

    @BeforeEach
    void seed() {
        firmA = firm("A");
        firmB = firm("B");
        firmC = firm("C");
        jdbc.update("UPDATE real_estate_firm SET is_active = false WHERE id = :f", Map.of("f", firmC));
        branchA = branch(firmA);
        branchB = branch(firmB);
        branchC = branch(firmC);

        root = user("ROOT", null, null, Seat.NONE);
        officerA = user("AML_COMPLIANCE_OFFICER", firmA, null, Seat.ON);
        agentA = user("AGENT", firmA, branchA, Seat.ON);
        agentB = user("AGENT", firmB, branchB, Seat.ON);
        financeA = user("FINANCE", firmA, branchA, Seat.ON);
        auditorA = user("AUDIT", firmA, branchA, Seat.ON);
        offAgentA = user("AGENT", firmA, branchA, Seat.OFF);
        agentC = user("AGENT", firmC, branchC, Seat.ON);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        // Rosters, questions and options cascade from the course and session.
        if (courseId != null) jdbc.update("DELETE FROM training_course WHERE id = :id", Map.of("id", courseId));
        if (sessionId != null) jdbc.update("DELETE FROM training_session WHERE id = :id", Map.of("id", sessionId));
        if (providerId != null) jdbc.update("DELETE FROM training_provider WHERE id = :id", Map.of("id", providerId));
        Map<String, Object> u = Map.of("u", seededUsers);
        // Any other AMLDOCK training on the dev database enrolled these accounts too.
        jdbc.update("DELETE FROM training_course_assignee WHERE user_id IN (:u)", u);
        jdbc.update("DELETE FROM training_session_attendee WHERE user_id IN (:u)", u);
        Map<String, Object> f = Map.of("f", List.of(firmA, firmB, firmC));
        jdbc.update("DELETE FROM firm_membership WHERE real_estate_firm_id IN (:f)", f);
        jdbc.update("DELETE FROM app_user WHERE id IN (:u)", u);
        jdbc.update("DELETE FROM firm_branch WHERE real_estate_firm_id IN (:f)", f);
        jdbc.update("DELETE FROM real_estate_firm WHERE id IN (:f)", f);
    }

    /* ---------- who it reaches ---------- */

    @Test
    void anAmldockCourseReachesEveryoneWhoTakesTrainingAndNobodyElse() {
        TrainingCourseDto course = createCourse();

        assertThat(course.platform()).isTrue();
        assertThat(assigneesOf(courseId))
                .contains(officerA, agentA, agentB)
                // Auditor and finance take no training; a switched-off seat or entity is not working.
                .doesNotContain(financeA, auditorA, offAgentA, agentC, root);
    }

    @Test
    void anAmldockSessionReachesTheSamePeople() {
        TrainingSessionDto session = createSession();

        assertThat(session.platform()).isTrue();
        assertThat(attendeesOf(sessionId))
                .contains(officerA, agentA, agentB)
                .doesNotContain(financeA, auditorA, offAgentA, agentC, root);
    }

    /** People, and whole entities, added later get it too — when they gain a seat. */
    @Test
    void someoneAddedLaterIsEnrolledWhenTheyGainASeat() {
        createCourse();
        createSession();
        Long newcomer = user("AGENT_PA", firmB, branchB, Seat.NONE);   // no seat yet
        assertThat(assigneesOf(courseId)).doesNotContain(newcomer);

        User account = users.findById(newcomer).orElseThrow();
        memberships.join(account, Role.AGENT_PA, firmB, branchB, true);

        assertThat(assigneesOf(courseId)).contains(newcomer);
        assertThat(attendeesOf(sessionId)).contains(newcomer);
    }

    @Test
    void enrolmentNeverAddsAnyoneTwice() {
        createCourse();
        // The first run may add them to AMLDOCK training already on the dev data; a second adds nothing.
        enrolment.enrolUser(agentB);

        assertThat(enrolment.enrolUser(agentB)).isZero();
        assertThat(enrolment.enrolEveryoneInCourse(courseId)).doesNotContain(agentB);
        Integer rows = jdbc.queryForObject("SELECT count(*) FROM training_course_assignee"
                + " WHERE training_course_id = :c AND user_id = :u", Map.of("c", courseId, "u", agentB), Integer.class);
        assertThat(rows).isEqualTo(1);
    }

    /* ---------- how an entity sees it ---------- */

    @Test
    void anEntitysRegisterListsItWithOnlyItsOwnPeopleAndNoAnswerKey() {
        createCourse();
        signIn(officerA, Role.AML_COMPLIANCE_OFFICER, firmA, null);

        TrainingCourseDto listed = courses.list(firmA, branchA, false).stream()
                .filter(c -> c.id().equals(courseId)).findFirst().orElseThrow();

        assertThat(listed.platform()).isTrue();
        assertThat(listed.assignees()).extracting(TrainingAttendeeDto::userId)
                .contains(officerA, agentA)
                .doesNotContain(agentB);
        assertThat(listed.assignedCount()).isEqualTo(listed.assignees().size());
        // The entity's officers sit AMLDOCK courses themselves, so the key stays with the platform.
        assertThat(listed.questions().get(0).options()).allSatisfy(o -> assertThat(o.correct()).isNull());
    }

    @Test
    void anEntityCannotChangeIt() {
        createCourse();
        signIn(officerA, Role.AML_COMPLIANCE_OFFICER, firmA, null);

        assertThatThrownBy(() -> courses.update(courseId,
                new UpdateTrainingCourseRequest("Renamed", null, null, null, null, null)))
                .isInstanceOf(ForbiddenException.class)
                .hasMessageContaining("AMLDOCK training");
        assertThatThrownBy(() -> courses.delete(courseId)).isInstanceOf(ForbiddenException.class);
    }

    @Test
    void anAgentInAnyEntitySitsIt() {
        TrainingCourseDto course = createCourse();
        signIn(agentB, Role.AGENT, firmB, branchB);

        var question = course.questions().get(0);
        // The right answer is the first option (see createCourse).
        var result = courses.submitAttempt(courseId, new SubmitCourseAttemptRequest(List.of(
                new SubmitCourseAttemptRequest.AnswerInput(question.id(),
                        List.of(question.options().get(0).id())))));

        assertThat(result.passed()).isTrue();
        assertThat(courses.list(null, null, true)).extracting(TrainingCourseDto::id).contains(courseId);
    }

    /** Attendance on an AMLDOCK session: an entity's managers for their own people only. */
    @Test
    void anEntitysOfficerRecordsAttendanceForTheirOwnPeopleOnly() {
        createSession();
        signIn(officerA, Role.AML_COMPLIANCE_OFFICER, firmA, null);

        TrainingSessionDto after = sessions.setAttendeeCompletion(sessionId, agentA, true);
        assertThat(after.attendees()).extracting(TrainingAttendeeDto::userId).doesNotContain(agentB);
        assertThat(completedAt(agentA)).isTrue();

        assertThatThrownBy(() -> sessions.setAttendeeCompletion(sessionId, agentB, true))
                .isInstanceOf(ForbiddenException.class)
                .hasMessageContaining("own reporting entity");
        assertThat(completedAt(agentB)).isFalse();
    }

    /* ---------- deleting an account ---------- */

    /**
     * Everyone is enrolled in AMLDOCK training, so without clearing it no account could ever be
     * deleted. Rows nobody touched go with the account; real progress is a record, and stops it.
     */
    @Test
    void deletingAnAccountTakesItsUntouchedAmldockTrainingWithIt() {
        createCourse();
        UserPrincipal rootPrincipal = new UserPrincipal(root, "root@test.invalid", null, Role.ROOT, null, null, true);

        userService.delete(rootPrincipal, agentB, firmB);

        assertThat(users.findById(agentB)).isEmpty();
        assertThat(assigneesOf(courseId)).doesNotContain(agentB);
    }

    @Test
    void anAccountThatHasPassedAmldockTrainingIsKept() {
        createCourse();
        jdbc.update("UPDATE training_course_assignee SET completed_at = now(), passed = true, attempt_count = 1"
                + " WHERE training_course_id = :c AND user_id = :u", Map.of("c", courseId, "u", agentB));
        UserPrincipal rootPrincipal = new UserPrincipal(root, "root@test.invalid", null, Role.ROOT, null, null, true);

        assertThatThrownBy(() -> userService.delete(rootPrincipal, agentB, firmB))
                .isInstanceOf(nz.amldock.common.exception.BadRequestException.class)
                .hasMessageContaining("deactivate them instead");
        assertThat(users.findById(agentB)).isPresent();
        assertThat(assigneesOf(courseId)).contains(agentB);
    }

    /* ---------- helpers ---------- */

    private TrainingCourseDto createCourse() {
        signIn(root, Role.ROOT, null, null);
        TrainingCourseDto created = courses.create(new CreateTrainingCourseRequest(
                "AMLDOCK basics " + UUID.randomUUID(), null, LocalDate.now().plusDays(30), 100,
                List.of(new QuestionInput(QuestionType.SINGLE_CHOICE, "Who files a SAR?",
                        List.of(new OptionInput("The reporting entity", true), new OptionInput("Nobody", false)))),
                List.of(), null, null));
        courseId = created.id();
        return created;
    }

    private TrainingSessionDto createSession() {
        signIn(root, Role.ROOT, null, null);
        providerId = providers.create(new CreateTrainingProviderRequest(
                "AMLDOCK academy " + UUID.randomUUID(), null, null, null)).id();
        TrainingSessionDto created = sessions.create(new CreateTrainingSessionRequest(
                "AMLDOCK webinar", null, "Online", null, providerId, LocalDate.now().plusDays(7), 60,
                List.of(), null, null));
        sessionId = created.id();
        return created;
    }

    private List<Long> assigneesOf(Long course) {
        return jdbc.queryForList("SELECT user_id FROM training_course_assignee WHERE training_course_id = :c",
                Map.of("c", course), Long.class);
    }

    private List<Long> attendeesOf(Long session) {
        return jdbc.queryForList("SELECT user_id FROM training_session_attendee WHERE training_session_id = :s",
                Map.of("s", session), Long.class);
    }

    private boolean completedAt(Long userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT completed_at IS NOT NULL FROM training_session_attendee"
                + " WHERE training_session_id = :s AND user_id = :u", Map.of("s", sessionId, "u", userId), Boolean.class));
    }

    private void signIn(Long id, Role role, Long firm, Long branch) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new UserPrincipal(id, "user" + id + "@test.invalid", null, role, firm, branch, true), null, List.of()));
    }

    private Long firm(String tag) {
        return jdbc.queryForObject(
                "INSERT INTO real_estate_firm (name, country, public_id) VALUES (:n, 'NZ', :p) RETURNING id",
                Map.of("n", "Platform training " + tag + " " + UUID.randomUUID(), "p", FirmPublicIds.newId()), Long.class);
    }

    private Long branch(Long firm) {
        return jdbc.queryForObject(
                "INSERT INTO firm_branch (real_estate_firm_id, name, public_id) VALUES (:f, :n, :p) RETURNING id",
                Map.of("f", firm, "n", "Branch " + UUID.randomUUID(), "p", FirmPublicIds.newId()), Long.class);
    }

    /** No seat at all; a working seat; a seat that has been switched off. */
    private enum Seat { NONE, ON, OFF }

    /** An account in {@code role}, with a seat in {@code firm} at {@code branch} as {@code seat} says. */
    private Long user(String role, Long firm, Long branch, Seat seat) {
        Map<String, Object> p = new HashMap<>();
        p.put("e", "platform-training-" + UUID.randomUUID() + "@test.invalid");
        p.put("r", role);
        p.put("f", firm);
        p.put("b", branch);
        Long id = jdbc.queryForObject("INSERT INTO app_user (email, full_name, role, real_estate_firm_id, firm_branch_id)"
                + " VALUES (:e, 'Platform Tester', :r, :f, :b) RETURNING id", p, Long.class);
        seededUsers.add(id);
        if (seat != Seat.NONE) {
            p.put("u", id);
            p.put("a", seat == Seat.ON);
            jdbc.update("INSERT INTO firm_membership (app_user_id, real_estate_firm_id, firm_branch_id, role, is_active)"
                    + " VALUES (:u, :f, :b, :r, :a)", p);
        }
        return id;
    }
}
