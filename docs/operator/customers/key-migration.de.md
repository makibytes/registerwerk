---
title: Einen Inhaber auf eine neue Wallet umziehen
description: Die Schlüsselmigration von Inhabern – wie ein Inhaber, dessen Wallet-Schlüssel verloren, gestohlen oder nicht mehr sicher ist, seine Positionen auf eine neue Wallet erhält, und was mit On-Chain-Bewegungen geschieht, die nicht vom Register stammen.
---

# Einen Inhaber auf eine neue Wallet umziehen { #moving-a-holder-to-a-new-wallet }

!!! note "KI-Übersetzung"
    Diese Seite wurde von einer KI aus dem Englischen übersetzt und nicht von einer Person geprüft. Maßgeblich ist die
    [englische Fassung](key-migration.md).

Der Wallet-Schlüssel eines Inhabers kann verloren gehen, gestohlen werden oder ein Signaturverfahren nutzen, dem nicht
mehr vertraut wird. Eine **Schlüsselmigration** zieht die Positionen dieses Inhabers auf eine neue Wallet um, ohne den
alten Schlüssel zu brauchen. Der Registereintrag bleibt derselbe Eintrag, mit seiner Referenz, den Rechten Dritter und
den Verfügungsbeschränkungen; nur die Wallet-Adresse ändert sich, nachdem die Chain umgezogen ist.

!!! note "Technisches Verhalten, keine rechtliche Aussage"
    Ob eine auf diesem Weg vorgenommene Änderung rechtliche Wirkung für die Rechte des Inhabers hat, hängt von
    Betreiber, Instrument und Rechtsordnung ab. Registerwerk hält fest, wer beantragt hat, wie der Inhaber identifiziert
    wurde, wer genehmigt hat und was bewegt wurde. Siehe die [eWpG-Hinweise](../../legal/ewpg.md).

## Die Schritte { #the-steps }

| Schritt | Wer | Absicherung |
|---|---|---|
| Antrag: alte Wallet, neue Wallet, Grund | Der Inhaber im Kundenportal (**My positions → Move to a new wallet**) oder ein `REGISTRY_ADMIN` für ihn | Ein Inhaber muss einen Text mit der neuen Wallet unterschreiben, wenn sie eine EVM-Adresse ist |
| Identitätsprüfung: Methode und Ablageort des Nachweises | `REGISTRY_ADMIN` oder `COMPLIANCE_OFFICER`, **nicht die Person, die den Antrag gestellt hat** | Step-up |
| Alte Wallet einfrieren (optional) | `REGISTRY_ADMIN` | Keine, wie bei jedem Einfrieren: Es bewegt nichts |
| Positionen umziehen | `REGISTRY_ADMIN` | Step-up und eine zweite genehmigende Person (`HOLDER_KEY_MIGRATION`) |
| Bestätigung | Das Register, anhand der indexierten Chain | — |

Auf der Betreiberseite ist das **Key Migration** im Betreiberportal (`/api/v1/holder-key-migrations`).

Eine Signatur des **alten** Schlüssels wird nie als Beweis für irgendetwas akzeptiert: Genau dieser Schlüssel kann der
gebrochene oder gestohlene sein. Identifizieren Sie den Inhaber auf anderem Weg (persönlich, per Videoidentifizierung,
mit notarieller Erklärung, per Rückruf bei einem bereits bekannten Kontakt) und prüfen Sie, dass die neue Adresse
wirklich seine ist, vor allem dort, wo keine Signatur geprüft werden konnte (Nicht-EVM-Wallets und Anträge, die Sie
selbst stellen).

Ein Antrag wird abgelehnt, wenn der Inhaber oder eine der Wallets unter einem
[Sperrvermerk](../../compliance/sperrvermerk.md) steht, die neue Wallet für einen anderen Inhaber registriert ist oder
bereits einen der Vermögenswerte hält, eine der Wallets eine weitere offene Migration oder eine offene Zeichnungsorder
hat oder die neue Adresse nicht zur selben Art von Chain gehört wie die alte.

Er kann nur abgelehnt (Betreiber) oder zurückgezogen (Inhaber, vor der Identitätsprüfung) werden, solange noch nichts
versendet wurde.

## Was wie umgezogen wird { #what-moves-how }

| Position | Wie sie umzieht |
|---|---|
| ERC-20 und ERC-3643 auf einer EVM-Chain, ERC-20 auf Starknet | Das Register erzwingt die Übertragung. Sie ist bestätigt, sobald der indexierte, finalisierte Saldo der alten Wallet null ist und die Stücke bei der neuen liegen |
| Jeder andere Token-Standard, auch Soroban (Stellar), Solana und Canton | Die Stücke mit den Werkzeugen des Standards bewegen, dann **Record transfer**. Nötig ist eine indexierte, finalisierte Übertragung von der alten auf die neue Wallet; auf Solana und Stellar, wo Übertragungen zwischen Inhabern nicht beobachtet werden können, wird stattdessen eine schriftliche Erklärung akzeptiert, wie Sie geprüft haben |
| Ein Vermögenswert ohne Deployment | Nur der Registereintrag wird umgehängt |

- **ERC-3643** verlangt, dass die neue Wallet zuvor im Identitätsregister steht. Die erste Ausführung registriert sie;
  sobald das bestätigt ist, nutzen Sie **Send what is due** (erneut mit einer zweiten genehmigenden Person).
- **Send what is due** lässt sich gefahrlos wiederholen. Es überspringt, was unterwegs ist, und wiederholt, was
  fehlgeschlagen ist. Eine nicht versendete Position nennt den Grund (etwa: der Indexer des Deployments liegt zurück).
- Während einer laufenden Migration hat die neue Wallet einen vorläufigen Registereintrag über null Stücke, damit die
  Übertragung an sie gehen darf und der Inhaberabgleich sie erkennt. Er wird geschlossen, sobald die Stücke angekommen
  sind.
- Wo die Chain an der alten Wallet nichts zeigte (noch nichts geprägt) oder nicht beobachtet werden kann, bleibt die vom
  Register geführte Stückzahl erhalten.
- Die Chain erhält nur die Referenz `Registerwerk holder key migration <id>`, keine personenbezogenen Daten.
- Positionen zum Stichtag aus der Zeit vor dem Umzug werden der neuen Wallet zugeordnet.

## Was nicht umzieht { #what-does-not-move }

Die Seite führt auf, was die alte Wallet behält, damit Sie es entfernen können: eine Wallet-Bindung an eine Organisation
([eine Wallet binden](../../customer/workspaces/company-admin.md#binding-a-wallet)), eine Berechtigung als
Token-Administrator oder eine offene Leihposition (die nur ihr eigener Schlüssel schließen kann). Der alte Schlüssel des
Inhabers behält diese Rechte, bis jemand sie entfernt.

Eine eingefrorene alte Wallet **bleibt eingefroren**. Das Auftauen ist eine eigene Aktion mit zweiter Genehmigung, und
nach einem Diebstahl gibt es meist keinen Grund dafür. Die alte Wallet wird von der Whitelist oder dem
Identitätsregister des Tokens genommen, sodass nichts mehr an sie gesendet werden kann.

## Bei einem erklärten Algorithmusbruch { #under-a-declared-algorithm-break }

Ist ein Algorithmus für BROKEN erklärt, verweigert das Register das Signieren mit ihm; das Einfrieren und die
Zwangsübertragung brauchen dann ein
[Notfallfenster](../security/algorithm-break-playbook.md#first-hour-contain). Öffnen Sie es für die Dauer der Arbeit und
schließen Sie es danach. Eine neue Wallet desselben gebrochenen Verfahrens ist nur eine Verbesserung, solange der alte
Schlüssel preisgegeben ist und der neue nicht.

## Abweichungsfälle { #divergence-cases }

Das Register überwacht Stücke, die **ohne sein Zutun** bewegt wurden: jede finalisierte Übertragung (kein Mint), die es
nicht selbst eingereicht hat,

- aus einer Wallet mit offener Migration, seit der Antrag gestellt wurde, und
- irgendwo auf einer Chain, deren Signaturverfahren der Inhaber für BROKEN erklärt ist, seit das Register dies erstmals so
  gesehen hat.

Eine Bewegung von einer ersetzten auf ihre neue Wallet wird erwartet, sobald die Identitätsprüfung festgehalten ist,
gleich wie sie erfolgt. Jede andere öffnet einen Fall unter **Key Migration** (`/api/v1/register-divergences`), löst den
Alert `RegisterDivergenceOpen` aus (`registerwerk_register_divergence_open_cases`) und reicht bei ERC-20-, ERC-721-,
ERC-1155- und ERC-3643-Token eine **Pausierung** des Tokens ein. Der Fall sagt, was aus der Pausierung geworden ist; wo
das Register nicht pausieren kann (andere Standards oder ein gebrochener Algorithmus ohne Notfallfenster), pausieren Sie
selbst.

!!! warning "Auch die eigene Übertragung eines Inhabers zählt"
    Das Register kann einen Dieb nicht vom Inhaber unterscheiden: Wer als Inhaber eine Wallet, die gerade migriert wird,
    weiter benutzt, pausiert den Token für alle. Bitten Sie Inhaber, die alte Wallet nicht mehr zu benutzen, oder setzen
    Sie `REGISTER_DIVERGENCE_AUTO_PAUSE=false` und pausieren Sie von Hand.

Vergleichen Sie die Bewegung mit dem Register, berichtigen Sie, was zu berichtigen ist, und schließen Sie den Fall mit
Ihrem Befund über **Resolve** ab (Step-up). Ein pausierter Token bleibt pausiert, bis Sie die Pause aufheben, was eine
zweite genehmigende Person braucht.

Gesehen wird nur, was der Indexer erfasst: Eine Chain ohne funktionierenden Indexer wird nicht überwacht, und
Übertragungen zwischen Inhabern auf Solana und Stellar sind gar nicht beobachtbar.

Einstellungen:
[`REGISTER_DIVERGENCE_INTERVAL`, `_AUTO_PAUSE`, `_LOOKBACK`](../configuration/environment-settings.md#register-calendar-and-holder-sync).
