---
title: 5a. Négociation de pensions livrées
description: Négocier et gérer des pensions livrées bilatérales au moyen de RFQ ciblées ou ouvertes.
---

# Étape 5a — Pensions livrées (repo)

Une **pension livrée (repo)** réunit deux opérations liées convenues ensemble : une partie vend des titres contre des espèces à la date de départ et s'engage à racheter des titres équivalents pour un montant fixé à la date de fin. La différence en espèces est le rendement de la pension.

Le Repo Desk de Registerwerk modélise ce flux bilatéral. Il est volontairement distinct du [prêt garanti par des titres](repo-lending.md), où l'emprunteur nantit des garanties dans un pool on-chain isolé et où la dette court en continu.

| | Repo Desk | Prêt garanti par des titres |
|---|---|---|
| Contrepartie | Sociétés désignées, bilatéral | Marché mutualisé |
| Forme juridique/économique | Vente avec rachat convenu | Prêt garanti |
| Prix | Cotation et montant de rachat fixes | Taux variable selon l'utilisation |
| Durée | Dates de départ et de fin | Ouverte jusqu'au remboursement ou à la liquidation |
| Gestion du risque | Décote, appels de marge, substitution | LTV, oracle, liquidation automatique |
| Règlement | Les deux sociétés confirment chaque jambe | Transactions de portefeuille sur un contrat |

## 1. Envoyer la RFQ

Ouvrez **Trader → Repo Desk → New RFQ** et saisissez :

- si vous souhaitez **emprunter des espèces** ou **prêter des espèces** ;
- le titre remis en garantie et la quantité ;
- le principal en espèces et la devise ;
- la date de départ, la date de fin, le taux de pension annuel indicatif et la décote ;
- un règlement DvP ou FoP ; et
- une expiration de la RFQ antérieure à la date de départ.

Utilisez une **RFQ ciblée** pour un groupe de contreparties choisies. Elles seules peuvent la voir et la coter. Utilisez une **RFQ ouverte** (broadcast) pour la découverte des prix auprès de tous les traders éligibles.

!!! warning "La diffusion générale n'est pas anonyme"
    Les sociétés éligibles voient le demandeur et les conditions demandées. Les cotations sont privées, la RFQ ne l'est pas. Utilisez la diffusion ciblée pour des besoins de financement sensibles.

## 2. Comparer les cotations privées

Chaque contrepartie invitée peut maintenir une cotation active et la remplacer jusqu'à l'expiration. Un remplacement est une **nouvelle version de cotation** : la version précédente devient `SUPERSEDED` et ne peut plus être acceptée. Les contreparties ne voient pas les conditions concurrentes. Le demandeur voit ensemble le montant, le taux annuel, la décote, la validité et le message : il compare ainsi l'ensemble économique et pas seulement le taux affiché.

Accepter une cotation rejette les autres et fixe une opération. La demande d'acceptation porte le `termsHash` que le serveur a affiché pour cette version ; si la cotation a été remplacée ou modifiée entre-temps, l'acceptation est refusée (409) et vous examinez les conditions actuelles. Les conditions acceptées sont enregistrées sur l'opération et ne changent plus. Le système calcule :

```text
repurchase amount = cash principal + round(cash principal × annual rate × term days / (basis × 100))
```

(Montant de rachat = principal + rendement arrondi de principal × taux annuel × jours de la durée / (base × 100).) La base de calcul des jours est 360 (ACT/360) par défaut et 365 pour les devises qui utilisent usuellement ACT/365 (par exemple GBP) ; intérêts et montants sont arrondis à l'unité mineure de la devise.

L'interface exprime le taux annuel en pourcentage : 3,25 signifie 3,25 %, et non 0,0325 %.

## 3. Régler les jambes d'ouverture

```mermaid
sequenceDiagram
    participant L as Prêteur d'espèces
    participant D as Repo Desk
    participant B as Emprunteur d'espèces
    L->>B: Principal en espèces
    B->>D: Confirmer les espèces reçues + référence
    B->>L: Titres en garantie
    L->>D: Confirmer la garantie reçue + référence
    D-->>L: Opération OPEN
    D-->>B: Opération OPEN
```

La plateforme ne déduit pas la réception d'une référence de transaction saisie. Chaque **destinataire** confirme la jambe qu'il a reçue. L'opération ne passe à `OPEN` qu'après les deux confirmations. Le DvP reste la méthode privilégiée, car il réduit le risque en principal ; choisir le FoP est une exception opérationnelle explicite, pas un raccourci.

## 4. Gérer la durée

- Chaque jambe a un **payeur**, qui la déclare envoyée (avec une référence), et un **destinataire**, qui la confirme ou la conteste.
- Le prêteur d'espèces peut émettre un **appel de marge** appuyé sur une référence de valorisation et un montant ; le montant ne peut dépasser l'insuffisance qu'implique cette valorisation, et l'emprunteur dispose au moins du délai de régularisation configuré (24 heures par défaut). L'emprunteur déclare le complément livré ; **seule la confirmation du prêteur solde l'appel**.
- L'emprunteur peut demander une **substitution de garantie** (une demande distincte). Si le prêteur l'approuve, les deux jambes doivent être confirmées (prêteur : remplacement reçu ; emprunteur : original restitué) avant que la garantie ne change. La substitution est impossible sur une opération close, en défaut ou contestée, et le remplacement doit passer les mêmes contrôles d'échéance et de détention.
- **Le défaut est un processus en deux étapes.** Le créancier d'une obligation échue signifie un *avis de défaut* ; après le délai de grâce (24 heures par défaut), le défaut peut être déclaré, mais seulement si l'obligation reste inexécutée et que la contrepartie n'a pas déclaré l'avoir exécutée. Si l'emprunteur a payé et que le prêteur l'a confirmé sans jamais restituer la garantie, c'est l'*emprunteur* qui peut déclarer le défaut (le prêteur est alors la partie défaillante). Le prêteur ne peut pas mettre en défaut un emprunteur qui a payé.
- Chaque partie peut ouvrir un **litige** ; l'opération est gelée (ni défaut, ni clôture, ni appel de marge, ni substitution) jusqu'à ce que l'opérateur consigne une issue sur une base juridique, avec un second approbateur. L'opérateur ne tranche pas le fond. Les parties peuvent ajouter des éléments de preuve à tout moment.
- Chaque action est ajoutée au cycle de vie partagé avec la société, l'heure, le montant ou la référence et une note.

### Éligibilité, détentions et garanties

- Les deux sociétés doivent avoir **adhéré** au Repo Desk (administrateur de la société), être un client professionnel ou une contrepartie éligible et passer le contrôle KYC/filtrage. L'annuaire ne liste que les sociétés adhérentes et inscrites (nom et LEI uniquement) ; le sélecteur de garantie n'affiche que les titres que vous détenez réellement.
- Appels de marge, avis et déclarations de défaut protègent une exposition existante : le créancier n'est donc refusé qu'en cas de **blocage ferme**, lorsque la société n'est pas active ou présente un résultat de filtrage des sanctions non résolu. Un KYC expiré ou un Sperrvermerk sur un portefeuille ne désarme pas le prêteur : l'action est exécutée, l'opération est signalée (`PARTY_FLAGGED`) et l'opérateur du registre reçoit une tâche. Les nouvelles expositions, les substitutions et leur approbation conservent le contrôle complet.
- L'emprunteur d'espèces doit détenir au registre les unités remises en garantie, et elles ne doivent pas être grevées : des unités nanties dans une autre pension ouverte, ou proposées ou réservées sur le marché secondaire, ne peuvent pas être nanties à nouveau, et des unités nanties ne peuvent être ni proposées ni vendues. Il s'agit d'une charge interne ; aucune inscription au registre (Sperrvermerk) n'est faite.
- La pension doit se terminer **avant** l'échéance (ou le remboursement anticipé ou en cours) de la garantie, et l'actif remis en garantie ne peut pas être remboursé tant qu'une pension ouverte l'utilise. Les opérations sur titres portant sur la garantie pendant la durée sont consignées sur l'opération et notifiées aux deux parties ; tout paiement compensatoire relève des parties selon leur accord.
- Les deux sociétés ont besoin d'un **LEI** valide. Chaque opération reçoit un UTI et expose les champs SFTR que Registerwerk détient (`GET /api/v1/repo-desk/trades/{id}/sftr-fields`). Registerwerk ne déclare pas au titre de SFTR ; les parties restent responsables. Le règlement est bilatéral et autoconfirmé : il n'existe aucun mécanisme atomique de livraison contre paiement.

Ces contrôles consignent le flux. Ils ne remplacent ni la convention-cadre des parties, ni la liste des garanties éligibles, ni l'agent de valorisation, ni le dispositif de conservation, ni la procédure de litige, ni l'avis juridique applicable sur la compensation avec déchéance du terme.

## 5. Clôturer

À la date de fin, l'une des parties lance le règlement de clôture. Le prêteur d'espèces confirme la réception du montant de rachat fixé ; l'emprunteur confirme la restitution de la garantie. Seules les deux confirmations clôturent l'opération.

!!! info "Ce que démontre la démo"
    La démo démontre la confidentialité des RFQ, le calcul de la durée, les transitions d'état et une trace opérationnelle partagée. Elle ne revendique ni force exécutoire, ni caractère définitif du règlement sur des circuits externes, ni traitement comptable, ni reconnaissance au titre des fonds propres réglementaires, ni compensation exigible avec déchéance du terme.

[Étape 5b : Prêt garanti par des titres :octicons-arrow-right-24:](repo-lending.md){ .md-button .md-button--primary }
