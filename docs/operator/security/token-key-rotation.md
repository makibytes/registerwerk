---
title: Token secret rotation
description: Replace JWT_DEV_SECRET, the HS512 key of Registerwerk's own tokens, without logging anybody out, and see when the old secret is no longer in use.
---

# Rotating the token secret

`JWT_DEV_SECRET` is the HS512 key of every token Registerwerk issues itself: operator and built-in customer sessions,
impersonation sessions, step-up tokens and dual-control approvals. Rotate it on a schedule, after any exposure (a log,
a backup, a departed administrator with access to the environment), and when a lower environment shared it.

HMAC-SHA-512 is not weakened by a break of elliptic-curve or RSA signatures, so a rotation is not part of the
[algorithm break playbook](algorithm-break-playbook.md) unless the secret itself may have been exposed.

## How it works

Every token names the secret that signed it in its `kid` header. The key id is a thumbprint of the secret
([RFC 7638](https://www.rfc-editor.org/rfc/rfc7638)), so it follows the secret: it is the same whether that secret is
the active one or an old one. The backend holds a small key ring:

| Setting | Role |
|---|---|
| `JWT_DEV_SECRET` | the **active** secret: signs every new token, and verifies |
| `JWT_PREVIOUS_SECRETS` | comma-separated **verify-only** secrets: never sign, still verify tokens they signed |

Tokens minted before key ids existed carry no `kid` and are checked against every secret of the ring. Every secret must
be at least 64 bytes (`openssl rand -base64 64 | tr -d '\n'`), the same secret may not be listed twice, and at most four
previous secrets are accepted.

## Procedure (three rollouts)

A rolling deployment runs old and new nodes side by side. If the active secret changed in a single step, a node that
still had the old ring would refuse the tokens the new nodes sign. Teach every node the new secret *first*:

1. **Add the new secret as verify-only.** `JWT_PREVIOUS_SECRETS=<new>`; `JWT_DEV_SECRET` is still the old one. Roll
   out and wait until every node runs this configuration.
2. **Switch.** `JWT_DEV_SECRET=<new>`, `JWT_PREVIOUS_SECRETS=<old>`. Roll out. New tokens are now signed with the new
   secret; sessions signed before still verify through the old one.
3. **Retire.** Once the longest-lived token signed with the old secret has expired, empty `JWT_PREVIOUS_SECRETS`.
   Sessions last `registerwerk.auth.token-ttl-seconds` (8 hours by default); step-up and approval tokens are much
   shorter.

If the old secret was **exposed**, do not rotate gradually: put only the new secret in `JWT_DEV_SECRET`, leave
`JWT_PREVIOUS_SECRETS` empty and accept that everybody signs in again. Anyone holding the old secret can mint a token for
any user for as long as it stays in the ring.

## Seeing when the old secret is unused

`registerwerk_auth_token_verifications_total{source}` counts verified tokens by where the key came from:

| `source` | Meaning |
|---|---|
| `local` | signed by the active secret |
| `local-previous-key` | signed by a verify-only secret: the old secret is still in use |
| `local-no-kid` | minted before key ids existed |
| `oidc` | issued by the identity provider |

When `local-previous-key` has been flat for longer than the token lifetime, the old secret can go. Step-up and
dual-control tokens are verified by a separate decoder and are not counted; they live for minutes, far less than a
session.

## Emergency switch for sign-in algorithms

The decoder also consults the [crypto policy](../../platform/crypto-agility.md). If an algorithm is declared broken
(`registerwerk.crypto.algorithm-states.rsa-pkcs1-sha256=broken`), tokens signed with it are refused before any
verification: RS256 for the identity provider's tokens, `hmac-sha512` for Registerwerk's own. Declaring `hmac-sha512`
broken ends all built-in sessions, so it is only for a cryptanalytic break of HMAC-SHA-512 itself. Refusing RS256
leaves customers who sign in with Entra without a way in unless they also have local credentials; check that first (see
the [playbook](algorithm-break-playbook.md)).

## Chaincache

The bearer token for Chaincache's read APIs uses its own secret (`CHAINCACHE_JWT_SECRET`) and its algorithm is
configurable (`CHAINCACHE_JWT_ALGORITHM`: `HS256` default, `HS384` or `HS512`). Chaincache's decoder must expect the same
algorithm, and the secret must be at least as long as the hash output (32, 48 or 64 bytes). The backend refuses to start
with a secret that is too short for the algorithm.
