---
title: Wallet keys and roles
---

# Wallet keys and roles

An operator **wallet** is an account on one chain. It has one or more **keys**, each with its own algorithm,
custody and purpose, and it holds **roles** on the chains it signs for. The three are separate on purpose: a broken
signature algorithm then costs the roles that used it, not everything the operator can do on a chain.

!!! note "What exists today"
    Every wallet is created with one key of the scheme its chain uses (secp256k1 on EVM chains, Ed25519 on Solana and
    Stellar, the STARK curve on Starknet), and that key signs. The exception is a
    [registry smart account](registry-smart-account.md), which is attached with two keys that both sign. Further keys
    can be *recorded* beside a wallet, but take no part in signing until a chain's account model uses them (recovery
    keys). The roles are in use today. No service outside the wallet module sees a private key: they ask the wallet module to sign (see
    [Signers](#signers)).

## Account model

| Account model | Wallet type | Meaning |
|---|---|---|
| `EOA` | `EVM` | An externally owned account: the address is derived from its one key. |
| `SMART_ACCOUNT_4337` | `EVM` | A [registry smart account](registry-smart-account.md): an ERC-4337 contract that requires a secp256k1 and an SLH-DSA signature. |
| `STARKNET_ACCOUNT`, `SOLANA_ACCOUNT`, `STELLAR_ACCOUNT` | the chain's own | The native account of that chain. |
| `CANTON_PARTY` | `CANTON` | A party; its participant holds the keys. |

## Keys

`GET /api/v1/admin/wallets/{id}/keys` (also part of `GET /api/v1/admin/wallets`) lists the keys of a wallet:

| Field | Meaning |
|---|---|
| `keyType` | The algorithm id of the crypto registry, for example `ecdsa-secp256k1`, `ed25519`, `ml-dsa-65`. |
| `algorithmState` | What the [crypto policy](../../platform/crypto-agility.md) currently says about the algorithm: `RECOMMENDED`, `ACCEPTED`, `DEPRECATED` or `BROKEN`. |
| `custodyType` | `SOFTWARE` (encrypted keystore), `PKCS11`, `KMS`, `PARTICIPANT` (Canton) or `EXTERNAL` (held elsewhere, only recorded here). |
| `keyRef` | Keystore path, PKCS#11 alias or KMS key version. |
| `publicKey` | Hex, when known. Wallets created before the keys were recorded show none; their address identifies the key. |
| `role` | `PRIMARY` (signs for the wallet), `RECOVERY` or `COSIGNER`. A smart account's `RECOVERY` entry is its on-chain [recovery key](registry-smart-account.md#recovery). |
| `state` | `ACTIVE`, `RETIRED` or `COMPROMISED`. |

The primary key mirrors the custody the wallet itself records and exists from the moment the wallet is created or
attached; a Canton party has none. Existing wallets received theirs when the keys were introduced.

Two operations record or retire a further key. Both need step-up and a second approver, and both are audited without any
key material (`WALLET_KEY_REGISTERED`, `WALLET_KEY_RETIRED`):

- `POST /api/v1/admin/wallets/{id}/keys` (reason `WALLET_KEY_REGISTER`) with `keyType`, `custodyType`
  (`EXTERNAL`, `PKCS11` or `KMS`), `keyRef`, `publicKey` and `role` (`RECOVERY` or `COSIGNER`). Nothing is generated: a
  key held in an HSM or KMS is named by its reference, a key held elsewhere (a cold recovery key) by its public key. An
  algorithm the policy declares `BROKEN`, a non-signature algorithm and software custody are refused.
- `POST /api/v1/admin/wallets/{id}/keys/{keyId}/retire` (reason `WALLET_KEY_RETIRE`) with `{"compromised": true|false}`.
  The primary key is never retired this way: hand its roles to another wallet and delete the wallet.

## Signers

Every service that sends a transaction asks the wallet module for the signer of a role on a chain and hands it what the
chain defines as the signed bytes: the serialised message of a Solana transaction, the hash of a Stellar or a Starknet
transaction, the digest of an EVM transaction. It gets the signature back. How the key is kept is the signer's concern:

| Wallet type | Algorithm | Software keystore | PKCS#11 token | Cloud KMS |
|---|---|---|---|---|
| EVM | `ecdsa-secp256k1` | yes | yes (`attach-hsm`) | GCP (`attach-kms`) |
| Solana, Stellar | `ed25519` | yes | yes (`attach-key`) | GCP and AWS (`attach-key`) |
| Starknet | `stark-ecdsa` | yes | no | no |
| Canton | the participant's | | | participant |

No HSM or KMS implements the STARK curve, so a Starknet key stays in an encrypted keystore. Ed25519 keys in a token or a
KMS go through the crypto module's custodies (`registerwerk.crypto.pkcs11.*`, `registerwerk.crypto.kms.gcp.enabled`,
`registerwerk.crypto.kms.aws.enabled`; see [PKCS#11 keys](pkcs11-signing-keys.md) and [cloud KMS keys](kms-signing-keys.md)),
which are separate from the EVM signer's HSM and KMS settings.

`POST /api/v1/admin/wallets/attach-key` (step-up and a second approver, reason `WALLET_ATTACH_KEY`) registers an existing
Ed25519 key as a Solana or Stellar wallet with `name`, `type` (`SOLANA` or `STELLAR`), `custodyType` (`PKCS11` or `KMS`),
`keyReference` and, for a token, `publicKey` (32 bytes, hex). A cloud KMS reports its public key itself, and a supplied
one must match. The key reference is a PKCS#11 URI, a Cloud KMS key version
(`projects/…/cryptoKeyVersions/N`) or an AWS KMS key id or ARN. The address is derived from the public key, one challenge
signature proves that the key signs for it, and only the reference is stored. The wallet can then take roles like any
other.

## Roles

A chain has one default wallet **per role**:

| Role | What it signs | Chains |
|---|---|---|
| `DEPLOYER` | Contract-creating transactions: tokens, suites, factories, Solana mints, Stellar and Starknet contracts. | all |
| `TOKEN_ADMIN` | Owner operations on token contracts, and the owner address a deployment records. | all |
| `TOKEN_AGENT` | Mint, burn, freeze, pause, forced transfer, identity-registry entries, lending-market operations. | all |
| `CLAIM_ISSUER` | ONCHAINID claims, identity creation and claim revocation. | EVM |
| `ECOSYSTEM_OPERATOR` | The org, permission, trusted-issuer and dApp registries. | EVM |
| `PAYMASTER_VOUCHER` | Gas-sponsorship vouchers. Falls back to `registerwerk.paymaster.voucher-signer-wallet-id`. | EVM |
| `GAS_PAYER` | Sends a smart account's operations and pays their gas; it holds no authority over them. | all |

A role nobody holds on a chain **fails closed**: the operation is refused and names the role, it never borrows another
role's key.

`GET /api/v1/admin/wallet-defaults` lists one row per chain and role. `PUT /api/v1/admin/wallet-defaults/{chainId}`
(reason `WALLET_DEFAULT_CHANGED`, step-up and a second approver) takes `{"walletId": …, "role": …}`. Without a `role`
the wallet becomes the default of every role of the chain except `PAYMASTER_VOUCHER`, which is what "this wallet signs
for the chain" meant before the roles existed.

The chain must have an `ACTIVE` [capability](../../platform/crypto-agility.md#chain-capabilities) for the wallet's
account model with its primary key's algorithm; otherwise the request is refused (HTTP 409). Every chain has one for
the accounts created today, unless an administrator switched it off.

### One address for deployer, owner and agent

The deployed contracts bind `DEPLOYER`, `TOKEN_ADMIN` and `TOKEN_AGENT` to **one registry address**: the token factory
lets only the registry wallet deploy, and the tokens it deploys are owned and administered by that address. A split would
make these transactions revert on chain, so the three move together and a request for one of them alone is refused
(HTTP 400). Set `REGISTERWERK_WALLET_REGISTRY_ROLES_MAY_DIFFER=true` only for a chain whose contracts were deployed with
the roles apart. `CLAIM_ISSUER`, `ECOSYSTEM_OPERATOR`, `PAYMASTER_VOUCHER` and `GAS_PAYER` can be given to other wallets
today (the claim signer must also be a CLAIM key of the ClaimIssuer contract, and the ecosystem operator must hold
`OPERATOR_ROLE`: grant those on chain first).

### Upgrading

On upgrade every existing chain default becomes the default of every role of its chain (the claim and ecosystem roles on
EVM chains only), so nothing changes until an operator hands a role to another wallet. A wallet is not deleted while it
holds any role on a chain.

## Operator portal

The **Wallets** page lists each wallet with the algorithm of its primary key, rated by the crypto policy (a deprecated or
broken algorithm is flagged, a post-quantum one is marked), its custody, and the chains it is a default of with the
number of roles it holds there. Its actions:

- **Set as default** asks for a role: all roles of the chain, or one of the roles that can move on its own (claim
  issuer, ecosystem operator, voucher signer, gas payer). Deployer, token owner and token agent are not offered alone.
  Each chain needs its own step-up and second approver.
- **Attach Ed25519 key** registers an existing Ed25519 key of a PKCS#11 token or a cloud KMS as a Solana or Stellar
  wallet (see [Signers](#signers)). A KMS reports its own public key; for a PKCS#11 token it must be entered.

The wallet's detail page has a **Keys** card (algorithm, purpose, custody, reference and state of every key; **Record
key** adds a recovery or co-signer key, **Retire** and **Mark compromised** end one, each with step-up and a second
approver) and a **Roles** card with the roles it holds per chain. Recorded recovery keys, and co-signer keys recorded on
an ordinary wallet, do not sign.

The screens are covered by the `wallets` journey of `docs/scripts/verify-frontends.mjs`
(`VERIFY_ONLY=wallets npm run test:frontends`), which opens every dialog and checks its validation but submits nothing.
