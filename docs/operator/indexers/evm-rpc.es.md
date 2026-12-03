---
title: Indexador de respaldo por RPC (EVM)
description: Cómo se abona el registro en una cadena EVM sin Graph Node ni Chaincache, y qué no cubre este indexador.
---

# Indexador de respaldo por RPC (EVM) { #rpc-fallback-indexer-evm }

El registro se abona a partir de las transferencias de tokens indexadas. En las cadenas EVM estas suelen venir de
[The Graph](the-graph.md) o de [Chaincache](../blockchain/chaincache-integration.md). En una cadena que **no tiene
ninguno de los dos**, el backend puede leer él mismo las transferencias a través de los nodos RPC de la cadena. La demo
local lo usa.

Está **desactivado** mientras no lo active. Compose lo activa para la demo; `.env.example` lo desactiva.

| Ajuste | Valor por defecto | |
|---|---|---|
| `REGISTERWERK_INDEXER_EVM_RPC_ENABLED` | `false` | Activa el indexador |
| `REGISTERWERK_INDEXER_EVM_RPC_SYNC_MS` | `30000` | Pausa entre pasadas |
| `REGISTERWERK_INDEXER_EVM_RPC_MAX_BLOCK_RANGE` | `2000` | Bloques por llamada a `eth_getLogs`. Redúzcalo si su nodo limita el rango |
| `REGISTERWERK_INDEXER_EVM_RPC_MAX_RANGES_PER_PASS` | `50` | Llamadas por despliegue y pasada mientras lee el historial antiguo |

Solo se atiende una cadena si no tiene URL de Graph Node, su finalidad no procede de Chaincache y no tiene ningún nodo Chaincache activado.

## Qué registra { #what-it-records }

- Eventos ERC-20 `Transfer` (acuñaciones, quemas, transferencias y operaciones forzosas).
- **Solo bloques finalizados**, según el [modelo de finalidad](finality-and-compensation.md) de la cadena. No escribe nada
  que una reorganización de la cadena pueda deshacer.
- Cada despliegue desde su **bloque de creación**, por rangos.

## Cuándo un despliegue cuenta como indexado { #when-a-deployment-counts-as-indexed }

El registro solo se abona a partir de historiales completos, porque el saldo de un titular es la suma de todas las
transferencias. Un despliegue cuenta como indexado cuando el indexador ha leído hasta el bloque final más reciente **y**
el `totalSupply()` del token en ese bloque coincide con las acuñaciones indexadas menos las quemas. Hasta entonces, y
siempre que difieran, la sincronización de titulares de ese activo permanece **bloqueada** e indica el motivo.

!!! warning "Qué no cubre"
    Solo despliegues **ERC-20 y ERC-3643** confirmados con bloque de creación registrado. Los tokens ERC-721, ERC-1155,
    ERC-3525, de bóveda y confidenciales usan otros eventos u ocultan los importes y quedan como «no indexados» en una
    cadena así. También los despliegues sin bloque de creación; la demo registra uno para sus tokens precargados.

!!! danger "Confía en el nodo RPC"
    El indexador cree lo que responde el nodo, como un Graph Node. Si un nodo omite transferencias, la comparación con
    la oferta total solo lo detecta si las omitidas cambian la oferta. Use nodos que opere usted o en los que confíe, y use
    The Graph o Chaincache cuando necesite más.

## Operación { #operating-it }

Su estado aparece junto a los demás indexadores (tipo `EVM_RPC`). Tras diez pasadas fallidas seguidas, una cadena
se detiene con estado `ERROR`; corrija la causa y reinicie el indexador. Un reinicio con *resincronización completa*
vuelve a leer cada despliegue desde su bloque de creación; las transferencias ya registradas no se registran dos veces.

Un mensaje como *«history of 0x… is incomplete: total supply …, indexed mints minus burns …»* significa que faltan
transferencias. Compruebe que el nodo sirve los registros de todo el rango desde el bloque de creación del
despliegue.
