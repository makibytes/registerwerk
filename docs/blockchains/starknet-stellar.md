---
title: StarkNet & Stellar
description: StarkNet (Cairo) and Stellar (Soroban) blockchain support status and configuration.
---

# StarkNet & Stellar

Registerwerk contains Starknet and Stellar integrations with explicit operational limits.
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
issuance, a transfer, finality and indexing, then the registry's whitelist, mint, freeze, forced-transfer and
removal calls. It runs in CI (and locally with `STARKNET_DEVNET_IT=true`)
in throwaway containers; it has not been run against Sepolia or mainnet.

!!! note "Starknet operations from the backend"
    For the Cairo ERC-20 the backend whitelists and removes holders, mints (a subscription settles with a whitelist,
    then a mint), freezes and unfreezes an address and forces a transfer, signed with the registry account. A §16
    Sperrvermerk reaches the Cairo ERC-20 and ERC-3525 as a freeze; it counts as confirmed once its block is final
    on L1, which can take hours. Burn, pause and the supply cap are not wired: apply them on chain with external
    tooling and verify the result.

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

Stellar's smart contracts run on **Soroban**. Registerwerk deploys its own regulated token there.

### Supported token type

| Token enum | Description |
|---|---|
| `SOROBAN_RWA` | OpenZeppelin Stellar Contracts RWA token, counting whole units (0 decimals) |

### Contracts

`contracts/soroban/` (Rust; soroban-sdk 28, [OpenZeppelin Stellar Contracts](https://github.com/OpenZeppelin/stellar-contracts)
0.8.0, the release that sets the soroban-sdk version) holds three contracts. The registry account is admin and
manager of all of them.

| Contract | Role |
|---|---|
| `registerwerk-rwa-token` | Mint, burn, forced transfer, recovery, address and partial freezes, pause. Muxed destinations are refused, so the holder is always visible |
| `registerwerk-identity-allowlist` | The token's identity verifier: the registry's allowlist of verified holders, with named recovery targets. Identity and KYC stay off chain |
| `registerwerk-compliance` | OpenZeppelin's compliance hooks, without modules |

Building the contracts needs `stellar contract build` (stellar CLI).

### Setup per network

1. **Upload the contract code** once, with a funded account of your own:

    ```bash
    cd contracts/soroban && stellar contract build
    for c in registerwerk_rwa_token registerwerk_identity_allowlist registerwerk_compliance; do
      stellar contract upload --wasm target/wasm32v1-none/release/$c.wasm --source-account <uploader> --network testnet
    done
    ```

    Set `STELLAR_TOKEN_WASM_HASH`, `STELLAR_ALLOWLIST_WASM_HASH` and `STELLAR_COMPLIANCE_WASM_HASH`
    (`registerwerk.chains.stellar.*-wasm-hash`) to the printed hashes.

2. **Configure Stellar RPC** for the chain (Operator Portal → Network Nodes). The seeded testnet row uses
   `https://soroban-testnet.stellar.org`. The SDF runs no public mainnet RPC: the seeded mainnet row is
   disabled with a placeholder URL until you set a provider's. The backend refuses a node whose network
   passphrase does not match the chain's network type.

3. **Create the signer:** a `STELLAR` wallet (Ed25519 seed), set as the chain's default, and funded with XLM
   (Friendbot on testnet).

### Status

`SorobanTokenService` deploys a token in four transactions (compliance, allowlist, token, binding), each
awaited; a closed ledger is final, so a deployment is confirmed when the deployment call completes. Every fee
is capped by `registerwerk.chains.stellar.max-fee-stroops` (default 50 XLM). The transaction poller reads
outcomes with `getTransaction`.

`StellarTransferSyncService` books `transfer` (including forced transfers and recoveries), `mint` and
`burn` events from Stellar RPC `getEvents`, per deployment. Stellar RPC keeps events only for a retention
window of days: a cursor that falls out of it stops the indexer with an error rather than skipping the gap,
and a deployment first indexed after that window has history to reconcile from an archive.

`StellarQuickstartIT` builds the contracts, uploads them to a local network, deploys through the backend,
allowlists, mints, force-transfers, burns and indexes, then runs the registry's allowlist, mint, freeze,
forced-transfer and removal calls. It runs in CI (and locally with
`STELLAR_QUICKSTART_IT=true`) in throwaway containers; it has not been run against the public testnet or
mainnet.

!!! note "Stellar operations from the backend"
    For the Soroban RWA token the backend allowlists and removes holders, mints, freezes and unfreezes an address
    and forces a transfer, signed with the registry account, which has to be the token's manager. A §16
    Sperrvermerk reaches the token as `set_address_frozen`. Burn, pause and compliance changes are not wired:
    apply them on chain with external tooling and verify the result.
