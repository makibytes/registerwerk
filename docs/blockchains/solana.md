---
title: Solana
description: Solana support: SPL and SPL-2022 token programs for Solana-native securities.
---

# Solana

Registerwerk supports Solana-native securities on the classic **SPL Token** program and on **Token-2022**
(SPL-2022). See [SPL-2022](../token-standards/spl-2022.md) for the token standards, their extensions and
the compliance model.

---

## Networks

| Network | Default endpoint |
|---|---|
| mainnet-beta (`MAINNET`) | `SOLANA_MAINNET_RPC` |
| devnet (`TESTNET`) | `SOLANA_DEVNET_RPC` |

The Java client is **Solanaj**.

---

## Token account model

- A **mint account** defines the token; `AssetDeployment.contractAddress` stores its base58 address.
- Each holder needs a **token account** for the mint, usually its Associated Token Account.
- On the `BOND` and `CONFIDENTIAL` presets every new token account starts frozen.

The registry creates a holder's Associated Token Account only when it
[issues units](../token-standards/spl-2022.md#issuing-units) to the holder's wallet.

---

## Registry operations

Base path `/api/v1/assets/{assetId}/deployments/{depId}/solana-admin` (operator portal: **Solana Admin** tab):

| Operation | Presets | Gating |
|---|---|---|
| `/thaw` | all | step-up and second approver (`UNFREEZE`); the account owner must be a screened register holder without an active Sperrvermerk |
| `/freeze` | all | `REGISTRY_ADMIN` |
| `/pause`, `/resume` | `BOND`, `CONFIDENTIAL` | `REGISTRY_ADMIN` |
| `/forced-transfer` | `BOND`, `CONFIDENTIAL` | step-up and second approver, legal basis, screened destination, Travel Rule; public balance only |
| `/force-burn` | `BOND`, `CONFIDENTIAL` | step-up and second approver, legal basis; public balance only |

---

## Transaction status

A submitted mint or registry operation stays `PENDING` until the cluster reports its signature as
`finalized`, then becomes `SUCCESS` or `FAILED`. A signature not finalised within the transaction timeout
becomes `TIMEOUT` and is still checked for a late result.

---

## Indexer {#indexer}

`SolanaTransferSyncService` polls the RPC every minute for each tracked mint (`getSignaturesForAddress`,
`finalized`, back to a per-mint cursor) and books the change between each transaction's pre- and
post-token-balances **per owner wallet**. This is independent of the instruction that moved the tokens and
of the token program. A transaction that cannot be fetched stops that mint's poll without advancing the
cursor.

Reads request `maxSupportedTransactionVersion: 1`: version 1 transactions
(SIMD-0385, up to 4,096 bytes) are
active on mainnet and devnet, and a node answers a lower value with error `-32015`.

A plain `transfer` instruction does not name the mint and would be missed; the Token-2022 presets and
current wallets use `transferChecked`.

---

## Registry wallet

The Solana registry wallet is an Ed25519 key pair, stored in the operator wallet vault under the same
key-encryption scheme as EVM keys. It pays for transactions and is the authority of every mint.

!!! warning "SOL for rent and fees"
    The wallet must hold enough SOL for the rent-exempt balance of new mints and for transaction fees.
