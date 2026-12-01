---
title: Lizenzierung
description: Welche Teile von Registerwerk unter MIT stehen, welche unter GPL-3.0, und was die MIT-Lizenz nicht gewähren kann.
---

# Lizenzierung { #licensing }

Registerwerk steht unter der
[MIT-Lizenz](https://github.com/makibytes/registerwerk/blob/main/LICENSE),
Copyright (c) 2026 makibytes, mit den folgenden Ausnahmen. Maßgeblich ist die Dateiliste in
[THIRD-PARTY-NOTICES.md](https://github.com/makibytes/registerwerk/blob/main/THIRD-PARTY-NOTICES.md). Diese Seite ist eine
Zusammenfassung und keine Rechtsberatung.

## Smart Contracts unter GPL-3.0 { #gpl-30-smart-contracts }

Die Referenzimplementierungen von [ERC-3643](../token-standards/erc3643.md) (T-REX) und ONCHAINID stehen unter
GPL-3.0. Die darauf aufbauenden Contracts von Registerwerk stehen ebenfalls unter **GPL-3.0**: der ERC-3643-Token,
seine Factory und sein Compliance-Modul, der vertrauliche ERC-3643-Token, der Dokumentenspeicher, ein
Deployment-Skript und die zugehörigen Tests. Jede Datei nennt die Lizenz im `SPDX-License-Identifier`-Kopf.

!!! warning "Kompilat"
    Einige Contracts, deren eigener Quelltext unter MIT steht, etwa die Beispiel-dApp Bond Desk und die Factory
    für vertrauliche Token, importieren Code unter GPL-3.0. Behandeln Sie ihr Kompilat bei einer Weitergabe als
    Teil eines kombinierten Werks unter GPL-3.0. Das Image des Demo-Contract-Deployers enthält solche Ausgaben.

Backend, Portale und Relayer enthalten keinen kompilierten GPL-3.0-Code. Sie sprechen deployte Contracts über
deren Schnittstellen an.

## Zama: keine Patentlizenz { #zama-no-patent-licence }

!!! danger "Vertrauliche Token und kommerzielle Nutzung"
    Die Zama-Bibliotheken hinter den [vertraulichen Token](../token-standards/confidential.md) stehen unter der
    Lizenz BSD-3-Clause-Clear, die ausdrücklich **keine Patentrechte gewährt**. Zama
    [beschreibt](https://www.zama.ai/post/open-source) für die kommerzielle Nutzung eine gesonderte Patentlizenz.
    Die MIT-Lizenz von Registerwerk gewährt sie nicht und kann sie nicht gewähren. Prüfen Sie vor einer
    kommerziellen Nutzung die aktuellen Bedingungen von Zama.

## Abhängigkeiten { #dependencies }

Abhängigkeiten werden beim Bauen heruntergeladen und behalten ihre eigenen Lizenzen. Wenn Sie gebaute
Artefakte weitergeben, geben Sie auch sie weiter. Die Hinweisdatei hält die letzte Prüfung fest: Keine
Laufzeitabhängigkeit ist ausschließlich unter GPL, LGPL oder AGPL verfügbar; Komponenten mit schwachem Copyleft
(EPL, CDDL) sind aufgeführt. Die Befehle zum Wiederholen der Prüfung stehen in den Hinweisen und in der
[Release-Checkliste](releasing.md).

## Beiträge { #contributions }

Beiträge werden unter der Lizenz der Datei angenommen, die sie ändern. Siehe
[CONTRIBUTING.md](https://github.com/makibytes/registerwerk/blob/main/CONTRIBUTING.md).
