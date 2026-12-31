-- V93: remote identity checks, done by a beneficial owner on their own phone at eiv.amldock.com.
--
-- One row per link. The EIV service (its own server, its own "eiv" schema) takes the photos and
-- compares the faces; AMLDOCK asks it for a link, polls it for the result, files the report as an
-- ordinary document on the owner, then has the service erase its copy.
--
-- Two things happen to a row over time, and the columns keep them apart:
--   status       what the deal's people see.
--   remote_open  whether the EIV service still holds the check. It outlives PENDING: a cancelled or
--                finished check still has to be erased over there, and that call can fail and retry.

CREATE TABLE eiv_check (
    id                    BIGSERIAL PRIMARY KEY,
    deal_id               BIGINT        NOT NULL REFERENCES deal(id)           ON DELETE CASCADE,
    ownership_node_id     BIGINT        NOT NULL REFERENCES ownership_node(id) ON DELETE CASCADE,
    -- Who the link was made for, as they were named then. Printed on the report.
    subject_name          VARCHAR(512)  NOT NULL,
    subject_dob           DATE,
    requested_by_user_id  BIGINT        NOT NULL REFERENCES app_user(id) ON DELETE RESTRICT,

    remote_id             UUID          NOT NULL,
    -- Whoever holds the link can do the check, so it goes as soon as it has no more use.
    link_url              VARCHAR(1024),
    link_expires_at       TIMESTAMPTZ   NOT NULL,

    status                VARCHAR(16)   NOT NULL DEFAULT 'PENDING',
    outcome               VARCHAR(32),
    reasons               JSONB,
    detected_id_type      VARCHAR(32),
    liveness_score        DOUBLE PRECISION,
    face_match_score      DOUBLE PRECISION,
    face_match_band       VARCHAR(16),
    consent_version       VARCHAR(64),
    consented_at          TIMESTAMPTZ,
    -- Nothing checks the ID with its issuer or a government source yet.
    id_verification       VARCHAR(16)   NOT NULL DEFAULT 'PENDING',
    document_id           BIGINT        REFERENCES document(id) ON DELETE SET NULL,

    created_at            TIMESTAMPTZ   NOT NULL,
    completed_at          TIMESTAMPTZ,

    remote_open           BOOLEAN       NOT NULL DEFAULT TRUE,
    -- When to next talk to the EIV service about this check. A worker pushes it out while it works,
    -- so a crashed worker's row simply comes due again.
    next_poll_at          TIMESTAMPTZ   NOT NULL,
    failed_polls          INT           NOT NULL DEFAULT 0,

    CONSTRAINT uq_eiv_check_remote UNIQUE (remote_id),
    CONSTRAINT chk_eiv_check_status CHECK (status IN ('PENDING', 'COMPLETED', 'EXPIRED', 'CANCELLED')),
    CONSTRAINT chk_eiv_check_id_verification CHECK (id_verification IN ('PENDING')),
    CONSTRAINT chk_eiv_check_link CHECK (status = 'PENDING' OR link_url IS NULL)
);

CREATE INDEX idx_eiv_check_node ON eiv_check (ownership_node_id, id DESC);
CREATE INDEX idx_eiv_check_deal ON eiv_check (deal_id);
-- One working link per owner.
CREATE UNIQUE INDEX uq_eiv_check_pending ON eiv_check (ownership_node_id) WHERE status = 'PENDING';
CREATE INDEX idx_eiv_check_due ON eiv_check (next_poll_at, id) WHERE remote_open;

-- Each check is billed by AWS, so links count towards a daily limit too.
ALTER TABLE billed_usage DROP CONSTRAINT chk_billed_usage_kind;
ALTER TABLE billed_usage ADD CONSTRAINT chk_billed_usage_kind
    CHECK (kind IN ('ID_SCAN', 'PEP_CHECK', 'PEP_LOOKUP', 'EIV_LINK'));
