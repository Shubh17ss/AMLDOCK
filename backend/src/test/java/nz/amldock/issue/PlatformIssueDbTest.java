package nz.amldock.issue;

import nz.amldock.email.EmailService;
import nz.amldock.firm.FirmPublicIds;
import nz.amldock.document.storage.FileStorageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An issue never blocks a deletion: removing the reporter, their branch or their entity leaves
 * the issue in place with its name and email snapshot, and the links gone null.
 */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@ActiveProfiles("dev")
class PlatformIssueDbTest {

    @Autowired NamedParameterJdbcTemplate jdbc;
    @MockitoBean FileStorageService storage;
    @MockitoBean EmailService email;

    Long issue;

    @AfterEach
    void tearDown() {
        if (issue != null) jdbc.update("DELETE FROM platform_issue WHERE id = :i", Map.of("i", issue));
    }

    @Test
    void deletingTheReporterBranchAndEntityKeepsTheIssue() {
        Long firm = id("INSERT INTO real_estate_firm (name, country, public_id) VALUES (:n, 'NZ', :p) RETURNING id",
                Map.of("n", "Issue firm " + UUID.randomUUID(), "p", FirmPublicIds.newId()));
        Long branch = id("INSERT INTO firm_branch (real_estate_firm_id, name, public_id) VALUES (:f, 'B', :p) RETURNING id",
                Map.of("f", firm, "p", FirmPublicIds.newId()));
        String mail = "issue-" + UUID.randomUUID() + "@test.invalid";
        Long user = id("INSERT INTO app_user (email, full_name, role, real_estate_firm_id, firm_branch_id)"
                + " VALUES (:e, 'Rita Reporter', 'AGENT', :f, :b) RETURNING id",
                Map.of("e", mail, "f", firm, "b", branch));
        issue = id("INSERT INTO platform_issue (raised_by_user_id, raised_by_name, raised_by_email, raised_by_role,"
                + " real_estate_firm_id, firm_branch_id, description) VALUES (:u, 'Rita Reporter', :e, 'AGENT', :f, :b,"
                + " 'Something broke') RETURNING id",
                Map.of("u", user, "e", mail, "f", firm, "b", branch));

        jdbc.update("DELETE FROM app_user WHERE id = :u", Map.of("u", user));
        jdbc.update("DELETE FROM firm_branch WHERE id = :b", Map.of("b", branch));
        jdbc.update("DELETE FROM real_estate_firm WHERE id = :f", Map.of("f", firm));

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM platform_issue WHERE id = :i", Map.of("i", issue));
        assertThat(row.get("raised_by_user_id")).isNull();
        assertThat(row.get("real_estate_firm_id")).isNull();
        assertThat(row.get("firm_branch_id")).isNull();
        assertThat(row.get("raised_by_name")).isEqualTo("Rita Reporter");
        assertThat(row.get("raised_by_email")).isEqualTo(mail);
    }

    private Long id(String sql, Map<String, ?> params) {
        return jdbc.queryForObject(sql, params, Long.class);
    }
}
