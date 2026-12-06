---
title: Eine Emission von Anfang bis Ende
description: Eine Anleihe vom Entwurf des Emittenten bis zu den Beständen der Anleger, im Kunden- und im Betreiberportal, mit Video und Screenshots.
---

# Eine Emission von Anfang bis Ende { #an-issuance-from-start-to-finish }

Eine Anleihe durchläuft den Weg vom Entwurf des Emittenten bis zu den Beständen zweier Anleger. Emittent und Anleger nutzen das Kundenportal, die Registerführung das Betreiberportal. Bilder und Video stammen aus einem geskripteten Lauf gegen den Demo-Stack. Alle Unternehmen und Personen sind frei erfunden.

!!! note "Was hier echt ist"
    Der Token ist ein echter ERC-20-Contract auf der lokalen Entwicklungs-Chain der Demo (Anvil mit der Chain-ID von Sepolia). Kein öffentliches Netz wird berührt. **Es fließt kein Geld:** Der Zahlungsschritt hält fest, dass die Registerführung den Geldeingang bestätigt hat. Der Rundgang zeigt, wie sich die Software verhält, nicht, dass eine Emission rechtmäßig ist.

<video controls preload="metadata" width="100%" poster="../../../assets/walkthrough/01-issuer-draft.png">
  <source src="../../../assets/walkthrough/issuance.mp4" type="video/mp4">
  Ihr Browser kann das Video nicht abspielen; die Screenshots unten zeigen dieselben Schritte.
</video>

## 1. Der Emittent entwirft eine Anleihe { #draft }

Der Emittent beschreibt das Instrument, wählt die Rechtsordnung, hängt ein Term Sheet an, wählt Ethereum, Testnet und ERC-20 und reicht den Entwurf zur Genehmigung ein.

![Das Formular für eine neue Emission im Kundenportal](../assets/walkthrough/01-issuer-draft.png)

## 2. Die Registerführung prüft und genehmigt { #review-and-approve }

Die Emission erscheint im Betreiberportal. Die KYC-Checkliste auf diesem Bildschirm informiert die prüfende Person; eine Genehmigung ist möglich, während sie noch fehlende Dokumente meldet, wie bei diesem Demo-Unternehmen.

![Die Emission in der Prüfung im Betreiberportal](../assets/walkthrough/02-registrar-review.png)

## 3. Der Emittent deployt, die Registerführung gibt aus { #deploy-and-issue }

Der Emittent deployt den Token aus dem Kundenportal. Sobald das Deployment final ist, setzt die Registerführung den Vermögenswert auf ausgegeben; damit öffnet der Primärmarkt.

![Das bestätigte Deployment](../assets/walkthrough/03-registrar-deployment.png)

## 4. Zwei Anleger zeichnen { #subscribe }

Jeder Anleger gibt die ID des Vermögenswerts ein, die der Emittent mitteilt, eine bereits an sein Unternehmen gebundene Wallet und den Betrag. Zusammen verlangen sie 12.000 Stück einer Emission von 10.000.

![Die Zeichnung eines Anlegers](../assets/walkthrough/04-investor-order.png)

## 5. Die Registerführung teilt zu { #allocate }

Die zweite Zeichnung wird auf 4.000 Stück gekürzt. Das Kundenportal hat keinen Bildschirm, auf dem ein Emittent zuteilt, obwohl die API es erlaubt.

![Die Zuteilung einer überzeichneten Emission](../assets/walkthrough/05-registrar-allocation.png)

## 6. Die Anleger nehmen an { #accept }

Jeder Anleger nimmt die Zuteilung an und erhält Zahlungsreferenz und Frist.

![Die Zahlungshinweise nach der Annahme](../assets/walkthrough/06-investor-payment.png)

## 7. Zahlung bestätigen und Abwicklung einreichen { #file-the-settlement }

Mit einem Einmalcode bestätigt die Registerführung den Zahlungseingang. Das Abwickeln lässt auch die Wallet des Anlegers zum Token zu und braucht daher eine **zweite freigebende Person**: Der Dialog reicht die genaue Anfrage ein und wartet. Bei dieser Anleihe entspricht ein Stück einem Euro, und es gibt noch keine Anleihebedingungen; die Software kann den fälligen Betrag daher nicht berechnen und hält den eingegebenen fest ([bekannte Einschränkungen](../platform/known-limitations.md)).

![Der Abwicklungsdialog wartet auf eine zweite Freigabe](../assets/walkthrough/07-registrar-four-eyes.png)

## 8. Eine zweite Person gibt frei { #second-approval }

Eine Compliance-Beauftragte oder ein Compliance-Beauftragter sieht die genaue Anfrage im Freigabe-Posteingang und gibt sie mit eigenem Einmalcode frei. Die Freigabe gilt einmal und ist an diese Anfrage gebunden.

![Die Anfrage im Posteingang der zweiten Freigabe](../assets/walkthrough/08-approver-inbox.png)

## 9. Der Anleger hält den Bestand { #position }

Dann bestätigt die Registerführung mit eigenem Code. Eine `mintAndWhitelist`-Transaktion setzt die Wallet auf die Whitelist und mintet. Die Order bleibt offen, bis der Mint final und indiziert ist, hier durch den [RPC-Ersatzindexer](../operator/indexers/evm-rpc.md); dann schreibt der Holder-Sync das Register gut.

![Der neue Bestand im Portfolio des Anlegers](../assets/walkthrough/09-investor-position.png)

## 10. Der Emittent sieht das Register { #register }

Die Ansicht des Emittenten führt beide Anleger mit ihren Stücken auf.

![Die Registerinhaber in der Ansicht des Emittenten](../assets/walkthrough/10-issuer-register.png)

## Selbst aufzeichnen { #record-it-yourself }

Das Skript schlägt bei Seitenfehlern, Konsolenfehlern und fehlgeschlagenen Anfragen fehl. Es braucht einen frisch befüllten Stack, weil es genau diese Anleihe anlegt.

```bash
docker compose down -v && docker compose up -d --build --wait   # with a copy of .env.example.test
cd docs && npm ci && npm run record:walkthrough && ./scripts/render-walkthrough.sh
```
