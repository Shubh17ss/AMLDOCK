-- An owner's verification trail also reads the verified versions of deals they are no longer on,
-- found by who they are across deals (VerificationTrailService).
CREATE INDEX IF NOT EXISTS idx_deal_version_node_identity
    ON deal_version_node (identity_key) WHERE identity_key IS NOT NULL;
