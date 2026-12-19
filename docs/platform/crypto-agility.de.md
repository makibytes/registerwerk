---
title: Krypto-Agilität
description: Wie Registerwerk kryptografische Algorithmen per Richtlinie wählt, mit mehreren Algorithmen zugleich signiert, Schlüssel rotiert, ohne alte Nachweise zu entwerten, und einen Algorithmus abschaltet.
---

# Krypto-Agilität { #crypto-agility }

!!! note "KI-Übersetzung"
    Diese Seite wurde von einer KI aus dem Englischen übersetzt und nicht von einer Person geprüft. Maßgeblich ist die
    [englische Fassung](crypto-agility.md).

Registerwerk verdrahtet seine Algorithmen nicht fest. Das Modul `crypto` trifft die Wahl: Aufrufer nennen einen
**Zweck** (eine Audit-Zeile, ein Sitzungstoken, ein ruhendes Secret), und das Modul liefert den Algorithmus, den die
Richtlinie des Betreibers dafür nennt. Alles, was es erzeugt, gibt an, welcher Algorithmus und welcher Schlüssel es
erzeugt haben, sodass eine Änderung der Richtlinie vorhandene Daten nie unbrauchbar macht.
[Post-Quanten-Kryptografie](post-quantum.md) beschreibt, was heute quantenresistent ist; diese Seite beschreibt den
Mechanismus, mit dem sich die Wahl ändern lässt.

!!! warning "Status"
    Der **Audit-Trail**, Registerwerks **Token**, **ruhende Secrets**, **Register-PDFs**, **Travel-Rule**-Signaturen und
    gespeicherte Such-Digests laufen über das Modul. **Betreiber-Wallets** halten Rollen und Schlüssel je Chain; nur das
    [Registry-Smart-Account](../operator/security/registry-smart-account.md) signiert mit zweien davon. Auch
    Webhook-Signaturen laufen über das Modul, wobei ihr `v1`-Schema HMAC-SHA-256 festlegt. Gespeicherte Inhalts-Digests
    sind noch nicht mit ihrem Algorithmus gekennzeichnet. Für eine noch nicht umgestellte Verwendung ändert eine Richtlinieneinstellung nichts
    ([was dies nicht leistet](#what-this-does-not-do)).

## Wie alles zusammenhängt { #how-it-fits-together }

| Teil | Was er tut | Wo |
|---|---|---|
| Algorithmenregister und Richtlinie | Kennungen, Zustände, was jeder Zweck erzeugt und akzeptiert | `crypto/api`, `registerwerk.crypto.*` |
| Signieren, Prüfen, Umschlagverschlüsselung, Digests, MACs | Der einzige Weg, ein kryptografisches Primitiv zu erzeugen | `crypto/api`, `crypto/internal` |
| Schlüsselregister | Öffentliche Schlüssel, ihr Zustand und ein Verweis auf den privaten Schlüssel | Tabelle `crypto_key` |
| Schlüsselquellen | Öffnen einen privaten Schlüssel: Seed aus der Umgebung, PKCS#11-Token, AWS KMS, Cloud KMS | `crypto/internal`, `audit/internal` |
| Signaturschranke | Verweigert On-Chain-Signaturen eines `BROKEN`-Algorithmus | `crypto`, `wallet` |
| Chain-Fähigkeiten | Was jede Chain prüfen kann | Modul `chain` |

## Algorithmen, Zustände und der Notschalter { #algorithms-states-and-the-emergency-switch }

Jeder Algorithmus, den Registerwerk benennen kann, hat eine feste Kennung (`ml-dsa-65`, `ed25519`, `sha384`,
`hmac-sha512`, ...) und einen Zustand. Die vollständige Liste mit Vorgaben wird generiert:
[Kryptografie-Inventar](../compliance/crypto-inventory.md).

| Zustand | Bedeutung |
|---|---|
| `RECOMMENDED` | Für neue Daten bevorzugt |
| `ACCEPTED` | Solide und in Gebrauch |
| `DEPRECATED` | Wird noch geprüft; jede Nutzung wird gezählt und protokolliert |
| `BROKEN` | Wird nie erzeugt, und eine Signatur damit zählt für sich allein nie als Nachweis |

```properties
# The emergency switch: ECC-256 is no longer trusted.
registerwerk.crypto.algorithm-states.ed25519=BROKEN
registerwerk.crypto.algorithm-states.ecdsa-secp256k1=BROKEN
```

Einen Algorithmus für `BROKEN` zu erklären, löscht nichts. Neue Artefakte entstehen nicht mehr mit ihm, eine
Richtlinie, die noch mit ihm erzeugen würde, wird beim Start abgelehnt, und die Prüfung zählt ihn nicht mehr (siehe
unten). Manche Algorithmen sind nur benannt, weil eine Chain sie vorschreibt (`ecdsa-secp256k1`, `stark-ecdsa`,
`falcon-512`); das Backend im Prozess implementiert sie nicht, aber Richtlinie und Fähigkeitstabellen müssen sie
benennen können.

### Was BROKEN auf der Chain bewirkt { #what-broken-does-on-chain }

Eine Wallet kann ihren Algorithmus nicht wählen: Ein EVM-Konto signiert mit secp256k1, ein Solana-Konto mit Ed25519.
Deshalb passiert jede Signatur einer Betreiber-Wallet eine Schranke. Solange ihr Algorithmus `BROKEN` ist, lehnt die
Schranke sie ab, und die Anfrage erhält HTTP 409 mit Begründung; Adressen, Salden und Lesezugriffe funktionieren
weiter. Canton ist nicht betroffen: Der Participant hält diese Schlüssel und signiert.

Manches muss noch signiert werden, während ein Algorithmus unter Misstrauen steht, vor allem das Pausieren und
Einfrieren von Token. Dafür gibt es ein **Notfallfenster** (Break-Glass):
`POST /api/v1/admin/crypto/algorithm-overrides` (`REGISTRY_ADMIN` oder `COMPLIANCE_OFFICER`, Step-up und eine zweite
genehmigende Person) mit dem Algorithmus, einer Begründung und einer Dauer von höchstens
`registerwerk.crypto.break-glass.max-minutes` (Vorgabe 1440; `default-minutes` ist 60). Solange es offen ist, gehen
Signaturen dieses Algorithmus wieder durch, alle, jede gezählt und protokolliert. Je Algorithmus kann ein Fenster offen
sein; es schließt von selbst oder mit `DELETE .../algorithm-overrides/{id}`. Öffnen und Schließen sind Audit-Ereignisse.

`GET /api/v1/crypto/status` (jede angemeldete Person) sagt, ob etwas für gebrochen erklärt ist; Mitarbeitende sehen
zusätzlich die betroffenen Chains und die offenen Fenster. Beide Portale zeigen daraus ein Banner. Die Metriken
`registerwerk_crypto_algorithm_broken`, `registerwerk_crypto_override_active`, `registerwerk_crypto_blocked_total` und
`registerwerk_crypto_override_use_total` speisen die Alerts in `monitoring/alerts/crypto.yml`.

Solange ein Signaturverfahren der Inhaber BROKEN ist, öffnet jede Bewegung auf seinen Chains, die das Register nicht
selbst eingereicht hat, einen [Abweichungsfall](../operator/customers/key-migration.md#divergence-cases), und Inhaber,
deren Schlüsseln nicht mehr zu trauen ist, werden per [Schlüsselmigration](../operator/customers/key-migration.md) auf
neue Wallets umgezogen.

## Fähigkeiten der Chains { #chain-capabilities }

Welche Kontomodelle und Signaturverfahren eine Chain nutzen kann, sind Daten, kein Code. Das Fähigkeitsregister führt
je Chain Paare aus Kontomodell und Algorithmus mit einem Status:

| Status | Bedeutung |
|---|---|
| `ACTIVE` | Das Backend hat einen Adapter, und der Betreiber erlaubt es. Nur eine solche Wallet kann Vorgabe der Chain werden |
| `PLANNED` | Geplant: wird angezeigt, damit Betreiber sehen, was kommt |
| `POSSIBLE` | Denkbar, sobald die Chain es unterstützt |
| `DISABLED` | Vom Betreiber abgeschaltet |

Jede Chain erhält beim Start und beim Anlegen die Paare, die ihr Typ bekanntermaßen hat. `ACTIVE` sind das Konto, das
sie bereits hat (ein EOA mit secp256k1 auf EVM-Chains, das native Konto auf den übrigen), und auf EVM-Chains
`SMART_ACCOUNT_4337` mit `slh-dsa-sha2-128s`, das
[Registry-Smart-Account](../operator/security/registry-smart-account.md). Die übrigen Post-Quanten-Paare sind `PLANNED`
oder `POSSIBLE` und können nicht auf `ACTIVE` gesetzt werden, weil kein Adapter mit ihnen signiert.
`GET /api/v1/admin/chain-capabilities` listet sie mit dem Algorithmuszustand aus der Richtlinie;
`PUT /api/v1/admin/chain-capabilities/{id}` (`REGISTRY_ADMIN`, Step-up) ändert Status, Notiz und, bei einem
Starknet-Konto, den Class Hash. Dieser Class Hash ersetzt `registerwerk.chains.starknet.account-class-hash` für das
Deployment des Kontos der Chain; die Adresse einer Wallet wird weiterhin beim Anlegen der Wallet aus der
deploymentweiten Einstellung abgeleitet, und eine Abweichung wird beim Deployment abgelehnt.

## Zwecke und Richtlinie { #purposes-and-policy }

Ein Zweck hat eine **Produce**-Suite und eine Liste **akzeptierter** Suiten. Eine Suite wird `a+b` geschrieben: die
Algorithmen, die gemeinsam ein Artefakt schützen. Bei Signaturen signiert jeder Algorithmus der Suite, und jeder muss
sich prüfen lassen; bei Digest, MAC oder Chiffre hat eine Suite genau einen.

Ein Zweck kann nur mit einem Algorithmus erzeugen, für den er einen aktiven Schlüssel hat. Für den Audit-Trail bringt
der konfigurierte Signaturanbieter Ed25519 und ML-DSA-65 mit; jeder andere Algorithmus braucht einen Schlüssel in einem
Token oder KMS, der **zuerst** registriert und aktiviert wird (siehe [Schlüssel](#keys)), während noch die alte
Einstellung gilt. Das Backend verweigert den Start, wenn eine `produce`-Einstellung eines Audit-Zwecks einen Algorithmus
nennt, der nie einen aktiven Schlüssel hatte, weil nichts protokolliert werden könnte.

```properties
# New audit rows get two post-quantum signatures; rows signed under the old pair keep verifying.
# Needs an activated slh-dsa-sha2-128s key for audit-row.
registerwerk.crypto.purposes.audit-row.produce=ml-dsa-65+slh-dsa-sha2-128s
registerwerk.crypto.purposes.audit-row.accept=ml-dsa-65+slh-dsa-sha2-128s,ed25519+ml-dsa-65
registerwerk.crypto.purposes.audit-row.min-unbroken-pq-legs=1
```

- Die Produce-Suite wird immer akzeptiert. Ohne `accept`-Liste bleiben die Vorgaben akzeptiert; eine ausdrückliche Liste
  **zieht** jede nicht genannte Suite zurück.
- `min-unbroken-pq-legs` ist die Zahl der quantenresistenten, nicht `BROKEN` erklärten Teile, die eine Signatur braucht,
  um als Nachweis zu zählen.
- Schlüsselnamen werden ohne Rücksicht auf Groß-/Kleinschreibung, Binde-, Punkt- und Unterstriche verglichen, sodass
  jede Einstellung auch als Umgebungsvariable funktioniert.
- Ein Tippfehler stoppt den Start und nennt die Eigenschaft und die gültigen Werte; nichts fällt stillschweigend auf
  eine Vorgabe zurück.
- Der **Produktionsmodus** lehnt eine Richtlinie ab, in der langlebige Nachweise (Audit-Zeilen, Anker, Exporte) keinen
  ungebrochenen quantenresistenten Signaturteil haben, und jede Richtlinie, die mit einem `BROKEN`-Algorithmus erzeugen
  würde. Außerhalb der Produktion werden dieselben Befunde protokolliert. Die Ausnahme ist `claim-signature`: ONCHAINID
  prüft secp256k1 und nichts anderes; dies für `BROKEN` zu erklären wird deshalb nur protokolliert, und die
  [Signaturschranke](#what-broken-does-on-chain) verweigert stattdessen die Claims.

Die Vorgaben entsprechen dem, was der Code vor dem Modul tat, sodass seine Einführung von sich aus nichts ändert.

## Zusammengesetzte Signaturen { #composite-signatures }

Einfache und zusammengesetzte Signaturen nutzen denselben Container, `RWS2`:

```text
"RWS2" | purpose | n | n x ( algorithm code | key id | signature )
```

Jeder Teil signiert die Daten mit vorangestelltem Zweck und der **vollständigen Liste der Algorithmen**. Daraus folgt:

- ein aus einem Verbund herausgeschnittener Teil lässt sich nicht als eigenständige Signatur prüfen;
- eine für einen Zweck erzeugte Signatur lässt sich nicht für einen anderen prüfen;
- ein geändertes Byte in einem Teil macht die ganze Signatur ungültig (UND, nicht ODER).

Die Prüfung liefert eines von vier Ergebnissen:

| Ergebnis | Wann |
|---|---|
| `EVIDENCE` | Jeder Teil lässt sich prüfen; keiner ist abgekündigt, gebrochen oder kompromittiert |
| `DEGRADED_EVIDENCE` | Jeder Teil lässt sich prüfen, genug ungebrochene Teile bleiben, aber einer ist abgekündigt, gebrochen oder kompromittiert |
| `NOT_EVIDENCE` | Jeder Teil lässt sich kryptografisch prüfen, aber zu wenige ungebrochene Teile bleiben, um sich darauf zu stützen |
| `INVALID` | Fehlerhaft aufgebaut, falscher Zweck, eine von der Richtlinie nicht akzeptierte Suite oder ein Teil, der sich nicht prüfen lässt |

Bei `ed25519+ml-dsa-65` und für `BROKEN` erklärtem Ed25519 bleiben bestehende Signaturen also über ML-DSA Nachweis
(eingeschränkt); wird auch ML-DSA für gebrochen erklärt, zählen sie nicht mehr.

## Schlüssel { #keys }

Öffentliche Schlüssel, ihr Zustand und der Ort des privaten Schlüssels stehen in `crypto_key`. Eine Signatur nennt
ihren Schlüssel, sodass ein Schlüssel ersetzt werden kann, ohne das Signierte zu entwerten.

| Zustand | Signiert | Prüft | Zählt als Nachweis |
|---|---|---|---|
| `PENDING` | nein (nur eigene Nachweise: die Aktivierungs-Challenge und ein Zertifikatsantrag) | nein | - |
| `ACTIVE` | ja (einer je Zweck und Algorithmus) | ja | ja |
| `VERIFY_ONLY` | nein | ja | ja |
| `COMPROMISED` | nein | ja | **nein** |

- **Registrieren** (`POST /api/v1/admin/crypto/keys`): hält den öffentlichen Schlüssel (Base64
  SubjectPublicKeyInfo) und einen Verweis auf den privaten Schlüssel fest. Gespeichert werden nur Verweise, nie
  Schlüsselmaterial.
- **Aktivieren** (`POST /api/v1/admin/crypto/keys/{kid}/activate`, Step-up und eine zweite genehmigende Person): Bevor ein
  Schlüssel aktiv wird, wird seine private Hälfte geöffnet und signiert eine zufällige Challenge, die der registrierte
  öffentliche Schlüssel prüfen muss, sodass ein unerreichbarer oder ein falsch ausgewiesener Schlüssel nie aktiv wird.
  Der bisher aktive Schlüssel wird `VERIFY_ONLY`.
- **Als kompromittiert markieren** (`POST /api/v1/admin/crypto/keys/{kid}/compromise`, Step-up und eine zweite
  genehmigende Person, Begründung erforderlich): Der Schlüssel signiert nicht mehr, und seine Signaturen zählen nicht
  mehr. War er der aktive Schlüssel, **signiert für diesen Zweck und Algorithmus nichts, bis ein anderer Schlüssel
  aktiviert ist**. Das scheitert absichtlich geschlossen. Die Anfrage kann eine `replacementKid` nennen (einen
  `PENDING`-Schlüssel desselben Zwecks und Algorithmus), die im selben Schritt aktiviert wird. Für den Schlüssel der
  Audit-Zeilen ist das Pflicht: Der Eintrag über die Kompromittierung ist selbst eine Audit-Zeile und braucht einen
  Schlüssel, mit dem er signiert wird.
- **Zertifikat** (`POST /api/v1/admin/crypto/keys/{kid}/csr`, Step-up; dann `POST .../{kid}/certificate`, Step-up und
  eine zweite genehmigende Person): Ein Schlüssel, dessen Signaturen ein X.509-Zertifikat nennen (die Register-PDFs),
  erhält einen in seiner Verwahrung signierten Zertifikatsantrag, und die von der CA ausgestellte Kette wird nach
  Prüfungen angehängt (sie nennt diesen Schlüssel, jedes Zertifikat ist vom nächsten ausgestellt, jetzt gültig). Ein
  erneuertes Zertifikat ersetzt das alte; das Zertifikat gehört nicht zur Identität des Schlüssels. Siehe
  [signierte Registerdokumente](../operator/security/document-signing.md).
- Zeilen werden nie gelöscht, und die Identität eines Schlüssels kann sich nicht ändern: Ein Datenbank-Trigger lehnt es
  ab, und der Datenbank-Login der Anwendung hat kein `DELETE` auf der Tabelle. Jeder Schritt ist ein Audit-Ereignis, das
  die zweite genehmigende Person nennt.
- `GET /api/v1/public/crypto/keys` listet die öffentlichen Schlüssel mit ihrem Zustand, sodass eine Prüferin oder ein
  Prüfer Nachweise prüfen kann, ohne einem Datenbankabzug zu vertrauen. `GET /api/v1/admin/crypto/policy` zeigt die
  wirksame Richtlinie.
- Die Prüfung nutzt den gespeicherten öffentlichen Schlüssel im Prozess, sodass ein Ausfall von KMS oder HSM niemanden am
  Prüfen von Nachweisen hindert. Schlüsselabfragen werden 30 Sekunden zwischengespeichert: Auf einem anderen Knoten kann
  ein als kompromittiert markierter Schlüssel so lange weiter signieren.

Die private Hälfte wird von einer *Schlüsselquelle* geöffnet, die ein Modul für eine Art der Verwahrung beisteuert. Die
Anbieter der Audit-Signatur (Seed aus der Umgebung, AWS KMS, GCP KMS) sind Schlüsselquellen, ebenso ein
**PKCS#11-3.2-Token** (Anbieter `PKCS11`): ML-DSA-44/65/87, SLH-DSA-SHA2-128s/192s/256s, Ed25519 und ECDSA
P-256/P-384, für jeden Signaturzweck. Ein Schlüssel kann im Token erzeugt werden
(`POST /api/v1/admin/crypto/keys/generate`, Step-up) und wird dann als `PENDING` registriert; siehe
[Post-Quanten-Schlüssel in einem PKCS#11-Token](../operator/security/pkcs11-signing-keys.md). Schlüssel in **AWS KMS und
Cloud KMS** (Anbieter `AWS_KMS`, `GCP_KMS`: ML-DSA, SLH-DSA-SHA2-128s auf Cloud KMS, Ed25519, ECDSA) dienen ebenfalls
jedem Zweck; sie werden per Infrastrukturcode angelegt und per Verweis registriert, wobei das Backend den öffentlichen
Schlüssel aus dem KMS liest; siehe [Post-Quanten-Schlüssel in einem Cloud-KMS](../operator/security/kms-signing-keys.md).

## Schlüssel und Secrets rotieren { #rotating-keys-and-secrets }

| Was | Wie | Was mit dem alten passiert |
|---|---|---|
| Audit-Signaturschlüssel | Den neuen Schlüssel registrieren, dann aktivieren (Step-up und zweite Genehmigung) | Bleibt `VERIFY_ONLY`; alte Zeilen lassen sich weiter prüfen |
| Zertifikat der Dokumentsignatur | Zertifikatsantrag, dann die ausgestellte Kette hochladen ([signierte Registerdokumente](../operator/security/document-signing.md)) | Signierte Dokumente behalten ihr Zertifikat |
| Token-Secret (HS512) | Neues `JWT_DEV_SECRET`, das alte in `JWT_PREVIOUS_SECRETS` ([Runbook](../operator/security/token-key-rotation.md)) | Prüft, bis es entfernt wird |
| Schlüsselverschlüsselungsschlüssel (KEK) | [Re-Wrap-Job](../operator/security/kek-rotation.md) | Secrets werden auf die neue Version umgestellt |
| Schlüssel einer Betreiber-Wallet | Neue Wallet, dann die Rollenvorgaben verschieben ([Wallet-Schlüssel und Rollen](../operator/security/wallet-keys-and-roles.md)) | Behält die Vertragsrollen, bis sie übergeben sind |
| Schlüssel oder Prüfvertrag des Registry-Smart-Accounts | Die Rotation des Accounts oder sein [Wiederherstellungsschlüssel](../operator/security/registry-smart-account.md#recovery) | Aus dem Account entfernt; die Adresse bleibt |
| Peer-Schlüssel der Travel Rule | Ersetzen; für eine Überlappung werden beide akzeptiert ([Travel Rule](../compliance/travel-rule.md)) | Läuft nach der Überlappung aus |
| Wallet eines Inhabers | [Schlüsselmigration](../operator/customers/key-migration.md) | Eingefroren, von der Whitelist genommen |

Steht ein Algorithmus selbst in Zweifel, beginnen Sie mit dem
[Playbook](../operator/security/algorithm-break-playbook.md).

## Der Audit-Trail auf dem Modul { #the-audit-trail-on-the-module }

- **Signaturen.** Ab `canon_version` 4 geschriebene Zeilen tragen eine RWS2-Signatur: ein Teil je Algorithmus, jeder
  nennt den erzeugenden Schlüssel. Der Kettenhash ist dieselbe SHA-384-Kette wie bei Version 3; nur der
  Signaturcontainer unterscheidet sich. Anker sind ebenfalls RWS2. Zeilen der Version 3 lassen sich weiter prüfen, und
  beide können in einer Kette ineinandergreifen.
- **Rotation mitten in der Kette.** Ein neuer Schlüssel erzeugt neue Zeilen; der alte wird `VERIFY_ONLY`, und alte
  Zeilen lassen sich weiter gegen ihn prüfen, gefunden über die Schlüsselkennung. Vor dieser Änderung geschriebene Zeilen
  haben keine Kennung: Sie werden gegen jeden registrierten, nicht kompromittierten Schlüssel dieses Algorithmus geprüft,
  sodass eine Rotation nach dem Upgrade sie nicht bricht.
- **Start.** Die öffentlichen Schlüssel des konfigurierten Anbieters werden registriert. Der erste Schlüssel für Zweck
  und Algorithmus wird ohne Zeremonie aktiv. Ein *anderer* Schlüssel (etwa eine geänderte KMS-Schlüssel-ID) wird als
  `PENDING` registriert und bleibt es, bis er mit Step-up und zweiter Genehmigung aktiviert ist; bis dahin scheitert das
  Signieren geschlossen, und das Log nennt den zu aktivierenden Schlüssel. Der aus dem Seed abgeleitete
  Entwicklungsanbieter ist die Ausnahme, weil sich seine Schlüssel bei jedem Start ändern.
- **Herabstufung.** Eine Zeile mit `canon_version` 4, deren Signatur nicht RWS2 ist, ist ein Bruch; eine gekürzte oder
  umetikettierte Signatur kann also nicht als älteres Format durchgehen.
- **Nachweis.** Ein Teil, der mit einem als kompromittiert markierten Schlüssel oder einem `BROKEN`-Algorithmus erzeugt
  wurde, lässt sich noch prüfen, zählt aber nicht (auch in den älteren Formaten: eine reine Ed25519- oder RWH1-Signatur,
  deren Algorithmen alle `BROKEN` sind, zählt nicht). Eine Zeile braucht mindestens einen zählenden Teil und nach der
  Standardrichtlinie mindestens einen zählenden quantenresistenten Teil: Ein kompromittierter Ed25519-Schlüssel stuft die
  von ihm signierten Zeilen herab, und wird auch der ML-DSA-Schlüssel kompromittiert, zählen die nur von diesen beiden
  Schlüsseln signierten Zeilen nicht mehr als Nachweis.
- **Grenzen.** Ein Schlüssel, der *vor* dieser Änderung ersetzt wurde, lässt sich nicht aus der Datenbank
  wiederherstellen; mit ihm signierte Zeilen lassen sich nur prüfen, solange sein öffentlicher Schlüssel registriert ist.
  Registrieren Sie daher beim Upgrade eines Deployments, das Anbieterschlüssel rotiert hat, die ausgemusterten Schlüssel
  als `VERIFY_ONLY`. Ein kompromittierter Schlüssel lässt jede Altzeile scheitern, die er ohne Schlüsselkennung signiert
  hat, weil sich diese Zeilen nicht von Zeilen eines noch vertrauten Schlüssels unterscheiden lassen.
- **Erneuerung der Nachweise.** Eine regelmäßige Erneuerung signiert einen Hashbaum über alle Anker, die vorherige
  Erneuerung und die Kettenspitze mit den Algorithmen, die die Richtlinie jetzt erzeugt, mit Zeitstempel des
  Zeitstempeldienstes, und läuft sofort, wenn sich die Anker- oder Hash-Richtlinie ändert. Signaturen, die sich prüfen
  lassen, aber nicht mehr zählen, bleiben Nachweis, wo eine zuvor erstellte Erneuerung sie abdeckt; siehe
  [Erneuerung der Nachweise](audit-log.md#evidence-renewal).
- **Exporte.** Der signierte Export (`exportFormat=registerwerk-audit-export/4`) endet mit einer RWS2-Signatur unter dem
  Zweck `audit-export`, erzeugt durch dieselbe Richtlinie und dieselben Schlüssel. `scripts/verify-audit-export.mjs`
  prüft ihn außerhalb von Registerwerk gegen `GET /api/v1/public/crypto/keys` und wendet dieselben Nachweisregeln an
  (`--broken` erlaubt einer prüfenden Person, einen Algorithmus schon vor dem Betreiber als gebrochen zu behandeln). Ein
  Test hält Container und signierte Nachricht als Referenzvektoren in beiden Implementierungen fest.

## Token { #tokens }

Registerwerks eigene Token (HS512) nennen ihr Signatur-Secret in einem `kid`-Header und werden gegen einen
Schlüsselbund geprüft: das aktive `JWT_DEV_SECRET` plus die nur prüfenden `JWT_PREVIOUS_SECRETS`, sodass das Secret
ersetzt werden kann, ohne jemanden abzumelden ([Runbook](../operator/security/token-key-rotation.md)). Der
Bearer-Decoder berücksichtigt die Algorithmuszustände der Richtlinie: Ein Token, das mit einem für `BROKEN` erklärten
Algorithmus signiert ist (RS256, ES256, EdDSA, HS512), wird vor jeder Prüfung abgelehnt; das ist der Notschalter für die
Anmeldung. Der HMAC-Algorithmus des Chaincache-Tokens ist eine Einstellung (`CHAINCACHE_JWT_ALGORITHM`).

## Ruhende Secrets { #secrets-at-rest }

Kleine Secrets in Datenbankspalten (TOTP-Seeds, Schlüssel für Webhooks und Travel Rule, noch nicht zugestellte sichere
Links) werden als **Umschlag** versiegelt: Ein zufälliger 256-Bit-Datenschlüssel je Wert verschlüsselt ihn mit einem
AEAD-Verfahren, und der Schlüsselverschlüsselungsschlüssel der Plattform (ein KMS, ein HSM oder der
Entwicklungsschlüssel aus der Umgebung) verpackt diesen Datenschlüssel. Der Zweck `secret-at-rest` nennt das
AEAD-Verfahren, der Zweck `wallet-keystore` tut dasselbe für Software-Keystores der Wallets.

```properties
# New secrets use ChaCha20-Poly1305; AES-256-GCM values stay readable (the default accept list keeps them).
registerwerk.crypto.purposes.secret-at-rest.produce=chacha20-poly1305
# Write the earlier format while a node that only reads enc:v1 is still in the fleet; the default is v2.
registerwerk.crypto.envelope-write-format=v2
```

| Format | Gespeicherte Form | Was es über sich aussagt |
|---|---|---|
| `enc:v1:` | `u16 wrappedDekLen \| wrappedDek \| iv \| ciphertext+tag` | nichts: AES-256-GCM ist unterstellt |
| `enc:v2:` | `u16 aeadCode \| kekName \| kekVersion \| wrappedDek \| iv \| ciphertext+tag` | das AEAD-Verfahren (Registercode) sowie KEK-Anbieter und -Version, die den Datenschlüssel verpackt haben |

- Die **AAD** des Aufrufers (die Identität der Zeile: Benutzer-, Abonnement-, Peer-Kennung) wird in beiden Formaten
  authentisiert, sodass ein Wert nicht auf eine andere Zeile verschoben werden kann. Der Chiffrecode im Header wird nicht
  eigens authentisiert: Ein geänderter Code lässt die Entschlüsselung scheitern, statt die Chiffre zu wechseln.
- **`enc:v1` bleibt für immer lesbar.** Der KEK-Re-Wrap-Job ([Runbook](../operator/security/kek-rotation.md)) schreibt
  einen `v1`-Wert durch Umrahmen als `v2` neu, ohne das Secret zu entschlüsseln, und der nächtliche Job tut dies nach
  einem Upgrade.
- Ein `v2`-Wert, der **einen anderen KEK-Anbieter** als den konfigurierten nennt, wird im KEK-Status als
  `foreign:<provider>:<version>` gemeldet. Er lässt sich erst wieder öffnen, wenn dieser Anbieter erneut konfiguriert
  ist; Daten zwischen Anbietern zu verschieben, leistet der Re-Wrap-Job nicht.
- Eine für `BROKEN` erklärte Chiffre wird für **neue** Werte abgelehnt, alte Werte bleiben aber lesbar, damit sie neu
  verschlüsselt werden können; eine `accept`-Liste ohne eine Chiffre macht deren Werte unlesbar, verschlüsseln Sie also
  zuerst neu.
- Software-**Keystores** der Wallets haben ein eigenes Dateiformat, Version 3: AEAD-Verfahren, KEK-Anbieter und -Version
  werden festgehalten, und Typ und Pfad des Keystores werden authentisiert, sodass eine Keystore-Datei nicht auf eine
  andere Wallet kopiert oder von `raw` zu `evm` umetikettiert werden kann. Dateien der Version 2 (ohne AAD) werden
  weiterhin gelesen und vom Re-Wrap-Job als Version 3 neu geschrieben, der einzigen Stelle, an der ein Wallet-Schlüssel
  entschlüsselt und erneut versiegelt wird.
- Die neben einem Secret gespeicherte Schlüsselkennung (`app_user.totp_secret_kid`, `travel_rule_peer.key_kid`) ist jetzt
  die echte Schlüsselkennung des Anbieters (`AWS_KMS:<key id>`, `ENV_VAR_KEK:v2`), nicht nur dessen Name.
- Der KEK des Zama-Relayers folgt demselben Schema: HKDF-SHA-384 aus dem Hauptschlüssel, ein `RWK2`-Header mit dem
  Chiffrecode, der zugleich AAD ist. Ein Wert im früheren Relayer-Format wird noch gelesen, und eine Warnung bittet, ihn
  neu einzupacken (`npm run wrap-operator-key`).

## Nachrichtenauthentifizierung { #message-authentication }

Das Travel-Rule-Postfach benennt das Schema jeder Signatur: `v1=<hex>` ist HMAC-SHA-256 (ein bloßer Hex-Wert wird als
`v1` gelesen), und jedes andere MAC, das der Zweck `travel-rule-mac` akzeptiert, wird als seine Algorithmuskennung
geschrieben (`hmac-sha384=<hex>`). Ein Peer kann während der Umstellung mehrere Einträge senden, ein unbekanntes Schema
wird ignoriert, und ein für `BROKEN` erklärter Algorithmus verifiziert nie. Beim Ersetzen eines Peer-Schlüssels bleibt
der alte für eine Überlappung gültig (Vorgabe 24 Stunden,
`registerwerk.travel-rule.key-rotation-overlap-seconds`), sodass keine Seite im selben Augenblick wechseln muss; siehe die
[Travel-Rule-Seite](../compliance/travel-rule.md). Webhooks arbeiten bereits so (`v1=`-Einträge, einer je gültigem
Secret, während einer Überlappung der Secrets); ihr Signaturcode ruft HMAC noch selbst auf.

## Passwörter und zweiter Faktor { #passwords-and-the-second-factor }

**Passwort-Hashes** nennen ihr Schema: `{bcrypt}$2a$…` oder `{argon2}$argon2id$…`. `registerwerk.auth.password-hash`
(`REGISTERWERK_AUTH_PASSWORD_HASH`, Vorgabe `bcrypt`) entscheidet, in welchem Schema neue Hashes geschrieben werden;
jedes Schema bleibt lesbar, und ein Hash ohne Präfix ist der bcrypt-Hash, den die Spalte vor der Benennung der Schemata
enthielt. Bei einer erfolgreichen Anmeldung wird ein Konto, dessen Hash nicht im aktuellen Schema steht, aus dem eben
vorgelegten Passwort neu gehasht, per Compare-and-set, sodass eine gleichzeitige Passwortänderung nie überschrieben
wird; scheitert dies, scheitert die Anmeldung nicht. Argon2 belegt 16 MiB je Hash (Vorgaben von Spring Security v5.8);
dimensionieren Sie Anmeldebegrenzung und Heap danach, bevor Sie umstellen. Ein Konto, das sich nie wieder anmeldet,
behält seinen alten Hash, der so stark ist wie zuvor.

**Authenticator-Codes** (TOTP) laufen über den MAC-Dienst unter dem Zweck `totp`, und jede Registrierung hält das
HMAC-Verfahren fest, mit dem sie erstellt wurde (`app_user.totp_algorithm`; leer bedeutet SHA-1, wie bei jeder
Registrierung vor dieser Spalte). Neue Registrierungen nutzen den `produce`-Algorithmus der Richtlinie und setzen ihn in
die `otpauth://`-URI, sodass eine geänderte Richtlinie bereits eingerichtete Authenticator-Apps nicht bricht. Nur
`hmac-sha1`, `hmac-sha256` und `hmac-sha512` haben in Authenticator-Apps einen Namen. Die Vorgabe bleibt SHA-1: Google
Authenticator ignoriert `algorithm=` und rechnet immer mit SHA-1, sodass eine Registrierung mit einem anderen Hash dort
nie verifizieren kann. Erhöhen Sie ihn nur für App-Bestände, von denen Sie wissen, dass sie den Parameter beachten. Eine
Registrierung, deren Algorithmus die Richtlinie nicht mehr akzeptiert, wird mit der Aufforderung zum Zurücksetzen
abgelehnt; das Zurücksetzen löscht den Algorithmus.

Ein TOTP-Code ist ein Hash mit Schlüssel, ein gebrochenes ECC- oder RSA-Verfahren berührt ihn also nicht. Was er nicht
abdecken kann, ist ein gefälschtes Entra-Token: Der Step-up der Kunden im Entra-Modus ist der Kontext des Conditional
Access, und der eine für Kunden bestimmte Step-up-Weg ist die Rotation des Webhook-Secrets. Der Rückfall ist
`ENTRA_ENABLED=false` (siehe das [Playbook](../operator/security/algorithm-break-playbook.md)), was lokale Zugangsdaten
für die Konten braucht, die weiter funktionieren sollen.

## Digests { #digests }

Es gibt zwei Arten von Digests, die bewusst getrennt bleiben.

- **Feste Digests** (`crypto.api.Hashes`): der Schlüssel, unter dem ein gehashtes Token gesucht wird (Token für
  Benutzeraktionen, Onboarding und Impersonation-Übergabe), Idempotenz-Fingerabdrücke, Hashes zur Dublettenerkennung bei
  Screening und Ereignissen, der Body-Hash in einer Travel-Rule-Peer-Signatur, der SHA-384 eines signierten
  Audit-Exports, der Bindungsdigest einer Vier-Augen-Genehmigung. Ihr Algorithmus ist Teil einer gespeicherten Zeile,
  eines Leitungsformats eines Peers oder einer 15-minütigen Genehmigung und folgt daher nicht der Richtlinie; ihn zu
  ändern heißt, diese Zeilen oder Peers zu migrieren.
- **Richtlinien-Digests** (`DigestService`, Zweck `content-digest`): Ein Digest, der Nachweis über Inhalte ist, wird als
  gekennzeichneter `ContentDigest` geschrieben (`sha256:ab12...`, `sha384:...`); eine bloße Hex-Zeichenfolge aus 64
  Zeichen wird als SHA-256 gelesen.

Die gespeicherten Inhalts-Digests von Dokumenten, Term Sheets, Registerauszügen, Registerübertragungen,
Auszahlungsdigests, Repo-Konditionen und Zahlungsweg-Bestätigungen sind noch bloße SHA-256-Werte und laufen über
`Hashes`. Sie zu kennzeichnen ist eine Datenmigration (etwa ein Dutzend Spalten sind 64 oder 66 Zeichen breit, der
Term-Sheet-Hash kann aus einem On-Chain-Dokumentverweis gelesen werden, das Betreiberportal sendet den Auszahlungsdigest
zur Bestätigung einer Abwicklung zurück, und das Kundenportal zeigt den Hash der Repo-Konditionen). Deshalb steht dies
unten als offene Arbeit und wird nicht stillschweigend erledigt.

## Betreiber-Wallets: Schlüssel und Rollen { #operator-wallets-keys-and-roles }

Die On-Chain-Befugnis war früher ein Schlüssel je Chain: Dieselbe Adresse stellte die Verträge bereit, besaß die Token,
handelte als deren Agent, signierte ONCHAINID-Claims und bediente die Register des Ökosystems. Ein gefälschter Schlüssel
war damit eine gefälschte Gesamtbefugnis auf dieser Chain. Das Wallet-Modul trennt jetzt drei Dinge (Einzelheiten und
API unter [Wallet-Schlüssel und Rollen](../operator/security/wallet-keys-and-roles.md)):

- **Rollen.** Eine Chain hat je Rolle eine Vorgabe-Wallet (`DEPLOYER`, `TOKEN_ADMIN`, `TOKEN_AGENT`, `CLAIM_ISSUER`,
  `ECOSYSTEM_OPERATOR`, `PAYMASTER_VOUCHER`, `GAS_PAYER`), und jeder Signaturaufruf verlangt die Rolle, die er braucht.
  Eine Rolle, die niemand hält, scheitert geschlossen, statt den Schlüssel einer anderen Rolle zu leihen. Die Rollen für
  Claims, Ökosystem und Gutscheine können schon heute auf andere Wallets verschoben werden; Deployer, Owner und Agent
  wandern gemeinsam, weil die bereitgestellten Verträge sie an eine Registry-Adresse binden.
- **Schlüssel.** Eine Wallet hat eine Liste von Schlüsseln, jeder mit einer Algorithmuskennung des Registers, seiner
  Verwahrung und einem Zustand. Der Primärschlüssel spiegelt die Verwahrung der Wallet; Wiederherstellungs- und
  Mitsignierschlüssel (ein ML-DSA-Schlüssel in einem KMS, ein kalter Wiederherstellungsschlüssel) lassen sich daneben
  eintragen, mit Step-up und zweiter Genehmigung. Zu jedem Schlüssel wird der Algorithmuszustand aus der Richtlinie
  gezeigt, sodass ein Schlüssel mit `deprecated` oder `broken` je Wallet sichtbar ist.
- **Kontomodell.** `EOA`, `SMART_ACCOUNT_4337` und die nativen Konten der übrigen Chains. Das Smart Account ist das
  [Registry-Smart-Account](../operator/security/registry-smart-account.md): Ein secp256k1- und ein SLH-DSA-Schlüssel
  müssen gemeinsam signieren, und seine Schlüssel und sein Prüfvertrag können sich ändern, ohne eine Rolle zu
  verschieben. Ein offline gehaltener
  [Wiederherstellungsschlüssel](../operator/security/registry-smart-account.md#recovery) kann nach einer Verzögerung
  einen verlorenen Schlüssel ersetzen.

Dienste signieren über einen undurchsichtigen Signierer (`ChainSigner`): Sie übergeben, was die Chain als signierte
Bytes definiert, und bekommen die Signatur zurück; kein Code außerhalb des Wallet-Moduls kann noch einen Solana-,
Stellar- oder Starknet-Schlüssel lesen. Ed25519-Schlüssel können in einem PKCS#11-Token oder einem Cloud-KMS liegen
(`attach-key`), wodurch die Betreiberschlüssel für Solana und Stellar den Speicher der Anwendung verlassen.

Eingetragene Wiederherstellungsschlüssel und Mitsignierschlüssel gewöhnlicher Wallets wirken beim Signieren nicht mit:
Dafür müsste das Kontomodell der Chain sie prüfen (Solanas angekündigte Wiederherstellungsschlüssel etwa); das ist
offene Arbeit, siehe unten.

## Leitplanke { #guardrail }

`CryptoPrimitivesArchTest` verbietet, `MessageDigest`, `Signature`, `Mac`, `Cipher`, `KeyPairGenerator`, `KeyFactory`,
`KeyGenerator`, `SecretKeyFactory`, `KeyAgreement` oder `SecretKeySpec` außerhalb des Moduls `crypto` zu erzeugen. Die
bestehenden Aufrufstellen sind in `backend/src/test/resources/archunit_store` eingefroren; die Liste kann nur
schrumpfen.

Außerdem prüft die CI: Das generierte [Kryptografie-Inventar](../compliance/crypto-inventory.md) und sein
CycloneDX-CBOM stimmen mit dem Code überein; eine Übung startet das Backend mit für `BROKEN` erklärtem Ed25519 und prüft
den Audit-Trail; PKCS#11-Token und PDF-Signaturen werden gegen SoftHSM und den Validator EU DSS geprüft; und ein Test
schlägt fehl, wenn eine ausgehende Verbindung den [Post-Quanten-Schlüsselaustausch](post-quantum.md#connections) nicht
mehr anbietet.

## Was dies nicht leistet { #what-this-does-not-do }

- Es macht die Signaturen der Chains nicht quantenresistent. Was eine Chain prüft, ist ihre Entscheidung; siehe das
  [Playbook für gebrochene Signaturverfahren](../operator/security/algorithm-break-playbook.md).
- Es ändert kein vorhandenes Artefakt an Ort und Stelle. Jedes auf das Modul umgestellte Modul behält sein altes Format
  lesbar und wandelt es nur durch einen ausdrücklichen Job um (den KEK-Re-Wrap, eine Schlüsselrotation).
- Es kennzeichnet die gespeicherten Inhalts-Digests noch nicht (siehe [Digests](#digests)): `content-digest` heute zu
  ändern wirkt nur auf Code, der `DigestService` aufruft, und kein gespeicherter Dokument- oder Auszugs-Hash tut das.
- Es gibt Nur-Entra-Konten nicht vorab einen lokalen zweiten Faktor: Nach der Umstellung auf die eingebaute Anmeldung
  können sich die Kundenkonten anmelden, die bereits ein lokales Passwort haben (das Playbook enthält die Abfrage).
- Abgesehen vom Registry-Smart-Account signiert es mit keinem anderen Schlüssel als dem Primärschlüssel einer Wallet.
  Wiederherstellungs- und Mitsignierschlüssel gewöhnlicher Wallets werden eingetragen, gelistet und ausgemustert, und die
  Verträge sehen weiterhin eine Adresse je Rolle.
- Es holt Starknet-Schlüssel nicht aus dem Keystore: Kein HSM oder KMS implementiert die STARK-Kurve.
- Es verhindert keine außerhalb des Backends erzeugte Signatur: Ein `BROKEN`-Algorithmus hindert das Register am
  Signieren, nicht die Chain daran, eine gefälschte Signatur anzunehmen.
- Es migriert keine Secrets zwischen KEK-Anbietern (etwa vom Entwicklungsschlüssel zu einem KMS). Wählen Sie den Anbieter,
  bevor es echte Secrets gibt, oder legen Sie die Secrets nach dem Wechsel neu an.
