-- Chain crypto capabilities and the emergency switch (crypto-agility phase 6).
--
--  * chain_crypto_capability says, per chain, which account models and signature schemes Registerwerk can use there and
--    in what state: ACTIVE (the backend has an adapter and the operator allows it), PLANNED and POSSIBLE (named so the
--    wallet screens can show what a chain will need), DISABLED (the operator switched it off). A Starknet account
--    class hash belongs to a capability, not to the whole deployment.
--  * crypto_algorithm_override is the break-glass: while an algorithm is declared BROKEN, on-chain signing with it is
--    refused, except for the time-limited window two administrators open (to freeze or pause tokens, for example).
CREATE TABLE chain_crypto_capability (
    id                 UUID PRIMARY KEY,
    chain_config_id    UUID         NOT NULL REFERENCES chain_config (id) ON DELETE CASCADE,
    -- operator_wallet.account_model: EOA, SMART_ACCOUNT_4337, STARKNET_ACCOUNT, ... validated by the application.
    account_model      VARCHAR(30)  NOT NULL,
    -- Algorithm id of the crypto registry, for example ecdsa-secp256k1, ed25519, stark-ecdsa, falcon-512, ml-dsa-65.
    scheme             VARCHAR(40)  NOT NULL,
    status             VARCHAR(10)  NOT NULL,
    -- Starknet only: the Sierra class hash of the account this scheme deploys.
    account_class_hash VARCHAR(80),
    note               VARCHAR(500),
    updated_by         UUID,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_chain_crypto_capability UNIQUE (chain_config_id, account_model, scheme),
    CONSTRAINT chk_chain_crypto_capability_status CHECK (status IN ('ACTIVE', 'PLANNED', 'POSSIBLE', 'DISABLED'))
);

CREATE TABLE crypto_algorithm_override (
    id          UUID PRIMARY KEY,
    algorithm   VARCHAR(40)  NOT NULL,
    reason      VARCHAR(500) NOT NULL,
    granted_by  UUID         NOT NULL,
    approved_by UUID,
    granted_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at  TIMESTAMPTZ  NOT NULL,
    revoked_at  TIMESTAMPTZ,
    revoked_by  UUID,
    CONSTRAINT chk_crypto_algorithm_override_window CHECK (expires_at > granted_at)
);

-- At most one open window per algorithm: a second grant while one is open is refused by the application, and this
-- index keeps two concurrent grants from both succeeding.
CREATE UNIQUE INDEX uq_crypto_algorithm_override_open ON crypto_algorithm_override (algorithm) WHERE revoked_at IS NULL;
