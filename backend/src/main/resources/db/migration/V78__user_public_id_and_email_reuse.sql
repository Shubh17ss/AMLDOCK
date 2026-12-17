-- A 6-digit User ID for every account, and an email that may be reused once its holder is inactive.
--
-- Until now the address was the account's identity: unique in the table (V1's UNIQUE, and V68's
-- case-insensitive uq_app_user_email_lower), so a company mailbox handed from a leaver to their
-- replacement could not be onboarded as a new person — the replacement would inherit the leaver's
-- account, name and history. The account's identity is now its User ID (public_id); the address
-- is only how its holder signs in.
--
-- The rule that remains is the one sign-in needs: an address resolves to at most one *active*
-- account. That is a uniqueness over a subset of rows, which a partial unique index states exactly.
-- app_user.is_active is "active somewhere" (V68, kept by MembershipService.syncAccount), so this is
-- "two people can never both be live on one address", whatever entities they are in.
--
-- public_id is shown to users and searched by; the numeric id stays the primary key and what every
-- foreign key and API path uses. 6 digits, the first never 0, so it keeps its length wherever it is
-- written as a number: 900,000 values. New rows get theirs from the application (UserPublicIds);
-- this fills in the existing ones, drawing again on a clash.

ALTER TABLE app_user ADD COLUMN public_id VARCHAR(6);

DO $$
DECLARE
    r         RECORD;
    candidate VARCHAR(6);
BEGIN
    FOR r IN SELECT id FROM app_user ORDER BY id LOOP
        LOOP
            candidate := (100000 + floor(random() * 900000))::INT::TEXT;
            EXIT WHEN NOT EXISTS (SELECT 1 FROM app_user WHERE public_id = candidate);
        END LOOP;
        UPDATE app_user SET public_id = candidate WHERE id = r.id;
    END LOOP;
END $$;

ALTER TABLE app_user ALTER COLUMN public_id SET NOT NULL;
-- A fallback for rows written outside the application (fixtures, hand-run SQL). The application
-- always sets its own, drawn against the table; this one is not, and on the rare clash the unique
-- index below refuses the insert rather than letting two accounts share an ID.
ALTER TABLE app_user ALTER COLUMN public_id SET DEFAULT (100000 + floor(random() * 900000))::INT::TEXT;
CREATE UNIQUE INDEX uq_app_user_public_id ON app_user (public_id);

-- The address is no longer unique on its own.
ALTER TABLE app_user DROP CONSTRAINT IF EXISTS app_user_email_key;
DROP INDEX IF EXISTS uq_app_user_email_lower;

-- At most one active account per address (case-insensitive, as every lookup compares).
CREATE UNIQUE INDEX uq_app_user_active_email_lower ON app_user (lower(email)) WHERE is_active;
-- Every account on an address, active or not: onboarding's "was this address used before?".
CREATE INDEX idx_app_user_email_lower ON app_user (lower(email));
