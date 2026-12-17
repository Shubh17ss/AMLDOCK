-- V79: politically-exposed-person screening against OpenSanctions.
--
-- Every INDIVIDUAL owner on a deal is screened once their name, date of birth and country of
-- residence are all known, and again whenever one of the three changes. The screen is a call to
-- OpenSanctions' /match API, which is billed per query, so the work is shaped around not asking
-- the same question twice in a day.
--
-- Three tables:
--
--   pep_check         One row per screening run for one owner. It is the queue (PENDING rows are
--                     claimed by PepCheckDispatcher with FOR UPDATE SKIP LOCKED, the same pattern as
--                     V30's OCR queue and V40's notification outbox) and, once settled, the history
--                     the PEP tab lists. Written in the same transaction as the node change that
--                     caused it, so a rolled-back edit cannot leave a screen behind.
--
--   pep_query_cache   One row per distinct question asked of /match, keyed by a hash of the
--                     normalised (name, dob, country) plus the matching parameters. OpenSanctions
--                     refreshes its data once a day, so an answer younger than the TTL
--                     (amldock.pep.cache-ttl, 24h) is reused instead of paying for the same query
--                     again. Global rather than per firm: what it holds is OpenSanctions' public
--                     data, and a firm can only reach a row by already knowing the person's details.
--
--   pep_entity_cache  The full OpenSanctions record behind a match, fetched only when a reviewer
--                     asks why someone was flagged. Same TTL, same reasoning.
--
-- Both caches are swept after amldock.pep.cache-retention, so the personal details in a query key's
-- source are not kept longer than the cache needs them.

CREATE TABLE pep_query_cache (
    id          BIGSERIAL PRIMARY KEY,
    -- sha256 hex of the normalised subject and the matching parameters (dataset, algorithm,
    -- threshold, limit). A parameter change is a different question, so it misses the cache.
    query_key   VARCHAR(64) NOT NULL,
    -- The raw /match response for this one query. Kept whole so a later change to how matches are
    -- classified can be replayed against it without spending a credit.
    response    JSONB       NOT NULL,
    match_count INT         NOT NULL,
    fetched_at  TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_pep_query_cache_key UNIQUE (query_key)
);

-- Serves the retention sweep.
CREATE INDEX idx_pep_query_cache_fetched_at ON pep_query_cache (fetched_at);


CREATE TABLE pep_entity_cache (
    -- The id asked for. OpenSanctions merges duplicate records over time, so an old id may answer
    -- with a different canonical one; the record is cached under both.
    entity_id    VARCHAR(255) PRIMARY KEY,
    canonical_id VARCHAR(255) NOT NULL,
    payload      JSONB        NOT NULL,
    fetched_at   TIMESTAMPTZ  NOT NULL
);

CREATE INDEX idx_pep_entity_cache_fetched_at ON pep_entity_cache (fetched_at);


CREATE TABLE pep_check (
    id                   BIGSERIAL PRIMARY KEY,
    deal_id              BIGINT       NOT NULL REFERENCES deal(id)           ON DELETE CASCADE,
    -- A screen belongs to the owner it was run on. Removing the owner removes its screens; the
    -- audit trail keeps the record that they ran.
    ownership_node_id    BIGINT       NOT NULL REFERENCES ownership_node(id) ON DELETE CASCADE,
    beneficial_owner_id  BIGINT,
    -- What was asked, snapshotted. The owner's details may change after the run; the history has
    -- to say what this particular result was an answer to.
    query_name           VARCHAR(512) NOT NULL,
    query_dob            DATE         NOT NULL,
    query_country        VARCHAR(8)   NOT NULL,
    status               VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    trigger_type         VARCHAR(16)  NOT NULL,
    -- Who caused the run: the person who saved the details, or who pressed Run. NULL when the OCR
    -- worker filled the details in from a scan.
    requested_by_user_id BIGINT       REFERENCES app_user(id) ON DELETE SET NULL,
    -- Whether the answer came from pep_query_cache rather than a paid call.
    cache_hit            BOOLEAN      NOT NULL DEFAULT FALSE,
    -- The results OpenSanctions marked as matches (score at or above the threshold), trimmed to
    -- what the PEP tab shows. Snapshotted for the same reason as the query.
    matches              JSONB,
    match_count          INT,
    error                TEXT,
    attempt_count        INT          NOT NULL DEFAULT 0,
    -- When the row is next due. The enqueue time for a fresh run, pushed out while a retry serves
    -- its backoff, NULL once settled. Never NULL on a PENDING row: a B-tree keeps NULLs last, and
    -- the claim query's "<= now()" would skip them.
    next_attempt_at      TIMESTAMPTZ,
    -- Set when a worker claims the row; its age is what lets a crashed worker's claim be taken back.
    claimed_at           TIMESTAMPTZ,
    created_at           TIMESTAMPTZ  NOT NULL,
    completed_at         TIMESTAMPTZ,
    override_by_user_id  BIGINT       REFERENCES app_user(id) ON DELETE SET NULL,
    override_note        TEXT,
    override_at          TIMESTAMPTZ,
    CONSTRAINT chk_pep_check_status CHECK (
        status IN ('PENDING', 'IN_PROGRESS', 'PASSED', 'FAILED', 'ERROR', 'OVERRIDDEN', 'SUPERSEDED')
    ),
    CONSTRAINT chk_pep_check_trigger CHECK (trigger_type IN ('AUTO', 'MANUAL'))
);

-- The PEP tab: one owner's runs, newest first.
CREATE INDEX idx_pep_check_node_created ON pep_check (ownership_node_id, created_at DESC, id DESC);

-- The claim queries, one partial index each, exactly as V60 does for the OCR queue: each holds only
-- in-flight rows, so a poll reads about as many entries as it returns whatever the table's size.
CREATE INDEX idx_pep_check_due ON pep_check (next_attempt_at, id) WHERE status = 'PENDING';
CREATE INDEX idx_pep_check_stale ON pep_check (claimed_at, id) WHERE status = 'IN_PROGRESS';
