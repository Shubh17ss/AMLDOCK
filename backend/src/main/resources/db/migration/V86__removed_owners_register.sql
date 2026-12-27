-- The Beneficial Owners register (CDD > Beneficial Owners) also lists owners who are no longer on a
-- deal but were in a verified version of it. See IndividualQuery.registerPage.
--
-- Finding them by comparing every version with every deal costs the size of the platform, so they
-- are marked as they go. removed_firm_id is set on one row per removed owner, their newest version
-- copy, and holds the reporting entity as V56 and V85 do: the partial index below is then exactly
-- one firm's removed owners, in the order the register lists them. Kept by triggers and not mapped
-- by Hibernate, for the reasons given in V56.
ALTER TABLE deal_version_node ADD COLUMN removed_firm_id BIGINT REFERENCES real_estate_firm (id);

-- An owner's version copies, newest first: what marking one reads.
CREATE INDEX idx_deal_version_node_source ON deal_version_node (source_node_id, id DESC);

-- Owners already gone. One added back and removed again is one identity under two ids; the newest
-- copy stands for both.
UPDATE deal_version_node vn
   SET removed_firm_id = gone.firm
  FROM (SELECT DISTINCT ON (v.deal_id, COALESCE(c.identity_key::text, c.source_node_id::text))
               c.id, fb.real_estate_firm_id AS firm
          FROM deal_version_node c
          JOIN deal_version v ON v.id = c.deal_version_id
          JOIN deal d ON d.id = v.deal_id
          JOIN firm_branch fb ON fb.id = d.firm_branch_id
         WHERE NOT EXISTS (SELECT 1 FROM ownership_node n WHERE n.id = c.source_node_id)
         ORDER BY v.deal_id, COALESCE(c.identity_key::text, c.source_node_id::text), c.id DESC) gone
 WHERE vn.id = gone.id;

CREATE FUNCTION ownership_node_mark_removed() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  marked BIGINT;
  marked_version BIGINT;
BEGIN
  -- Never in a version: nothing to list, and an earlier removal of the same owner stays marked.
  SELECT id, deal_version_id INTO marked, marked_version
    FROM deal_version_node WHERE source_node_id = OLD.id ORDER BY id DESC LIMIT 1;
  IF marked IS NULL THEN RETURN NULL; END IF;

  UPDATE deal_version_node SET removed_firm_id = OLD.real_estate_firm_id WHERE id = marked;
  UPDATE deal_version_node c SET removed_firm_id = NULL
    FROM deal_version v
   WHERE v.id = c.deal_version_id
     AND v.deal_id = (SELECT m.deal_id FROM deal_version m WHERE m.id = marked_version)
     AND c.identity_key = OLD.identity_key
     AND c.removed_firm_id IS NOT NULL
     AND c.id <> marked;
  RETURN NULL;
END $$;

CREATE TRIGGER trg_ownership_node_mark_removed
  AFTER DELETE ON ownership_node
  FOR EACH ROW EXECUTE FUNCTION ownership_node_mark_removed();

-- A deal moved to another branch, or a branch to another firm, takes its removed owners with it.
CREATE FUNCTION deal_sync_removed_owner_firm() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  UPDATE deal_version_node c
     SET removed_firm_id = (SELECT fb.real_estate_firm_id FROM firm_branch fb WHERE fb.id = NEW.firm_branch_id)
    FROM deal_version v
   WHERE v.id = c.deal_version_id AND v.deal_id = NEW.id AND c.removed_firm_id IS NOT NULL;
  RETURN NULL;
END $$;

CREATE TRIGGER trg_deal_sync_removed_owner_firm
  AFTER UPDATE OF firm_branch_id ON deal
  FOR EACH ROW WHEN (OLD.firm_branch_id IS DISTINCT FROM NEW.firm_branch_id)
  EXECUTE FUNCTION deal_sync_removed_owner_firm();

CREATE FUNCTION firm_branch_sync_removed_owner_firm() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  UPDATE deal_version_node c
     SET removed_firm_id = NEW.real_estate_firm_id
    FROM deal_version v
    JOIN deal d ON d.id = v.deal_id
   WHERE v.id = c.deal_version_id AND d.firm_branch_id = NEW.id AND c.removed_firm_id IS NOT NULL;
  RETURN NULL;
END $$;

CREATE TRIGGER trg_firm_branch_sync_removed_owner_firm
  AFTER UPDATE OF real_estate_firm_id ON firm_branch
  FOR EACH ROW WHEN (OLD.real_estate_firm_id IS DISTINCT FROM NEW.real_estate_firm_id)
  EXECUTE FUNCTION firm_branch_sync_removed_owner_firm();

CREATE INDEX idx_deal_version_node_removed ON deal_version_node (removed_firm_id, source_node_id DESC)
    WHERE removed_firm_id IS NOT NULL;
