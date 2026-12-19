---
title: Token confidenziali (Zama fhEVM)
description: Token ERC-20 ed ERC-3643 a tutela della riservatezza con la cifratura completamente omomorfica di Zama — l'intero ciclo di cifratura e decifratura, dall'inizio alla fine.
---

# Token confidenziali (Zama fhEVM) { #confidential-tokens-zama-fhevm }

I token confidenziali usano la **cifratura completamente omomorfica (FHE)** per nascondere al pubblico saldi
e importi dei trasferimenti, mantenendo le capacità di conformità e audit richieste dalle autorità di
vigilanza.

!!! warning "Registerwerk è il client"
    I soggetti autorizzati a decifrare i saldi confidenziali (emittenti, investitori, gestore del registro e
    un revisore) agiscono tutti *tramite* Registerwerk, quindi l'intero ciclo di cifratura e decifratura ne
    fa parte: contratti, un sidecar relayer nel repository, servizi backend e integrazione nel browser in
    entrambi i portali. La [matrice di stato](#status) indica cosa è stato provato su una rete reale e cosa
    no.

---

## Standard confidenziali supportati { #supported-confidential-standards }

| Standard | Basato su | Stato cifrato |
|---|---|---|
| `CONF_ERC20` | token fungibile confidenziale ERC-7984 (`ERC7984Freezable`) | saldi `euint64`, importi dei trasferimenti, offerta, importi congelati |
| `CONF_ERC3643` | token di asset reale ERC-7984 (`ERC7984Rwa`, `ERC7984Hooked`) con un identity registry ERC-3643 | lo stesso; identità e idoneità sono pubbliche |

Entrambi si basano su
[OpenZeppelin Confidential Contracts](https://docs.openzeppelin.com/confidential-contracts) 0.5.3 e su
`@fhevm/solidity` 0.13.4 di Zama. Sorgenti: `contracts/src/confidential/` (`EwpgConfidentialBase`,
`ConfidentialERC20`, `ConfidentialERC3643`), distribuiti tramite
`contracts/src/factory/EwpgConfidentialFactory.sol`. Entrambi contano **unità intere**
(`decimals() == 0`), come ogni altro token a unità di registro.

---

## Su quali chain funziona { #which-chains-run-this }

Zama distribuisce i contratti host fhEVM su **Ethereum e Polygon**, con le testnet **Sepolia** e
**Polygon Amoy**; lo `ZamaConfig` della libreria fissata contiene gli indirizzi di tutte e quattro, e
`AssetDeploymentService.FHEVM_CHAINS` accetta esattamente `ETHEREUM` e `POLYGON`. In aggiunta si applica il
[controllo Glamsterdam](../platform/glamsterdam.md): la configurazione della chain deve essere contrassegnata
come compatibile con Amsterdam, cosa che oggi per impostazione predefinita vale solo per Sepolia.

La cifratura e la decifratura nel browser sono limitate a **Sepolia e Polygon Amoy**. Il relayer mainnet di
Zama richiede una chiave API, che non deve essere consegnata a un browser, quindi per la mainnet serve prima
un proxy relayer lato server.

Gli indirizzi dei contratti host FHEVM vengono iniettati alla costruzione
(`EwpgConfidentialBase.FhevmInfra`, `EwpgConfidentialFactory.setFhevmInfra`), quindi una distribuzione nuova o
modificata dell'infrastruttura di Zama richiede configurazione, non una modifica del contratto.

---

## Chi può decifrare cosa: il modello ACL dei viewer { #who-can-decrypt-what-the-viewer-acl-model }

Le concessioni dell'ACL di Zama sono additive e riguardano il singolo handle di testo cifrato: una volta che a
un indirizzo è stato dato `allow` su un handle, la concessione è permanente per quell'handle (non esiste
revoca). Registerwerk la usa all'interno di **un unico contratto confidenziale per asset**:

- **Ogni titolare può decifrare l'handle del proprio saldo**, e mittente e destinatario possono decifrare
  l'importo spostato tra loro (entrambi comportamenti di ERC-7984). Un titolare non è mai autorizzato sul
  saldo di un altro.
- **Un ristretto insieme di «viewer» del registro** (il gestore e un revisore e, se aggiunto dopo il
  deployment, il wallet dell'emittente) è inoltre autorizzato su **ogni** handle di saldo, offerta totale e
  importo trasferito creato mentre è viewer.
- I viewer sono predisposti come `initialViewers` al deployment (da
  `registerwerk.contracts.confidential-operator-viewer.*` e `.confidential-auditor-viewer.*`) e gestiti in
  seguito tramite `POST .../admin/confidential-add-viewer` / `-remove-viewer`.

`ERC7984ObserverAccess` non è usato: lì solo l'account stesso può nominare il proprio osservatore, il che non
consente di esprimere una visibilità imposta dal registro.

Un contratto con ACL offre lo stesso isolamento di un contratto per investitore, con un normale costo di
deployment e senza riconciliare l'offerta per investitore.

---

## Cosa fanno i contratti { #what-the-contracts-do }

**Entrambi gli standard**

- Trasferimenti ERC-7984: `confidentialTransfer`, `confidentialTransferFrom` e le varianti `…AndCall`. La
  delega usa gli **operatori** (`setOperator(operator, until)`); non esistono allowance a importo.
- Un trasferimento non coperto dal saldo non congelato sposta **zero** invece di andare in revert (la regola
  di ERC-7984, perché un revert rivelerebbe il saldo). L'evento `ConfidentialTransfer` riporta l'handle
  dell'importo effettivamente spostato.
- Emissioni e distruzioni sono eventi `ConfidentialTransfer` da o verso l'indirizzo zero.
- `requestSupplyDisclosure` / `fulfillSupplyDisclosure`: il registro rende pubblicamente decifrabile l'handle
  dell'offerta totale; chiunque può inoltrare il testo in chiaro e la prova di decifratura del KMS, e il
  contratto verifica le firme (`FHE.checkSignatures`) prima di registrare il valore.
- Documenti eWpG (`EwpgDocumentManagement`).

**`CONF_ERC20`** è di proprietà del registro (`Ownable2Step`): `confidentialMint`, `confidentialBurn`,
`setConfidentialFrozen` (congela un importo cifrato di un saldo).

**`CONF_ERC3643`** ha un ruolo di amministratore e uno di agent:

- **Idoneità:** il controllo T-REX `IIdentityRegistry.isVerified` si applica a ogni destinatario e al
  mittente di un trasferimento ordinario.
- `pause` / `unpause`, `blockUser` / `unblockUser`, `setConfidentialFrozen`, `confidentialMint`,
  `confidentialBurn`, `recoverAddress`.
- **Correzioni del registro:** `forceConfidentialTransferFrom` (eWpG §24 Berichtigung),
  `forceConfidentialBurn` (§26 Einziehung) e `recoverAddress` vengono eseguite nonostante una pausa, un
  indirizzo bloccato, un importo congelato o il veto di una regola di trasferimento. L'esenzione è legata
  alla funzione chiamata, quindi un modulo di regole che rientra nel token durante una correzione non ne
  ottiene nulla.
- Le **regole di trasferimento** sono moduli hook ERC-7984 (`installModule`), per esempio
  `ERC7984BalanceCapHookModule` di OpenZeppelin. Sostituiscono la precedente interfaccia
  `IConfidentialCompliance`.

---

## Il ciclo di cifratura e decifratura: chi fa cosa { #status }

| Attore | Azione | Come | Stato |
|---|---|---|---|
| Investitore | Rivelare il proprio saldo | Browser: `FheClientService.userDecrypt` (il wallet firma un permesso di decifratura) | Realizzato in `frontend-customer` |
| Investitore | Trasferimento confidenziale | Browser: `FheClientService.encrypt64`, poi il wallet invia `confidentialTransfer` | Realizzato in `frontend-customer` |
| Emittente | Emissione confidenziale | Il backend cifra tramite il sidecar `zama-relayer`, poi invia: `POST .../issuer/mint-confidential` | Realizzato |
| Emittente | Rivelare i saldi dei titolari | Browser, come viewer registrato | Realizzato in `frontend-customer` |
| Gestore | Decifratura senza browser per la riconciliazione | La chiave viewer dedicata del sidecar: `GET .../confidential-reconciliation` | Realizzato |
| Gestore / revisore | Rivelare e riconciliare con il proprio wallet | `frontend-operator`, scheda **Confidential Balances** | Realizzato |
| Gestore | Distruzione forzata (§26) | `POST .../admin/force-burn-confidential` | Realizzato |
| Gestore | Trasferimento forzato (§24), `CONF_ERC3643` | `POST .../admin/confidential-forced-transfer` | Realizzato |
| Gestore | Pausa, blocco e sblocco di un indirizzo, `CONF_ERC3643` | `.../admin/confidential-pause`, `-unpause`, `-freeze`, `-unfreeze` (anche il congelamento generico viene instradato lì) | Realizzato |
| Gestore | Congelare un importo cifrato, recuperare un indirizzo, installare moduli di regole | solo funzioni del contratto | Nessun endpoint API |
| Autorità di vigilanza | Divulgazione pubblica dell'offerta totale | on-chain `requestSupplyDisclosure` / `fulfillSupplyDisclosure` | Testato con Foundry contro mock dei contratti host; nessun endpoint API |
| — | Canale di pagamento confidenziale (importi cifrati nella gamba contante della DvP) | — | Non realizzato |

**Cosa è stato provato sulla testnet reale di Zama** (2026-11-28, dati sintetici): `/v1/encrypt-input` del
sidecar e la cifratura del client nel browser hanno prodotto ciascuno un handle di testo cifrato con la
relativa prova di input; in un browser headless sotto la Content-Security-Policy dei portali, una richiesta
di decifratura ha chiesto al wallet una firma di permesso ed è stata correttamente rifiutata per un account
senza concessione ACL. **Non provato:** un token confidenziale distribuito, quindi su nessuna rete reale è
stata minata una transazione né decifrato un saldo concesso. I contratti sono testati contro mock in chiaro
dei contratti host (`contracts/test/mocks/MockFhevm.sol`).

---

## Distribuire un asset confidenziale { #deploying-a-confidential-asset }

1. Distribuisci la factory su una chain con il fhEVM di Zama:
   `forge script script/DeployConfidentialFactory.s.sol --rpc-url $ETH_SEPOLIA_RPC --broadcast`
   (prende gli indirizzi dei contratti host da `ZamaConfig`).
2. Imposta `registerwerk.contracts.confidential-factory.<chain>` sul suo indirizzo, e
   `.confidential-operator-viewer.<chain>` / `.confidential-auditor-viewer.<chain>` sugli indirizzi viewer
   dedicati di sola decifratura.
3. Per `CONF_ERC3643`, predisponi un `IdentityRegistry` T-REX e imposta
   `registerwerk.contracts.confidential-identity-registry.<chain>`; se non è impostato, il deployment
   fallisce.
4. Avvia il sidecar (`docker compose --profile confidential up`) con la chiave del viewer del gestore cifrata
   a busta e fai puntare il backend a esso (`registerwerk.zama.relayer-url`). Vedi
   [Operatore: token confidenziali](../operator/blockchain/confidential-tokens.md).
5. Emetti l'asset come `CONF_ERC20` o `CONF_ERC3643` su `ETHEREUM` o `POLYGON`.

Per la configurazione dell'infrastruttura vedi [EVM confidenziale](../blockchains/confidential-evm.md).
