---
title: RPC-Ersatzindexer (EVM)
description: Wie das Register auf einer EVM-Chain gutgeschrieben wird, die weder Graph Node noch Chaincache hat, und was dieser Indexer nicht abdeckt.
---

# RPC-Ersatzindexer (EVM) { #rpc-fallback-indexer-evm }

Das Register wird aus indizierten Token-Übertragungen gutgeschrieben. Auf EVM-Chains stammen diese normalerweise
von [The Graph](the-graph.md) oder von [Chaincache](../blockchain/chaincache-integration.md). Für eine Chain, die
**keines von beiden** hat, kann das Backend die Übertragungen selbst über die RPC-Knoten der Chain lesen. Die lokale
Demo nutzt das.

Er ist **ausgeschaltet**, solange Sie ihn nicht einschalten. Compose schaltet ihn für die Demo ein; `.env.example` schaltet ihn aus.

| Einstellung | Standard | |
|---|---|---|
| `REGISTERWERK_INDEXER_EVM_RPC_ENABLED` | `false` | Schaltet den Indexer ein |
| `REGISTERWERK_INDEXER_EVM_RPC_SYNC_MS` | `30000` | Pause zwischen den Durchläufen |
| `REGISTERWERK_INDEXER_EVM_RPC_MAX_BLOCK_RANGE` | `2000` | Blöcke je `eth_getLogs`-Aufruf. Verringern Sie den Wert, wenn Ihr Knoten den Bereich begrenzt |
| `REGISTERWERK_INDEXER_EVM_RPC_MAX_RANGES_PER_PASS` | `50` | Aufrufe je Deployment und Durchlauf, während ältere Historie gelesen wird |

Bedient wird eine Chain nur, wenn sie keine Graph-Node-URL hat, ihre Finalität nicht von Chaincache stammt und sie keinen aktivierten Chaincache-Knoten hat.

## Was er erfasst { #what-it-records }

- ERC-20-`Transfer`-Ereignisse (Mints, Burns, Übertragungen und Zwangsoperationen).
- **Nur finalisierte Blöcke** nach dem [Finalitätsmodell](finality-and-compensation.md) der Chain. Er schreibt nichts,
  was eine Reorganisation der Chain zurücknehmen könnte.
- Jedes Deployment ab seinem **Erstellungsblock**, in Bereichen.

## Wann ein Deployment als indiziert gilt { #when-a-deployment-counts-as-indexed }

Das Register wird nur aus vollständigen Historien gutgeschrieben, denn der Bestand eines Inhabers ist die Summe
aller Übertragungen. Ein Deployment gilt als indiziert, sobald der Indexer bis zum neuesten finalen Block gelesen hat
**und** `totalSupply()` des Tokens an diesem Block den indizierten Mints abzüglich Burns entspricht. Bis dahin und
immer, wenn beide abweichen, bleibt der Holder-Sync dieses Assets **blockiert** und nennt den Grund.

!!! warning "Was er nicht abdeckt"
    Nur bestätigte **ERC-20- und ERC-3643**-Deployments mit erfasstem Erstellungsblock. ERC-721, ERC-1155, ERC-3525,
    Vault- und vertrauliche Token verwenden andere Ereignisse oder verbergen Beträge und bleiben auf einer solchen
    Chain „nicht indiziert“. Das gilt auch für Deployments ohne Erstellungsblock; die Demo erfasst einen
    für ihre vorbefüllten Token.

!!! danger "Er vertraut dem RPC-Knoten"
    Der Indexer glaubt, was der Knoten antwortet, so wie ein Graph Node. Lässt ein Knoten Übertragungen weg, fällt das
    beim Vergleich mit der Gesamtmenge nur auf, wenn die fehlenden Übertragungen die Gesamtmenge ändern. Verwenden Sie
    Knoten, die Sie selbst betreiben oder denen Sie vertrauen, und nutzen Sie The Graph oder Chaincache, wenn Sie mehr
    brauchen.

## Betrieb { #operating-it }

Sein Status erscheint bei den anderen Indexern (Typ `EVM_RPC`). Nach zehn fehlgeschlagenen Durchläufen in Folge
hält eine Chain mit Status `ERROR` an; beheben Sie die Ursache und setzen Sie den Indexer zurück. Ein Zurücksetzen mit
*vollständiger Neusynchronisation* liest jedes Deployment erneut ab seinem Erstellungsblock; bereits erfasste
Übertragungen werden nicht doppelt erfasst.

Eine Meldung wie *„history of 0x… is incomplete: total supply …, indexed mints minus burns …“* bedeutet, dass
Übertragungen fehlen. Prüfen Sie, ob der Knoten Logs für den gesamten Bereich seit dem Erstellungsblock des
Deployments liefert.
