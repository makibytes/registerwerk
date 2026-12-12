-- Wallet, key and role are three things (crypto-agility phase 5).
--
--  * operator_wallet is an account: it gets an account model (an EOA today; a smart account, a Starknet account
--    class and so on when a chain ships them), and the type check goes, because the registry in the application
--    names the types and the account models a chain supports.
--  * wallet_key lists the keys of an account, each with its own algorithm, custody and role. The primary key
--    mirrors what operator_wallet already says about its custody; recovery and cosigner keys are recorded beside it.
--  * wallet_chain_default is per (chain, role): a chain no longer has one key that deploys, owns, mints, signs
--    claims and runs the ecosystem registries, but a default wallet per role.

-- ── account model ────────────────────────────────────────────────────────────────────────────────────────────
ALTER TABLE operator_wallet ADD COLUMN account_model VARCHAR(30);
UPDATE operator_wallet SET account_model = CASE type
    WHEN 'EVM'      THEN 'EOA'
    WHEN 'SOLANA'   THEN 'SOLANA_ACCOUNT'
    WHEN 'STARKNET' THEN 'STARKNET_ACCOUNT'
    WHEN 'STELLAR'  THEN 'STELLAR_ACCOUNT'
    WHEN 'CANTON'   THEN 'CANTON_PARTY'
    ELSE 'EOA' END;
ALTER TABLE operator_wallet ALTER COLUMN account_model SET NOT NULL;
ALTER TABLE operator_wallet ADD CONSTRAINT chk_wallet_account_model CHECK (account_model IN
    ('EOA', 'SMART_ACCOUNT_4337', 'STARKNET_ACCOUNT', 'SOLANA_ACCOUNT', 'STELLAR_ACCOUNT', 'CANTON_PARTY'));

-- The wallet type is validated by the application (OperatorWallet.WalletType), so that a chain type is not a
-- schema change. Opaque custody (PKCS#11, KMS) is no longer an EVM-only matter: an Ed25519 key can sit in a
-- token or a cloud KMS too.
-- migration-safety: ack (the type check is replaced by validation in the wallet module)
ALTER TABLE operator_wallet DROP CONSTRAINT chk_wallet_type;
-- migration-safety: ack (re-created below without the EVM restriction; existing rows satisfy it)
ALTER TABLE operator_wallet DROP CONSTRAINT chk_wallet_custody_reference;
ALTER TABLE operator_wallet ADD CONSTRAINT chk_wallet_custody_reference CHECK (
    (custody_type = 'SOFTWARE' AND type <> 'CANTON' AND keystore_path IS NOT NULL AND key_reference IS NULL)
    OR
    (custody_type IN ('PKCS11','KMS') AND type <> 'CANTON' AND keystore_path IS NULL AND key_reference IS NOT NULL)
    OR
    (custody_type = 'PARTICIPANT' AND type = 'CANTON' AND keystore_path IS NULL AND key_reference IS NOT NULL)
);

-- ── keys of an account ───────────────────────────────────────────────────────────────────────────────────────
CREATE TABLE wallet_key (
    id           UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    wallet_id    UUID         NOT NULL REFERENCES operator_wallet(id) ON DELETE CASCADE,
    -- Stable id of the signature algorithm (crypto.api.AlgorithmId), e.g. ecdsa-secp256k1 or ed25519.
    key_type     VARCHAR(40)  NOT NULL,
    -- Where the private key lives. EXTERNAL: held elsewhere and only recorded here (a cold recovery key).
    custody_type VARCHAR(20)  NOT NULL,
    -- Keystore path (SOFTWARE), PKCS#11 alias, KMS key version, or a free reference for EXTERNAL.
    key_ref      VARCHAR(255),
    -- The public key as the algorithm encodes it, when known. The account address identifies it otherwise.
    public_key   BYTEA,
    role         VARCHAR(20)  NOT NULL,
    state        VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by   UUID,
    retired_at   TIMESTAMPTZ,
    CONSTRAINT chk_wallet_key_role    CHECK (role IN ('PRIMARY', 'RECOVERY', 'COSIGNER')),
    CONSTRAINT chk_wallet_key_state   CHECK (state IN ('ACTIVE', 'RETIRED', 'COMPROMISED')),
    CONSTRAINT chk_wallet_key_custody CHECK (custody_type IN ('SOFTWARE', 'PKCS11', 'KMS', 'PARTICIPANT', 'EXTERNAL')),
    CONSTRAINT chk_wallet_key_retired CHECK ((state = 'ACTIVE') = (retired_at IS NULL))
);
CREATE INDEX idx_wallet_key_wallet ON wallet_key (wallet_id);
-- An account signs with exactly one primary key at a time.
CREATE UNIQUE INDEX uq_wallet_key_primary ON wallet_key (wallet_id) WHERE role = 'PRIMARY' AND state = 'ACTIVE';

-- Every existing account has one primary key. A Canton party has none of its own: its participant holds the keys.
INSERT INTO wallet_key (wallet_id, key_type, custody_type, key_ref, role, state, created_at, created_by)
SELECT id,
       CASE type WHEN 'EVM' THEN 'ecdsa-secp256k1' WHEN 'STARKNET' THEN 'stark-ecdsa' ELSE 'ed25519' END,
       custody_type,
       COALESCE(keystore_path, key_reference),
       'PRIMARY', 'ACTIVE', created_at, created_by
  FROM operator_wallet
 WHERE type <> 'CANTON';

-- ── defaults per chain and role ──────────────────────────────────────────────────────────────────────────────
-- DEPLOYER           sends contract-creating transactions
-- TOKEN_ADMIN        owns the token contracts
-- TOKEN_AGENT        mints, burns, freezes, forces transfers
-- CLAIM_ISSUER       signs ONCHAINID claims and manages identities
-- ECOSYSTEM_OPERATOR runs the org, permission and dApp registries
-- PAYMASTER_VOUCHER  signs gas-sponsorship vouchers
-- GAS_PAYER          pays gas for transactions it holds no authority over
-- migration-safety: ack (the key changes from the chain to the chain and the role; every row is kept)
ALTER TABLE wallet_chain_default DROP CONSTRAINT wallet_chain_default_pkey;
ALTER TABLE wallet_chain_default ADD COLUMN role VARCHAR(30) NOT NULL DEFAULT 'DEPLOYER';

-- Until now one wallet held every role, so every role starts out with the wallet that was the chain's default.
-- The claim and ecosystem roles exist on EVM chains only.
INSERT INTO wallet_chain_default (chain_config_id, role, wallet_id, updated_at, updated_by)
SELECT d.chain_config_id, r.role, d.wallet_id, d.updated_at, d.updated_by
  FROM wallet_chain_default d
  JOIN chain_config c ON c.id = d.chain_config_id
  JOIN (VALUES ('TOKEN_ADMIN', FALSE), ('TOKEN_AGENT', FALSE), ('GAS_PAYER', FALSE),
               ('CLAIM_ISSUER', TRUE), ('ECOSYSTEM_OPERATOR', TRUE)) AS r(role, evm_only)
    ON (NOT r.evm_only OR c.chain_type = 'EVM')
 WHERE d.role = 'DEPLOYER';

-- migration-safety: ack (the DEPLOYER default only labelled the rows that existed before roles; every insert names its role from here on, and the primary key below is the guard)
ALTER TABLE wallet_chain_default ALTER COLUMN role DROP DEFAULT;
ALTER TABLE wallet_chain_default ADD PRIMARY KEY (chain_config_id, role);
ALTER TABLE wallet_chain_default ADD CONSTRAINT chk_wallet_chain_default_role CHECK (role IN
    ('DEPLOYER', 'TOKEN_ADMIN', 'TOKEN_AGENT', 'CLAIM_ISSUER', 'ECOSYSTEM_OPERATOR', 'PAYMASTER_VOUCHER', 'GAS_PAYER'));
