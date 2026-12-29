-- V89: ties a sign-in code to the request that asked for it.
--
-- Codes, attempts and limits used to be found by (user, purpose) alone, so anyone who knew an
-- email address could spend that account's guesses and requests and keep its owner out. Now the
-- request that starts a sign-in gets back a random challenge, and only a guess that carries it can
-- reach the code. The limits count per requester as well as per account.
--
-- Both columns are NULL on an EMAIL_CHANGE code, whose caller is already signed in, and on sign-in
-- codes issued before this migration. Those can no longer be used: they last ten minutes, and the
-- person asks for a new one.

ALTER TABLE otp_code ADD COLUMN challenge_hash VARCHAR(64);   -- sha256 hex; the raw value is never stored
ALTER TABLE otp_code ADD COLUMN requester      VARCHAR(64);   -- client network: IPv4 address or IPv6 /64

CREATE UNIQUE INDEX uq_otp_code_challenge ON otp_code (challenge_hash) WHERE challenge_hash IS NOT NULL;

-- Serves the rolling-window counts.
CREATE INDEX idx_otp_code_user_purpose_created ON otp_code (user_id, purpose, created_at);
