package nz.amldock.training;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * One reporting entity's record that someone attended an AMLDOCK session. The attendee row is
 * shared by every entity the person works for; this is not, so no entity can change what another's
 * register shows. The row existing is the attendance — clearing it deletes the row.
 *
 * <p>An entity's own sessions don't use this: see {@link TrainingSessionAttendee#getCompletedAt}.
 */
@Entity
@Table(name = "training_session_firm_attendance")
public class TrainingSessionFirmAttendance {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "attendee_id", nullable = false)
    private Long attendeeId;

    @Column(name = "real_estate_firm_id", nullable = false)
    private Long realEstateFirmId;

    @Column(name = "completed_at", nullable = false)
    private Instant completedAt;

    public Long getId() { return id; }
    public Long getAttendeeId() { return attendeeId; }
    public Long getRealEstateFirmId() { return realEstateFirmId; }
    public Instant getCompletedAt() { return completedAt; }
}
