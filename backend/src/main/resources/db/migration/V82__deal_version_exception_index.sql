-- The CDD Exceptions register keeps every exception a verified version recorded, whatever the owner's
-- status is now. This holds only those rows, by the owner they were frozen from and newest version
-- first, which is how the register picks them (IndividualQuery.exceptionPage). The live half has the
-- same kind of index from V57 (idx_ownership_node_exception).
CREATE INDEX IF NOT EXISTS idx_deal_version_node_exception
    ON deal_version_node (source_node_id, id DESC) WHERE verification_status = 'VERIFIED_WITH_EXCEPTION';
