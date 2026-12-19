---
title: Liste de contrôle de publication
description: Les étapes et contrôles avant d’étiqueter une version de Registerwerk.
---

# Liste de contrôle de publication { #release-checklist }

Une version est un état étiqueté et testé de l'implémentation de référence. Elle n'est **pas** une déclaration de
aptitude à la production ni de conformité juridique ; les [limites connues](known-limitations.md) accompagnent
chaque version.

## 1. Préparer { #1-prepare }

- Publier depuis `develop` et fusionner dans `main` par une pull request une fois la CI au vert.
- Définir la version dans `backend/pom.xml` et dans les `package.json` des portails.
- Dans `CHANGELOG.md`, renommer **Unreleased** avec la version et la date.
- Relire les [limites connues](known-limitations.md) et `SECURITY-EXCEPTIONS.md`.

## 2. Tout tester, tests réseau compris { #2-test-everything-including-the-network-tests }

```bash
(cd backend && STARKNET_DEVNET_IT=true STELLAR_QUICKSTART_IT=true CANTON_SANDBOX_IT=true ./mvnw clean verify)
(cd contracts && forge test)
(cd contracts/cairo && scarb build && snforge test)
(cd contracts/soroban && cargo test)
(cd daml && dpm build && (cd test && dpm test))
```

Lancez aussi les tests des portails et du relayer tels que
[CONTRIBUTING.md](https://github.com/makibytes/registerwerk/blob/main/CONTRIBUTING.md) les énumère. Le test avec le validateur de
test Solana ne s'exécute qu'en CI.

## 3. Prouver le démarrage rapide public { #3-prove-the-public-quick-start }

Utilisez un **clone neuf**, sans sous-module, avec une copie non modifiée de `.env.example.test` et sans image
Chaincache :

```bash
git clone https://github.com/makibytes/registerwerk.git release-check && cd release-check
cp .env.example.test .env
docker compose up -d --build --wait
cd docs && npm ci && DEFAULT_ADMIN_PASSWORD=changeme npm run test:frontends && npm run test:browser
```

!!! warning "Données neuves"
    `docker compose down -v` supprime les volumes de démonstration. Ne le lancez jamais sur une pile contenant des
    données dont vous avez besoin.

## 4. Réenregistrer la visite guidée { #4-re-record-the-walkthrough }

Sur une pile fraîchement alimentée :

```bash
cd docs && npm run record:walkthrough && ./scripts/render-walkthrough.sh
```

Regardez chaque capture et la vidéo avant de valider `docs/assets/walkthrough/` : l'enregistrement échoue sur les
erreurs du navigateur, mais seul un être humain remarque un écran faux ou trompeur.

## 5. Licences et secrets { #5-licences-and-secrets }

```bash
node scripts/check-dependency-licenses.mjs
(cd backend && ./mvnw org.codehaus.mojo:license-maven-plugin:2.7.0:add-third-party \
  -Dlicense.includedScopes=compile,runtime -Dlicense.excludedScopes=test,provided)
(cd contracts/soroban && cargo metadata --format-version 1 --locked > /dev/null)
```

Mettez à jour le tableau d'audit et la date dans `THIRD-PARTY-NOTICES.md`. Recherchez des secrets dans **tout
l'historique** avec gitleaks, comme le fait le workflow d'analyse des secrets. Une découverte dans un dépôt public
impose de renouveler le secret ; supprimer le commit ne suffit pas.

## 6. Claims et pages générées { #6-claims-and-generated-pages }

```bash
node scripts/verify-claims.mjs
node scripts/gen-stepup-matrix.mjs --check
node scripts/verify-docs-parity.mjs
```

Un mainteneur relit chaque modification de `docs/claims/registry.json`. Les notes de version, la description du dépôt
et les sujets ne doivent ni affirmer ni suggérer une conformité, un agrément, une certification ou une aptitude à
la production.

## 7. Paramètres du dépôt et étiquette { #7-repository-settings-and-tag }

- Le signalement privé de vulnérabilités est activé (**Settings → Code security**), car `SECURITY.md` s'appuie
  dessus.
- Étiquetez `vX.Y.Z` sur `main`, créez la version GitHub avec la section du changelog et marquez toute version
  `0.x` comme préversion.
