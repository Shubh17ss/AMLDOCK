package nz.amldock.training;

import jakarta.persistence.EntityManager;
import nz.amldock.user.AccountDeleting;
import nz.amldock.user.Role;
import nz.amldock.user.SeatActivated;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.List;

/**
 * AMLDOCK training — courses and sessions with no reporting entity, set by the platform
 * administrator in the platform console — is everyone's. This keeps it so.
 *
 * <p>"Everyone" is each account holding an active seat, in an active entity, in a role that takes
 * training: level 1 (compliance officers, support officers, senior managers) and the branch line
 * staff (branch admins, sales managers, agents, agent PAs) — the same roles
 * {@link TrainingScope#assertAssignable} admits. Auditors and finance take no training.
 *
 * <p>Enrolment is real roster rows ({@code training_course_assignee}, {@code
 * training_session_attendee}), not an implied "everyone": My Training, sitting a course, the
 * Users tab and the Management Report all read those rows, and keep working unchanged. Two
 * triggers keep the rows complete, and both are idempotent — the unique constraints
 * ({@code uq_tca_course_user}, {@code uq_tsa_session_user}) turn a repeat into nothing:
 * <ul>
 *   <li>creating an AMLDOCK course or session enrols everyone at that moment;</li>
 *   <li>an account gaining a seat ({@link SeatActivated}) is enrolled in every AMLDOCK course and
 *       session it lacks — which is how people, and whole reporting entities, added later get
 *       it.</li>
 * </ul>
 * Nobody is emailed: AMLDOCK training simply appears in My Training.
 *
 * <p>Native SQL, because the point is one statement per trigger rather than a row-by-row loop.
 * The persistence context is flushed first, so a membership or course saved earlier in the same
 * transaction is visible to the statement.
 */
@Service
public class PlatformTrainingEnrolment {

    /** The roles that take training, by name, for the SQL below. */
    static final List<String> TRAINING_ROLES = Arrays.stream(Role.values())
            .filter(r -> r.isFirmLevel() || r.isBranchLevel())
            .map(Enum::name)
            .toList();

    /** Accounts with an active seat, in an active entity, in a role that takes training. */
    private static final String ELIGIBLE_USERS = """
            SELECT DISTINCT m.app_user_id
              FROM firm_membership m
              JOIN real_estate_firm f ON f.id = m.real_estate_firm_id
             WHERE m.is_active AND f.is_active AND m.role IN (:roles)
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final EntityManager em;

    public PlatformTrainingEnrolment(NamedParameterJdbcTemplate jdbc, EntityManager em) {
        this.jdbc = jdbc;
        this.em = em;
    }

    /** Enrols every eligible account in an AMLDOCK course. Returns the user ids newly added. */
    @Transactional
    public List<Long> enrolEveryoneInCourse(Long courseId) {
        em.flush();
        return jdbc.queryForList("""
                INSERT INTO training_course_assignee (training_course_id, user_id)
                SELECT :id, e.app_user_id FROM (""" + ELIGIBLE_USERS + """
                ) e
                ON CONFLICT ON CONSTRAINT uq_tca_course_user DO NOTHING
                RETURNING user_id
                """, params().addValue("id", courseId), Long.class);
    }

    /** Enrols every eligible account in an AMLDOCK session. Returns the user ids newly added. */
    @Transactional
    public List<Long> enrolEveryoneInSession(Long sessionId) {
        em.flush();
        return jdbc.queryForList("""
                INSERT INTO training_session_attendee (training_session_id, user_id)
                SELECT :id, e.app_user_id FROM (""" + ELIGIBLE_USERS + """
                ) e
                ON CONFLICT ON CONSTRAINT uq_tsa_session_user DO NOTHING
                RETURNING user_id
                """, params().addValue("id", sessionId), Long.class);
    }

    /**
     * Enrols one account in every AMLDOCK course and session it is not already on — if it is
     * eligible at all. Returns how many rows were added.
     */
    @Transactional
    public int enrolUser(Long userId) {
        em.flush();
        MapSqlParameterSource p = params().addValue("user", userId);
        // Concatenated, not text-block joined: a text block drops the trailing space before its
        // closing quotes, which would fuse "AND" to the clause after it.
        String eligible = " AND EXISTS (SELECT 1 FROM firm_membership m"
                + " JOIN real_estate_firm f ON f.id = m.real_estate_firm_id"
                + " WHERE m.app_user_id = :user AND m.is_active AND f.is_active AND m.role IN (:roles))";
        int courses = jdbc.update("INSERT INTO training_course_assignee (training_course_id, user_id)"
                + " SELECT c.id, :user FROM training_course c"
                + " WHERE c.real_estate_firm_id IS NULL" + eligible
                + " ON CONFLICT ON CONSTRAINT uq_tca_course_user DO NOTHING", p);
        int sessions = jdbc.update("INSERT INTO training_session_attendee (training_session_id, user_id)"
                + " SELECT s.id, :user FROM training_session s"
                + " WHERE s.real_estate_firm_id IS NULL" + eligible
                + " ON CONFLICT ON CONSTRAINT uq_tsa_session_user DO NOTHING", p);
        return courses + sessions;
    }

    /** Same transaction as the seat change that raised it — see {@link SeatActivated}. */
    @EventListener
    public void onSeatActivated(SeatActivated event) {
        enrolUser(event.userId());
    }

    /**
     * Removes the account's AMLDOCK rows that hold nothing: enrolled automatically, never sat,
     * never attended. They are not a record of anything, and without this every account — all of
     * them enrolled — would be refused deletion for "owning training". A row with an attempt or a
     * completion (any entity's, for a session) is evidence, and stays; the delete is then refused,
     * as it is for firm training.
     * Returns how many rows went.
     */
    @Transactional
    public int releaseUntouched(Long userId) {
        em.flush();
        MapSqlParameterSource p = new MapSqlParameterSource("user", userId);
        int courses = jdbc.update("DELETE FROM training_course_assignee a USING training_course c"
                + " WHERE c.id = a.training_course_id AND c.real_estate_firm_id IS NULL"
                + " AND a.user_id = :user AND a.completed_at IS NULL AND a.attempt_count = 0", p);
        int sessions = jdbc.update("DELETE FROM training_session_attendee t USING training_session s"
                + " WHERE s.id = t.training_session_id AND s.real_estate_firm_id IS NULL"
                + " AND t.user_id = :user AND t.completed_at IS NULL"
                + " AND NOT EXISTS (SELECT 1 FROM training_session_firm_attendance f"
                + "                  WHERE f.attendee_id = t.id)", p);
        return courses + sessions;
    }

    /** Same transaction as the delete that raised it — see {@link AccountDeleting}. */
    @EventListener
    public void onAccountDeleting(AccountDeleting event) {
        releaseUntouched(event.userId());
    }

    private static MapSqlParameterSource params() {
        return new MapSqlParameterSource().addValue("roles", TRAINING_ROLES);
    }
}
