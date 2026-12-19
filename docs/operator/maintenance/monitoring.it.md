---
title: Monitoraggio
---

# Monitoraggio { #monitoring }

!!! warning "Traduzione in parte obsoleta"
    Questa pagina non è del tutto allineata con l'originale inglese: mancano le sezioni sull'esecuzione dei job pianificati, sull'arretrato operativo, sulla latenza di conferma delle transazioni e sui test di carico, e i nomi di allarmi e metriche possono essere obsoleti. Fa fede la pagina in inglese.

Il registro viene fornito con uno stack di monitoraggio Prometheus + Grafana. Questa pagina descrive cosa
monitorare, quali parametri contano e come configurare gli avvisi.

## Avvio dello stack di monitoraggio { #starting-the-monitoring-stack }

Lo stack principale (`docker compose up --build` dalla root del repository) deve essere già in esecuzione per primo —
lo stack di monitoraggio si unisce alla sua rete `registerwerk_default` per raggiungere `backend`/`kong`.

```bash
docker compose -f monitoring/docker-compose.yml up -d
```

Questo inizia:
- **Prometheus** presso `http://localhost:49090`
- **Grafana** presso `http://localhost:43000` (login: `admin` / `$GRAFANA_ADMIN_PASSWORD`, vedere `.env.example`)
- **Alertmanager** presso `http://localhost:49093`
- **postgres-exporter** e **node-exporter** (alimenta i pannelli di integrità del database/metriche host)

## Endpoint di integrità { #health-endpoints }

| Endpoint | Scopo |
|---|---|
| `GET /actuator/health` | Stato generale (UP/DOWN) |
| `GET /actuator/health/liveness` | Processo attivo: utilizzato dalla sonda di attività (liveness probe) del chart Helm |
| `GET /actuator/health/readiness` | Collegamenti DB + catena pronti — utilizzati dalla sonda di disponibilità |
| `GET /actuator/prometheus` | Scraping delle metriche Prometheus (non autenticato — vedere `SecurityConfig`) |

## Metriche chiave da monitorare { #key-metrics-to-monitor }

Queste sono le metriche Micrometer effettive registrate nel backend (ciascuna sotto il modulo che
la possiede) — ognuna ha una regola corrispondente in `monitoring/alerts/registerwerk.yml` e un pannello
in `monitoring/grafana/dashboards/registerwerk-overview.json`.

### Integrità della catena di controllo (modulo `audit`) { #audit-chain-integrity-audit-module }

| Metrica | Descrizione | Soglia di avviso |
|--------|-------------|----------------|
| `registerwerk_audit_chain_valid` | 1 se l'ultima verifica della catena hash è stata superata, 0 se interrotta | 0 = CRITICAL (`AuditChainBroken`) |
| `registerwerk_audit_signing_key_age_seconds` | Secondi trascorsi dalla creazione/rotazione della meno recente tra le chiavi di firma di audit attive (Ed25519, ML-DSA-65) | > 90 giorni = WARN (`AuditSigningKeyAgeWarning`) |

### Stato dell'indicizzatore (modulo `indexer`) { #indexer-health-indexer-module }

| Metrica | Descrizione | Soglia di avviso |
|--------|-------------|----------------|
| `registerwerk_indexer_last_sync_timestamp_seconds{chain_config_id,indexer_type}` | Epoca Unix dell'ultima sincronizzazione riuscita di ciascun indicizzatore; 0 se mai sincronizzato | `time() - metric` > 30 min = WARN, > 2 ore = CRITICAL |
| `registerwerk_chain_drift_open` | Conteggio delle righe attualmente OPEN `chain_drift_event` (registro rispetto a divergenza del saldo sulla catena, eWpG §16) | > 0 = CRITICAL (`ChainDriftDetected`) |

### Sanzioni/screening (modulo `screening`) { #sanctionsscreening-screening-module }

| Metrica | Descrizione | Soglia di avviso |
|--------|-------------|----------------|
| `registerwerk_sanctions_oldest_open_hit_seconds` | Età in secondi delle sanzioni aperte/PEP irrisolte da più tempo; 0 se nessuno aperto | > 4h = CRITICAL (`SanctionsHitOpenTooLong`, GwG §10) |
| `registerwerk_screening_errors_recent` | Conteggio di righe `ScreeningRun` con stato=ERROR nelle ultime 24 ore: errori di chiamata del provider, distinti dall'indicatore dell'età del riscontro riportato sopra | > 5 = CRITICAL (`ScreeningErrorsElevated`) — su questo `ScreeningGateImpl` applica il rifiuto in caso di errore (fail closed), bloccando silenziosamente le approvazioni di nuove entità |
| `registerwerk_screening_periodic_refresh_last_failures` | Entità che non hanno superato il nuovo screening nell'aggiornamento periodico giornaliero più recente | > 0 = WARN (`ScreeningPeriodicRefreshFailures`) |

### Riconciliazione token confidenziale (modulo `blockchain`) { #confidential-token-reconciliation-blockchain-module }

Nessuna tabella dedicata registra le discrepanze qui (a differenza di `chain_drift_event`) — entrambi gli indicatori sono
un'istantanea in memoria dell'esecuzione più recente di `ConfidentialBalanceReconciliationService.reconcile()`,
non una query DB live.

| Metrica | Descrizione | Soglia di avviso |
|--------|-------------|----------------|
| `registerwerk_confidential_reconciliation_mismatch` | Somma del conteggio di discrepanze più recenti tra tutte le risorse riservate | > 0 = CRITICAL (`ConfidentialReconciliationMismatchDetected`) |
| `registerwerk_confidential_reconciliation_last_run_timestamp_seconds` | Epoca Unix dell'esecuzione di riconciliazione più recente (qualsiasi risorsa) | `time() - metric` > 1h = WARN (`ConfidentialReconciliationStale`) — rileva un relayer Zama configurato in modo errato che interrompe silenziosamente la scansione |

### Stato del nodo RPC (modulo `blockchain`) { #rpc-node-health-blockchain-module }

| Metrica | Descrizione | Soglia di avviso |
|--------|-------------|----------------|
| `registerwerk_rpc_nodes_unhealthy` | Conteggio delle righe `RpcNode` attualmente contrassegnate come non integre | > 0 per 2m = WARN (`RpcNodesUnhealthy`) |

### Riconciliazione OrgIdentity onchain (modulo `orgidentity`) { #orgidentity-onchain-reconciliation-orgidentity-module }

Lo stesso avvertimento "nessuna tabella dedicata" della riconciliazione riservata di cui sopra: questi sono
misuratori reimpostati e poi riconteggiati per scansione (ogni riga attiva viene riesaminata ogni ciclo di 5 minuti, quindi
questo riflette accuratamente la "deriva attualmente aperta" senza bisogno di un nuovo stato persistente).

| Metrica | Descrizione | Soglia di avviso |
|--------|-------------|----------------|
| `registerwerk_org_chain_drift_open` | Registrazioni di organizzazioni/portafogli membri in disaccordo con onchain `OrgRegistry` nell'analisi più recente | > 0 = CRITICAL (`OrgChainDriftDetected`) |
| `registerwerk_permission_chain_drift_open` | Concessioni di autorizzazione in disaccordo con onchain `PermissionRegistry`, incl. ribaltamenti di limitazione di ruolo | > 0 = CRITICAL (`PermissionChainDriftDetected`) |

### DORA scadenze di reporting (modulo `dora`) { #dora-reporting-deadlines-dora-module }

| Metrica | Descrizione | Soglia di avviso |
|--------|-------------|----------------|
| `registerwerk_dora_deadline_breaches{breach_type}` | Conteggio scaduto per tipo di violazione (`classification`/`initial_report`/`final_report`/`resilience_test`), query in tempo reale tramite le stesse chiamate del repository `checkDeadlines()` vengono già eseguite quotidianamente | `sum(...)` > 0 = CRITICAL (`DoraDeadlineBreach`, Art. 19) |

### Stabilità della segnalazione normativa (modulo `regreporting`) { #regulatory-report-staleness-regreporting-module }

| Metrica | Descrizione | Soglia di avviso |
|--------|-------------|----------------|
| `registerwerk_regreport_stale_submissions` | Conteggio delle righe bozza `TRANSPORTED_UNVERIFIED` prive di prove di autorità verificate oltre la soglia configurata | > 0 = CRITICAL (`RegReportSubmissionsStale`) |

### Travel Rule (modulo `travelrule`) { #travel-rule-travelrule-module }

| Metrica | Descrizione | Soglia di avviso |
|--------|-------------|----------------|
| `registerwerk_travelrule_failed_messages_recent` | Conteggio di righe `travel_rule_message` con stato=FAILED nelle ultime 24 ore | > 0 = CRITICAL (`TravelRuleMessageSendFailures`, TFR Art. 14) |

### Invio notifiche (modulo `notification`) { #notification-delivery-notification-module }

L'unico contatore (non un misuratore) in questo elenco: nessuno stato persistente supporta in alcun modo la consegna delle e-mail
(nemmeno un evento di controllo "fire-and-forget"), quindi `increase()` su una finestra temporale è l'unica
query praticabile.

| Metrica | Descrizione | Soglia di avviso |
|--------|-------------|----------------|
| `registerwerk_notification_email_send_failures_total{context}` | Errori di invio di e-mail dall'avvio, contrassegnati con `generic` (fire-and-forget) o `statement_pdf` (consegna istruzioni §19) | `increase(...)[1h]` > 5 = WARN (`EmailDeliveryFailuresElevated`) |

### Outbox EVM durevole e semantica di TIMEOUT (modulo `blockchain`)

Una transazione firmata che nessun nodo accetta, o una espulsa dal mempool, blocca tutte le transazioni successive del suo firmatario. L'outbox è quindi monitorata per firmatario e i payload bloccati dispongono di un flusso operativo per l'operatore.

| Metrica | Descrizione | Soglia di allarme |
|---------|-------------|-------------------|
| `registerwerk_outbox_oldest_prepared_age_seconds{chain_id,signer}` | Età del payload firmato più vecchio non ancora accettato da alcun nodo | > 10 min = CRITICAL (`EvmOutboxPreparedStuck`) |
| `registerwerk_outbox_prepared_count{chain_id,signer}` | Payload firmati in attesa di trasmissione | informativo |
| `registerwerk_outbox_stuck_count{chain_id,signer}` | Payload senza ricevuta da oltre 10 minuti | > 0 per 5 min = WARN (`EvmOutboxBroadcastStuck`) |
| `registerwerk_outbox_lease_repaired_total{chain}` | Un lease di nonce obsoleto è stato riportato al valore della chain (transazione persa): ogni nodo ha riportato un contatore pending inferiore e nessuna riga dell'outbox né transazione diretta attiva occupava il vuoto | qualsiasi valore = WARN (`EvmNonceLeaseRepaired`) |
| `registerwerk_outbox_lease_repair_blocked_total{chain,reason}` | La riparazione di un lease di nonce è stata rifiutata (`reason`: `NODE_UNAVAILABLE` un nodo non ha risposto, `OUTBOX_ROW`, `DIRECT_SEND` una transazione diretta registrata è ancora nota a un nodo, `NO_NODE_VIEW`): un nonce che può appartenere a una transazione attiva non viene mai riutilizzato | informativo |
| `registerwerk_confirmation_single_source_held_total{chain}` | Una transazione che modifica il registro è stata trattenuta perché la modalità di produzione rifiuta la conferma da una sola fonte (meno di due nodi sani) | qualsiasi valore = CRITICAL (`RpcSingleSourceHeld`) |
| `registerwerk_blockchain_tx_late_mined_total{outcome}` | Una transazione marcata `TIMEOUT` è stata comunque minata | qualsiasi valore = INFO (`BlockchainTxLateMined`) |

- **`TIMEOUT` non è un fallimento.** Significa «non minata entro il termine»; la transazione può ancora essere eseguita. Il poller continua a leggere le righe `TIMEOUT` per `registerwerk.blockchain.tx.late-mined-window-seconds` (7 giorni) e le chiude come `SUCCESS`/`FAILED` quando arriva una ricevuta. Solo `FAILED` (revert) e `REPLACED` (il nonce è stato consumato da un'altra transazione) contano come fallimento confermato; lo stato di business non viene mai cancellato, e nulla viene reinviato, per il solo `TIMEOUT`.
- **Le azioni automatiche** sono volutamente ristrette: i byte memorizzati di una transazione persa vengono ritrasmessi dopo 10 minuti, e una chiamata della lista consentita, non regolamentare (`registerwerk.outbox.auto-reprice-methods`, ad es. registro delle identità, claim, ancoraggio dApp) che fallisce ripetutamente per le commissioni viene ri-firmata con lo stesso nonce entro il tetto commissionale della chain. Le operazioni regolamentari (trasferimento forzato, burn, blocco, recovery, pausa) non vengono mai sostituite automaticamente.
- **Azioni dell'operatore** (token step-up e secondo approvatore, registrati nella traccia di audit): `GET /api/v1/admin/chains/{chainConfigId}/outbox/stuck`, `POST .../outbox/{id}/reprice` (stessa chiamata, commissione almeno il 15 % più alta) e `POST .../outbox/{id}/cancel` (auto-invio di valore 0 sullo stesso nonce; l'operazione non verrà eseguita). Quando l'annullamento è definitivo, la transazione originale diventa `REPLACED` e il suo responsabile di business può inviarla di nuovo.

### API tassi di errore e latenza { #api-error-rates-latency }

| Metrica | Descrizione | Soglia di avviso |
|--------|-------------|----------------|
| `http_server_requests_seconds_count{status=~"5.."}` | Conteggio errori 5xx | Tasso 5xx elevato = WARN (vedere il pannello "Tasso di errore HTTP" del dashboard) |
| `histogram_quantile(0.95, http_server_requests_seconds_bucket)` | Latenza del 95° percentile | > 1s = WARN |

### Stato del database { #database-health }

| Metrica | Descrizione | Soglia di avviso |
|--------|-------------|----------------|
| `hikaricp_connections_active` / `hikaricp_connections_max` | Utilizzo del pool di connessioni DB | > 80% = WARN (`DBConnectionsNearExhaustion`) |
| `pg_up` / `pg_stat_database_*` (tramite `postgres-exporter`) | Statistiche a livello di Postgres | Visualizza il set di parametri predefinito di `postgres-exporter` |

### Disponibilità { #availability }

| Metrica | Descrizione | Soglia di avviso |
|--------|-------------|----------------|
| `up{job="registerwerk-backend"}` | Se Prometheus riesce a fare scraping del backend | 0 per 1m = CRITICAL (`BackendDown`) |

### Saldo del portafoglio blockchain { #blockchain-wallet-balance }

Il portafoglio del distributore deve contenere token nativi sufficienti (ETH, MATIC, ecc.) per pagare il gas. Questo
non è ancora esposto come metrica Prometheus: nel frattempo, verifica tramite l'API di amministrazione:

```bash
curl http://localhost:48080/api/v1/admin/wallet/balances \
  -H "Authorization: Bearer $OPERATOR_JWT"
```

## Dashboard Grafana { #grafana-dashboards }

La directory di monitoraggio include un dashboard precostruito (`monitoring/grafana/dashboards/registerwerk-overview.json`)
che copre lo stato della catena di controllo, la deriva della catena, i riscontri di sanzioni aperti, il ritardo dell'indicizzatore, la latenza/errori API, la memoria
JVM e una fila dedicata di pannelli per ogni metrica nelle tabelle "Metriche chiave" di questa pagina
sopra: fornita automaticamente tramite `monitoring/grafana/dashboards` e
`monitoring/grafana/datasources`, non è necessaria alcuna importazione manuale.

## Configurazione Alertmanager { #alertmanager-configuration }

Modifica `monitoring/alertmanager.yml` per configurare i canali di notifica:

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

Alertmanager stesso non interpola i segnaposto in stile `${VAR}` nella sua configurazione YAML: imposta i valori reali
direttamente in `monitoring/alertmanager.yml` (o modellalo tramite i tuoi strumenti di gestione dei secret
prima di montarlo) piuttosto che fare affidamento sulle impostazioni predefinite in stile shell, che non vengono
mai sostituite.

## Pista di controllo { #audit-log }

Tutti i cambiamenti di stato vengono registrati in `audit_event`:

```sql
SELECT event_type, actor_id, occurred_at, payload
FROM audit_event
WHERE occurred_at > now() - interval '1 hour'
ORDER BY occurred_at DESC;
```

Accesso API:

```
GET /api/v1/audit/events?eventType=ASSET_DEPLOYED&from=2026-01-01T00:00:00Z
```

## Monitor dell'indicizzatore { #indexer-monitor }

`IndexerMonitorService` viene eseguito ogni 5 minuti, aggiorna l'indicatore
`registerwerk_indexer_last_sync_timestamp_seconds` per ogni indicizzatore e pubblica gli eventi di controllo
`INDEXER_STALE` quando un indicizzatore non viene sincronizzato per più di 2 ore.

## Test di carico e pianificazione della capacità

```bash
# Generatore di carico (k6): traffico di lettura reale contro lo stack in esecuzione, non un
# endpoint di benchmark sintetico. Per impostazione predefinita è una breve esecuzione di prova; per
# un vero test di durata, sovrascrivere VUS/RAMP_UP/HOLD/RAMP_DOWN.
docker run --rm -i --network registerwerk_default \
  -e BASE_URL=http://backend:8080 \
  -e ADMIN_EMAIL=admin@local -e ADMIN_PASSWORD=changeme-please \
  -e VUS=20 -e RAMP_UP=30s -e HOLD=10m -e RAMP_DOWN=30s \
  grafana/k6 run - < scripts/load/registry-read-load.js

# Proiezione della crescita del database: dimensioni reali attuali delle tabelle (partizioni
# comprese) e un tasso empirico in byte al giorno ricavato dalla marca temporale della riga più
# vecchia di ogni tabella, proiettato sugli orizzonti indicati. Leggere la documentazione dello
# script prima di fidarsi dei numeri per una vera decisione di conservazione: un database che ha
# contenuto solo dati demo produce una proiezione fuorviante, perché manca uno storico reale.
scripts/project-db-growth.py --horizon-days 30 90 365 1095
```

Entrambi sono stati realizzati e verificati sullo stack demo di questo repository quando sono stati aggiunti: è stato confermato che il generatore di carico riutilizza correttamente il cookie di sessione tra le iterazioni di k6 (serve un `http.cookieJar()` esplicito; il jar implicito per VU si azzera a ogni iterazione, il che alla prima esecuzione reale ha prodotto in silenzio circa il 75 % di letture fallite), e lo script di proiezione è stato verificato su vere tabelle partizionate (`token_transfer`, `audit_event`) e non partizionate (`event_publication`) (`pg_partition_tree()` restituisce zero righe per una tabella non partizionata anziché la tabella stessa, il che richiede un ripiego esplicito su `pg_total_relation_size()`; anche questo è emerso solo eseguendolo davvero).
