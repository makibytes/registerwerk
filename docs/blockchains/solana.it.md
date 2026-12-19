---
title: Solana
description: Supporto Solana — programmi token SPL e SPL-2022 per strumenti finanziari nativi di Solana.
---

# Solana { #solana }

Registerwerk supporta strumenti finanziari nativi di Solana con il programma classico **SPL Token** e con
**Token-2022** (SPL-2022). Per gli standard di token, le loro estensioni e il modello di conformità vedi
[SPL-2022](../token-standards/spl-2022.md).

---

## Reti { #networks }

| Rete | Endpoint predefinito |
|---|---|
| mainnet-beta (`MAINNET`) | `SOLANA_MAINNET_RPC` |
| devnet (`TESTNET`) | `SOLANA_DEVNET_RPC` |

Il client Java è **Solanaj**.

---

## Modello degli account token { #token-account-model }

- Un **account mint** definisce il token; `AssetDeployment.contractAddress` ne memorizza l'indirizzo
  base58.
- Ogni titolare ha bisogno di un **account token** per il mint, di norma il suo Associated Token Account.
- Con i preset `BOND` e `CONFIDENTIAL` ogni nuovo account token nasce congelato.

Il registro crea l'Associated Token Account di un titolare solo quando
[emette unità](../token-standards/spl-2022.md#issuing-units) verso il wallet del titolare.

---

## Operazioni del registro { #registry-operations }

Percorso base `/api/v1/assets/{assetId}/deployments/{depId}/solana-admin` (portale operatore: scheda
**Solana Admin**):

| Operazione | Preset | Controllo |
|---|---|---|
| `/thaw` | tutti | step-up e secondo approvatore (`UNFREEZE`); il proprietario dell'account deve essere un titolare iscritto, sottoposto a screening e senza Sperrvermerk attivo |
| `/freeze` | tutti | `REGISTRY_ADMIN` |
| `/pause`, `/resume` | `BOND`, `CONFIDENTIAL` | `REGISTRY_ADMIN` |
| `/forced-transfer` | `BOND`, `CONFIDENTIAL` | step-up e secondo approvatore, base giuridica, destinazione sottoposta a screening, Travel Rule; solo saldo pubblico |
| `/force-burn` | `BOND`, `CONFIDENTIAL` | step-up e secondo approvatore, base giuridica; solo saldo pubblico |

---

## Stato delle transazioni { #transaction-status }

Un mint o un'operazione del registro inviati restano `PENDING` finché il cluster non ne segnala la firma
come `finalized`; diventano quindi `SUCCESS` o `FAILED`. Una firma non finalizzata entro il timeout della
transazione diventa `TIMEOUT` e continua a essere controllata nel caso arrivi un esito tardivo.

---

## Indexer { #indexer }

`SolanaTransferSyncService` interroga l'RPC ogni minuto per ciascun mint monitorato
(`getSignaturesForAddress`, `finalized`, a ritroso fino a un cursore per mint) e registra, **per wallet
proprietario**, la variazione tra i saldi token precedenti e successivi di ogni transazione. Ciò non
dipende dall'istruzione che ha spostato i token né dal programma token. Una transazione che non si può
recuperare interrompe l'interrogazione di quel mint senza far avanzare il cursore.

Le letture richiedono `maxSupportedTransactionVersion: 1`: le transazioni di versione 1 (SIMD-0385, fino a
4.096 byte) sono attive su mainnet e devnet, e un nodo risponde a un valore inferiore con l'errore
`-32015`.

Una semplice istruzione `transfer` non indica il mint e andrebbe persa; i preset Token-2022 e i wallet
attuali usano `transferChecked`.

---

## Wallet del registro { #registry-wallet }

Il wallet del registro su Solana è una coppia di chiavi Ed25519, conservata nel vault dei wallet
dell'operatore con lo stesso schema di cifratura delle chiavi usato per le chiavi EVM. Paga le transazioni
ed è l'autorità di ogni mint.

!!! warning "SOL per rent e commissioni"
    Il wallet deve detenere abbastanza SOL per il saldo esente da rent dei nuovi mint e per le commissioni
    di transazione.
