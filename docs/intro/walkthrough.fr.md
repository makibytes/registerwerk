---
title: Une émission de bout en bout
description: Une obligation, du brouillon de l'émetteur aux positions des investisseurs, dans les portails client et opérateur, avec vidéo et captures.
---

# Une émission de bout en bout { #an-issuance-from-start-to-finish }

Une obligation va du brouillon de l'émetteur aux positions de deux investisseurs. L'émetteur et les investisseurs utilisent le portail client, le personnel du registre le portail opérateur. Les images et la vidéo proviennent d'une exécution scriptée sur la pile de démonstration. Toutes les sociétés et personnes sont fictives.

!!! note "Ce qui est réel ici"
    Le jeton est un véritable contrat ERC-20 sur la chaîne de développement locale de la démo (Anvil, avec l'identifiant de chaîne de Sepolia). Aucun réseau public n'est touché. **Aucun argent ne circule :** l'étape de paiement enregistre la confirmation, par le teneur de registre, de la réception des fonds. La visite montre le comportement du logiciel, pas qu'une émission est licite.

<video controls preload="metadata" width="100%" poster="../../../assets/walkthrough/01-issuer-draft.png">
  <source src="../../../assets/walkthrough/issuance.mp4" type="video/mp4">
  Votre navigateur ne peut pas lire la vidéo ; les captures ci-dessous montrent les mêmes étapes.
</video>

## 1. L'émetteur prépare une obligation { #draft }

L'émetteur décrit l'instrument, choisit la juridiction, joint un term sheet, sélectionne Ethereum, testnet et ERC-20, puis soumet le brouillon pour approbation.

![Le formulaire de nouvelle émission du portail client](../assets/walkthrough/01-issuer-draft.png)

## 2. Le teneur de registre examine et approuve { #review-and-approve }

L'émission apparaît dans le portail opérateur. La liste KYC de cet écran informe la personne qui examine ; l'approbation reste possible tant qu'elle signale des documents manquants, comme pour cette société de démonstration.

![L'émission en cours d'examen dans le portail opérateur](../assets/walkthrough/02-registrar-review.png)

## 3. L'émetteur déploie, le teneur de registre émet { #deploy-and-issue }

L'émetteur déploie le jeton depuis le portail client. Une fois le déploiement final, le teneur de registre marque l'actif comme émis, ce qui ouvre le marché primaire.

![Le déploiement confirmé](../assets/walkthrough/03-registrar-deployment.png)

## 4. Deux investisseurs souscrivent { #subscribe }

Chaque investisseur saisit l'identifiant de l'actif, communiqué par l'émetteur, un portefeuille déjà rattaché à sa société, et le montant. Ensemble, ils demandent 12 000 unités sur une émission de 10 000.

![L'ordre de souscription d'un investisseur](../assets/walkthrough/04-investor-order.png)

## 5. Le teneur de registre alloue { #allocate }

Le second ordre est réduit à 4 000 unités. Le portail client n'a pas d'écran où l'émetteur alloue, bien que l'API le permette.

![L'allocation d'une émission sursouscrite](../assets/walkthrough/05-registrar-allocation.png)

## 6. Les investisseurs acceptent { #accept }

Chaque investisseur accepte l'allocation et reçoit une référence de paiement et une échéance.

![Les instructions de paiement après acceptation](../assets/walkthrough/06-investor-payment.png)

## 7. Confirmer le paiement et déposer le règlement { #file-the-settlement }

Avec un code à usage unique, le teneur de registre confirme la réception du paiement. Le règlement admet aussi le portefeuille de l'investisseur au jeton : il exige donc un **second approbateur**. La boîte de dialogue dépose la requête exacte et attend. Pour cette obligation, une unité vaut un euro et aucune modalité obligataire n'est encore saisie : le logiciel ne peut donc pas calculer le montant dû et enregistre celui que saisit le teneur de registre ([limites connues](../platform/known-limitations.md)).

![La boîte de règlement en attente d’un second approbateur](../assets/walkthrough/07-registrar-four-eyes.png)

## 8. Une seconde personne approuve { #second-approval }

Un responsable conformité voit la requête exacte dans sa boîte d'approbation et l'approuve avec son propre code. L'approbation est à usage unique et liée à cette requête.

![La requête dans la boîte du second approbateur](../assets/walkthrough/08-approver-inbox.png)

## 9. L'investisseur détient la position { #position }

Le teneur de registre confirme ensuite avec son propre code. Une seule transaction `mintAndWhitelist` ajoute le portefeuille à la liste blanche et crée les unités. L'ordre reste en attente jusqu'à ce que la création soit finale et indexée, ici par [l'indexeur de secours par RPC](../operator/indexers/evm-rpc.md) ; la synchronisation des titulaires crédite alors le registre.

![La nouvelle position dans le portefeuille de l'investisseur](../assets/walkthrough/09-investor-position.png)

## 10. L'émetteur consulte le registre { #register }

La vue de l'émetteur liste les deux investisseurs avec leurs unités.

![Les titulaires inscrits dans la vue de l'émetteur](../assets/walkthrough/10-issuer-register.png)

## L'enregistrer vous-même { #record-it-yourself }

Le script échoue en cas d'erreur de page, d'erreur de console ou de requête en échec. Il lui faut une pile fraîchement alimentée, car il crée précisément cette obligation.

```bash
docker compose down -v && docker compose up -d --build --wait   # with a copy of .env.example.test
cd docs && npm ci && npm run record:walkthrough && ./scripts/render-walkthrough.sh
```
