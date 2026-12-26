-- Two more registers read past versions off a short, firm-keyed list, as V85 and V86 set up for PEPs
-- and Beneficial Owners. See IndividualQuery.registerPage.

-- ===== A. The removed mark follows the owner, not the row ==================================
--
-- V86 marked an owner's newest version copy when they were deleted, and left the register to skip
-- anyone since added back (a new row with the same identity_key). That check ran against live owners
-- on every read, and the planner sometimes answered it by scanning every owner on the platform
-- (380 ms at 500k deals). It is settled here on write instead: a mark now means "this owner is not on
-- the deal", so the register only has to read marks.

-- Gone: mark the newest version copy of this owner on this deal, whichever row of theirs it was
-- frozen from, unless another live row on the deal is still the same owner.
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
  UPDATE deal_version_node SET removed_firm_id = OLD.real_estate_firm_id
   WHERE id = (SELECT c.id FROM deal_version_node c
                 JOIN deal_version v ON v.id = c.deal_version_id
                WHERE v.deal_id = this_deal AND c.identity_key = OLD.identity_key
                ORDER BY c.id DESC LIMIT 1);
  RETURN NULL;
END $$;

-- Added back: clear it. On identity_key too, in case a row takes on its identity after it is created.
CREATE FUNCTION ownership_node_clear_removed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  UPDATE deal_version_node c SET removed_firm_id = NULL
    FROM deal_version v, ownership_structure s
   WHERE c.identity_key = NEW.identity_key AND c.removed_firm_id IS NOT NULL
     AND v.id = c.deal_version_id
     AND s.id = NEW.ownership_structure_id AND s.deal_id = v.deal_id;
  RETURN NULL;
END $$;

CREATE TRIGGER trg_ownership_node_clear_removed
  AFTER INSERT ON ownership_node
  FOR EACH ROW EXECUTE FUNCTION ownership_node_clear_removed();

-- Guarded: Hibernate writes every mapped column on each save (see V57).
CREATE TRIGGER trg_ownership_node_identity_clear_removed
  AFTER UPDATE OF identity_key ON ownership_node
  FOR EACH ROW WHEN (OLD.identity_key IS DISTINCT FROM NEW.identity_key)
  EXECUTE FUNCTION ownership_node_clear_removed();

-- Marked by V86 and already back.
UPDATE deal_version_node c SET removed_firm_id = NULL
  FROM deal_version v
 WHERE v.id = c.deal_version_id AND c.removed_firm_id IS NOT NULL
   AND EXISTS (SELECT 1 FROM ownership_node n
                 JOIN ownership_structure s ON s.id = n.ownership_structure_id
                WHERE s.deal_id = v.deal_id AND n.identity_key = c.identity_key);

-- ===== B. Overseas Residents: owners since removed from the deal ==========================
--
-- V86 marks a removed owner's newest version copy with their firm. removed_overseas adds whether
-- that copy has them overseas, by the rule V71 applies to the live owner: a person's country of
-- residence, or an entity's jurisdiction, recorded and other than the reporting entity's own. Read
-- from the version, not the live owner as they were when deleted, because the version is what the
-- register shows.
ALTER TABLE deal_version_node ADD COLUMN removed_overseas BOOLEAN NOT NULL DEFAULT false;

-- Derived whenever the mark is set, moved or cleared, so every path above carries over.
CREATE FUNCTION deal_version_node_set_removed_overseas() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  country VARCHAR;
BEGIN
  IF NEW.removed_firm_id IS NULL THEN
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
      country <> (SELECT f.country FROM real_estate_firm f WHERE f.id = NEW.removed_firm_id), false);
  RETURN NEW;
END $$;

CREATE TRIGGER trg_deal_version_node_set_removed_overseas
  BEFORE UPDATE OF removed_firm_id ON deal_version_node
  FOR EACH ROW EXECUTE FUNCTION deal_version_node_set_removed_overseas();

-- Owners already marked: setting the mark to itself derives the flag.
UPDATE deal_version_node SET removed_firm_id = removed_firm_id WHERE removed_firm_id IS NOT NULL;

-- A reporting entity that changes country changes who is overseas to it.
CREATE FUNCTION firm_country_sync_removed_overseas() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  UPDATE deal_version_node SET removed_firm_id = removed_firm_id WHERE removed_firm_id = NEW.id;
  RETURN NULL;
END $$;

CREATE TRIGGER trg_firm_country_sync_removed_overseas
  AFTER UPDATE OF country ON real_estate_firm
  FOR EACH ROW WHEN (OLD.country IS DISTINCT FROM NEW.country)
  EXECUTE FUNCTION firm_country_sync_removed_overseas();

CREATE INDEX idx_deal_version_node_removed_overseas ON deal_version_node (removed_firm_id, source_node_id DESC)
    WHERE removed_overseas;

-- ===== C. CDD Exceptions: one firm's past exceptions ======================================
--
-- V82 indexed the exceptions versions hold, but across every firm: the register read all of them to
-- keep one firm's. exception_firm_id is set on just those rows (a version copy's status never
-- changes), so its index holds one firm's exceptions and nothing else.
ALTER TABLE deal_version_node ADD COLUMN exception_firm_id BIGINT REFERENCES real_estate_firm (id);

UPDATE deal_version_node vn
   SET exception_firm_id = fb.real_estate_firm_id
  FROM deal_version v
  JOIN deal d ON d.id = v.deal_id
  JOIN firm_branch fb ON fb.id = d.firm_branch_id
 WHERE v.id = vn.deal_version_id
   AND vn.verification_status = 'VERIFIED_WITH_EXCEPTION';

CREATE FUNCTION deal_version_node_set_exception_firm() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  SELECT fb.real_estate_firm_id INTO NEW.exception_firm_id
    FROM deal_version v
    JOIN deal d ON d.id = v.deal_id
    JOIN firm_branch fb ON fb.id = d.firm_branch_id
   WHERE v.id = NEW.deal_version_id;
  RETURN NEW;
END $$;

CREATE TRIGGER trg_deal_version_node_set_exception_firm
  BEFORE INSERT ON deal_version_node
  FOR EACH ROW WHEN (NEW.verification_status = 'VERIFIED_WITH_EXCEPTION')
  EXECUTE FUNCTION deal_version_node_set_exception_firm();

-- A deal moved to another branch, or a branch to another firm, takes its exceptions with it.
CREATE FUNCTION deal_sync_exception_firm() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  UPDATE deal_version_node c
     SET exception_firm_id = (SELECT fb.real_estate_firm_id FROM firm_branch fb WHERE fb.id = NEW.firm_branch_id)
    FROM deal_version v
   WHERE v.id = c.deal_version_id AND v.deal_id = NEW.id AND c.exception_firm_id IS NOT NULL;
  RETURN NULL;
END $$;

CREATE TRIGGER trg_deal_sync_exception_firm
  AFTER UPDATE OF firm_branch_id ON deal
  FOR EACH ROW WHEN (OLD.firm_branch_id IS DISTINCT FROM NEW.firm_branch_id)
  EXECUTE FUNCTION deal_sync_exception_firm();

CREATE FUNCTION firm_branch_sync_exception_firm() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  UPDATE deal_version_node c
     SET exception_firm_id = NEW.real_estate_firm_id
    FROM deal_version v
    JOIN deal d ON d.id = v.deal_id
   WHERE v.id = c.deal_version_id AND d.firm_branch_id = NEW.id AND c.exception_firm_id IS NOT NULL;
  RETURN NULL;
END $$;

CREATE TRIGGER trg_firm_branch_sync_exception_firm
  AFTER UPDATE OF real_estate_firm_id ON firm_branch
  FOR EACH ROW WHEN (OLD.real_estate_firm_id IS DISTINCT FROM NEW.real_estate_firm_id)
  EXECUTE FUNCTION firm_branch_sync_exception_firm();

CREATE INDEX idx_deal_version_node_exception_firm
    ON deal_version_node (exception_firm_id, source_node_id DESC, id DESC)
    WHERE exception_firm_id IS NOT NULL;
