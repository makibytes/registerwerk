---
title: Licences
description: Quelles parties de Registerwerk sont sous licence MIT, lesquelles sous GPL-3.0, et ce que la licence MIT ne peut pas accorder.
---

# Licences { #licensing }

Registerwerk est publié sous
[licence MIT](https://github.com/makibytes/registerwerk/blob/main/LICENSE),
Copyright (c) 2026 makibytes, avec les exceptions ci-dessous. La liste des fichiers qui fait foi se trouve dans
[THIRD-PARTY-NOTICES.md](https://github.com/makibytes/registerwerk/blob/main/THIRD-PARTY-NOTICES.md). Cette page en est un résumé et ne
constitue pas un conseil juridique.

## Smart contracts sous GPL-3.0 { #gpl-30-smart-contracts }

Les implémentations de référence d'[ERC-3643](../token-standards/erc3643.md) (T-REX) et d'ONCHAINID sont sous
GPL-3.0. Les contrats de Registerwerk qui s'en servent sont eux aussi sous **GPL-3.0** : le jeton ERC-3643, sa
factory et son module de conformité, le jeton ERC-3643 confidentiel, le dépôt de documents, un script de
déploiement et leurs tests. Chaque fichier l'indique dans son en-tête `SPDX-License-Identifier`.

!!! warning "Code compilé"
    Quelques contrats dont le code source propre est sous MIT, comme la dApp d'exemple Bond Desk et la factory
    de jetons confidentiels, importent du code sous GPL-3.0. Lorsque vous distribuez leur code compilé,
    traitez-le comme partie d'une œuvre combinée sous GPL-3.0. L'image du déployeur de contrats de démonstration
    en contient.

Le backend, les portails et le relayer ne contiennent aucun code compilé sous GPL-3.0. Ils communiquent avec les
contrats déployés par leurs interfaces.

## Zama : aucune licence de brevet { #zama-no-patent-licence }

!!! danger "Jetons confidentiels et usage commercial"
    Les bibliothèques Zama utilisées par les [jetons confidentiels](../token-standards/confidential.md) sont sous
    licence BSD-3-Clause-Clear, dont le texte précise qu'**aucun droit de brevet n'est accordé**. Zama
    [décrit](https://www.zama.ai/post/open-source) une licence de brevet distincte pour l'usage commercial. La
    licence MIT de Registerwerk ne l'accorde pas et ne peut pas l'accorder. Vérifiez les conditions actuelles de
    Zama avant tout usage commercial.

## Dépendances { #dependencies }

Les dépendances sont téléchargées lors de la construction et conservent leurs propres licences. Si vous
distribuez des artefacts construits, vous les distribuez aussi. Les mentions consignent le dernier audit : aucune
dépendance d'exécution n'est disponible uniquement sous GPL, LGPL ou AGPL, et les composants à copyleft faible
(EPL, CDDL) y sont énumérés. Les commandes pour répéter l'audit figurent dans les mentions et dans la
[liste de contrôle de publication](releasing.md).

## Contributions { #contributions }

Les contributions sont acceptées sous la licence du fichier qu'elles modifient. Voir
[CONTRIBUTING.md](https://github.com/makibytes/registerwerk/blob/main/CONTRIBUTING.md).
