-- Canton (CIP-0056) support.

-- A Canton operator wallet is a party of a Canton participant, which holds its keys (custody PARTICIPANT;
-- key_reference names the chain whose participant hosts it). Party ids are up to 255 characters.
ALTER TABLE operator_wallet ALTER COLUMN address TYPE VARCHAR(255);

-- migration-safety: ack (replaces the wallet type and custody checks with supersets plus Canton)
ALTER TABLE operator_wallet DROP CONSTRAINT chk_wallet_type;
ALTER TABLE operator_wallet ADD CONSTRAINT chk_wallet_type
    CHECK (type IN ('EVM','SOLANA','STARKNET','STELLAR','CANTON'));
-- migration-safety: ack (re-created below with PARTICIPANT)
ALTER TABLE operator_wallet DROP CONSTRAINT chk_wallet_custody_type;
ALTER TABLE operator_wallet ADD CONSTRAINT chk_wallet_custody_type
    CHECK (custody_type IN ('SOFTWARE','PKCS11','KMS','PARTICIPANT'));
-- migration-safety: ack (re-created below; existing rows satisfy it)
ALTER TABLE operator_wallet DROP CONSTRAINT chk_wallet_custody_reference;
ALTER TABLE operator_wallet ADD CONSTRAINT chk_wallet_custody_reference CHECK (
    (custody_type = 'SOFTWARE' AND type <> 'CANTON' AND keystore_path IS NOT NULL AND key_reference IS NULL)
    OR
    (custody_type IN ('PKCS11','KMS') AND type = 'EVM' AND keystore_path IS NULL AND key_reference IS NOT NULL)
    OR
    (custody_type = 'PARTICIPANT' AND type = 'CANTON' AND keystore_path IS NULL AND key_reference IS NOT NULL)
);

-- A Canton deployment's contract address is its instrument address "<admin party>#<asset id>"; indexed
-- transfers and register positions name parties.
ALTER TABLE asset_deployment ALTER COLUMN contract_address TYPE VARCHAR(300);
ALTER TABLE token_transfer ALTER COLUMN contract_address TYPE VARCHAR(300);
ALTER TABLE token_transfer ALTER COLUMN from_address TYPE VARCHAR(255);
ALTER TABLE token_transfer ALTER COLUMN to_address TYPE VARCHAR(255);
ALTER TABLE asset_holder ALTER COLUMN wallet_address TYPE VARCHAR(255);
ALTER TABLE asset_holder_position_history ALTER COLUMN wallet_address TYPE VARCHAR(255);
ALTER TABLE register_statement ALTER COLUMN wallet_address TYPE VARCHAR(255);
ALTER TABLE asset_redemption_burn ALTER COLUMN wallet_address TYPE VARCHAR(255);
ALTER TABLE trade_execution ALTER COLUMN wallet_address TYPE VARCHAR(255);
ALTER TABLE company_trader_wallet_default ALTER COLUMN wallet_address TYPE VARCHAR(255);
ALTER TABLE wallet_control_proof ALTER COLUMN wallet_address TYPE VARCHAR(255);
ALTER TABLE address_endpoint ALTER COLUMN address TYPE VARCHAR(255);

-- Ledger API v2 calls it the user (formerly application) id. A blank synchronizer lets the participant
-- choose; the seeded aliases named no real synchronizer.
ALTER TABLE chain_config RENAME COLUMN application_id TO user_id;
UPDATE chain_config SET synchronizer_id = NULL
 WHERE chain_type = 'CANTON' AND synchronizer_id IN ('global-synchronizer','dev-synchronizer');

-- Canton deployments made before the registry package recorded a bond contract id (which never fitted)
-- instead of an instrument address; there is no instrument to operate on.
UPDATE asset_deployment SET deployment_status = 'FAILED'
 WHERE chain = 'CANTON' AND (contract_address IS NULL OR position('#' IN contract_address) = 0);

-- Holdings are now indexed by their instrument address; snapshots of the earlier format are unusable.
-- migration-safety: ack (derived index data, rebuilt by the indexer from the ledger)
DELETE FROM canton_holding_snapshot;
ALTER TABLE canton_holding_snapshot ALTER COLUMN instrument TYPE VARCHAR(300);
