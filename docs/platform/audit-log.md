---
title: Audit Log
description: Tamper-evident hash chain audit log — schema, integrity verification, and partition management.
---

# Audit Log

Audited application paths emit an `AuditEvent`; coverage is not yet proven for every state mutation.
The `audit_event` table is append-only, hash-chained, and PostgreSQL-partitioned by month. These are
technical controls only: completeness, retention, operational monitoring, and legal adequacy under
eWpG, GwG, DORA, or GDPR require separate evidence and external review.

---

## Schema

The relevant columns (the migrations in `backend/src/main/resources/db/migration/` are authoritative):

```sql
CREATE TABLE audit_event (
    id                UUID,
    event_type        VARCHAR,
    subject_type      VARCHAR,
    subject_id        UUID,
    actor_id          UUID,         -- NULL for system-initiated events
    actor_role        VARCHAR,
    payload           JSONB,
    occurred_at       TIMESTAMPTZ,  -- event time, captured at publish
    sequence_no       BIGINT,       -- from audit_event_seq, reserved under the chain-tip lock
    prev_hash         BYTEA,
    entry_hash        BYTEA,        -- SHA-384 from canon_version 3 (SHA-256 before)
    entry_sig         BYTEA,        -- hybrid Ed25519 + ML-DSA-65 from canon_version 3 (Ed25519 before)
    reverses_event_id UUID,
    correlation_id    UUID,
    canon_version     SMALLINT,     -- which envelope and algorithms the row uses
    recorded_at       TIMESTAMPTZ   -- insert time
) PARTITION BY RANGE (occurred_at);
```

---

## Hash chain

Each row carries:

- `prev_hash` — the `entry_hash` of the immediately preceding row (by `sequence_no`)
- `entry_hash` — `SHA-384(prev_hash ‖ canonical_json(row) ‖ sequence_no)`

The first event in the chain has no `prev_hash`.

```mermaid
graph LR
    E1["seq=1<br/>prev_hash=null<br/>entry_hash=H1"] --> E2["seq=2<br/>prev_hash=H1<br/>entry_hash=H2"]
    E2 --> E3["seq=3<br/>prev_hash=H2<br/>entry_hash=H3"]
    E3 --> En["seq=n<br/>prev_hash=H(n-1)<br/>entry_hash=Hn"]
```

**Tamper detection:** if a row is modified, its `entry_hash` no longer matches the recomputed hash. The verifier reports the first broken sequence number.

### Row versions and algorithms

| `canon_version` | Covers | Hash | Signature |
|---|---|---|---|
| 1 | event type, subject, payload | SHA-256 | Ed25519 |
| 2 | also actor, role, event time, correlation, reversal link and the version | SHA-256 | Ed25519 |
| 3 | as version 2 | SHA-384 | hybrid Ed25519 + ML-DSA-65 (both must verify) |
| 4 | as version 3 | SHA-384 | `RWS2` composite: one leg per algorithm, each naming its key; policy-driven |

New rows are version 4. Older rows keep verifying with their own algorithms. Once a version 3 or later row exists, **no older row may follow it**. Without this rule, someone able to forge Ed25519 alone (a future quantum computer) could rewrite the history as "old" rows. All backend instances must therefore be upgraded together: an old instance writing version 2 rows next to new ones breaks verification.

A version 3 signature is stored as `RWH1 ‖ Ed25519 (64 bytes) ‖ ML-DSA-65 (3309 bytes)`, about 3.4 kB per row. A version 4
signature is an `RWS2` container: it names the purpose, and for each leg the algorithm and the **key id**, so the signing
keys can be replaced in the middle of a chain without breaking older rows (see
[Crypto-agility](crypto-agility.md#the-audit-trail-on-the-module)). A version 4 row whose signature is not RWS2 is a
verification break: a signature cannot be re-labelled as an older format. Anchors use the same container.

### Signing keys

Set `registerwerk.audit.signing.provider`:

| Provider | Keys | Use |
|---|---|---|
| `AWS_KMS` | one `ECC_NIST_EDWARDS25519` and one `ML_DSA_65` key (`…aws-kms.ed25519-key-id`, `…ml-dsa-key-id`) | production |
| `GCP_KMS` | one `EC_SIGN_ED25519` and one `PQ_SIGN_ML_DSA_65` key version (`…gcp-kms.key-version`, `…ml-dsa-key-version`) | production |
| `ENV_VAR` | both derived from `…signing.seed` | development and tests only; refused in production mode |

The configured provider's public keys are registered in the key registry at start-up (the first key becomes the active
signing key; a different key waits for activation with step-up and a second approver). Replacing a key, marking it
compromised and the effect on old rows are described under [Crypto-agility](crypto-agility.md#the-audit-trail-on-the-module).
The audit keys may also live in a [PKCS#11 token](../operator/security/pkcs11-signing-keys.md), or be any registered
[AWS KMS or Cloud KMS key](../operator/security/kms-signing-keys.md) (for example an SLH-DSA key, once the policy for `audit-anchor` produces SLH-DSA): such keys
are registered and activated through the key registry rather than configured here.

Azure Key Vault offers neither algorithm; an Azure deployment can use keys in AWS or GCP. Verification runs inside the backend against the public keys, without calling the KMS. See [Post-quantum cryptography](post-quantum.md).

---

## Append-only enforcement

A PostgreSQL trigger on `audit_event` raises an exception on any `UPDATE` or `DELETE`:

```sql
CREATE TRIGGER audit_event_no_update_delete
BEFORE UPDATE OR DELETE ON audit_event
FOR EACH ROW EXECUTE FUNCTION raise_immutable_exception();
```

Even the database superuser cannot modify records without first disabling this trigger — which itself requires a break-glass procedure and generates a `pg_audit` log entry.

---

## Daily anchor

Every night `AuditAnchorService` signs the chain tip, `H(sequence_no ‖ entry_hash)` with the hash function of the anchored row, and stores it in the immutable table `audit_chain_anchor`. With `registerwerk.audit.anchor-sink=s3` the anchor is also written to an S3 bucket with Object Lock, so an attacker with database access cannot rewrite the anchor history. The verifier checks every anchor against the chain, so removing rows after an anchor was taken is detected.


## Evidence renewal

Signatures do not stay trustworthy forever: an algorithm can be broken, a key can leak. An evidence renewal (in the
manner of an RFC 4998 evidence record) keeps the older evidence standing:

- `AuditEvidenceRenewalService` hashes **every anchor, the previous renewal and the chain tip** into a Merkle tree
  (RFC 6962 layout, hash from the `audit-hash` policy), signs its root under the `audit-anchor` policy (RWS2, the
  algorithms the policy produces *now*) and, with a timestamp authority (`registerwerk.docsig.tsa-url`), has the
  statement and signature timestamped (RFC 3161). The record goes to the immutable table `audit_evidence_renewal`.
- It runs from the daily check at 00:25 when the last renewal is older than
  `registerwerk.audit.evidence-renewal.interval` (`P30D`), and **at once** when the policy signs anchors with another
  suite or hashes with another algorithm than the last renewal did. `POST /api/v1/audit/evidence-renewals`
  (`REGISTRY_ADMIN`) renews on demand; `GET /api/v1/audit/evidence-renewals` lists the renewals with their signed
  statement, signature and timestamp, so an auditor can archive them and check the token with
  `openssl ts -verify -data <timestampedData> -in <token> -CAfile <tsa-ca>`.
- A renewal is made only for a chain that verifies, so it never vouches for something that did not hold, and it needs a
  signing provider.
- **Verification.** Every renewal's tree is recomputed from the anchors, the chain row at its tip and the renewal
  before it; a rewritten anchor or renewal, or a timestamp about other data, is a break. The newest renewal whose own
  signature still counts *carries* the chain up to its tip: a row or anchor signature there that verifies but no longer
  counts (its algorithm declared `BROKEN`, its key marked compromised after the renewal) is still evidence. Everything
  after that tip has to count by itself.
- **Order matters.** Renew *before* declaring an algorithm broken
  ([playbook](../operator/security/algorithm-break-playbook.md)); a renewal made after a key leaked binds whatever the
  holder of the key may already have written.
- **Limits.** A renewal re-signs and re-timestamps; it does not re-hash the rows. The chain's own hash (SHA-384, SHA-256
  for rows before the hybrid version) stays the binding of every row to the tip, so a weakened chain hash would need a
  renewal over the rows themselves. Renewals are not published to the S3 anchor bucket; the timestamp is their proof
  from outside, and the listing is what to archive.

---

## Event types

| Event type | Trigger |
|---|---|
| `ASSET_CREATED` / `ASSET_DEPLOYED` / `ASSET_STATUS_CHANGED` | Asset lifecycle |
| `KYC_SUBMITTED` / `KYC_APPROVED` / `KYC_REJECTED` / `KYC_EXPIRED` | KYC workflow |
| `HOLDER_BLOCK_CREATED` / `HOLDER_BLOCK_LIFTED` / `HOLDER_BLOCK_EXPIRY_REVIEW` | Sperrvermerk |
| `SCREENING_RUN_COMPLETED` / `SCREENING_HIT_ACCEPTED` | Sanctions screening |
| `FORCE_TRANSFER` / `FORCE_BURN` / `FORCE_APPROVE` | Privileged token operations |
| `TOTP_ENROLLED` / `TOTP_RESET` / `DUAL_CONTROL_APPROVED` / `DUAL_CONTROL_BOOTSTRAP_USED` / `APPROVAL_REQUEST_CREATED` / `_APPROVED` / `_CLAIMED` | Step-up auth |
| `ADMIN_IMPERSONATION_STARTED` / `ADMIN_IMPERSONATION_HANDOFF_EXCHANGED` / `ADMIN_IMPERSONATION_ENDED` | Admin impersonation |
| `ICT_INCIDENT_CREATED` / `ICT_INCIDENT_RESOLVED` | DORA incidents |
| `REGREPORT_SUBMITTED` | MiFIR / DAC8 filing |
| `NATURAL_PERSON_REDACTED` | GDPR erasure |
| `AUDIT_ANCHOR` | Daily hash anchor |

---

## Partition management

`audit_event` is range-partitioned by `occurred_at` (monthly partitions):

- Active partition: `audit_event_YYYY_MM` for the current month
- A `@Scheduled(cron = "0 0 1 1 * *")` job creates the next 6 months of partitions ahead of time
- `audit_event_default` catches any events that fall outside a defined partition (should never occur if the job runs correctly)

!!! warning "Partition expiry"
    The initial schema ships with partitions for 3 months. The scheduled partition creation job must run before the last partition expires, or events will fall into `audit_event_default` (which triggers a DORA `MEDIUM` incident automatically).

---

## Verifying the audit chain

```
GET  /api/v1/audit/chain/status    # latest recorded result (nightly job or a prior run)
POST /api/v1/audit/chain/verify    # run a full verification now
```

Both need `REGISTRY_ADMIN` or `AUDIT`. The response:

```json
{
  "valid": true,
  "rowsChecked": 1847293,
  "firstBrokenSequenceNo": null,
  "checkedAt": "2026-05-22T03:00:00Z",
  "reason": null,
  "status": "VALID",
  "verificationId": "6d1f..."
}
```

If `valid` is `false` (`status` `BROKEN`), `firstBrokenSequenceNo` is the `sequence_no` of the first entry where the chain breaks and `reason` says why. The verdict is persisted and drives the health indicator, the gauge `registerwerk_audit_chain_valid` (`1` valid, `0` broken, `-1` no run recorded) and the alerts `AuditChainBroken`, `AuditChainUnverified` and `AuditChainVerificationStale`.

### Acknowledging a BROKEN verdict

A broken verdict keeps `/actuator/health` **DOWN** (readiness is not affected) until **both** hold: a **later** run is valid, **and** the broken run has been acknowledged:

```
POST /api/v1/audit/verification/{verificationId}/ack?note=<free text>
```

The acknowledgement is `REGISTRY_ADMIN` only and needs step-up **and a second approver** (reason `AUDIT_CHAIN_VERIFICATION_ACK`); the operator portal's audit-log page has an acknowledge button. Only a broken verification can be acknowledged, and only once. After a restore from backup, run `POST /api/v1/audit/chain/verify`, investigate any BROKEN result, then acknowledge it so the health indicator can return to UP.

---

## Integrity model (canonical v2, anchors, retry)

- **Canonical version.** Every row carries `canon_version` (see the table above). From version 2 the envelope covers `eventType`, subject, payload, **actor id, actor role, event time (`occurred_at`, epoch microseconds), correlation id and the reversal link**, so editing any of them breaks the chain. An unknown version fails verification.
- **Payload form.** The stored payload is the one that was hashed: records become objects and **decimals are stored as strings** (`"1500.000000000000000000"`), so every digit survives the `jsonb` column and any parser. Whole numbers stay numbers.
- **Event time.** `occurred_at` is captured synchronously when the event is published, not when the asynchronous listener writes it; `recorded_at` is the insert time. Actions performed while an operator impersonates a customer are recorded with role `REGISTRY_ADMIN_IMPERSONATING` and a hashed `_imp` object (session, impersonator, entity, mode).
- **Verification** detects: a first row that is not the genesis (head truncation, dropped partition), a last row that differs from `audit_chain_tip`, rows removed after a signed daily anchor (`audit_chain_anchor`, optionally published through an external `AuditAnchorSink`), and a missing `entry_sig` at or after the signing watermark (first signed sequence number, write-once). Enabling signing later never signs earlier rows retroactively.
- **Evidence export.** `/audit/events/export[/signed]` is ordered by `sequence_no` and starts with a `# key=value` block (`firstSeq`, `lastSeq`, `rowCount`, `truncated`, `nextAfterSeq`, `tipSeq`, `tipEntryHash`); rows include `prevHash` and `entryHash`. The signed variant holds at most 10,000 rows (`X-Export-Truncated`); use `afterSeq` to continue. See below for its signature.
- **Failed writes** are retried every minute (publications older than two minutes) and, after `registerwerk.audit.max-attempts` (20) attempts, moved to `audit_event_dead_letter`. Alert on `registerwerk_audit_oldest_incomplete_seconds` and `registerwerk_audit_dead_letter_count`.
- **Table ownership.** `REVOKE UPDATE, DELETE, TRUNCATE` and the WORM triggers do not bind the table owner, so the runtime login must not own `audit_event`. Use separate logins: the migrator/owner (`DB_USER`, passed to Flyway as `SPRING_FLYWAY_USER`) and the runtime login `registerwerk_app` (`DB_APP_USER`), which holds no UPDATE, DELETE or TRUNCATE on the audit tables and no CREATE on the schema. In production mode the start-up check fails when the runtime login owns the table or still holds those privileges, and when the two logins coincide; `registerwerk.audit.allow-owner-runtime-role=true` is an explicit acknowledgement of the interim risk for the owner case only. Production mode also requires a signing key provider.
- **External anchor.** Daily anchors can be published to an S3 bucket with Object Lock (`registerwerk.audit.anchor-sink=s3`, default `none`), so an attacker with database access cannot rewrite the anchor history; failed publications are retried hourly and counted (`registerwerk_audit_anchor_sink_failures_total`).

### Signed exports and how to verify them

A signed export (`exportFormat=registerwerk-audit-export/4`) ends with a trailer:

```
# digest-sha384=<SHA-384 of every byte before this line>
# signature-rws2=<base64>
```

The signature is an `RWS2` container over the digest, made for the `audit-export` purpose: by default one Ed25519 and one ML-DSA-65 leg, each naming the key that made it, and all legs must verify. The digest and the key ids (`X-Export-Signature-Keys`) are repeated in response headers; the signature itself is too large for a header. Verify offline with Node 24 or newer and the key list fetched independently from `GET /api/v1/public/crypto/keys`:

```bash
node scripts/verify-audit-export.mjs audit-export-signed.csv keys.json
# treat an algorithm as broken, whatever the key states say
node scripts/verify-audit-export.mjs audit-export-signed.csv keys.json --broken ed25519
# older exports: format 3 with GET /api/v1/audit/signing-key, format 2 with the header value
node scripts/verify-audit-export.mjs old-export.csv signing-key.json --ed25519-signature <hex>
```

The result is `VERIFIED`; `VERIFIED (degraded)` when a leg no longer counts (its key was marked compromised or you pass `--broken`) but the others carry the trust; or a failure with exit code 1: `NOT_EVIDENCE` (every leg verifies but too few counting legs remain, `--min-pq` sets how many quantum-resistant ones you require, default 1) or `INVALID`. Exports in format 3 and 2 keep verifying; the trailer of a format 4 export cannot be swapped for the older one, because the format line is part of the signed content.
