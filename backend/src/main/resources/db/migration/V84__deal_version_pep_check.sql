-- A verified version keeps each owner's PEP result as it stood at the sign-off, like the owners,
-- documents and people it already keeps (V41). Until now a version's PEP tab read the live runs, so
-- it changed with every later screen and lost its answer when the owner was removed.

CREATE TABLE deal_version_pep_check (
    id                   BIGSERIAL PRIMARY KEY,
    deal_version_id      BIGINT       NOT NULL,
    -- The live owner, as deal_version_node.source_node_id names it. Not an FK: the owner may be
    -- removed from the deal and the version's result must stay.
    source_node_id       BIGINT       NOT NULL,
    beneficial_owner_id  BIGINT,
    query_name           VARCHAR(512) NOT NULL,
    query_dob            DATE         NOT NULL,
    query_country        VARCHAR(8)   NOT NULL,
    status               VARCHAR(16)  NOT NULL,
    trigger_type         VARCHAR(16)  NOT NULL,
    requested_by_user_id BIGINT,
    cache_hit            BOOLEAN      NOT NULL DEFAULT FALSE,
    matches              JSONB,
    match_count          INT,
    created_at           TIMESTAMPTZ  NOT NULL,
    completed_at         TIMESTAMPTZ,
    override_by_user_id  BIGINT,
    override_note        TEXT,
    override_at          TIMESTAMPTZ,
    CONSTRAINT fk_dvpc_version FOREIGN KEY (deal_version_id) REFERENCES deal_version(id) ON DELETE CASCADE,
    CONSTRAINT uq_dvpc_source  UNIQUE (deal_version_id, source_node_id)
);

-- Existing versions, from the runs still there: each owner's latest answer as it was at the
-- sign-off, or their latest other run if nothing had answered yet. A run that settled later was
-- still in progress then, and one a reviewer cleared later still stood as failed.
INSERT INTO deal_version_pep_check (deal_version_id, source_node_id, beneficial_owner_id, query_name, query_dob,
                                    query_country, status, trigger_type, requested_by_user_id, cache_hit, matches,
                                    match_count, created_at, completed_at, override_by_user_id, override_note, override_at)
SELECT DISTINCT ON (t.deal_version_id, t.source_node_id)
       t.deal_version_id, t.source_node_id, t.beneficial_owner_id, t.query_name, t.query_dob, t.query_country,
       t.status_then, t.trigger_type, t.requested_by_user_id, t.cache_hit AND t.settled,
       CASE WHEN t.settled THEN t.matches END,
       CASE WHEN t.settled THEN t.match_count END,
       t.created_at,
       CASE WHEN t.settled THEN t.completed_at END,
       CASE WHEN t.status_then = 'OVERRIDDEN' THEN t.override_by_user_id END,
       CASE WHEN t.status_then = 'OVERRIDDEN' THEN t.override_note END,
       CASE WHEN t.status_then = 'OVERRIDDEN' THEN t.override_at END
  FROM (SELECT v.id AS deal_version_id, vn.source_node_id, c.*,
               (c.completed_at IS NOT NULL AND c.completed_at <= v.verified_at) AS settled,
               CASE WHEN c.completed_at IS NULL OR c.completed_at > v.verified_at THEN 'IN_PROGRESS'
                    WHEN c.status = 'OVERRIDDEN' AND c.override_at > v.verified_at THEN 'FAILED'
                    ELSE c.status END AS status_then
          FROM deal_version v
          JOIN deal_version_node vn ON vn.deal_version_id = v.id
          JOIN pep_check c ON c.ownership_node_id = vn.source_node_id
         WHERE c.created_at <= v.verified_at
           AND c.status <> 'SUPERSEDED') t
 ORDER BY t.deal_version_id, t.source_node_id,
          (t.status_then IN ('PASSED', 'FAILED', 'OVERRIDDEN')) DESC, t.id DESC;
