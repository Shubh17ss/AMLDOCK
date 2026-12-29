package nz.amldock.platform;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Counts for the platform console's overview. Plain aggregate SQL over the whole platform — one
 * statement per figure — since this is the one view that is about every reporting entity at once
 * and no entity's scope applies. ROOT only, at the controller.
 */
@Service
public class PlatformOverviewService {

    private static final MapSqlParameterSource NONE = new MapSqlParameterSource();

    private final NamedParameterJdbcTemplate jdbc;

    public PlatformOverviewService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public PlatformOverviewDto overview() {
        PlatformOverviewDto.Entities entities = jdbc.queryForObject("""
                SELECT (SELECT count(*) FROM real_estate_firm)                  AS total,
                       (SELECT count(*) FROM real_estate_firm WHERE is_active) AS active,
                       (SELECT count(*) FROM firm_branch)                       AS branches,
                       (SELECT count(*) FROM firm_branch WHERE is_active)      AS active_branches
                """, NONE, (rs, i) -> new PlatformOverviewDto.Entities(
                rs.getLong("total"), rs.getLong("active"),
                rs.getLong("branches"), rs.getLong("active_branches")));

        Map<String, Long> seatsByRole = new LinkedHashMap<>();
        jdbc.query("""
                SELECT role, count(DISTINCT app_user_id) AS people
                  FROM firm_membership WHERE is_active
                 GROUP BY role ORDER BY role
                """, NONE, rs -> { seatsByRole.put(rs.getString("role"), rs.getLong("people")); });
        PlatformOverviewDto.Users users = jdbc.queryForObject("""
                SELECT count(*) AS accounts, count(*) FILTER (WHERE is_active) AS active
                  FROM app_user WHERE role <> 'ROOT'
                """, NONE, (rs, i) -> new PlatformOverviewDto.Users(
                rs.getLong("accounts"), rs.getLong("active"), seatsByRole));

        Map<String, Long> dealsByStatus = new LinkedHashMap<>();
        jdbc.query("SELECT status, count(*) AS n FROM deal GROUP BY status ORDER BY status", NONE,
                rs -> { dealsByStatus.put(rs.getString("status"), rs.getLong("n")); });
        long dealsTotal = dealsByStatus.values().stream().mapToLong(Long::longValue).sum();

        Long openQueries = jdbc.queryForObject(
                "SELECT count(*) FROM entity_query WHERE status = 'OPEN'", NONE, Long.class);

        PlatformOverviewDto.Training training = jdbc.queryForObject("""
                SELECT (SELECT count(*) FROM training_course  WHERE real_estate_firm_id IS NULL) AS courses,
                       (SELECT count(*) FROM training_session WHERE real_estate_firm_id IS NULL) AS sessions,
                       (SELECT count(*) FROM training_course_assignee a
                          JOIN training_course c ON c.id = a.training_course_id
                         WHERE c.real_estate_firm_id IS NULL)                                   AS course_assignments,
                       (SELECT count(*) FROM training_course_assignee a
                          JOIN training_course c ON c.id = a.training_course_id
                         WHERE c.real_estate_firm_id IS NULL AND a.passed IS TRUE)               AS courses_passed,
                       (SELECT count(*) FROM training_session_attendee t
                          JOIN training_session s ON s.id = t.training_session_id
                         WHERE s.real_estate_firm_id IS NULL)                                   AS session_assignments,
                       (SELECT count(*) FROM training_session_attendee t
                          JOIN training_session s ON s.id = t.training_session_id
                         WHERE s.real_estate_firm_id IS NULL
                           AND (t.completed_at IS NOT NULL
                                OR EXISTS (SELECT 1 FROM training_session_firm_attendance f
                                            WHERE f.attendee_id = t.id)))                       AS sessions_attended
                """, NONE, (rs, i) -> new PlatformOverviewDto.Training(
                rs.getLong("courses"), rs.getLong("sessions"),
                rs.getLong("course_assignments"), rs.getLong("courses_passed"),
                rs.getLong("session_assignments"), rs.getLong("sessions_attended")));

        List<PlatformOverviewDto.EntityRow> rows = jdbc.query("""
                SELECT f.id, f.public_id, f.name, f.country, f.is_active,
                       (SELECT count(*) FROM firm_branch b
                         WHERE b.real_estate_firm_id = f.id AND b.is_active)                    AS active_branches,
                       (SELECT count(DISTINCT m.app_user_id) FROM firm_membership m
                         WHERE m.real_estate_firm_id = f.id AND m.is_active)                    AS active_users,
                       (SELECT count(*) FROM deal d JOIN firm_branch b ON b.id = d.firm_branch_id
                         WHERE b.real_estate_firm_id = f.id)                                    AS deals,
                       (SELECT count(*) FROM deal d JOIN firm_branch b ON b.id = d.firm_branch_id
                         WHERE b.real_estate_firm_id = f.id
                           AND d.status IN ('NEW', 'REVIEW', 'ON_HOLD'))                         AS open_deals
                  FROM real_estate_firm f
                 ORDER BY lower(f.name), f.id
                """, NONE, (rs, i) -> new PlatformOverviewDto.EntityRow(
                rs.getLong("id"), rs.getString("public_id"), rs.getString("name"),
                rs.getString("country"), rs.getBoolean("is_active"),
                rs.getLong("active_branches"), rs.getLong("active_users"),
                rs.getLong("deals"), rs.getLong("open_deals")));

        return new PlatformOverviewDto(entities, users, dealsTotal, dealsByStatus,
                openQueries == null ? 0 : openQueries, training, rows);
    }
}
