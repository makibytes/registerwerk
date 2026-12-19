---
title: Überwachung
---

# Überwachung

!!! warning "Übersetzung teilweise veraltet"
    Diese Seite ist nicht vollständig mit dem englischen Original abgeglichen: Es fehlen die Abschnitte zur Ausführung geplanter Jobs, zum operativen Rückstau, zur Latenz der Transaktionsbestätigung und zu Lasttests, und Alarm- und Metriknamen können veraltet sein. Maßgeblich ist die englische Seite.

Das Register wird mit einem Prometheus-+-Grafana-Monitoring-Stack ausgeliefert. Diese Seite beschreibt, was zu überwachen ist, welche Metriken zählen und wie Alerting konfiguriert wird.

## Den Monitoring-Stack starten

Der Haupt-Stack (`docker compose up --build` im Repository-Root) muss bereits laufen —
der Monitoring-Stack tritt dessen Netzwerk `registerwerk_default` bei, um `backend`/`kong` zu erreichen.

```bash
docker compose -f monitoring/docker-compose.yml up -d
```

Das startet:
- **Prometheus** unter `http://localhost:49090`
- **Grafana** unter `http://localhost:43000` (Login: `admin` / `$GRAFANA_ADMIN_PASSWORD`, siehe `.env.example`)
- **Alertmanager** unter `http://localhost:49093`
- **postgres-exporter** und **node-exporter** (speisen die Panels für Datenbankzustand/Host-Metriken)

## Health-Endpunkte

| Endpunkt | Zweck |
|---|---|
| `GET /actuator/health` | Gesamtzustand (UP/DOWN) |
| `GET /actuator/health/liveness` | Prozess lebt – wird von der Liveness-Probe des Helm-Charts verwendet |
| `GET /actuator/health/readiness` | DB- und Chain-Verbindungen bereit – wird von der Readiness-Probe verwendet |
| `GET /actuator/prometheus` | Prometheus-Metrik-Scrape (nicht authentifiziert – siehe `SecurityConfig`) |

## Wichtige zu überwachende Metriken

Dies sind die tatsächlichen Micrometer-Metriken, die im Backend registriert sind (jeweils unter dem Modul, dem
sie gehören) – jede hat eine entsprechende Regel in `monitoring/alerts/registerwerk.yml` und ein Panel
in `monitoring/grafana/dashboards/registerwerk-overview.json`.

### Integrität der Audit-Chain (Modul `audit`)

| Metrik | Beschreibung | Alarmschwelle |
|--------|-------------|----------------|
| `registerwerk_audit_chain_valid` | 1, wenn die letzte Hash-Chain-Verifizierung erfolgreich war, 0 bei Bruch | 0 = CRITICAL (`AuditChainBroken`) |
| `registerwerk_audit_signing_key_age_seconds` | Sekunden seit Erstellung/Rotation des älteren der aktiven Audit-Signaturschlüssel (Ed25519, ML-DSA-65) | > 90 Tage = WARN (`AuditSigningKeyAgeWarning`) |

### Indexer-Zustand (Modul `indexer`)

| Metrik | Beschreibung | Alarmschwelle |
|--------|-------------|----------------|
| `registerwerk_indexer_last_sync_timestamp_seconds{chain_config_id,indexer_type}` | Unix-Epoch der letzten erfolgreichen Synchronisierung jedes Indexers; 0, wenn nie synchronisiert | `time() - metric` > 30 Min. = WARN, > 2 Std. = CRITICAL |
| `registerwerk_chain_drift_open` | Anzahl aktuell OPEN `chain_drift_event`-Zeilen (Divergenz Register vs. On-Chain-Saldo, eWpG §16) | > 0 = CRITICAL (`ChainDriftDetected`) |

### Sanktionen/Screening (Modul `screening`)

| Metrik | Beschreibung | Alarmschwelle |
|--------|-------------|----------------|
| `registerwerk_sanctions_oldest_open_hit_seconds` | Alter in Sekunden des am längsten ungelösten offenen Sanktions-/PEP-Treffers; 0, wenn keiner offen ist | > 4 Std. = CRITICAL (`SanctionsHitOpenTooLong`, GwG §10) |
| `registerwerk_screening_errors_recent` | Anzahl der `ScreeningRun`-Zeilen mit Status=ERROR in den letzten 24 Std. — Anbieteraufruf-Fehler, unterschieden vom Treffer-Alters-Gauge oben | > 5 = CRITICAL (`ScreeningErrorsElevated`) — `ScreeningGateImpl` schlägt hierbei fail-closed und blockiert stillschweigend Genehmigungen neuer Entitäten |
| `registerwerk_screening_periodic_refresh_last_failures` | Entitäten, deren erneutes Screening im letzten täglichen periodischen Refresh fehlgeschlagen ist | > 0 = WARN (`ScreeningPeriodicRefreshFailures`) |

### Vertraulicher-Token-Abgleich (Modul `blockchain`)

Anders als bei `chain_drift_event` zeichnet hier keine dedizierte Tabelle Abweichungen auf — beide Gauges sind ein
In-Memory-Snapshot des letzten Laufs von `ConfidentialBalanceReconciliationService.reconcile()`,
keine Live-DB-Abfrage.

| Metrik | Beschreibung | Alarmschwelle |
|--------|-------------|----------------|
| `registerwerk_confidential_reconciliation_mismatch` | Summe der jüngsten Abweichungsanzahl über alle vertraulichen Assets | > 0 = CRITICAL (`ConfidentialReconciliationMismatchDetected`) |
| `registerwerk_confidential_reconciliation_last_run_timestamp_seconds` | Unix-Epoch des jüngsten Abgleichslaufs (beliebiges Asset) | `time() - metric` > 1 Std. = WARN (`ConfidentialReconciliationStale`) — erfasst einen falsch konfigurierten Zama-Relayer, der den Sweep stillschweigend stoppt |

### RPC-Node-Zustand (Modul `blockchain`)

| Metrik | Beschreibung | Alarmschwelle |
|--------|-------------|----------------|
| `registerwerk_rpc_nodes_unhealthy` | Anzahl der `RpcNode`-Zeilen, die aktuell als unhealthy markiert sind | > 0 für 2 Min. = WARN (`RpcNodesUnhealthy`) |

### OrgIdentity-On-Chain-Abgleich (Modul `orgidentity`)

Gleicher Vorbehalt „keine dedizierte Tabelle“ wie beim vertraulichen Abgleich oben — das sind
Reset-dann-Neuzählen-je-Sweep-Gauges (jede aktive Zeile wird in jedem 5-Minuten-Zyklus neu geprüft, sodass
dies die „aktuell offene Drift“ genau widerspiegelt, ohne dass neuer persistenter Zustand nötig wäre).

| Metrik | Beschreibung | Alarmschwelle |
|--------|-------------|----------------|
| `registerwerk_org_chain_drift_open` | Org-Registrierungen/Mitglieder-Wallets, die im jüngsten Sweep vom On-Chain-`OrgRegistry` abweichen | > 0 = CRITICAL (`OrgChainDriftDetected`) |
| `registerwerk_permission_chain_drift_open` | Berechtigungsvergaben, die vom On-Chain-`PermissionRegistry` abweichen, einschl. Umkehrungen der Rollenbeschränkung | > 0 = CRITICAL (`PermissionChainDriftDetected`) |

### DORA-Meldefristen (Modul `dora`)

| Metrik | Beschreibung | Alarmschwelle |
|--------|-------------|----------------|
| `registerwerk_dora_deadline_breaches{breach_type}` | Überfällige Anzahl je Verstoßtyp (`classification`/`initial_report`/`final_report`/`resilience_test`), live abgefragt über dieselben Repository-Aufrufe, die `checkDeadlines()` bereits täglich ausführt | `sum(...)` > 0 = CRITICAL (`DoraDeadlineBreach`, Art. 19) |

### Veraltung regulatorischer Meldungen (Modul `regreporting`)

| Metrik | Beschreibung | Alarmschwelle |
|--------|-------------|----------------|
| `registerwerk_regreport_stale_submissions` | Anzahl der `TRANSPORTED_UNVERIFIED`-Entwurfszeilen ohne verifizierten Behördennachweis über der konfigurierten Schwelle hinaus | > 0 = CRITICAL (`RegReportSubmissionsStale`) |

### Travel Rule (Modul `travelrule`)

| Metrik | Beschreibung | Alarmschwelle |
|--------|-------------|----------------|
| `registerwerk_travelrule_failed_messages_recent` | Anzahl der `travel_rule_message`-Zeilen mit Status=FAILED in den letzten 24 Std. | > 0 = CRITICAL (`TravelRuleMessageSendFailures`, TFR Art. 14) |

### Zustellung von Benachrichtigungen (Modul `notification`)

Der einzige Counter (kein Gauge) in dieser Liste — kein persistenter Zustand belegt die E-Mail-Zustellung überhaupt
(nicht einmal ein Fire-and-Forget-Audit-Ereignis), daher ist `increase()` über ein Zeitfenster die einzig
mögliche Abfrage.

| Metrik | Beschreibung | Alarmschwelle |
|--------|-------------|----------------|
| `registerwerk_notification_email_send_failures_total{context}` | E-Mail-Versandfehler seit Start, getaggt mit `generic` (Fire-and-Forget) oder `statement_pdf` (§19-Zustellung von Registerauszügen) | `increase(...)[1h]` > 5 = WARN (`EmailDeliveryFailuresElevated`) |

### Durable EVM-Outbox und TIMEOUT-Semantik (Modul `blockchain`)

Eine signierte Transaktion, die kein Node je annimmt, oder eine aus dem Mempool verdrängte Transaktion blockiert alle späteren Transaktionen ihres Signers. Die Outbox wird deshalb je Signer überwacht; für festhängende Payloads gibt es einen Operator-Ablauf.

| Metrik | Beschreibung | Alarmschwelle |
|--------|--------------|---------------|
| `registerwerk_outbox_oldest_prepared_age_seconds{chain_id,signer}` | Alter der ältesten signierten Payload, die noch kein Node angenommen hat | > 10 Min = CRITICAL (`EvmOutboxPreparedStuck`) |
| `registerwerk_outbox_prepared_count{chain_id,signer}` | Signierte Payloads, die auf den Broadcast warten | informativ |
| `registerwerk_outbox_stuck_count{chain_id,signer}` | Payloads ohne Receipt seit mehr als 10 Minuten | > 0 für 5 Min = WARN (`EvmOutboxBroadcastStuck`) |
| `registerwerk_outbox_lease_repaired_total{chain}` | Ein veralteter Nonce-Lease wurde auf den Chain-Wert zurückgesetzt (verlorene Transaktion): jeder Knoten meldete einen niedrigeren Pending-Zähler und weder Outbox-Zeile noch aktive Direkt-Transaktion belegte die Lücke | jeder Wert = WARN (`EvmNonceLeaseRepaired`) |
| `registerwerk_outbox_lease_repair_blocked_total{chain,reason}` | Eine Reparatur des Nonce-Lease wurde verweigert (`reason`: `NODE_UNAVAILABLE` ein Knoten antwortete nicht, `OUTBOX_ROW`, `DIRECT_SEND` eine registrierte Direkt-Transaktion ist einem Knoten noch bekannt, `NO_NODE_VIEW`): eine Nonce, die zu einer laufenden Transaktion gehören kann, wird nie wiederverwendet | informativ |
| `registerwerk_confirmation_single_source_held_total{chain}` | Eine registerändernde Transaktion wurde angehalten, weil der Produktionsmodus Einzelquellen-Bestätigung verweigert (weniger als zwei gesunde Knoten) | jeder Wert = CRITICAL (`RpcSingleSourceHeld`) |
| `registerwerk_blockchain_tx_late_mined_total{outcome}` | Eine als `TIMEOUT` markierte Transaktion wurde doch noch gemined | jeder Wert = INFO (`BlockchainTxLateMined`) |

- **`TIMEOUT` ist kein Fehlschlag.** Es bedeutet „innerhalb der Frist nicht gemined"; die Transaktion kann noch ausgeführt werden. Der Poller liest `TIMEOUT`-Zeilen weiter für `registerwerk.blockchain.tx.late-mined-window-seconds` (7 Tage) und schließt sie mit `SUCCESS`/`FAILED` ab, sobald ein Receipt vorliegt. Nur `FAILED` (Revert) und `REPLACED` (der Nonce wurde von einer anderen Transaktion verbraucht) gelten als bestätigter Fehlschlag; fachlicher Zustand wird allein wegen `TIMEOUT` nie zurückgesetzt und nichts erneut gesendet.
- **Automatische Maßnahmen** sind bewusst eng gefasst: die gespeicherten Bytes einer verlorenen Transaktion werden nach 10 Minuten erneut gesendet, und ein Aufruf aus der Positivliste ohne regulatorischen Charakter (`registerwerk.outbox.auto-reprice-methods`, z. B. Identity Registry, Claims, dApp-Verankerung), der wiederholt an der Gebühr scheitert, wird mit demselben Nonce innerhalb der Gebührenobergrenze der Chain neu signiert. Regulatorische Operationen (Zwangsübertragung, Burn, Freeze, Recovery, Pause) werden nie automatisch ersetzt.
- **Operator-Aktionen** (Step-up-Token und zweiter Freigeber, im Audit-Trail festgehalten): `GET /api/v1/admin/chains/{chainConfigId}/outbox/stuck`, `POST .../outbox/{id}/reprice` (derselbe Aufruf, Gebühr mindestens 15 % höher) und `POST .../outbox/{id}/cancel` (Selbstüberweisung mit Wert 0 auf demselben Nonce; die Operation wird nicht ausgeführt). Sobald der Cancel final ist, wird die ursprüngliche Transaktion `REPLACED`, und ihr fachlicher Eigentümer darf erneut einreichen.

### API-Fehlerraten und Latenz

| Metrik | Beschreibung | Alarmschwelle |
|--------|-------------|----------------|
| `http_server_requests_seconds_count{status=~"5.."}` | Anzahl 5xx-Fehler | Erhöhte 5xx-Rate = WARN (siehe Dashboard-Panel „HTTP Error Rate“) |
| `histogram_quantile(0.95, http_server_requests_seconds_bucket)` | 95.-Perzentil-Latenz | > 1s = WARN |

### Datenbankzustand

| Metrik | Beschreibung | Alarmschwelle |
|--------|-------------|----------------|
| `hikaricp_connections_active` / `hikaricp_connections_max` | Auslastung des DB-Connection-Pools | > 80 % = WARN (`DBConnectionsNearExhaustion`) |
| `pg_up` / `pg_stat_database_*` (über `postgres-exporter`) | Statistiken auf Postgres-Ebene | Siehe den eigenen Standard-Metrikensatz von `postgres-exporter` |

### Verfügbarkeit

| Metrik | Beschreibung | Alarmschwelle |
|--------|-------------|----------------|
| `up{job="registerwerk-backend"}` | Ob Prometheus das Backend überhaupt scrapen kann | 0 für 1 Min. = CRITICAL (`BackendDown`) |

### Blockchain-Wallet-Guthaben

Die Deployer-Wallet muss über ausreichend native Token (ETH, MATIC usw.) verfügen, um Gas zu bezahlen. Das ist
noch nicht als Prometheus-Metrik verfügbar — prüfen Sie es in der Zwischenzeit über die Admin-API:

```bash
curl http://localhost:48080/api/v1/admin/wallet/balances \
  -H "Authorization: Bearer $OPERATOR_JWT"
```

## Grafana-Dashboards

Das Monitoring-Verzeichnis enthält ein vorgefertigtes Dashboard (`monitoring/grafana/dashboards/registerwerk-overview.json`),
das Audit-Chain-Status, Chain-Drift, offene Sanktionstreffer, Indexer-Lag, API-Latenz/-Fehler,
JVM-Speicher sowie eine eigene Panel-Reihe für jede Metrik in den „Wichtige Metriken“-Tabellen dieser Seite
abdeckt — automatisch bereitgestellt über `monitoring/grafana/dashboards` und
`monitoring/grafana/datasources`, kein manueller Import nötig.

## Alertmanager-Konfiguration

Bearbeiten Sie `monitoring/alertmanager.yml`, um Benachrichtigungskanäle zu konfigurieren:

```yaml
receivers:
  - name: 'ops-team'
    email_configs:
      - to: 'ops@yourregistry.example.com'
        from: 'alerts@yourregistry.example.com'
        smarthost: 'smtp.example.com:587'
    pagerduty_configs:
      - routing_key: 'YOUR_PAGERDUTY_KEY'
        severity: '{{ .CommonLabels.severity }}'

route:
  receiver: ops-team
  group_wait: 30s
  group_interval: 5m
  repeat_interval: 4h
```

Alertmanager selbst interpoliert `${VAR}`-artige Platzhalter in seiner YAML-Konfiguration nicht — setzen Sie
echte Werte direkt in `monitoring/alertmanager.yml` (oder erzeugen Sie die Datei per Template über Ihr eigenes
Secrets-Tooling, bevor Sie sie mounten), statt sich auf shell-artige Defaults zu verlassen, die niemals
substituiert werden.

## Audit-Log

Alle Zustandsänderungen werden in `audit_event` protokolliert:

```sql
SELECT event_type, actor_id, occurred_at, payload
FROM audit_event
WHERE occurred_at > now() - interval '1 hour'
ORDER BY occurred_at DESC;
```

API-Zugriff:

```
GET /api/v1/audit/events?eventType=ASSET_DEPLOYED&from=2026-01-01T00:00:00Z
```

## Indexer-Monitor

`IndexerMonitorService` läuft alle 5 Minuten, aktualisiert das Gauge
`registerwerk_indexer_last_sync_timestamp_seconds` für jeden Indexer und veröffentlicht
`INDEXER_STALE`-Audit-Ereignisse, wenn ein Indexer seit 2 oder mehr Stunden nicht synchronisiert hat.

## Lasttests und Kapazitätsplanung

```bash
# Lastgenerator (k6): echter Lesepfad-Verkehr gegen den laufenden Stack, kein synthetischer
# Benchmark-Endpunkt. Standard ist ein kurzer Smoke-Lauf; für einen echten Dauertest
# VUS/RAMP_UP/HOLD/RAMP_DOWN überschreiben.
docker run --rm -i --network registerwerk_default \
  -e BASE_URL=http://backend:8080 \
  -e ADMIN_EMAIL=admin@local -e ADMIN_PASSWORD=changeme-please \
  -e VUS=20 -e RAMP_UP=30s -e HOLD=10m -e RAMP_DOWN=30s \
  grafana/k6 run - < scripts/load/registry-read-load.js

# Hochrechnung des Datenbankwachstums: echte aktuelle Tabellengrößen (partitionsbewusst) und eine
# aus dem Zeitstempel der ältesten Zeile jeder Tabelle abgeleitete Bytes-pro-Tag-Rate, auf die
# angegebenen Horizonte hochgerechnet. Lesen Sie den Docstring des Skripts, bevor Sie den Zahlen für
# eine echte Aufbewahrungsentscheidung vertrauen: Eine Datenbank, die nur Demo-/Seed-Daten gesehen
# hat, ergibt eine irreführende Prognose, weil die „empirische Rate“ kaum echte Historie hat.
scripts/project-db-growth.py --horizon-days 30 90 365 1095
```

Beide wurden beim Hinzufügen gegen den eigenen Demo-Stack dieses Repositorys gebaut und geprüft: Beim Lastgenerator wurde bestätigt, dass er sein Session-Cookie über k6-Iterationen hinweg korrekt wiederverwendet (ein explizites `http.cookieJar()` ist nötig; das implizite Jar je VU wird in jeder Iteration zurückgesetzt, was beim ersten echten Lauf unbemerkt rund 75 % Lesefehler erzeugte), und das Prognoseskript wurde an echten partitionierten (`token_transfer`, `audit_event`) wie nicht partitionierten (`event_publication`) Tabellen bestätigt (`pg_partition_tree()` liefert für eine nicht partitionierte Tabelle null Zeilen statt der Tabelle selbst, was einen ausdrücklichen Rückgriff auf `pg_total_relation_size()` erfordert; auch das fiel erst im echten Lauf auf).
