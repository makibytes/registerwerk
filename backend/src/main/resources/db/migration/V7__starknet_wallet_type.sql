-- Starknet operator wallets hold a STARK-curve key and sign for an account contract.
-- migration-safety: ack (re-created directly below with STARKNET added; no row is touched)
ALTER TABLE operator_wallet DROP CONSTRAINT chk_wallet_type;
ALTER TABLE operator_wallet ADD CONSTRAINT chk_wallet_type CHECK (type IN ('EVM','SOLANA','STARKNET'));
