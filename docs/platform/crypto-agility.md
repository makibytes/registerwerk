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
    The module, the policy, composite signatures and the key registry exist and are tested. **No other module uses
    them yet**: the audit trail, tokens, envelopes, digests and documents still pick their own algorithms, and moving
    them over is the next phase of the programme. A frozen architecture test lists the call sites that still create
    cryptographic primitives themselves and fails the build if a new one appears. Until a module is moved, setting a
    policy value changes nothing for it.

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
  purpose and algorithm until another key is activated**. This fails closed on purpose.
- Rows are never deleted and the identity of a key cannot change: a database trigger refuses it, and the application's
  database login has no `DELETE` on the table. Every step is an audit event naming the second approver.
- `GET /api/v1/public/crypto/keys` lists the public keys with their state, so an auditor can check evidence without
  trusting a database dump. `GET /api/v1/admin/crypto/policy` shows the effective policy.
- Verification uses the stored public key in-process, so a KMS or HSM outage never stops anyone from checking evidence.
  Key lookups are cached for 30 seconds: on another node, a key marked compromised can keep signing for up to that long.

The private half is opened by a *key source* that a module contributes for a kind of custody (a PKCS#11 token, a cloud
KMS). None ships in this phase; the registry and its lifecycle are what the tests exercise.

## Guardrail

`CryptoPrimitivesArchTest` forbids creating `MessageDigest`, `Signature`, `Mac`, `Cipher`, `KeyPairGenerator`,
`KeyFactory`, `KeyGenerator`, `SecretKeyFactory`, `KeyAgreement` or `SecretKeySpec` outside the `crypto` module. The call
sites that exist are frozen in `backend/src/test/resources/archunit_store`; the list can only shrink.

## What this does not do

- It does not make the chains' signatures quantum-resistant. What a chain verifies is that chain's choice; see the
  [broken signature algorithm playbook](../operator/security/algorithm-break-playbook.md).
- It does not change any existing artefact. Audit rows, tokens and envelopes keep their formats until their module is
  moved onto the module, and each move keeps the old format readable.
