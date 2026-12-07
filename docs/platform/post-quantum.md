---
title: Post-quantum cryptography
description: Which of Registerwerk's cryptography resists quantum computers, which does not, and why.
---

# Post-quantum cryptography

A large quantum computer would break the public-key schemes in use today (RSA and elliptic curves) but only
weaken symmetric ciphers and hash functions. Two risks follow:

- **Harvest now, decrypt later.** Anything encrypted or wrapped with a public-key scheme and recorded today
  could be decrypted later. This concerns data in transit and key wrapping.
- **Forging later.** A signature scheme broken in the future lets someone forge signatures, including ones
  that appear to be old. This matters for evidence that must stay trustworthy for years, above all the
  register's audit trail.

Registerwerk therefore uses post-quantum or quantum-resistant algorithms wherever **it** chooses the
algorithm. Where a blockchain, an identity provider or a standard dictates it, the dependency is listed
below. This is an engineering inventory, not a certification.

## What Registerwerk controls

| Use | Algorithm | Status |
|---|---|---|
| Audit row, anchor and export signatures | **hybrid Ed25519 + ML-DSA-65** (FIPS 204), both must verify | post-quantum; hybrid so a flaw in either scheme alone is not enough ([audit log](audit-log.md)) |
| Audit hash chain, anchor and export digests | SHA-384 | quantum-resistant |
| Where those signing keys live | environment seed, a PKCS#11 3.2 token, AWS KMS (ML-DSA) or Cloud KMS (ML-DSA, SLH-DSA), for any signature purpose | see [PKCS#11](../operator/security/pkcs11-signing-keys.md) and [KMS](../operator/security/kms-signing-keys.md) signing keys |
| Wallet keystores | AEAD envelope (AES-256-GCM by policy), random per-wallet data key; the cipher and KEK are recorded in the file ([crypto-agility](crypto-agility.md)) | quantum-resistant |
| Wrapping of data keys: AWS KMS, GCP KMS | their symmetric keys (AES-256-GCM) | quantum-resistant |
| Wrapping of data keys: Azure | AES-256 key wrap (`A256KW`) with a Managed HSM key; RSA-OAEP is not used | quantum-resistant; requires Azure Key Vault **Managed HSM** |
| Wrapping with the development KEK | AES-256-GCM, key derived with HKDF-SHA-384 | quantum-resistant (development only) |
| TOTP secrets, webhook secrets, Travel Rule keys | the same envelope encryption (`enc:v2`, self-describing; `enc:v1` still readable) | quantum-resistant |
| Registerwerk's own tokens (session, step-up, dual control) | HS512, secret of at least 64 bytes | quantum-resistant |
| Webhook and Travel Rule message authentication | HMAC-SHA256 with a shared key | quantum-resistant |

Earlier formats are not migrated: Registerwerk has no production data. The backend **refuses to start** with
operator keystores of an earlier format (Web3 v3, PBKDF2 or untyped envelopes), with development-KEK data
keys derived the earlier way, and with plaintext TOTP secrets, and says which accounts or wallets are
affected. Export such keys with the previous version and import them again, or recreate the wallets and
enrol TOTP again.

## TLS key exchange

TLS 1.3 with the hybrid group `X25519MLKEM768` (ML-KEM, FIPS 203) protects recorded traffic against later
decryption. It needs support on both ends.

| Connection | Status |
|---|---|
| Browser → TLS termination with nginx 1.30 / OpenSSL 3.5 or newer | negotiated by default with current browsers; no configuration needed |
| Browser → Kong 3.9 (`:8443`) | **not available**: the Kong 3.9.4 image uses OpenSSL 3.2. Do not make Kong the public TLS edge; terminate TLS in front of it |
| Kubernetes ingress | depends on the ingress controller's OpenSSL; check it as shown below |
| Backend → KMS, RPC nodes, SMTP and other services (Java TLS) | **not available** in JDK 25; Java's TLS gets hybrid ML-KEM in a later JDK |

Check a TLS endpoint with OpenSSL 3.5 or newer:

```bash
echo | openssl s_client -connect <host>:443 -groups X25519MLKEM768 -brief
# expected: "Negotiated TLS1.3 group: X25519MLKEM768"
```

If you pin `ssl_ecdh_curve` (nginx) or the controller's `ssl-ecdh-curve` setting, put `X25519MLKEM768`
first; an older list without it removes the post-quantum group.

TLS **certificates** still use RSA or ECDSA. They authenticate the server at connection time, so a future
break does not expose recorded traffic; post-quantum certificates depend on public certificate authorities
and browsers.

## Dictated by others

These stay classical until the platform that defines them changes.

| Use | Algorithm | Dictated by |
|---|---|---|
| EVM transactions, ERC-3643 claims, dApp manifest signatures | ECDSA secp256k1 | Ethereum and compatible chains |
| Solana and Stellar transactions | Ed25519 | the chains |
| Starknet transactions | ECDSA on the STARK curve | the OpenZeppelin account class in use |
| Canton transactions | the participant's keys | the Canton participant and synchronizer |
| Confidential tokens | Zama's FHE is lattice-based; its key management signs with ECDSA | the Zama protocol |
| Customer sign-in | RS256 tokens | Microsoft Entra ID or your identity provider |
| Authenticator codes (TOTP) | HMAC-SHA1 (the hash is recorded per enrolment) with a random secret | authenticator apps (RFC 6238); a keyed hash, not broken by Shor's algorithm |
| Register extracts and statements (PDF signatures) | ECDSA P-384 by default (P-256, RSA ≥ 3072 accepted), PAdES-B-B up to B-LTA with RFC 3161 timestamps; see [signed register documents](../operator/security/document-signing.md) | PDF readers and eIDAS do not yet accept ML-DSA in CMS signatures |
| Chaincache API tokens | HS256 | the Chaincache service, which validates them |
| TLS to third parties | classical key exchange unless they support ML-KEM | the third party and JDK 25 |

Assets on a chain are as safe as that chain's signature scheme. If a quantum threat becomes concrete, the
register can freeze and correct positions (§§ 24, 26 eWpG) and reissue on a migrated chain; the register,
not the chain, is the legal record.

## Roadmap to watch

- **Ethereum**: draft proposals add precompiles that verify post-quantum signatures (EIP-8051 for ML-DSA,
  EIP-8052 for Falcon). With account abstraction, a wallet contract could then use them.
- **Starknet**: accounts are contracts, so a post-quantum account class is possible once verifying its
  signatures is affordable.
- **Solana, Stellar, Canton**: follow the chains' own post-quantum announcements; Registerwerk will adopt
  what they ship.
- **Java**: enable hybrid TLS key exchange with the JDK release that adds it.
- **PDF signatures**: move to ML-DSA once signature readers and the eIDAS framework accept it.
