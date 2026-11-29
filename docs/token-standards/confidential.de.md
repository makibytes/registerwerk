---
title: Vertrauliche Token (Zama fhEVM)
description: Datenschutzwahrende ERC-20- und ERC-3643-Token mit Zamas vollhomomorpher Verschlüsselung — der vollständige Ver- und Entschlüsselungszyklus von Anfang bis Ende.
---

# Vertrauliche Token (Zama fhEVM) { #confidential-tokens-zama-fhevm }

Vertrauliche Token nutzen **vollhomomorphe Verschlüsselung (FHE)**, um Token-Salden und
Übertragungsbeträge vor öffentlicher Einsicht zu schützen, und erhalten dabei die von den
Aufsichtsbehörden verlangten Compliance- und Prüffähigkeiten.

!!! warning "Registerwerk ist der Client"
    Die Parteien, die vertrauliche Salden entschlüsseln dürfen (Emittenten, Anleger, der Registerbetreiber
    und ein Prüfer), handeln alle *über* Registerwerk. Deshalb gehört der gesamte Ver- und
    Entschlüsselungszyklus dazu: Verträge, ein Relayer-Sidecar im Repository, Backend-Dienste und die
    Browser-Integration in beiden Portalen. Die [Statusmatrix](#status) sagt, was gegen ein Live-Netz
    erprobt wurde und was nicht.

---

## Unterstützte vertrauliche Standards { #supported-confidential-standards }

| Standard | Basis | Verschlüsselter Zustand |
|---|---|---|
| `CONF_ERC20` | vertraulicher fungibler Token nach ERC-7984 (`ERC7984Freezable`) | `euint64`-Salden, Übertragungsbeträge, Angebot, eingefrorene Beträge |
| `CONF_ERC3643` | Real-World-Asset-Token nach ERC-7984 (`ERC7984Rwa`, `ERC7984Hooked`) mit einer ERC-3643-Identity-Registry | dasselbe; Identitäten und Zulassungsfähigkeit sind öffentlich |

Beide bauen auf [OpenZeppelin Confidential Contracts](https://docs.openzeppelin.com/confidential-contracts)
0.5.3 und Zamas `@fhevm/solidity` 0.13.4 auf. Quellen: `contracts/src/confidential/`
(`EwpgConfidentialBase`, `ConfidentialERC20`, `ConfidentialERC3643`), bereitgestellt über
`contracts/src/factory/EwpgConfidentialFactory.sol`. Beide zählen **ganze Einheiten** (`decimals() == 0`)
wie jeder andere Token mit Registereinheiten.

---

## Auf welchen Chains das läuft { #which-chains-run-this }

Zama stellt die fhEVM-Host-Verträge auf **Ethereum und Polygon** bereit, mit den Testnetzen **Sepolia** und
**Polygon Amoy**; die `ZamaConfig` der festgelegten Bibliothek enthält die Adressen für alle vier, und
`AssetDeploymentService.FHEVM_CHAINS` akzeptiert genau `ETHEREUM` und `POLYGON`. Zusätzlich gilt die
[Glamsterdam-Prüfung](../platform/glamsterdam.md): Die Chain-Konfiguration muss als Amsterdam
unterstützend markiert sein, was derzeit standardmäßig nur für Sepolia gilt.

Ver- und Entschlüsselung im Browser sind auf **Sepolia und Polygon Amoy** beschränkt. Zamas
Mainnet-Relayer benötigt einen API-Schlüssel, der nicht an einen Browser ausgeliefert werden darf; Mainnet
braucht daher zuerst einen serverseitigen Relayer-Proxy.

Die Adressen der FHEVM-Host-Verträge werden bei der Konstruktion injiziert
(`EwpgConfidentialBase.FhevmInfra`, `EwpgConfidentialFactory.setFhevmInfra`), sodass eine geänderte oder neue
Bereitstellung der Zama-Infrastruktur eine Konfiguration erfordert, keine Vertragsänderung.

---

## Wer was entschlüsseln darf – das Viewer-ACL-Modell { #who-can-decrypt-what-the-viewer-acl-model }

Zamas ACL-Freigaben sind additiv und gelten je Chiffrat-Handle: Wurde eine Adresse für ein Handle mit
`allow` freigegeben, ist diese Freigabe für dieses Handle dauerhaft (es gibt keinen Widerruf). Registerwerk
nutzt das innerhalb **eines einzigen vertraulichen Vertrags je Vermögenswert**:

- **Jeder Inhaber kann sein eigenes Saldo-Handle entschlüsseln**, und Sender und Empfänger können den
  zwischen ihnen bewegten Betrag entschlüsseln (beides Verhalten von ERC-7984). Ein Inhaber wird nie für
  den Saldo eines anderen freigegeben.
- **Eine kleine „Viewer“-Gruppe des Registers** (Betreiber und ein Prüfer sowie, nach der Bereitstellung
  auf Wunsch hinzugefügt, die eigene Wallet des Emittenten) wird zusätzlich für **jedes** Saldo-,
  Gesamtangebots- und Übertragungsbetrags-Handle freigegeben, das entsteht, während sie Viewer ist.
- Viewer werden bei der Bereitstellung als `initialViewers` eingerichtet (aus
  `registerwerk.contracts.confidential-operator-viewer.*` und `.confidential-auditor-viewer.*`) und später
  über `POST .../admin/confidential-add-viewer` / `-remove-viewer` verwaltet.

`ERC7984ObserverAccess` wird nicht verwendet: Dort kann nur das Konto selbst seinen Beobachter ernennen,
womit sich eine vom Register vorgeschriebene Einsicht nicht abbilden lässt.

Ein Vertrag mit einer ACL bietet dieselbe Trennung wie ein Vertrag je Anleger, zu gewöhnlichen
Bereitstellungskosten und ohne Angebotsabgleich je Anleger.

---

## Was die Verträge tun { #what-the-contracts-do }

**Beide Standards**

- ERC-7984-Übertragungen: `confidentialTransfer`, `confidentialTransferFrom` und die `…AndCall`-Varianten.
  Delegiert wird über **Operatoren** (`setOperator(operator, until)`); es gibt keine Betragsfreigaben.
- Eine durch den nicht eingefrorenen Saldo nicht gedeckte Übertragung bewegt **null**, statt zu
  revertieren (die Regel von ERC-7984, weil ein Revert den Saldo preisgäbe). Das Ereignis
  `ConfidentialTransfer` enthält das Handle des tatsächlich bewegten Betrags.
- Ausgaben und Vernichtungen sind `ConfidentialTransfer`-Ereignisse von bzw. an die Nulladresse.
- `requestSupplyDisclosure` / `fulfillSupplyDisclosure`: Das Register macht das Handle des Gesamtangebots
  öffentlich entschlüsselbar; jeder kann Klartext und KMS-Entschlüsselungsbeweis weiterleiten, und der
  Vertrag prüft die Signaturen (`FHE.checkSignatures`), bevor er den Wert festhält.
- eWpG-Dokumente (`EwpgDocumentManagement`).

**`CONF_ERC20`** gehört dem Register (`Ownable2Step`): `confidentialMint`, `confidentialBurn`,
`setConfidentialFrozen` (friert einen verschlüsselten Betrag eines Saldos ein).

**`CONF_ERC3643`** hat eine Admin- und eine Agentenrolle:

- **Zulassungsfähigkeit:** Die T-REX-Prüfung `IIdentityRegistry.isVerified` gilt für jeden Empfänger und
  für den Absender einer gewöhnlichen Übertragung.
- `pause` / `unpause`, `blockUser` / `unblockUser`, `setConfidentialFrozen`, `confidentialMint`,
  `confidentialBurn`, `recoverAddress`.
- **Korrekturen des Registers:** `forceConfidentialTransferFrom` (eWpG §24 Berichtigung),
  `forceConfidentialBurn` (§26 Einziehung) und `recoverAddress` werden trotz Pause, gesperrter Adresse,
  eingefrorenem Betrag oder Veto einer Übertragungsregel ausgeführt. Die Ausnahme ist an die aufgerufene
  Funktion gebunden, sodass ein Regelmodul, das während einer Korrektur erneut in den Token eintritt, nichts
  davon erhält.
- **Übertragungsregeln** sind ERC-7984-Hook-Module (`installModule`), zum Beispiel OpenZeppelins
  `ERC7984BalanceCapHookModule`. Sie ersetzen die frühere Schnittstelle `IConfidentialCompliance`.

---

## Der Ver- und Entschlüsselungszyklus – wer was tut { #status }

| Akteur | Aktion | Wie | Status |
|---|---|---|---|
| Anleger | Eigenen Saldo aufdecken | Browser: `FheClientService.userDecrypt` (die Wallet signiert eine Entschlüsselungsberechtigung) | In `frontend-customer` umgesetzt |
| Anleger | Vertrauliche Übertragung | Browser: `FheClientService.encrypt64`, dann reicht die Wallet `confidentialTransfer` ein | In `frontend-customer` umgesetzt |
| Emittent | Vertrauliche Ausgabe | Das Backend verschlüsselt über den Sidecar `zama-relayer` und reicht ein: `POST .../issuer/mint-confidential` | Umgesetzt |
| Emittent | Salden der Inhaber aufdecken | Browser, als registrierter Viewer | In `frontend-customer` umgesetzt |
| Betreiber | Entschlüsselung ohne Browser zum Abgleich | Der eigene Viewer-Schlüssel des Sidecars: `GET .../confidential-reconciliation` | Umgesetzt |
| Betreiber / Prüfer | Mit eigener Wallet aufdecken und abgleichen | `frontend-operator`, Reiter **Confidential Balances** | Umgesetzt |
| Betreiber | Zwangsvernichtung (§26) | `POST .../admin/force-burn-confidential` | Umgesetzt |
| Betreiber | Zwangsübertragung (§24), `CONF_ERC3643` | `POST .../admin/confidential-forced-transfer` | Umgesetzt |
| Betreiber | Pausieren, Adresse sperren und entsperren, `CONF_ERC3643` | `.../admin/confidential-pause`, `-unpause`, `-freeze`, `-unfreeze` (der generische Freeze wird ebenfalls dorthin geleitet) | Umgesetzt |
| Betreiber | Verschlüsselten Betrag einfrieren, Adresse wiederherstellen, Regelmodule installieren | nur Vertragsfunktionen | Kein API-Endpunkt |
| Aufsicht | Öffentliche Offenlegung des Gesamtangebots | on-chain `requestSupplyDisclosure` / `fulfillSupplyDisclosure` | Mit Foundry gegen Mocks der Host-Verträge getestet; kein API-Endpunkt |
| — | Vertraulicher Zahlungsweg (verschlüsselte Beträge im Geld-Leg der DvP) | — | Nicht umgesetzt |

**Was gegen Zamas Live-Testnetz erprobt wurde** (2026-11-28, synthetische Daten): `/v1/encrypt-input` des
Sidecars und die Verschlüsselung des Browser-Clients lieferten jeweils ein Chiffrat-Handle mit seinem
Input-Proof; in einem Headless-Browser unter der Content-Security-Policy der Portale verlangte eine
Entschlüsselungsanfrage von der Wallet eine Berechtigungssignatur und wurde für ein Konto ohne
ACL-Freigabe korrekt abgelehnt. **Nicht erprobt:** ein bereitgestellter vertraulicher Token; es wurde also
auf keinem Live-Netz eine Transaktion in einen Block aufgenommen und kein freigegebener Saldo
entschlüsselt. Die Verträge werden gegen Klartext-Mocks der Host-Verträge getestet
(`contracts/test/mocks/MockFhevm.sol`).

---

## Einen vertraulichen Vermögenswert bereitstellen { #deploying-a-confidential-asset }

1. Stellen Sie die Factory auf einer Chain mit Zamas fhEVM bereit:
   `forge script script/DeployConfidentialFactory.s.sol --rpc-url $ETH_SEPOLIA_RPC --broadcast`
   (sie übernimmt die Adressen der Host-Verträge aus `ZamaConfig`).
2. Setzen Sie `registerwerk.contracts.confidential-factory.<chain>` auf ihre Adresse und
   `.confidential-operator-viewer.<chain>` / `.confidential-auditor-viewer.<chain>` auf die eigens dafür
   vorgesehenen, nur zum Entschlüsseln berechtigten Viewer-Adressen.
3. Richten Sie für `CONF_ERC3643` eine T-REX-`IdentityRegistry` ein und setzen Sie
   `registerwerk.contracts.confidential-identity-registry.<chain>`; ist sie nicht gesetzt, schlägt die
   Bereitstellung fehl.
4. Starten Sie den Sidecar (`docker compose --profile confidential up`) mit dem envelope-verschlüsselten
   Schlüssel des Betreiber-Viewers und richten Sie das Backend darauf aus
   (`registerwerk.zama.relayer-url`). Siehe
   [Betreiber: Vertrauliche Token](../operator/blockchain/confidential-tokens.md).
5. Geben Sie den Vermögenswert als `CONF_ERC20` oder `CONF_ERC3643` auf `ETHEREUM` oder `POLYGON` aus.

Zur Konfiguration der Infrastruktur siehe [Vertrauliche EVM](../blockchains/confidential-evm.md).
