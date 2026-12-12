---
title: Wallet keys and roles
---

# Wallet keys and roles

An operator **wallet** is an account on one chain. It has one or more **keys**, each with its own algorithm,
custody and purpose, and it holds **roles** on the chains it signs for. The three are separate on purpose: a broken
signature algorithm then costs the roles that used it, not everything the operator can do on a chain.

!!! note "What exists today"
    Every wallet is still created with one key of the scheme its chain uses (secp256k1 on EVM chains, Ed25519 on
    Solana and Stellar, the STARK curve on Starknet), and that key signs. Further keys can be *recorded* beside it, but
    take no part in signing until a chain's account model uses them (smart accounts, recovery keys). The roles are in
    use today.

## Account model

| Account model | Wallet type | Meaning |
|---|---|---|
| `EOA` | `EVM` | An externally owned account: the address is derived from its one key. |
| `SMART_ACCOUNT_4337` | `EVM` | An ERC-4337 account whose validator decides which signatures it accepts. Not created yet. |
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
| `role` | `PRIMARY` (signs for the wallet), `RECOVERY` or `COSIGNER`. |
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
| `GAS_PAYER` | Gas for transactions it holds no authority over. Reserved for smart-account submission. | all |

A role nobody holds on a chain **fails closed**: the operation is refused and names the role, it never borrows another
role's key.

`GET /api/v1/admin/wallet-defaults` lists one row per chain and role. `PUT /api/v1/admin/wallet-defaults/{chainId}`
(reason `WALLET_DEFAULT_CHANGED`, step-up and a second approver) takes `{"walletId": …, "role": …}`. Without a `role`
the wallet becomes the default of every role of the chain except `PAYMASTER_VOUCHER`, which is what "this wallet signs
for the chain" meant before the roles existed.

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
