-- Fhenix and Inco are removed. Registerwerk's confidential contracts are written for Zama's fhEVM,
-- which neither network runs, so no token standard could be deployed to them.
-- Only configuration rows are deleted (rpc_node rows cascade). Anything else that refers to one of these
-- chains, such as a deployment, makes this migration fail, on purpose.
DELETE FROM indexer_state
WHERE chain_config_id IN (SELECT id FROM chain_config
                          WHERE identifier IN ('FHENIX_MAINNET','FHENIX_HELIUM','INCO_MAINNET','INCO_RIVEST'));
DELETE FROM chain_config
WHERE identifier IN ('FHENIX_MAINNET','FHENIX_HELIUM','INCO_MAINNET','INCO_RIVEST');

-- migration-safety: ack (re-created directly below without FHENIX/INCO; adding it fails if any row still names them)
ALTER TABLE asset DROP CONSTRAINT chk_asset_chain;
ALTER TABLE asset ADD CONSTRAINT chk_asset_chain CHECK (
    chain IS NULL OR chain IN (
        'ETHEREUM','POLYGON','BASE','SOLANA','ARBITRUM','AVALANCHE','OPTIMISM','STARKNET','STELLAR','CANTON'));

-- migration-safety: ack (re-created directly below without FHENIX/INCO; adding it fails if any row still names them)
ALTER TABLE asset_deployment DROP CONSTRAINT chk_chain;
ALTER TABLE asset_deployment ADD CONSTRAINT chk_chain CHECK (
    chain IN (
        'ETHEREUM','POLYGON','BASE','SOLANA','ARBITRUM','AVALANCHE','OPTIMISM','STARKNET','STELLAR','CANTON'));

-- migration-safety: ack (re-created directly below without FHENIX/INCO; adding it fails if any row still names them)
ALTER TABLE trade_listing DROP CONSTRAINT chk_trade_listing_chain;
ALTER TABLE trade_listing ADD CONSTRAINT chk_trade_listing_chain CHECK (
    chain IS NULL OR chain IN (
        'ETHEREUM','POLYGON','BASE','SOLANA','ARBITRUM','AVALANCHE','OPTIMISM','STARKNET','STELLAR','CANTON'));

-- migration-safety: ack (re-created directly below without FHENIX/INCO; adding it fails if any row still names them)
ALTER TABLE trade_execution DROP CONSTRAINT chk_trade_execution_chain;
ALTER TABLE trade_execution ADD CONSTRAINT chk_trade_execution_chain CHECK (
    chain IS NULL OR chain IN (
        'ETHEREUM','POLYGON','BASE','SOLANA','ARBITRUM','AVALANCHE','OPTIMISM','STARKNET','STELLAR','CANTON'));
