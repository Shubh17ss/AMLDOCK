-- Platform Console > Notify: a notice from the platform admin (ROOT) to every active user - a known
-- bug, planned maintenance - delivered twice: by email, through an outbox drained like
-- deal_notification, and as a banner in the app until each user dismisses it or ROOT ends it.
--
-- Every link to a user goes null or disappears with that user, so no announcement ever blocks a
-- user's deletion. The sender's name and each recipient's address are copied for the same reason
-- the issue and query tables copy them.
CREATE TABLE announcement (
    id                 BIGSERIAL PRIMARY KEY,
    title              VARCHAR(150) NOT NULL,
    message            TEXT         NOT NULL,
    created_by_user_id BIGINT,
    created_by_name    VARCHAR(255),
    banner_until       TIMESTAMPTZ,
    banner_ended_at    TIMESTAMPTZ,
    recipient_count    INT          NOT NULL DEFAULT 0,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_ann_creator FOREIGN KEY (created_by_user_id) REFERENCES app_user(id) ON DELETE SET NULL,
    CONSTRAINT chk_ann_title   CHECK (length(btrim(title)) >= 3),
    CONSTRAINT chk_ann_message CHECK (length(btrim(message)) >= 3)
);

-- The email outbox: one row per recipient, claimed with FOR UPDATE SKIP LOCKED.
CREATE TABLE announcement_delivery (
    id                BIGSERIAL PRIMARY KEY,
    announcement_id   BIGINT       NOT NULL,
    recipient_user_id BIGINT,
    recipient_email   VARCHAR(255) NOT NULL,
    recipient_name    VARCHAR(255),
    status            VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    attempt_count     INT          NOT NULL DEFAULT 0,
    next_attempt_at   TIMESTAMPTZ           DEFAULT NOW(),
    claimed_at        TIMESTAMPTZ,
    sent_at           TIMESTAMPTZ,
    error             TEXT,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_ann_del_announcement FOREIGN KEY (announcement_id)   REFERENCES announcement(id) ON DELETE CASCADE,
    CONSTRAINT fk_ann_del_recipient    FOREIGN KEY (recipient_user_id) REFERENCES app_user(id)     ON DELETE SET NULL,
    CONSTRAINT chk_ann_del_status CHECK (status IN ('PENDING','IN_PROGRESS','SENT','FAILED'))
);

CREATE INDEX idx_ann_delivery_due   ON announcement_delivery (next_attempt_at, id) WHERE status = 'PENDING';
CREATE INDEX idx_ann_delivery_stale ON announcement_delivery (claimed_at, id)      WHERE status = 'IN_PROGRESS';
CREATE INDEX idx_ann_delivery_announcement ON announcement_delivery (announcement_id, status);

-- Who has closed which banner. Server-side, so a dismissal holds on every device.
CREATE TABLE announcement_dismissal (
    announcement_id BIGINT      NOT NULL,
    user_id         BIGINT      NOT NULL,
    dismissed_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (announcement_id, user_id),
    CONSTRAINT fk_ann_dis_announcement FOREIGN KEY (announcement_id) REFERENCES announcement(id) ON DELETE CASCADE,
    CONSTRAINT fk_ann_dis_user         FOREIGN KEY (user_id)         REFERENCES app_user(id)     ON DELETE CASCADE
);
