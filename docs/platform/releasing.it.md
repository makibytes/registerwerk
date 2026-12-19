---
title: Checklist di rilascio
description: I passaggi e i controlli prima di etichettare un rilascio di Registerwerk.
---

# Checklist di rilascio { #release-checklist }

Un rilascio è uno stato etichettato e testato dell'implementazione di riferimento. **Non** è una dichiarazione di
idoneità alla produzione né di conformità legale; le [limitazioni note](known-limitations.md) fanno parte di ogni
rilascio.

## 1. Preparare { #1-prepare }

- Rilasciare da `develop` e unire in `main` con una pull request quando la CI è verde.
- Impostare la versione in `backend/pom.xml` e nei `package.json` dei portali.
- In `CHANGELOG.md`, rinominare **Unreleased** con versione e data.
- Rivedere le [limitazioni note](known-limitations.md) e `SECURITY-EXCEPTIONS.md`.

## 2. Testare tutto, compresi i test di rete { #2-test-everything-including-the-network-tests }

```bash
(cd backend && STARKNET_DEVNET_IT=true STELLAR_QUICKSTART_IT=true CANTON_SANDBOX_IT=true ./mvnw clean verify)
(cd contracts && forge test)
(cd contracts/cairo && scarb build && snforge test)
(cd contracts/soroban && cargo test)
(cd daml && dpm build && (cd test && dpm test))
```

Esegui anche i test dei portali e del relayer come li elenca
[CONTRIBUTING.md](https://github.com/makibytes/registerwerk/blob/main/CONTRIBUTING.md). Il test con il validator di test di Solana
gira solo in CI.

## 3. Dimostrare l'avvio rapido pubblico { #3-prove-the-public-quick-start }

Usa un **clone nuovo**, senza sottomoduli, con una copia non modificata di `.env.example.test` e senza immagine
Chaincache:

```bash
git clone https://github.com/makibytes/registerwerk.git release-check && cd release-check
cp .env.example.test .env
docker compose up -d --build --wait
cd docs && npm ci && DEFAULT_ADMIN_PASSWORD=changeme npm run test:frontends && npm run test:browser
```

!!! warning "Dati nuovi"
    `docker compose down -v` elimina i volumi della demo. Non eseguirlo mai contro uno stack con dati che ti servono.

## 4. Registrare di nuovo la visita guidata { #4-re-record-the-walkthrough }

Su uno stack appena popolato:

```bash
cd docs && npm run record:walkthrough && ./scripts/render-walkthrough.sh
```

Controlla ogni schermata e il video prima di eseguire il commit di `docs/assets/walkthrough/`: la registrazione
fallisce per errori del browser, ma solo una persona nota una schermata sbagliata o fuorviante.

## 5. Licenze e segreti { #5-licences-and-secrets }

```bash
node scripts/check-dependency-licenses.mjs
(cd backend && ./mvnw org.codehaus.mojo:license-maven-plugin:2.7.0:add-third-party \
  -Dlicense.includedScopes=compile,runtime -Dlicense.excludedScopes=test,provided)
(cd contracts/soroban && cargo metadata --format-version 1 --locked > /dev/null)
```

Aggiorna la tabella della verifica e la data in `THIRD-PARTY-NOTICES.md`. Cerca segreti nell'**intera cronologia**
con gitleaks, come fa il workflow di scansione dei segreti. Un riscontro in un repository pubblico impone di
sostituire il segreto; rimuovere il commit non basta.

## 6. Claim e pagine generate { #6-claims-and-generated-pages }

```bash
node scripts/verify-claims.mjs
node scripts/gen-stepup-matrix.mjs --check
node scripts/verify-docs-parity.mjs
```

Un maintainer esamina ogni modifica a `docs/claims/registry.json`. Le note di rilascio, la descrizione del
repository e gli argomenti non devono affermare né suggerire conformità, autorizzazione, certificazione o idoneità
alla produzione.

## 7. Impostazioni del repository e tag { #7-repository-settings-and-tag }

- La segnalazione privata delle vulnerabilità è attivata (**Settings → Code security**), perché `SECURITY.md` vi
  fa affidamento.
- Crea il tag `vX.Y.Z` su `main`, pubblica il rilascio GitHub con la sezione del changelog e contrassegna ogni
  rilascio `0.x` come pre-release.
