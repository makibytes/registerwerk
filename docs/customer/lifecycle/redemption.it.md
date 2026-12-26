---
title: 6. Operazioni societarie e rimborso
description: Cedole, date di registrazione, prospetti dei proventi — e come uno strumento viene infine rimborsato e distrutto.
---

# Fase 6 — Operazioni societarie e rimborso

*Passano cinque anni. Due volte l'anno Nordwind paga gli interessi. Poi il prestito finisce.*

Un'**operazione societaria** è tutto ciò che l'emittente fa e che riguarda i titolari in quanto titolari. Pagare una cedola. Pagare un dividendo. Frazionare i titoli. Convertirli. Rimborsare il capitale. Il termine è antico e un po' fuorviante — nulla di tutto questo richiede che una società faccia qualcosa di insolito. È semplicemente la categoria degli *eventi che il registro deve riflettere*.

---

## Il problema che ogni operazione societaria deve risolvere

L'obbligazione cambia di mano continuamente. Le cedole si pagano due volte l'anno. Quindi:

**Chi viene pagato?**

La risposta non può essere «chi la detiene quando arriva il pagamento»: è impossibile saperlo in anticipo e renderebbe caotica la negoziazione. I mercati risolvono la cosa con tre date, e vale la pena impararle una volta per tutte, perché ogni operazione societaria su ogni mercato le usa.

| Data | Che cosa significa |
|---|---|
| **Data di annuncio** | L'emittente dichiara l'operazione. Non succede ancora nulla. |
| **Data di registrazione** | Si fotografa il registro. **Chi è titolare in quell'istante viene pagato** — a prescindere da ciò che accade dopo. |
| **Data di stacco** | Da qui il titolo si negozia *senza* il pagamento in arrivo. Chi compra dopo non ne ha diritto. |
| **Data di pagamento** | Il denaro si muove davvero. |

!!! example "La terza cedola di Nordwind"

    | | |
    |---|---|
    | Annunciata | 1° maggio |
    | Data di stacco | 12 giugno |
    | **Data di registrazione** | **15 giugno** |
    | Data di pagamento | 30 giugno |

    Un investitore che il 15 giugno detiene 100 titoli riceve 2.250 € il 30 giugno — 100.000 € nominali × 4,5 % ÷ 2.

    Se vende il 20 giugno, incassa **comunque** il pagamento: era titolare alla data di registrazione. L'acquirente lo sa — ed è per questo che alla data di stacco il prezzo scende all'incirca dell'importo della cedola. Nulla è andato perduto; il diritto è semplicemente rimasto al venditore.

??? note "Per gli specialisti: la fotografia è una tabella vera"

    L'istantanea alla data di registrazione viene materializzata come una riga per titolare, e cattura il titolare, l'indirizzo del wallet, il nominale detenuto in quell'istante e il diritto calcolato.

    Due motivi per memorizzarla anziché ricalcolarla. Primo, il diritto deve essere riproducibile anche anni dopo, e un ricalcolo a partire da un registro mutevole non lo sarebbe. Secondo, l'identificativo dell'investitore è denormalizzato su ogni riga, così che «reddito complessivo di questo investitore nell'anno fiscale N» sia rispondibile senza un join tra moduli — esattamente la query di cui ha bisogno una certificazione fiscale.

---

## Il ciclo di vita di un'operazione societaria

```mermaid
stateDiagram-v2
    direction LR
    [*] --> PROPOSED: proposta dall'emittente
    [*] --> ANNOUNCED: creata dal sistema
    PROPOSED --> ANNOUNCED: l'operatore approva
    PROPOSED --> REJECTED: l'operatore respinge
    ANNOUNCED --> RECORD_DATE_SET
    RECORD_DATE_SET --> COMPUTED: istantanea acquisita
    COMPUTED --> AWAITING_SETTLEMENT: emittente attesta + operatore conferma
    AWAITING_SETTLEMENT --> SETTLED: pagata
    SETTLED --> CLOSED
    ANNOUNCED --> CANCELLED
    RECORD_DATE_SET --> CANCELLED
    COMPUTED --> CANCELLED
```

Le cedole e, alla fine, il rimborso vengono **creati dal sistema** — generati automaticamente dal piano dei pagamenti o dalla data di scadenza, anziché essere affidati alla memoria di una persona, e partono da `ANNOUNCED`. I dividendi, i frazionamenti e i rimborsi anticipati sono **proposti dall'emittente**: l'emittente presenta un'operazione che parte da `PROPOSED`, e questa entra a far parte del registro (`ANNOUNCED`) solo dopo che un operatore l'ha esaminata e approvata — oppure viene scartata definitivamente (`REJECTED`) in caso contrario.

Il passaggio `COMPUTED` → `AWAITING_SETTLEMENT` richiede il via libera di **due parti separate**, comunque sia stata creata l'operazione: l'emittente attesta che l'obbligazione sottostante è realmente pronta — il denaro per una cedola o un dividendo, il meccanismo per un frazionamento o un rimborso anticipato — e poi un operatore conferma il lato registro/on-chain. L'errore catastrofico più comune nell'amministrazione di strumenti finanziari è pagare l'elenco sbagliato, e il fatto che debbano dare il via libera due organizzazioni, non due colleghi della stessa, rende molto più difficile che ciò accada inosservato. L'attestazione dell'emittente è un'azione autenticata normale; solo la conferma dell'operatore richiede [autenticazione rafforzata](../../compliance/step-up-mfa.md). Se l'emittente non attesta mai, un operatore può scavalcare il requisito — questo viene registrato come eccezione distinta e permanentemente visibile, mai indistinguibile da un'attestazione genuina.

### I tipi che Registerwerk modella

Solo un sottoinsieme può essere effettivamente creato oggi — il resto è modellato (ha un posto nel ciclo di vita e nel meccanismo di regolamento) ma non ha ancora un percorso di creazione.

**Supportati oggi**

| | Creata da |
|---|---|
| `COUPON`, `INTEREST_PAYMENT` | Il sistema, dal piano dei pagamenti. |
| `REDEMPTION` | Il sistema, alla data di scadenza. |
| `DIVIDEND` | Proposta dell'emittente, esaminata dall'operatore. |
| `SPLIT` | Proposta dell'emittente, esaminata dall'operatore. Si regola tramite constatazione manuale dell'operatore — nessuno standard di token supportato dispone di una primitiva di frazionamento on-chain. |
| `CALL` | Proposta dell'emittente, esaminata dall'operatore. Rimborso anticipato da parte dell'emittente, ove le condizioni lo consentano. |
| `PARTIAL_REDEMPTION` | Proposta dell'operatore, approvata da un secondo amministratore del registro. Rimborsa una parte del nominale ([rimborso parziale](#partial-redemption)). |

**Modellati, non ancora supportati**

| | |
|---|---|
| `REVERSE_SPLIT` | Ridurre il numero di titoli senza cambiare il valore complessivo. |
| `CONVERSION` | Trasformare lo strumento in un altro. |
| `CAPITAL_CALL` | Richiamare versamenti aggiuntivi ai titolari. |

### Rimborso parziale { #partial-redemption }

L'emittente rimborsa una parte del capitale e il resto rimane in essere. Il registro lo propone tra le operazioni societarie dell'attività, con una data di pagamento e un importo per unità, e un secondo amministratore del registro lo approva. Da lì segue gli stessi passi di ogni pagamento: record date, diritti calcolati, attestazione dell'emittente, conferma dell'operatore.

Una volta regolato, il nominale di un'unità è più basso. Nessuna unità viene distrutta e l'obbligazione resta attiva. La cedola pagata in quel giorno è ancora calcolata sul vecchio nominale; le cedole successive, il rimborso a scadenza, un rimborso anticipato e l'estratto del registro usano il nominale ancora dovuto per unità.

- La data di pagamento è una data cedola anteriore alla scadenza, così nessun periodo di interesse viene spezzato. Un'obbligazione senza cedole non può essere rimborsata parzialmente.
- L'importo è inferiore al nominale ancora dovuto per unità, e non deve esserci un altro rimborso aperto.
- Viene rifiutato finché ci sono ordini di sottoscrizione aperti. Fino al regolamento non si accettano nuovi ordini, e le cedole successive e il rimborso a scadenza attendono.
- Le obbligazioni Canton sono escluse: il loro strumento sul ledger fissa il valore nominale.

---

## Prospetto dei proventi (non è una certificazione fiscale) { #tax-certificates }

Per i titolari tedeschi i proventi di uno strumento sono imponibili. Registerwerk fornisce ogni anno un **Ertragsübersicht** (prospetto dei proventi) con quanto pagato al titolare in un dato anno, ma **non è una Steuerbescheinigung** ai sensi del § 45a EStG.

Viene prodotto a partire dalle righe delle operazioni societarie regolate: per ciascun investitore, i diritti a cedola, interessi e dividendi dell'anno solare, raggruppati **per valuta** (importi in valute diverse non vengono mai sommati). I rimborsi di capitale (rimborso, richiamo, rimborso parziale) e i richiami di versamenti **non sono proventi** e sono esclusi; le plusvalenze da cessione o rimborso non vengono determinate, perché il registro non conserva i costi di acquisto.

!!! warning "Attesta ciò che è stato pagato, non ciò che è dovuto"
    Il prospetto è una registrazione fattuale delle distribuzioni lorde provenienti da questo registro. Non è consulenza fiscale, non tiene conto di redditi percepiti altrove e non calcola l'imposta di nessuno. **Registerwerk non trattiene Kapitalertragsteuer né Solidaritätszuschlag**: le cedole sono pagate al lordo e il prospetto lo indica (trattenuto: 0,00). Se il gestore del registro operi come agente pagatore che trattiene e certifica è una decisione di fondo ancora aperta; fino ad allora titolari ed emittenti restano responsabili di ritenuta e dichiarazione.

---

## Il rimborso — la fine

Alla scadenza il prestito finisce. Nordwind rimborsa 1.000 € per titolo a chi li detiene alla data di registrazione, e i titoli cessano di esistere.

Meccanicamente si tratta di un'operazione societaria di tipo `REDEMPTION`, generata automaticamente all'arrivo della data di scadenza, esattamente come le cedole. La differenza sta in ciò che accade dopo:

1. Viene acquisita l'istantanea alla data di registrazione.
2. Il diritto di ciascun titolare è il suo nominale al valore nominale.
3. L'emittente attesta, un operatore conferma, e il pagamento viene regolato.
4. I token vengono **distrutti** — eliminati on-chain, l'offerta torna a zero.
5. L'asset passa a `REDEEMED`.

```mermaid
stateDiagram-v2
    direction LR
    ISSUED --> REDEEMED: rimborsare
    SUSPENDED --> REDEEMED: rimborsare
    REDEEMED --> [*]
```

`REDEEMED` è terminale. Non esiste alcuna transizione per uscirne — niente riattivazione, niente riemissione. Uno strumento rimborsato è chiuso, e il registro ne conserva permanentemente la storia completa.

!!! danger "La distruzione è irreversibile, ed è sorvegliata"
    Distruggere token è un'operazione tagliente quanto crearli. Una distruzione coattiva ai sensi del §26 eWpG richiede [autenticazione rafforzata](../../compliance/step-up-mfa.md), viene annotata nel registro di controllo con la persona che l'ha eseguita e, in alcune configurazioni, richiede i quattro occhi.

    Nota che cosa il rimborso *non* fa: non cancella nulla. Le righe dei titolari vengono soft-deleted, mai rimosse, perché un'iscrizione a registro ai sensi del §16 eWpG che sparisse non potrebbe soddisfare gli obblighi di conservazione e di inalterabilità. Tutto resta interrogabile — è semplicemente contrassegnato come chiuso.

### Quando il rimborso non avviene

La data di pagamento passa e nulla viene regolato. La piattaforma non parla subito di default: il pagamento appare prima come **pagamento in sospeso** (scaduto) durante il periodo di tolleranza — per impostazione predefinita 30 giorni per gli interessi e 7 giorni per il capitale. Solo se resta non regolato dopo, la cedola è segnalata come **mancata** e l'obbligazione in **default**. Se il pagamento viene regolato in qualsiasi momento, la segnalazione viene cancellata e l'obbligazione è marcata come rimborsata (o la cedola come pagata).

Registerwerk alza la mano. Non può far valere un credito — quello spetta al rappresentante degli obbligazionisti, ai titolari e ai tribunali.

---

## Tutta la storia in sei righe

1. **Progettazione** — Nordwind descrive un'obbligazione; l'operatore la approva.
2. **Emissione** — viene distribuito un contratto, ammessi gli investitori, coniati 50.000 titoli.
3. **Detenzione** — gli investitori detengono; il registro è la fonte di verità, la chain è verificabile.
4. **Negoziazione** — i titoli cambiano di mano; le regole di conformità tengono a ogni trasferimento.
5. **Finanziamento** — un titolare dà in garanzia titoli e ci prende a prestito sopra.
6. **Rimborso** — cedole pagate, capitale rimborsato, token distrutti, registro chiuso.

Ogni passaggio è attribuibile a una persona con nome e cognome in un [registro a prova di manomissione](../../platform/audit-log.md). Ogni restrizione è imposta dal codice anziché da una policy. E in nessun momento qualcuno ha dovuto tenere in mano un certificato.

---

## Dove andare adesso

<div class="grid cards" markdown>

-   **Fare il lavoro**

    ---

    [Investitore](../workspaces/investor.md) · [Negoziatore](../workspaces/trader.md) · [Emittente](../workspaces/issuer.md) · [Revisore](../workspaces/auditor.md)

-   **Approfondire**

    ---

    [Standard di token](../../token-standards/index.md) · [Quadri normativi](../../legal/index.md) · [Componenti di conformità](../../compliance/index.md)

-   **Ancora domande**

    ---

    [Domande e risposte](../faq.md) · [Glossario](../glossary.md)

</div>
