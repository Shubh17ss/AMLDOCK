-- Attendance on AMLDOCK sessions (training_session.real_estate_firm_id IS NULL), one row per
-- reporting entity.
--
-- An AMLDOCK session has one attendee row per person, shared by every entity they work for, so
-- one entity's managers could set or clear what another's register and management report showed.
-- Each entity now keeps its own mark here. An entity's own sessions are unchanged: their
-- attendance stays on training_session_attendee.completed_at.
CREATE TABLE training_session_firm_attendance (
    id                  BIGSERIAL PRIMARY KEY,
    attendee_id         BIGINT NOT NULL,
    real_estate_firm_id BIGINT NOT NULL,
    completed_at        TIMESTAMPTZ NOT NULL,
    CONSTRAINT fk_tsfa_attendee FOREIGN KEY (attendee_id)         REFERENCES training_session_attendee(id) ON DELETE CASCADE,
    CONSTRAINT fk_tsfa_firm     FOREIGN KEY (real_estate_firm_id) REFERENCES real_estate_firm(id)          ON DELETE CASCADE,
    CONSTRAINT uq_tsfa_attendee_firm UNIQUE (attendee_id, real_estate_firm_id)
);

CREATE INDEX idx_tsfa_firm ON training_session_firm_attendance(real_estate_firm_id);

-- Every entity keeps what its register shows today, which includes people whose seat is off.
INSERT INTO training_session_firm_attendance (attendee_id, real_estate_firm_id, completed_at)
SELECT DISTINCT t.id, m.real_estate_firm_id, t.completed_at
  FROM training_session_attendee t
  JOIN training_session s ON s.id = t.training_session_id
  JOIN firm_membership m ON m.app_user_id = t.user_id
 WHERE s.real_estate_firm_id IS NULL
   AND t.completed_at IS NOT NULL;

-- Only where it was copied, so a mark for someone with no seat anywhere is not lost.
UPDATE training_session_attendee t
   SET completed_at = NULL
 WHERE EXISTS (SELECT 1 FROM training_session_firm_attendance f WHERE f.attendee_id = t.id);
