---
title: EVM confidenziale (Zama fhEVM)
description: Su quali chain girano davvero i contratti confidenziali di Registerwerk e di quale infrastruttura hanno bisogno.
---

# EVM confidenziale (Zama fhEVM) { #confidential-evm-zama-fhevm }

I contratti confidenziali di Registerwerk (`ConfidentialERC20`, `ConfidentialERC3643`) implementano
**ERC-7984** sul fhEVM di **Zama**. Versioni fissate:

| Componente | Pacchetto | Versione |
|---|---|---|
| Libreria FHE per Solidity | `@fhevm/solidity` (con `encrypted-types` 0.0.4) | 0.13.4 |
| Contratti base dei token | `@openzeppelin/confidential-contracts` | 0.5.3 |
| SDK del sidecar e del browser | `@zama-fhe/sdk` | 3.9.0 |

I pacchetti dei contratti sono fissati tramite hash di integrità in `contracts/package-lock.json`; esegui
`npm ci` in `contracts/` prima di compilare. `@zama-fhe/sdk` sostituisce `@zama-fhe/relayer-sdk`, che Zama
non supporta più.

---

## Ambito di chain configurato { #configured-chain-scope }

| Chain | Comportamento di Registerwerk |
|---|---|
| Ethereum, Polygon (e le relative testnet) | Un deployment confidenziale è accettato quando la factory della rete è configurata e la chain supera il [controllo Glamsterdam](../platform/glamsterdam.md). |
| Altri valori di `Chain` | Il deployment confidenziale viene rifiutato. |

La allowlist che fa fede è `AssetDeploymentService.FHEVM_CHAINS`. L'FHE lato browser dei portali funziona
solo su Sepolia e Polygon Amoy: il relayer mainnet di Zama richiede una chiave API, che deve restare su un
server.

---

## Configurare l'infrastruttura { #configuring-the-infrastructure }

Ogni indirizzo dei contratti host FHEVM viene iniettato:

```solidity
// EwpgConfidentialBase.FhevmInfra — passed to each token by EwpgConfidentialFactory
struct FhevmInfra {
    address aclAddress;
    address coprocessorAddress;   // the FHEVMExecutor
    address kmsVerifierAddress;
}
```

1. Distribuisci `EwpgConfidentialFactory` con `script/DeployConfidentialFactory.s.sol`, che legge gli
   indirizzi della chain di destinazione dallo `ZamaConfig` di Zama. `setFhevmInfra` li modifica in
   seguito.
2. Imposta `registerwerk.contracts.confidential-factory.<chain-identifier>` sull'indirizzo della factory
   (`ethereum-testnet`, `polygon-mainnet`, …).
3. Per `CONF_ERC3643`, imposta `registerwerk.contracts.confidential-identity-registry.<chain-identifier>`
   su un `IdentityRegistry` T-REX già predisposto. La factory va in revert se è l'indirizzo zero.
4. Imposta `registerwerk.contracts.confidential-operator-viewer.<chain-identifier>` e
   `.confidential-auditor-viewer.<chain-identifier>` sugli indirizzi viewer dedicati, di sola decifratura,
   dell'operatore e di un revisore. Diventano viewer di ogni token confidenziale distribuito su quella
   chain fin dal primo blocco.

---

## Chi può decifrare: il modello ACL dei viewer { #who-can-decrypt-the-viewer-acl-model }

Vedi [Token confidenziali](../token-standards/confidential.md#who-can-decrypt-what-the-viewer-acl-model).
In breve: un titolare può decifrare il proprio saldo; un ristretto insieme di viewer del registro può
decifrare ogni handle creato mentre è viewer. È implementato una sola volta, in `EwpgConfidentialBase`.

---

## Decifratura: tre percorsi { #decryption-three-paths }

- La **decifratura da parte dell'utente** (un titolare che rivela il proprio saldo, o un viewer che ne
  rivela uno qualsiasi) avviene interamente sul client. Il wallet collegato firma un permesso di
  decifratura e l'istanza `@zama-fhe/sdk` del browser comunica con il relayer di Zama (`FheClientService`
  in entrambi i portali). Il risultato viaggia cifrato verso una coppia di chiavi di trasporto **ML-KEM**
  (post-quantistica) che il browser conserva solo in memoria, al massimo per un giorno. Il backend non vede
  mai il testo in chiaro.
- **Decifratura dell'operatore senza browser** (riconciliazione): il sidecar `zama-relayer` detiene una
  chiave viewer dedicata di sola decifratura, mai un wallet che firma transazioni. Vedi
  `ConfidentialBalanceReconciliationService`.
- **Decifratura pubblica** (`requestSupplyDisclosure` / `fulfillSupplyDisclosure`): il registro contrassegna
  l'handle dell'offerta totale come decifrabile pubblicamente; chiunque recupera dal relayer il testo in
  chiaro e la prova del KMS e li invia entrambi, e il contratto verifica le firme del KMS con
  `FHE.checkSignatures`. I test Foundry usano mock in chiaro dei contratti host
  (`contracts/test/mocks/MockFhevm.sol`, che firmano un digest semplificato e non quello reale EIP-712).

I testi cifrati FHE e il trasporto della decifratura sono basati su reticoli. Le **firme** del wallet, della
prova di input e del KMS restano secp256k1 e non sono resistenti ai computer quantistici.

---

## Il sidecar { #the-sidecar }

`zama-relayer/` è il servizio Node proprio di Registerwerk attorno a `@zama-fhe/sdk`; esiste perché Zama non
pubblica un client per la JVM. I portali comunicano direttamente con Zama e non lo usano mai. Attivalo con
`docker compose --profile confidential up`; le variabili sono documentate nella sezione «Confidential
tokens» di `.env.example`.

### Content-Security-Policy del browser { #browser-content-security-policy }

I portali consentono `connect-src` esattamente verso due host Zama: il relayer di testnet
(`relayer.testnet.zama.org`) e il bucket S3 a cui rimanda per la chiave pubblica FHE e la CRS. Se Zama
sposta quel bucket, la cifratura nel browser smette di funzionare finché non si aggiorna la configurazione
di nginx (`v2/keyurl` sul relayer indica quello attuale). Al primo utilizzo l'SDK verifica la
disponibilità di worker `blob:` e richieste `data:`. La policy rifiuta entrambi, l'SDK ripiega su
un'altra via e la console del browser mostra due messaggi CSP: è previsto.

Per la matrice di stato vedi [Token confidenziali](../token-standards/confidential.md); per l'equivalente
Solana, che usa una crittografia diversa e non condivide codice con questo, vedi
[SPL-2022 Confidential Transfer](../token-standards/spl-2022.md).
