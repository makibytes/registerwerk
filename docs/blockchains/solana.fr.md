---
title: Solana
description: Prise en charge de Solana — programmes de jetons SPL et SPL-2022 pour les titres natifs de Solana.
---

# Solana { #solana }

Registerwerk prend en charge les titres natifs de Solana avec le programme classique **SPL Token** et avec
**Token-2022** (SPL-2022). Voir [SPL-2022](../token-standards/spl-2022.md) pour les standards de jetons,
leurs extensions et le modèle de conformité.

---

## Réseaux { #networks }

| Réseau | Point de terminaison par défaut |
|---|---|
| mainnet-beta (`MAINNET`) | `SOLANA_MAINNET_RPC` |
| devnet (`TESTNET`) | `SOLANA_DEVNET_RPC` |

Le client Java est **Solanaj**.

---

## Modèle de comptes de jetons { #token-account-model }

- Un **compte mint** définit le jeton ; `AssetDeployment.contractAddress` enregistre son adresse base58.
- Chaque titulaire a besoin d'un **compte de jetons** pour le mint, en général son Associated Token
  Account.
- Avec les préréglages `BOND` et `CONFIDENTIAL`, tout nouveau compte de jetons est d'abord gelé.

Le registre ne crée l'Associated Token Account d'un titulaire que lorsqu'il
[émet des unités](../token-standards/spl-2022.md#issuing-units) vers le portefeuille de ce titulaire.

---

## Opérations du registre { #registry-operations }

Chemin de base `/api/v1/assets/{assetId}/deployments/{depId}/solana-admin` (portail opérateur : onglet
**Solana Admin**) :

| Opération | Préréglages | Contrôle |
|---|---|---|
| `/thaw` | tous | step-up et second approbateur (`UNFREEZE`) ; le propriétaire du compte doit être un titulaire inscrit, filtré et sans Sperrvermerk actif |
| `/freeze` | tous | `REGISTRY_ADMIN` |
| `/pause`, `/resume` | `BOND`, `CONFIDENTIAL` | `REGISTRY_ADMIN` |
| `/forced-transfer` | `BOND`, `CONFIDENTIAL` | step-up et second approbateur, base juridique, destination filtrée, Travel Rule ; solde public uniquement |
| `/force-burn` | `BOND`, `CONFIDENTIAL` | step-up et second approbateur, base juridique ; solde public uniquement |

---

## Statut des transactions { #transaction-status }

Un mint ou une opération du registre soumis reste `PENDING` jusqu'à ce que le cluster déclare sa signature
`finalized`, puis devient `SUCCESS` ou `FAILED`. Une signature non finalisée dans le délai imparti à la
transaction devient `TIMEOUT` et reste vérifiée au cas où un résultat arriverait tardivement.

---

## Indexeur { #indexer }

`SolanaTransferSyncService` interroge le RPC chaque minute pour chaque mint suivi
(`getSignaturesForAddress`, `finalized`, en remontant jusqu'à un curseur propre à chaque mint) et
comptabilise, **par portefeuille propriétaire**, l'écart entre les soldes de jetons avant et après chaque
transaction. Cela ne dépend ni de l'instruction qui a déplacé les jetons ni du programme de jetons. Une
transaction impossible à récupérer interrompt l'interrogation de ce mint sans avancer le curseur.

Les lectures demandent `maxSupportedTransactionVersion: 1` : les transactions de version 1 (SIMD-0385,
jusqu'à 4 096 octets) sont actives sur mainnet et devnet, et un nœud répond à une valeur inférieure par
l'erreur `-32015`.

Une simple instruction `transfer` ne nomme pas le mint et passerait inaperçue ; les préréglages Token-2022
et les portefeuilles actuels utilisent `transferChecked`.

---

## Portefeuille du registre { #registry-wallet }

Le portefeuille du registre sur Solana est une paire de clés Ed25519, conservée dans le coffre des
portefeuilles de l'opérateur selon le même schéma de chiffrement des clés que les clés EVM. Il paie les
transactions et est l'autorité de chaque mint.

!!! warning "SOL pour l'exemption de rente et les frais"
    Le portefeuille doit détenir assez de SOL pour le solde exempté de rente des nouveaux mints et pour les
    frais de transaction.
