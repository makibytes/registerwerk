---
title: 5a. Repo-Handel
description: Bilaterale Wertpapierpensionsgeschäfte über gezielte oder offene RFQs verhandeln und abwickeln.
---

# Station 5a — Repo-Handel

Ein **Pensionsgeschäft (Repo)** besteht aus zwei gemeinsam vereinbarten, verbundenen Geschäften: Eine Partei verkauft am Starttag Wertpapiere gegen Geld und verpflichtet sich, gleichwertige Wertpapiere am Endtag zu einem festen Betrag zurückzukaufen. Die Geldbetragsdifferenz ist der Repo-Ertrag.

Der Repo Desk von Registerwerk bildet diesen bilateralen Ablauf ab. Er ist bewusst von der [wertpapierbesicherten Kreditvergabe](repo-lending.md) getrennt, bei der Kreditnehmer Sicherheiten in einen isolierten On-Chain-Pool einbringen und die Schuld fortlaufend anwächst.

| | Repo Desk | Wertpapierbesicherter Kredit |
|---|---|---|
| Gegenpartei | Benannte Unternehmen, bilateral | Gepoolter Markt |
| Rechtliche/wirtschaftliche Form | Verkauf mit vereinbartem Rückkauf | Besicherter Kredit |
| Preis | Feste Quote und fester Rückkaufbetrag | Variabler, auslastungsabhängiger Zinssatz |
| Laufzeit | Start- und Endtag | Offen bis zur Rückzahlung oder Liquidation |
| Risikosteuerung | Haircut, Margin Calls, Substitution | LTV, Orakel, automatisierte Liquidation |
| Abwicklung | Beide Unternehmen bestätigen jeden Leg | Wallet-Transaktionen gegen einen Smart Contract |

## 1. Die RFQ versenden

Öffnen Sie **Trader → Repo Desk → New RFQ** und geben Sie ein:

- ob Sie **Geld aufnehmen** oder **Geld verleihen** wollen;
- Sicherheitenwertpapier und Stückzahl;
- Geldbetrag und Währung;
- Starttag, Endtag, indikativen Repo-Jahressatz und Haircut;
- Abwicklung DvP oder FoP; und
- ein Ablaufdatum der RFQ vor dem Starttag.

Verwenden Sie eine **gezielte RFQ** für eine ausgewählte Dealergruppe. Nur diese Unternehmen können sie sehen und quotieren. Verwenden Sie eine **Broadcast-RFQ** zur Preisfindung unter allen zugelassenen Tradern.

!!! warning "Broadcast ist nicht anonym"
    Zugelassene Unternehmen sehen den Auftraggeber und die angefragten Konditionen. Quotes sind privat, die RFQ ist es nicht. Verwenden Sie für sensible Finanzierungsbedarfe die gezielte Verteilung.

## 2. Private Quotes vergleichen

Jeder eingeladene Dealer kann eine aktive Quote halten und sie bis zum Ablauf ersetzen. Eine Ersetzung ist eine **neue Quote-Version**: Die frühere Version wird `SUPERSEDED` und kann nicht mehr angenommen werden. Dealer sehen die Konditionen der Wettbewerber nicht. Der Auftraggeber sieht Geldbetrag, Jahressatz, Haircut, Gültigkeit und Nachricht zusammen und kann so das gesamte wirtschaftliche Paket vergleichen, nicht nur den Satz.

Die Annahme einer Quote lehnt die Alternativen ab und legt einen Trade fest. Die Annahmeanfrage enthält den `termsHash`, den der Server für diese Quote-Version angezeigt hat; wurde die Quote inzwischen ersetzt oder geändert, wird die Annahme abgelehnt (409) und Sie prüfen die aktuellen Konditionen. Die angenommenen Konditionen werden am Trade gespeichert und ändern sich danach nie. Das System berechnet:

```text
repurchase amount = cash principal + round(cash principal × annual rate × term days / (basis × 100))
```

(Rückkaufbetrag = Geldbetrag + gerundeter Ertrag aus Geldbetrag × Jahressatz × Laufzeittagen / (Basis × 100).) Die Zinstagebasis ist standardmäßig 360 (ACT/360) und 365 für Währungen, die üblicherweise ACT/365 verwenden (zum Beispiel GBP); Zinsen und Beträge werden auf die Nebeneinheit der Währung gerundet.

Die Oberfläche gibt den Jahressatz in Prozent an: 3,25 bedeutet 3,25 %, nicht 0,0325 %.

## 3. Die Eröffnungs-Legs abwickeln

```mermaid
sequenceDiagram
    participant L as Geldgeber
    participant D as Repo Desk
    participant B as Geldnehmer
    L->>B: Geldbetrag
    B->>D: Geldeingang bestätigen + Referenz
    B->>L: Sicherheitenwertpapiere
    L->>D: Eingang der Sicherheiten bestätigen + Referenz
    D-->>L: Trade OPEN
    D-->>B: Trade OPEN
```

Die Plattform schließt aus einer eingegebenen Transaktionsreferenz nicht auf den Eingang. Jeder **Empfänger** bestätigt den Leg, den er erhalten hat. Der Trade wird erst nach beiden Bestätigungen `OPEN`. DvP bleibt die bevorzugte Methode, weil es das Vorleistungsrisiko verringert; FoP ist eine ausdrückliche operative Ausnahme, keine Abkürzung.

## 4. Die Laufzeit steuern

- Jeder Leg hat einen **Zahler**, der ihn als gesendet erklärt (mit Referenz), und einen **Empfänger**, der bestätigt oder bestreitet.
- Der Geldgeber kann einen **Margin Call** mit Bewertungsreferenz und Betrag stellen; der Betrag darf den aus dieser Bewertung folgenden Fehlbetrag nicht übersteigen, und der Geldnehmer erhält mindestens die konfigurierte Nachfrist (Standard 24 Stunden). Der Geldnehmer erklärt die Nachlieferung als erbracht; **nur die Bestätigung des Geldgebers erledigt den Call**.
- Der Geldnehmer kann eine **Sicherheitensubstitution** beantragen (ein eigener Antrag). Stimmt der Geldgeber zu, müssen beide Legs bestätigt werden (Geldgeber: Ersatz erhalten; Geldnehmer: Original zurückerhalten), bevor die Sicherheit wechselt. Bei geschlossenen, ausgefallenen oder strittigen Trades ist keine Substitution möglich, und der Ersatz muss dieselben Prüfungen zu Fälligkeit und Bestand bestehen.
- **Der Default ist zweistufig.** Der Gläubiger einer überfälligen Pflicht stellt eine *Default Notice* zu; nach der Karenzzeit (Standard 24 Stunden) kann der Default erklärt werden, aber nur, wenn die Pflicht weiterhin unerfüllt ist und die Gegenpartei keine Erfüllung erklärt hat. Hat der Geldnehmer gezahlt und der Geldgeber bestätigt, die Sicherheit aber nie zurückgegeben, kann der *Geldnehmer* den Default erklären (der Geldgeber ist dann die säumige Partei). Gegen einen Geldnehmer, der gezahlt hat, kann der Geldgeber keinen Default erklären.
- Jede Partei kann eine **Streitigkeit** eröffnen; der Trade wird eingefroren (kein Default, kein Abschluss, kein Margin Call, keine Substitution), bis der Operator mit zweitem Freigeber ein Ergebnis auf einer Rechtsgrundlage festhält. Der Operator entscheidet nicht in der Sache. Die Parteien können jederzeit Nachweise ergänzen.
- Jede Aktion wird dem gemeinsamen Lebenszyklus mit Unternehmen, Zeitpunkt, Betrag bzw. Referenz und Notiz angefügt.

### Zulassung, Bestände und Sicherheiten

- Beide Unternehmen müssen dem Repo Desk **zugestimmt** haben (Opt-in durch den Unternehmensadministrator), professioneller Kunde oder geeignete Gegenpartei sein und die KYC-/Screening-Prüfung bestehen. Das Verzeichnis zeigt nur zugestimmte, gelistete Unternehmen (nur Name und LEI); die Sicherheitenauswahl zeigt nur Wertpapiere, die Sie tatsächlich halten.
- Margin Calls, Default Notices und Default-Erklärungen sichern ein bestehendes Engagement, daher wird der Gläubiger nur bei einem **harten Stopp** abgewiesen: Das Unternehmen ist nicht aktiv oder hat einen ungeklärten Treffer im Sanktions-Screening. Abgelaufene KYC oder ein Sperrvermerk auf irgendeiner Wallet entwaffnet den Geldgeber nicht: Die Maßnahme läuft, der Trade wird markiert (`PARTY_FLAGGED`) und der Registerbetreiber erhält eine Aufgabe. Neue Engagements, Substitutionen und deren Genehmigung behalten die volle Prüfung.
- Der Geldnehmer muss die Sicherheitenstücke im Register halten, und sie dürfen nicht belastet sein: Stücke, die in einem anderen offenen Repo verpfändet oder im Sekundärhandel gelistet bzw. reserviert sind, können nicht erneut verpfändet werden, und verpfändete Stücke können weder gelistet noch verkauft werden. Dies ist eine interne Belastung; ein Registereintrag (Sperrvermerk) wird nicht geschrieben.
- Das Repo muss **vor** der Fälligkeit (oder einer anstehenden Kündigung bzw. Einlösung) der Sicherheit enden, und der Sicherheiten-Vermögenswert kann nicht eingelöst werden, solange ein offenes Repo ihn verwendet. Kapitalmaßnahmen auf die Sicherheit während der Laufzeit werden am Trade vermerkt und beiden Parteien mitgeteilt; Ausgleichszahlungen regeln die Parteien nach ihrer Vereinbarung.
- Beide Unternehmen brauchen eine gültige **LEI**. Jeder Trade erhält eine UTI und liefert die SFTR-Felder, die Registerwerk führt (`GET /api/v1/repo-desk/trades/{id}/sftr-fields`). Registerwerk meldet nicht nach SFTR; die Parteien bleiben verantwortlich. Die Abwicklung ist bilateral und selbstbestätigt: Es gibt keinen atomaren Delivery-versus-Payment-Mechanismus.

Diese Kontrollen dokumentieren den Ablauf. Sie ersetzen weder den Rahmenvertrag der Parteien, den Sicherheitenkatalog, die Bewertungsstelle, die Verwahrregelung, das Streitverfahren noch ein anwendbares Gutachten zum Close-out-Netting.

## 5. Abschließen

Am Endtag startet eine der Parteien die Schlussabwicklung. Der Geldgeber bestätigt den Eingang des festen Rückkaufbetrags; der Geldnehmer bestätigt die Rückgabe der Sicherheit. Erst beide Bestätigungen schließen den Trade.

!!! info "Was die Demo belegt"
    Die Demo belegt RFQ-Vertraulichkeit, Laufzeitberechnung, Statusübergänge und einen gemeinsamen operativen Nachweis. Sie behauptet keine rechtliche Durchsetzbarkeit, keine Abwicklungsendgültigkeit über externe Schienen, keine bilanzielle Behandlung, keine aufsichtsrechtliche Eigenkapitalanerkennung und kein durchsetzbares Close-out-Netting.

[Station 5b: Wertpapierbesicherte Kreditvergabe :octicons-arrow-right-24:](repo-lending.md){ .md-button .md-button--primary }
