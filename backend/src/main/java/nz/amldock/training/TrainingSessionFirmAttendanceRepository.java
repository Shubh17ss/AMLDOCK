package nz.amldock.training;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface TrainingSessionFirmAttendanceRepository extends JpaRepository<TrainingSessionFirmAttendance, Long> {

    /** Attendance on these sessions as one entity recorded it, or as every entity did when null. */
    @Query("""
            SELECT f FROM TrainingSessionFirmAttendance f, TrainingSessionAttendee t
            WHERE t.id = f.attendeeId
              AND t.trainingSessionId IN :sessionIds
              AND (:firmId IS NULL OR f.realEstateFirmId = :firmId)
            """)
    List<TrainingSessionFirmAttendance> findAllForSessions(@Param("sessionIds") Collection<Long> sessionIds,
                                                           @Param("firmId") Long firmId);

    /** Returns 0 when the entity had already recorded it, keeping the first date. */
    @Modifying
    @Query(value = """
            INSERT INTO training_session_firm_attendance (attendee_id, real_estate_firm_id, completed_at)
            VALUES (:attendeeId, :firmId, :at)
            ON CONFLICT ON CONSTRAINT uq_tsfa_attendee_firm DO NOTHING
            """, nativeQuery = true)
    int record(@Param("attendeeId") Long attendeeId, @Param("firmId") Long firmId, @Param("at") Instant at);

    /** Clears one entity's mark, or every entity's when null. Returns how many were cleared. */
    @Modifying
    @Query("""
            DELETE FROM TrainingSessionFirmAttendance f
            WHERE f.attendeeId = :attendeeId
              AND (:firmId IS NULL OR f.realEstateFirmId = :firmId)
            """)
    int clear(@Param("attendeeId") Long attendeeId, @Param("firmId") Long firmId);
}
