package nz.amldock.training;

import nz.amldock.document.storage.FileStorageService;
import nz.amldock.email.EmailService;
import nz.amldock.firm.FirmPublicIds;
import nz.amldock.training.dto.CreateTrainingCourseRequest;
import nz.amldock.training.dto.CreateTrainingCourseRequest.OptionInput;
import nz.amldock.training.dto.CreateTrainingCourseRequest.QuestionInput;
import nz.amldock.training.dto.TrainingCourseDto;
import nz.amldock.training.dto.TrainingCourseOptionDto;
import nz.amldock.training.dto.TrainingCourseQuestionDto;
import nz.amldock.training.dto.UpdateTrainingCourseRequest;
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

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Editing a course's questionnaire against a real schema: the replacement questions reuse the
 * positions the old ones held, and uq_tcq_course_position only exists in Postgres. The old rows
 * have to be gone before the first new one is inserted.
 */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@ActiveProfiles("dev")
class TrainingCourseUpdateDbTest {

    @Autowired TrainingCourseService service;
    @Autowired NamedParameterJdbcTemplate jdbc;
    @MockitoBean FileStorageService storage;
    @MockitoBean EmailService email;

    Long firm;
    Long officer;

    @BeforeEach
    void seed() {
        firm = jdbc.queryForObject(
                "INSERT INTO real_estate_firm (name, country, public_id) VALUES (:n, 'NZ', :p) RETURNING id",
                Map.of("n", "Course edit firm " + UUID.randomUUID(), "p", FirmPublicIds.newId()), Long.class);
        String officerEmail = "course-edit-" + UUID.randomUUID() + "@test.invalid";
        officer = jdbc.queryForObject("INSERT INTO app_user (email, full_name, role, real_estate_firm_id)"
                        + " VALUES (:e, 'Olive Officer', 'AML_COMPLIANCE_OFFICER', :f) RETURNING id",
                Map.of("e", officerEmail, "f", firm), Long.class);
        jdbc.update("INSERT INTO firm_membership (app_user_id, real_estate_firm_id, role, is_active)"
                + " VALUES (:u, :f, 'AML_COMPLIANCE_OFFICER', true)", Map.of("u", officer, "f", firm));

        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new UserPrincipal(officer, officerEmail, null, Role.AML_COMPLIANCE_OFFICER, firm, null, true),
                null, List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        Map<String, Object> p = Map.of("f", firm);
        // Questions, options and assignees cascade from the course.
        jdbc.update("DELETE FROM training_course WHERE real_estate_firm_id = :f", p);
        jdbc.update("DELETE FROM firm_membership WHERE real_estate_firm_id = :f", p);
        jdbc.update("DELETE FROM app_user WHERE real_estate_firm_id = :f", p);
        jdbc.update("DELETE FROM real_estate_firm WHERE id = :f", p);
    }

    @Test
    void editingTheQuestionnaireReplacesQuestionsInPlace() {
        TrainingCourseDto created = service.create(new CreateTrainingCourseRequest(
                "AML basics", null, null, 80,
                List.of(single("Old Q1", "a", "b"), single("Old Q2", "c", "d")),
                List.of(), firm, null));
        assertThat(created.questions()).extracting(TrainingCourseQuestionDto::prompt)
                .containsExactly("Old Q1", "Old Q2");

        // Same count, so both new questions land on positions 0 and 1 the old ones hold.
        TrainingCourseDto edited = service.update(created.id(), new UpdateTrainingCourseRequest(
                null, null, null, null,
                List.of(single("New Q1", "x", "y"), single("New Q2", "z", "w")),
                null));

        assertThat(edited.questions()).extracting(TrainingCourseQuestionDto::prompt)
                .containsExactly("New Q1", "New Q2");
        assertThat(edited.questions()).extracting(TrainingCourseQuestionDto::position)
                .containsExactly(0, 1);
        assertThat(edited.questions().get(0).options()).extracting(TrainingCourseOptionDto::label)
                .containsExactly("x", "y");
        assertThat(questionRows(created.id())).isEqualTo(2);

        TrainingCourseDto shrunk = service.update(created.id(), new UpdateTrainingCourseRequest(
                null, null, null, null, List.of(single("Only Q", "p", "q")), null));
        assertThat(shrunk.questions()).extracting(TrainingCourseQuestionDto::prompt)
                .containsExactly("Only Q");

        // Omitting the questionnaire leaves it alone.
        TrainingCourseDto renamed = service.update(created.id(), new UpdateTrainingCourseRequest(
                "AML basics v2", null, null, null, null, null));
        assertThat(renamed.name()).isEqualTo("AML basics v2");
        assertThat(questionRows(created.id())).isEqualTo(1);
    }

    private static QuestionInput single(String prompt, String right, String wrong) {
        return new QuestionInput(QuestionType.SINGLE_CHOICE, prompt,
                List.of(new OptionInput(right, true), new OptionInput(wrong, false)));
    }

    private int questionRows(Long courseId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM training_course_question WHERE training_course_id = :c",
                Map.of("c", courseId), Integer.class);
    }
}
