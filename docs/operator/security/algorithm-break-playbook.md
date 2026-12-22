---
title: Playbook for a broken signature algorithm
description: What to do if elliptic-curve or RSA signatures are no longer trustworthy, which of Registerwerk's controls still hold, and which do not.
---

# Playbook: a signature algorithm is broken

This is an engineering runbook for the case that **256-bit elliptic-curve signatures (ECDSA on secp256k1 and
P-256, Ed25519, the STARK curve) or RSA-2048 can be forged**. It lists what the operator can do with the controls
that exist today. It has not been exercised against a real break and is neither legal advice nor evidence of regulatory
conformity.

!!! warning "Pausing is signed by the key you are protecting"
    Pause, freeze, forced transfer and role changes on a chain are transactions signed by the operator key. Once
    someone can forge that key's signature, they can undo a pause as easily as you made it. Containment on a chain
    therefore buys hours, not safety. The durable answer is the register: positions on an exposed chain are
    corrected there and reissued on a migrated chain, using the correction paths that model §§ 24 and 26 eWpG
    (whether the register has legal effect depends on the operator, the instrument and the jurisdiction; see the
    [eWpG notes](../../legal/ewpg.md)). See also [Post-quantum cryptography](../../platform/post-quantum.md).

## Triggers

Act when any of these is credible, and do not wait for all of them:

- a published break or practical attack on one of the algorithms above, or an advisory from a chain, an HSM or
  KMS vendor, an identity provider or the OpenSSL / JDK projects;
- a chain announces a signature-scheme migration with a deadline;
- on-chain activity from an operator or holder address that the register did not originate (chain drift events
  and the reconciliation views are the detector);
- a statement, claim or voucher whose signature verifies but whose content the register has never produced.

## What still holds, and what does not

| Control | Algorithm | After a break of ECC-256 / RSA-2048 |
|---|---|---|
| Audit trail (rows, anchors, exports) | Ed25519 **and** ML-DSA-65; both must verify | Holds while ML-DSA-65 holds. Ed25519 alone no longer vouches for anything; what an [evidence renewal](../../platform/audit-log.md#evidence-renewal) made before covers stays evidence |
| Registerwerk's own tokens, TOTP, webhook and Travel Rule MACs | HS512, HMAC | Hold. The secrets must never have been exposed |
| Wallet keystores, TOTP secrets and webhook secrets at rest | AES-256-GCM under a KMS or HSM key | Hold |
| Operator EVM, Solana, Stellar and Starknet signing keys | secp256k1, Ed25519, STARK curve | **Do not hold.** The public key is on chain once the account has sent a transaction |
| Gas-sponsorship vouchers | secp256k1 | **Do not hold.** Anyone who can forge the voucher key can spend sponsorship budget |
| Claim signatures (ERC-3643 / ONCHAINID) | secp256k1 | **Do not hold.** Forged KYC or AML claims would pass the identity registry. Claims recorded by a [registry smart account](registry-smart-account.md) do not rest on them |
| Operations of a [registry smart account](registry-smart-account.md) | secp256k1 **and** SLH-DSA-SHA2-128s | Holds while SLH-DSA holds, for the roles handed over to it |
| Register statements and extracts (PDF) | ECDSA P-384 (or P-256, RSA), optionally with an RFC 3161 timestamp | **Do not hold.** A timestamp shows the document existed before the break; check a disputed statement against the register (its printed verification number and content digest, [public check](document-signing.md#checking-a-statement-against-the-register)), not against its signature |
| Customer sign-in with Entra | RS256 | Depends on Microsoft |
| TLS certificates, container image signatures | RSA / ECDSA | Depends on the CAs, Sigstore and your edge |

## First hour: contain

1. **Decide the scope.** Which chains, which token standards, which wallets. A break of ECDSA does not touch
   Solana's Ed25519 accounts, and the reverse.
2. **Suspend the affected assets** (`POST /api/v1/assets/{id}/suspend`). A suspended asset is refused new
   subscriptions, secondary trading, lending markets and repo trades. It is a register-side status: it does not
   stop transactions on the chain, and an issued asset can be reactivated afterwards.
3. **Pause the tokens on the exposed chains** (`POST /api/v1/assets/{assetId}/deployments/{depId}/admin/pause`, or
   the pause action on the issuer page). Pausing and freezing need no second approver, which makes them fast;
   unfreezing does need one ([dual control](approval-queue.md)). Treat the pause as a delay, per the warning above.
4. **Renew the audit evidence, then throw the switch.** `POST /api/v1/audit/evidence-renewals` (see below), then
   set `registerwerk.crypto.algorithm-states.<id>=BROKEN` and restart. From then on the registry **refuses to sign on
   chain** with that algorithm (deployments, mints, forced transfers, claim signatures, gas vouchers), answering
   HTTP 409, and both portals show a banner. Addresses, balances and reads keep working.
   If the registry itself signs records with the algorithm (the audit trail uses Ed25519 by default), change the
   [produce suite](../../platform/crypto-agility.md#purposes-and-policy) of every purpose that names it in the same
   restart: production mode refuses to start while the registry would still make new evidence with it. Algorithms a
   chain dictates (secp256k1 claim signatures) need no such change. For the audit trail, dropping the broken one
   (`ml-dsa-65` alone instead of `ed25519+ml-dsa-65`) needs no new key; **adding** another algorithm needs an
   activated key for it first, or the backend refuses to start.
5. **Open a break-glass window when you must still sign with it**, for example to pause or freeze one more token:
   `POST /api/v1/admin/crypto/algorithm-overrides` with
   `{"algorithm": "ecdsa-secp256k1", "reason": "…", "minutes": 30}` (step-up and a second approver; also under
   **Chain crypto** in the operator portal). The window is at most
   `registerwerk.crypto.break-glass.max-minutes` (default 24 hours), covers **every** signature of that algorithm while
   it is open, not only the one you have in mind, and each use is counted and logged. Close it as soon as the work is
   done (`DELETE /api/v1/admin/crypto/algorithm-overrides/{id}`).
6. **Stop gas sponsorship.** Clear `registerwerk.paymaster.voucher-signer-wallet-id`
   (`REGISTERWERK_PAYMASTER_VOUCHER_SIGNER_WALLET_ID`) and restart; issued vouchers expire after
   `voucher-validity-seconds` (default 300). The funder can withdraw a policy's balance from the `EwpgPaymaster`
   (`withdrawPolicy`).
7. **Watch the divergence cases.** While an algorithm is declared broken, every finalized movement on its chains
   that the registry did not submit opens a [divergence case](../customers/key-migration.md#divergence-cases) under
   **Key Migration** and raises the `RegisterDivergenceOpen` alert. The registry cannot pause the token on its own
   here, because that is a signature with the broken algorithm: open a break-glass window and pause it yourself, then
   freeze the affected position. Chain drift events and the reconciliation views stay the second detector.

## Next days: take the keys out of the path

- **Why the evidence renewal comes first.** `POST /api/v1/audit/evidence-renewals`
  (`REGISTRY_ADMIN`) verifies the chain and signs a tree over every anchor and the chain tip with the current
  algorithms, timestamped by the TSA. Declare the algorithm broken only after it: signatures the
  renewal covers keep counting, and the next renewal follows the new policy on its own. In the other order, rows that
  rely on the broken algorithm alone (rows from before the hybrid signatures) stop counting, the chain no longer
  verifies, and a chain that does not verify is not renewed. See [evidence renewal](../../platform/audit-log.md#evidence-renewal).
- **Move operator keys.** Generate a new wallet (`POST /api/v1/admin/wallets/generate`) or attach an HSM or KMS
  key (`POST /api/v1/admin/wallets/attach-hsm`, `POST /api/v1/admin/wallets/attach-kms`), and make it the chain
  default (`PUT /api/v1/admin/wallet-defaults/{chainId}`, per role since [wallet keys and roles](wallet-keys-and-roles.md):
  the claim, ecosystem and voucher keys can move on their own). A new key of the **same** broken algorithm only helps
  if the old key cannot yet be forged; it does not help on a chain whose only scheme is the broken one.
- **Hand over contract roles** with the contracts' own functions from the old key (token owner, agent,
  `OPERATOR_ROLE`, ONCHAINID management keys). The backend does not wrap these today. If the old key is already
  forgeable, the roles cannot be protected on that chain.
- **Revoke trust in claims** signed by the old claim-issuer key by removing the issuer from the trusted issuers
  registry and re-issuing claims from a new issuer.
- **Customer sign-in.** `ENTRA_ENABLED=false` switches customers to the built-in login (HS512 tokens, local TOTP).
  Check first which customer accounts have local credentials; an Entra-only account cannot sign in this way:

  ```sql
  SELECT auth_provider, enabled, (password_hash IS NOT NULL) AS has_local_password, count(*)
    FROM app_user
   WHERE legal_entity_id IS NOT NULL
   GROUP BY 1, 2, 3 ORDER BY 1, 2, 3;
  ```

  This switch signs in an account only when its provider is `LOCAL` and it has a password. A sign-in through Entra
  marks the account `ENTRA`, and Registerwerk has no function that turns it back into a local account: a password reset
  is refused while Entra is enabled, and a reset after the switch leaves the provider as it is. So these accounts cannot
  be prepared in advance. After the switch, an operator can delete such an account and invite the same address again,
  which creates a new local account; an account that other records still refer to cannot be deleted. Plan for how
  those customers are served before you rely on this fallback.
- **Documents.** Keep issuing statements, but state that the PDF signature is not evidence by itself. Every register
  statement prints its verification number and content digest, and anyone holding it can
  [check it against the register](document-signing.md#checking-a-statement-against-the-register).
- **KMS and HSM keys.** Rotate key-encryption keys per [KEK rotation](kek-rotation.md) if key material may have
  been exposed; this does not depend on the broken algorithms.

## Correct the register, then the chain

1. Compare the register with the chain per asset and treat the register as the reference.
2. Correct positions by forced transfer, burn and re-mint under dual control, with the case reference recorded.
3. Reissue the affected tokens on a chain that has migrated, or on a new deployment under a new key, and move
   holders with the usual register-transfer flows.
4. Record each step: the audit trail keeps its integrity as long as ML-DSA-65 holds.

## Move holders to new wallets

A holder whose key can no longer be trusted gets a new wallet through a
[key migration](../customers/key-migration.md): the holder (or an operator) asks, the registry identifies them without
relying on the old key, and two operators approve the forced transfer. The freeze and the transfer are signatures of
the operator key, so under a declared break they need a break-glass window. A new wallet with the **same** broken
algorithm only helps while the old key is known to be exposed and the new one is not; wait for the chain's new scheme
where you can.

## What is not possible yet

These are known gaps, not oversights in this page:

- The switch steers what goes through the crypto module and every on-chain signature of the operator's wallets.
  Code that still creates cryptographic primitives itself (a frozen list in the architecture tests) is not steered by
  it, and nothing of it reaches Canton, where the participant holds the keys and signs.
- The deployer, token owner and token agent of a chain are still one address, because the deployed contracts bind them
  to one. Claim, ecosystem, voucher and gas keys can be separate (see
  [wallet keys and roles](wallet-keys-and-roles.md)).
- Only EVM chains have a post-quantum option for the operator: the
  [registry smart account](registry-smart-account.md), which has to be set up **before** a break, because handing the
  roles over is signed by the old key. On Solana, Stellar, Starknet and Canton there is none. The
  [chain capability registry](../../platform/crypto-agility.md#chain-capabilities) records what each chain would need.
- Audit signing keys can be replaced without breaking verification: rows, anchors and exports carry key identifiers
  (see [Crypto-agility](../../platform/crypto-agility.md)). Exports made before format 4 do not, and are checked against
  the key that signed them.
- Holder wallets are the holders' own. The register can move a holder's positions to a wallet the holder controls,
  but it cannot create a key for them, and no chain offers holders a post-quantum wallet yet.

Keep this page next to your incident process and review it whenever a chain announces its post-quantum plans.
