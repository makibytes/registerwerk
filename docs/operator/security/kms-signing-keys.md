---
title: Post-quantum signing keys in a cloud KMS
description: Keep the crypto module's signing keys (audit trail, exports, any signature purpose) in AWS KMS or Google Cloud KMS, including ML-DSA and SLH-DSA.
---

# Post-quantum signing keys in a cloud KMS

Besides a [PKCS#11 token](pkcs11-signing-keys.md), the crypto module can keep any of its signing keys in AWS KMS or
Google Cloud KMS: the audit row, anchor and export keys, and any other signature purpose of the
[key registry](../../platform/crypto-agility.md#keys). The key is made in the KMS by your infrastructure code, so the
backend never needs the right to create keys; it only reads the public key and asks for signatures. Verification
never asks the KMS: signatures are checked against the public key stored in the registry.

!!! warning "Not exercised against a live KMS"
    Both sources are covered by tests whose KMS client signs with local keys the way the service does (including the
    AWS external-μ path and the Cloud KMS CRC32C checksums). They have not been run against a live AWS account or Cloud
    KMS project. Activation proves every key before it signs (see below); do that with a test purpose first.

| Algorithm id | AWS KMS key spec | Cloud KMS algorithm |
|---|---|---|
| `ml-dsa-44`, `ml-dsa-65`, `ml-dsa-87` | `ML_DSA_44`, `ML_DSA_65`, `ML_DSA_87` | `PQ_SIGN_ML_DSA_44`, `_65`, `_87` |
| `slh-dsa-sha2-128s` | — | `PQ_SIGN_SLH_DSA_SHA2_128S` |
| `ed25519` | `ECC_NIST_EDWARDS25519` | `EC_SIGN_ED25519` |
| `ecdsa-p256`, `ecdsa-p384` | `ECC_NIST_P256`, `ECC_NIST_P384` | `EC_SIGN_P256_SHA256`, `EC_SIGN_P384_SHA384` |

Azure Key Vault has no ML-DSA or SLH-DSA keys; Azure stays a key-wrapping provider only.

## Configuration

| Variable | Default | Purpose |
|---|---|---|
| `REGISTERWERK_CRYPTO_KMS_AWS_ENABLED` | `false` | Keys of provider `AWS_KMS`; region and credentials from the AWS SDK's default chain |
| `REGISTERWERK_CRYPTO_KMS_GCP_ENABLED` | `false` | Keys of provider `GCP_KMS`; Application Default Credentials or GKE Workload Identity |

The backend's identity needs, per key:

- **AWS KMS**: `kms:GetPublicKey` and `kms:Sign`.
- **Cloud KMS**: `cloudkms.cryptoKeyVersions.get`, `cloudkms.cryptoKeyVersions.viewPublicKey` and
  `cloudkms.cryptoKeyVersions.useToSign` (a custom role, or `roles/cloudkms.signerVerifier` plus `roles/cloudkms.viewer`).

The [configured audit providers](../../platform/audit-log.md) (`registerwerk.audit.signing.provider=AWS_KMS` or
`GCP_KMS`) register their two configured keys at start-up and can open only those. With the setting above enabled,
the general source opens every registered key of the provider, a rotated audit key as well as keys of other purposes,
and takes precedence. It refuses AWS aliases, so the audit keys must then be configured by key id or ARN too.

## References

- **AWS KMS**: the key id or key ARN (multi-region `mrk-…` keys included). An alias is refused: it can be pointed at
  another key later.
- **Cloud KMS**: the key *version*, `projects/P/locations/L/keyRings/R/cryptoKeys/K/cryptoKeyVersions/N`. Pre-hash and
  external-μ key versions (`PQ_SIGN_HASH_SLH_DSA_…`, `…_EXTERNAL_MU`) are refused: their signatures are not those of
  the pure algorithms the registry verifies.

Before a key signs, the backend asks the KMS what kind of key the reference names (once per reference) and refuses a
key of another algorithm, a disabled version, or an encryption key.

## Making and activating a key

1. Create the key with your infrastructure code, for example
   `aws kms create-key --key-usage SIGN_VERIFY --key-spec ML_DSA_65` or
   `gcloud kms keys create audit-anchor-slhdsa --keyring R --location L --purpose asymmetric-signing --default-algorithm pq-sign-slh-dsa-sha2-128s`.
   Which protection levels (software, HSM) a region offers for an algorithm is the KMS's matter.
2. Register it (`POST /api/v1/admin/crypto/keys`, `REGISTRY_ADMIN`; the key is `PENDING` and signs nothing) with provider `AWS_KMS` or `GCP_KMS` and
   the reference as `keyRef`. `publicKey` may be left out: the backend then reads it from the KMS, which also saves
   wrapping Cloud KMS's raw post-quantum public key into a SubjectPublicKeyInfo. If it is given, it must be the KMS's.
3. Activate it (`POST /api/v1/admin/crypto/keys/{kid}/activate`, step-up and a second approver): the KMS signs a
   challenge that the registered public key must verify before the key signs anything real.

## Message sizes and checksums

- AWS KMS signs at most 4096 bytes of a raw message. A longer ML-DSA message is signed as *external μ*: the backend
  computes the 64-byte message representative of FIPS 204 from the public key and the message, and the result is the
  ordinary ML-DSA signature of the message. A longer Ed25519 message is refused, since AWS's alternative (Ed25519ph)
  is a different signature. ECDSA signs a digest made in the backend.
- Cloud KMS requests and responses carry CRC32C checksums, as Google recommends: a message the KMS did not confirm, a
  damaged signature or public key, or an answer for another key version is refused.

## Start-up check

With a source enabled, every `ACTIVE` key of its provider must name a reachable KMS key of the registered algorithm
whose public key is the registered one. In [production mode](production-mode.md) a failing active key refuses
start-up; otherwise it is logged. A `PENDING` key that fails is reported only.
