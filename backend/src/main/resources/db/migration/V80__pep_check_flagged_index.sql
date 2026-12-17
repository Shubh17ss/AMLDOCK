-- V80: the PEPs register (CDD › PEPs) lists every owner whose latest completed screen failed,
-- whether it still stands as FAILED or a reviewer has overridden it to passed. See
-- IndividualQuery.PEP_FLAGGED_SQL.
--
-- A partial index over just the flagged runs, so the register starts from the few owners that
-- were ever flagged rather than every owner in the firm. The "no later answer" test that follows
-- reads idx_pep_check_node_created (V79), keyed by owner.
CREATE INDEX idx_pep_check_flagged ON pep_check (ownership_node_id, id)
    WHERE status IN ('FAILED', 'OVERRIDDEN');
