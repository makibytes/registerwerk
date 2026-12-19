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
    The **audit trail**, Registerwerk's **tokens**, **secrets at rest**, **register PDFs**, **Travel Rule** signatures and
    stored lookup digests go through the module. **Operator wallets** hold roles and keys per chain; only the
    [registry smart account](../operator/security/registry-smart-account.md) signs with two of them. Webhook signatures go
    through the module too, with HMAC-SHA-256 fixed by their `v1` scheme. Stored content digests are not tagged with their
    algorithm yet. For a use that has not been moved, setting a policy value changes nothing
    ([what this does not do](#what-this-does-not-do)).

## How it fits together

| Part | What it does | Where |
|---|---|---|
| Algorithm registry and policy | Ids, states, what each purpose produces and accepts | `crypto/api`, `registerwerk.crypto.*` |
| Signer, verifier, envelope cipher, digests, MACs | The only way to create a cryptographic primitive | `crypto/api`, `crypto/internal` |
| Key registry | Public keys, their state and a reference to the private key | table `crypto_key` |
| Key sources | Open a private key: environment seed, PKCS#11 token, AWS KMS, Cloud KMS | `crypto/internal`, `audit/internal` |
| Signing gate | Refuses on-chain signatures of a `BROKEN` algorithm | `crypto`, `wallet` |
| Chain capabilities | What each chain can verify | `chain` module |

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

### What BROKEN does on chain

A wallet cannot choose its algorithm: an EVM account signs with secp256k1, a Solana account with Ed25519. So every
signature an operator wallet makes passes a gate. While its algorithm is `BROKEN` the gate refuses it, and the request
gets HTTP 409 with the reason; addresses, balances and reads keep working. Canton is not affected: the participant holds
those keys and signs.

Some things still have to be signed while an algorithm is distrusted, above all pausing and freezing tokens. For that
there is a **break-glass window**: `POST /api/v1/admin/crypto/algorithm-overrides` (`REGISTRY_ADMIN` or
`COMPLIANCE_OFFICER`, step-up and a second approver) with the algorithm, a reason and a length of at most
`registerwerk.crypto.break-glass.max-minutes` (default 1440; `default-minutes` is 60). While it is open, signatures of
that algorithm go through again, all of them, each counted and logged. One window per algorithm can be open; it closes by
itself or with `DELETE .../algorithm-overrides/{id}`. Opening and closing are audit events.

`GET /api/v1/crypto/status` (any signed-in user) says whether anything is declared broken; staff also get the chains
whose signing is affected and the open windows. Both portals show a banner from it. The metrics
`registerwerk_crypto_algorithm_broken`, `registerwerk_crypto_override_active`, `registerwerk_crypto_blocked_total` and
`registerwerk_crypto_override_use_total` back the alerts in `monitoring/alerts/crypto.yml`.

While a holder signature scheme is BROKEN, every movement on its chains that the registry did not submit opens a
[divergence case](../operator/customers/key-migration.md#divergence-cases), and holders whose keys can no longer be
trusted are moved to new wallets by a [key migration](../operator/customers/key-migration.md).

## Chain capabilities

Which account models and signature schemes a chain can use is data, not code. The capability registry holds, per chain,
pairs of account model and algorithm with a status:

| Status | Meaning |
|---|---|
| `ACTIVE` | The backend has an adapter and the operator allows it. Only such a wallet can be made a default of the chain |
| `PLANNED` | Scheduled: shown so that operators see what is coming |
| `POSSIBLE` | Conceivable once the chain supports it |
| `DISABLED` | Switched off by the operator |

Every chain gets the pairs its type is known to have, at start-up and when it is added. `ACTIVE` are the account it
already has (an EOA with secp256k1 on EVM chains, the native account on the others) and, on EVM chains,
`SMART_ACCOUNT_4337` with `slh-dsa-sha2-128s`, the [registry smart account](../operator/security/registry-smart-account.md).
The other post-quantum pairs are `PLANNED` or `POSSIBLE` and cannot be set `ACTIVE`, because no adapter signs with them.
`GET /api/v1/admin/chain-capabilities` lists them with the algorithm state from the policy;
`PUT /api/v1/admin/chain-capabilities/{id}` (`REGISTRY_ADMIN`, step-up) changes the status, note and, for a Starknet
account, the class hash. That class hash replaces `registerwerk.chains.starknet.account-class-hash` for deploying the
chain's account; a wallet's address is still derived from the deployment-wide setting when the wallet is created, and a
mismatch is refused at deployment.

## Purposes and policy

A purpose has one **produce** suite and a list of **accepted** suites. A suite is written `a+b`: the algorithms that
together protect one artefact. For signatures every algorithm in the suite signs and every one must verify; for a
digest, MAC or cipher a suite has exactly one.

A purpose can only produce with an algorithm it has an active key for. For the audit trail the configured signing
provider brings Ed25519 and ML-DSA-65; any other algorithm needs a key in a token or KMS that is registered and
activated **first** (see [keys](#keys)), with the old setting still in place. The backend refuses to start when a
`produce` setting of an audit purpose names an algorithm that never had an active key, because nothing could be
recorded.

```properties
# New audit rows get two post-quantum signatures; rows signed under the old pair keep verifying.
# Needs an activated slh-dsa-sha2-128s key for audit-row.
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
  production the same findings are logged. The exception is `claim-signature`: ONCHAINID verifies secp256k1 and
  nothing else, so declaring that `BROKEN` is only logged, and the [signing gate](#what-broken-does-on-chain) refuses
  the claims instead.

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
| `PENDING` | no (only its own proofs: the activation challenge and a certificate request) | no | - |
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
- **Certificate** (`POST /api/v1/admin/crypto/keys/{kid}/csr`, step-up; then `POST .../{kid}/certificate`, step-up
  and a second approver): a key whose signatures name an X.509 certificate (the register PDFs) gets a certificate
  signing request signed in its custody, and the chain the CA issues is attached after checks (it names this key, each
  certificate is issued by the next, valid now). A renewed certificate replaces the old one; the certificate is not
  part of the key's identity. See [signed register documents](../operator/security/document-signing.md).
- Rows are never deleted and the identity of a key cannot change: a database trigger refuses it, and the application's
  database login has no `DELETE` on the table. Every step is an audit event naming the second approver.
- `GET /api/v1/public/crypto/keys` lists the public keys with their state, so an auditor can check evidence without
  trusting a database dump. `GET /api/v1/admin/crypto/policy` shows the effective policy.
- Verification uses the stored public key in-process, so a KMS or HSM outage never stops anyone from checking evidence.
  Key lookups are cached for 30 seconds: on another node, a key marked compromised can keep signing for up to that long.

The private half is opened by a *key source* that a module contributes for a kind of custody. The audit signing
providers (environment seed, AWS KMS, GCP KMS) are key sources, and so is a **PKCS#11 3.2 token** (provider `PKCS11`):
ML-DSA-44/65/87, SLH-DSA-SHA2-128s/192s/256s, Ed25519 and ECDSA P-256/P-384, for any signature purpose. A key can be
generated inside the token (`POST /api/v1/admin/crypto/keys/generate`, step-up) and is then registered `PENDING`; see
[Post-quantum keys in a PKCS#11 token](../operator/security/pkcs11-signing-keys.md). **AWS KMS and Cloud KMS** keys
(providers `AWS_KMS`, `GCP_KMS`: ML-DSA, SLH-DSA-SHA2-128s on Cloud KMS, Ed25519, ECDSA) serve any purpose too; they are
created by infrastructure code and registered by reference, the backend reading the public key from the KMS; see
[Post-quantum keys in a cloud KMS](../operator/security/kms-signing-keys.md).

## Rotating keys and secrets

| What | How | What happens to the old one |
|---|---|---|
| Audit signing key | Register the new key, then activate it (step-up and a second approver) | Stays `VERIFY_ONLY`; old rows keep verifying |
| Document signing certificate | Certificate request, then upload the issued chain ([signed register documents](../operator/security/document-signing.md)) | Signed documents keep their certificate |
| Token secret (HS512) | New `JWT_DEV_SECRET`, old one in `JWT_PREVIOUS_SECRETS` ([runbook](../operator/security/token-key-rotation.md)) | Verifies until removed |
| Key-encryption key | [Re-wrap job](../operator/security/kek-rotation.md) | Secrets are moved to the new version |
| Operator wallet key | New wallet, then move the role defaults ([wallet keys and roles](../operator/security/wallet-keys-and-roles.md)) | Keeps the contract roles until they are handed over |
| Registry smart account keys or verifier | The account's rotation, or its [recovery key](../operator/security/registry-smart-account.md#recovery) | Removed from the account; its address stays |
| Travel Rule peer key | Replace it; both are accepted for an overlap ([Travel Rule](../compliance/travel-rule.md)) | Expires after the overlap |
| Holder wallet | [Key migration](../operator/customers/key-migration.md) | Frozen, taken off the whitelist |

When an algorithm itself is in doubt, start with the [playbook](../operator/security/algorithm-break-playbook.md).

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
- **Evidence.** A leg made with a key marked compromised, or with a `BROKEN` algorithm, still verifies but does not count
  (also in the older formats: an Ed25519-only or RWH1 signature whose algorithms are all `BROKEN` does not count).
  A row needs at least one counting leg and, under the default policy, one counting quantum-resistant leg: a compromised
  Ed25519 key degrades the rows it signed, and compromising the ML-DSA key too makes the rows signed only by these two
  keys stop counting as evidence.
- **Limits.** A key that was replaced *before* this change cannot be recovered from the database; rows signed with it
  keep verifying only while its public key is registered, so register retired keys as `VERIFY_ONLY` when upgrading a
  deployment that rotated provider keys. A key that was compromised makes every legacy row it signed without a key id
  fail, because those rows cannot be told apart from rows signed by a still-trusted key.
- **Evidence renewal.** A periodic renewal signs a hash tree over every anchor, the previous renewal and the chain tip
  with the algorithms the policy produces now, timestamped by the TSA, and runs at once when the anchor or hash policy
  changes. Signatures that verify but no longer count stay evidence where a renewal made before covers them; see
  [Evidence renewal](audit-log.md#evidence-renewal).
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

## Secrets at rest

Small secrets in database columns (TOTP seeds, webhook and Travel Rule keys, undelivered secure links) are sealed as an
**envelope**: a random 256-bit data key per value encrypts it with an AEAD, and the platform key-encryption key (a KMS,
an HSM, or the development env-var key) wraps that data key. The `secret-at-rest` purpose names the AEAD and the
`wallet-keystore` purpose does the same for software wallet keystores.

```properties
# New secrets use ChaCha20-Poly1305; AES-256-GCM values stay readable (the default accept list keeps them).
registerwerk.crypto.purposes.secret-at-rest.produce=chacha20-poly1305
# Write the earlier format while a node that only reads enc:v1 is still in the fleet; the default is v2.
registerwerk.crypto.envelope-write-format=v2
```

| Format | Stored form | What it says about itself |
|---|---|---|
| `enc:v1:` | `u16 wrappedDekLen \| wrappedDek \| iv \| ciphertext+tag` | nothing: AES-256-GCM is implied |
| `enc:v2:` | `u16 aeadCode \| kekName \| kekVersion \| wrappedDek \| iv \| ciphertext+tag` | the AEAD (registry code), and the KEK provider and version that wrapped the data key |

- The caller's **AAD** (the row's identity: user id, subscription id, peer id) is authenticated in both formats, so a
  value cannot be moved onto another row. The header's cipher code is not authenticated separately: a changed code
  makes decryption fail instead of switching ciphers.
- **`enc:v1` stays readable for ever.** The KEK re-wrap job ([runbook](../operator/security/kek-rotation.md)) rewrites a
  `v1` value as `v2` by re-framing it, without decrypting the secret, and the nightly job does so after an upgrade.
- A `v2` value that names **another KEK provider** than the configured one is reported as `foreign:<provider>:<version>`
  in the KEK status. It cannot be opened until that provider is configured again; moving data between providers is not
  something the re-wrap job does.
- A cipher declared `BROKEN` is refused for **new** values, but old values stay readable so they can be re-encrypted;
  an `accept` list that leaves a cipher out makes its values unreadable, so re-encrypt first.
- Software wallet **keystores** use their own file format, version 3: the AEAD, the KEK provider and version are
  recorded, and the keystore's type and path are authenticated, so a keystore file cannot be copied to another wallet
  or relabelled from `raw` to `evm`. Version 2 files (no AAD) are still read and are rewritten as version 3 by the
  re-wrap job, the one place where a wallet key is decrypted and sealed again.
- The key id kept next to a secret (`app_user.totp_secret_kid`, `travel_rule_peer.key_kid`) is now the provider's real
  key id (`AWS_KMS:<key id>`, `ENV_VAR_KEK:v2`), not only the provider's name.
- The Zama relayer's KEK follows the same scheme: HKDF-SHA-384 from the master key, a `RWK2` header with the cipher code
  that is also the AAD. A value in the earlier relayer format is still read and a warning asks for it to be wrapped again
  (`npm run wrap-operator-key`).

## Message authentication

The Travel Rule inbox names the scheme of each signature: `v1=<hex>` is HMAC-SHA-256 (a bare hex value is read as
`v1`), and any other MAC the `travel-rule-mac` purpose accepts is written as its algorithm id (`hmac-sha384=<hex>`). A
peer can send several entries while it switches, an unknown scheme is ignored, and an algorithm declared `BROKEN` never
verifies. Replacing a peer's key keeps the old one valid for an overlap (default 24 hours,
`registerwerk.travel-rule.key-rotation-overlap-seconds`), so neither side has to change at the same instant; see the
[Travel Rule page](../compliance/travel-rule.md). Webhooks already work this way (`v1=` entries, one per valid secret,
during a secret overlap); their signing code still calls HMAC itself.

## Passwords and the second factor

**Password hashes** name their scheme: `{bcrypt}$2a$…` or `{argon2}$argon2id$…`. `registerwerk.auth.password-hash`
(`REGISTERWERK_AUTH_PASSWORD_HASH`, default `bcrypt`) decides what new hashes are written in; every scheme stays
readable, and a hash without a prefix is the bcrypt hash the column held before schemes were named. At a successful
login an account whose hash is not in the current scheme is hashed again from the password just presented, with a
compare-and-set so that a concurrent password change is never overwritten; a failure to do so never fails the login.
Argon2 uses 16 MiB per hash (Spring Security's v5.8 defaults), so size the login throttle and the heap for it before
switching. An account that never logs in again keeps its old hash, which is as strong as it was.

**Authenticator codes** (TOTP) go through the MAC service under the `totp` purpose, and each enrolment records the HMAC it
was made with (`app_user.totp_algorithm`; empty means SHA-1, as for every enrolment before the column). New enrolments use
the policy's `produce` algorithm and put it in the `otpauth://` URI, so moving the policy does not break authenticator
apps that are already set up. Only `hmac-sha1`, `hmac-sha256` and `hmac-sha512` have a name in authenticator apps. The
default stays SHA-1: Google Authenticator ignores `algorithm=` and always computes SHA-1, so an enrolment made with
another hash can never verify there. Raise it only for an app fleet you know honours the parameter. An enrolment whose
algorithm the policy no longer accepts is refused with an instruction to reset it; resetting clears the algorithm.

A TOTP code is a keyed hash, so a broken ECC or RSA scheme does not touch it. What it cannot cover is a forged Entra
token: customer step-up in Entra mode is the Conditional Access context, and the one customer-facing step-up route is
the webhook secret rotation. The fallback is `ENTRA_ENABLED=false` (see the
[playbook](../operator/security/algorithm-break-playbook.md)), which needs local credentials for the accounts that
should keep working.

## Digests

Two kinds of digest exist, and they are kept apart on purpose.

- **Fixed digests** (`crypto.api.Hashes`): the key a hashed token is looked up by (user action, onboarding and
  impersonation hand-off tokens), idempotency fingerprints, screening and event deduplication hashes, the body hash
  inside a Travel Rule peer signature, the SHA-384 of a signed audit export, the binding digest of a dual-control
  approval. Their algorithm is part of a stored row, a peer's wire format or a 15-minute approval, so it does not follow
  the policy; changing it means migrating those rows or peers.
- **Policy digests** (`DigestService`, purpose `content-digest`): a digest that is evidence about content is written as a
  tagged `ContentDigest` (`sha256:ab12...`, `sha384:...`); a bare 64-character hex string is read as SHA-256.

The stored content digests of documents, term sheets, register statements, register transfers, payout digests, repo
terms and payment-rail attestations are still bare SHA-256 and go through `Hashes`. Tagging them is a data migration
(about a dozen columns are 64 or 66 characters wide, the term sheet hash can be read from an on-chain document
reference, the operator portal sends the payout digest back to confirm a settlement, and the customer portal shows the
repo terms hash), so it is listed as open work below rather than done silently.

## Operator wallets: keys and roles

On-chain authority used to be one key per chain: the same address deployed the contracts, owned the tokens, acted as
their agent, signed ONCHAINID claims and operated the ecosystem registries. A forged key was therefore a forged
everything on that chain. The wallet module now separates three things (details and API in
[wallet keys and roles](../operator/security/wallet-keys-and-roles.md)):

- **Roles.** A chain has one default wallet per role (`DEPLOYER`, `TOKEN_ADMIN`, `TOKEN_AGENT`, `CLAIM_ISSUER`,
  `ECOSYSTEM_OPERATOR`, `PAYMASTER_VOUCHER`, `GAS_PAYER`), and every signing call asks for the role it needs. A role
  nobody holds fails closed instead of borrowing another role's key. The claim, ecosystem and voucher roles can move to
  other wallets today; the deployer, owner and agent move together because the deployed contracts bind them to one
  registry address.
- **Keys.** A wallet has a list of keys, each named by an algorithm id of the registry, with its custody and a state.
  The primary key mirrors the wallet's own custody; recovery and co-signer keys (an ML-DSA key in a KMS, a cold
  recovery key) can be recorded beside it, with step-up and a second approver. The algorithm state from the policy is
  shown on every key, so a key whose algorithm is `deprecated` or `broken` is visible per wallet.
- **Account model.** `EOA`, `SMART_ACCOUNT_4337` and the native accounts of the other chains. The smart account is the
  [registry smart account](../operator/security/registry-smart-account.md): a secp256k1 and an SLH-DSA key have to sign
  together, and its keys and verifier can change without moving a role. An offline
  [recovery key](../operator/security/registry-smart-account.md#recovery) can replace a lost key after a delay.

Services sign through an opaque signer (`ChainSigner`): they hand over what the chain defines as the signed bytes and get
the signature back, and no code outside the wallet module can read a Solana, Stellar or Starknet key any more. Ed25519
keys may be kept in a PKCS#11 token or a cloud KMS (`attach-key`), which is what lets the Solana and Stellar operator
keys leave the application's memory.

Recorded recovery keys, and co-signer keys of ordinary wallets, take no part in signing: that needs the chain's account
model to verify them (Solana's announced recovery keys, for example), which is open work below.

## Guardrail

`CryptoPrimitivesArchTest` forbids creating `MessageDigest`, `Signature`, `Mac`, `Cipher`, `KeyPairGenerator`,
`KeyFactory`, `KeyGenerator`, `SecretKeyFactory`, `KeyAgreement` or `SecretKeySpec` outside the `crypto` module. The call
sites that exist are frozen in `backend/src/test/resources/archunit_store`; the list can only shrink.

Also checked in CI: the generated [cryptographic inventory](../compliance/crypto-inventory.md) and its CycloneDX CBOM
match the code; a drill starts the backend with Ed25519 declared `BROKEN` and verifies the audit trail; the PKCS#11
token and PDF signatures are exercised against SoftHSM and the EU DSS validator; and a test fails if an outbound
connection stops offering [post-quantum key exchange](post-quantum.md#connections).

## What this does not do

- It does not make the chains' signatures quantum-resistant. What a chain verifies is that chain's choice; see the
  [broken signature algorithm playbook](../operator/security/algorithm-break-playbook.md).
- It does not change any existing artefact in place. Each module that moves onto the crypto module keeps its old
  format readable and converts it only through an explicit job (the KEK re-wrap, a key rotation).
- It does not yet tag the stored content digests (see [Digests](#digests)): changing `content-digest` today affects
  only code that calls `DigestService`, and no stored document or statement hash does.
- It does not give Entra-only accounts a local second factor ahead of time: the customer accounts that can sign in
  after the switch to the built-in login are the ones that already have a local password (the playbook has the query).
- Apart from the registry smart account, it does not sign with any key but a wallet's primary key. Recovery and
  co-signer keys of ordinary wallets are recorded, listed and retired, and the contracts still see one address per
  role.
- It does not take Starknet keys out of the keystore: no HSM or KMS implements the STARK curve.
- It does not stop a signature made outside the backend: a `BROKEN` algorithm blocks the registry from signing, not the
  chain from accepting a forged signature.
- It does not migrate secrets between KEK providers (for example from the development key to a KMS). Choose the provider
  before real secrets exist, or re-create the secrets after the switch.
