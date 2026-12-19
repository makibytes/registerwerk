---
title: Vertrauliche EVM (Zama fhEVM)
description: Auf welchen Chains die vertraulichen Verträge von Registerwerk tatsächlich laufen und welche Infrastruktur sie benötigen.
---

# Vertrauliche EVM (Zama fhEVM) { #confidential-evm-zama-fhevm }

Die vertraulichen Verträge von Registerwerk (`ConfidentialERC20`, `ConfidentialERC3643`) implementieren
**ERC-7984** auf **Zamas** fhEVM. Festgelegte Versionen:

| Bestandteil | Paket | Version |
|---|---|---|
| Solidity-FHE-Bibliothek | `@fhevm/solidity` (mit `encrypted-types` 0.0.4) | 0.13.4 |
| Basisverträge der Token | `@openzeppelin/confidential-contracts` | 0.5.3 |
| Sidecar- und Browser-SDK | `@zama-fhe/sdk` | 3.9.0 |

Die Vertragspakete sind in `contracts/package-lock.json` per Integritäts-Hash festgelegt; führen Sie vor
dem Bauen `npm ci` in `contracts/` aus. `@zama-fhe/sdk` ersetzt `@zama-fhe/relayer-sdk`, das Zama nicht
mehr unterstützt.

---

## Konfigurierter Chain-Umfang { #configured-chain-scope }

| Chain | Verhalten von Registerwerk |
|---|---|
| Ethereum, Polygon (und deren Testnetze) | Eine vertrauliche Bereitstellung wird angenommen, wenn die Factory des Netzes konfiguriert ist und die Chain die [Glamsterdam-Prüfung](../platform/glamsterdam.md) besteht. |
| Andere `Chain`-Werte | Eine vertrauliche Bereitstellung wird abgelehnt. |

Maßgeblich ist die Allowlist `AssetDeploymentService.FHEVM_CHAINS`. Die FHE im Browser funktioniert in den
Portalen nur auf Sepolia und Polygon Amoy: Zamas Mainnet-Relayer benötigt einen API-Schlüssel, der auf
einem Server bleiben muss.

---

## Infrastruktur konfigurieren { #configuring-the-infrastructure }

Jede Adresse eines FHEVM-Host-Vertrags wird injiziert:

```solidity
// EwpgConfidentialBase.FhevmInfra — passed to each token by EwpgConfidentialFactory
struct FhevmInfra {
    address aclAddress;
    address coprocessorAddress;   // the FHEVMExecutor
    address kmsVerifierAddress;
}
```

1. Stellen Sie `EwpgConfidentialFactory` mit `script/DeployConfidentialFactory.s.sol` bereit, das die
   Adressen der Zielchain aus Zamas `ZamaConfig` liest. `setFhevmInfra` ändert sie später.
2. Setzen Sie `registerwerk.contracts.confidential-factory.<chain-identifier>` auf die Factory-Adresse
   (`ethereum-testnet`, `polygon-mainnet`, …).
3. Setzen Sie für `CONF_ERC3643` `registerwerk.contracts.confidential-identity-registry.<chain-identifier>`
   auf eine bereitgestellte T-REX-`IdentityRegistry`. Die Factory revertiert bei der Nulladresse.
4. Setzen Sie `registerwerk.contracts.confidential-operator-viewer.<chain-identifier>` und
   `.confidential-auditor-viewer.<chain-identifier>` auf die eigens dafür vorgesehenen, nur zum
   Entschlüsseln berechtigten Viewer-Adressen des Betreibers und eines Prüfers. Sie werden vom ersten
   Block an Viewer jedes auf dieser Chain bereitgestellten vertraulichen Tokens.

---

## Wer entschlüsseln darf – das Viewer-ACL-Modell { #who-can-decrypt-the-viewer-acl-model }

Siehe [Vertrauliche Token](../token-standards/confidential.md#who-can-decrypt-what-the-viewer-acl-model).
Kurz: Ein Inhaber kann seinen eigenen Saldo entschlüsseln; eine kleine Viewer-Gruppe des Registers kann
jedes Handle entschlüsseln, das entsteht, während sie Viewer ist. Das ist an einer Stelle umgesetzt, in
`EwpgConfidentialBase`.

---

## Entschlüsselung – drei Wege { #decryption-three-paths }

- Die **Nutzerentschlüsselung** (ein Inhaber deckt seinen eigenen Saldo auf oder ein Viewer einen
  beliebigen) läuft vollständig auf dem Client. Die verbundene Wallet signiert eine
  Entschlüsselungsberechtigung, und die `@zama-fhe/sdk`-Instanz im Browser spricht mit Zamas Relayer
  (`FheClientService` in beiden Portalen). Das Ergebnis wird verschlüsselt an ein
  **ML-KEM**-Transportschlüsselpaar (post-quantensicher) übertragen, das der Browser nur im Speicher hält,
  höchstens einen Tag lang. Das Backend sieht den Klartext nie.
- **Entschlüsselung durch den Betreiber ohne Browser** (Abgleich): Der Sidecar `zama-relayer` besitzt
  einen eigenen, nur zum Entschlüsseln berechtigten Viewer-Schlüssel, niemals eine Wallet, die
  Transaktionen signiert. Siehe `ConfidentialBalanceReconciliationService`.
- **Öffentliche Entschlüsselung** (`requestSupplyDisclosure` / `fulfillSupplyDisclosure`): Das Register
  markiert das Handle des Gesamtangebots als öffentlich entschlüsselbar; jeder kann Klartext und
  KMS-Beweis vom Relayer abrufen und beides einreichen, und der Vertrag prüft die KMS-Signaturen mit
  `FHE.checkSignatures`. Die Foundry-Tests verwenden Klartext-Mocks der Host-Verträge
  (`contracts/test/mocks/MockFhevm.sol`, die einen vereinfachten Digest signieren, nicht den echten nach
  EIP-712).

Die FHE-Chiffrate und der Entschlüsselungstransport sind gitterbasiert. Die **Signaturen** von Wallet,
Input-Proof und KMS verwenden weiterhin secp256k1 und sind nicht quantensicher.

---

## Der Sidecar { #the-sidecar }

`zama-relayer/` ist Registerwerks eigener Node-Dienst um `@zama-fhe/sdk`; es gibt ihn, weil Zama keinen
JVM-Client veröffentlicht. Die Portale sprechen direkt mit Zama und nutzen ihn nie. Aktivieren Sie ihn mit
`docker compose --profile confidential up`; die Variablen sind im Abschnitt „Confidential tokens“ von
`.env.example` dokumentiert.

### Content-Security-Policy im Browser { #browser-content-security-policy }

Die Portale erlauben `connect-src` zu genau zwei Zama-Hosts: dem Testnet-Relayer
(`relayer.testnet.zama.org`) und dem S3-Bucket, auf den er für den öffentlichen FHE-Schlüssel und die CRS
verweist. Verschiebt Zama diesen Bucket, funktioniert die Verschlüsselung im Browser erst wieder, wenn die
nginx-Konfiguration angepasst ist (`v2/keyurl` am Relayer nennt den aktuellen). Bei der ersten Nutzung
prüft das SDK, ob `blob:`-Worker und `data:`-Abrufe möglich sind. Die Richtlinie verweigert beides, das SDK
weicht aus, und die Browser-Konsole zeigt zwei CSP-Meldungen; das ist zu erwarten.

Siehe [Vertrauliche Token](../token-standards/confidential.md) für die Statusmatrix und
[SPL-2022 Confidential Transfer](../token-standards/spl-2022.md) für das Solana-Gegenstück, das andere
Kryptografie verwendet und keinen Code damit teilt.
