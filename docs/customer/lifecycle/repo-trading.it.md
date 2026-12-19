---
title: 5a. Negoziazione repo
description: Negoziare e gestire pronti contro termine bilaterali tramite RFQ mirate o aperte.
---

# Fase 5a — Negoziazione repo

Un **pronti contro termine (repo)** è composto da due operazioni collegate e concordate insieme: una parte vende titoli contro denaro alla data di inizio e si impegna a riacquistare titoli equivalenti per un importo fisso alla data finale. La differenza in denaro è il rendimento del repo.

Il Repo Desk di Registerwerk modella questo flusso bilaterale. È volutamente separato dal [prestito garantito da titoli](repo-lending.md), in cui il mutuatario costituisce garanzie in un pool on-chain isolato e il debito matura in continuo.

| | Repo Desk | Prestito garantito da titoli |
|---|---|---|
| Controparte | Società nominate, bilaterale | Mercato aggregato |
| Forma giuridica/economica | Vendita con riacquisto concordato | Prestito garantito |
| Prezzo | Quotazione e importo di riacquisto fissi | Tasso variabile in base all'utilizzo |
| Durata | Data di inizio e di fine | Aperta fino a rimborso o liquidazione |
| Gestione del rischio | Scarto di garanzia, richieste di margine, sostituzione | LTV, oracolo, liquidazione automatica |
| Regolamento | Entrambe le società confermano ogni gamba | Transazioni del wallet verso un contratto |

## 1. Inviare la RFQ

Aprire **Trader → Repo Desk → New RFQ** e inserire:

- se si vuole **prendere in prestito denaro** o **prestare denaro**;
- il titolo in garanzia e la quantità;
- il capitale in denaro e la valuta;
- data di inizio, data finale, tasso repo annuo indicativo e scarto di garanzia;
- regolamento DvP o FoP; e
- una scadenza della RFQ precedente la data di inizio.

Usare una **RFQ mirata** per un gruppo di dealer selezionato: solo quelle società possono vederla e quotarla. Usare una **RFQ aperta** (broadcast) per la ricerca del prezzo tra tutti i trader idonei.

!!! warning "La diffusione generale non è anonima"
    Le società idonee vedono il richiedente e le condizioni richieste. Le quotazioni sono private, la RFQ no. Per esigenze di finanziamento sensibili usare la distribuzione mirata.

## 2. Confrontare le quotazioni private

Ogni dealer invitato può mantenere una quotazione attiva e sostituirla fino alla scadenza. Una sostituzione è una **nuova versione della quotazione**: la versione precedente diventa `SUPERSEDED` e non può più essere accettata. I dealer non vedono le condizioni dei concorrenti. Il richiedente vede insieme importo, tasso annuo, scarto, validità e messaggio, così da confrontare l'intero pacchetto economico e non solo il tasso.

Accettare una quotazione rifiuta le alternative e fissa un'operazione. La richiesta di accettazione riporta il `termsHash` mostrato dal server per quella versione; se nel frattempo la quotazione è stata sostituita o modificata, l'accettazione viene rifiutata (409) e occorre rivedere le condizioni attuali. Le condizioni accettate sono memorizzate sull'operazione e non cambiano più. Il sistema calcola:

```text
repurchase amount = cash principal + round(cash principal × annual rate × term days / (basis × 100))
```

(Importo di riacquisto = capitale + rendimento arrotondato di capitale × tasso annuo × giorni di durata / (base × 100).) La base di calcolo dei giorni è 360 (ACT/360) per impostazione predefinita e 365 per le valute che usano convenzionalmente ACT/365 (per esempio GBP); interessi e importi sono arrotondati all'unità minore della valuta.

L'interfaccia esprime il tasso annuo in percentuale: 3,25 significa 3,25%, non 0,0325%.

## 3. Regolare le gambe di apertura

```mermaid
sequenceDiagram
    participant L as Prestatore di denaro
    participant D as Repo Desk
    participant B as Prenditore di denaro
    L->>B: Capitale in denaro
    B->>D: Conferma denaro ricevuto + riferimento
    B->>L: Titoli in garanzia
    L->>D: Conferma garanzia ricevuta + riferimento
    D-->>L: Operazione OPEN
    D-->>B: Operazione OPEN
```

La piattaforma non deduce la ricezione da un riferimento di transazione digitato. Ogni **destinatario** conferma la gamba che ha ricevuto. L'operazione diventa `OPEN` solo dopo entrambe le conferme. Il DvP resta il metodo preferito perché riduce il rischio sul capitale; scegliere il FoP è un'eccezione operativa esplicita, non una scorciatoia.

## 4. Gestire la durata

- Ogni gamba ha un **pagatore**, che la dichiara inviata (con un riferimento), e un **destinatario**, che la conferma o la contesta.
- Il prestatore di denaro può emettere una **richiesta di margine** sostenuta da un riferimento di valutazione e da un importo; l'importo non può superare la carenza implicata da quella valutazione, e il prenditore ha almeno il termine di rientro configurato (24 ore per impostazione predefinita). Il prenditore dichiara consegnata l'integrazione; **solo la conferma del prestatore chiude la richiesta**.
- Il prenditore può chiedere la **sostituzione della garanzia** (una richiesta separata). Se il prestatore approva, devono essere confermate entrambe le gambe (prestatore: sostituto ricevuto; prenditore: originale restituito) prima che la garanzia cambi. La sostituzione è impossibile su operazioni chiuse, inadempiute o contestate, e il titolo sostitutivo deve superare gli stessi controlli di scadenza e di possesso.
- **L'inadempimento è un processo in due fasi.** Il creditore di un'obbligazione scaduta notifica un *avviso di inadempimento*; dopo il periodo di tolleranza (24 ore per impostazione predefinita) l'inadempimento può essere dichiarato, ma solo se l'obbligazione è ancora inadempiuta e la controparte non ha dichiarato di averla eseguita. Se il prenditore ha pagato e il prestatore ha confermato ma non ha mai restituito la garanzia, è il *prenditore* a poter dichiarare l'inadempimento (la parte inadempiente è allora il prestatore). Il prestatore non può dichiarare inadempiente un prenditore che ha pagato.
- Ciascuna parte può aprire una **contestazione**; l'operazione si blocca (niente inadempimento, chiusura, richiesta di margine o sostituzione) finché l'operatore non registra un esito su una base giuridica con un secondo approvatore. L'operatore non decide il merito. Le parti possono aggiungere note probatorie in qualsiasi momento.
- Ogni azione viene aggiunta al ciclo di vita condiviso con società, ora, importo o riferimento e nota.

### Idoneità, possessi e garanzie

- Entrambe le società devono aver **aderito** al Repo Desk (amministratore della società), essere un cliente professionale o una controparte qualificata e superare il controllo KYC/screening. La directory elenca solo le società aderenti e iscritte (solo nome e LEI); il selettore delle garanzie mostra solo i titoli che si detengono effettivamente.
- Richieste di margine, avvisi e dichiarazioni di inadempimento proteggono un'esposizione esistente, perciò al creditore viene opposto un rifiuto solo in caso di **blocco assoluto**: la società non è attiva o ha un esito di screening sanzioni irrisolto. Un KYC scaduto o un Sperrvermerk su un wallet non disarma il prestatore: l'azione procede, l'operazione è contrassegnata (`PARTY_FLAGGED`) e il gestore del registro riceve un compito. Le nuove esposizioni, le sostituzioni e la loro approvazione mantengono il controllo completo.
- Il prenditore di denaro deve detenere a registro le unità in garanzia e queste non devono essere gravate: unità vincolate in un altro repo aperto, oppure offerte o riservate sul mercato secondario, non possono essere vincolate di nuovo, e le unità vincolate non possono essere offerte né vendute. Si tratta di un vincolo interno; non viene scritta alcuna annotazione a registro (Sperrvermerk).
- Il repo deve terminare **prima** della scadenza (o del richiamo o rimborso in corso) della garanzia, e l'attività in garanzia non può essere rimborsata finché un repo aperto la utilizza. Le operazioni societarie sulla garanzia durante la durata sono annotate sull'operazione e comunicate a entrambe le parti; l'eventuale pagamento compensativo è regolato dalle parti secondo il loro accordo.
- Entrambe le società hanno bisogno di un **LEI** valido. Ogni operazione riceve un UTI ed espone i campi SFTR che Registerwerk detiene (`GET /api/v1/repo-desk/trades/{id}/sftr-fields`). Registerwerk non effettua segnalazioni SFTR; le parti restano responsabili. Il regolamento è bilaterale e autoconfermato: non esiste un meccanismo atomico di consegna contro pagamento.

Questi controlli registrano il flusso. Non sostituiscono l'accordo quadro tra le parti, l'elenco delle garanzie idonee, l'agente di valutazione, l'accordo di custodia, la procedura di contestazione né il parere applicabile sulla compensazione per close-out.

## 5. Chiudere

Alla data finale una delle parti avvia il regolamento di chiusura. Il prestatore di denaro conferma la ricezione dell'importo di riacquisto fisso; il prenditore conferma la restituzione della garanzia. Solo entrambe le conferme chiudono l'operazione.

!!! info "Cosa dimostra la demo"
    La demo dimostra la riservatezza delle RFQ, il calcolo della durata, le transizioni di stato e una registrazione operativa condivisa. Non pretende l'opponibilità giuridica, la definitività del regolamento su circuiti esterni, il trattamento contabile, il riconoscimento ai fini del capitale regolamentare né una compensazione per close-out opponibile.

[Fase 5b: Prestito garantito da titoli :octicons-arrow-right-24:](repo-lending.md){ .md-button .md-button--primary }
