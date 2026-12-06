-- The RPC fallback indexer for EVM chains without a Graph Node or Chaincache.

-- migration-safety: ack (re-created directly below with EVM_RPC added; no row is touched)
ALTER TABLE indexer_state DROP CONSTRAINT chk_indexer_type;
ALTER TABLE indexer_state ADD CONSTRAINT chk_indexer_type CHECK (indexer_type IN (
    'GRAPH_NODE','SOLANA_POLL','CANTON_STREAM','STARKNET_POLL','STELLAR_RPC','EVM_RPC'));

-- Its per-deployment positions.
-- migration-safety: ack (re-created directly below with EVM_RPC added; no row is touched)
ALTER TABLE indexer_deployment_cursor DROP CONSTRAINT chk_indexer_deployment_cursor_type;
ALTER TABLE indexer_deployment_cursor ADD CONSTRAINT chk_indexer_deployment_cursor_type
    CHECK (indexer_type IN ('STELLAR_RPC','CANTON_STREAM','SOLANA_POLL','EVM_RPC'));
