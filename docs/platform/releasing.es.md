---
title: Lista de comprobación de versiones
description: Los pasos y comprobaciones antes de etiquetar una versión de Registerwerk.
---

# Lista de comprobación de versiones { #release-checklist }

Una versión es un estado etiquetado y probado de la implementación de referencia. **No** es una afirmación de
aptitud para producción ni de cumplimiento legal; las [limitaciones conocidas](known-limitations.md) forman parte
de cada versión.

## 1. Preparar { #1-prepare }

- Publicar desde `develop` y fusionar en `main` mediante una pull request cuando la CI esté en verde.
- Fijar la versión en `backend/pom.xml` y en los `package.json` de los portales.
- En `CHANGELOG.md`, convertir **Unreleased** en la versión y la fecha.
- Revisar las [limitaciones conocidas](known-limitations.md) y `SECURITY-EXCEPTIONS.md`.

## 2. Probarlo todo, incluidas las pruebas de red { #2-test-everything-including-the-network-tests }

```bash
(cd backend && STARKNET_DEVNET_IT=true STELLAR_QUICKSTART_IT=true CANTON_SANDBOX_IT=true ./mvnw clean verify)
(cd contracts && forge test)
(cd contracts/cairo && scarb build && snforge test)
(cd contracts/soroban && cargo test)
(cd daml && dpm build && (cd test && dpm test))
```

Ejecute también las pruebas de los portales y del relayer tal como las enumera
[CONTRIBUTING.md](https://github.com/makibytes/registerwerk/blob/main/CONTRIBUTING.md). La prueba con el validador de pruebas de
Solana solo se ejecuta en CI.

## 3. Demostrar el inicio rápido público { #3-prove-the-public-quick-start }

Use un **clon nuevo**, sin submódulos, con una copia sin cambios de `.env.example.test` y sin imagen de
Chaincache:

```bash
git clone https://github.com/makibytes/registerwerk.git release-check && cd release-check
cp .env.example.test .env
docker compose up -d --build --wait
cd docs && npm ci && DEFAULT_ADMIN_PASSWORD=changeme npm run test:frontends && npm run test:browser
```

!!! warning "Datos nuevos"
    `docker compose down -v` borra los volúmenes de la demo. No lo ejecute nunca contra una pila con datos que
    necesite.

## 4. Volver a grabar el recorrido { #4-re-record-the-walkthrough }

En una pila recién sembrada:

```bash
cd docs && npm run record:walkthrough && ./scripts/render-walkthrough.sh
```

Revise cada captura y el vídeo antes de confirmar `docs/assets/walkthrough/`: la grabación falla ante errores del
navegador, pero solo una persona detecta una pantalla errónea o engañosa.

## 5. Licencias y secretos { #5-licences-and-secrets }

```bash
node scripts/check-dependency-licenses.mjs
(cd backend && ./mvnw org.codehaus.mojo:license-maven-plugin:2.7.0:add-third-party \
  -Dlicense.includedScopes=compile,runtime -Dlicense.excludedScopes=test,provided)
(cd contracts/soroban && cargo metadata --format-version 1 --locked > /dev/null)
```

Actualice la tabla de auditoría y la fecha en `THIRD-PARTY-NOTICES.md`. Busque secretos en **todo el historial**
con gitleaks, como hace el workflow de análisis de secretos. Un hallazgo en un repositorio público obliga a rotar
el secreto; eliminar el commit no basta.

## 6. Claims y páginas generadas { #6-claims-and-generated-pages }

```bash
node scripts/verify-claims.mjs
node scripts/gen-stepup-matrix.mjs --check
node scripts/verify-docs-parity.mjs
```

Una persona responsable revisa cada cambio en `docs/claims/registry.json`. Las notas de la versión, la descripción
del repositorio y los temas no deben afirmar ni insinuar cumplimiento, autorización, certificación o aptitud para
producción.

## 7. Ajustes del repositorio y etiqueta { #7-repository-settings-and-tag }

- La notificación privada de vulnerabilidades está activada (**Settings → Code security**), porque
  `SECURITY.md` depende de ella.
- Etiquete `vX.Y.Z` en `main`, cree la versión de GitHub con la sección del changelog y marque toda versión `0.x`
  como versión preliminar.
