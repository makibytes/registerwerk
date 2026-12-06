---
title: Crypto-agility
description: How Registerwerk chooses cryptographic algorithms by policy, signs with several algorithms at once, rotates keys without breaking old evidence, and switches an algorithm off.
---

# Crypto-agility

Registerwerk does not hard-wire its algorithms. The `crypto` module owns the choice: callers name a **purpose** (an
audit row, a session token, a secret at rest) and the module returns the algorithm the operator's policy names for it.
Everything it produces says which algorithm and which key made it, so changing the policy never strands data that
already exists. [Post-quantum cryptography](post-quantum.md) describes what is quantum-resistant today; this page
describes the mechanism that lets the choice change.

!!! warning "Status"
    The module, the policy, composite signatures and the key registry exist and are tested, and the **audit trail
    (rows, anchors and exports) signs and verifies through them**. Tokens, envelopes, digests and documents
    still pick their own algorithms; moving them over is the remaining work of the programme. A frozen architecture test
    lists the call sites that still create cryptographic primitives themselves and fails the build if a new one
    appears. For a module that has not been moved, setting a policy value changes nothing.

## Algorithms, states and the emergency switch

Every algorithm Registerwerk can name has a stable id (`ml-dsa-65`, `ed25519`, `sha384`, `hmac-sha512`, ...) and a
state. The full list with defaults is generated: [Cryptographic inventory](../compliance/crypto-inventory.md).

| State | Meaning |
|---|---|
| `RECOMMENDED` | Preferred for new data |
| `ACCEPTED` | Sound and in use |
| `DEPRECATED` | Still verifies; every use is counted and logged |
| `BROKEN` | Never produced, and a signature of it never counts as evidence by itself |

```properties
# The emergency switch: ECC-256 is no longer trusted.
registerwerk.crypto.algorithm-states.ed25519=BROKEN
registerwerk.crypto.algorithm-states.ecdsa-secp256k1=BROKEN
```

Declaring an algorithm `BROKEN` does not delete anything. New artefacts are no longer made with it, a policy that would
still produce with it is refused at start-up, and verification stops counting it (see below). Some algorithms are named
only because a chain dictates them (`ecdsa-secp256k1`, `stark-ecdsa`, `falcon-512`); the in-process backend does not
implement them, but policy and capability tables must be able to name them.

## Purposes and policy

A purpose has one **produce** suite and a list of **accepted** suites. A suite is written `a+b`: the algorithms that
together protect one artefact. For signatures every algorithm in the suite signs and every one must verify; for a
digest, MAC or cipher a suite has exactly one.

```properties
# New audit rows get two post-quantum signatures; rows signed under the old pair keep verifying.
registerwerk.crypto.purposes.audit-row.produce=ml-dsa-65+slh-dsa-sha2-128s
registerwerk.crypto.purposes.audit-row.accept=ml-dsa-65+slh-dsa-sha2-128s,ed25519+ml-dsa-65
registerwerk.crypto.purposes.audit-row.min-unbroken-pq-legs=1
```

- The produce suite is always accepted. Without an `accept` list the defaults stay accepted; an explicit list
  **retires** every suite it leaves out.
- `min-unbroken-pq-legs` is how many quantum-resistant legs that are not `BROKEN` a signature needs to count as
  evidence.
- Keys match without regard to case, dashes, dots and underscores, so every setting also works as an environment
  variable.
- A typo stops start-up and names the property and the valid values; nothing falls back to a default silently.
- **Production mode** refuses a policy where long-lived evidence (audit rows, anchors, exports) has no unbroken
  quantum-resistant signature leg, and refuses any policy that would produce with a `BROKEN` algorithm. Outside
  production the same findings are logged.

The defaults mirror what the code did before the module existed, so introducing it changes nothing by itself.

## Composite signatures

Single and composite signatures use the same container, `RWS2`:

```text
"RWS2" | purpose | n | n x ( algorithm code | key id | signature )
```

Each leg signs the data prefixed with the purpose and the **complete list of algorithms**. Consequently:

- a leg cut out of a composite does not verify as a standalone signature;
- a signature made for one purpose does not verify for another;
- a changed byte in any leg makes the whole signature invalid (AND, not OR).

Verification returns one of four outcomes:

| Outcome | When |
|---|---|
| `EVIDENCE` | Every leg verifies; none is deprecated, broken or compromised |
| `DEGRADED_EVIDENCE` | Every leg verifies and enough unbroken legs remain, but one is deprecated, broken or compromised |
| `NOT_EVIDENCE` | Every leg verifies cryptographically, but too few unbroken legs remain to rely on it |
| `INVALID` | Malformed, wrong purpose, a suite the policy does not accept, or a leg that does not verify |

So with `ed25519+ml-dsa-65` and Ed25519 declared `BROKEN`, existing signatures stay evidence (degraded) through ML-DSA;
if ML-DSA is declared broken too, they stop counting.

## Keys

Public keys, their state and where the private key lives are kept in `crypto_key`. A signature names its key, so a key
can be replaced without invalidating what it signed.

| State | Signs | Verifies | Counts as evidence |
|---|---|---|---|
| `PENDING` | no | no | - |
| `ACTIVE` | yes (one per purpose and algorithm) | yes | yes |
| `VERIFY_ONLY` | no | yes | yes |
| `COMPROMISED` | no | yes | **no** |

- **Register** (`POST /api/v1/admin/crypto/keys`): records the public key (base64 SubjectPublicKeyInfo) and a
  reference to the private key. Only references are stored, never key material.
- **Activate** (`POST /api/v1/admin/crypto/keys/{kid}/activate`, step-up and a second approver): before a key becomes
  active its private half is opened and signs a random challenge that the registered public key must verify, so an
  unreachable key, or one that is not the key it claims to be, never becomes active. The previously active key becomes
  `VERIFY_ONLY`.
- **Mark compromised** (`POST /api/v1/admin/crypto/keys/{kid}/compromise`, step-up and a second approver, reason
  required): the key stops signing and its signatures stop counting. If it was the active key, **nothing signs for that
  purpose and algorithm until another key is activated**. This fails closed on purpose. The request can name a
  `replacementKid` (a `PENDING` key of the same purpose and algorithm), which is activated in the same step. For the
  audit row key it is mandatory: the record of the compromise is itself an audit row and needs a key to be signed with.
- Rows are never deleted and the identity of a key cannot change: a database trigger refuses it, and the application's
  database login has no `DELETE` on the table. Every step is an audit event naming the second approver.
- `GET /api/v1/public/crypto/keys` lists the public keys with their state, so an auditor can check evidence without
  trusting a database dump. `GET /api/v1/admin/crypto/policy` shows the effective policy.
- Verification uses the stored public key in-process, so a KMS or HSM outage never stops anyone from checking evidence.
  Key lookups are cached for 30 seconds: on another node, a key marked compromised can keep signing for up to that long.

The private half is opened by a *key source* that a module contributes for a kind of custody. The audit signing
providers (environment seed, AWS KMS, GCP KMS) are key sources; a PKCS#11 token follows with the HSM backend.

## The audit trail on the module

- **Signatures.** Rows written from `canon_version` 4 carry an RWS2 signature: one leg per algorithm, each leg naming
  the key that made it. The chain hash is the same SHA-384 chain as version 3; only the signature container differs.
  Anchors are RWS2 too. Version 3 rows keep verifying, and the two can interleave in one chain.
- **Rotation in the middle of a chain.** A new key makes new rows; the old key becomes `VERIFY_ONLY` and old rows keep
  verifying against it, found by key id. Rows written before this change have no key id: they are checked against every
  registered key of that algorithm that is not compromised, so a rotation after the upgrade does not break them.
- **Start-up.** The configured provider's public keys are registered. The first key for a purpose and algorithm becomes
  active without ceremony. A *different* key (a changed KMS key id, say) is registered `PENDING` and stays so until it is
  activated with step-up and a second approver; signing fails closed until then, and the log names the key to activate.
  The seed-derived development provider is the exception, because its keys change on every start.
- **Downgrade.** A `canon_version` 4 row whose signature is not RWS2 is a break, so a stripped or re-labelled signature
  cannot pass as an older format.
- **Evidence.** A leg made with a key marked compromised, or with a `BROKEN` algorithm, still verifies but does not count.
  A row needs at least one counting leg and, under the default policy, one counting quantum-resistant leg: a compromised
  Ed25519 key degrades the rows it signed, and compromising the ML-DSA key too makes the rows signed only by these two
  keys stop counting as evidence.
- **Limits.** A key that was replaced *before* this change cannot be recovered from the database; rows signed with it
  keep verifying only while its public key is registered, so register retired keys as `VERIFY_ONLY` when upgrading a
  deployment that rotated provider keys. A key that was compromised makes every legacy row it signed without a key id
  fail, because those rows cannot be told apart from rows signed by a still-trusted key.
- **Exports.** The signed export (`exportFormat=registerwerk-audit-export/4`) ends with one RWS2 signature under the
  `audit-export` purpose, made through the same policy and keys. `scripts/verify-audit-export.mjs` checks it outside
  Registerwerk against `GET /api/v1/public/crypto/keys` and applies the same evidence rules (`--broken` lets an auditor
  treat an algorithm as broken before the operator does). A test pins the container and the signed message as golden
  vectors in both implementations.

## Tokens

Registerwerk's own tokens (HS512) name their signing secret in a `kid` header and are verified against a key ring: the
active `JWT_DEV_SECRET` plus verify-only `JWT_PREVIOUS_SECRETS`, so the secret can be replaced without logging anybody
out ([runbook](../operator/security/token-key-rotation.md)). The bearer decoder consults the algorithm states of the
policy: a token signed with an algorithm declared `BROKEN` (RS256, ES256, EdDSA, HS512) is refused before any
verification, which is the emergency switch for sign-in. The Chaincache token's HMAC algorithm is a setting
(`CHAINCACHE_JWT_ALGORITHM`).

## Guardrail

`CryptoPrimitivesArchTest` forbids creating `MessageDigest`, `Signature`, `Mac`, `Cipher`, `KeyPairGenerator`,
`KeyFactory`, `KeyGenerator`, `SecretKeyFactory`, `KeyAgreement` or `SecretKeySpec` outside the `crypto` module. The call
sites that exist are frozen in `backend/src/test/resources/archunit_store`; the list can only shrink.

## What this does not do

- It does not make the chains' signatures quantum-resistant. What a chain verifies is that chain's choice; see the
  [broken signature algorithm playbook](../operator/security/algorithm-break-playbook.md).
- It does not change any existing artefact. Tokens and envelopes keep their formats until their module is
  moved onto the module, and each move keeps the old format readable.
