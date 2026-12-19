-- Holder key migration (crypto-agility phase 8).
--
--  * holder_key_migration: a holder moves the register position of a wallet whose key can no longer be trusted to a new
--    wallet. The holder is proven by an identity check, never by the old key. The register entry keeps its identity and
--    attributes; only its wallet address changes, once the chain has moved.
--  * holder_key_migration_item: one per (register entry, deployment), or one without a deployment for a register-only
--    position.
--  * register_divergence_case: an on-chain movement the registry did not submit, from a wallet that is being migrated or
--    on a chain whose holder signature scheme is declared broken.
--  * register_divergence_watch: since when movements are watched for a broken scheme, so that transfers made while the
--    scheme was still trusted are not reported.
CREATE TABLE holder_key_migration (
    id                   UUID PRIMARY KEY,
    legal_entity_id      UUID          NOT NULL REFERENCES legal_entity (id),
    old_wallet_address   VARCHAR(255)  NOT NULL,
    new_wallet_address   VARCHAR(255)  NOT NULL,
    reason               VARCHAR(1000) NOT NULL,
    status               VARCHAR(12)   NOT NULL,
    -- SIGNATURE: the holder signed with the new wallet. NONE: filed by the operator, or no verifier for the chain.
    new_wallet_proof     VARCHAR(10)   NOT NULL,
    requested_by         UUID,
    requested_by_role    VARCHAR(40),
    requested_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    identity_method      VARCHAR(30),
    identity_evidence    VARCHAR(1000),
    identity_verified_by UUID,
    identity_verified_at TIMESTAMPTZ,
    approved_by          UUID,
    second_approver_id   UUID,
    approved_at          TIMESTAMPTZ,
    completed_at         TIMESTAMPTZ,
    closed_reason        VARCHAR(1000),
    version              BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT chk_holder_key_migration_status
        CHECK (status IN ('REQUESTED', 'VERIFIED', 'IN_PROGRESS', 'COMPLETED', 'REJECTED', 'CANCELLED')),
    CONSTRAINT chk_holder_key_migration_proof CHECK (new_wallet_proof IN ('SIGNATURE', 'NONE')),
    CONSTRAINT chk_holder_key_migration_wallets CHECK (lower(old_wallet_address) <> lower(new_wallet_address))
);
CREATE UNIQUE INDEX uq_holder_key_migration_open_old ON holder_key_migration (lower(old_wallet_address))
    WHERE status IN ('REQUESTED', 'VERIFIED', 'IN_PROGRESS');
CREATE UNIQUE INDEX uq_holder_key_migration_open_new ON holder_key_migration (lower(new_wallet_address))
    WHERE status IN ('REQUESTED', 'VERIFIED', 'IN_PROGRESS');
CREATE INDEX idx_holder_key_migration_entity ON holder_key_migration (legal_entity_id, requested_at DESC);

CREATE TABLE holder_key_migration_item (
    id                  UUID PRIMARY KEY,
    migration_id        UUID           NOT NULL REFERENCES holder_key_migration (id) ON DELETE CASCADE,
    asset_id            UUID           NOT NULL REFERENCES asset (id),
    holder_id           UUID           NOT NULL REFERENCES asset_holder (id),
    -- The temporary entry (nominal 0) that lets the chain move to the new wallet before the register entry follows.
    successor_holder_id UUID REFERENCES asset_holder (id),
    deployment_id       UUID REFERENCES asset_deployment (id),
    mode                VARCHAR(10)    NOT NULL,
    status              VARCHAR(12)    NOT NULL,
    amount              NUMERIC(96, 18),
    freeze_tx_id        UUID,
    transfer_tx_id      UUID,
    tx_hash             VARCHAR(128),
    note                VARCHAR(1000),
    CONSTRAINT chk_holder_key_migration_item_mode CHECK (mode IN ('TRANSFER', 'MANUAL', 'REGISTER')),
    CONSTRAINT chk_holder_key_migration_item_status
        CHECK (status IN ('PENDING', 'PREPARING', 'SUBMITTED', 'CONFIRMED', 'DONE'))
);
CREATE INDEX idx_holder_key_migration_item_migration ON holder_key_migration_item (migration_id);
CREATE INDEX idx_holder_key_migration_item_asset ON holder_key_migration_item (asset_id);

CREATE TABLE register_divergence_case (
    id                UUID PRIMARY KEY,
    deployment_id     UUID          NOT NULL REFERENCES asset_deployment (id),
    asset_id          UUID          NOT NULL REFERENCES asset (id),
    tx_hash           VARCHAR(128)  NOT NULL,
    log_index         INTEGER       NOT NULL,
    from_address      VARCHAR(255)  NOT NULL,
    to_address        VARCHAR(255),
    amount            NUMERIC(96, 18),
    occurred_at       TIMESTAMPTZ   NOT NULL,
    detection_reason  VARCHAR(20)   NOT NULL,
    migration_id      UUID REFERENCES holder_key_migration (id),
    status            VARCHAR(10)   NOT NULL,
    -- What the automatic pause did: the transaction, or why the token was not paused.
    pause_outcome     VARCHAR(500),
    opened_at         TIMESTAMPTZ   NOT NULL DEFAULT now(),
    resolved_at       TIMESTAMPTZ,
    resolved_by       UUID,
    resolution        VARCHAR(1000),
    CONSTRAINT chk_register_divergence_reason CHECK (detection_reason IN ('MIGRATING_WALLET', 'BROKEN_SCHEME')),
    CONSTRAINT chk_register_divergence_status CHECK (status IN ('OPEN', 'RESOLVED'))
);
CREATE UNIQUE INDEX uq_register_divergence_transfer
    ON register_divergence_case (deployment_id, tx_hash, log_index, lower(from_address));
CREATE INDEX idx_register_divergence_status ON register_divergence_case (status, opened_at DESC);

CREATE TABLE register_divergence_watch (
    algorithm VARCHAR(40) PRIMARY KEY,
    since     TIMESTAMPTZ NOT NULL
);
