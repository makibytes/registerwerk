---
title: Chain Configuration
---

# Chain Configuration

The eWpG Registry stores chain configuration in the `chain_config` table. This means you can add new blockchains at runtime without redeploying the backend.

## Pre-configured chains

The following chains are seeded by the Flyway migrations:

| Identifier | Chain | Type | Chain ID |
|---|---|---|---|
| ETHEREUM_MAINNET | Ethereum | EVM Mainnet | 1 |
| ETHEREUM_SEPOLIA | Ethereum Sepolia | EVM Testnet | 11155111 |
| POLYGON_MAINNET | Polygon | EVM Mainnet | 137 |
| POLYGON_AMOY | Polygon Amoy | EVM Testnet | 80002 |
| BASE_MAINNET | Base | EVM Mainnet | 8453 |
| BASE_SEPOLIA | Base Sepolia | EVM Testnet | 84532 |
| SOLANA_MAINNET | Solana | Solana Mainnet | — |
| SOLANA_DEVNET | Solana Devnet | Solana Testnet | — |

## Adding a new EVM chain

### Step 1 — Register via Admin API

```bash
curl -X POST http://localhost:48000/api/v1/admin/chains \
  -H "Authorization: Bearer $ADMIN_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{
    "identifier": "ARBITRUM_MAINNET",
    "displayName": "Arbitrum One",
    "chainType": "EVM",
    "networkType": "MAINNET",
    "chainId": 42161,
    "rpcUrl": "https://arb1.arbitrum.io/rpc",
    "wsUrl": "wss://arb1.arbitrum.io/ws",
    "blockExplorerUrl": "https://arbiscan.io",
    "graphNodeUrl": "http://graph-node:8000/subgraphs/name",
    "graphSubgraphName": "ewpg/arbitrum-mainnet"
  }'
```

The backend's `BlockchainClientRegistry` picks up the new chain on next refresh (every 60 seconds) or immediately via:

```bash
curl -X POST http://localhost:48000/api/v1/admin/chains/refresh \
  -H "Authorization: Bearer $ADMIN_TOKEN"
```

### Step 2 — Add to graph-node

In `indexer/evm/docker-compose.yml`, add to the `ethereum` env var:
```
,arbitrum-one:${ARBITRUM_RPC}
```

In `indexer/evm/config/graph-node.toml`:
```toml
[chains.arbitrum-one]
shard = "primary"
protocol = "ethereum"
[[chains.arbitrum-one.provider]]
url = "${ARBITRUM_RPC}"
features = []
```

### Step 3 — Restart graph-node

Reload the new network configuration before submitting a subgraph deployment:

```bash
docker compose -f indexer/evm/docker-compose.yml up -d --force-recreate graph-node
```

Wait until graph-node reports healthy.

### Step 4 — Deploy and index subgraph

Configure every `*_ARBITRUM` static source described in [The Graph](../indexers/the-graph.md), then:

```bash
SUBGRAPH_VERSION_LABEL=arbitrum-20260729-01 ./indexer/evm/deploy-subgraph.sh arbitrum-one
```

Registering a backend chain does not discover subgraph data sources or prove their code identity.
The resulting entities remain provisional event-derived projections.

## Confidential tokens

Confidential tokens run on the Ethereum and Polygon rows above (and their testnets), which have Zama's
fhEVM. There is no separate chain to add: deploy `EwpgConfidentialFactory` there with
`script/DeployConfidentialFactory.s.sol` and configure its address, as described in
[Confidential Tokens](../blockchain/confidential-tokens.md).

```bash
forge script script/DeployConfidentialFactory.s.sol --rpc-url $ETH_SEPOLIA_RPC --broadcast
```
