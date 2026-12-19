---
title: Token confidenziali (Zama fhEVM)
---

# Configurazione dei token confidenziali (Zama fhEVM) { #confidential-token-setup-zama-fhevm }

Questa guida tratta il deployment e l'amministrazione di token ERC-20/ERC-3643 confidenziali con il fhEVM
di Zama.

## Prerequisiti { #prerequisites }

1. Una chain con il fhEVM di Zama: Ethereum o Polygon, oppure le relative testnet Sepolia e Polygon Amoy.
   Nella configurazione delle chain deve essere contrassegnata come
   [compatibile con Amsterdam](../../platform/glamsterdam.md) (Sepolia lo è per impostazione predefinita).
2. `EwpgConfidentialFactory` distribuita lì (`script/DeployConfidentialFactory.s.sol`) e impostata come
   `registerwerk.contracts.confidential-factory.<chain>`.
3. Per `CONF_ERC3643`: un `IdentityRegistry` T-REX per quella chain, impostato come
   `registerwerk.contracts.confidential-identity-registry.<chain>`. Se non è impostato, il deployment
   fallisce.
4. Gli indirizzi viewer di sola decifratura dell'operatore e di un revisore, impostati come
   `registerwerk.contracts.confidential-operator-viewer.<chain>` e
   `.confidential-auditor-viewer.<chain>`. Diventano viewer di ogni token confidenziale distribuito su
   quella chain fin dal primo blocco.
5. `zama-relayer` in esecuzione (`docker compose --profile confidential up`) con la chiave privata del viewer
   dell'operatore **cifrata a busta** (vedi [sotto](#the-relayer-sidecar)), e
   `registerwerk.zama.relayer-url` del backend che punta a esso.

## Deployment { #deploying }

Il normale flusso di deployment di un asset, come per qualsiasi altro standard:

```bash
curl -X POST http://localhost:48080/api/v1/assets/{assetId}/deploy \
  -H "Authorization: Bearer $OPERATOR_JWT" \
  -d '{ "chain": "ETHEREUM", "network": "TESTNET" }'
```

Il backend instrada `CONF_ERC20`/`CONF_ERC3643` a `ConfidentialErc20Service`/
`ConfidentialErc3643Service`, che chiamano
`EwpgConfidentialFactory.deployConfidentialErc20`/`deployConfidentialErc3643`: vere transazioni Web3j che
passano come `initialViewers` gli indirizzi viewer configurati dell'operatore e del revisore.

## Azioni dell'operatore { #operator-actions }

Tutti i percorsi seguenti iniziano con `/api/v1/assets/{id}/deployments/{depId}`. «Quattro occhi» significa
step-up più un secondo approvatore la cui approvazione è vincolata alla richiesta.

| Azione | Endpoint | Note |
|---|---|---|
| Emissione confidenziale | `POST .../issuer/mint-confidential` | Il sidecar cifra l'importo; non serve alcun wallet. Quattro occhi (`ISSUER_MINT_CONFIDENTIAL`); la destinazione deve essere un titolare iscritto e sottoposto a screening, come per un'emissione ordinaria |
| Distruzione forzata (§26 Einziehung) | `POST .../admin/force-burn-confidential` | Quattro occhi (`FORCE_BURN_EWG26`). Su `CONF_ERC3643` chiama `forceConfidentialBurn`, che funziona nonostante pausa, blocco, congelamento o modulo di regole |
| Trasferimento forzato (§24), solo `CONF_ERC3643` | `POST .../admin/confidential-forced-transfer` | Quattro occhi (`FORCED_TRANSFER_EWG24`) |
| Pausa / ripresa, `CONF_ERC3643` | `POST .../admin/confidential-pause`, `-unpause` | |
| Blocca / sblocca un indirizzo, `CONF_ERC3643` | `POST .../admin/confidential-freeze`, `-unfreeze` (e i generici `/freeze`, `/unfreeze`) | Chiama `blockUser` / `unblockUser`: l'intero indirizzo, non un importo. Lo sblocco richiede quattro occhi (`UNFREEZE`) ed è rifiutato con un Sperrvermerk attivo |
| Aggiungi un viewer | `POST .../admin/confidential-add-viewer` | Quattro occhi (`CONFIDENTIAL_VIEWER_GRANT`). Vale per gli handle creati da quel momento |
| Rimuovi un viewer | `POST .../admin/confidential-remove-viewer` | Ferma solo le concessioni future; l'ACL di Zama non prevede revoca |
| Riconciliazione registro-chain | `GET /api/v1/assets/{id}/confidential-reconciliation` | Decifra il saldo di ogni titolare con la chiave viewer del sidecar e lo confronta con il registro. `REGISTRY_ADMIN` o `AUDIT` |
| Rivela con il tuo wallet | Portale operatore → asset → **Confidential Balances** | Sepolia o Polygon Amoy; un controllo incrociato indipendente rispetto alla riconciliazione senza browser |
| Divulgazione pubblica dell'offerta | `requestSupplyDisclosure()`, poi `fulfillSupplyDisclosure(requestId, cleartexts, proof)` | Chiamate on-chain, senza endpoint API. Ogni richiesta è vincolata all'handle dell'offerta al momento della richiesta; `lastDisclosedSupply` conserva il valore della richiesta evasa più recente |

Il congelamento di un **importo** cifrato (`setConfidentialFrozen`), `recoverAddress` e l'installazione di
moduli hook non hanno ancora un endpoint API; sono chiamate al contratto da parte dell'agent o
dell'amministratore del token.

Un'operazione forzata inviata viene verificata sulla ricevuta: l'handle dell'importo dell'evento
`ConfidentialTransfer` viene decifrato, perché un trasferimento non coperto dal saldo sposta zero senza
andare in revert.

## Il sidecar relayer { #the-relayer-sidecar }

`zama-relayer/` è il servizio proprio di Registerwerk attorno a `@zama-fhe/sdk`, compilato e distribuito da
questo repository. Cifra gli importi per le transazioni inviate dal backend e decifra senza browser. I
portali comunicano direttamente con il relayer di Zama e non lo usano mai.

La chiave viewer è accettata solo cifrata a busta. Genera una chiave dedicata (mai un wallet che firma
transazioni) e avvolgila una sola volta, offline:

```bash
cd zama-relayer
RELAYER_KEK_MASTER_KEY=<master-key> npm run wrap-operator-key -- <0x-private-key>
```

Imposta il risultato come `ZAMA_OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED` e la chiave master come
`ZAMA_RELAYER_KEK_MASTER_KEY`. Il valore incapsulato si descrive da sé (un'intestazione `RWK2`, AES-256-GCM con una chiave HKDF-SHA-384); un valore incapsulato da una versione precedente funziona ancora e il sidecar avvisa all'avvio finché non si incapsula di nuovo la chiave. Con un `OPERATOR_DECRYPT_PRIVATE_KEY` in chiaro il sidecar rifiuta di
avviarsi. Altre variabili: `ZAMA_CONFIG_PRESET` (`sepolia`, `mainnet`, `polygon`, `polygon-amoy` o
`custom`), `ZAMA_NETWORK_RPC_URL` (in Compose il valore predefinito è `ETH_SEPOLIA_RPC`),
`ZAMA_FHE_RELAYER_API_KEY` per un relayer ospitato con autenticazione e, nel backend,
`REGISTERWERK_ZAMA_RELAYER_URL`.

```bash
docker compose --profile confidential up
```

### Modalità produzione del relayer e revoca della chiave viewer { #relayer-production-mode-and-viewer-key-revocation }

!!! warning "Gestione della chiave di decifratura dell'operatore"
    Con `RELAYER_PRODUCTION_MODE=true` (predefinito nel chart Helm; disattivato in Compose) il sidecar
    rifiuta il provider di KEK tenuta nell'ambiente (`ENV_VAR`), perché quel segreto sta accanto alla chiave
    che protegge. I provider KMS (`RELAYER_KEK_PROVIDER=AWS_KMS|GCP_KMS|AZURE_KEY_VAULT`) sono segnaposto
    che rispondono «non configurato» finché non viene collegato un client del fornitore (decisione rinviata
    T7-05); oggi quindi la modalità produzione richiede l'eccezione esplicita, registrata come avviso,
    `RELAYER_ALLOW_ENV_KEK=true`. Richiede inoltre un `RELAYER_API_KEY` di almeno 32 byte e un
    `OPERATOR_DECRYPT_DURATION_DAYS` esplicito (da 1 a 365, il massimo del KMS; predefinito 365): la durata
    del permesso di decifratura e della coppia di chiavi di trasporto del sidecar (decisione aperta T7-07).
    Il sidecar conserva entrambi solo in memoria.

Se la chiave viewer potrebbe essere compromessa, revocala token per token:

1. `POST .../admin/confidential-remove-viewer` per quell'indirizzo su **ogni** token confidenziale in cui
   era registrato.
2. Genera una nuova chiave, registrane l'indirizzo con `confidential-add-viewer` su ogni token, avvolgila e
   ridistribuisci il sidecar.
3. La rimozione ferma solo le concessioni future: gli handle che la vecchia chiave poteva già decifrare
   restano decifrabili.

## Decifratura dei saldi nei portali { #balance-decryption-in-the-portals }

La rivelazione di un saldo e la cifratura di un importo di trasferimento avvengono **nel browser**: il
wallet collegato firma un permesso di decifratura e `@zama-fhe/sdk` comunica direttamente con il relayer di
Zama (`FheClientService`: rivelazione e trasferimento da parte dell'investitore e vista dell'emittente in
`frontend-customer`, pannello operatore e revisore in `frontend-operator`). Il backend non è coinvolto.
Funziona su Sepolia e Polygon Amoy.
