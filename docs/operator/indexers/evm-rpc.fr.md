---
title: Indexeur de secours par RPC (EVM)
description: Comment le registre est crédité sur une chaîne EVM sans Graph Node ni Chaincache, et ce que cet indexeur ne couvre pas.
---

# Indexeur de secours par RPC (EVM) { #rpc-fallback-indexer-evm }

Le registre est crédité à partir des transferts de jetons indexés. Sur les chaînes EVM, ils proviennent
normalement de [The Graph](the-graph.md) ou de [Chaincache](../blockchain/chaincache-integration.md). Pour une chaîne qui
n'a **ni l'un ni l'autre**, le backend peut lire lui-même les transferts via les nœuds RPC de la chaîne. La démo locale
s'en sert.

Il est **désactivé** tant que vous ne l'activez pas. Compose l'active pour la démo ; `.env.example` le désactive.

| Paramètre | Défaut | |
|---|---|---|
| `REGISTERWERK_INDEXER_EVM_RPC_ENABLED` | `false` | Active l'indexeur |
| `REGISTERWERK_INDEXER_EVM_RPC_SYNC_MS` | `30000` | Pause entre deux passages |
| `REGISTERWERK_INDEXER_EVM_RPC_MAX_BLOCK_RANGE` | `2000` | Blocs par appel `eth_getLogs`. Réduisez la valeur si votre nœud limite la plage |
| `REGISTERWERK_INDEXER_EVM_RPC_MAX_RANGES_PER_PASS` | `50` | Appels par déploiement et par passage pendant la lecture de l'historique ancien |

Une chaîne n'est prise en charge que si elle n'a pas d'URL Graph Node, si sa finalité ne vient pas de Chaincache et si elle n'a aucun nœud Chaincache activé.

## Ce qu'il enregistre { #what-it-records }

- Les événements ERC-20 `Transfer` (créations, destructions, transferts et opérations forcées).
- **Uniquement les blocs finalisés**, selon le [modèle de finalité](finality-and-compensation.md) de la chaîne. Il n'écrit
  rien qu'une réorganisation de la chaîne pourrait annuler.
- Chaque déploiement à partir de son **bloc de création**, par plages.

## Quand un déploiement compte comme indexé { #when-a-deployment-counts-as-indexed }

Le registre n'est crédité qu'à partir d'historiques complets, car le solde d'un titulaire est la somme de tous les
transferts. Un déploiement compte comme indexé dès que l'indexeur a lu jusqu'au dernier bloc final **et** que le
`totalSupply()` du jeton à ce bloc égale les créations indexées moins les destructions. Jusque-là, et chaque fois que les
deux diffèrent, la synchronisation des titulaires de cet actif reste **bloquée** et en donne la raison.

!!! warning "Ce qu'il ne couvre pas"
    Uniquement les déploiements **ERC-20 et ERC-3643** confirmés dont le bloc de création est enregistré. Les jetons
    ERC-721, ERC-1155, ERC-3525, de coffre et confidentiels utilisent d'autres événements ou masquent les montants et
    restent « non indexés » sur une telle chaîne. Il en va de même des déploiements sans bloc de création ; la démo en
    enregistre un pour ses jetons préchargés.

!!! danger "Il fait confiance au nœud RPC"
    L'indexeur croit ce que répond le nœud, comme un Graph Node. Si un nœud omet des transferts, la comparaison avec
    l'offre totale ne le détecte que si les transferts omis modifient l'offre. Utilisez des nœuds que vous exploitez ou
    auxquels vous faites confiance, et utilisez The Graph ou Chaincache lorsqu'il vous faut davantage.

## Exploitation { #operating-it }

Son état apparaît avec les autres indexeurs (type `EVM_RPC`). Après dix passages en échec d'affilée, une chaîne
s'arrête avec le statut `ERROR` ; corrigez la cause et réinitialisez l'indexeur. Une réinitialisation avec
*resynchronisation complète* relit chaque déploiement depuis son bloc de création ; les transferts déjà enregistrés ne le
sont pas deux fois.

Un message tel que *« history of 0x… is incomplete: total supply …, indexed mints minus burns … »* signifie que des
transferts manquent. Vérifiez que le nœud fournit les journaux de toute la plage depuis le bloc de création du
déploiement.
