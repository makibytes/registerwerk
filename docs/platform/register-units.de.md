---
title: Register-Einheiten
description: Das Register zählt ganze Einheiten - wie Anleihe- und Fonds-Token bereitgestellt werden (decimals = 0), was die Registerführung bei jedem anderen Token verweigert und was zu tun ist.
---

# Register-Einheiten { #register-units }

**Das Register zählt ganze Einheiten. Ein Token ist eine Einheit des Wertpapiers.**

Die Beträge des Registers - der Nominalbetrag eines Inhabers und jede indexierte Übertragung - sind die
**rohen Basiseinheiten** des Tokens; der Indexer schreibt sie ohne Skalierung. Kupon- und Rückzahlungsrechnung
(`amountPerUnit x nominal`), der Primärmarkt-Mint (der zugeteilte Betrag wird unverändert an den Token gesendet)
und der Sekundärhandel (Menge und Preis je Einheit) lesen diese Beträge als ganze Einheiten. Bei einem Token mit
18 Dezimalstellen wäre jeder davon um den Faktor 10^18 falsch. Die Registerführung skaliert deshalb nicht: Sie
stellt Anleihe- und Fonds-Token mit `decimals = 0` bereit und verweigert jeden dieser Abläufe bei einem Token, der
nicht in ganzen Einheiten zählt.

## Was bereitgestellt wird { #what-is-deployed }

| Standard | Dezimalstellen einer neuen Bereitstellung |
|---|---|
| ERC-20 (`EwpgERC20`), ERC-3643 (T-REX), ERC-721, ERC-1155, ERC-3525 (EVM und Starknet), SPL / Token-2022, Daml-Anleihen | **0** |
| ERC-4626 / ERC-7540 Vault-Anteile (folgen dem Basiswert), vertrauliche Token, Canton-Token | nicht in der Hand der Registerführung - als *unbekannt* erfasst und **verweigert** |

Die Dezimalstellen werden an der Bereitstellung gespeichert (`asset_deployment.token_decimals`). Bereitstellungen
aus der Zeit vor dieser Regel behalten, was der frühere Code bereitgestellt hat (z. B. 18 für ERC-20 und
ERC-3643) und werden deshalb ebenfalls verweigert.

## Einheiten und Nennwert { #units-and-nominal }

Der Bestand eines Inhabers ist eine Anzahl Einheiten. Was eine Einheit wert ist, ist eine eigene Größe: der Nennwert
der Anleihe, ohne Anleihebedingungen die Stückelung des Vermögenswerts. Der Nennbetrag, den die Portale zeigen, ist
Einheiten × dieser Wert in der Währung des Vermögenswerts.

- Das **Emissionsvolumen** ist ein Geldbetrag, der Gesamtnennbetrag in der Währung des Vermögenswerts. Eine Zuteilung
  wird so begrenzt, dass Einheiten × Wert einer Einheit es nicht überschreiten. Der Emissionsassistent verlangt zum
  Emissionsvolumen eine Stückelung, und die API lehnt ein Emissionsvolumen ab, das kein ganzzahliges Vielfaches der
  Stückelung ist.
- Der **Zahlbetrag** einer Zeichnung ist zugeteilte Einheiten × Wert einer Einheit × Ausgabekurs (100 %, sofern die
  Anleihebedingungen nichts anderes sagen), auf die kleinste Einheit der Währung gerundet, und steht mit der Zuteilung
  fest. Eine Unterzahlung wird abgelehnt.
- Ein Vermögenswert ohne Nennwert und ohne Stückelung **schlägt geschlossen fehl**: Zuteilung und Zahlungsbestätigung
  antworten mit `409`. Ein vor dieser Regel angelegter Vermögenswert ohne Stückelung braucht zuerst eine (eine
  Betreiber-Änderung).
- Die Portale zeigen Einheiten und Nennbetrag in getrennten Spalten. Ein Vermögenswert ohne Stückelung zeigt nur
  Einheiten und bleibt aus den Währungssummen heraus.

## Was verweigert wird { #what-is-refused }

Jedes Asset mit einer aktiven (ausstehenden oder bestätigten) Bereitstellung, deren Dezimalstellen nicht genau 0
sind - auch unbekannte - wird fail-closed mit einem `409` abgewiesen, der die Bereitstellung und ihre
Dezimalstellen nennt:

- **Kapitalmaßnahmen** (Kupons, Rückzahlung, Dividenden, Splits, Kündigungen): Der Stichtags-Snapshot wird nicht
  erstellt; die Maßnahme wird mit Begründung als `SNAPSHOT_BLOCKED` geparkt, protokolliert, alarmiert und täglich
  erneut versucht.
- **Zeichnungen**: Zuteilung und Abwicklung (der Mint).
- **Handel**: Anlegen eines Angebots, Kauf und Abwicklung eines Handels.
- **Rückzahlung (Einziehung)**: Start der Rückzahlung des Wertpapiers (die Einziehungsbeträge sind die rohen Basiseinheiten des Registers).

Ein Asset ohne Bereitstellung (Off-Chain-Register) hat nichts zu skalieren und ist nicht betroffen.

!!! warning "So wird ein verweigertes Asset behoben"
    Der Token lässt sich nicht an Ort und Stelle ändern. Stellen Sie das Asset mit einem Token in ganzen Einheiten
    (`decimals = 0`) neu bereit und übertragen Sie das Register darauf. Bis dahin wird nichts ausgezahlt,
    gemintet oder gehandelt.
