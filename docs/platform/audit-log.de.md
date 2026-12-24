---
title: Audit-Log
description: Manipulationssicher nachweisbares Audit-Log mit Hash-Kette – Schema, Integritätsprüfung und Partitionsverwaltung.
---

# Audit-Log { #audit-log }

Geprüfte Anwendungspfade geben ein `AuditEvent` aus; die Abdeckung ist noch nicht für jede
Zustandsmutation nachgewiesen. Die Tabelle `audit_event` ist append-only, Hash-verkettet und
PostgreSQL-seitig monatlich partitioniert. Das sind ausschließlich technische Kontrollen:
Vollständigkeit, Aufbewahrung, Betriebsüberwachung und rechtliche Angemessenheit nach eWpG, GwG,
DORA oder DSGVO erfordern gesonderte Nachweise und eine externe Prüfung.

---

## Schema { #schema }

Die maßgeblichen Spalten (verbindlich sind die Migrationen in `backend/src/main/resources/db/migration/`):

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

## Hash-Kette { #hash-chain }

Jede Zeile trägt:

- `prev_hash` — den `entry_hash` der unmittelbar vorangehenden Zeile (nach `sequence_no`)
- `entry_hash` — `SHA-384(prev_hash ‖ canonical_json(row) ‖ sequence_no)`

Das erste Ereignis der Kette hat keinen `prev_hash`.

```mermaid
graph LR
    E1["seq=1<br/>prev_hash=null<br/>entry_hash=H1"] --> E2["seq=2<br/>prev_hash=H1<br/>entry_hash=H2"]
    E2 --> E3["seq=3<br/>prev_hash=H2<br/>entry_hash=H3"]
    E3 --> En["seq=n<br/>prev_hash=H(n-1)<br/>entry_hash=Hn"]
```

**Manipulationserkennung:** Wird eine Zeile verändert, stimmt ihr `entry_hash` nicht mehr mit dem neu
berechneten Hash überein. Die Prüfung meldet die erste gebrochene Sequenznummer.

### Zeilenversionen und Algorithmen { #row-versions-and-algorithms }

| `canon_version` | Umfasst | Hash | Signatur |
|---|---|---|---|
| 1 | Ereignistyp, Subjekt, Payload | SHA-256 | Ed25519 |
| 2 | zusätzlich Akteur, Rolle, Ereigniszeit, Korrelation, Korrekturverweis und die Version | SHA-256 | Ed25519 |
| 3 | wie Version 2 | SHA-384 | hybrid Ed25519 + ML-DSA-65 (beide müssen gültig sein) |
| 4 | wie Version 3 | SHA-384 | `RWS2`-Verbund: ein Teil je Algorithmus, jeweils mit Schlüsselkennung; richtliniengesteuert |

Neue Zeilen haben Version 4. Ältere Zeilen werden weiterhin mit ihren eigenen Algorithmen geprüft. Sobald
eine Zeile der Version 3 existiert, **darf keine ältere Zeile mehr folgen**. Ohne diese Regel könnte
jemand, der allein Ed25519 fälschen kann (ein künftiger Quantencomputer), die Historie als „alte“ Zeilen
neu schreiben. Deshalb müssen alle Backend-Instanzen gemeinsam aktualisiert werden: Eine alte Instanz, die
Zeilen der Version 2 neben neue schreibt, bricht die Prüfung.

Eine hybride Signatur wird als `RWH1 ‖ Ed25519 (64 Bytes) ‖ ML-DSA-65 (3309 Bytes)` gespeichert, rund
3,4 kB je Zeile.


Eine Signatur der Version 4 ist ein `RWS2`-Container: Er nennt den Zweck sowie je Teil Algorithmus und **Schlüsselkennung**, sodass die Signierschlüssel mitten in der Kette ersetzt werden können, ohne ältere Zeilen zu brechen (siehe [Krypto-Agilität](crypto-agility.md#the-audit-trail-on-the-module)). Eine Zeile der Version 4 mit anderer Signatur ist ein Prüfbruch. Anker nutzen denselben Container.

### Signaturschlüssel { #signing-keys }

Setzen Sie `registerwerk.audit.signing.provider`:

| Provider | Schlüssel | Verwendung |
|---|---|---|
| `AWS_KMS` | je ein Schlüssel `ECC_NIST_EDWARDS25519` und `ML_DSA_65` (`…aws-kms.ed25519-key-id`, `…ml-dsa-key-id`) | Produktion |
| `GCP_KMS` | je eine Schlüsselversion `EC_SIGN_ED25519` und `PQ_SIGN_ML_DSA_65` (`…gcp-kms.key-version`, `…ml-dsa-key-version`) | Produktion |
| `ENV_VAR` | beide aus `…signing.seed` abgeleitet | nur Entwicklung und Tests; im Produktionsmodus abgelehnt |

Azure Key Vault bietet keinen der beiden Algorithmen; eine Azure-Installation kann Schlüssel in AWS oder
GCP verwenden. Die Prüfung läuft im Backend gegen die öffentlichen Schlüssel, ohne den KMS aufzurufen.
Siehe [Post-Quanten-Kryptografie](post-quantum.md).

---

## Append-only-Durchsetzung { #append-only-enforcement }

Ein PostgreSQL-Trigger auf `audit_event` löst bei jedem `UPDATE` oder `DELETE` eine Exception aus:

```sql
CREATE TRIGGER audit_event_no_update_delete
BEFORE UPDATE OR DELETE ON audit_event
FOR EACH ROW EXECUTE FUNCTION raise_immutable_exception();
```

Selbst der Datenbank-Superuser kann Datensätze nicht ändern, ohne diesen Trigger zuvor zu
deaktivieren – was seinerseits eine Break-Glass-Prozedur erfordert und einen `pg_audit`-Log-Eintrag
erzeugt.

---

## Täglicher Anker { #daily-anchor }

Jede Nacht signiert `AuditAnchorService` die Spitze der Kette, `H(sequence_no ‖ entry_hash)` mit der
Hashfunktion der verankerten Zeile, und speichert das Ergebnis in der unveränderlichen Tabelle
`audit_chain_anchor`. Mit `registerwerk.audit.anchor-sink=s3` wird der Anker zusätzlich in einen S3-Bucket
mit Object Lock geschrieben, sodass ein Angreifer mit Datenbankzugriff die Ankerhistorie nicht umschreiben
kann. Die Prüfung gleicht jeden Anker mit der Kette ab, sodass das Entfernen von Zeilen nach einem Anker
erkannt wird.

---

## Erneuerung der Nachweise { #evidence-renewal }

Signaturen bleiben nicht für immer vertrauenswürdig: Ein Algorithmus kann gebrochen werden, ein Schlüssel kann
abfließen. Eine Nachweiserneuerung (nach Art eines Evidence Record gemäß RFC 4998) hält die älteren Nachweise aufrecht:

- `AuditEvidenceRenewalService` hasht **jeden Anker, die vorherige Erneuerung und die Spitze der Kette** in einen
  Merkle-Baum (Aufbau nach RFC 6962, Hash aus der Richtlinie `audit-hash`), signiert dessen Wurzel unter der Richtlinie
  `audit-anchor` (RWS2, mit den Algorithmen, die die Richtlinie *jetzt* erzeugt) und lässt Erklärung und Signatur, sofern
  ein Zeitstempeldienst eingerichtet ist (`registerwerk.docsig.tsa-url`), mit einem Zeitstempel versehen (RFC 3161). Der
  Datensatz geht in die unveränderliche Tabelle `audit_evidence_renewal`.
- Sie läuft aus der täglichen Prüfung um 00:25 Uhr, wenn die letzte Erneuerung älter als
  `registerwerk.audit.evidence-renewal.interval` (`P30D`) ist, und **sofort**, wenn die Richtlinie Anker mit einer
  anderen Suite signiert oder mit einem anderen Algorithmus hasht als bei der letzten Erneuerung.
  `POST /api/v1/audit/evidence-renewals` (`REGISTRY_ADMIN`) erneuert auf Anforderung;
  `GET /api/v1/audit/evidence-renewals` listet die Erneuerungen mit signierter Erklärung, Signatur und Zeitstempel, sodass
  eine Prüferin oder ein Prüfer sie archivieren und das Token mit
  `openssl ts -verify -data <timestampedData> -in <token> -CAfile <tsa-ca>` prüfen kann.
- Eine Erneuerung entsteht nur für eine Kette, die sich prüfen lässt; sie bürgt also nie für etwas, das nicht gehalten
  hat. Sie braucht einen Signaturanbieter.
- **Prüfung.** Der Baum jeder Erneuerung wird aus den Ankern, der Kettenzeile an ihrer Spitze und der vorherigen
  Erneuerung neu berechnet; ein umgeschriebener Anker oder Datensatz oder ein Zeitstempel über andere Daten ist ein
  Bruch. Die neueste Erneuerung, deren eigene Signatur noch zählt, *trägt* die Kette bis zu ihrer Spitze: Eine Zeilen-
  oder Ankersignatur darin, die sich prüfen lässt, aber nicht mehr zählt (Algorithmus für `BROKEN` erklärt, Schlüssel
  nach der Erneuerung als kompromittiert markiert), bleibt Nachweis. Alles nach dieser Spitze muss für sich selbst zählen.
- **Die Reihenfolge zählt.** Erneuern Sie, *bevor* Sie einen Algorithmus für gebrochen erklären
  ([Playbook](../operator/security/algorithm-break-playbook.md)); eine Erneuerung nach einem Schlüsselabfluss bindet,
  was der Inhaber des Schlüssels bereits geschrieben haben kann.
- **Grenzen.** Eine Erneuerung signiert und stempelt neu; sie hasht die Zeilen nicht neu. Der Hash der Kette (SHA-384,
  SHA-256 für Zeilen vor der hybriden Version) bleibt die Bindung jeder Zeile an die Spitze, sodass ein geschwächter
  Ketten-Hash eine Erneuerung über die Zeilen selbst erfordern würde. Erneuerungen werden nicht in den S3-Bucket der
  Anker veröffentlicht; der Zeitstempel ist ihr Nachweis von außen, und die Liste ist das, was zu archivieren ist.

## Ereignistypen { #event-types }

| Ereignistyp | Auslöser |
|---|---|
| `ASSET_CREATED` / `ASSET_DEPLOYED` / `ASSET_STATUS_CHANGED` | Asset-Lebenszyklus |
| `KYC_SUBMITTED` / `KYC_APPROVED` / `KYC_REJECTED` / `KYC_EXPIRED` | KYC-Workflow |
| `HOLDER_BLOCK_CREATED` / `HOLDER_BLOCK_LIFTED` / `HOLDER_BLOCK_EXPIRY_REVIEW` | Sperrvermerk |
| `SCREENING_RUN_COMPLETED` / `SCREENING_HIT_ACCEPTED` | Sanktionsprüfung |
| `FORCE_TRANSFER` / `FORCE_BURN` / `FORCE_APPROVE` | Privilegierte Token-Operationen |
| `TOTP_ENROLLED` / `TOTP_RESET` / `DUAL_CONTROL_APPROVED` / `DUAL_CONTROL_BOOTSTRAP_USED` / `APPROVAL_REQUEST_CREATED` / `_APPROVED` / `_CLAIMED` | Step-up-Authentifizierung |
| `ADMIN_IMPERSONATION_STARTED` / `ADMIN_IMPERSONATION_HANDOFF_EXCHANGED` / `ADMIN_IMPERSONATION_ENDED` | Admin-Impersonation |
| `ICT_INCIDENT_CREATED` / `ICT_INCIDENT_RESOLVED` | DORA-Vorfälle |
| `REGREPORT_SUBMITTED` | MiFIR-/DAC8-Meldung |
| `NATURAL_PERSON_REDACTED` | DSGVO-Löschung |
| `AUDIT_ANCHOR` | Täglicher Hash-Anker |

---

## Partitionsverwaltung { #partition-management }

`audit_event` ist nach `occurred_at` bereichspartitioniert (monatliche Partitionen):

- Aktive Partition: `audit_event_YYYY_MM` für den laufenden Monat
- Ein `@Scheduled(cron = "0 0 1 1 * *")`-Job legt die Partitionen der nächsten 6 Monate im Voraus an
- `audit_event_default` fängt Ereignisse auf, die außerhalb einer definierten Partition liegen (sollte
  bei korrekt laufendem Job nie vorkommen)

!!! warning "Partitionsablauf"
    Das ursprüngliche Schema wird mit Partitionen für 3 Monate ausgeliefert. Der geplante Job zur
    Partitionserstellung muss laufen, bevor die letzte Partition abläuft – sonst fallen Ereignisse in
    `audit_event_default` (was automatisch einen DORA-`MEDIUM`-Vorfall auslöst).

---

## Prüfung der Audit-Kette { #verifying-the-audit-chain }

```
GET  /api/v1/audit/chain/status    # zuletzt erfasstes Ergebnis (Nachtlauf oder früherer Lauf)
POST /api/v1/audit/chain/verify    # jetzt eine vollständige Prüfung ausführen
```

Beide erfordern `REGISTRY_ADMIN` oder `AUDIT`. Die Antwort:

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

Ist `valid` gleich `false` (`status` `BROKEN`), nennt `firstBrokenSequenceNo` die `sequence_no` des ersten Eintrags, an dem die Kette bricht, und `reason` den Grund. Das Ergebnis wird gespeichert und speist den Health-Indikator, die Kennzahl `registerwerk_audit_chain_valid` (`1` gültig, `0` gebrochen, `-1` kein Lauf erfasst) und die Alarme `AuditChainBroken`, `AuditChainUnverified` und `AuditChainVerificationStale`.

### Ein BROKEN-Ergebnis quittieren

Ein gebrochenes Ergebnis hält `/actuator/health` auf **DOWN** (die Readiness bleibt unberührt), bis **beides** zutrifft: Ein **späterer** Lauf ist gültig, **und** der gebrochene Lauf wurde quittiert:

```
POST /api/v1/audit/verification/{verificationId}/ack?note=<Freitext>
```

Die Quittierung ist nur `REGISTRY_ADMIN` vorbehalten und erfordert Step-up **und einen zweiten Genehmiger** (Grund `AUDIT_CHAIN_VERIFICATION_ACK`); die Audit-Log-Seite des Betreiberportals hat dafür eine Schaltfläche. Quittiert werden kann nur eine gebrochene Prüfung, und nur einmal. Führen Sie nach einer Wiederherstellung aus der Sicherung `POST /api/v1/audit/chain/verify` aus, untersuchen Sie jedes BROKEN-Ergebnis und quittieren Sie es, damit der Health-Indikator wieder auf UP gehen kann.

---

## Integritätsmodell (Kanonisierung, Anker, Wiederholung) { #integrity-model }

- **Kanonische Version.** Jede Zeile trägt `canon_version` (siehe die Tabelle oben). Ab Version 2 umfasst die Hülle `eventType`, Subjekt, Payload, **Akteur-ID, Akteursrolle, Ereigniszeit (`occurred_at`, Epoche in Mikrosekunden), Korrelations-ID und den Korrekturverweis**; wer eines davon ändert, bricht die Kette. Eine unbekannte Version lässt die Prüfung fehlschlagen.
- **Form der Nutzdaten.** Gespeichert wird genau die Form, die gehasht wurde: Records werden zu Objekten und **Dezimalzahlen werden als Zeichenketten gespeichert** (`"1500.000000000000000000"`), damit jede Stelle die `jsonb`-Spalte und jeden Parser übersteht. Ganze Zahlen bleiben Zahlen.
- **Ereigniszeit.** `occurred_at` wird synchron bei der Veröffentlichung des Ereignisses erfasst, nicht beim asynchronen Schreiben; `recorded_at` ist der Einfügezeitpunkt. Handlungen, die ein Operator im Namen eines Kunden ausführt (Impersonation), werden mit der Rolle `REGISTRY_ADMIN_IMPERSONATING` und einem gehashten `_imp`-Objekt (Sitzung, Operator, Entität, Modus) festgehalten.
- **Die Prüfung** erkennt: eine erste Zeile, die nicht der Anfang der Kette ist (abgeschnittener Kopf, entfernte Partition), eine letzte Zeile, die von `audit_chain_tip` abweicht, nach einem signierten Tagesanker (`audit_chain_anchor`, optional über eine externe `AuditAnchorSink` veröffentlicht) entfernte Zeilen sowie eine fehlende `entry_sig` ab der Signatur-Wasserlinie (erste signierte Sequenznummer, nur einmal beschreibbar). Eine später aktivierte Signierung signiert frühere Zeilen nicht nachträglich.
- **Nachweis-Export.** `/audit/events/export[/signed]` ist nach `sequence_no` sortiert und beginnt mit einem `# key=value`-Block (`firstSeq`, `lastSeq`, `rowCount`, `truncated`, `nextAfterSeq`, `tipSeq`, `tipEntryHash`); die Zeilen enthalten `prevHash` und `entryHash`. Die signierte Variante umfasst höchstens 10.000 Zeilen (`X-Export-Truncated`); mit `afterSeq` setzen Sie fort. Zur Signatur siehe unten.
- **Fehlgeschlagene Schreibvorgänge** werden jede Minute wiederholt (Veröffentlichungen älter als zwei Minuten) und nach `registerwerk.audit.max-attempts` (20) Versuchen in `audit_event_dead_letter` verschoben. Alarmieren Sie auf `registerwerk_audit_oldest_incomplete_seconds` und `registerwerk_audit_dead_letter_count`.
- **Tabelleneigentümer.** `REVOKE UPDATE, DELETE, TRUNCATE` und die WORM-Trigger binden den Tabelleneigentümer nicht; deshalb darf die Laufzeit-Anmeldung `audit_event` nicht besitzen. Verwenden Sie getrennte Anmeldungen: Migrator/Eigentümer (`DB_USER`, per `SPRING_FLYWAY_USER` an Flyway übergeben) und die Laufzeit-Anmeldung `registerwerk_app` (`DB_APP_USER`), die auf den Audit-Tabellen kein UPDATE, DELETE oder TRUNCATE und im Schema kein CREATE hält. Im Produktionsmodus schlägt die Startprüfung fehl, wenn die Laufzeit-Anmeldung die Tabelle besitzt oder diese Rechte noch hält oder wenn beide Anmeldungen identisch sind; `registerwerk.audit.allow-owner-runtime-role=true` ist eine ausdrückliche Bestätigung des Übergangsrisikos nur für den Eigentümerfall. Der Produktionsmodus verlangt außerdem einen Signaturschlüssel-Provider.
- **Externer Anker.** Tägliche Anker können in einen S3-Bucket mit Object Lock veröffentlicht werden (`registerwerk.audit.anchor-sink=s3`, Standard `none`), sodass ein Angreifer mit Datenbankzugriff die Ankerhistorie nicht umschreiben kann; fehlgeschlagene Veröffentlichungen werden stündlich wiederholt und gezählt (`registerwerk_audit_anchor_sink_failures_total`).

### Signierte Exporte und ihre Prüfung { #signed-exports-and-how-to-verify-them }

Ein signierter Export (`exportFormat=registerwerk-audit-export/4`) endet mit einem Abschlussblock:

```
# digest-sha384=<SHA-384 of every byte before this line>
# signature-rws2=<base64>
```

Die Signatur ist ein `RWS2`-Container über den Digest für den Zweck `audit-export`: standardmäßig je ein Ed25519- und ein ML-DSA-65-Teil, jeweils mit der Kennung des Schlüssels, der ihn erzeugt hat; alle Teile müssen gültig sein. Digest und Schlüsselkennungen (`X-Export-Signature-Keys`) stehen zusätzlich in Antwort-Headern; die Signatur selbst ist für einen Header zu groß. Prüfen Sie offline mit Node 24 oder neuer und der unabhängig über `GET /api/v1/public/crypto/keys` bezogenen Schlüsselliste:

```bash
node scripts/verify-audit-export.mjs audit-export-signed.csv keys.json
# treat an algorithm as broken, whatever the key states say
node scripts/verify-audit-export.mjs audit-export-signed.csv keys.json --broken ed25519
# older exports: format 3 with GET /api/v1/audit/signing-key, format 2 with the header value
node scripts/verify-audit-export.mjs old-export.csv signing-key.json --ed25519-signature <hex>
```

Das Ergebnis ist `VERIFIED`; `VERIFIED (degraded)`, wenn ein Teil nicht mehr zählt (sein Schlüssel wurde als kompromittiert markiert oder Sie übergeben `--broken`), die übrigen aber das Vertrauen tragen; oder ein Fehler mit Exit-Code 1: `NOT_EVIDENCE` (alle Teile sind gültig, aber es zählen zu wenige; `--min-pq` legt fest, wie viele quantenresistente Sie verlangen, Standard 1) oder `INVALID`. Exporte im Format 3 und 2 werden weiter geprüft; der Abschlussblock eines Exports im Format 4 lässt sich nicht gegen den älteren austauschen, weil die Formatzeile zum signierten Inhalt gehört.
