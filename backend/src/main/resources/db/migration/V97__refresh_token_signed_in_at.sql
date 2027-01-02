-- A session ends a fixed time after signing in (SESSION_MAX_DAYS), however often it is renewed.
--
-- Renewing replaces the refresh token, so issued_at only says when the last renewal was. This is
-- when the person signed in, copied from each token to the one that replaces it.
--
-- The default stays: it lets an instance still running the previous version insert during a deploy.
ALTER TABLE refresh_token ADD COLUMN signed_in_at TIMESTAMPTZ NOT NULL DEFAULT NOW();

-- When existing sessions began was never recorded; their last renewal is the closest known time.
-- Only live ones matter, and the table keeps every token ever issued.
UPDATE refresh_token SET signed_in_at = issued_at
WHERE revoked_at IS NULL AND expires_at > NOW();
