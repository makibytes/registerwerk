-- EwpgERC7540 now follows EIP-7540: the assets of a deposit request come from its owner (so there is no
-- separate payer, and a cancel refunds the owner), and a fulfilled request is claimable by its
-- controller. The registry can release an unclaimed claimable position on a legal basis; that release has
-- its own transaction and block identity so that reorg compensation of the fulfilment stays intact.
-- migration-safety: ack (payer_addr only mirrored EwpgERC7540.depositRequestPayer, which no longer exists; no production data)
ALTER TABLE vault_request DROP COLUMN payer_addr;

ALTER TABLE vault_request ADD COLUMN release_tx VARCHAR(80);
ALTER TABLE vault_request ADD COLUMN release_block_number BIGINT;
ALTER TABLE vault_request ADD COLUMN release_block_hash VARCHAR(128);
