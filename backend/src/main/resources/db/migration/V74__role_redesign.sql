-- Role redesign (see nz.amldock.user.Role):
--   AML_SUPPORT_OFFICER → new. Identical to AML_COMPLIANCE_OFFICER in all but name: firm-level,
--                         firm, no branch.
--   FINANCE             → moves from firm-level to branch-level: added to each branch separately.
--   AUDIT               → moves from platform-wide (no firm) to branch-level. One account can be
--                         an auditor in several branches and several reporting entities.
--
-- And one account may now hold a membership in several branches of the same entity, one role per
-- branch. The single (user, firm) uniqueness becomes one row per firm-level seat and one row per
-- branch seat. MembershipService keeps an account from mixing firm-level and branch rows in one
-- entity; that is a rule over several rows, which a CHECK cannot express.
--
-- No data migration: no account holds FINANCE or AUDIT yet. Asserted rather than assumed, so a
-- database that does have one fails here loudly instead of halfway through a constraint.

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM app_user WHERE role IN ('AUDIT', 'FINANCE'))
       OR EXISTS (SELECT 1 FROM firm_membership WHERE role IN ('AUDIT', 'FINANCE')) THEN
        RAISE EXCEPTION 'V74: AUDIT or FINANCE accounts exist; move them to branch memberships by hand first';
    END IF;
END $$;

ALTER TABLE firm_membership DROP CONSTRAINT uq_firm_membership_user_firm;
CREATE UNIQUE INDEX uq_firm_membership_user_firm_seat
    ON firm_membership (app_user_id, real_estate_firm_id) WHERE firm_branch_id IS NULL;
CREATE UNIQUE INDEX uq_firm_membership_user_branch
    ON firm_membership (app_user_id, firm_branch_id) WHERE firm_branch_id IS NOT NULL;
-- Every membership of one account in one entity: the user list, the report's branch set.
CREATE INDEX idx_firm_membership_user_firm ON firm_membership (app_user_id, real_estate_firm_id);

ALTER TABLE firm_membership DROP CONSTRAINT chk_firm_membership_role_links;
ALTER TABLE firm_membership
    ADD CONSTRAINT chk_firm_membership_role_links CHECK (
        (role IN ('AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER', 'SENIOR_MANAGER')
            AND firm_branch_id IS NULL)
     OR (role IN ('SALES_MANAGER', 'AGENT', 'AGENT_PA', 'ADMIN', 'FINANCE', 'AUDIT')
            AND firm_branch_id IS NOT NULL)
    );

ALTER TABLE app_user DROP CONSTRAINT chk_app_user_role;
ALTER TABLE app_user
    ADD CONSTRAINT chk_app_user_role CHECK (role IN (
        'ROOT',
        'AML_COMPLIANCE_OFFICER',
        'AML_SUPPORT_OFFICER',
        'SENIOR_MANAGER',
        'SALES_MANAGER',
        'AGENT',
        'AGENT_PA',
        'ADMIN',
        'AUDIT',
        'FINANCE'
    ));

ALTER TABLE app_user DROP CONSTRAINT chk_app_user_role_links;
ALTER TABLE app_user
    ADD CONSTRAINT chk_app_user_role_links CHECK (
        (role = 'ROOT'
            AND real_estate_firm_id IS NULL
            AND firm_branch_id IS NULL)
     OR (role IN ('AML_COMPLIANCE_OFFICER', 'AML_SUPPORT_OFFICER', 'SENIOR_MANAGER')
            AND real_estate_firm_id IS NOT NULL
            AND firm_branch_id IS NULL)
     OR (role IN ('SALES_MANAGER', 'AGENT', 'AGENT_PA', 'ADMIN', 'FINANCE', 'AUDIT')
            AND real_estate_firm_id IS NOT NULL
            AND firm_branch_id IS NOT NULL)
    );
