-- The CDD registers (Beneficial Owners, Overseas Residents, CDD Exceptions, PEPs) are read one branch
-- at a time: the app does not open until a branch is chosen. Their rows carried only the reporting
-- entity (V56, V85 to V87), so a branch's page read the whole firm's rows and asked the deal behind
-- each one which branch it was on. They now carry the branch, and the indexes lead with it.
--
-- On current owners the firm stays beside it: the owner picker and the management report read the
-- whole firm. On past rows and PEP results the branch replaces the firm, as only the registers read
-- them. That is one value to keep right instead of two, and one a branch changing firm leaves alone.
--
-- Copied from deal.firm_branch_id, kept by triggers and not mapped by Hibernate, as in V56. No
-- foreign key: the deal's own already stands behind it, and another would be checked against these
-- tables each time a branch is deleted.
--
-- Writes every owner row once. Like V56 and V57: a maintenance window on a large table.

-- ===== A. Current owners ==================================================================

-- Rebuilt below, after the rows are written.
DROP INDEX idx_ownership_node_overseas;
DROP INDEX idx_ownership_node_no_residence;
DROP INDEX idx_ownership_node_exception;

ALTER TABLE ownership_node ADD COLUMN firm_branch_id BIGINT;

UPDATE ownership_node n
   SET firm_branch_id = d.firm_branch_id
  FROM ownership_structure s
  JOIN deal d ON d.id = s.deal_id
 WHERE s.id = n.ownership_structure_id;

-- V71's function, with the branch. Its trigger already fires when the deal moves (V56's
-- deal_sync_owner_firm writes real_estate_firm_id), within the same firm too.
CREATE OR REPLACE FUNCTION ownership_node_set_firm() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_firm_country VARCHAR;
BEGIN
  SELECT d.firm_branch_id, fb.real_estate_firm_id, f.country
    INTO NEW.firm_branch_id, NEW.real_estate_firm_id, v_firm_country
    FROM ownership_structure s
    JOIN deal d ON d.id = s.deal_id
    JOIN firm_branch fb ON fb.id = d.firm_branch_id
    JOIN real_estate_firm f ON f.id = fb.real_estate_firm_id
   WHERE s.id = NEW.ownership_structure_id;
  IF NEW.node_type = 'INDIVIDUAL' THEN
    NEW.residence_country := (SELECT bo.country_of_residence FROM beneficial_owner bo
                               WHERE bo.id = NEW.beneficial_owner_id);
  ELSE
    NEW.residence_country := NEW.jurisdiction_country;
  END IF;
  NEW.is_overseas := coalesce(NEW.residence_country IS NOT NULL AND NEW.residence_country <> v_firm_country, false);
  RETURN NEW;
END $$;

CREATE INDEX idx_ownership_node_branch_id ON ownership_node (firm_branch_id, id DESC);
CREATE INDEX idx_ownership_node_overseas ON ownership_node (firm_branch_id, id DESC) WHERE is_overseas;
CREATE INDEX idx_ownership_node_no_residence ON ownership_node (firm_branch_id, id DESC)
    WHERE node_type = 'INDIVIDUAL' AND residence_country IS NULL;
CREATE INDEX idx_ownership_node_exception ON ownership_node (firm_branch_id, id DESC)
    WHERE verification_status = 'VERIFIED_WITH_EXCEPTION';

-- ===== B. Past rows and PEP results: the firm's triggers go ===============================

DROP TRIGGER trg_deal_sync_pep_firm ON deal;
DROP TRIGGER trg_deal_sync_removed_owner_firm ON deal;
DROP TRIGGER trg_deal_sync_exception_firm ON deal;
DROP TRIGGER trg_firm_branch_sync_pep_firm ON firm_branch;
DROP TRIGGER trg_firm_branch_sync_removed_owner_firm ON firm_branch;
DROP TRIGGER trg_firm_branch_sync_exception_firm ON firm_branch;
DROP TRIGGER trg_pep_check_set_firm ON pep_check;
DROP TRIGGER trg_deal_version_pep_check_set_firm ON deal_version_pep_check;
DROP TRIGGER trg_deal_version_node_set_exception_firm ON deal_version_node;
DROP TRIGGER trg_deal_version_node_set_removed_overseas ON deal_version_node;
DROP FUNCTION deal_sync_pep_firm();
DROP FUNCTION deal_sync_removed_owner_firm();
DROP FUNCTION deal_sync_exception_firm();
DROP FUNCTION firm_branch_sync_pep_firm();
DROP FUNCTION firm_branch_sync_removed_owner_firm();
DROP FUNCTION firm_branch_sync_exception_firm();
DROP FUNCTION pep_check_set_firm();
DROP FUNCTION deal_version_pep_check_set_firm();
DROP FUNCTION deal_version_node_set_exception_firm();

-- ===== C. The branch in the firm's place ==================================================

ALTER TABLE deal_version_node
    ADD COLUMN removed_branch_id   BIGINT,
    ADD COLUMN exception_branch_id BIGINT;
ALTER TABLE pep_check ADD COLUMN firm_branch_id BIGINT;
ALTER TABLE deal_version_pep_check ADD COLUMN firm_branch_id BIGINT;

UPDATE deal_version_node c
   SET removed_branch_id   = CASE WHEN c.removed_firm_id IS NOT NULL THEN d.firm_branch_id END,
       exception_branch_id = CASE WHEN c.exception_firm_id IS NOT NULL THEN d.firm_branch_id END
  FROM deal_version v
  JOIN deal d ON d.id = v.deal_id
 WHERE v.id = c.deal_version_id
   AND (c.removed_firm_id IS NOT NULL OR c.exception_firm_id IS NOT NULL);

UPDATE pep_check c SET firm_branch_id = d.firm_branch_id FROM deal d WHERE d.id = c.deal_id;

UPDATE deal_version_pep_check c
   SET firm_branch_id = d.firm_branch_id
  FROM deal_version v
  JOIN deal d ON d.id = v.deal_id
 WHERE v.id = c.deal_version_id;

-- Their indexes go with them.
ALTER TABLE deal_version_node
    DROP COLUMN removed_firm_id,
    DROP COLUMN exception_firm_id;
ALTER TABLE pep_check DROP COLUMN real_estate_firm_id;
ALTER TABLE deal_version_pep_check DROP COLUMN real_estate_firm_id;

CREATE INDEX idx_deal_version_node_removed ON deal_version_node (removed_branch_id, source_node_id DESC)
    WHERE removed_branch_id IS NOT NULL;
CREATE INDEX idx_deal_version_node_removed_overseas ON deal_version_node (removed_branch_id, source_node_id DESC)
    WHERE removed_overseas;
CREATE INDEX idx_deal_version_node_exception_branch
    ON deal_version_node (exception_branch_id, source_node_id DESC, id DESC)
    WHERE exception_branch_id IS NOT NULL;
CREATE INDEX idx_pep_check_flagged_branch ON pep_check (firm_branch_id, ownership_node_id, id)
    WHERE status IN ('FAILED', 'OVERRIDDEN');
CREATE INDEX idx_deal_version_pep_check_flagged ON deal_version_pep_check (firm_branch_id, source_node_id, id DESC)
    WHERE status IN ('FAILED', 'OVERRIDDEN');

-- ===== D. Triggers that set it ============================================================

CREATE FUNCTION pep_check_set_branch() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  NEW.firm_branch_id := (SELECT d.firm_branch_id FROM deal d WHERE d.id = NEW.deal_id);
  RETURN NEW;
END $$;

CREATE TRIGGER trg_pep_check_set_branch
  BEFORE INSERT OR UPDATE OF deal_id ON pep_check
  FOR EACH ROW EXECUTE FUNCTION pep_check_set_branch();

-- By the live deal, not the branch the version froze: a version is as readable as its deal is now.
CREATE FUNCTION deal_version_pep_check_set_branch() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  NEW.firm_branch_id := (SELECT d.firm_branch_id FROM deal_version v JOIN deal d ON d.id = v.deal_id
                          WHERE v.id = NEW.deal_version_id);
  RETURN NEW;
END $$;

CREATE TRIGGER trg_deal_version_pep_check_set_branch
  BEFORE INSERT OR UPDATE OF deal_version_id ON deal_version_pep_check
  FOR EACH ROW EXECUTE FUNCTION deal_version_pep_check_set_branch();

CREATE FUNCTION deal_version_node_set_exception_branch() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  NEW.exception_branch_id := (SELECT d.firm_branch_id FROM deal_version v JOIN deal d ON d.id = v.deal_id
                               WHERE v.id = NEW.deal_version_id);
  RETURN NEW;
END $$;

CREATE TRIGGER trg_deal_version_node_set_exception_branch
  BEFORE INSERT ON deal_version_node
  FOR EACH ROW WHEN (NEW.verification_status = 'VERIFIED_WITH_EXCEPTION')
  EXECUTE FUNCTION deal_version_node_set_exception_branch();

-- V87's two, marking with the branch.
CREATE OR REPLACE FUNCTION ownership_node_mark_removed() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  this_deal BIGINT := (SELECT s.deal_id FROM ownership_structure s WHERE s.id = OLD.ownership_structure_id);
BEGIN
  -- The deal itself is being deleted, and its versions with it.
  IF this_deal IS NULL THEN RETURN NULL; END IF;
  IF EXISTS (SELECT 1 FROM ownership_node n
               JOIN ownership_structure s ON s.id = n.ownership_structure_id
              WHERE s.deal_id = this_deal AND n.identity_key = OLD.identity_key) THEN
    RETURN NULL;
  END IF;
  UPDATE deal_version_node SET removed_branch_id = OLD.firm_branch_id
   WHERE id = (SELECT c.id FROM deal_version_node c
                 JOIN deal_version v ON v.id = c.deal_version_id
                WHERE v.deal_id = this_deal AND c.identity_key = OLD.identity_key
                ORDER BY c.id DESC LIMIT 1);
  RETURN NULL;
END $$;

CREATE OR REPLACE FUNCTION ownership_node_clear_removed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  UPDATE deal_version_node c SET removed_branch_id = NULL
    FROM deal_version v, ownership_structure s
   WHERE c.identity_key = NEW.identity_key AND c.removed_branch_id IS NOT NULL
     AND v.id = c.deal_version_id
     AND s.id = NEW.ownership_structure_id AND s.deal_id = v.deal_id;
  RETURN NULL;
END $$;

CREATE OR REPLACE FUNCTION deal_version_node_set_removed_overseas() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  country VARCHAR;
BEGIN
  IF NEW.removed_branch_id IS NULL THEN
    NEW.removed_overseas := false;
    RETURN NEW;
  END IF;
  IF NEW.node_type = 'INDIVIDUAL' THEN
    country := (SELECT p.country_of_residence FROM deal_version_person p
                 WHERE p.deal_version_id = NEW.deal_version_id
                   AND p.source_beneficial_owner_id = NEW.beneficial_owner_id);
  ELSE
    country := NEW.jurisdiction_country;
  END IF;
  NEW.removed_overseas := coalesce(
      country <> (SELECT f.country FROM firm_branch fb JOIN real_estate_firm f ON f.id = fb.real_estate_firm_id
                   WHERE fb.id = NEW.removed_branch_id), false);
  RETURN NEW;
END $$;

CREATE TRIGGER trg_deal_version_node_set_removed_overseas
  BEFORE UPDATE OF removed_branch_id ON deal_version_node
  FOR EACH ROW EXECUTE FUNCTION deal_version_node_set_removed_overseas();

-- ===== E. Triggers that keep it ===========================================================

-- A deal moved to another branch takes its past rows and PEP results with it. (Its current owners:
-- V56's deal_sync_owner_firm.)
CREATE FUNCTION deal_sync_register_branch() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  UPDATE deal_version_node c
     SET removed_branch_id   = CASE WHEN c.removed_branch_id IS NOT NULL THEN NEW.firm_branch_id END,
         exception_branch_id = CASE WHEN c.exception_branch_id IS NOT NULL THEN NEW.firm_branch_id END
    FROM deal_version v
   WHERE v.id = c.deal_version_id AND v.deal_id = NEW.id
     AND (c.removed_branch_id IS NOT NULL OR c.exception_branch_id IS NOT NULL);
  UPDATE pep_check c SET firm_branch_id = NEW.firm_branch_id
    FROM ownership_node n
    JOIN ownership_structure s ON s.id = n.ownership_structure_id
   WHERE c.ownership_node_id = n.id AND s.deal_id = NEW.id;
  UPDATE deal_version_pep_check c SET firm_branch_id = NEW.firm_branch_id
    FROM deal_version v
   WHERE v.id = c.deal_version_id AND v.deal_id = NEW.id;
  RETURN NULL;
END $$;

CREATE TRIGGER trg_deal_sync_register_branch
  AFTER UPDATE OF firm_branch_id ON deal
  FOR EACH ROW WHEN (OLD.firm_branch_id IS DISTINCT FROM NEW.firm_branch_id)
  EXECUTE FUNCTION deal_sync_register_branch();

-- Who is overseas depends on the firm's country, so a branch changing firm, or a firm changing
-- country, derives it again. Setting the mark to itself does that.
CREATE FUNCTION firm_branch_sync_removed_overseas() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  UPDATE deal_version_node SET removed_branch_id = removed_branch_id WHERE removed_branch_id = NEW.id;
  RETURN NULL;
END $$;

CREATE TRIGGER trg_firm_branch_sync_removed_overseas
  AFTER UPDATE OF real_estate_firm_id ON firm_branch
  FOR EACH ROW WHEN (OLD.real_estate_firm_id IS DISTINCT FROM NEW.real_estate_firm_id)
  EXECUTE FUNCTION firm_branch_sync_removed_overseas();

CREATE OR REPLACE FUNCTION firm_country_sync_removed_overseas() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  UPDATE deal_version_node SET removed_branch_id = removed_branch_id
   WHERE removed_branch_id IN (SELECT fb.id FROM firm_branch fb WHERE fb.real_estate_firm_id = NEW.id);
  RETURN NULL;
END $$;
