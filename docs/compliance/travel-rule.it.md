---
title: Travel Rule (TFR)
description: Implementazione IVMS-101 della Travel Rule per trasferimenti di cripto-attività tra VASP.
---

# Travel Rule (TFR / IVMS-101) { #travel-rule-tfr-ivms-101 }

!!! warning "EXTERNAL_REVIEW_REQUIRED"
    Questa pagina registra le mappature dei controlli previste e il comportamento corrente del repository. Non è prova
    che l'operatore o la transazione rientrino nell'ambito, che tutti i dati richiesti siano raccolti o scambiati,
    o che un trasferimento sia conforme alle attuali regole TFR/Travel Rule. L'ambito, le soglie, le controparti, le eccezioni, la protezione dei dati e le prove del protocollo richiedono un'attuale revisione esterna.

Il **Regolamento sul trasferimento di fondi (TFR)** — Regolamento (UE) 2023/1113 — si applica integralmente dal 30 dicembre 2024. Richiede che le informazioni su ordinante e beneficiario (strutturate secondo lo standard **IVMS-101**) accompagnino **ogni** trasferimento di cripto-attività tra Crypto-Asset Service Provider (CASP), **indipendentemente dall'importo**. A differenza dei bonifici in valuta fiat, il TFR non prevede **alcuna soglia de minimis** per i trasferimenti da CASP a CASP: lo confermano le linee guida EBA sulla Travel Rule (EBA/GL/2024/11). La cifra di 1.000 euro nel TFR riguarda solo i trasferimenti da/verso **indirizzi self-hosted**: al di sopra di essa, l'Art. 14(5) richiede che il CASP di origine verifichi che l'indirizzo self-hosted sia di proprietà o sotto il controllo del proprio cliente.

---

## Cosa attiva la Travel Rule { #what-triggers-the-travel-rule }

Viene valutato ogni trasferimento di cripto-attività in uscita. Gli obblighi differiscono in base al tipo di controparte:

1. **Il wallet di destinazione appartiene a un CASP/VASP noto** (tramite ricerca nella directory) → è necessario trasmettere le informazioni complete IVMS-101 su ordinante/beneficiario, **a qualsiasi importo**.
2. **La destinazione è un indirizzo self-hosted** → le informazioni sull'ordinante vengono raccolte e conservate localmente; sopra i 1.000 € il CASP di origine deve inoltre verificare la titolarità/il controllo dell'indirizzo (Art. 14(5) TFR).
3. I trasferimenti tra due wallet della stessa persona giuridica presso lo stesso CASP non rientrano nell'obbligo di trasmissione da CASP a CASP, ma vengono comunque registrati.

Registerwerk verifica queste condizioni in `TravelRuleService.evaluate()` prima di eseguire qualsiasi operazione di `forceTransfer` o di minting esterno.

---

## IVMS-101 struttura dati { #ivms-101-data-structure }

IVMS-101 (InterVASP Messaging Standard) definisce un formato strutturato per le informazioni sull'originatore e sul beneficiario. Il record `Ivms101` di Registerwerk in `travelrule/api/` è mappato ai campi della raccomandazione 16 FATF:

```java
public record Ivms101(
    Person originator,       // IVMS101 Person: name, geographicAddress, nationalIdentification
    Person beneficiary,      // IVMS101 Person: name, geographicAddress, nationalIdentification
    String originatorVasp,   // LEI or BIC of the originating VASP
    String beneficiaryVasp,  // LEI or BIC of the beneficiary VASP
    BigDecimal amount,
    String currency,
    String transferRef       // Unique transfer reference
) {}
```

Il record `Person` include il nome della persona fisica o giuridica, l'indirizzo e uno o più identificativi nazionali (numero di passaporto, LEI, codice fiscale).

---

## Flusso di trasferimento { #transfer-flow }

```mermaid
sequenceDiagram
    participant Operator
    participant TravelRuleService
    participant VaspDirectory
    participant TravelRuleProtocolPort
    participant BeneficiaryVASP

    Operator->>TravelRuleService: forceTransfer(assetId, from, to, amount)
    TravelRuleService->>VaspDirectory: lookupVasp(toWalletAddress)
    VaspDirectory-->>TravelRuleService: VaspInfo (LEI, endpoint) or null
    alt Wallet belongs to known VASP
        TravelRuleService->>TravelRuleService: Build Ivms101 payload
        TravelRuleService->>TravelRuleProtocolPort: send(Ivms101)
        TravelRuleProtocolPort->>BeneficiaryVASP: IVMS-101 message
        BeneficiaryVASP-->>TravelRuleProtocolPort: ACK
        TravelRuleService->>TravelRuleService: Persist TravelRuleMessage (SENT)
    else Self-hosted address
        TravelRuleService->>TravelRuleService: Log exemption reason
    end
    TravelRuleService->>Blockchain: Execute on-chain transfer
```

---

## Adattatore di protocollo collegabile { #pluggable-protocol-adapter }

Diversi VASP utilizzano diversi protocolli Travel Rule (TRP, Sygna Bridge, Notabene, OpenVASP). Registerwerk utilizza una porta (`TravelRuleProtocolPort`) con un'implementazione no-op predefinita (`NoopTravelRuleAdapter`) e uno slot per adattatore collegabile:

```java
public interface TravelRuleProtocolPort {
    void send(Ivms101 payload, String beneficiaryVaspEndpoint);
    TravelRuleMessage.Status getStatus(String transferRef);
}
```

Per abilitare un protocollo reale in produzione, implementare `TravelRuleProtocolPort` e registrarlo come Spring bean. `NoopTravelRuleAdapter` verrà automaticamente sostituito da qualsiasi bean concreto nel contesto dell'applicazione.

---

## Messaggi Travel Rule in entrata { #inbound-travel-rule-messages }

Registerwerk riceve anche messaggi Travel Rule da altri VASP quando trasferiscono token ai wallet gestiti da Registerwerk. L'endpoint della posta in arrivo:

```
POST /api/v1/public/travel-rule/inbox
```

Ogni VASP peer è registrato da un `REGISTRY_ADMIN` (`POST /api/v1/compliance/travel-rule/peers`, step-up e secondo approvatore) e riceve una propria chiave HMAC, mostrata una sola volta. Una richiesta è accettata solo se valgono tutte le condizioni seguenti:

- `X-Vasp-Id`, `X-Registerwerk-Timestamp` (secondi epoch, entro 5 minuti) e `X-Registerwerk-Peer-Signature` si verificano con la chiave di quel peer registrato, e la firma non è già stata usata (cache anti-replay). La firma è `v1=<hex>`, l'HMAC-SHA256 esadecimale su `timestamp|vaspId|sha256(body)` (un valore esadecimale da solo vale ancora come `v1`). Un altro MAC che la politica crittografica accetta per `travel-rule-mac` è indicato con l'identificativo dell'algoritmo (`hmac-sha384=<hex>`); si possono inviare più voci separate da virgole, ne basta una valida e una voce con schema sconosciuto viene ignorata, così un peer può inviarle entrambe mentre passa dall'una all'altra. Un algoritmo dichiarato `BROKEN` non verifica mai;
- registrare di nuovo un peer **ne sostituisce la chiave**; la chiave precedente continua a verificare per `registerwerk.travel-rule.key-rotation-overlap-seconds` (24 ore predefinite), così il peer può passare senza interruzioni, e la risposta indica fino a quando (`previousKeyValidUntil`). Inviare `"immediate": true` (nel portale operatore: **Stop the previous key at once**) per chiudere subito la sovrapposizione (sospetta fuga); disattivare il peer scarta anche la chiave precedente;
- `originatingVasp.vaspId` nel payload coincide con il peer autenticato;
- il mittente non è bloccato né revocato nel registro CASP (una consegna rifiutata è archiviata come `REJECTED_CASP` e sottoposta ad audit).

Al ricevimento:

1. Vengono convalidati i numeri di conto e il riferimento del trasferimento; il corpo è limitato a 256 KiB.
2. Il messaggio è archiviato sotto il **peer autenticato** con l'hash del payload e `transferDetails`. Una nuova consegna dello stesso payload è idempotente; un payload diverso con lo stesso riferimento viene archiviato a sua volta, entrambe le righe ricevono lo stato `CONFLICT` e un evento di audit: un peer non può più sopprimere il messaggio di un altro rivendicando prima il riferimento.
3. I messaggi incompleti (mancano nome, indirizzo o identificazione di ordinante/beneficiario, TFR art. 16, par. 1) ricevono lo stato `INCOMPLETE`. Un job in background collega ogni messaggio al `token_transfer` indicizzato (`matched_transfer_id`). `GET /api/v1/compliance/travel-rule/open` elenca tutto ciò che richiede un operatore.

!!! warning "Chiave condivisa"
    La vecchia chiave condivisa `X-Travel-Rule-Api-Key` è obsoleta: funziona solo con `registerwerk.travel-rule.legacy-shared-key=true` fuori dalla modalità di produzione, e `X-Vasp-Id` allora **non** è autenticato. Registerwerk non blocca i token accreditati; stabilire se il CASP ricevente di riferimento sia l'operatore o il custode del titolare è una questione giuridica aperta (parcheggiata T6-08).

---

## VASP directory { #vasp-directory }

L'interfaccia `VaspDirectoryPort` supporta il rilevamento VASP collegabile:

- **TRP Directory** (stub predefinito) — il registro globale VASP gestito dal consorzio Travel Rule Protocol
- **Shyft Trust** — directory VASP alternativa
- Override locale: gli operatori possono registrare le mappature VASP conosciute nel portale di amministrazione

Le ricerche VASP vengono memorizzate nella cache per 30 secondi utilizzando la configurazione della cache Caffeine esistente.

---

## Matrice degli obblighi { #obligations-matrix }

| Scenario | Importo | Azione |
|---|---|---|
| Trasferimento da CASP a CASP | **Qualsiasi importo** | È richiesta la trasmissione completa IVMS-101 — nessuna soglia de minimis (TFR Art. 14–16) |
| Wallet CASP verso self-hosted | ≤ 1.000 € | Raccogliere e conservare le informazioni sull'ordinante (`UNHOSTED_RECORDED`) |
| Wallet CASP verso self-hosted | > 1.000 € | Bloccare l'esecuzione finché non è verificata la titolarità/il controllo dell'indirizzo (Art. 14(5)) — `UNHOSTED_VERIFY_REQUIRED` |
| Autocustodia della stessa entità | Qualsiasi importo | Al di fuori dell'obbligo di trasmissione da CASP a CASP — registrato |
| Controparte CASP ma nessun adattatore di protocollo configurato | Qualsiasi importo | **Il trasferimento è rifiutato (fail closed)** — eseguirlo senza le informazioni richieste violerebbe l'Art. 14 |

Attualmente nessun chiamante fornisce una valutazione in EUR: un valore sconosciuto è trattato come superiore a 1.000 € (fail closed; fonte di valutazione parcheggiata T6-06), quindi è una prova di controllo del wallet (vedi sotto) a rilasciare un trasferimento verso un wallet self-hosted registrato di un titolare. La valutazione serve **solo** da trigger dell'art. 14, par. 5, mai per omettere il messaggio CASP-a-CASP.


---

## Controllo dell'autorizzazione della controparte MiCA { #mica-counterparty-authorization-check }

Il periodo transitorio MiCA a livello di UE termina il **1 luglio 2026** (Dichiarazione ESMA, 17 aprile 2026) — nessuno Stato membro può estendere la tutela oltre questa data. Da quel momento in poi, fornire servizi di cripto-asset nell'UE senza l'autorizzazione di CASP costituisce una violazione del diritto dell'UE e i trasferimenti a tali controparti non devono essere eseguiti.

Registerwerk lo applica attraverso il **Registro di autorizzazione CASP** (`/api/v1/compliance/casp-register`, UI dell'operatore in *Compliance → CASP Register*). I responsabili della conformità rispecchiano lo stato del registro ESMA / NCA di ciascuna controparte Travel Rule:

| Stato della controparte | Prima del 1° luglio 2026 | Dal 1° luglio 2026 |
|---|---|---|
| `AUTHORIZED` | Consentito (bloccato se `validUntil` è superato) | Consentito (bloccato se `validUntil` è superato) |
| `TRANSITIONAL` | Consentito | **Bloccato** — nessuna tutela |
| `NOT_AUTHORIZED` / `REVOKED` | **Bloccato** | **Bloccato** |
| Nessuna voce di registro | Consentito con avvertimento | **Bloccato** (fail closed); i VASP non UE richiedono una voce esaminata `THIRD_COUNTRY_REVIEWED` |

I tentativi bloccati vengono registrati in `travel_rule_message` con lo stato `BLOCKED_MICA` prima che il trasferimento venga rifiutato, quindi l'audit trail mostra il tentativo di trasferimento e il motivo normativo. La data limite è configurabile tramite `registerwerk.travel-rule.mica-enforcement-date`.


## Arricchimento dell'identità IVMS-101 { #ivms-101-identity-enrichment }

I payload in uscita vengono arricchiti a partire dal registro dei titolari dell'asset: il wallet dell'ordinante viene risolto al titolare registrato (`asset_holder` → `legal_entity`) e il record IVMS-101 riporta il nome legale (`LEGL`), il LEI come identificazione nazionale `LEIX` ove presente, il numero di entità come identificazione del cliente e il paese di residenza — ai sensi dell'Art. 14(1) TFR, il solo indirizzo del wallet non soddisfa i requisiti informativi. Il lato beneficiario viene arricchito solo per i trasferimenti interni al registro; per i beneficiari esterni è il CASP controparte a detenere l'identità.

## Importazione massiva del registro CASP { #bulk-import-of-the-casp-register }

`POST /api/v1/compliance/casp-register/import` (UI operatore: *Compliance → CASP Register → Import CSV*) accetta un CSV con le colonne canoniche `legal_name`, `vasp_did` (o `lei`, da cui viene sintetizzato `lei:<LEI>`), `status` e, facoltativamente, `home_member_state`, `authorization_id`, `valid_from`, `valid_until`, `notes`. La mappatura dello stato tollera l'ortografia britannica di ESMA ("Authorised") e mappa "Withdrawn" su `REVOKED`. L'importazione è best-effort per riga: le righe valide vengono upsertate usando `vaspDid` come chiave, gli errori vengono segnalati riga per riga.


## Consegna, prove e controlli del registro { #delivery-proofs-register-controls }

!!! note "La consegna in uscita viene attesa"
    Per un beneficiario CASP la riga `PENDING_SEND` viene prima confermata, il messaggio inviato e atteso (`registerwerk.travel-rule.send-timeout-seconds`, predefinito 15); solo un `SENT` confermato consente di inviare il trasferimento forzato on-chain. Un errore o un timeout memorizza `FAILED`, rifiuta l'operazione, che può semplicemente essere ripetuta; non esiste alcuna deroga (parcheggiato T6-06). Le righe rimaste oltre 5 minuti in `PENDING_SEND` sono marcate `FAILED` da uno sweeper con allarme. Lo stesso gate si applica ai trasferimenti forzati ERC-20/721/1155 e ERC-3643.

Il messaggio contiene il VASP proprio dell'operatore (`registerwerk.travel-rule.own-vasp.did`/`lei`/`legal-name`, obbligatorio in produzione), il VASP beneficiario risolto dalla directory (si usa il suo endpoint: solo https, nessun indirizzo privato, `trp.allowed-hosts` opzionale) e `transferDetails` (quantità e simbolo del token, contratto, data di esecuzione). Se mancano dati obbligatori di ordinante o beneficiario, il trasferimento si ferma con lo stato `INCOMPLETE_IVMS` e non viene inviato nulla.

**Prove di controllo del wallet (art. 14, par. 5).** Un trasferimento verso un wallet self-hosted di un titolare è rilasciato quando esiste una prova valida per quella coppia esatta (entità giuridica, wallet): una challenge con messaggio firmato (`POST /api/v1/compliance/travel-rule/wallet-proofs/challenges`, poi `/{id}/signature`) oppure un'attestazione dell'operatore con nota di evidenza obbligatoria (step-up e secondo approvatore). Il messaggio è registrato come `UNHOSTED_VERIFIED` con l'id della prova. Senza prova il trasferimento resta bloccato e l'errore indica l'endpoint. L'esenzione interna al registro (`registerwerk.travel-rule.register-internal-exempt`) è disattivata per impostazione predefinita perché è una posizione giuridica (parcheggiato T6-06).

**Registro CASP.** La ricerca avviene per DID, poi LEI, poi per denominazione univoca. Modifiche, cancellazioni e importazioni richiedono step-up e secondo approvatore; rimuovere uno stato `NOT_AUTHORIZED`/`REVOKED` o cancellare tale riga richiede un `REGISTRY_ADMIN` come approvatore. L'importazione CSV avviene in due passaggi: `POST /casp-register/import/preview` restituisce la differenza e un `diffDigest`, `POST /casp-register/import?diffDigest=...` la conferma. Una voce `THIRD_COUNTRY_REVIEWED` richiede revisore, secondo approvatore e una scadenza.

!!! warning "Presupposti giuridici"
    L'applicabilità del TFR ai titoli crittografici eWpG, l'esenzione dei trasferimenti disposti dal tribunale o interni al registro, la fonte di valutazione in EUR e il trattamento dei VASP non UE sono decisioni parcheggiate (T6-06, T6-07). Il comportamento descritto è la soluzione provvisoria prudente, non una valutazione giuridica.
