-- Registry smart accounts (crypto-agility phase 7).
--
--  * A smart account is deployed on one chain, so its wallet names that chain.
--  * The account refuses a signed operation whose nonce it has seen. Consecutive numbers share a storage slot on
--    chain, so they come from a sequence rather than at random.

ALTER TABLE operator_wallet ADD COLUMN account_chain_config_id UUID REFERENCES chain_config (id);
ALTER TABLE operator_wallet ADD CONSTRAINT chk_wallet_account_chain CHECK (
    (account_model = 'SMART_ACCOUNT_4337') = (account_chain_config_id IS NOT NULL));

CREATE SEQUENCE smart_account_execution_nonce_seq;
