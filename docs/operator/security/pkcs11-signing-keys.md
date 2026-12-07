---
title: Post-quantum signing keys in a PKCS#11 token
description: Keep the crypto module's signing keys (audit trail, exports, any signature purpose) in a PKCS#11 3.2 token, including ML-DSA and SLH-DSA.
---

# Post-quantum signing keys in a PKCS#11 token

The crypto module can keep its signing keys in a hardware security module or any other PKCS#11 token: the audit row,
anchor and export keys, and any other signature purpose of the [key registry](../../platform/crypto-agility.md#keys).
The private key is made in the token, never leaves it, and every signature is made there. Verification never asks the
token: signatures are checked against the public key stored in the registry, so an HSM outage stops signing but not
checking.

This is separate from [HSM-backed wallets](hsm-wallets.md), which sign EVM transactions with secp256k1 through the
JDK's SunPKCS11 provider. Both may load the same PKCS#11 module.

## What a token must offer

The backend uses the mechanisms of **PKCS#11 3.2** (OASIS):

| Algorithm id | Key type | Key generation | Signature | Parameter set |
|---|---|---|---|---|
| `ml-dsa-44`, `ml-dsa-65`, `ml-dsa-87` | `CKK_ML_DSA` (0x4a) | `CKM_ML_DSA_KEY_PAIR_GEN` (0x1c) | `CKM_ML_DSA` (0x1d), pure, empty context | `CKP_ML_DSA_44/65/87` (1, 2, 3) |
| `slh-dsa-sha2-128s`, `-192s`, `-256s` | `CKK_SLH_DSA` (0x4b) | `CKM_SLH_DSA_KEY_PAIR_GEN` (0x2d) | `CKM_SLH_DSA` (0x2e), pure, empty context | `CKP_SLH_DSA_SHA2_128S/192S/256S` (1, 5, 9) |
| `ed25519` | `CKK_EC_EDWARDS` | `CKM_EC_EDWARDS_KEY_PAIR_GEN` | `CKM_EDDSA` | curve OID 1.3.101.112 |
| `ecdsa-p256`, `ecdsa-p384` | `CKK_EC` | `CKM_EC_KEY_PAIR_GEN` | `CKM_ECDSA_SHA256`, `CKM_ECDSA_SHA384` | named curve |

A token that implemented an algorithm with **vendor-defined** numbers before PKCS#11 3.2 existed can be used by
overriding them per algorithm (decimal or `0x` hexadecimal):

```yaml
registerwerk:
  crypto:
    pkcs11:
      mechanisms:
        ml-dsa-65:
          key-type: "0x80000041"
          key-gen: "0x80000042"
          sign: "0x80000043"
          parameter-set: "0x2"
```

Take the numbers from the vendor's documentation; Registerwerk does not guess them. Stateful hash-based signatures
(LMS, XMSS) are not offered: they are safe only inside a token that guarantees the state is never reused, and no
purpose here needs them yet. Falcon (FN-DSA) has no PKCS#11 mechanism yet.

## Configuration

| Variable | Default | Purpose |
|---|---|---|
| `REGISTERWERK_CRYPTO_PKCS11_ENABLED` | `false` | Turns the PKCS#11 key source on |
| `REGISTERWERK_CRYPTO_PKCS11_LIBRARY` | — | Path of the vendor's PKCS#11 module (`.so`) inside the backend container |
| `REGISTERWERK_CRYPTO_PKCS11_TOKEN_LABEL` | — | Label of the token to use; may stay blank when the module shows exactly one token |
| `REGISTERWERK_CRYPTO_PKCS11_PIN` | — | User PIN of that token; from a secret store, never a file in the image |

The backend logs in once and keeps that login for its lifetime; each signature runs in its own short session, and the
key is looked up by its reference every time. If the token is reset or the login is lost, the backend logs in again
once and retries.

!!! warning "The module must fit the container"
    The backend binds the module through the JDK's foreign function API (SunPKCS11 in JDK 25 does not know the
    PKCS#11 3.2 mechanisms). It needs a 64-bit Linux or macOS process; Windows is refused. The module is loaded into the
    backend process, so it must be built for the image's C library: the published backend image is Alpine (musl), and
    most vendor modules are built for glibc. For those, build the backend on a glibc-based JRE image
    (`eclipse-temurin:25-jre`) and install the vendor client there. The jar's manifest already allows native access
    (`Enable-Native-Access: ALL-UNNAMED`), so `JAVA_OPTS` needs no extra flag.

## Making and activating a key

1. Check what the token offers: `GET /api/v1/admin/crypto/custody/PKCS11` lists every algorithm with the mechanisms it
   needs and whether the token reports them, together with the token's label, manufacturer and model.
2. Generate the key pair in the token: `POST /api/v1/admin/crypto/keys/generate` with
   `{"kid": "audit-row-mldsa65-2027", "purpose": "audit-row", "algorithm": "ml-dsa-65", "provider": "PKCS11"}`
   (`REGISTRY_ADMIN`, step-up). The private key is a token object that is private, sensitive, not extractable and may
   only sign; the key id becomes its label, and 16 random bytes its `CKA_ID`. The public key is read from the token and
   registered as a `PENDING` key whose reference is an RFC 7512 URI
   (`pkcs11:token=…;object=audit-row-mldsa65-2027;id=%..;type=private`). If the registration fails, the new objects are
   removed from the token again.
3. Activate it like any other key (`POST /api/v1/admin/crypto/keys/{kid}/activate`, step-up and a second approver): the
   token signs a challenge that the registered public key must verify before the key signs anything real.

A key that was made with the vendor's own tools is registered with `POST /api/v1/admin/crypto/keys`: provider `PKCS11`,
the RFC 7512 reference of the private key as `keyRef`, and the public key as base64 SubjectPublicKeyInfo. A reference
names the key by `object` (label), `id` or both, and may name the `token`. It must not carry a PIN or a module path
(`pin-value`, `pin-source` and `?module-path=` are refused): those come from configuration only. Before every
signature the backend checks that exactly one private key matches, and that its key type and parameter set are those of
the registered algorithm.

## Start-up check

At start-up every `ACTIVE` key of provider `PKCS11` must be usable: PKCS#11 enabled, token reachable and logged in, the
sign mechanism reported by the token, and exactly one private key of the right type under the key's reference. In
[production mode](production-mode.md) an unusable active key refuses start-up; otherwise it is logged. A `PENDING` key
that is not usable is reported only.

## Drill

`scripts/pkcs11-pq-drill.sh` runs the backend's PKCS#11 code against a real PKCS#11 3.2 token in a throwaway container:
kryoptic (on OpenSSL 3.5) in Fedora 44 with a JDK 25. For every algorithm above it generates a key pair in the token,
signs there, and verifies the signature locally against the public key; it also compares every PKCS#11 constant and
function-list position the binding uses with the token's own header, signs from eight threads at once, and checks the
refusals (wrong key type, wrong parameter set, missing key, other token). Nothing is installed on the machine that runs
it, and the image is removed afterwards. CI runs it when the crypto module changes, and weekly
(`.github/workflows/crypto-drills.yml`).

The drill shows that the binding speaks PKCS#11 3.2 correctly; it is not a certification of any HSM. Run it, or the
equivalent checks above, against the vendor's module before relying on a production token.
