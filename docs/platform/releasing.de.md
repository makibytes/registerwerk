---
title: Release-Checkliste
description: Die Schritte und Prüfungen, bevor ein Release von Registerwerk getaggt wird.
---

# Release-Checkliste { #release-checklist }

Ein Release ist ein getaggter, getesteter Stand der Referenzimplementierung. Es ist **keine** Aussage über
Produktionsreife oder Rechtskonformität; die [bekannten Einschränkungen](known-limitations.md) gehören zu jedem
Release.

## 1. Vorbereiten { #1-prepare }

- Aus `develop` releasen und über einen Pull Request nach `main` mergen, sobald die CI grün ist.
- Die Version in `backend/pom.xml` und in den `package.json` der Portale setzen.
- In `CHANGELOG.md` **Unreleased** auf Version und Datum umbenennen.
- Die [bekannten Einschränkungen](known-limitations.md) und `SECURITY-EXCEPTIONS.md` prüfen.

## 2. Alles testen, einschließlich der Netzwerktests { #2-test-everything-including-the-network-tests }

```bash
(cd backend && STARKNET_DEVNET_IT=true STELLAR_QUICKSTART_IT=true CANTON_SANDBOX_IT=true ./mvnw clean verify)
(cd contracts && forge test)
(cd contracts/cairo && scarb build && snforge test)
(cd contracts/soroban && cargo test)
(cd daml && dpm build && (cd test && dpm test))
```

Führen Sie außerdem die Portal- und Relayer-Tests aus, wie
[CONTRIBUTING.md](https://github.com/makibytes/registerwerk/blob/main/CONTRIBUTING.md) sie auflistet. Der Test mit dem
Solana-Testvalidator läuft nur in der CI.

## 3. Den öffentlichen Schnellstart nachweisen { #3-prove-the-public-quick-start }

Verwenden Sie einen **frischen Klon**, ohne Submodule, mit einer unveränderten Kopie von `.env.example.test` und
ohne Chaincache-Image:

```bash
git clone https://github.com/makibytes/registerwerk.git release-check && cd release-check
cp .env.example.test .env
docker compose up -d --build --wait
cd docs && npm ci && DEFAULT_ADMIN_PASSWORD=changeme npm run test:frontends && npm run test:browser
```

!!! warning "Frische Daten"
    `docker compose down -v` löscht die Demo-Volumes. Führen Sie es nie gegen einen Stack aus, dessen Daten Sie noch
    brauchen.

## 4. Den Rundgang neu aufzeichnen { #4-re-record-the-walkthrough }

Auf einem frisch befüllten Stack:

```bash
cd docs && npm run record:walkthrough && ./scripts/render-walkthrough.sh
```

Sehen Sie sich jeden Screenshot und das Video an, bevor Sie `docs/assets/walkthrough/` committen: Die Aufzeichnung
schlägt bei Browserfehlern fehl, aber ein falscher oder irreführender Bildschirm fällt nur einem Menschen auf.

## 5. Lizenzen und Geheimnisse { #5-licences-and-secrets }

```bash
node scripts/check-dependency-licenses.mjs
(cd backend && ./mvnw org.codehaus.mojo:license-maven-plugin:2.7.0:add-third-party \
  -Dlicense.includedScopes=compile,runtime -Dlicense.excludedScopes=test,provided)
(cd contracts/soroban && cargo metadata --format-version 1 --locked > /dev/null)
```

Aktualisieren Sie die Prüftabelle und das Datum in `THIRD-PARTY-NOTICES.md`. Durchsuchen Sie die **gesamte
Historie** mit gitleaks nach Geheimnissen, wie es der Secret-Scanning-Workflow tut. Ein Fund in einem öffentlichen
Repository bedeutet, dass das Geheimnis ausgetauscht werden muss; den Commit zu entfernen genügt nicht.

## 6. Claims und generierte Seiten { #6-claims-and-generated-pages }

```bash
node scripts/verify-claims.mjs
node scripts/gen-stepup-matrix.mjs --check
node scripts/verify-docs-parity.mjs
```

Eine betreuende Person prüft jede Änderung an `docs/claims/registry.json`. Release Notes, Repository-Beschreibung
und Topics dürfen weder Rechtskonformität noch Zulassung, Zertifizierung oder Produktionsreife behaupten oder
nahelegen.

## 7. Repository-Einstellungen und Tag { #7-repository-settings-and-tag }

- Das private Melden von Schwachstellen ist aktiviert (**Settings → Code security**); `SECURITY.md` stützt sich
  darauf.
- Taggen Sie `vX.Y.Z` auf `main`, legen Sie das GitHub-Release mit dem Changelog-Abschnitt an und markieren Sie
  jedes `0.x`-Release als Pre-Release.
