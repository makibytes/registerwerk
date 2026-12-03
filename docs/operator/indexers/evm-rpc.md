---
title: RPC fallback indexer (EVM)
description: How the register is credited on an EVM chain that has neither a Graph Node nor Chaincache, and what that indexer does not cover.
---

# RPC fallback indexer (EVM)

The register is credited from indexed token transfers. On EVM chains those normally come from
[The Graph](the-graph.md) or from [Chaincache](../blockchain/chaincache-integration.md). For a chain that has
**neither**, the backend can read the transfers itself over the chain's RPC nodes. The local demo uses this.

It is **off** unless you turn it on. Compose turns it on for the demo; `.env.example` turns it off.

| Setting | Default | |
|---|---|---|
| `REGISTERWERK_INDEXER_EVM_RPC_ENABLED` | `false` | Turns the indexer on |
| `REGISTERWERK_INDEXER_EVM_RPC_SYNC_MS` | `30000` | Pause between passes |
| `REGISTERWERK_INDEXER_EVM_RPC_MAX_BLOCK_RANGE` | `2000` | Blocks per `eth_getLogs` call. Lower it if your node limits the range |
| `REGISTERWERK_INDEXER_EVM_RPC_MAX_RANGES_PER_PASS` | `50` | Calls per deployment and pass while it reads older history |

A chain is served only when it has no Graph Node URL, its finality does not come from Chaincache and it has no
enabled Chaincache node.

## What it records

- ERC-20 `Transfer` events (mints, burns, transfers and forced operations).
- **Finalized blocks only**, by the chain's [finality model](finality-and-compensation.md). It writes nothing a
  chain reorganisation could take back.
- Each deployment from its **creation block**, in ranges.

## When a deployment counts as indexed

The register is credited only from complete histories, because a holder's balance is the sum of every transfer.
A deployment counts as indexed once the indexer has read up to the newest final block **and** the token's
`totalSupply()` at that block equals the indexed mints minus burns. Until then, and whenever the two differ, the
holder sync of that asset stays **blocked** and says why.

!!! warning "What it does not cover"
    Only confirmed **ERC-20 and ERC-3643** deployments with a recorded creation block. ERC-721, ERC-1155,
    ERC-3525, vault and confidential tokens use other events or hide amounts, and stay "not indexed" on such a
    chain. So do deployments without a creation block; the demo records one for its pre-seeded tokens.

!!! danger "It trusts the RPC node"
    The indexer believes what the node answers, as a Graph Node does. A node that omits transfers is caught by the
    total-supply comparison only if the omitted transfers change the supply. Use nodes you operate or trust, and
    use The Graph or Chaincache where you need more than that.

## Operating it

Its state appears with the other indexers (type `EVM_RPC`). After ten failed passes in a row a chain stops with
status `ERROR`; fix the cause and reset the indexer. A reset with *full resync* reads every deployment again from
its creation block; transfers already recorded are not recorded twice.

A message such as *"history of 0x… is incomplete: total supply …, indexed mints minus burns …"* means transfers
are missing. Check that the node serves logs for the whole range since the deployment's creation block.
