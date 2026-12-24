---
title: Pista di controllo
description: Pista di controllo a catena hash a prova di manomissione — schema, verifica dell'integrità e gestione delle partizioni.
---

# Pista di controllo { #audit-log }

I percorsi applicativi sottoposti a controllo emettono un `AuditEvent`; la copertura non è ancora stata dimostrata per ogni mutazione di stato.
La tabella `audit_event` è di sola aggiunta, concatenata con hash e partizionata PostgreSQL per mese. Questi sono
solo controlli tecnici: completezza, conservazione, monitoraggio operativo e adeguatezza legale ai sensi di
eWpG, GwG, DORA o GDPR richiedono prove separate e revisione esterna.

---

## Schema { #schema }

Le colonne rilevanti (fanno fede le migrazioni in `backend/src/main/resources/db/migration/`):

```sql
CREATE TABLE audit_event (
    id                UUID,
    event_type        VARCHAR,
    subject_type      VARCHAR,
    subject_id        UUID,
    actor_id          UUID,         -- NULL for system-initiated events
    actor_role        VARCHAR,
    payload           JSONB,
    occurred_at       TIMESTAMPTZ,  -- event time, captured at publish
    sequence_no       BIGINT,       -- from audit_event_seq, reserved under the chain-tip lock
    prev_hash         BYTEA,
    entry_hash        BYTEA,        -- SHA-384 from canon_version 3 (SHA-256 before)
    entry_sig         BYTEA,        -- hybrid Ed25519 + ML-DSA-65 from canon_version 3 (Ed25519 before)
    reverses_event_id UUID,
    correlation_id    UUID,
    canon_version     SMALLINT,     -- which envelope and algorithms the row uses
    recorded_at       TIMESTAMPTZ   -- insert time
) PARTITION BY RANGE (occurred_at);
```

---

## Catena hash { #hash-chain }

Ogni riga porta:

- `prev_hash`: l'`entry_hash` della riga immediatamente precedente (per `sequence_no`)
- `entry_hash`: `SHA-384(prev_hash ‖ canonical_json(row) ‖ sequence_no)`

Il primo evento della catena non ha `prev_hash`.

```mermaid
graph LR
    E1["seq=1<br/>prev_hash=null<br/>entry_hash=H1"] --> E2["seq=2<br/>prev_hash=H1<br/>entry_hash=H2"]
    E2 --> E3["seq=3<br/>prev_hash=H2<br/>entry_hash=H3"]
    E3 --> En["seq=n<br/>prev_hash=H(n-1)<br/>entry_hash=Hn"]
```

**Rilevamento delle manomissioni:** se una riga viene modificata, il suo `entry_hash` non corrisponde più
all'hash ricalcolato. Il verificatore segnala il primo numero di sequenza interrotto.

### Versioni delle righe e algoritmi { #row-versions-and-algorithms }

| `canon_version` | Copre | Hash | Firma |
|---|---|---|---|
| 1 | tipo di evento, soggetto, payload | SHA-256 | Ed25519 |
| 2 | inoltre attore, ruolo, ora dell'evento, correlazione, collegamento di rettifica e versione | SHA-256 | Ed25519 |
| 3 | come la versione 2 | SHA-384 | ibrida Ed25519 + ML-DSA-65 (entrambe devono essere valide) |
| 4 | come la versione 3 | SHA-384 | contenitore `RWS2`: una parte per algoritmo, ciascuna con l'identificativo della chiave; guidato dalla policy |

Le nuove righe sono di versione 4. Quelle precedenti continuano a essere verificate con i propri algoritmi.
Quando esiste una riga di versione 3, **nessuna riga più vecchia può seguirla**. Senza questa regola,
qualcuno in grado di falsificare il solo Ed25519 (un futuro computer quantistico) potrebbe riscrivere la
storia come righe «vecchie». Tutte le istanze del backend vanno quindi aggiornate insieme: un'istanza vecchia
che scrive righe di versione 2 accanto a quelle nuove interrompe la verifica.

Una firma ibrida è memorizzata come `RWH1 ‖ Ed25519 (64 byte) ‖ ML-DSA-65 (3309 byte)`, circa 3,4 kB per
riga.


Una firma di versione 4 è un contenitore `RWS2`: nomina lo scopo e, per ogni parte, l'algoritmo e l'**identificativo della chiave**, così le chiavi di firma possono essere sostituite a metà catena senza rompere le righe precedenti (vedi [Crypto-agilità](crypto-agility.md#the-audit-trail-on-the-module)). Una riga di versione 4 con una firma di altro formato è una rottura della verifica. Gli ancoraggi usano lo stesso contenitore.

### Chiavi di firma { #signing-keys }

Imposta `registerwerk.audit.signing.provider`:

| Provider | Chiavi | Uso |
|---|---|---|
| `AWS_KMS` | una chiave `ECC_NIST_EDWARDS25519` e una `ML_DSA_65` (`…aws-kms.ed25519-key-id`, `…ml-dsa-key-id`) | produzione |
| `GCP_KMS` | una versione di chiave `EC_SIGN_ED25519` e una `PQ_SIGN_ML_DSA_65` (`…gcp-kms.key-version`, `…ml-dsa-key-version`) | produzione |
| `ENV_VAR` | entrambe derivate da `…signing.seed` | solo sviluppo e test; rifiutato in modalità di produzione |

Azure Key Vault non offre nessuno dei due algoritmi; un'installazione Azure può usare chiavi in AWS o GCP. La
verifica avviene nel backend con le chiavi pubbliche, senza chiamare il KMS. Vedi
[Crittografia post-quantistica](post-quantum.md).

---

## Applicazione di sola aggiunta { #append-only-enforcement }

Il trigger PostgreSQL su `audit_event` solleva un'eccezione su qualsiasi `UPDATE` o `DELETE`:

```sql
CREATE TRIGGER audit_event_no_update_delete
BEFORE UPDATE OR DELETE ON audit_event
FOR EACH ROW EXECUTE FUNCTION raise_immutable_exception();
```

Anche il superutente del database non può modificare i record senza prima disabilitare questo trigger, che a sua volta richiede una procedura break-glass e genera una voce di registro `pg_audit`.

---

## Ancoraggio giornaliero { #daily-anchor }

Ogni notte `AuditAnchorService` firma la punta della catena, `H(sequence_no ‖ entry_hash)` con la funzione
di hash della riga ancorata, e la salva nella tabella immutabile `audit_chain_anchor`. Con
`registerwerk.audit.anchor-sink=s3` l'ancora viene scritta anche in un bucket S3 con Object Lock, così un
aggressore con accesso al database non può riscrivere lo storico delle ancore. Il verificatore confronta ogni
ancora con la catena, quindi la rimozione di righe successive a un'ancora viene rilevata.

---

## Rinnovo delle prove { #evidence-renewal }

Le firme non restano affidabili per sempre: un algoritmo può essere rotto, una chiave può trapelare. Un rinnovo delle
prove (alla maniera di un «evidence record» della RFC 4998) mantiene valide le prove più vecchie:

- `AuditEvidenceRenewalService` calcola su **tutte le ancore, il rinnovo precedente e la punta della catena** un albero
  di Merkle (struttura RFC 6962, hash secondo la policy `audit-hash`), ne firma la radice sotto la policy `audit-anchor`
  (RWS2, con gli algoritmi che la policy produce *ora*) e, con un’autorità di marcatura temporale
  (`registerwerk.docsig.tsa-url`), fa marcare temporalmente la dichiarazione e la firma (RFC 3161). Il record va nella
  tabella immutabile `audit_evidence_renewal`.
- Parte dal controllo giornaliero delle 00:25 quando l’ultimo rinnovo è più vecchio di
  `registerwerk.audit.evidence-renewal.interval` (`P30D`), e **subito** quando la policy firma le ancore con un’altra
  suite o calcola gli hash con un altro algoritmo rispetto all’ultimo rinnovo. `POST /api/v1/audit/evidence-renewals`
  (`REGISTRY_ADMIN`) rinnova su richiesta; `GET /api/v1/audit/evidence-renewals` elenca i rinnovi con dichiarazione
  firmata, firma e marca temporale, così un revisore può archiviarli e controllare il token con
  `openssl ts -verify -data <timestampedData> -in <token> -CAfile <tsa-ca>`.
- Si rinnova solo una catena che supera la verifica, così non si garantisce mai qualcosa che non reggeva; serve un
  fornitore di firma.
- **Verifica.** L’albero di ogni rinnovo viene ricalcolato dalle ancore, dalla riga della catena alla sua punta e dal
  rinnovo precedente; un’ancora o un rinnovo riscritti, o una marca temporale su altri dati, sono una rottura. Il rinnovo
  più recente la cui firma conta ancora *sostiene* la catena fino alla sua punta: una firma di riga o di ancora che si
  verifica ma non conta più (algoritmo dichiarato `BROKEN`, chiave segnata come compromessa dopo il rinnovo) resta una
  prova. Tutto ciò che segue quella punta deve contare per sé.
- **L’ordine conta.** Rinnovare *prima* di dichiarare rotto un algoritmo
  ([playbook](../operator/security/algorithm-break-playbook.md)); un rinnovo fatto dopo la fuga di una chiave vincola
  quanto il detentore della chiave può avere già scritto.
- **Limiti.** Un rinnovo firma e marca di nuovo; non ricalcola gli hash delle righe. L’hash della catena (SHA-384,
  SHA-256 per le righe precedenti alla versione ibrida) resta il legame di ogni riga con la punta, per cui un hash di
  catena indebolito richiederebbe un rinnovo sulle righe stesse. I rinnovi non vengono pubblicati nel bucket S3 delle
  ancore; la marca temporale è la loro prova esterna, e l’elenco è ciò che va archiviato.

## Tipi di eventi { #event-types }

| Tipo evento | Trigger |
|---|---|
| `ASSET_CREATED` / `ASSET_DEPLOYED` / `ASSET_STATUS_CHANGED` | Ciclo di vita dell'asset |
| `KYC_SUBMITTED` / `KYC_APPROVED` / `KYC_REJECTED` / `KYC_EXPIRED` | Flusso di lavoro KYC |
| `HOLDER_BLOCK_CREATED` / `HOLDER_BLOCK_LIFTED` / `HOLDER_BLOCK_EXPIRY_REVIEW` | Sperrvermerk |
| `SCREENING_RUN_COMPLETED` / `SCREENING_HIT_ACCEPTED` | Screening sanzioni |
| `FORCE_TRANSFER` / `FORCE_BURN` / `FORCE_APPROVE` | Operazioni token privilegiate |
| `TOTP_ENROLLED` / `TOTP_RESET` / `DUAL_CONTROL_APPROVED` / `DUAL_CONTROL_BOOTSTRAP_USED` / `APPROVAL_REQUEST_CREATED` / `_APPROVED` / `_CLAIMED` | Autenticazione avanzata |
| `ADMIN_IMPERSONATION_STARTED` / `ADMIN_IMPERSONATION_HANDOFF_EXCHANGED` / `ADMIN_IMPERSONATION_ENDED` | Modalità supporto (impersonation) |
| `ICT_INCIDENT_CREATED` / `ICT_INCIDENT_RESOLVED` | Incidenti DORA |
| `REGREPORT_SUBMITTED` | Archiviazione MiFIR / DAC8 |
| `NATURAL_PERSON_REDACTED` | GDPR cancellazione |
| `AUDIT_ANCHOR` | Ancoraggio hash giornaliero |

---

## Gestione delle partizioni { #partition-management }

`audit_event` è suddiviso in intervalli da `occurred_at` (partizioni mensili):

- Partizione attiva: `audit_event_YYYY_MM` per il mese corrente
- Un lavoro `@Scheduled(cron = "0 0 1 1 * *")` crea i successivi 6 mesi di partizioni in anticipo
- `audit_event_default` rileva tutti gli eventi che non rientrano in una partizione definita (non dovrebbe mai verificarsi se il lavoro viene eseguito correttamente)

!!! warning "Scadenza partizione"
    Lo schema iniziale viene fornito con partizioni per 3 mesi. Il processo di creazione della partizione pianificata deve essere eseguito prima della scadenza dell'ultima partizione, altrimenti gli eventi rientreranno in `audit_event_default` (che attiva automaticamente un incidente DORA `MEDIUM`).

---

## Verifica della catena di controllo { #verifying-the-audit-chain }

```
GET  /api/v1/audit/chain/status    # ultimo risultato registrato (job notturno o esecuzione precedente)
POST /api/v1/audit/chain/verify    # eseguire subito una verifica completa
```

Entrambi richiedono `REGISTRY_ADMIN` o `AUDIT`. La risposta:

```json
{
  "valid": true,
  "rowsChecked": 1847293,
  "firstBrokenSequenceNo": null,
  "checkedAt": "2026-05-22T03:00:00Z",
  "reason": null,
  "status": "VALID",
  "verificationId": "6d1f..."
}
```

Se `valid` è `false` (`status` `BROKEN`), `firstBrokenSequenceNo` è il `sequence_no` della prima voce in cui la catena si interrompe e `reason` ne indica il motivo. L'esito viene persistito e alimenta l'indicatore di salute, il gauge `registerwerk_audit_chain_valid` (`1` valida, `0` interrotta, `-1` nessuna esecuzione registrata) e gli alert `AuditChainBroken`, `AuditChainUnverified` e `AuditChainVerificationStale`.

### Riconoscere un esito BROKEN

Un esito interrotto mantiene `/actuator/health` su **DOWN** (la readiness non è influenzata) finché non sono vere **entrambe** le condizioni: un'esecuzione **successiva** è valida, **e** l'esecuzione interrotta è stata riconosciuta:

```
POST /api/v1/audit/verification/{verificationId}/ack?note=<testo libero>
```

Il riconoscimento è riservato a `REGISTRY_ADMIN` e richiede autenticazione rafforzata **e un secondo approvatore** (motivo `AUDIT_CHAIN_VERIFICATION_ACK`); la pagina del registro di audit del portale operatore ha un pulsante apposito. Si può riconoscere solo una verifica interrotta, e una sola volta. Dopo un ripristino da backup, esegui `POST /api/v1/audit/chain/verify`, indaga su ogni risultato BROKEN e riconoscilo perché l'indicatore di salute possa tornare a UP.

---

## Modello di integrità (canonicalizzazione, ancore, ripetizione) { #integrity-model }

- **Versione canonica.** Ogni riga porta `canon_version` (vedi la tabella sopra). Dalla versione 2 l'involucro copre `eventType`, soggetto, payload, **id e ruolo dell'attore, ora dell'evento (`occurred_at`, microsecondi dall'epoca), id di correlazione e collegamento di rettifica**: modificarne uno qualsiasi interrompe la catena. Una versione sconosciuta fa fallire la verifica.
- **Forma del contenuto.** Viene memorizzato esattamente ciò che è stato sottoposto ad hash: i record diventano oggetti e **i decimali sono memorizzati come stringhe** (`"1500.000000000000000000"`), così ogni cifra sopravvive alla colonna `jsonb` e a qualsiasi parser. I numeri interi restano numeri.
- **Ora dell'evento.** `occurred_at` viene acquisita in modo sincrono alla pubblicazione dell'evento, non alla scrittura asincrona; `recorded_at` è l'ora di inserimento. Le azioni eseguite da un operatore che agisce per conto di un cliente (impersonificazione) sono registrate con il ruolo `REGISTRY_ADMIN_IMPERSONATING` e un oggetto `_imp` sottoposto a hash (sessione, operatore, entità, modalità).
- **La verifica** rileva: una prima riga che non è l'origine della catena (testa troncata, partizione eliminata), un'ultima riga diversa da `audit_chain_tip`, righe rimosse dopo un'ancora giornaliera firmata (`audit_chain_anchor`, pubblicata facoltativamente tramite un `AuditAnchorSink` esterno) e una `entry_sig` mancante dalla soglia di firma in poi (primo numero di sequenza firmato, scrivibile una sola volta). Attivare la firma in seguito non firma retroattivamente le righe precedenti.
- **Esportazione probatoria.** `/audit/events/export[/signed]` è ordinata per `sequence_no` e inizia con un blocco `# key=value` (`firstSeq`, `lastSeq`, `rowCount`, `truncated`, `nextAfterSeq`, `tipSeq`, `tipEntryHash`); le righe includono `prevHash` ed `entryHash`. La variante firmata contiene al massimo 10.000 righe (`X-Export-Truncated`); per continuare usa `afterSeq`. La firma è descritta più sotto.
- **Le scritture fallite** vengono ritentate ogni minuto (pubblicazioni più vecchie di due minuti) e, dopo `registerwerk.audit.max-attempts` (20) tentativi, spostate in `audit_event_dead_letter`. Impostate allarmi su `registerwerk_audit_oldest_incomplete_seconds` e `registerwerk_audit_dead_letter_count`.
- **Proprietà della tabella.** `REVOKE UPDATE, DELETE, TRUNCATE` e i trigger WORM non vincolano il proprietario della tabella, quindi il login di runtime non deve possedere `audit_event`. Usa login separati: il migratore/proprietario (`DB_USER`, passato a Flyway come `SPRING_FLYWAY_USER`) e il login di runtime `registerwerk_app` (`DB_APP_USER`), che non detiene UPDATE, DELETE o TRUNCATE sulle tabelle di audit né CREATE sullo schema. In modalità produzione il controllo all'avvio fallisce quando il login di runtime possiede la tabella o detiene ancora quei privilegi, o quando i due login coincidono; `registerwerk.audit.allow-owner-runtime-role=true` è un riconoscimento esplicito del rischio transitorio solo per il caso del proprietario. La modalità produzione richiede anche un provider della chiave di firma.
- **Ancora esterna.** Le ancore giornaliere possono essere pubblicate in un bucket S3 con Object Lock (`registerwerk.audit.anchor-sink=s3`, `none` per impostazione predefinita), così che chi ha accesso al database non possa riscrivere lo storico delle ancore; le pubblicazioni fallite vengono ritentate ogni ora e conteggiate (`registerwerk_audit_anchor_sink_failures_total`).

### Esportazioni firmate e come verificarle { #signed-exports-and-how-to-verify-them }

Un'esportazione firmata (`exportFormat=registerwerk-audit-export/4`) termina con un blocco finale:

```
# digest-sha384=<SHA-384 of every byte before this line>
# signature-rws2=<base64>
```

La firma è un contenitore `RWS2` sul digest, creato per lo scopo `audit-export`: per impostazione predefinita una parte Ed25519 e una ML-DSA-65, ciascuna con l'identificativo della chiave che l'ha generata; tutte devono essere valide. Il digest e gli identificativi delle chiavi (`X-Export-Signature-Keys`) sono ripetuti negli header di risposta; la firma stessa è troppo grande per un header. Verifica offline con Node 24 o successivo e l'elenco di chiavi ottenuto in modo indipendente con `GET /api/v1/public/crypto/keys`:

```bash
node scripts/verify-audit-export.mjs audit-export-signed.csv keys.json
# treat an algorithm as broken, whatever the key states say
node scripts/verify-audit-export.mjs audit-export-signed.csv keys.json --broken ed25519
# older exports: format 3 with GET /api/v1/audit/signing-key, format 2 with the header value
node scripts/verify-audit-export.mjs old-export.csv signing-key.json --ed25519-signature <hex>
```

Il risultato è `VERIFIED`; `VERIFIED (degraded)` quando una parte non conta più (la sua chiave è stata contrassegnata come compromessa o si passa `--broken`) ma le altre reggono la fiducia; oppure un errore con codice di uscita 1: `NOT_EVIDENCE` (tutte le parti sono valide ma ne contano troppo poche; `--min-pq` stabilisce quante resistenti ai quanti si richiedono, 1 per impostazione predefinita) o `INVALID`. Le esportazioni di formato 3 e 2 continuano a essere verificate; il blocco finale di un'esportazione di formato 4 non può essere sostituito con quello vecchio, perché la riga del formato fa parte del contenuto firmato.
