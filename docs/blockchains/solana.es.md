---
title: Solana
description: Soporte de Solana — programas de tokens SPL y SPL-2022 para valores nativos de Solana.
---

# Solana { #solana }

Registerwerk admite valores nativos de Solana con el programa clásico **SPL Token** y con **Token-2022**
(SPL-2022). Consulte [SPL-2022](../token-standards/spl-2022.md) para los estándares de token, sus
extensiones y el modelo de cumplimiento.

---

## Redes { #networks }

| Red | Endpoint predeterminado |
|---|---|
| mainnet-beta (`MAINNET`) | `SOLANA_MAINNET_RPC` |
| devnet (`TESTNET`) | `SOLANA_DEVNET_RPC` |

El cliente Java es **Solanaj**.

---

## Modelo de cuentas de token { #token-account-model }

- Una **cuenta mint** define el token; `AssetDeployment.contractAddress` guarda su dirección base58.
- Cada titular necesita una **cuenta de token** para el mint, normalmente su Associated Token Account.
- En los preajustes `BOND` y `CONFIDENTIAL`, cada cuenta de token nueva comienza congelada.

El registro crea la Associated Token Account de un titular solo cuando
[emite unidades](../token-standards/spl-2022.md#issuing-units) a la wallet del titular.

---

## Operaciones del registro { #registry-operations }

Ruta base `/api/v1/assets/{assetId}/deployments/{depId}/solana-admin` (portal del operador: pestaña
**Solana Admin**):

| Operación | Preajustes | Control |
|---|---|---|
| `/thaw` | todos | step-up y segundo aprobador (`UNFREEZE`); el propietario de la cuenta debe ser un titular inscrito, cribado y sin Sperrvermerk activo |
| `/freeze` | todos | `REGISTRY_ADMIN` |
| `/pause`, `/resume` | `BOND`, `CONFIDENTIAL` | `REGISTRY_ADMIN` |
| `/forced-transfer` | `BOND`, `CONFIDENTIAL` | step-up y segundo aprobador, base jurídica, destino cribado, Travel Rule; solo saldo público |
| `/force-burn` | `BOND`, `CONFIDENTIAL` | step-up y segundo aprobador, base jurídica; solo saldo público |

---

## Estado de las transacciones { #transaction-status }

Un mint o una operación del registro enviados permanecen en `PENDING` hasta que el clúster informa su
firma como `finalized`; entonces pasan a `SUCCESS` o `FAILED`. Una firma que no se finaliza dentro del
tiempo límite de la transacción pasa a `TIMEOUT` y se sigue comprobando por si llega un resultado tardío.

---

## Indexador { #indexer }

`SolanaTransferSyncService` consulta el RPC cada minuto para cada mint seguido
(`getSignaturesForAddress`, `finalized`, hacia atrás hasta un cursor por mint) y anota, **por wallet
propietaria**, la variación entre los saldos de token anteriores y posteriores de cada transacción. Es
independiente de la instrucción que movió los tokens y del programa de token. Una transacción que no se
puede obtener detiene la consulta de ese mint sin avanzar el cursor.

Las lecturas piden `maxSupportedTransactionVersion: 1`: las transacciones de versión 1 (SIMD-0385, de
hasta 4.096 bytes) están activas en mainnet y devnet, y un nodo responde a un valor inferior con el error
`-32015`.

Una instrucción `transfer` simple no nombra el mint y se pasaría por alto; los preajustes de Token-2022 y
las wallets actuales usan `transferChecked`.

---

## Wallet del registro { #registry-wallet }

La wallet del registro en Solana es un par de claves Ed25519, guardado en la bóveda de wallets del
operador con el mismo esquema de cifrado de claves que las claves EVM. Paga las transacciones y es la
autoridad de todos los mints.

!!! warning "SOL para rent y comisiones"
    La wallet debe tener suficiente SOL para el saldo exento de rent de los nuevos mints y para las
    comisiones de transacción.
