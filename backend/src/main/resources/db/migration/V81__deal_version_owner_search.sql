-- The owner picker also finds owners who are only in an older verified version of a deal: removed
-- or renamed after it was reopened, so gone from ownership_node but still in deal_version_node.

-- Name search over the version copies, as V54 does for the live owners.
CREATE INDEX IF NOT EXISTS idx_deal_version_node_name_trgm
    ON deal_version_node USING gin (display_name gin_trgm_ops);

-- Who the owner is across deals (V62), kept on the version copy too: a copy made from an old
-- version then still links to the same person's or entity's verifications elsewhere, even when
-- the live owner has been deleted.
--
-- Nullable: an owner deleted before this migration left no key behind to copy. A copy made from
-- such a row starts an identity of its own, as an owner added by hand does.
ALTER TABLE deal_version_node ADD COLUMN identity_key UUID;

UPDATE deal_version_node vn
   SET identity_key = n.identity_key
  FROM ownership_node n
 WHERE n.id = vn.source_node_id;
