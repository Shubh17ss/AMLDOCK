-- Platform Console > Issues: problems any signed-in user reports through "Report issue !" in the
-- app's top bar. Listed for ROOT across every reporting entity and marked resolved there.
--
-- The reporter's name, email and role are copied onto the row so it still reads correctly after
-- the user is renamed or removed; the user, entity and branch ids are links only and go null with
-- what they point at, so no deletion is ever blocked by an issue.
CREATE TABLE platform_issue (
    id                  BIGSERIAL PRIMARY KEY,
    raised_by_user_id   BIGINT,
    raised_by_name      VARCHAR(255),
    raised_by_email     VARCHAR(255) NOT NULL,
    raised_by_role      VARCHAR(32)  NOT NULL,
    real_estate_firm_id BIGINT,
    firm_branch_id      BIGINT,
    page_path           VARCHAR(500),
    description         TEXT         NOT NULL,
    status              VARCHAR(16)  NOT NULL DEFAULT 'OPEN',
    resolved_at         TIMESTAMPTZ,
    resolved_by_user_id BIGINT,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_pi_raiser   FOREIGN KEY (raised_by_user_id)   REFERENCES app_user(id)         ON DELETE SET NULL,
    CONSTRAINT fk_pi_firm     FOREIGN KEY (real_estate_firm_id) REFERENCES real_estate_firm(id) ON DELETE SET NULL,
    CONSTRAINT fk_pi_branch   FOREIGN KEY (firm_branch_id)      REFERENCES firm_branch(id)      ON DELETE SET NULL,
    CONSTRAINT fk_pi_resolver FOREIGN KEY (resolved_by_user_id) REFERENCES app_user(id)         ON DELETE SET NULL,
    CONSTRAINT chk_pi_status  CHECK (status IN ('OPEN','RESOLVED')),
    CONSTRAINT chk_pi_description CHECK (length(btrim(description)) >= 3)
);

CREATE INDEX idx_platform_issue_status_created ON platform_issue (status, created_at DESC);
