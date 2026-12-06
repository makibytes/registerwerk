---
title: StarkNet e Stellar
description: Stato del supporto e configurazione delle blockchain StarkNet (Cairo) e Stellar (Soroban).
---

# StarkNet e Stellar { #starknet-stellar }

Registerwerk contiene integrazioni con Starknet e Stellar con limiti operativi espliciti. Nessuna delle due
va considerata convalidata per la produzione senza test specifici della rete.

---

## StarkNet { #starknet }

StarkNet è un ZK-rollup su Ethereum che usa il linguaggio per smart contract **Cairo**. Offre una sicurezza
equivalente a quella di Ethereum con costi di transazione molto più bassi.

### Tipi di token supportati { #supported-token-types }

| Enum del token | Descrizione |
|---|---|
| `STARKNET_ERC20` | Equivalente Cairo di ERC-20 |
| `STARKNET_ERC3525` | ERC-3525 semi-fungibile in Cairo — obbligazioni a tranche |

### Stato { #status }

`StarknetTokenService` invia transazioni di versione 3: stima ogni commissione con
`starknet_estimateFee`, imposta i limiti di risorse al 50 % sopra la stima e non invia se il massimo
possibile supera `registerwerk.chains.starknet.max-fee-fri` (predefinito 50 STRK). I contratti dei token
vengono distribuiti tramite
l'[Universal Deployer Contract](https://docs.openzeppelin.com/contracts-cairo/4.x/udc) di OpenZeppelin,
quindi il loro indirizzo è noto prima della conferma del deployment. Un deployment è confermato solo quando
la sua transazione è `SUCCEEDED` e `ACCEPTED_ON_L1`; una transazione annullata o rifiutata lo segna come
fallito. Le altre transazioni del registro seguono la stessa regola: accettate su L2 restano in sospeso, il
che può durare ore. `StarknetTransferSyncService` indicizza gli eventi di trasferimento ERC-20/ERC-3525.

`StarknetDevnetIT` esegue il percorso contro starknet-devnet: deployment dell'account, deployment di
entrambi i token, emissione, un trasferimento, finalità e indicizzazione. Gira in CI (e in locale con
`STARKNET_DEVNET_IT=true`) in container usa e getta; non è stato eseguito contro Sepolia né mainnet.

!!! note "Operazioni Starknet dal backend"
    Per l'ERC-20 in Cairo il backend inserisce e rimuove titolari dalla whitelist, emette (una sottoscrizione si
    regola con una whitelist e poi un'emissione), congela e scongela un indirizzo e forza un trasferimento, firmato
    con l'account del registro. Un Sperrvermerk ai sensi del §16 raggiunge l'ERC-20 e l'ERC-3525 in Cairo come
    congelamento; è confermato quando il suo blocco è finale su L1, il che può richiedere ore. Burn, pausa e
    limite di offerta non sono collegati: applicali on-chain con strumenti esterni e verifica il risultato.

### Contratti { #contracts }

I sorgenti Cairo sono in `contracts/cairo/` (Scarb 2.22.0, Starknet Foundry 0.65.0, fissati in
`.tool-versions`). `EwpgERC20` si basa sul componente ERC-20 di OpenZeppelin Cairo Contracts 4.0.1, con i
controlli del registro (whitelist, congelamento, pausa, tetto all'offerta, operazioni forzate, passaggio di
consegne in due fasi) applicati nel suo transfer hook. `EwpgERC3525` implementa ERC-3525 in proprio (non
esiste una base Cairo sottoposta ad audit). Entrambi contano unità intere (0 decimali) e usano `ByteArray`
per nomi e simboli. Gli entry point seguono la nomenclatura di Starknet (`balance_of`, non `balanceOf`).

### Preparazione per rete { #setup-per-network }

1. **Dichiara le classi dei token** una volta, con un tuo account con fondi:

    ```bash
    cd contracts/cairo && scarb build
    sncast --account <declarer> declare --contract-name EwpgERC20 --url <rpc-url>
    sncast --account <declarer> declare --contract-name EwpgERC3525 --url <rpc-url>
    ```

    Assegna a `STARKNET_ERC20_CLASS_HASH` e `STARKNET_ERC3525_CLASS_HASH` i class hash stampati
    (`registerwerk.chains.starknet.erc20-class-hash`, `.erc3525-class-hash`). Senza di essi il deployment
    del relativo contratto viene rifiutato.

2. **Scegli la classe dell'account.** Assegna a `STARKNET_ACCOUNT_CLASS_HASH` il class hash di una classe di
    account OpenZeppelin (argomento del costruttore: la chiave pubblica) dichiarata sulla rete. Gli
    indirizzi dei wallet dell'operatore ne derivano, quindi sceglila prima di creare i wallet: cambiarla
    dopo non sposta gli account esistenti.

3. **Crea il firmatario.** Nel portale operatore genera (o importa) un wallet `STARKNET` e impostalo come
    predefinito della chain Starknet. Su una chain Starknet può firmare solo un wallet Starknet.

4. **Finanzia e distribuisci l'account.** Invia STRK all'indirizzo del wallet, quindi usa **Deploy
    account** nella pagina del wallet
    (`POST /api/v1/admin/starknet/chains/{chainConfigId}/account/deploy`; step-up e un secondo
    approvatore). L'account paga il proprio deployment.

I class hash sono impostazioni singole, quindi un deployment del backend serve le classi di una sola rete
Starknet. Poiché i class hash dipendono solo dal contenuto della classe, gli stessi sorgenti e lo stesso
compilatore producono lo stesso hash su Sepolia e mainnet.

### Reti { #networks }

| Rete | Enum di rete | Note |
|---|---|---|
| StarkNet mainnet | `MAINNET` | Produzione — class hash obbligatorio |
| StarkNet Sepolia | `TESTNET` | Sviluppo/test |

---

## Stellar { #stellar }

Gli smart contract di Stellar girano su **Soroban**. Registerwerk vi distribuisce un proprio token
regolamentato.

### Tipo di token supportato { #supported-token-type }

| Enum del token | Descrizione |
|---|---|
| `SOROBAN_RWA` | Token RWA di OpenZeppelin Stellar Contracts, che conta unità intere (0 decimali) |

### Contratti { #stellar-contracts }

`contracts/soroban/` (Rust; soroban-sdk 28,
[OpenZeppelin Stellar Contracts](https://github.com/OpenZeppelin/stellar-contracts) 0.8.0, la versione che
determina la versione di soroban-sdk) contiene tre contratti. L'account del registro è amministratore e
gestore di tutti.

| Contratto | Ruolo |
|---|---|
| `registerwerk-rwa-token` | Emissione, distruzione, trasferimento forzato, recupero, congelamento totale e parziale degli indirizzi, pausa. Le destinazioni multiplexate vengono rifiutate, così il titolare è sempre visibile |
| `registerwerk-identity-allowlist` | Il verificatore di identità del token: l'allowlist dei titolari verificati del registro, con destinazioni di recupero nominate. Identità e KYC restano off-chain |
| `registerwerk-compliance` | Gli hook di conformità di OpenZeppelin, senza moduli |

Per compilare i contratti serve `stellar contract build` (stellar CLI).

### Preparazione per rete { #stellar-setup-per-network }

1. **Carica il codice dei contratti** una volta, con un tuo account con fondi:

    ```bash
    cd contracts/soroban && stellar contract build
    for c in registerwerk_rwa_token registerwerk_identity_allowlist registerwerk_compliance; do
      stellar contract upload --wasm target/wasm32v1-none/release/$c.wasm --source-account <uploader> --network testnet
    done
    ```

    Assegna a `STELLAR_TOKEN_WASM_HASH`, `STELLAR_ALLOWLIST_WASM_HASH` e `STELLAR_COMPLIANCE_WASM_HASH`
    (`registerwerk.chains.stellar.*-wasm-hash`) gli hash stampati.

2. **Configura Stellar RPC** per la chain (portale operatore → nodi di rete). La riga testnet predefinita
    usa `https://soroban-testnet.stellar.org`. La SDF non gestisce un RPC mainnet pubblico: la riga mainnet
    predefinita è disabilitata, con un URL segnaposto, finché non inserisci quello di un provider. Il
    backend rifiuta un nodo la cui network passphrase non corrisponde al tipo di rete della chain.

3. **Crea il firmatario:** un wallet `STELLAR` (seed Ed25519), impostato come predefinito della chain e
    finanziato con XLM (Friendbot su testnet).

### Stato { #stellar-status }

`SorobanTokenService` distribuisce un token in quattro transazioni (conformità, allowlist, token,
collegamento), attendendo ciascuna; un ledger chiuso è definitivo, quindi un deployment è confermato quando
la chiamata di deployment termina. Ogni commissione è limitata da
`registerwerk.chains.stellar.max-fee-stroops` (predefinito 50 XLM). Il poller delle transazioni legge gli
esiti con `getTransaction`.

`StellarTransferSyncService` registra, per deployment, gli eventi `transfer` (compresi trasferimenti
forzati e recuperi), `mint` e `burn` da Stellar RPC `getEvents`. Stellar RPC conserva gli eventi solo per
una finestra di conservazione di alcuni giorni: un cursore che ne esce ferma l'indexer con un errore invece
di saltare il vuoto, e un deployment indicizzato per la prima volta dopo quella finestra ha uno storico da
riconciliare da un archivio.

`StellarQuickstartIT` compila i contratti, li carica su una rete locale, distribuisce tramite il backend,
inserisce i titolari nell'allowlist, emette, trasferisce forzosamente, distrugge e indicizza. Gira in CI (e
in locale con `STELLAR_QUICKSTART_IT=true`) in container usa e getta; non è stato eseguito contro la
testnet pubblica né mainnet.

!!! note "Operazioni Stellar dal backend"
    Per il token RWA Soroban il backend inserisce e rimuove titolari dall'allowlist, emette, congela e scongela un
    indirizzo e forza un trasferimento, firmato con l'account del registro, che deve essere il manager del token.
    Un Sperrvermerk ai sensi del §16 raggiunge il token come `set_address_frozen`. Burn, pausa e modifiche di
    conformità non sono collegati: applicali on-chain con strumenti esterni e verifica il risultato.
