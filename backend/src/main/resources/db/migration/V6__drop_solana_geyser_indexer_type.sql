-- SOLANA_GEYSER was never implemented: Solana is indexed by polling (SOLANA_POLL).
-- Such a row could only be an operator's placeholder with no cursor an indexer would resume from.
DELETE FROM indexer_state WHERE indexer_type = 'SOLANA_GEYSER';

-- migration-safety: ack (re-created directly below without SOLANA_GEYSER, whose rows are deleted above)
ALTER TABLE indexer_state DROP CONSTRAINT chk_indexer_type;
ALTER TABLE indexer_state ADD CONSTRAINT chk_indexer_type CHECK (indexer_type IN (
    'GRAPH_NODE','SOLANA_POLL','CANTON_STREAM','STARKNET_POLL','STELLAR_HORIZON'));
