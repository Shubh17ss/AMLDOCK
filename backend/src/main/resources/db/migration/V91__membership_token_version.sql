-- Audit finding 18: ending someone's sessions in one reporting entity must not end them in another.
--
-- app_user.token_version (V61) covers the whole account, so an officer of one entity who switched a
-- shared member's seat off signed that person out of every other entity they serve. Each access
-- token now also names the seat it was minted from and that seat's version (claims "mid", "mv"), and
-- JwtAuthenticationFilter compares both. Changing one seat bumps only its own version.
--
-- A constant NOT NULL default is a metadata-only change on Postgres 11+: no table rewrite.
ALTER TABLE firm_membership ADD COLUMN token_version INT NOT NULL DEFAULT 0;
