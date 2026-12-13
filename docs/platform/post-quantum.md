---
title: Post-quantum cryptography
description: What in Registerwerk would survive a quantum computer or a break of RSA and elliptic curves, what would not, and what to configure.
---

# Post-quantum cryptography

A large quantum computer would break the public-key schemes in use today (RSA and elliptic curves) but only weaken
symmetric ciphers and hash functions. A purely mathematical break of RSA or elliptic curves would have the same effect,
possibly without warning. Two risks follow:

- **Harvest now, decrypt later.** Traffic or data recorded today could be decrypted later. This concerns connections
  and the wrapping of keys.
- **Forging.** Whoever breaks a signature scheme can sign as its key holder, and can produce signatures that appear to
  be old. This matters for on-chain authority and for evidence that must stay trustworthy for years.

!!! warning "The short answer"
    Registerwerk's own audit evidence, tokens and secrets are protected by hybrid or symmetric cryptography. **Holder
    wallets and, unless you set up the registry smart account, the operator's on-chain authority are not**: the chains
    verify elliptic-curve signatures. TLS certificates, PDF signatures, customer sign-in and release signing are
    classical too. This is an engineering inventory, not a certification.

How the choice of algorithm can be changed is described in [Crypto-agility](crypto-agility.md), the generated list of
algorithms in the [cryptographic inventory](../compliance/crypto-inventory.md), and what to do when a scheme breaks in
the [playbook](../operator/security/algorithm-break-playbook.md).

## Registerwerk's own data

| Use | Algorithm | Status |
|---|---|---|
| Audit row, anchor and export signatures | hybrid Ed25519 + ML-DSA-65 (FIPS 204), both must verify | post-quantum; hybrid, so a flaw in one scheme alone is not enough. A second post-quantum family (SLH-DSA, FIPS 205) can be [added by policy](crypto-agility.md#purposes-and-policy) |
| Audit hash chain, anchor and export digests | SHA-384 | quantum-resistant |
| Where the signing keys live | environment seed (development), PKCS#11 3.2 token, AWS KMS, Cloud KMS | [PKCS#11](../operator/security/pkcs11-signing-keys.md) and [KMS](../operator/security/kms-signing-keys.md) keys |
| Wallet keystores, TOTP, webhook and Travel Rule secrets | AEAD envelope (AES-256-GCM by policy) with a random data key | quantum-resistant |
| Wrapping of data keys | AWS KMS and Cloud KMS symmetric keys; Azure `A256KW` (needs Managed HSM); development key with HKDF-SHA-384 | quantum-resistant |
| Zama relayer's key at rest | AEAD under a key derived with HKDF-SHA-384 | quantum-resistant |
| Registerwerk's tokens (session, step-up, dual control) | HS512 | quantum-resistant |
| Webhook and Travel Rule message authentication | HMAC-SHA-256 | quantum-resistant |
| Database backups in object storage | AES-256 at rest, [depending on the settings](../operator/maintenance/backups.md) | quantum-resistant |

## On chain

A chain decides which signatures it verifies. A contract can decide for itself, which is where Registerwerk has a
choice on EVM chains.

| Signature | Scheme | After a break of elliptic curves |
|---|---|---|
| Transactions of an ordinary operator wallet (EVM) | secp256k1 | forgeable: every role the key holds |
| Operations of the [registry smart account](../operator/security/registry-smart-account.md) | secp256k1 **and** SLH-DSA-SHA2-128s | holds while SLH-DSA holds |
| Claims recorded by the account's `RegistryClaimIssuer` | none per claim, the account's operation records them | as the account |
| Claims signed for an ONCHAINID `ClaimIssuer` (ERC-3643) | secp256k1 | forgeable |
| Gas-sponsorship vouchers | `EwpgPaymaster` accepts any ERC-7913 signer; the backend signs with secp256k1 | forgeable |
| Wallet consent and proofs (`OrgRegistry`, dApp manifests, Travel Rule) | ECDSA, or the wallet contract's own check (ERC-1271) | as the wallet |
| Token permits (EIP-2612, used by the example bond desk) | ECDSA; the standard has no contract signature | as the holder's key |
| Passkey account (`EwpgPasskeyAccount`, a reference contract the backend does not use) | WebAuthn P-256 and a guardian key | forgeable |
| Holder wallets | the chain's scheme | forgeable: [move the holder](../operator/customers/key-migration.md) |
| Solana and Stellar accounts | Ed25519 (the address is the public key) | forgeable |
| Starknet accounts | STARK curve | forgeable |
| Canton | the participant's keys | the participant's decision |
| Confidential tokens (Zama) | the encryption is lattice-based; decryption permits are ECDSA | encryption holds, permits do not |

!!! warning "The smart account has limits"
    Its SLH-DSA verifier is Registerwerk's own contract and **no third party has audited it**; each operation costs
    about 0.8 million gas more. The account protects the roles handed over to it, not holder wallets, not the roles you
    leave on the old key and not contracts that bind an address at deployment.

The register, not the chain, is the legal record in Registerwerk's model: positions on an exposed chain can be frozen,
corrected and reissued through the correction paths for §§ 24 and 26 eWpG. Whether such a correction has legal effect
depends on the operator, the instrument and the jurisdiction ([eWpG notes](../legal/ewpg.md)).

## Connections

TLS 1.3 with the hybrid group `X25519MLKEM768` (X25519 and ML-KEM, FIPS 203) protects recorded traffic. Both ends have
to support it.

| Connection | Status |
|---|---|
| Backend to other services over TLS (RPC nodes, KMS, key vaults, SMTP, database) | offered first, without configuration, by Java 25.0.5 and by the Netty and gRPC engines of the cloud SDKs. It is used when the other end supports it. A test fails if a dependency stops offering it |
| Backend to an SFTP server (regulatory reports) | hybrid SSH key exchange (`sntrup761x25519`, `mlkem768x25519`) offered first |
| Zama relayer and other Node 26 services | offered first by Node's own default |
| Browser to your TLS terminator | needs OpenSSL 3.5, BoringSSL or Go 1.24 (or newer) on the server; current browsers offer it |
| Kong 3.9.4 (`:8443`) | **not available** (OpenSSL 3.2). Terminate public TLS in front of Kong |
| PostgreSQL | **only when configured**, see below |
| Between the containers of a compose stack or cluster | plain HTTP; encrypting it is a service-mesh decision |

The container images of Registerwerk serve plain HTTP. TLS terminates at your ingress, load balancer or reverse proxy,
so that is where browser traffic gets or does not get the hybrid group. Check an endpoint with OpenSSL 3.5 or newer:

```bash
echo | openssl s_client -connect <host>:443 -groups X25519MLKEM768 -brief
# expected: "Negotiated TLS1.3 group: X25519MLKEM768"
```

If you pin `ssl_ecdh_curve` (nginx) or `ssl-ecdh-curve` (ingress-nginx), put `X25519MLKEM768` first; a list without it
removes the post-quantum group. The backend's image is built from a moving tag (`eclipse-temurin:25-jre-alpine`): build
with `--pull` so that a cached, older Java is not reused.

### PostgreSQL

PostgreSQL 18 offers only classical groups unless `ssl_groups` says otherwise.

For the compose stack, an opt-in overlay creates a private CA, turns TLS on with the hybrid group first and makes the
backend verify certificate and host name:

```bash
docker compose -f docker-compose.yml -f docker-compose.pgtls.yml up --build
```

Set `MONITORING_DB_SSLMODE=require` for the monitoring stack with it. Elsewhere, set the server's
`ssl_groups=X25519MLKEM768:X25519:prime256v1` (the server needs OpenSSL 3.5) and give the backend
`DB_URL=jdbc:postgresql://<host>:5432/registerwerk?sslmode=verify-full&sslrootcert=<CA file>`. For CloudNativePG see
`deploy/helm/registerwerk/examples/cnpg-cluster.yaml`. A managed database offers what its provider offers; with the
Cloud SQL Auth Proxy the connection beyond the pod is the proxy's.

## Certificates, documents, sign-in and releases

These stay classical until the platform that defines them changes.

| Use | Algorithm | Waiting for |
|---|---|---|
| TLS certificates, Travel Rule mTLS | RSA or ECDSA | public certificate authorities and browsers. They authenticate at connection time, so a later break does not expose recorded traffic |
| [Register statements (PDF)](../operator/security/document-signing.md) | ECDSA P-384 by default, PAdES up to B-LTA | PDF readers and eIDAS accepting ML-DSA. A statement can be [checked against the register](../operator/security/document-signing.md#checking-a-statement-against-the-register) instead |
| Customer sign-in | RS256 | Microsoft Entra ID or your identity provider. `ENTRA_ENABLED=false` falls back to the built-in login |
| Authenticator codes (TOTP) | HMAC | not affected: a keyed hash |
| Chaincache API tokens | HMAC | not affected |
| Container images, SBOM and Helm charts of a release | cosign keyless: **ECDSA P-256** certificates and log signatures from Sigstore | Sigstore adopting post-quantum signatures. Until then, record the digests of what you deployed |

## Roadmap to watch

- **Ethereum**: draft proposals add precompiles for post-quantum signatures (EIP-8051 for ML-DSA, EIP-8052 for Falcon).
  The registry account names its verifier as an address, so a new verifier can replace the current one without moving a
  role.
- **Solana, Stellar, Starknet, Canton**: Registerwerk will adopt what the chains ship. The
  [chain capability registry](crypto-agility.md#chain-capabilities) records what is planned or possible per chain.
- **PDF signatures, certificates, identity providers, Sigstore**: when they accept post-quantum algorithms.
