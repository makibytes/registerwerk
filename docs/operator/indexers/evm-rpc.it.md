---
title: Indicizzatore di riserva via RPC (EVM)
description: Come viene accreditato il registro su una chain EVM priva di Graph Node e di Chaincache, e cosa questo indicizzatore non copre.
---

# Indicizzatore di riserva via RPC (EVM) { #rpc-fallback-indexer-evm }

Il registro viene accreditato dai trasferimenti di token indicizzati. Sulle chain EVM provengono di norma da
[The Graph](the-graph.md) o da [Chaincache](../blockchain/chaincache-integration.md). Per una chain che **non ha né l'uno
né l'altro**, il backend può leggere da sé i trasferimenti tramite i nodi RPC della chain. La demo locale lo usa.

È **disattivato** finché non lo attivi. Compose lo attiva per la demo; `.env.example` lo disattiva.

| Impostazione | Predefinito | |
|---|---|---|
| `REGISTERWERK_INDEXER_EVM_RPC_ENABLED` | `false` | Attiva l'indicizzatore |
| `REGISTERWERK_INDEXER_EVM_RPC_SYNC_MS` | `30000` | Pausa tra due passaggi |
| `REGISTERWERK_INDEXER_EVM_RPC_MAX_BLOCK_RANGE` | `2000` | Blocchi per chiamata `eth_getLogs`. Riduci il valore se il tuo nodo limita l'intervallo |
| `REGISTERWERK_INDEXER_EVM_RPC_MAX_RANGES_PER_PASS` | `50` | Chiamate per deployment e passaggio mentre legge lo storico più vecchio |

Una chain viene servita solo se non ha un URL di Graph Node, se la sua finalità non proviene da Chaincache e se non ha nodi Chaincache attivi.

## Cosa registra { #what-it-records }

- Gli eventi ERC-20 `Transfer` (coni, distruzioni, trasferimenti e operazioni forzate).
- **Solo blocchi finalizzati**, secondo il [modello di finalità](finality-and-compensation.md) della chain. Non scrive
  nulla che una riorganizzazione della chain possa annullare.
- Ogni deployment dal suo **blocco di creazione**, a intervalli.

## Quando un deployment conta come indicizzato { #when-a-deployment-counts-as-indexed }

Il registro viene accreditato solo da storici completi, perché il saldo di un titolare è la somma di tutti i
trasferimenti. Un deployment conta come indicizzato quando l'indicizzatore ha letto fino al blocco finale più recente
**e** il `totalSupply()` del token in quel blocco coincide con i coni indicizzati meno le distruzioni. Fino ad allora, e
ogni volta che i due differiscono, la sincronizzazione dei titolari di quell'asset resta **bloccata** e ne indica il
motivo.

!!! warning "Cosa non copre"
    Solo deployment **ERC-20 ed ERC-3643** confermati con il blocco di creazione registrato. I token ERC-721, ERC-1155,
    ERC-3525, di vault e confidenziali usano altri eventi o nascondono gli importi e su una chain simile restano «non
    indicizzati». Lo stesso vale per i deployment senza blocco di creazione; la demo ne registra uno per i suoi token precaricati.

!!! danger "Si fida del nodo RPC"
    L'indicizzatore crede a ciò che risponde il nodo, come un Graph Node. Se un nodo omette dei trasferimenti, il
    confronto con l'offerta totale lo rileva solo se quelli omessi cambiano l'offerta. Usa nodi che gestisci tu o di cui
    ti fidi, e usa The Graph o Chaincache quando ti serve di più.

## Gestione { #operating-it }

Il suo stato compare insieme agli altri indicizzatori (tipo `EVM_RPC`). Dopo dieci passaggi falliti di fila una
chain si ferma con stato `ERROR`; correggi la causa e reimposta l'indicizzatore. Una reimpostazione con
*risincronizzazione completa* rilegge ogni deployment dal suo blocco di creazione; i trasferimenti già registrati non
vengono registrati due volte.

Un messaggio come *«history of 0x… is incomplete: total supply …, indexed mints minus burns …»* significa che mancano
dei trasferimenti. Controlla che il nodo fornisca i log per tutto l'intervallo dal blocco di creazione del
deployment.
