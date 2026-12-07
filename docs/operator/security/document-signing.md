---
title: Signed register documents (PAdES)
description: How Registerwerk signs register extracts, statements and certificates as PAdES baseline PDFs, where the key can live, and how an independent validator checks the result.
---

# Signed register documents (PAdES)

The PDFs Registerwerk renders for holders and issuers carry an electronic signature:

- register extracts (`registertransfer`),
- register statements (Depotauszüge, `registerstatement`),
- position statements, tax certificates (Steuerbescheinigungen) and corporate-action confirmations (`corporateactions`).

The crypto module signs all of them with one signer. Each document says in its footer what it carries, for example
*Dieses Dokument wird digital signiert (PAdES-B-T, ECDSA P-384).* Without a configured key the footer says nothing
about a signature and the PDF is unsigned (see [Without a key](#without-a-key)).

!!! note "An electronic signature, not a qualified one"
    The signature shows that the document comes from the register operator's key and has not changed since. Whether
    it is an advanced or qualified electronic seal under eIDAS depends on the certificate and the device that holds
    the key, which are the operator's choice. Registerwerk does not make a signature qualified.

## Format

The signatures follow the PAdES baseline profiles (ETSI EN 319 142-1):

| Level | When | What the PDF holds |
|---|---|---|
| **PAdES-B-B** | a key is configured | a CAdES detached signature (`/SubFilter /ETSI.CAdES.detached`) over the whole file, with the signer's certificate chain and the *signing-certificate-v2* attribute that binds the signature to that certificate. The signing time is in the signature dictionary (`/M`), not in the signature, as the profile requires |
| **PAdES-B-T** | a TSA is configured as well | B-B plus an RFC 3161 *signature timestamp* over the signature value: proof from a third party that the signature existed at that time |

Every signature is checked against the certificate before the document leaves the backend; a key that does not
belong to the certificate produces an error, never a document.

## Algorithms

The algorithm follows the certificate's key and must be one the `document-signature` purpose of the
[crypto policy](../../platform/crypto-agility.md#purposes-and-policy) accepts:

| Algorithm id | Key | Signature | Notes |
|---|---|---|---|
| `ecdsa-p384` | EC P-384 | ECDSA with SHA-384 | the default the policy produces with |
| `ecdsa-p256` | EC P-256 | ECDSA with SHA-256 | accepted |
| `rsa-pkcs1-sha256` | RSA | PKCS#1 v1.5 with SHA-256 | accepted; at least 3072 bits in production mode, 2048 outside it |

Two algorithms are deliberately not offered:

- **Ed25519**: the EU validation rules (ETSI TS 119 312, as EU DSS applies them) do not authorise EdDSA for creating
  signatures, so a validator would report the document as indeterminate.
- **ML-DSA and the other post-quantum signatures**: PDF readers and the eIDAS validation rules do not accept them in
  PDF signatures yet. When they do, the signer follows the certificate and the policy; no document format changes.

None of these is quantum-resistant. The protection against a future break is the timestamp and its renewal, and the
register itself: a disputed statement is checked against the register, not only against its signature.

To restrict the algorithms, set the purpose's lists, for example only P-384:

```properties
registerwerk.crypto.purposes.document-signature.produce=ecdsa-p384
registerwerk.crypto.purposes.document-signature.accept=ecdsa-p384
```

## Configuration

| Variable | Default | Purpose |
|---|---|---|
| `REGISTERWERK_DOCSIG_KEYSTORE_PATH` | — | A PKCS#12 file with the key and its certificate chain |
| `REGISTERWERK_DOCSIG_KEYSTORE_PASSWORD` / `_KEY_ALIAS` / `_KEY_PASSWORD` | — | Its password, the key's alias, and the key's password if it differs |
| `REGISTERWERK_DOCSIG_CERTIFICATE_CHAIN` | — | Instead of a keystore: a PEM file with the certificate chain, leaf first; the key is the crypto module's `ACTIVE` `document-signature` key |
| `REGISTERWERK_DOCSIG_TSA_URL` | — | An RFC 3161 timestamp service; makes the signatures PAdES-B-T |
| `REGISTERWERK_DOCSIG_TSA_DIGEST` | `sha256` | The hash the timestamp request uses (`sha256`, `sha384`, `sha512`) |
| `REGISTERWERK_DOCSIG_TSA_TRUST` | — | A PEM file with the certificates the TSA must chain to; without it any TSA certificate with the timestamping usage is accepted |
| `REGISTERWERK_DOCSIG_ALLOW_UNSIGNED` | `false` | Production mode only: start without a key and render unsigned PDFs |

Set either the keystore or the certificate chain, not both.

### Key in a PKCS#12 file

The simplest form: the key is read into the backend's memory at start-up. Mount the file read-only (for example
through `extraVolumes` / `extraVolumeMounts` in the Helm chart) and pass the password from a secret.

### Key in an HSM or a cloud KMS

With `REGISTERWERK_DOCSIG_CERTIFICATE_CHAIN`, the private key is the one the [key registry](../../platform/crypto-agility.md#keys)
holds for the `document-signature` purpose: in a [PKCS#11 token](pkcs11-signing-keys.md) or a
[cloud KMS](kms-signing-keys.md). The key never enters the backend.

1. Make and register the key, for example `ecdsa-p384` in the HSM (`POST /api/v1/admin/crypto/keys/generate`) or
   in the KMS (`POST /api/v1/admin/crypto/keys`).
2. Have your certificate authority issue a certificate for the key's public key (`GET /api/v1/public/crypto/keys`
   lists it). A CA usually wants a certificate signing request signed by the key; Registerwerk does not make one yet,
   so use the HSM's or KMS's own tooling (for a PKCS#11 token, for example, OpenSSL's `pkcs11` provider).
3. Activate the key (step-up and a second approver), put the chain into the PEM file and restart the backend.

The key in the registry and the certificate in the file must match. If a new key is activated while the backend
still has the old certificate configured, PDFs fail to render until the new chain is rolled out: the backend refuses
to sign with a key the configured certificate does not name. So activate the new key and roll out its certificate
together.

### Timestamps

Any RFC 3161 service works: a qualified trust service, a commercial TSA, or one you run. The backend asks for a
timestamp over the signature value with a random nonce and the TSA's certificate, and checks the answer before it
uses it: the status, the nonce, that the token covers this signature, the TSA's signature and its timestamping
certificate, and, with `REGISTERWERK_DOCSIG_TSA_TRUST`, the chain to one of the configured certificates. A timeout or
a server error is retried once.

If the TSA cannot be reached or its answer is not acceptable, **the document is not produced**: the request fails
with an error rather than returning a weaker PDF than the one the footer announces.

## Start-up and monitoring

At start-up the backend signs a test message with the configured key and checks it against the certificate. It also
checks that the policy accepts the algorithm, that the algorithm is not `BROKEN`, that the certificate is valid now
and allows digital signatures or non-repudiation, and, in production mode, the RSA key size.

- In [production mode](production-mode.md) a failed check refuses start-up.
- Outside production mode it is logged. A missing or unusable certificate means unsigned PDFs; a key that does not
  match the certificate makes PDF rendering fail.

The gauge `registerwerk_docsig_configured` is `1` while PDFs are signed and `0` while they are rendered unsigned, for
example because the certificate has expired. Alert on `0` and on the certificate's expiry date.

## Without a key

Outside production mode a missing key is a warning; the PDFs are rendered unsigned and say nothing about a signature.
In production mode the backend refuses to start without a key, unless `REGISTERWERK_DOCSIG_ALLOW_UNSIGNED=true`
records the decision to issue unsigned documents ([known limitation T7-01](../../platform/known-limitations.md)).

## Independent check

A drill checks the signatures with an independent validator, the EU Commission's DSS library: the backend's signer
writes PDFs with each algorithm, with and without a timestamp, and DSS must recognise each one at its PAdES level and
report it as passed. A PDF changed after signing must fail.

```bash
scripts/pades-validation-drill.sh                                     # in a throwaway container
MAVEN_OFFLINE=1 DOCKER_NETWORK=host scripts/pades-validation-drill.sh # backend dependencies from ~/.m2 only
```

The drill runs in CI when the crypto module or the drill changes, and weekly
(`.github/workflows/crypto-drills.yml`). It uses a test PKI, so DSS is told to trust the test certificates; whether
your production certificate is trusted by a reader depends on your CA, which the drill does not cover.
