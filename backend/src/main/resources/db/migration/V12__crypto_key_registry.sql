-- Registry of the keys the crypto module signs and verifies evidence with.
--
-- A signature names its key (RWS2 container: algorithm code + kid per leg), so a key can be rotated without breaking
-- the verification of anything it signed earlier. Only PUBLIC keys and a reference to where the private key lives
-- (a PKCS#11 URI, a KMS key version, ...) are stored here, never key material.
--
-- Rows are history: they are never deleted, and what makes a row "this key" cannot change. Only the lifecycle state
-- moves (PENDING -> ACTIVE -> VERIFY_ONLY, or any -> COMPROMISED).
CREATE TABLE crypto_key (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    kid              VARCHAR(128) NOT NULL,
    purpose          VARCHAR(40)  NOT NULL,
    algorithm        VARCHAR(40)  NOT NULL,
    provider         VARCHAR(20)  NOT NULL,
    key_ref          VARCHAR(512),
    public_key       BYTEA        NOT NULL,
    fingerprint      VARCHAR(100) NOT NULL,
    state            VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by       UUID,
    activated_at     TIMESTAMPTZ,
    verify_only_at   TIMESTAMPTZ,
    compromised_at   TIMESTAMPTZ,
    compromise_reason VARCHAR(500),
    version          BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uq_crypto_key_kid UNIQUE (kid),
    CONSTRAINT chk_crypto_key_state CHECK (state IN ('PENDING', 'ACTIVE', 'VERIFY_ONLY', 'COMPROMISED'))
);

-- At most one key signs new artefacts per purpose and algorithm.
CREATE UNIQUE INDEX uq_crypto_key_active ON crypto_key (purpose, algorithm) WHERE state = 'ACTIVE';
CREATE INDEX idx_crypto_key_purpose ON crypto_key (purpose, algorithm, state);

CREATE FUNCTION crypto_key_identity_is_immutable() RETURNS trigger AS $$
BEGIN
    IF NEW.kid IS DISTINCT FROM OLD.kid
       OR NEW.purpose IS DISTINCT FROM OLD.purpose
       OR NEW.algorithm IS DISTINCT FROM OLD.algorithm
       OR NEW.provider IS DISTINCT FROM OLD.provider
       OR NEW.key_ref IS DISTINCT FROM OLD.key_ref
       OR NEW.public_key IS DISTINCT FROM OLD.public_key
       OR NEW.fingerprint IS DISTINCT FROM OLD.fingerprint
       OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'crypto_key % is history: only its state may change', OLD.kid;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_crypto_key_identity_is_immutable
    BEFORE UPDATE ON crypto_key
    FOR EACH ROW EXECUTE FUNCTION crypto_key_identity_is_immutable();

-- The application never removes a key: old evidence has to stay checkable.
-- migration-safety: ack (a REVOKE on a table created in this migration; it removes a privilege, no data)
REVOKE DELETE, TRUNCATE ON crypto_key FROM registerwerk_app;
