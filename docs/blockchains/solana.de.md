---
title: Solana
description: Solana-Unterstützung – SPL- und SPL-2022-Token-Programme für Solana-native Wertpapiere.
---

# Solana { #solana }

Registerwerk unterstützt Solana-native Wertpapiere mit dem klassischen **SPL-Token**-Programm und mit
**Token-2022** (SPL-2022). Die Token-Standards, ihre Erweiterungen und das Compliance-Modell beschreibt
[SPL-2022](../token-standards/spl-2022.md).

---

## Netzwerke { #networks }

| Netzwerk | Standard-Endpunkt |
|---|---|
| mainnet-beta (`MAINNET`) | `SOLANA_MAINNET_RPC` |
| devnet (`TESTNET`) | `SOLANA_DEVNET_RPC` |

Der Java-Client ist **Solanaj**.

---

## Token-Kontomodell { #token-account-model }

- Ein **Mint-Konto** definiert den Token; `AssetDeployment.contractAddress` speichert seine Base58-Adresse.
- Jeder Inhaber braucht für den Mint ein **Token-Konto**, in der Regel sein Associated Token Account.
- Bei den Vorlagen `BOND` und `CONFIDENTIAL` ist jedes neue Token-Konto zunächst eingefroren.

Das Register legt den Associated Token Account eines Inhabers erst an, wenn es
[Einheiten an die Wallet des Inhabers ausgibt](../token-standards/spl-2022.md#issuing-units).

---

## Registeroperationen { #registry-operations }

Basispfad `/api/v1/assets/{assetId}/deployments/{depId}/solana-admin` (Betreiberportal: Reiter
**Solana Admin**):

| Operation | Vorlagen | Absicherung |
|---|---|---|
| `/thaw` | alle | Step-up und zweiter Genehmiger (`UNFREEZE`); der Kontoinhaber muss ein gescreenter Registerinhaber ohne aktiven Sperrvermerk sein |
| `/freeze` | alle | `REGISTRY_ADMIN` |
| `/pause`, `/resume` | `BOND`, `CONFIDENTIAL` | `REGISTRY_ADMIN` |
| `/forced-transfer` | `BOND`, `CONFIDENTIAL` | Step-up und zweiter Genehmiger, Rechtsgrundlage, gescreentes Ziel, Travel Rule; nur öffentlicher Saldo |
| `/force-burn` | `BOND`, `CONFIDENTIAL` | Step-up und zweiter Genehmiger, Rechtsgrundlage; nur öffentlicher Saldo |

---

## Transaktionsstatus { #transaction-status }

Ein eingereichter Mint oder eine Registeroperation bleibt `PENDING`, bis der Cluster die Signatur als
`finalized` meldet, und wird dann `SUCCESS` oder `FAILED`. Eine Signatur, die nicht innerhalb des
Transaktions-Timeouts finalisiert wird, wird `TIMEOUT` und weiterhin auf ein spätes Ergebnis geprüft.

---

## Indexer { #indexer }

`SolanaTransferSyncService` fragt den RPC jede Minute für jeden verfolgten Mint ab
(`getSignaturesForAddress`, `finalized`, zurück bis zu einem Cursor je Mint) und bucht je Transaktion die
Differenz zwischen den Token-Salden davor und danach **je Inhaber-Wallet**. Das ist unabhängig von der
Instruktion, die die Token bewegt hat, und vom Token-Programm. Eine nicht abrufbare Transaktion beendet
den Abruf dieses Mints, ohne den Cursor weiterzusetzen.

Leseanfragen setzen `maxSupportedTransactionVersion: 1`: Transaktionen der Version 1 (SIMD-0385, bis
4.096 Bytes) sind auf Mainnet und Devnet aktiv, und ein Knoten beantwortet einen kleineren Wert mit dem
Fehler `-32015`.

Eine einfache `transfer`-Instruktion nennt den Mint nicht und würde übersehen; die Token-2022-Vorlagen und
heutige Wallets verwenden `transferChecked`.

---

## Register-Wallet { #registry-wallet }

Die Solana-Register-Wallet ist ein Ed25519-Schlüsselpaar, das im Betreiber-Wallet-Tresor nach demselben
Schlüsselverschlüsselungsverfahren wie EVM-Schlüssel gespeichert wird. Sie bezahlt die Transaktionen und
ist die Autorität jedes Mints.

!!! warning "SOL für Mietbefreiung und Gebühren"
    Die Wallet muss genügend SOL für das mietbefreite Guthaben neuer Mints und für Transaktionsgebühren
    halten.
