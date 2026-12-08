-- Evidence renewal of the audit trail (in the manner of RFC 4998 evidence records): from time to time, and whenever
-- the policy moves to other algorithms, every anchor, the previous renewal and the chain tip are hashed into a Merkle
-- tree whose root is signed with the current algorithms and, with a timestamp authority, timestamped. A signature
-- whose algorithm is later declared broken, or whose key is later marked compromised, still counts when a renewal
-- made before covers it.
CREATE TABLE audit_evidence_renewal (
    renewal_no      BIGINT PRIMARY KEY CHECK (renewal_no > 0),
    renewed_at      TIMESTAMPTZ NOT NULL,
    reason          VARCHAR(20) NOT NULL CHECK (reason IN ('SCHEDULED', 'POLICY', 'MANUAL')),
    -- Hash of the tree (algorithm id of the crypto module, for example sha384).
    digest_alg      VARCHAR(20) NOT NULL,
    -- The anchors covered, in leaf order.
    anchor_ids      UUID[] NOT NULL,
    tip_sequence_no BIGINT,
    tip_entry_hash  BYTEA,
    merkle_root     BYTEA NOT NULL,
    -- RWS2 signature (purpose audit-anchor) over the renewal statement.
    sig             BYTEA NOT NULL,
    -- RFC 3161 token over the statement and the signature, when a timestamp authority is configured.
    timestamp_token BYTEA,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_audit_evidence_renewal_tip CHECK ((tip_sequence_no IS NULL) = (tip_entry_hash IS NULL))
);

CREATE OR REPLACE FUNCTION audit_evidence_renewal_immutable()
    RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'audit_evidence_renewal rows are immutable. Operation: %', TG_OP;
END;
$$;

CREATE TRIGGER trg_audit_evidence_renewal_immutable
    BEFORE UPDATE OR DELETE ON audit_evidence_renewal
    FOR EACH ROW EXECUTE FUNCTION audit_evidence_renewal_immutable();

-- Like the anchors: the runtime login appends, never rewrites.
-- migration-safety: ack (a REVOKE on a table created in this migration; it removes privileges, no data)
REVOKE UPDATE, DELETE, TRUNCATE ON audit_evidence_renewal FROM registerwerk_app;
