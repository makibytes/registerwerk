---
title: Configuration de la chaîne
---

# Configuration de la chaîne

Le registre eWpG stocke la configuration de la chaîne dans la table `chain_config`. Cela signifie que vous pouvez ajouter de nouvelles blockchains au moment de l'exécution sans redéployer le backend.

## Chaînes préconfigurées

Les chaînes suivantes sont amorcées par les migrations Flyway :

| Identifiant | Chaîne | Type | ID de chaîne |
|---|---|---|---|
| ETHEREUM_MAINNET | Ethereum | Réseau principal EVM | 1 |
| ETHEREUM_SEPOLIA | Ethereum Sepolia | Réseau de test EVM | 11155111 |
| POLYGON_MAINNET | Polygon | Réseau principal EVM | 137 |
| POLYGON_AMOY | Polygon Amoy | Réseau de test EVM | 80002 |
| BASE_MAINNET | Base | Réseau principal EVM | 8453 |
| BASE_SEPOLIA | Base Sepolia | Réseau de test EVM | 84532 |
| SOLANA_MAINNET | Solana | Réseau principal Solana | — |
| SOLANA_DEVNET | Solana Devnet | Réseau de test Solana | — |

## Ajout d'une nouvelle chaîne EVM

### Étape 1 — Enregistrer via l'API d'administration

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

Le `BlockchainClientRegistry` du backend récupère la nouvelle chaîne lors de la prochaine actualisation (toutes les 60 secondes) ou immédiatement via :

```bash
curl -X POST http://localhost:48000/api/v1/admin/chains/refresh \
  -H "Authorization: Bearer $ADMIN_TOKEN"
```

### Étape 2 — Ajouter au graph-node

Dans `indexer/evm/docker-compose.yml`, ajoutez à la variable d'environnement `ethereum` :
```
,arbitrum-one:${ARBITRUM_RPC}
```

Dans `indexer/evm/config/graph-node.toml` :
```toml
[chains.arbitrum-one]
shard = "primary"
protocol = "ethereum"
[[chains.arbitrum-one.provider]]
url = "${ARBITRUM_RPC}"
features = []
```

### Étape 3 — Redémarrer graph-node

Rechargez la nouvelle configuration réseau avant de soumettre un déploiement de sous-graphe :

```bash
docker compose -f indexer/evm/docker-compose.yml up -d --force-recreate graph-node
```

Attendez que graph-node signale un état opérationnel.

### Étape 4 — Déployer et indexer le sous-graphe

Configurez chaque source statique `*_ARBITRUM` décrite dans [The Graph](../indexers/the-graph.md), puis :

```bash
SUBGRAPH_VERSION_LABEL=arbitrum-20260729-01 ./indexer/evm/deploy-subgraph.sh arbitrum-one
```

L'enregistrement d'une chaîne backend ne découvre pas les sources de données de sous-graphe ni ne prouve leur identité de code.
Les entités résultantes restent des projections provisoires dérivées d'événements.

## Jetons confidentiels { #confidential-tokens }

Les jetons confidentiels fonctionnent sur les lignes Ethereum et Polygon ci-dessus (et leurs testnets),
qui disposent du fhEVM de Zama. Il n'y a pas de chaîne distincte à ajouter : déployez-y
`EwpgConfidentialFactory` avec `script/DeployConfidentialFactory.s.sol` et configurez son adresse, comme
décrit dans [Jetons confidentiels](../blockchain/confidential-tokens.md).

```bash
forge script script/DeployConfidentialFactory.s.sol --rpc-url $ETH_SEPOLIA_RPC --broadcast
```
