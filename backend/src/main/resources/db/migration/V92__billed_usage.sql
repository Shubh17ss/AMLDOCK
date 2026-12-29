-- V92: how many paid calls each person has caused today (audit findings 65 and 69).
--
-- ID scans (Textract), PEP checks and PEP record lookups (OpenSanctions) are billed per call, and
-- one account could cause any number of them. One row per person, kind and day; the count goes up
-- by a conditional upsert (BilledUsageLimit), so parallel requests cannot pass the limit together.
--
-- A counter, not a count of documents or checks: deleting those would hand the allowance back.

CREATE TABLE billed_usage (
    app_user_id BIGINT      NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    kind        VARCHAR(16) NOT NULL,
    -- The New Zealand calendar day.
    usage_day   DATE        NOT NULL,
    used        INT         NOT NULL,
    PRIMARY KEY (app_user_id, kind, usage_day),
    CONSTRAINT chk_billed_usage_kind CHECK (kind IN ('ID_SCAN', 'PEP_CHECK', 'PEP_LOOKUP'))
);

-- SKIPPED: an identity document that was not read, because its uploader had no scans left.
ALTER TABLE document DROP CONSTRAINT chk_document_ocr_status;

ALTER TABLE document ADD CONSTRAINT chk_document_ocr_status CHECK (ocr_status IN (
    'NOT_APPLICABLE','PENDING','IN_PROGRESS','DONE','FAILED','SKIPPED'
));
