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
| **PAdES-B-T** | a TSA is configured (the default level then) | B-B plus an RFC 3161 *signature timestamp* over the signature value: proof from a third party that the signature existed at that time |
| **PAdES-B-LT** | `REGISTERWERK_DOCSIG_LEVEL=B-LT` | B-T plus a *document security store* (`/DSS`, an incremental update after the signature) with every certificate of the signer and the TSA and a current revocation list for each one that is not a root: a validator can check the signature years later without reaching the CA |
| **PAdES-B-LTA** | `REGISTERWERK_DOCSIG_LEVEL=B-LTA` | B-LT plus a *document timestamp* (`/Type /DocTimeStamp`, `/SubFilter /ETSI.RFC3161`) over the whole file, validation data included |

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

None of these is quantum-resistant. The protection against a future break is the timestamp, which dates the signature
before the break, and the register itself: a disputed statement is checked against the register, not only against its
signature.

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
| `REGISTERWERK_DOCSIG_LEVEL` | B-T with a TSA, else B-B | `B-B`, `B-T`, `B-LT` or `B-LTA`; B-T and above need a TSA |
| `REGISTERWERK_DOCSIG_TSA_URL` | — | An RFC 3161 timestamp service |
| `REGISTERWERK_DOCSIG_TSA_DIGEST` | `sha256` | The hash the timestamp request uses (`sha256`, `sha384`, `sha512`) |
| `REGISTERWERK_DOCSIG_TSA_TRUST` | — | A PEM file with the certificates the TSA must chain to; without it any TSA certificate with the timestamping usage is accepted |
| `REGISTERWERK_DOCSIG_CRL_MAX_AGE` | `1h` | B-LT and B-LTA: how long a fetched revocation list is reused at most (never past its next update) |
| `REGISTERWERK_DOCSIG_ALLOW_UNSIGNED` | `false` | Production mode only: start without a key and render unsigned PDFs |

Without a keystore the key comes from the key registry (next section).

### Key in a PKCS#12 file

The simplest form: the key is read into the backend's memory at start-up. Mount the file read-only (for example
through `extraVolumes` / `extraVolumeMounts` in the Helm chart) and pass the password from a secret.

### Key in an HSM or a cloud KMS

Without a keystore, the private key is the [key registry](../../platform/crypto-agility.md#keys)'s `ACTIVE`
`document-signature` key for the algorithm the policy produces (`ecdsa-p384` by default), in a
[PKCS#11 token](pkcs11-signing-keys.md) or a [cloud KMS](kms-signing-keys.md), and the certificate is the one attached
to that key. The key never enters the backend.

1. Make and register the key, for example `ecdsa-p384` in the HSM (`POST /api/v1/admin/crypto/keys/generate`) or in
   the KMS (`POST /api/v1/admin/crypto/keys`). It is `PENDING`.
2. Ask for a certificate signing request: `POST /api/v1/admin/crypto/keys/{kid}/csr` with
   `{"subject": "CN=Register Statements,O=Example Registrar AG,C=DE"}` (`REGISTRY_ADMIN`, step-up). The key signs the
   PKCS#10 request in its custody, and the backend checks the request against the registered public key. Give it to
   your CA.
3. Attach the certificate chain the CA returns: `POST /api/v1/admin/crypto/keys/{kid}/certificate` with
   `{"certificateChain": "-----BEGIN CERTIFICATE-----..."}`, leaf first (step-up and a second approver, because it
   decides whose name the register's documents carry). The backend refuses a certificate for another key, a chain
   whose certificates are not issued by the next one, a certificate that is not valid now, one whose key usage allows
   neither digital signatures nor non-repudiation, and one whose key does not match the registered algorithm.
4. Activate the key (step-up and a second approver). From the next document on it signs, under its certificate.

Key and certificate are looked up for every document, so neither an activation nor a renewed certificate needs a
restart, and activating a new key switches key and certificate together. A renewed certificate for the same key is
attached the same way (step 3) while the key is `ACTIVE`. Every request and attachment is an audit event
(`CRYPTO_KEY_CERTIFICATE_REQUESTED`, `CRYPTO_KEY_CERTIFICATE_ATTACHED` with the certificate's fingerprint, subject,
issuer, serial number and validity).

In production mode the backend refuses to start without a usable key, and the key can only be set up through the
running backend. On the very first start, set `REGISTERWERK_DOCSIG_ALLOW_UNSIGNED=true`, set up and activate the key,
then remove the setting and restart; a fresh register has issued no documents in between.

### Timestamps

Any RFC 3161 service works: a qualified trust service, a commercial TSA, or one you run. The backend asks for a
timestamp over the signature value with a random nonce and the TSA's certificate, and checks the answer before it
uses it: the status, the nonce, that the token covers this signature, the TSA's signature and its timestamping
certificate, and, with `REGISTERWERK_DOCSIG_TSA_TRUST`, the chain to one of the configured certificates. A timeout or
a server error is retried once.

If the TSA cannot be reached or its answer is not acceptable, **the document is not produced**: the request fails
with an error rather than returning a weaker PDF than the one the footer announces.

### Revocation lists (B-LT, B-LTA)

For each certificate of the signer's and the TSA's chain that is not a self-signed root, the backend fetches the
certificate revocation list (CRL) from the HTTP or HTTPS distribution point the certificate names, and checks it: signed
by the certificate's issuer, current (issued, not past its next update), and not listing the certificate. Only then
does it go into the PDF. A list is reused for `REGISTERWERK_DOCSIG_CRL_MAX_AGE`.

- A **revoked** certificate stops every document.
- A certificate **without a CRL distribution point**, or a list that cannot be fetched or is not acceptable, stops the
  document too: B-LT promises the validation data.
- OCSP is not used yet: a CA that publishes revocation only through OCSP cannot be used for B-LT; stay at B-T.

The backend must be able to reach the CA's CRL URLs (egress); at B-LT it checks that at start-up.

### Keeping documents valid for long

The document timestamp of B-LTA protects the validation data with the TSA's signature. It does not last forever: when
the TSA's algorithm or certificate nears its end, the holder of the PDF can add a new document timestamp (any PAdES
tool can). Registerwerk does not keep the PDFs it issues, so it cannot renew them itself; it keeps the register, which
is the record a statement is checked against.

## Checking a statement against the register

A register statement (Registerauszug, or the holding confirmation of a collective entry) also carries, in its
footer, what is needed to check it **without its signature**:

- the **verification number** (*Prüfnummer*): the id of the statement's row in the register, random;
- the **content digest** (*Inhalts-Prüfsumme*): the SHA-256 digest the register recorded over the content the
  statement discloses (asset, holder, nominal amount, wallet, restrictions, issue date and occasion).

Anyone holding the statement can ask the register:

```bash
curl "https://<register-host>/api/v1/public/register-statements/<Prüfnummer>/verification?digest=<Prüfsumme>"
# {"match":true,"issuedOn":"2026-12-08","trigger":"ANNUAL"}
```

`match` is `true` only if the register issued a statement with exactly this number and this digest. An unknown
number, another digest or a malformed digest all get `{"match":false}`, so the endpoint says nothing about a statement
to someone who does not already hold it, and since the number is random it cannot be used to guess register content.
No sign-in is needed (`/api/v1/public/**`; behind Kong it is rate-limited).

This check does not depend on any signature algorithm, so it still works if the signature's algorithm is broken (see
the [broken signature algorithm playbook](algorithm-break-playbook.md)); it does depend on reaching the register over
TLS. A same-day repeat download of unchanged content prints the same number; changed content gets a new one.

Register extracts, tax certificates, position statements and corporate-action confirmations carry only the signature
for now.

## Start-up and monitoring

At start-up the backend signs a test message with the configured key and checks it against the certificate. It also
checks that the policy accepts the algorithm, that the algorithm is not `BROKEN`, that the certificate is valid now
and allows digital signatures or non-repudiation, in production mode the RSA key size, and at B-LT and B-LTA that the
revocation lists of the signer's chain can be fetched and do not list it.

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
writes PDFs with each algorithm at B-B and B-T, and at B-LT and B-LTA, and DSS must recognise each one at its PAdES
level and report it as passed. For B-LT and B-LTA the validator trusts only the root and fetches nothing, so the
certificates and revocation lists must be in the file; as a control, a B-T file of the same CA, which carries no
revocation data, must come out indeterminate. A PDF changed after signing must fail.

```bash
scripts/pades-validation-drill.sh                                     # in a throwaway container
MAVEN_OFFLINE=1 DOCKER_NETWORK=host scripts/pades-validation-drill.sh # backend dependencies from ~/.m2 only
```

The drill runs in CI when the crypto module or the drill changes, and weekly
(`.github/workflows/crypto-drills.yml`). It uses a test PKI, so DSS is told to trust the test certificates; whether
your production certificate is trusted by a reader depends on your CA, which the drill does not cover.
