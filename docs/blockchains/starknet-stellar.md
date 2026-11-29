---
title: StarkNet & Stellar
description: StarkNet (Cairo ERC-3525) and Stellar (native asset) blockchain support status and configuration.
---

# StarkNet & Stellar

Registerwerk contains working Starknet and Stellar integrations with explicit operational limits.
Neither integration should be treated as production-validated without network-specific testing.

---

## StarkNet

StarkNet is a ZK-rollup on Ethereum using the **Cairo** smart contract language. It offers Ethereum-equivalent security with significantly lower transaction costs.

### Supported token types

| Token enum | Description |
|---|---|
| `STARKNET_ERC20` | Cairo ERC-20 equivalent |
| `STARKNET_ERC3525` | Cairo ERC-3525 semi-fungible — tranched bonds |

### Status

`StarknetTokenService` sends version 3 transactions: it estimates each fee with `starknet_estimateFee`,
sets the resource bounds 50 % above the estimate and refuses to send if the possible maximum exceeds
`registerwerk.chains.starknet.max-fee-fri` (default 50 STRK). Token contracts are deployed through
OpenZeppelin's [Universal Deployer Contract](https://docs.openzeppelin.com/contracts-cairo/4.x/udc), so
their address is known before the deployment is confirmed. A deployment is confirmed only when its
transaction `SUCCEEDED` and is `ACCEPTED_ON_L1`; a reverted or rejected transaction marks it failed.
Other registry transactions follow the same rule: accepted on L2 they stay pending, which can last hours.
`StarknetTransferSyncService` indexes ERC-20/ERC-3525 transfer events.

`StarknetDevnetIT` runs the path against starknet-devnet: account deployment, both token deployments,
issuance, a transfer, finality and indexing. It runs in CI (and locally with `STARKNET_DEVNET_IT=true`)
in throwaway containers; it has not been run against Sepolia or mainnet.

!!! note "No Starknet issuance or corrections from the backend yet"
    The Cairo ERC-20 has whitelist, mint, freeze and forced-operation entry points, but the backend has no
    operation that calls them. A §16 Sperrvermerk is not propagated to Starknet: apply it on chain with
    external tooling and verify it.

### Contracts

Cairo sources are in `contracts/cairo/` (Scarb 2.22.0, Starknet Foundry 0.65.0, pinned in
`.tool-versions`). `EwpgERC20` is built on OpenZeppelin Cairo Contracts 4.0.1's ERC-20 component with
the registry controls (whitelist, freeze, pause, supply cap, forced operations, two-step handover)
enforced in its transfer hook. `EwpgERC3525` implements ERC-3525 itself (no audited Cairo base
exists). Both count whole units (0 decimals) and take `ByteArray` names and symbols. Entry points follow
the Starknet naming (`balance_of`, not `balanceOf`).

### Setup per network

1. **Declare the token classes** once, with a funded account of your own:

    ```bash
    cd contracts/cairo && scarb build
    sncast --account <declarer> declare --contract-name EwpgERC20 --url <rpc-url>
    sncast --account <declarer> declare --contract-name EwpgERC3525 --url <rpc-url>
    ```

    Set `STARKNET_ERC20_CLASS_HASH` and `STARKNET_ERC3525_CLASS_HASH` to the printed class hashes
    (`registerwerk.chains.starknet.erc20-class-hash`, `.erc3525-class-hash`). Without them the deployment
    of that contract is refused.

2. **Choose the account class.** Set `STARKNET_ACCOUNT_CLASS_HASH` to the class hash of an OpenZeppelin
    account class (constructor argument: the public key) that is declared on the network. Operator wallet
    addresses are derived from it, so choose it before creating wallets: changing it later does not move
    existing accounts.

3. **Create the signer.** In the operator portal, generate (or import) a `STARKNET` wallet and set it as the
    default of the Starknet chain. Only a Starknet wallet can sign on a Starknet chain.

4. **Fund and deploy the account.** Send STRK to the wallet address, then use **Deploy account** on the
    wallet page (`POST /api/v1/admin/starknet/chains/{chainConfigId}/account/deploy`; step-up and a second
    approver). The account pays for its own deployment.

The class hashes are single settings, so one deployment of the backend serves one Starknet network's
classes. Because class hashes depend only on the class contents, the same source and compiler give the same
hash on Sepolia and mainnet.

### Networks

| Network | Network enum | Notes |
|---|---|---|
| StarkNet mainnet | `MAINNET` | Production — class hash required |
| StarkNet Sepolia | `TESTNET` | Development/testing |

---

## Stellar

Stellar is a payments-focused blockchain with native support for **Stellar Assets** — on-chain representations of any currency or instrument.

### Supported token type

| Token enum | Description |
|---|---|
| `STELLAR_ASSET` | Stellar-native issued asset |

### Stellar asset model

Unlike EVM or Solana, Stellar has a built-in asset type at the protocol level. No contract deployment is needed:

1. A holder creates a trustline for the issuer and asset code
2. The issuing account sends the asset to the holder account via a `Payment` operation
3. Balances are stored natively in Stellar account ledger entries

In Registerwerk:
- `AssetDeployment.contractAddress` stores the Stellar **issuing account address** (Stellar public key)
- `StellarAssetService` builds and signs the required XDR and submits it through the **Horizon API**

### Status

`StellarAssetService` records the Registerwerk asset ID with a signed `ManageData` transaction
and implements clawback and trustline authorization controls. It does not create holder
trustlines or distribute an initial balance. `StellarTransferSyncService` indexes payments that
touch the issuer account; direct holder-to-holder transfers are outside its current coverage.
Stellar deployments also have no automated chain-confirmation path in `AssetDeploymentService`.
