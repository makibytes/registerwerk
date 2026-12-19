---
title: Crittografia post-quantistica
description: Che cosa in Registerwerk resisterebbe a un computer quantistico o a una rottura di RSA e delle curve ellittiche, che cosa no, e che cosa configurare.
---

# Crittografia post-quantistica { #post-quantum-cryptography }

!!! note "Traduzione eseguita da IA"
    Questa pagina è stata tradotta dall’inglese da un’IA e non è stata controllata da una persona. Fa fede la
    [versione inglese](post-quantum.md).

Un grande computer quantistico romperebbe gli schemi a chiave pubblica oggi in uso (RSA e curve ellittiche), ma
indebolirebbe soltanto i cifrari simmetrici e le funzioni di hash. Una rottura puramente matematica di RSA o delle curve
ellittiche avrebbe lo stesso effetto, forse senza preavviso. Ne derivano due rischi:

- **Registrare ora, decifrare dopo.** Il traffico o i dati registrati oggi potrebbero essere decifrati in seguito.
  Riguarda le connessioni e l’incapsulamento delle chiavi.
- **Falsificare.** Chi rompe uno schema di firma può firmare come il titolare della chiave e produrre firme che
  sembrano vecchie. Conta per i poteri on-chain e per le prove che devono restare affidabili per anni.

!!! warning "La risposta breve"
    Le prove di audit, i token e i secret propri di Registerwerk sono protetti da crittografia ibrida o simmetrica.
    **I wallet dei titolari e, se non si configura lo smart account del registro, i poteri on-chain del gestore non lo
    sono**: le chain verificano firme su curve ellittiche. Anche i certificati TLS, le firme PDF, l’accesso dei clienti
    e la firma delle release sono classici. Questo è un inventario tecnico, non una certificazione.

Come si cambia la scelta dell’algoritmo è descritto in [Cripto-agilità](crypto-agility.md), l’elenco generato degli
algoritmi nell’[inventario crittografico](../compliance/crypto-inventory.md) e che cosa fare quando uno schema si rompe
nel [playbook](../operator/security/algorithm-break-playbook.md).

## I dati propri di Registerwerk { #registerwerks-own-data }

| Uso | Algoritmo | Stato |
|---|---|---|
| Firme di righe, ancore ed esportazioni di audit | ibrido Ed25519 + ML-DSA-65 (FIPS 204), devono verificare entrambe | post-quantistico; ibrido perché non basti un difetto di un solo schema. Una seconda famiglia post-quantistica (SLH-DSA, FIPS 205) può essere [aggiunta con la policy](crypto-agility.md#purposes-and-policy) |
| Catena di hash dell’audit, digest di ancore ed esportazioni | SHA-384 | resistente al calcolo quantistico |
| Dove stanno le chiavi di firma | seed nell’ambiente (sviluppo), token PKCS#11 3.2, AWS KMS, Cloud KMS | chiavi [PKCS#11](../operator/security/pkcs11-signing-keys.md) e [KMS](../operator/security/kms-signing-keys.md) |
| Keystore dei wallet, secret TOTP, dei webhook e della Travel Rule | busta AEAD (AES-256-GCM secondo la policy) con chiave dati casuale | resistente |
| Incapsulamento delle chiavi dati | chiavi simmetriche di AWS KMS e Cloud KMS; `A256KW` su Azure (richiede Managed HSM); chiave di sviluppo con HKDF-SHA-384 | resistente |
| Chiave a riposo del relayer Zama | AEAD con una chiave derivata con HKDF-SHA-384 | resistente |
| Token di Registerwerk (sessione, step-up, quattro occhi) | HS512 | resistente |
| Autenticazione dei messaggi di webhook e Travel Rule | HMAC-SHA-256 | resistente |
| Backup del database in object storage | AES-256 a riposo, [secondo le impostazioni](../operator/maintenance/backups.md) | resistente |

## On-chain { #on-chain }

È la chain a decidere quali firme verifica. Un contratto può decidere per sé: qui Registerwerk ha una scelta sulle
chain EVM.

| Firma | Schema | Dopo una rottura delle curve ellittiche |
|---|---|---|
| Transazioni di un ordinario wallet del gestore (EVM) | secp256k1 | falsificabili: ogni ruolo detenuto dalla chiave |
| Operazioni dello [smart account del registro](../operator/security/registry-smart-account.md) | secp256k1 **e** SLH-DSA-SHA2-128s | reggono finché regge SLH-DSA |
| Claim registrati dal `RegistryClaimIssuer` dell’account | nessuna per claim, li registra l’operazione dell’account | come l’account |
| Claim firmati per un `ClaimIssuer` ONCHAINID (ERC-3643) | secp256k1 | falsificabili |
| Voucher di sponsorizzazione del gas | `EwpgPaymaster` accetta qualsiasi firmatario ERC-7913; il backend firma con secp256k1 | falsificabili |
| Consensi e prove dei wallet (`OrgRegistry`, manifest delle dApp, Travel Rule) | ECDSA, oppure il controllo proprio del contratto del wallet (ERC-1271) | come il wallet |
| Permit dei token (EIP-2612, usati dal bond desk di esempio) | ECDSA; lo standard non prevede firme di contratto | come la chiave del titolare |
| Account con passkey (`EwpgPasskeyAccount`, contratto di riferimento che il backend non usa) | WebAuthn P-256 e una chiave del guardian | falsificabile |
| Wallet dei titolari | lo schema della chain | falsificabili: [spostare il titolare](../operator/customers/key-migration.md) |
| Account Solana e Stellar | Ed25519 (l’indirizzo è la chiave pubblica) | falsificabili |
| Account Starknet | curva STARK | falsificabili |
| Canton | le chiavi del participant | decisione del participant |
| Token riservati (Zama) | cifratura basata su reticoli; i permit di decifratura sono ECDSA | la cifratura regge, i permit no |

!!! warning "Lo smart account ha dei limiti"
    Il suo verificatore SLH-DSA è un contratto proprio di Registerwerk e **nessun terzo lo ha sottoposto ad audit**;
    ogni operazione costa circa 0,8 milioni di gas in più. L’account protegge i ruoli che gli sono stati trasferiti, non
    i wallet dei titolari, né i ruoli lasciati alla vecchia chiave, né i contratti che fissano un indirizzo al
    deployment.

Nel modello di Registerwerk è il registro, non la chain, a fare fede sul piano giuridico: le posizioni su una chain
esposta possono essere congelate, corrette e riemesse con le vie di correzione dei §§ 24 e 26 eWpG. Che una tale
correzione abbia effetto giuridico dipende dal gestore, dallo strumento e dall’ordinamento
([note sull’eWpG](../legal/ewpg.md)).

## Connessioni { #connections }

TLS 1.3 con il gruppo ibrido `X25519MLKEM768` (X25519 e ML-KEM, FIPS 203) protegge il traffico registrato. Devono
supportarlo entrambe le estremità.

| Connessione | Stato |
|---|---|
| Dal backend ad altri servizi via TLS (nodi RPC, KMS, key vault, SMTP, database) | offerto per primo, senza configurazione, da Java 25.0.5 e dai motori Netty e gRPC degli SDK cloud. Si usa se l’altra estremità lo supporta. Un test fallisce se una dipendenza smette di offrirlo |
| Dal backend a un server SFTP (segnalazioni regolamentari) | scambio di chiavi SSH ibrido (`sntrup761x25519`, `mlkem768x25519`) offerto per primo |
| Relayer Zama e altri servizi Node 26 | offerto per primo da Node per impostazione predefinita |
| Dal browser al proprio terminatore TLS | il server richiede OpenSSL 3.5, BoringSSL o Go 1.24 (o successivi); i browser attuali lo offrono |
| Kong 3.9.5 (`:8443`) | **non disponibile** (OpenSSL 3.2). Terminare il TLS pubblico davanti a Kong |
| PostgreSQL | **solo se configurato**, vedi sotto |
| Tra i container di uno stack Compose o di un cluster | HTTP in chiaro; cifrarlo è una decisione di service mesh |

Le immagini container di Registerwerk servono HTTP in chiaro. TLS termina sul proprio ingress, load balancer o reverse
proxy: è lì che il traffico del browser ottiene o non ottiene il gruppo ibrido. Si verifica un endpoint con OpenSSL 3.5
o successivo:

```bash
echo | openssl s_client -connect <host>:443 -groups X25519MLKEM768 -brief
# expected: "Negotiated TLS1.3 group: X25519MLKEM768"
```

Se si fissa `ssl_ecdh_curve` (nginx) o `ssl-ecdh-curve` (ingress-nginx), mettere `X25519MLKEM768` al primo posto; un
elenco che non lo contiene elimina il gruppo post-quantistico. L’immagine del backend è costruita da un tag mobile
(`eclipse-temurin:25-jre-alpine`): compilare con `--pull` per non riutilizzare un Java vecchio in cache.

### PostgreSQL { #postgresql }

PostgreSQL 18 offre solo gruppi classici finché `ssl_groups` non dice altro.

Per lo stack Compose, un overlay facoltativo crea una CA privata, attiva TLS con il gruppo ibrido per primo e fa
verificare al backend certificato e nome host:

```bash
docker compose -f docker-compose.yml -f docker-compose.pgtls.yml up --build
```

Con questo overlay impostare `MONITORING_DB_SSLMODE=require` per lo stack di monitoraggio. Altrove, impostare sul server
`ssl_groups=X25519MLKEM768:X25519:prime256v1` (richiede OpenSSL 3.5) e dare al backend
`DB_URL=jdbc:postgresql://<host>:5432/registerwerk?sslmode=verify-full&sslrootcert=<file della CA>`. Per CloudNativePG
vedi `deploy/helm/registerwerk/examples/cnpg-cluster.yaml`. Un database gestito offre ciò che offre il suo fornitore;
con il Cloud SQL Auth Proxy la connessione oltre il pod è quella del proxy.

## Certificati, documenti, accesso e release { #certificates-documents-sign-in-and-releases }

Restano classici finché non cambia la piattaforma che li definisce.

| Uso | Algoritmo | In attesa di |
|---|---|---|
| Certificati TLS, mTLS della Travel Rule | RSA o ECDSA | autorità di certificazione pubbliche e browser. Autenticano al momento della connessione, quindi una rottura successiva non espone il traffico registrato |
| [Estratti del registro (PDF)](../operator/security/document-signing.md) | ECDSA P-384 per impostazione predefinita, PAdES fino a B-LTA | che i lettori PDF ed eIDAS accettino ML-DSA. Un estratto può essere [verificato sul registro](../operator/security/document-signing.md#checking-a-statement-against-the-register) |
| Accesso dei clienti | RS256 | Microsoft Entra ID o il proprio fornitore di identità. `ENTRA_ENABLED=false` torna all’accesso integrato |
| Codici dell’authenticator (TOTP) | HMAC | non interessati: un hash con chiave |
| Token dell’API di Chaincache | HMAC | non interessati |
| Immagini, SBOM e chart Helm di una release | cosign keyless: certificati e firme di log **ECDSA P-256** di Sigstore | che Sigstore adotti firme post-quantistiche. Fino ad allora annotare i digest di ciò che si è distribuito |

## Da tenere d’occhio { #roadmap-to-watch }

- **Ethereum**: alcune bozze aggiungono precompilati per firme post-quantistiche (EIP-8051 per ML-DSA, EIP-8052 per
  Falcon). L’account del registro indica il proprio verificatore con un indirizzo, così uno nuovo può sostituire quello
  attuale senza spostare un ruolo.
- **Solana, Stellar, Starknet, Canton**: Registerwerk adotterà ciò che le chain rilasceranno. Il
  [registro delle capacità delle chain](crypto-agility.md#chain-capabilities) annota che cosa è pianificato o possibile
  per ciascuna.
- **Firme PDF, certificati, fornitori di identità, Sigstore**: quando accetteranno algoritmi post-quantistici.
