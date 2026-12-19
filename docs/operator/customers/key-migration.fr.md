---
title: Déplacer un titulaire vers un nouveau portefeuille
description: La migration de clé des titulaires — comment un titulaire dont la clé de portefeuille est perdue, volée ou n’est plus sûre retrouve ses positions sur un nouveau portefeuille, et ce qu’il advient des mouvements sur la chaîne que le registre n’a pas faits.
---

# Déplacer un titulaire vers un nouveau portefeuille { #moving-a-holder-to-a-new-wallet }

!!! note "Traduction par IA"
    Cette page a été traduite de l’anglais par une IA et n’a pas été relue par une personne. La
    [version anglaise](key-migration.md) fait foi.

La clé du portefeuille d’un titulaire peut être perdue, volée, ou reposer sur un schéma de signature auquel on ne fait
plus confiance. Une **migration de clé** déplace les positions de ce titulaire vers un nouveau portefeuille sans avoir
besoin de l’ancienne clé. L’inscription au registre reste la même inscription, avec sa référence, les droits des tiers et
les restrictions ; seule l’adresse du portefeuille change, après que la chaîne a bougé.

!!! note "Comportement technique, pas une affirmation juridique"
    Qu’une modification ainsi faite ait un effet juridique sur les droits du titulaire dépend de l’opérateur, de
    l’instrument et de la juridiction. Registerwerk consigne qui a demandé, comment le titulaire a été identifié, qui a
    approuvé et ce qui a bougé. Voir les [notes sur l’eWpG](../../legal/ewpg.md).

## Les étapes { #the-steps }

| Étape | Qui | Protection |
|---|---|---|
| Demande : ancien portefeuille, nouveau portefeuille, motif | Le titulaire dans le portail client (**My positions → Move to a new wallet**), ou un `REGISTRY_ADMIN` pour lui | Le titulaire doit signer un texte avec le nouveau portefeuille s’il s’agit d’une adresse EVM |
| Vérification d’identité : méthode et lieu de classement de la preuve | `REGISTRY_ADMIN` ou `COMPLIANCE_OFFICER`, **pas la personne qui a déposé la demande** | Step-up |
| Geler l’ancien portefeuille (facultatif) | `REGISTRY_ADMIN` | Aucune, comme pour tout gel : il ne déplace rien |
| Déplacer les positions | `REGISTRY_ADMIN` | Step-up et un second approbateur (`HOLDER_KEY_MIGRATION`) |
| Confirmation | Le registre, à partir de la chaîne indexée | — |

Côté opérateur, c’est **Key Migration** dans le portail opérateur (`/api/v1/holder-key-migrations`).

Une signature de l’**ancienne** clé n’est jamais acceptée comme preuve de quoi que ce soit : cette clé est peut-être
justement celle qui est cassée ou volée. Identifiez le titulaire autrement (en personne, par identification vidéo, par une
déclaration notariée, en rappelant un contact que vous avez déjà) et vérifiez que la nouvelle adresse est bien la sienne,
surtout quand aucune signature n’a pu être vérifiée (portefeuilles non EVM et demandes que vous déposez vous-même).

Une demande est refusée quand le titulaire ou l’un des deux portefeuilles est sous
[Sperrvermerk](../../compliance/sperrvermerk.md), que le nouveau portefeuille est enregistré au nom d’un autre titulaire
ou détient déjà l’un des actifs, que l’un des portefeuilles a une autre migration ouverte ou un ordre de souscription
ouvert, ou que la nouvelle adresse n’est pas du même type de chaîne que l’ancienne.

Elle ne peut être rejetée (opérateur) ou retirée (titulaire, avant la vérification d’identité) que tant que rien n’a été
envoyé.

## Ce qui est déplacé, et comment { #what-moves-how }

| Position | Comment elle est déplacée |
|---|---|
| ERC-20 et ERC-3643 sur une chaîne EVM, ERC-20 sur Starknet | Le registre force le transfert. Il est confirmé dès que le solde indexé et finalisé de l’ancien portefeuille est nul et que les unités sont sur le nouveau |
| Tout autre standard de jeton, y compris Soroban (Stellar), Solana et Canton | Déplacez les unités avec les outils du standard, puis **Record transfer**. Il faut un transfert indexé et finalisé de l’ancien vers le nouveau portefeuille ; sur Solana et Stellar, où les transferts entre titulaires ne peuvent pas être observés, une déclaration écrite de la manière dont vous avez vérifié est acceptée à la place |
| Un actif sans déploiement | Seule l’inscription au registre est réaffectée |

- **ERC-3643** exige d’abord le nouveau portefeuille dans le registre d’identités. La première exécution l’enregistre ; une
  fois cela confirmé, utilisez **Send what is due** (de nouveau avec un second approbateur).
- **Send what is due** peut être répété sans risque. Il saute ce qui est en route et répète ce qui a échoué. Une position
  non envoyée dit pourquoi (par exemple, l’indexeur du déploiement est en retard).
- Pendant qu’une migration est en cours, le nouveau portefeuille a une inscription provisoire de zéro unité, pour que le
  transfert puisse lui parvenir et que la synchronisation des titulaires le reconnaisse. Elle est close quand les unités
  sont arrivées.
- Là où la chaîne ne montrait rien sur l’ancien portefeuille (rien encore émis), ou ne peut pas être observée, le nombre
  d’unités du registre est conservé.
- La chaîne ne reçoit que la référence `Registerwerk holder key migration <id>`, aucune donnée personnelle.
- Les positions à la date d’enregistrement antérieures au déplacement sont attribuées au nouveau portefeuille.

## Ce qui n’est pas déplacé { #what-does-not-move }

La page liste ce que l’ancien portefeuille conserve, pour que vous puissiez le retirer : un rattachement de portefeuille à
une organisation ([lier un portefeuille](../../customer/workspaces/company-admin.md#binding-a-wallet)), une autorisation
d’administrateur de jeton, ou une position de prêt ouverte (que seule sa propre clé peut clôturer). L’ancienne clé du
titulaire garde ces droits jusqu’à ce que quelqu’un les retire.

Un ancien portefeuille gelé **reste gelé**. Le dégel est une action distincte avec un second approbateur, et après un vol
il n’y a généralement aucune raison de le faire. L’ancien portefeuille est retiré de la liste blanche ou du registre
d’identités du jeton : on ne peut plus rien lui envoyer.

## En cas de cassure d’algorithme déclarée { #under-a-declared-algorithm-break }

Avec un algorithme déclaré BROKEN, le registre refuse de signer avec lui : le gel et le transfert forcé nécessitent donc
une [fenêtre de secours](../security/algorithm-break-playbook.md#first-hour-contain). Ouvrez-la le temps du travail et
refermez-la ensuite. Un nouveau portefeuille du même schéma cassé n’est une amélioration que tant que l’ancienne clé est
exposée et pas la nouvelle.

## Dossiers de divergence { #divergence-cases }

Le registre guette les unités qui ont bougé **sans lui** : tout transfert finalisé (hors émission) qu’il n’a pas soumis
lui-même,

- sortant d’un portefeuille avec une migration ouverte, depuis le dépôt de la demande, et
- n’importe où sur une chaîne dont le schéma de signature des titulaires est déclaré BROKEN, depuis que le registre l’a vu
  ainsi pour la première fois.

Un mouvement d’un portefeuille remplacé vers son nouveau est attendu dès que la vérification d’identité est consignée,
quelle que soit la façon dont il a été fait. Chacun des autres ouvre un dossier sous **Key Migration**
(`/api/v1/register-divergences`), déclenche l’alerte `RegisterDivergenceOpen`
(`registerwerk_register_divergence_open_cases`) et, pour les jetons ERC-20, ERC-721, ERC-1155 et ERC-3643, soumet une
**mise en pause** du jeton. Le dossier indique ce qu’il est advenu de la pause ; là où le registre ne peut pas mettre en
pause (autres standards, ou algorithme cassé sans fenêtre de secours), faites-le vous-même.

!!! warning "Le propre transfert d’un titulaire compte aussi"
    Le registre ne peut pas distinguer un voleur du titulaire : un titulaire qui utilise encore un portefeuille en cours de
    migration met le jeton en pause pour tout le monde. Demandez aux titulaires de ne plus utiliser l’ancien portefeuille,
    ou définissez `REGISTER_DIVERGENCE_AUTO_PAUSE=false` et mettez en pause à la main.

Comparez le mouvement avec le registre, corrigez ce qui doit l’être et clôturez le dossier avec **Resolve** en indiquant ce
que vous avez constaté (step-up). Un jeton en pause le reste jusqu’à ce que vous le réactiviez, ce qui nécessite un second
approbateur.

Seul ce que l’indexeur enregistre est vu : une chaîne sans indexeur fonctionnel n’est pas surveillée, et les transferts
entre titulaires sur Solana et Stellar ne sont pas observables du tout.

Réglages :
[`REGISTER_DIVERGENCE_INTERVAL`, `_AUTO_PAUSE`, `_LOOKBACK`](../configuration/environment-settings.md#register-calendar-and-holder-sync).
