-- V96: a link staff send a customer so they can upload documents to one deal without an account.
--
-- The link itself is never stored. token_hash finds the row when someone opens it; token_nonce lets
-- the server work the link out again, so staff can copy it a second time, but only together with
-- the server's own secret (UploadLinkTokens). This table alone opens nothing.
CREATE TABLE deal_upload_link (
    id                  BIGSERIAL PRIMARY KEY,
    deal_id             BIGINT       NOT NULL REFERENCES deal(id)     ON DELETE CASCADE,
    created_by_user_id  BIGINT       NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    token_nonce         VARCHAR(64)  NOT NULL,
    token_hash          VARCHAR(64)  NOT NULL,
    expires_at          TIMESTAMPTZ  NOT NULL,
    max_files           INT          NOT NULL,
    -- Files confirmed through the link. Deleting one later does not give the place back.
    received_count      INT          NOT NULL DEFAULT 0,
    -- Upload addresses handed out, finished or not.
    attempt_count       INT          NOT NULL DEFAULT 0,
    -- Stopped by staff, or replaced by a newer link after it was used up.
    ended_at            TIMESTAMPTZ,
    emailed_to          VARCHAR(320),
    emailed_at          TIMESTAMPTZ,
    created_at          TIMESTAMPTZ  NOT NULL,
    updated_at          TIMESTAMPTZ  NOT NULL,

    CONSTRAINT uq_deal_upload_link_token UNIQUE (token_hash),
    CONSTRAINT chk_deal_upload_link_count CHECK (received_count BETWEEN 0 AND max_files)
);

CREATE INDEX idx_deal_upload_link_deal ON deal_upload_link (deal_id, id DESC);
CREATE INDEX idx_deal_upload_link_creator ON deal_upload_link (created_by_user_id, created_at);
-- One current link per deal.
CREATE UNIQUE INDEX uq_deal_upload_link_current ON deal_upload_link (deal_id) WHERE ended_at IS NULL;

-- Which link a document arrived through. uploaded_by_user_id is then whoever made the link.
ALTER TABLE document ADD COLUMN upload_link_id BIGINT REFERENCES deal_upload_link(id) ON DELETE SET NULL;
CREATE INDEX idx_document_upload_link ON document (upload_link_id) WHERE upload_link_id IS NOT NULL;
-- The copy a signed-off version keeps. No foreign key, like its other references.
ALTER TABLE deal_version_document ADD COLUMN upload_link_id BIGINT;
