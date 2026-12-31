-- V94: staff vetting — how a reporting entity checked someone before (and while) they work for it.
--
-- One record per person per entity, not per seat: somebody in three branches was vetted once, and
-- a role change that folds seats away (MembershipService.change) must not take the evidence with
-- it. Another entity the person also serves has its own record and never sees this one.
--
-- Deleting the account or the entity takes the record with it. The stored files behind
-- user_vetting_document do not cascade: see StoredFileReaper.VETTING_KEYS_OF_USERS.

CREATE TABLE user_vetting (
    id                        BIGSERIAL    PRIMARY KEY,
    app_user_id               BIGINT       NOT NULL,
    real_estate_firm_id       BIGINT       NOT NULL,

    criminal_history_checked  BOOLEAN      NOT NULL DEFAULT FALSE,
    qualification_verified    BOOLEAN      NOT NULL DEFAULT FALSE,
    conflict_of_interest      BOOLEAN      NOT NULL DEFAULT FALSE,
    met_in_person             BOOLEAN      NOT NULL DEFAULT FALSE,
    references_verified       BOOLEAN      NOT NULL DEFAULT FALSE,
    application_reviewed      BOOLEAN      NOT NULL DEFAULT FALSE,
    other_checked             BOOLEAN      NOT NULL DEFAULT FALSE,
    -- What "Others" was. Present exactly when it is ticked.
    other_details             VARCHAR(500),

    notes                     TEXT,
    notes_updated_at          TIMESTAMPTZ,
    notes_updated_by_user_id  BIGINT,

    -- Two people editing the one note: the second save is refused rather than overwriting the first.
    version                   BIGINT       NOT NULL DEFAULT 0,
    created_at                TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at                TIMESTAMPTZ  NOT NULL DEFAULT NOW(),

    CONSTRAINT fk_user_vetting_user  FOREIGN KEY (app_user_id)
        REFERENCES app_user(id) ON DELETE CASCADE,
    CONSTRAINT fk_user_vetting_firm  FOREIGN KEY (real_estate_firm_id)
        REFERENCES real_estate_firm(id) ON DELETE CASCADE,
    CONSTRAINT fk_user_vetting_notes_by FOREIGN KEY (notes_updated_by_user_id)
        REFERENCES app_user(id) ON DELETE SET NULL,
    CONSTRAINT uq_user_vetting_user_firm UNIQUE (app_user_id, real_estate_firm_id),
    CONSTRAINT chk_user_vetting_other CHECK (other_checked = (other_details IS NOT NULL))
);

CREATE INDEX idx_user_vetting_firm ON user_vetting (real_estate_firm_id);

-- Any content type, like training_course_file: only the size cap in the service applies.
CREATE TABLE user_vetting_document (
    id                  BIGSERIAL     PRIMARY KEY,
    user_vetting_id     BIGINT        NOT NULL,
    s3_key              VARCHAR(1024) NOT NULL UNIQUE,
    original_filename   VARCHAR(512)  NOT NULL,
    content_type        VARCHAR(255)  NOT NULL,
    size_bytes          BIGINT        NOT NULL,
    document_status     VARCHAR(32)   NOT NULL,
    -- SET NULL: having filed someone else's vetting document must not keep an account undeletable.
    -- The audit log still names who did it.
    uploaded_by_user_id BIGINT,
    created_at          TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ   NOT NULL DEFAULT NOW(),

    CONSTRAINT fk_uvd_vetting  FOREIGN KEY (user_vetting_id)
        REFERENCES user_vetting(id) ON DELETE CASCADE,
    CONSTRAINT fk_uvd_uploader FOREIGN KEY (uploaded_by_user_id)
        REFERENCES app_user(id) ON DELETE SET NULL,
    CONSTRAINT chk_uvd_status CHECK (document_status IN ('PENDING', 'ACTIVE', 'DELETED'))
);

CREATE INDEX idx_uvd_vetting ON user_vetting_document (user_vetting_id);
