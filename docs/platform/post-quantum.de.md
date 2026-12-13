---
title: Post-Quanten-Kryptografie
description: Was in Registerwerk einen Quantencomputer oder einen Bruch von RSA und elliptischen Kurven überstehen würde, was nicht, und was zu konfigurieren ist.
---

# Post-Quanten-Kryptografie { #post-quantum-cryptography }

!!! note "KI-Übersetzung"
    Diese Seite wurde von einer KI aus dem Englischen übersetzt und nicht von einer Person geprüft. Maßgeblich ist die
    [englische Fassung](post-quantum.md).

Ein großer Quantencomputer würde die heute genutzten Public-Key-Verfahren (RSA und elliptische Kurven) brechen,
symmetrische Chiffren und Hashfunktionen aber nur schwächen. Ein rein mathematischer Bruch von RSA oder elliptischen
Kurven hätte dieselbe Wirkung, möglicherweise ohne Vorwarnung. Daraus folgen zwei Risiken:

- **Jetzt mitschneiden, später entschlüsseln.** Heute aufgezeichneter Datenverkehr oder gespeicherte Daten könnten
  später entschlüsselt werden. Das betrifft Verbindungen und das Verpacken von Schlüsseln.
- **Fälschen.** Wer ein Signaturverfahren bricht, kann als dessen Schlüsselinhaber unterschreiben und auch Signaturen
  erzeugen, die alt aussehen. Das zählt für On-Chain-Befugnisse und für Nachweise, die über Jahre vertrauenswürdig
  bleiben müssen.

!!! warning "Die kurze Antwort"
    Registerwerks eigene Prüfnachweise, Token und Secrets sind hybrid oder symmetrisch geschützt. **Die Wallets der
    Inhaber und, sofern Sie das Registry-Smart-Account nicht einrichten, die On-Chain-Befugnisse des Betreibers sind es
    nicht**: Die Chains prüfen Signaturen auf elliptischen Kurven. Auch TLS-Zertifikate, PDF-Signaturen, die
    Kundenanmeldung und die Signatur der Releases sind klassisch. Dies ist eine technische Bestandsaufnahme, keine
    Zertifizierung.

Wie sich die Wahl des Algorithmus ändern lässt, beschreibt [Krypto-Agilität](crypto-agility.md), die generierte Liste
der Algorithmen das [Kryptografie-Inventar](../compliance/crypto-inventory.md), und was bei einem Bruch zu tun ist das
[Playbook](../operator/security/algorithm-break-playbook.md).

## Registerwerks eigene Daten { #registerwerks-own-data }

| Verwendung | Algorithmus | Stand |
|---|---|---|
| Signaturen der Audit-Zeilen, -Anker und -Exporte | hybrid Ed25519 + ML-DSA-65 (FIPS 204), beide müssen gelten | post-quantensicher; hybrid, damit ein Fehler in nur einem Verfahren nicht genügt. Eine zweite Post-Quanten-Familie (SLH-DSA, FIPS 205) kann [per Richtlinie ergänzt](crypto-agility.md#purposes-and-policy) werden |
| Audit-Hashkette, Digests von Ankern und Exporten | SHA-384 | quantenresistent |
| Ort der Signaturschlüssel | Seed aus der Umgebung (Entwicklung), PKCS#11-3.2-Token, AWS KMS, Cloud KMS | [PKCS#11](../operator/security/pkcs11-signing-keys.md)- und [KMS](../operator/security/kms-signing-keys.md)-Schlüssel |
| Wallet-Keystores, TOTP-, Webhook- und Travel-Rule-Secrets | AEAD-Umschlag (AES-256-GCM laut Richtlinie) mit zufälligem Datenschlüssel | quantenresistent |
| Verpacken der Datenschlüssel | symmetrische Schlüssel in AWS KMS und Cloud KMS; Azure `A256KW` (benötigt Managed HSM); Entwicklungsschlüssel mit HKDF-SHA-384 | quantenresistent |
| Ruhender Schlüssel des Zama-Relayers | AEAD unter einem mit HKDF-SHA-384 abgeleiteten Schlüssel | quantenresistent |
| Registerwerks Token (Sitzung, Step-up, Vier-Augen) | HS512 | quantenresistent |
| Nachrichtenauthentifizierung für Webhooks und Travel Rule | HMAC-SHA-256 | quantenresistent |
| Datenbank-Backups im Objektspeicher | AES-256 im Ruhezustand, [je nach Einstellung](../operator/maintenance/backups.md) | quantenresistent |

## Auf der Chain { #on-chain }

Welche Signaturen geprüft werden, entscheidet die Chain. Ein Vertrag kann für sich selbst entscheiden; dort hat
Registerwerk auf EVM-Chains eine Wahl.

| Signatur | Verfahren | Nach einem Bruch elliptischer Kurven |
|---|---|---|
| Transaktionen einer gewöhnlichen Betreiber-Wallet (EVM) | secp256k1 | fälschbar: jede Rolle, die der Schlüssel hält |
| Operationen des [Registry-Smart-Accounts](../operator/security/registry-smart-account.md) | secp256k1 **und** SLH-DSA-SHA2-128s | hält, solange SLH-DSA hält |
| Claims, die der `RegistryClaimIssuer` des Accounts festhält | keine je Claim, die Operation des Accounts hält sie fest | wie das Account |
| Für einen ONCHAINID-`ClaimIssuer` signierte Claims (ERC-3643) | secp256k1 | fälschbar |
| Gutscheine für Gas-Sponsoring | `EwpgPaymaster` akzeptiert jeden ERC-7913-Signierer; das Backend signiert mit secp256k1 | fälschbar |
| Zustimmung und Nachweise von Wallets (`OrgRegistry`, dApp-Manifeste, Travel Rule) | ECDSA oder die eigene Prüfung des Wallet-Vertrags (ERC-1271) | wie die Wallet |
| Token-Permits (EIP-2612, vom Beispiel-Bond-Desk genutzt) | ECDSA; der Standard kennt keine Vertragssignatur | wie der Schlüssel des Inhabers |
| Passkey-Account (`EwpgPasskeyAccount`, Referenzvertrag, den das Backend nicht nutzt) | WebAuthn P-256 und ein Guardian-Schlüssel | fälschbar |
| Wallets der Inhaber | Verfahren der Chain | fälschbar: [Inhaber umziehen](../operator/customers/key-migration.md) |
| Solana- und Stellar-Konten | Ed25519 (die Adresse ist der öffentliche Schlüssel) | fälschbar |
| Starknet-Konten | STARK-Kurve | fälschbar |
| Canton | Schlüssel des Participants | Entscheidung des Participants |
| Vertrauliche Token (Zama) | Verschlüsselung gitterbasiert; Entschlüsselungs-Permits ECDSA | Verschlüsselung hält, Permits nicht |

!!! warning "Das Smart Account hat Grenzen"
    Sein SLH-DSA-Prüfvertrag ist Registerwerks eigener, und **kein Dritter hat ihn geprüft**; jede Operation kostet rund
    0,8 Millionen Gas mehr. Das Account schützt die an es übergebenen Rollen, nicht die Wallets der Inhaber, nicht die
    beim alten Schlüssel belassenen Rollen und keine Verträge, die eine Adresse beim Deployment festschreiben.

Im Modell von Registerwerk ist das Register, nicht die Chain, der rechtliche Nachweis: Positionen auf einer
betroffenen Chain können über die Korrekturwege zu §§ 24 und 26 eWpG gesperrt, berichtigt und neu ausgegeben werden.
Ob eine solche Berichtigung rechtliche Wirkung hat, hängt von Betreiber, Instrument und Rechtsordnung ab
([eWpG-Hinweise](../legal/ewpg.md)).

## Verbindungen { #connections }

TLS 1.3 mit der hybriden Gruppe `X25519MLKEM768` (X25519 und ML-KEM, FIPS 203) schützt mitgeschnittenen Verkehr. Beide
Seiten müssen sie unterstützen.

| Verbindung | Stand |
|---|---|
| Backend zu anderen Diensten über TLS (RPC-Knoten, KMS, Key Vaults, SMTP, Datenbank) | wird von Java 25.0.5 sowie den Netty- und gRPC-Stacks der Cloud-SDKs ohne Konfiguration zuerst angeboten. Genutzt wird sie, wenn die Gegenseite sie unterstützt. Ein Test schlägt fehl, falls eine Abhängigkeit sie nicht mehr anbietet |
| Backend zu einem SFTP-Server (aufsichtliche Meldungen) | hybrider SSH-Schlüsselaustausch (`sntrup761x25519`, `mlkem768x25519`) wird zuerst angeboten |
| Zama-Relayer und andere Node-26-Dienste | Node bietet sie standardmäßig zuerst an |
| Browser zu Ihrem TLS-Endpunkt | der Server braucht OpenSSL 3.5, BoringSSL oder Go 1.24 (oder neuer); aktuelle Browser bieten sie an |
| Kong 3.9.4 (`:8443`) | **nicht verfügbar** (OpenSSL 3.2). Öffentliches TLS vor Kong terminieren |
| PostgreSQL | **nur wenn konfiguriert**, siehe unten |
| Zwischen den Containern eines Compose-Stacks oder Clusters | unverschlüsseltes HTTP; eine Verschlüsselung ist eine Entscheidung zum Service Mesh |

Die Container-Images von Registerwerk liefern unverschlüsseltes HTTP aus. TLS endet an Ihrem Ingress, Load Balancer
oder Reverse Proxy; dort bekommt der Browserverkehr die hybride Gruppe oder eben nicht. Einen Endpunkt prüfen Sie mit
OpenSSL 3.5 oder neuer:

```bash
echo | openssl s_client -connect <host>:443 -groups X25519MLKEM768 -brief
# expected: "Negotiated TLS1.3 group: X25519MLKEM768"
```

Falls Sie `ssl_ecdh_curve` (nginx) oder `ssl-ecdh-curve` (ingress-nginx) festlegen, setzen Sie `X25519MLKEM768` an die
erste Stelle; eine Liste ohne sie entfernt die Post-Quanten-Gruppe. Das Backend-Image wird aus einem beweglichen Tag
gebaut (`eclipse-temurin:25-jre-alpine`): Bauen Sie mit `--pull`, damit kein älteres Java aus dem Cache verwendet wird.

### PostgreSQL { #postgresql }

PostgreSQL 18 bietet nur klassische Gruppen an, solange `ssl_groups` nichts anderes sagt.

Für den Compose-Stack erzeugt ein optionales Overlay eine private CA, schaltet TLS mit der hybriden Gruppe an erster
Stelle ein und lässt das Backend Zertifikat und Hostnamen prüfen:

```bash
docker compose -f docker-compose.yml -f docker-compose.pgtls.yml up --build
```

Setzen Sie dazu `MONITORING_DB_SSLMODE=require` für den Monitoring-Stack. Andernorts setzen Sie am Server
`ssl_groups=X25519MLKEM768:X25519:prime256v1` (er braucht OpenSSL 3.5) und geben dem Backend
`DB_URL=jdbc:postgresql://<host>:5432/registerwerk?sslmode=verify-full&sslrootcert=<CA-Datei>`. Für CloudNativePG
siehe `deploy/helm/registerwerk/examples/cnpg-cluster.yaml`. Eine verwaltete Datenbank bietet, was ihr Anbieter
bietet; mit dem Cloud SQL Auth Proxy ist die Verbindung jenseits des Pods die des Proxys.

## Zertifikate, Dokumente, Anmeldung und Releases { #certificates-documents-sign-in-and-releases }

Diese bleiben klassisch, bis die Plattform, die sie vorgibt, sich ändert.

| Verwendung | Algorithmus | Worauf gewartet wird |
|---|---|---|
| TLS-Zertifikate, Travel-Rule-mTLS | RSA oder ECDSA | öffentliche Zertifizierungsstellen und Browser. Sie authentisieren zum Verbindungszeitpunkt, ein späterer Bruch legt also keinen aufgezeichneten Verkehr offen |
| [Registerauszüge und -bescheinigungen (PDF)](../operator/security/document-signing.md) | standardmäßig ECDSA P-384, PAdES bis B-LTA | PDF-Leseprogramme und eIDAS, die ML-DSA akzeptieren. Ein Dokument lässt sich stattdessen [gegen das Register prüfen](../operator/security/document-signing.md#checking-a-statement-against-the-register) |
| Kundenanmeldung | RS256 | Microsoft Entra ID oder Ihr Identitätsanbieter. `ENTRA_ENABLED=false` fällt auf die eingebaute Anmeldung zurück |
| Authenticator-Codes (TOTP) | HMAC | nicht betroffen: ein Hash mit Schlüssel |
| Chaincache-API-Token | HMAC | nicht betroffen |
| Container-Images, SBOM und Helm-Charts eines Releases | cosign keyless: **ECDSA-P-256**-Zertifikate und Log-Signaturen von Sigstore | dass Sigstore Post-Quanten-Signaturen einführt. Bis dahin die Digests des Ausgerollten festhalten |

## Was zu beobachten ist { #roadmap-to-watch }

- **Ethereum**: Entwürfe ergänzen Precompiles für Post-Quanten-Signaturen (EIP-8051 für ML-DSA, EIP-8052 für Falcon).
  Das Registry-Account benennt seinen Prüfvertrag als Adresse, sodass ein neuer den jetzigen ersetzen kann, ohne eine
  Rolle zu verschieben.
- **Solana, Stellar, Starknet, Canton**: Registerwerk übernimmt, was die Chains ausliefern. Das
  [Fähigkeitsregister der Chains](crypto-agility.md#chain-capabilities) hält fest, was je Chain geplant oder möglich
  ist.
- **PDF-Signaturen, Zertifikate, Identitätsanbieter, Sigstore**: sobald sie Post-Quanten-Algorithmen akzeptieren.
