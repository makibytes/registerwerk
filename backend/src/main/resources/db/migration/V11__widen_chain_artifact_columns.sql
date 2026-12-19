-- Chain artefacts are not all 0x-hex of a fixed width. A Solana signature (also the transaction id) is 86-88
-- base58 characters, a Solana mint 43-44, a Stellar contract id 56, a Canton contract id a long package-qualified
-- string; a smart-account (ERC-1271) or post-quantum signature is far longer than the 65 bytes of an ECDSA
-- signature. blockchain_transaction still had the EVM widths, so recording a Solana admin operation failed with
-- "value too long for type character varying(66)". Widening a varchar limit rewrites no rows.

-- Same widths as token_transfer.tx_hash and (since V9) asset_deployment.contract_address.
ALTER TABLE blockchain_transaction ALTER COLUMN tx_hash TYPE VARCHAR(128);
ALTER TABLE blockchain_transaction ALTER COLUMN replaced_by_tx_hash TYPE VARCHAR(128);
ALTER TABLE blockchain_transaction ALTER COLUMN mined_tx_hash TYPE VARCHAR(128);
ALTER TABLE blockchain_transaction ALTER COLUMN contract_address TYPE VARCHAR(300);

-- The detached signature of a dApp manifest: an ERC-1271 smart-account signature (a 2-owner Safe is 130 bytes,
-- 262 hex characters) or a post-quantum one (ML-DSA-65 is 3,309 bytes) does not fit 200 characters.
ALTER TABLE dapp_version ALTER COLUMN manifest_signature TYPE TEXT;
