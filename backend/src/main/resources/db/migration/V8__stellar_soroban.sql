-- Stellar moves from classic assets over Horizon to the Soroban RWA token over Stellar RPC.

-- Wallets: Stellar gets its own wallet type (Ed25519 seed, G-address).
-- migration-safety: ack (re-created directly below with STELLAR added; no row is touched)
ALTER TABLE operator_wallet DROP CONSTRAINT chk_wallet_type;
ALTER TABLE operator_wallet ADD CONSTRAINT chk_wallet_type CHECK (type IN ('EVM','SOLANA','STARKNET','STELLAR'));

-- The STELLAR_ASSET standard becomes SOROBAN_RWA. A classic asset's "contract address" is its issuer account,
-- which is no Soroban contract, so existing Stellar deployments are marked FAILED. (No production data.)
-- migration-safety: ack (constraints are re-created directly below with SOROBAN_RWA instead of STELLAR_ASSET)
ALTER TABLE asset DROP CONSTRAINT chk_token_standard;
ALTER TABLE trade_listing DROP CONSTRAINT chk_trade_listing_token_standard;
ALTER TABLE trade_execution DROP CONSTRAINT chk_trade_execution_token_standard;
UPDATE asset SET token_standard = 'SOROBAN_RWA' WHERE token_standard = 'STELLAR_ASSET';
UPDATE trade_listing SET token_standard = 'SOROBAN_RWA' WHERE token_standard = 'STELLAR_ASSET';
UPDATE trade_execution SET token_standard = 'SOROBAN_RWA' WHERE token_standard = 'STELLAR_ASSET';
UPDATE asset_deployment SET deployment_status = 'FAILED' WHERE chain = 'STELLAR';
ALTER TABLE asset ADD CONSTRAINT chk_token_standard CHECK (
        token_standard IN (
            'ERC20','ERC721','ERC1155','ERC3643','CONF_ERC20','CONF_ERC3643',
            'SPL','SPL_2022','STARKNET_ERC20','SOROBAN_RWA','CANTON_TOKEN',
            'ERC3525','ERC4626','ERC7540',
            'STARKNET_ERC3525',
            'DAML_BOND_FIXED','DAML_BOND_FLOATING','DAML_BOND_ZERO',
            'SPL_2022_BOND','SPL_2022_CONFIDENTIAL'
        )
    );
ALTER TABLE trade_listing ADD CONSTRAINT chk_trade_listing_token_standard CHECK (
        token_standard IN (
            'ERC20','ERC721','ERC1155','ERC3643','CONF_ERC20','CONF_ERC3643',
            'SPL','SPL_2022','STARKNET_ERC20','SOROBAN_RWA','CANTON_TOKEN',
            'ERC3525','ERC4626','ERC7540',
            'STARKNET_ERC3525',
            'DAML_BOND_FIXED','DAML_BOND_FLOATING','DAML_BOND_ZERO',
            'SPL_2022_BOND','SPL_2022_CONFIDENTIAL'
        )
    );
ALTER TABLE trade_execution ADD CONSTRAINT chk_trade_execution_token_standard CHECK (
        token_standard IN (
            'ERC20','ERC721','ERC1155','ERC3643','CONF_ERC20','CONF_ERC3643',
            'SPL','SPL_2022','STARKNET_ERC20','SOROBAN_RWA','CANTON_TOKEN',
            'ERC3525','ERC4626','ERC7540',
            'STARKNET_ERC3525',
            'DAML_BOND_FIXED','DAML_BOND_FLOATING','DAML_BOND_ZERO',
            'SPL_2022_BOND','SPL_2022_CONFIDENTIAL'
        )
    );

-- Indexer: Horizon paging tokens mean nothing to Stellar RPC, so the Horizon positions are dropped.
DELETE FROM indexer_deployment_cursor WHERE indexer_type = 'STELLAR_HORIZON';
DELETE FROM indexer_state WHERE indexer_type = 'STELLAR_HORIZON';
-- migration-safety: ack (re-created directly below with STELLAR_RPC; the STELLAR_HORIZON rows are deleted above)
ALTER TABLE indexer_deployment_cursor DROP CONSTRAINT chk_indexer_deployment_cursor_type;
ALTER TABLE indexer_deployment_cursor ADD CONSTRAINT chk_indexer_deployment_cursor_type
    CHECK (indexer_type IN ('STELLAR_RPC','CANTON_STREAM','SOLANA_POLL'));
-- migration-safety: ack (re-created directly below with STELLAR_RPC instead of STELLAR_HORIZON)
ALTER TABLE indexer_state DROP CONSTRAINT chk_indexer_type;
ALTER TABLE indexer_state ADD CONSTRAINT chk_indexer_type CHECK (indexer_type IN (
    'GRAPH_NODE','SOLANA_POLL','CANTON_STREAM','STARKNET_POLL','STELLAR_RPC'));

-- Chain endpoints: Stellar RPC instead of Horizon. There is no public mainnet RPC of the SDF, so the
-- mainnet row (disabled) names an unusable placeholder until an operator configures a provider.
UPDATE chain_config SET rpc_url = 'https://soroban-testnet.stellar.org'
    WHERE chain_type = 'STELLAR' AND rpc_url = 'https://horizon-testnet.stellar.org';
UPDATE chain_config SET rpc_url = 'https://configure-a-stellar-rpc-provider.invalid', enabled = false
    WHERE chain_type = 'STELLAR' AND rpc_url = 'https://horizon.stellar.org';
-- The node pool's rows copied from those endpoints (V1) follow them; the mainnet one is removed.
UPDATE rpc_node SET url = 'https://soroban-testnet.stellar.org' WHERE url = 'https://horizon-testnet.stellar.org';
DELETE FROM rpc_node WHERE url = 'https://horizon.stellar.org';
