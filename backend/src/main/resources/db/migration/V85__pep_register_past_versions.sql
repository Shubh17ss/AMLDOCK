-- The PEPs register (CDD > PEPs) also lists owners flagged in a past verified version: removed from
-- the deal since, or passed by a later check. See IndividualQuery.registerPage.
--
-- Both halves start from the flagged results, which are few (V80). Few across every firm is still
-- many times one firm's, though: at 500k deals the register read every firm's flagged results to
-- keep one firm's (230-260 ms a page). So the results carry their reporting entity, as owners have
-- since V56 and for the same reasons: kept by triggers, and not mapped by Hibernate.

ALTER TABLE pep_check ADD COLUMN real_estate_firm_id BIGINT REFERENCES real_estate_firm (id);
ALTER TABLE deal_version_pep_check ADD COLUMN real_estate_firm_id BIGINT REFERENCES real_estate_firm (id);

UPDATE pep_check c
   SET real_estate_firm_id = fb.real_estate_firm_id
  FROM deal d
  JOIN firm_branch fb ON fb.id = d.firm_branch_id
 WHERE d.id = c.deal_id;

UPDATE deal_version_pep_check c
   SET real_estate_firm_id = fb.real_estate_firm_id
  FROM deal_version v
  JOIN deal d ON d.id = v.deal_id
  JOIN firm_branch fb ON fb.id = d.firm_branch_id
 WHERE v.id = c.deal_version_id;

CREATE FUNCTION pep_check_set_firm() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  SELECT fb.real_estate_firm_id INTO NEW.real_estate_firm_id
    FROM deal d
    JOIN firm_branch fb ON fb.id = d.firm_branch_id
   WHERE d.id = NEW.deal_id;
  RETURN NEW;
END $$;

CREATE TRIGGER trg_pep_check_set_firm
  BEFORE INSERT OR UPDATE OF deal_id ON pep_check
  FOR EACH ROW EXECUTE FUNCTION pep_check_set_firm();

-- By the live deal, not the branch the version froze: a version is as readable as its deal is now.
CREATE FUNCTION deal_version_pep_check_set_firm() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  SELECT fb.real_estate_firm_id INTO NEW.real_estate_firm_id
    FROM deal_version v
    JOIN deal d ON d.id = v.deal_id
    JOIN firm_branch fb ON fb.id = d.firm_branch_id
   WHERE v.id = NEW.deal_version_id;
  RETURN NEW;
END $$;

CREATE TRIGGER trg_deal_version_pep_check_set_firm
  BEFORE INSERT OR UPDATE OF deal_version_id ON deal_version_pep_check
  FOR EACH ROW EXECUTE FUNCTION deal_version_pep_check_set_firm();

-- A deal moved to another branch, or a branch to another firm, takes its results with it.
CREATE FUNCTION deal_sync_pep_firm() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  firm BIGINT := (SELECT fb.real_estate_firm_id FROM firm_branch fb WHERE fb.id = NEW.firm_branch_id);
BEGIN
  UPDATE pep_check c SET real_estate_firm_id = firm
    FROM ownership_node n
    JOIN ownership_structure s ON s.id = n.ownership_structure_id
   WHERE c.ownership_node_id = n.id AND s.deal_id = NEW.id;
  UPDATE deal_version_pep_check c SET real_estate_firm_id = firm
    FROM deal_version v
   WHERE v.id = c.deal_version_id AND v.deal_id = NEW.id;
  RETURN NULL;
END $$;

CREATE TRIGGER trg_deal_sync_pep_firm
  AFTER UPDATE OF firm_branch_id ON deal
  FOR EACH ROW WHEN (OLD.firm_branch_id IS DISTINCT FROM NEW.firm_branch_id)
  EXECUTE FUNCTION deal_sync_pep_firm();

CREATE FUNCTION firm_branch_sync_pep_firm() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  UPDATE pep_check c SET real_estate_firm_id = NEW.real_estate_firm_id
    FROM deal d
   WHERE d.id = c.deal_id AND d.firm_branch_id = NEW.id;
  UPDATE deal_version_pep_check c SET real_estate_firm_id = NEW.real_estate_firm_id
    FROM deal_version v
    JOIN deal d ON d.id = v.deal_id
   WHERE v.id = c.deal_version_id AND d.firm_branch_id = NEW.id;
  RETURN NULL;
END $$;

CREATE TRIGGER trg_firm_branch_sync_pep_firm
  AFTER UPDATE OF real_estate_firm_id ON firm_branch
  FOR EACH ROW WHEN (OLD.real_estate_firm_id IS DISTINCT FROM NEW.real_estate_firm_id)
  EXECUTE FUNCTION firm_branch_sync_pep_firm();

-- One firm's flagged results, and nothing else.
CREATE INDEX idx_pep_check_flagged_firm ON pep_check (real_estate_firm_id, ownership_node_id, id)
    WHERE status IN ('FAILED', 'OVERRIDDEN');
CREATE INDEX idx_deal_version_pep_check_flagged ON deal_version_pep_check (real_estate_firm_id, source_node_id, id DESC)
    WHERE status IN ('FAILED', 'OVERRIDDEN');
