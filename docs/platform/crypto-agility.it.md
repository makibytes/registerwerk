---
title: Cripto-agilità
description: Come Registerwerk sceglie gli algoritmi crittografici tramite policy, firma con più algoritmi insieme, ruota le chiavi senza invalidare le prove precedenti e disattiva un algoritmo.
---

# Cripto-agilità { #crypto-agility }

!!! note "Traduzione eseguita da IA"
    Questa pagina è stata tradotta dall’inglese da un’IA e non è stata controllata da una persona. Fa fede la
    [versione inglese](crypto-agility.md).

Registerwerk non ha gli algoritmi fissati nel codice. La scelta è del modulo `crypto`: chi chiama indica uno **scopo**
(una riga di audit, un token di sessione, un secret a riposo) e il modulo restituisce l’algoritmo che la policy del
gestore indica per esso. Tutto ciò che produce dice quale algoritmo e quale chiave lo hanno generato, così che cambiare
la policy non lascia mai inutilizzabili i dati esistenti. La [crittografia post-quantistica](post-quantum.md) descrive
che cosa resiste oggi al calcolo quantistico; questa pagina descrive il meccanismo che consente di cambiare la scelta.

!!! warning "Stato"
    La **traccia di audit**, i **token** di Registerwerk, i **secret a riposo**, i **PDF del registro**, le firme della
    **Travel Rule** e i digest di ricerca memorizzati passano dal modulo. I **wallet del gestore** hanno ruoli e chiavi
    per chain; solo lo [smart account del registro](../operator/security/registry-smart-account.md) firma con due di
    esse. Anche le firme dei webhook passano dal modulo, con HMAC-SHA-256 fissato dal loro schema `v1`. I digest di
    contenuto memorizzati non sono ancora etichettati con il loro algoritmo. Per un uso non ancora migrato, cambiare un valore della policy non ha effetto
    ([che cosa non fa](#what-this-does-not-do)).

## Come si incastrano le parti { #how-it-fits-together }

| Parte | Che cosa fa | Dove |
|---|---|---|
| Registro degli algoritmi e policy | Identificativi, stati, che cosa produce e accetta ogni scopo | `crypto/api`, `registerwerk.crypto.*` |
| Firma, verifica, cifratura a busta, digest, MAC | L’unico modo di creare una primitiva crittografica | `crypto/api`, `crypto/internal` |
| Registro delle chiavi | Chiavi pubbliche, il loro stato e un riferimento alla chiave privata | tabella `crypto_key` |
| Fonti delle chiavi | Aprono una chiave privata: seed d’ambiente, token PKCS#11, AWS KMS, Cloud KMS | `crypto/internal`, `audit/internal` |
| Barriera di firma | Rifiuta le firme on-chain di un algoritmo `BROKEN` | `crypto`, `wallet` |
| Capacità delle chain | Che cosa ogni chain sa verificare | modulo `chain` |

## Algoritmi, stati e interruttore di emergenza { #algorithms-states-and-the-emergency-switch }

Ogni algoritmo che Registerwerk sa nominare ha un identificativo stabile (`ml-dsa-65`, `ed25519`, `sha384`,
`hmac-sha512`, ...) e uno stato. L’elenco completo con i valori predefiniti è generato:
[inventario crittografico](../compliance/crypto-inventory.md).

| Stato | Significato |
|---|---|
| `RECOMMENDED` | Preferito per i dati nuovi |
| `ACCEPTED` | Solido e in uso |
| `DEPRECATED` | Si verifica ancora; ogni uso è contato e registrato nel log |
| `BROKEN` | Mai prodotto, e una sua firma da sola non conta mai come prova |

```properties
# The emergency switch: ECC-256 is no longer trusted.
registerwerk.crypto.algorithm-states.ed25519=BROKEN
registerwerk.crypto.algorithm-states.ecdsa-secp256k1=BROKEN
```

Dichiarare `BROKEN` un algoritmo non cancella nulla. I nuovi artefatti non vengono più creati con esso, una policy che
vi produrrebbe ancora viene rifiutata all’avvio e la verifica smette di contarlo (vedi sotto). Alcuni algoritmi sono
nominati solo perché una chain li impone (`ecdsa-secp256k1`, `stark-ecdsa`, `falcon-512`); il backend non li implementa
in-process, ma la policy e le tabelle delle capacità devono poterli nominare.

### Che cosa fa BROKEN on-chain { #what-broken-does-on-chain }

Un wallet non può scegliere il proprio algoritmo: un account EVM firma con secp256k1, un account Solana con Ed25519.
Perciò ogni firma di un wallet del gestore passa da una barriera. Finché il suo algoritmo è `BROKEN`, la barriera la
rifiuta e la richiesta riceve HTTP 409 con il motivo; indirizzi, saldi e letture continuano a funzionare. Canton non è
interessato: il participant detiene quelle chiavi e firma.

Alcune cose vanno ancora firmate mentre un algoritmo è sospetto, anzitutto la messa in pausa e il congelamento dei
token. Per questo esiste una **finestra di emergenza** (break-glass): `POST /api/v1/admin/crypto/algorithm-overrides`
(`REGISTRY_ADMIN` o `COMPLIANCE_OFFICER`, step-up e un secondo approvatore) con l’algoritmo, un motivo e una durata di al
massimo `registerwerk.crypto.break-glass.max-minutes` (predefinito 1440; `default-minutes` è 60). Finché è aperta, le
firme di quell’algoritmo passano di nuovo, tutte, ognuna contata e registrata. Può essere aperta una finestra per
algoritmo; si chiude da sé o con `DELETE .../algorithm-overrides/{id}`. Apertura e chiusura sono eventi di audit.

`GET /api/v1/crypto/status` (qualsiasi utente autenticato) dice se qualcosa è dichiarato rotto; il personale vede anche
le chain interessate e le finestre aperte. Entrambi i portali ne ricavano un banner. Le metriche
`registerwerk_crypto_algorithm_broken`, `registerwerk_crypto_override_active`, `registerwerk_crypto_blocked_total` e
`registerwerk_crypto_override_use_total` alimentano gli alert di `monitoring/alerts/crypto.yml`.

Finché uno schema di firma dei titolari è BROKEN, ogni movimento sulle sue chain che il registro non ha inviato apre un
[caso di divergenza](../operator/customers/key-migration.md#divergence-cases), e i titolari le cui chiavi non sono più
affidabili vengono spostati su nuovi wallet con una [migrazione di chiave](../operator/customers/key-migration.md).

## Capacità delle chain { #chain-capabilities }

Quali modelli di account e schemi di firma una chain possa usare sono dati, non codice. Il registro delle capacità
contiene, per chain, coppie di modello di account e algoritmo con uno stato:

| Stato | Significato |
|---|---|
| `ACTIVE` | Il backend ha un adattatore e il gestore lo consente. Solo un wallet così può diventare predefinito per la chain |
| `PLANNED` | Previsto: mostrato perché i gestori vedano che cosa arriverà |
| `POSSIBLE` | Ipotizzabile quando la chain lo supporterà |
| `DISABLED` | Disattivato dal gestore |

Ogni chain riceve, all’avvio e quando viene aggiunta, le coppie che il suo tipo notoriamente possiede. Sono `ACTIVE`
l’account che ha già (un EOA con secp256k1 sulle chain EVM, l’account nativo sulle altre) e, sulle chain EVM,
`SMART_ACCOUNT_4337` con `slh-dsa-sha2-128s`, lo
[smart account del registro](../operator/security/registry-smart-account.md). Le altre coppie post-quantistiche sono
`PLANNED` o `POSSIBLE` e non possono essere impostate `ACTIVE`, perché nessun adattatore firma con esse.
`GET /api/v1/admin/chain-capabilities` le elenca con lo stato dell’algoritmo secondo la policy;
`PUT /api/v1/admin/chain-capabilities/{id}` (`REGISTRY_ADMIN`, step-up) cambia stato, nota e, per un account Starknet, il
class hash. Quel class hash sostituisce `registerwerk.chains.starknet.account-class-hash` per il deployment dell’account
della chain; l’indirizzo di un wallet è ancora derivato dall’impostazione valida per l’intero deployment quando il wallet
viene creato, e una discordanza è rifiutata al deployment.

## Scopi e policy { #purposes-and-policy }

Uno scopo ha una suite di **produzione** (`produce`) e un elenco di suite **accettate** (`accept`). Una suite si scrive
`a+b`: gli algoritmi che insieme proteggono un artefatto. Per le firme ogni algoritmo della suite firma e tutti devono
verificare; per digest, MAC o cifrario una suite ne ha esattamente uno.

Uno scopo può produrre solo con un algoritmo per il quale ha una chiave attiva. Per la traccia di audit il fornitore di
firma configurato porta Ed25519 e ML-DSA-65; ogni altro algoritmo richiede una chiave in un token o in un KMS, registrata
e attivata **prima** (vedi [chiavi](#keys)), con la vecchia impostazione ancora in vigore. Il backend rifiuta di avviarsi
quando un’impostazione `produce` di uno scopo di audit nomina un algoritmo che non ha mai avuto una chiave attiva, perché
non si potrebbe registrare nulla.

```properties
# New audit rows get two post-quantum signatures; rows signed under the old pair keep verifying.
# Needs an activated slh-dsa-sha2-128s key for audit-row.
registerwerk.crypto.purposes.audit-row.produce=ml-dsa-65+slh-dsa-sha2-128s
registerwerk.crypto.purposes.audit-row.accept=ml-dsa-65+slh-dsa-sha2-128s,ed25519+ml-dsa-65
registerwerk.crypto.purposes.audit-row.min-unbroken-pq-legs=1
```

- La suite di produzione è sempre accettata. Senza elenco `accept` restano accettati i valori predefiniti; un elenco
  esplicito **ritira** ogni suite che omette.
- `min-unbroken-pq-legs` è il numero di componenti resistenti al calcolo quantistico e non `BROKEN` che una firma deve
  avere per contare come prova.
- Le chiavi di configurazione si confrontano senza distinguere maiuscole, trattini, punti e trattini bassi, così ogni
  impostazione funziona anche come variabile d’ambiente.
- Un refuso ferma l’avvio e nomina la proprietà e i valori validi; nulla ripiega in silenzio su un valore predefinito.
- La **modalità di produzione** rifiuta una policy in cui le prove di lunga durata (righe di audit, ancore, esportazioni)
  non hanno una componente di firma resistente e non rotta, e rifiuta ogni policy che produrrebbe con un algoritmo
  `BROKEN`. Fuori produzione gli stessi rilievi vengono registrati nel log. L’eccezione è `claim-signature`: ONCHAINID
  verifica secp256k1 e nient’altro, quindi dichiararlo `BROKEN` è solo registrato nel log, e la
  [barriera di firma](#what-broken-does-on-chain) rifiuta invece i claim.

I valori predefiniti rispecchiano ciò che faceva il codice prima del modulo, quindi la sua introduzione non cambia nulla
di per sé.

## Firme composte { #composite-signatures }

Le firme semplici e composte usano lo stesso contenitore, `RWS2`:

```text
"RWS2" | purpose | n | n x ( algorithm code | key id | signature )
```

Ogni componente firma i dati preceduti dallo scopo e dall’**elenco completo degli algoritmi**. Di conseguenza:

- una componente estratta da una firma composta non verifica come firma autonoma;
- una firma fatta per uno scopo non verifica per un altro;
- un byte modificato in una componente invalida l’intera firma (AND, non OR).

La verifica restituisce uno di quattro esiti:

| Esito | Quando |
|---|---|
| `EVIDENCE` | Ogni componente verifica; nessuna è deprecata, rotta o compromessa |
| `DEGRADED_EVIDENCE` | Ogni componente verifica e restano abbastanza componenti sane, ma una è deprecata, rotta o compromessa |
| `NOT_EVIDENCE` | Ogni componente verifica crittograficamente, ma restano troppo poche componenti sane per farvi affidamento |
| `INVALID` | Malformata, scopo errato, suite che la policy non accetta, o una componente che non verifica |

Così, con `ed25519+ml-dsa-65` e Ed25519 dichiarato `BROKEN`, le firme esistenti restano prove (degradate) grazie a
ML-DSA; se anche ML-DSA è dichiarato rotto, smettono di contare.

## Chiavi { #keys }

Le chiavi pubbliche, il loro stato e dove si trova la chiave privata sono tenuti in `crypto_key`. Una firma nomina la
propria chiave, quindi una chiave può essere sostituita senza invalidare ciò che ha firmato.

| Stato | Firma | Verifica | Conta come prova |
|---|---|---|---|
| `PENDING` | no (solo le proprie prove: la sfida di attivazione e una richiesta di certificato) | no | - |
| `ACTIVE` | sì (una per scopo e algoritmo) | sì | sì |
| `VERIFY_ONLY` | no | sì | sì |
| `COMPROMISED` | no | sì | **no** |

- **Registrare** (`POST /api/v1/admin/crypto/keys`): annota la chiave pubblica (SubjectPublicKeyInfo in base64) e un
  riferimento alla chiave privata. Si memorizzano solo riferimenti, mai materiale di chiave.
- **Attivare** (`POST /api/v1/admin/crypto/keys/{kid}/activate`, step-up e un secondo approvatore): prima che una chiave
  diventi attiva, la sua metà privata viene aperta e firma una sfida casuale che la chiave pubblica registrata deve
  verificare, così una chiave irraggiungibile, o diversa da quella che dichiara di essere, non diventa mai attiva. La
  chiave attiva precedente diventa `VERIFY_ONLY`.
- **Segnare come compromessa** (`POST /api/v1/admin/crypto/keys/{kid}/compromise`, step-up e un secondo approvatore,
  motivo obbligatorio): la chiave smette di firmare e le sue firme smettono di contare. Se era quella attiva, **nulla
  firma per quello scopo e algoritmo finché non si attiva un’altra chiave**. Il fallimento in chiusura è voluto. La
  richiesta può indicare un `replacementKid` (una chiave `PENDING` dello stesso scopo e algoritmo), attivata nello stesso
  passo. Per la chiave delle righe di audit è obbligatorio: la registrazione della compromissione è a sua volta una riga
  di audit e ha bisogno di una chiave con cui essere firmata.
- **Certificato** (`POST /api/v1/admin/crypto/keys/{kid}/csr`, step-up; poi `POST .../{kid}/certificate`, step-up e un
  secondo approvatore): una chiave le cui firme nominano un certificato X.509 (i PDF del registro) ottiene una richiesta
  di certificato firmata nella sua custodia, e la catena emessa dalla CA viene allegata dopo i controlli (nomina questa
  chiave, ogni certificato è emesso dal successivo, valido ora). Un certificato rinnovato sostituisce il precedente; il
  certificato non fa parte dell’identità della chiave. Vedi
  [documenti di registro firmati](../operator/security/document-signing.md).
- Le righe non vengono mai cancellate e l’identità di una chiave non può cambiare: un trigger del database lo rifiuta, e
  l’utente di database dell’applicazione non ha `DELETE` sulla tabella. Ogni passo è un evento di audit che nomina il
  secondo approvatore.
- `GET /api/v1/public/crypto/keys` elenca le chiavi pubbliche con il loro stato, così un revisore può controllare le prove
  senza fidarsi di un dump del database. `GET /api/v1/admin/crypto/policy` mostra la policy effettiva.
- La verifica usa in-process la chiave pubblica memorizzata, quindi un guasto del KMS o dell’HSM non impedisce mai di
  controllare le prove. Le ricerche delle chiavi sono in cache per 30 secondi: su un altro nodo, una chiave segnata come
  compromessa può continuare a firmare per quel tempo.

La metà privata è aperta da una *fonte delle chiavi* che un modulo fornisce per un tipo di custodia. I fornitori di firma
dell’audit (seed d’ambiente, AWS KMS, GCP KMS) sono fonti delle chiavi, e lo è anche un **token PKCS#11 3.2** (fornitore
`PKCS11`): ML-DSA-44/65/87, SLH-DSA-SHA2-128s/192s/256s, Ed25519 ed ECDSA P-256/P-384, per qualsiasi scopo di firma. Una
chiave può essere generata nel token (`POST /api/v1/admin/crypto/keys/generate`, step-up) ed è allora registrata
`PENDING`; vedi [chiavi post-quantistiche in un token PKCS#11](../operator/security/pkcs11-signing-keys.md). Anche le
chiavi **AWS KMS e Cloud KMS** (fornitori `AWS_KMS`, `GCP_KMS`: ML-DSA, SLH-DSA-SHA2-128s su Cloud KMS, Ed25519, ECDSA)
servono qualsiasi scopo; sono create con codice di infrastruttura e registrate per riferimento, e il backend legge la
chiave pubblica dal KMS; vedi [chiavi post-quantistiche in un KMS cloud](../operator/security/kms-signing-keys.md).

## Rotazione di chiavi e secret { #rotating-keys-and-secrets }

| Che cosa | Come | Che cosa succede al precedente |
|---|---|---|
| Chiave di firma dell’audit | Registrare la nuova chiave, poi attivarla (step-up e un secondo approvatore) | Resta `VERIFY_ONLY`; le vecchie righe continuano a verificare |
| Certificato di firma dei documenti | Richiesta di certificato, poi caricamento della catena emessa ([documenti firmati](../operator/security/document-signing.md)) | I documenti firmati conservano il loro certificato |
| Secret dei token (HS512) | Nuovo `JWT_DEV_SECRET`, il vecchio in `JWT_PREVIOUS_SECRETS` ([runbook](../operator/security/token-key-rotation.md)) | Verifica finché non viene rimosso |
| Chiave di cifratura delle chiavi (KEK) | [Job di re-wrap](../operator/security/kek-rotation.md) | I secret passano alla nuova versione |
| Chiave di un wallet del gestore | Nuovo wallet, poi spostamento dei ruoli predefiniti ([chiavi e ruoli](../operator/security/wallet-keys-and-roles.md)) | Mantiene i ruoli nei contratti finché non vengono trasferiti |
| Chiavi o verificatore dello smart account del registro | La rotazione dell’account, o la sua [chiave di recupero](../operator/security/registry-smart-account.md#recovery) | Rimossi dall’account; l’indirizzo resta |
| Chiave di un peer Travel Rule | Sostituirla; entrambe sono accettate per una sovrapposizione ([Travel Rule](../compliance/travel-rule.md)) | Scade dopo la sovrapposizione |
| Wallet di un titolare | [Migrazione di chiave](../operator/customers/key-migration.md) | Congelato, tolto dalla whitelist |

Quando è in dubbio l’algoritmo stesso, iniziare dal [playbook](../operator/security/algorithm-break-playbook.md).

## La traccia di audit sul modulo { #the-audit-trail-on-the-module }

- **Firme.** Le righe scritte da `canon_version` 4 portano una firma RWS2: una componente per algoritmo, ognuna nomina la
  chiave che l’ha prodotta. L’hash di catena è la stessa catena SHA-384 della versione 3; cambia solo il contenitore
  della firma. Anche le ancore sono RWS2. Le righe di versione 3 continuano a verificare, e le due possono alternarsi in
  una catena.
- **Rotazione a metà catena.** Una chiave nuova crea righe nuove; la vecchia diventa `VERIFY_ONLY` e le vecchie righe
  continuano a verificare rispetto a essa, trovata tramite l’identificativo. Le righe scritte prima di questa modifica
  non hanno identificativo: vengono controllate contro ogni chiave registrata di quell’algoritmo non compromessa, così
  una rotazione successiva all’aggiornamento non le rompe.
- **Avvio.** Le chiavi pubbliche del fornitore configurato vengono registrate. La prima chiave per scopo e algoritmo
  diventa attiva senza cerimonia. Una chiave *diversa* (per esempio un altro identificativo di chiave KMS) è registrata
  `PENDING` e resta tale finché non viene attivata con step-up e secondo approvatore; fino ad allora la firma fallisce in
  chiusura e il log nomina la chiave da attivare. Fa eccezione il fornitore di sviluppo derivato dal seed, perché le sue
  chiavi cambiano a ogni avvio.
- **Declassamento.** Una riga `canon_version` 4 la cui firma non è RWS2 è una rottura, quindi una firma mutilata o
  rietichettata non può passare per un formato precedente.
- **Prova.** Una componente fatta con una chiave segnata come compromessa, o con un algoritmo `BROKEN`, continua a
  verificare ma non conta (anche nei formati precedenti: una firma solo Ed25519 o RWH1 i cui algoritmi sono tutti
  `BROKEN` non conta). Una riga richiede almeno una componente che conti e, con la policy predefinita, una componente
  resistente che conti: una chiave Ed25519 compromessa degrada le righe che ha firmato, e compromettere anche la chiave
  ML-DSA fa sì che le righe firmate solo da queste due chiavi smettano di contare come prova.
- **Limiti.** Una chiave sostituita *prima* di questa modifica non è recuperabile dal database; le righe firmate con essa
  continuano a verificare solo finché la sua chiave pubblica è registrata, quindi, aggiornando un deployment che ha
  ruotato le chiavi del fornitore, registrare le chiavi ritirate come `VERIFY_ONLY`. Una chiave compromessa fa fallire
  tutte le righe precedenti che ha firmato senza identificativo di chiave, perché non si distinguono da quelle firmate da
  una chiave ancora affidabile.
- **Rinnovo delle prove.** Un rinnovo periodico firma un albero di hash su tutte le ancore, il rinnovo precedente e la
  punta della catena con gli algoritmi che la policy produce ora, con marca temporale della TSA, e parte subito quando
  cambia la policy delle ancore o dell’hash. Le firme che verificano ma non contano più restano prove dove le copre un
  rinnovo fatto prima; vedi [rinnovo delle prove](audit-log.md#evidence-renewal).
- **Esportazioni.** L’esportazione firmata (`exportFormat=registerwerk-audit-export/4`) termina con una firma RWS2 sotto
  lo scopo `audit-export`, prodotta con la stessa policy e le stesse chiavi. `scripts/verify-audit-export.mjs` la
  controlla fuori da Registerwerk rispetto a `GET /api/v1/public/crypto/keys` e applica le stesse regole di prova
  (`--broken` consente a un revisore di trattare un algoritmo come rotto prima del gestore). Un test fissa il contenitore
  e il messaggio firmato come vettori di riferimento in entrambe le implementazioni.

## Token { #tokens }

I token propri di Registerwerk (HS512) nominano il proprio secret di firma in un’intestazione `kid` e sono verificati
rispetto a un portachiavi: il `JWT_DEV_SECRET` attivo più i `JWT_PREVIOUS_SECRETS` che verificano soltanto, così il
secret può essere sostituito senza disconnettere nessuno ([runbook](../operator/security/token-key-rotation.md)). Il
decodificatore dei bearer consulta gli stati degli algoritmi nella policy: un token firmato con un algoritmo dichiarato
`BROKEN` (RS256, ES256, EdDSA, HS512) è rifiutato prima di qualsiasi verifica, ed è l’interruttore di emergenza
dell’accesso. L’algoritmo HMAC del token di Chaincache è un’impostazione (`CHAINCACHE_JWT_ALGORITHM`).

## Secret a riposo { #secrets-at-rest }

I piccoli secret nelle colonne del database (seed TOTP, chiavi di webhook e Travel Rule, link sicuri non ancora
consegnati) sono sigillati in una **busta**: una chiave dati casuale a 256 bit per ogni valore lo cifra con un AEAD, e la
chiave di cifratura delle chiavi della piattaforma (un KMS, un HSM o la chiave di sviluppo nell’ambiente) incapsula
quella chiave dati. Lo scopo `secret-at-rest` indica l’AEAD, e lo scopo `wallet-keystore` fa lo stesso per i keystore
software dei wallet.

```properties
# New secrets use ChaCha20-Poly1305; AES-256-GCM values stay readable (the default accept list keeps them).
registerwerk.crypto.purposes.secret-at-rest.produce=chacha20-poly1305
# Write the earlier format while a node that only reads enc:v1 is still in the fleet; the default is v2.
registerwerk.crypto.envelope-write-format=v2
```

| Formato | Forma memorizzata | Che cosa dice di sé |
|---|---|---|
| `enc:v1:` | `u16 wrappedDekLen \| wrappedDek \| iv \| ciphertext+tag` | nulla: AES-256-GCM è sottinteso |
| `enc:v2:` | `u16 aeadCode \| kekName \| kekVersion \| wrappedDek \| iv \| ciphertext+tag` | l’AEAD (codice del registro) e il fornitore e la versione della KEK che ha incapsulato la chiave dati |

- L’**AAD** del chiamante (l’identità della riga: utente, sottoscrizione, peer) è autenticata in entrambi i formati, così
  un valore non può essere spostato su un’altra riga. Il codice del cifrario nell’intestazione non è autenticato a parte:
  un codice modificato fa fallire la decifratura invece di cambiare cifrario.
- **`enc:v1` resta leggibile per sempre.** Il job di re-wrap della KEK ([runbook](../operator/security/kek-rotation.md))
  riscrive un valore `v1` come `v2` cambiando l’intelaiatura, senza decifrare il secret, e il job notturno lo fa dopo un
  aggiornamento.
- Un valore `v2` che nomina **un altro fornitore di KEK** rispetto a quello configurato è segnalato come
  `foreign:<provider>:<version>` nello stato della KEK. Non si può aprire finché quel fornitore non è di nuovo
  configurato; spostare dati tra fornitori non è compito del job di re-wrap.
- Un cifrario dichiarato `BROKEN` è rifiutato per i valori **nuovi**, ma quelli vecchi restano leggibili per poter essere
  ricifrati; un elenco `accept` che omette un cifrario ne rende illeggibili i valori, quindi ricifrare prima.
- I **keystore** software hanno un proprio formato di file, versione 3: vi sono annotati AEAD, fornitore e versione della
  KEK, e il tipo e il percorso del keystore sono autenticati, così un file non può essere copiato su un altro wallet né
  rietichettato da `raw` a `evm`. I file di versione 2 (senza AAD) sono ancora letti e riscritti come versione 3 dal job
  di re-wrap, l’unico punto in cui una chiave di wallet viene decifrata e sigillata di nuovo.
- L’identificativo di chiave conservato accanto a un secret (`app_user.totp_secret_kid`, `travel_rule_peer.key_kid`) è ora
  il vero identificativo di chiave del fornitore (`AWS_KMS:<key id>`, `ENV_VAR_KEK:v2`), non solo il suo nome.
- La KEK del relayer Zama segue lo stesso schema: HKDF-SHA-384 dalla chiave master e un’intestazione `RWK2` con il codice
  del cifrario, che è anche l’AAD. Un valore nel formato precedente del relayer è ancora letto e un avviso chiede di
  incapsularlo di nuovo (`npm run wrap-operator-key`).

## Autenticazione dei messaggi { #message-authentication }

La casella in entrata della Travel Rule nomina lo schema di ogni firma: `v1=<hex>` è HMAC-SHA-256 (un valore esadecimale
da solo è letto come `v1`), e ogni altro MAC accettato dallo scopo `travel-rule-mac` si scrive con l’identificativo
dell’algoritmo (`hmac-sha384=<hex>`). Un peer può inviare più voci durante il passaggio, uno schema sconosciuto è
ignorato e un algoritmo dichiarato `BROKEN` non verifica mai. Sostituire la chiave di un peer mantiene valida la vecchia
per una sovrapposizione (24 ore predefinite, `registerwerk.travel-rule.key-rotation-overlap-seconds`), così nessuna delle
due parti deve cambiare nello stesso istante; vedi la [pagina Travel Rule](../compliance/travel-rule.md). I webhook
funzionano già così (voci `v1=`, una per ogni secret valido, durante la sovrapposizione dei secret); il loro codice di
firma chiama ancora HMAC da sé.

## Password e secondo fattore { #passwords-and-the-second-factor }

Gli **hash delle password** nominano il proprio schema: `{bcrypt}$2a$…` o `{argon2}$argon2id$…`.
`registerwerk.auth.password-hash` (`REGISTERWERK_AUTH_PASSWORD_HASH`, predefinito `bcrypt`) decide in quale schema si
scrivono i nuovi hash; ogni schema resta leggibile, e un hash senza prefisso è l’hash bcrypt che la colonna conteneva
prima che gli schemi avessero un nome. A un accesso riuscito, un account il cui hash non è nello schema corrente viene
ricalcolato dalla password appena presentata, con un confronto e scambio per non sovrascrivere mai un cambio di password
concorrente; se l’operazione fallisce, l’accesso non fallisce. Argon2 usa 16 MiB per hash (impostazioni v5.8 di Spring
Security): dimensionare il limite degli accessi e l’heap prima di passare. Un account che non accede più conserva il suo
vecchio hash, robusto quanto prima.

I **codici dell’authenticator** (TOTP) passano dal servizio MAC sotto lo scopo `totp`, e ogni attivazione registra l’HMAC
con cui è stata fatta (`app_user.totp_algorithm`; vuoto significa SHA-1, come per ogni attivazione precedente alla
colonna). Le nuove attivazioni usano l’algoritmo `produce` della policy e lo inseriscono nell’URI `otpauth://`, così
cambiare policy non rompe le app già configurate. Solo `hmac-sha1`, `hmac-sha256` e `hmac-sha512` hanno un nome in queste
app. Il valore predefinito resta SHA-1: Google Authenticator ignora `algorithm=` e calcola sempre SHA-1, quindi
un’attivazione fatta con un altro hash non potrà mai essere verificata lì. Aumentarlo solo per un parco di app che si sa
rispettare il parametro. Un’attivazione il cui algoritmo la policy non accetta più è rifiutata con l’istruzione di
reimpostarla; la reimpostazione cancella l’algoritmo.

Un codice TOTP è un hash con chiave, quindi uno schema ECC o RSA rotto non lo tocca. Ciò che non può coprire è un token
Entra falsificato: lo step-up dei clienti in modalità Entra è il contesto di Conditional Access, e l’unica via di step-up
rivolta ai clienti è la rotazione del secret dei webhook. Il ripiego è `ENTRA_ENABLED=false` (vedi il
[playbook](../operator/security/algorithm-break-playbook.md)), che richiede credenziali locali per gli account che devono
continuare a funzionare.

## Digest { #digests }

Esistono due tipi di digest, tenuti separati di proposito.

- **Digest fissi** (`crypto.api.Hashes`): la chiave con cui si cerca un token sottoposto ad hash (token di azione utente,
  di onboarding e di passaggio per l’impersonificazione), le impronte di idempotenza, gli hash di deduplicazione di
  screening ed eventi, l’hash del corpo dentro la firma di un peer Travel Rule, lo SHA-384 di un’esportazione di audit
  firmata, il digest di vincolo di un’approvazione a quattro occhi. Il loro algoritmo fa parte di una riga memorizzata,
  del formato di scambio di un peer o di un’approvazione di 15 minuti, quindi non segue la policy; cambiarlo significa
  migrare quelle righe o quei peer.
- **Digest secondo policy** (`DigestService`, scopo `content-digest`): un digest che fa prova di un contenuto si scrive
  come `ContentDigest` etichettato (`sha256:ab12...`, `sha384:...`); una stringa esadecimale semplice di 64 caratteri è
  letta come SHA-256.

I digest di contenuto memorizzati di documenti, term sheet, estratti del registro, trasferimenti di registro, digest di
pagamento, condizioni di repo e attestazioni dei mezzi di pagamento sono ancora SHA-256 senza etichetta e passano da
`Hashes`. Etichettarli è una migrazione di dati (una dozzina di colonne sono larghe 64 o 66 caratteri, l’hash del term
sheet può essere letto da un riferimento al documento on-chain, il portale del gestore rimanda il digest di pagamento per
confermare un regolamento e il portale clienti mostra l’hash delle condizioni di repo), perciò è indicata qui sotto come
attività aperta anziché essere svolta in silenzio.

## Wallet del gestore: chiavi e ruoli { #operator-wallets-keys-and-roles }

Il potere on-chain era una chiave per chain: lo stesso indirizzo distribuiva i contratti, possedeva i token, agiva come
loro agente, firmava i claim ONCHAINID e gestiva i registri dell’ecosistema. Una chiave falsificata era quindi una
falsificazione di tutto su quella chain. Il modulo dei wallet separa ora tre cose (dettagli e API in
[chiavi e ruoli dei wallet](../operator/security/wallet-keys-and-roles.md)):

- **Ruoli.** Una chain ha un wallet predefinito per ruolo (`DEPLOYER`, `TOKEN_ADMIN`, `TOKEN_AGENT`, `CLAIM_ISSUER`,
  `ECOSYSTEM_OPERATOR`, `PAYMASTER_VOUCHER`, `GAS_PAYER`), e ogni chiamata di firma chiede il ruolo che le serve. Un
  ruolo che nessuno detiene fallisce in chiusura invece di prendere in prestito la chiave di un altro. I ruoli di claim,
  ecosistema e voucher possono passare già oggi ad altri wallet; deployer, owner e agent si spostano insieme perché i
  contratti distribuiti li legano a un unico indirizzo del registro.
- **Chiavi.** Un wallet ha un elenco di chiavi, ognuna indicata da un identificativo di algoritmo del registro, con la
  sua custodia e uno stato. La chiave primaria rispecchia la custodia del wallet; accanto si possono annotare chiavi di
  recupero e di cofirma (una chiave ML-DSA in un KMS, una chiave di recupero a freddo), con step-up e secondo
  approvatore. Su ogni chiave è mostrato lo stato dell’algoritmo secondo la policy, così una chiave con algoritmo
  `deprecated` o `broken` è visibile per wallet.
- **Modello di account.** `EOA`, `SMART_ACCOUNT_4337` e gli account nativi delle altre chain. Lo smart account è lo
  [smart account del registro](../operator/security/registry-smart-account.md): una chiave secp256k1 e una SLH-DSA devono
  firmare insieme, e le sue chiavi e il suo verificatore possono cambiare senza spostare un ruolo. Una
  [chiave di recupero](../operator/security/registry-smart-account.md#recovery) offline può sostituire una chiave persa
  dopo un ritardo.

I servizi firmano tramite un firmatario opaco (`ChainSigner`): consegnano ciò che la chain definisce come byte firmati e
ricevono la firma, e nessun codice fuori dal modulo dei wallet può più leggere una chiave Solana, Stellar o Starknet. Le
chiavi Ed25519 possono stare in un token PKCS#11 o in un KMS cloud (`attach-key`), il che consente alle chiavi del
gestore per Solana e Stellar di lasciare la memoria dell’applicazione.

Le chiavi di recupero annotate, e le chiavi di cofirma dei wallet ordinari, non partecipano alla firma: servirebbe che il
modello di account della chain le verificasse (le chiavi di recupero annunciate da Solana, per esempio), ed è un’attività
ancora aperta, qui sotto.

## Salvaguardia { #guardrail }

`CryptoPrimitivesArchTest` vieta di creare `MessageDigest`, `Signature`, `Mac`, `Cipher`, `KeyPairGenerator`,
`KeyFactory`, `KeyGenerator`, `SecretKeyFactory`, `KeyAgreement` o `SecretKeySpec` fuori dal modulo `crypto`. I punti di
chiamata esistenti sono congelati in `backend/src/test/resources/archunit_store`; l’elenco può solo ridursi.

In CI si controlla inoltre che l’[inventario crittografico](../compliance/crypto-inventory.md) generato e il suo CBOM
CycloneDX corrispondano al codice; un’esercitazione avvia il backend con Ed25519 dichiarato `BROKEN` e verifica la traccia
di audit; il token PKCS#11 e le firme PDF sono messi alla prova con SoftHSM e il validatore EU DSS; e un test fallisce se
una connessione in uscita smette di offrire lo [scambio di chiavi post-quantistico](post-quantum.md#connections).

## Che cosa non fa { #what-this-does-not-do }

- Non rende resistenti al calcolo quantistico le firme delle chain. Che cosa verifichi una chain è una sua scelta; vedi il
  [playbook per un algoritmo di firma rotto](../operator/security/algorithm-break-playbook.md).
- Non modifica sul posto alcun artefatto esistente. Ogni modulo che passa al modulo crypto mantiene leggibile il vecchio
  formato e lo converte solo tramite un job esplicito (il re-wrap della KEK, una rotazione di chiavi).
- Non etichetta ancora i digest di contenuto memorizzati (vedi [Digest](#digests)): modificare oggi `content-digest`
  riguarda solo il codice che chiama `DigestService`, e nessun hash memorizzato di documento o estratto lo fa.
- Non dà in anticipo un secondo fattore locale agli account solo Entra: dopo il passaggio all’accesso integrato possono
  accedere gli account dei clienti che hanno già una password locale (il playbook contiene la query).
- A parte lo smart account del registro, non firma con alcuna chiave diversa dalla primaria di un wallet. Le chiavi di
  recupero e di cofirma dei wallet ordinari sono annotate, elencate e ritirate, e i contratti vedono ancora un indirizzo
  per ruolo.
- Non toglie le chiavi Starknet dal keystore: nessun HSM o KMS implementa la curva STARK.
- Non impedisce una firma fatta fuori dal backend: un algoritmo `BROKEN` impedisce al registro di firmare, non alla chain
  di accettare una firma falsificata.
- Non migra i secret tra fornitori di KEK (per esempio dalla chiave di sviluppo a un KMS). Scegliere il fornitore prima
  che esistano secret reali, o ricreare i secret dopo il cambio.
