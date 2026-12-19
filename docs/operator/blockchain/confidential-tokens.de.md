---
title: Vertrauliche Token (Zama fhEVM)
---

# Einrichtung vertraulicher Token (Zama fhEVM) { #confidential-token-setup-zama-fhevm }

Diese Anleitung behandelt die Bereitstellung und Verwaltung vertraulicher ERC-20-/ERC-3643-Token mit Zamas
fhEVM.

## Voraussetzungen { #prerequisites }

1. Eine Chain mit Zamas fhEVM: Ethereum oder Polygon bzw. deren Testnetze Sepolia und Polygon Amoy. Sie
   muss in der Chain-Konfiguration als [Amsterdam unterstützend](../../platform/glamsterdam.md) markiert
   sein (Sepolia ist es standardmäßig).
2. `EwpgConfidentialFactory` ist dort bereitgestellt (`script/DeployConfidentialFactory.s.sol`) und als
   `registerwerk.contracts.confidential-factory.<chain>` gesetzt.
3. Für `CONF_ERC3643`: eine T-REX-`IdentityRegistry` für diese Chain, gesetzt als
   `registerwerk.contracts.confidential-identity-registry.<chain>`. Ist sie nicht gesetzt, schlägt die
   Bereitstellung fehl.
4. Die nur zum Entschlüsseln berechtigten Viewer-Adressen des Betreibers und eines Prüfers, gesetzt als
   `registerwerk.contracts.confidential-operator-viewer.<chain>` und
   `.confidential-auditor-viewer.<chain>`. Sie werden vom ersten Block an Viewer jedes auf dieser Chain
   bereitgestellten vertraulichen Tokens.
5. `zama-relayer` läuft (`docker compose --profile confidential up`) mit dem privaten Schlüssel des
   Betreiber-Viewers, **envelope-verschlüsselt** (siehe [unten](#the-relayer-sidecar)), und
   `registerwerk.zama.relayer-url` des Backends zeigt darauf.

## Bereitstellen { #deploying }

Der gewöhnliche Ablauf zur Bereitstellung eines Vermögenswerts, wie bei jedem anderen Standard:

```bash
curl -X POST http://localhost:48080/api/v1/assets/{assetId}/deploy \
  -H "Authorization: Bearer $OPERATOR_JWT" \
  -d '{ "chain": "ETHEREUM", "network": "TESTNET" }'
```

Das Backend leitet `CONF_ERC20`/`CONF_ERC3643` an `ConfidentialErc20Service`/`ConfidentialErc3643Service`
weiter, die `EwpgConfidentialFactory.deployConfidentialErc20`/`deployConfidentialErc3643` aufrufen — echte
Web3j-Transaktionen, bei denen die konfigurierten Viewer-Adressen von Betreiber und Prüfer als
`initialViewers` übergeben werden.

## Aktionen des Betreibers { #operator-actions }

Alle folgenden Pfade beginnen mit `/api/v1/assets/{id}/deployments/{depId}`. „Vier Augen“ bedeutet Step-up
plus ein zweiter Genehmiger, dessen Genehmigung an die Anfrage gebunden ist.

| Aktion | Endpunkt | Hinweise |
|---|---|---|
| Vertrauliche Ausgabe | `POST .../issuer/mint-confidential` | Der Sidecar verschlüsselt den Betrag; keine Wallet nötig. Vier Augen (`ISSUER_MINT_CONFIDENTIAL`); das Ziel muss wie bei einer gewöhnlichen Ausgabe ein gescreenter Registerinhaber sein |
| Zwangsvernichtung (§26 Einziehung) | `POST .../admin/force-burn-confidential` | Vier Augen (`FORCE_BURN_EWG26`). Bei `CONF_ERC3643` ruft sie `forceConfidentialBurn` auf, das trotz Pause, Sperre, Freeze oder Regelmodul funktioniert |
| Zwangsübertragung (§24), nur `CONF_ERC3643` | `POST .../admin/confidential-forced-transfer` | Vier Augen (`FORCED_TRANSFER_EWG24`) |
| Pausieren / Fortsetzen, `CONF_ERC3643` | `POST .../admin/confidential-pause`, `-unpause` | |
| Adresse sperren / entsperren, `CONF_ERC3643` | `POST .../admin/confidential-freeze`, `-unfreeze` (und die generischen `/freeze`, `/unfreeze`) | Ruft `blockUser` / `unblockUser` auf: die ganze Adresse, kein Betrag. Das Entsperren erfordert vier Augen (`UNFREEZE`) und wird bei aktivem Sperrvermerk abgelehnt |
| Viewer hinzufügen | `POST .../admin/confidential-add-viewer` | Vier Augen (`CONFIDENTIAL_VIEWER_GRANT`). Gilt für ab dann erzeugte Handles |
| Viewer entfernen | `POST .../admin/confidential-remove-viewer` | Stoppt nur künftige Freigaben; Zamas ACL kennt keinen Widerruf |
| Abgleich Register gegen Chain | `GET /api/v1/assets/{id}/confidential-reconciliation` | Entschlüsselt den Saldo jedes Inhabers mit dem Viewer-Schlüssel des Sidecars und vergleicht ihn mit dem Register. `REGISTRY_ADMIN` oder `AUDIT` |
| Mit eigener Wallet aufdecken | Betreiberportal → Vermögenswert → **Confidential Balances** | Sepolia oder Polygon Amoy; eine unabhängige Gegenprüfung zum Abgleich ohne Browser |
| Öffentliche Offenlegung des Angebots | `requestSupplyDisclosure()`, dann `fulfillSupplyDisclosure(requestId, cleartexts, proof)` | On-Chain-Aufrufe ohne API-Endpunkt. Jede Anfrage ist an das Angebots-Handle zum Anfragezeitpunkt gebunden; `lastDisclosedSupply` hält den Wert der jüngsten erfüllten Anfrage |

Das Einfrieren eines verschlüsselten **Betrags** (`setConfidentialFrozen`), `recoverAddress` und das
Installieren von Hook-Modulen haben noch keinen API-Endpunkt; es sind Vertragsaufrufe durch den Agenten
oder Admin des Tokens.

Eine eingereichte Zwangsoperation wird gegen die Quittung geprüft: Das Betrags-Handle des Ereignisses
`ConfidentialTransfer` wird entschlüsselt, weil eine durch den Saldo nicht gedeckte Übertragung null
bewegt, ohne zu revertieren.

## Der Relayer-Sidecar { #the-relayer-sidecar }

`zama-relayer/` ist Registerwerks eigener Dienst um `@zama-fhe/sdk`, in diesem Repository gebaut und
ausgeliefert. Er verschlüsselt Beträge für vom Backend eingereichte Transaktionen und entschlüsselt ohne
Browser. Die Portale sprechen direkt mit Zamas Relayer und nutzen ihn nie.

Der Viewer-Schlüssel wird nur envelope-verschlüsselt akzeptiert. Erzeugen Sie einen eigenen Schlüssel
(niemals eine Wallet, die Transaktionen signiert) und verpacken Sie ihn einmalig offline:

```bash
cd zama-relayer
RELAYER_KEK_MASTER_KEY=<master-key> npm run wrap-operator-key -- <0x-private-key>
```

Setzen Sie die Ausgabe als `ZAMA_OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED` und den Master-Schlüssel als
`ZAMA_RELAYER_KEK_MASTER_KEY`. Der eingepackte Wert beschreibt sich selbst (ein `RWK2`-Header, AES-256-GCM unter einem HKDF-SHA-384-Schlüssel); ein von einer früheren Version eingepackter Wert funktioniert weiterhin, und der Sidecar warnt beim Start, bis Sie den Schlüssel neu einpacken. Bei einem `OPERATOR_DECRYPT_PRIVATE_KEY` im Klartext verweigert der Sidecar
den Start. Weitere Variablen: `ZAMA_CONFIG_PRESET` (`sepolia`, `mainnet`, `polygon`, `polygon-amoy` oder
`custom`), `ZAMA_NETWORK_RPC_URL` (in Compose standardmäßig `ETH_SEPOLIA_RPC`),
`ZAMA_FHE_RELAYER_API_KEY` für einen gehosteten Relayer mit Authentifizierung und im Backend
`REGISTERWERK_ZAMA_RELAYER_URL`.

```bash
docker compose --profile confidential up
```

### Produktionsmodus des Relayers und Widerruf des Viewer-Schlüssels { #relayer-production-mode-and-viewer-key-revocation }

!!! warning "Umgang mit dem Entschlüsselungsschlüssel des Betreibers"
    Mit `RELAYER_PRODUCTION_MODE=true` (Standard im Helm-Chart; in Compose aus) verweigert der Sidecar den
    in der Umgebung gehaltenen KEK-Provider (`ENV_VAR`), weil dieses Geheimnis neben dem Schlüssel liegt,
    den es schützt. Die KMS-Provider (`RELAYER_KEK_PROVIDER=AWS_KMS|GCP_KMS|AZURE_KEY_VAULT`) sind
    Platzhalter, die „nicht konfiguriert“ melden, bis ein Hersteller-Client angebunden ist (zurückgestellte
    Entscheidung T7-05); heute braucht der Produktionsmodus daher die ausdrückliche, als Warnung
    protokollierte Ausnahme `RELAYER_ALLOW_ENV_KEK=true`. Außerdem verlangt er `RELAYER_API_KEY` mit
    mindestens 32 Bytes und ein ausdrückliches `OPERATOR_DECRYPT_DURATION_DAYS` (1 bis 365, das
    KMS-Maximum; Standard 365): die Lebensdauer der Entschlüsselungsberechtigung und des
    Transportschlüsselpaars des Sidecars (offene Entscheidung T7-07). Der Sidecar hält beides nur im
    Speicher.

Könnte der Viewer-Schlüssel kompromittiert sein, widerrufen Sie ihn je Token:

1. `POST .../admin/confidential-remove-viewer` für diese Adresse auf **jedem** vertraulichen Token, auf dem
   sie registriert war.
2. Neuen Schlüssel erzeugen, seine Adresse mit `confidential-add-viewer` auf jedem Token registrieren,
   verpacken und den Sidecar neu bereitstellen.
3. Das Entfernen stoppt nur künftige Freigaben: Handles, die der alte Schlüssel bereits entschlüsseln
   konnte, bleiben entschlüsselbar.

## Entschlüsselung von Salden in den Portalen { #balance-decryption-in-the-portals }

Das Aufdecken eines Saldos und das Verschlüsseln eines Übertragungsbetrags geschehen **im Browser**: Die
verbundene Wallet signiert eine Entschlüsselungsberechtigung, und `@zama-fhe/sdk` spricht direkt mit Zamas
Relayer (`FheClientService`: Aufdecken und Übertragen durch den Anleger und die Emittentensicht in
`frontend-customer`, das Betreiber- und Prüferpanel in `frontend-operator`). Das Backend ist nicht
beteiligt. Das funktioniert auf Sepolia und Polygon Amoy.
