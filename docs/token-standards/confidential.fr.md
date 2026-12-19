---
title: Jetons confidentiels (Zama fhEVM)
description: Jetons ERC-20 et ERC-3643 préservant la confidentialité grâce au chiffrement totalement homomorphe de Zama — le cycle complet de chiffrement et de déchiffrement, de bout en bout.
---

# Jetons confidentiels (Zama fhEVM) { #confidential-tokens-zama-fhevm }

Les jetons confidentiels recourent au **chiffrement totalement homomorphe (FHE)** pour soustraire les soldes
et les montants transférés à la vue du public, tout en conservant les capacités de conformité et d'audit
exigées par les régulateurs.

!!! warning "Registerwerk est le client"
    Les parties autorisées à déchiffrer des soldes confidentiels (émetteurs, investisseurs, opérateur du
    registre et auditeur) agissent toutes *via* Registerwerk ; l'ensemble du cycle de chiffrement et de
    déchiffrement en fait donc partie : contrats, sidecar relayer dans le dépôt, services backend et
    intégration navigateur dans les deux portails. La [matrice d'état](#status) indique ce qui a été éprouvé
    sur un réseau réel et ce qui ne l'a pas été.

---

## Standards confidentiels pris en charge { #supported-confidential-standards }

| Standard | Fondé sur | État chiffré |
|---|---|---|
| `CONF_ERC20` | jeton fongible confidentiel ERC-7984 (`ERC7984Freezable`) | soldes `euint64`, montants transférés, offre, montants gelés |
| `CONF_ERC3643` | jeton d'actif réel ERC-7984 (`ERC7984Rwa`, `ERC7984Hooked`) avec un identity registry ERC-3643 | de même ; les identités et l'éligibilité sont publiques |

Les deux reposent sur
[OpenZeppelin Confidential Contracts](https://docs.openzeppelin.com/confidential-contracts) 0.5.3 et sur
`@fhevm/solidity` 0.13.4 de Zama. Sources : `contracts/src/confidential/` (`EwpgConfidentialBase`,
`ConfidentialERC20`, `ConfidentialERC3643`), déployés au moyen de
`contracts/src/factory/EwpgConfidentialFactory.sol`. Les deux comptent des **unités entières**
(`decimals() == 0`), comme tout autre jeton à unités de registre.

---

## Sur quelles chaînes cela fonctionne { #which-chains-run-this }

Zama déploie les contrats hôtes fhEVM sur **Ethereum et Polygon**, avec les testnets **Sepolia** et
**Polygon Amoy** ; le `ZamaConfig` de la bibliothèque épinglée contient les adresses des quatre, et
`AssetDeploymentService.FHEVM_CHAINS` accepte exactement `ETHEREUM` et `POLYGON`. Le
[contrôle Glamsterdam](../platform/glamsterdam.md) s'applique en plus : la configuration de la chaîne doit
être marquée comme compatible avec Amsterdam, ce qui n'est vrai par défaut aujourd'hui que pour Sepolia.

Le chiffrement et le déchiffrement dans le navigateur sont limités à **Sepolia et Polygon Amoy**. Le relayer
mainnet de Zama exige une clé d'API, qui ne doit pas être livrée à un navigateur ; le mainnet nécessite donc
d'abord un proxy relayer côté serveur.

Les adresses des contrats hôtes FHEVM sont injectées à la construction
(`EwpgConfidentialBase.FhevmInfra`, `EwpgConfidentialFactory.setFhevmInfra`) : un déploiement nouveau ou
modifié de l'infrastructure de Zama demande une configuration, pas une modification de contrat.

---

## Qui peut déchiffrer quoi : le modèle d'ACL des lecteurs { #who-can-decrypt-what-the-viewer-acl-model }

Les autorisations de l'ACL de Zama sont cumulatives et portent sur chaque handle de chiffré : dès qu'une
adresse reçoit `allow` sur un handle, cette autorisation est permanente pour ce handle (il n'y a pas de
révocation). Registerwerk s'en sert au sein d'**un seul contrat confidentiel par actif** :

- **Chaque titulaire peut déchiffrer le handle de son propre solde**, et l'expéditeur et le destinataire
  peuvent déchiffrer le montant déplacé entre eux (deux comportements d'ERC-7984). Un titulaire n'est jamais
  autorisé sur le solde d'un autre.
- **Un petit ensemble de « lecteurs » du registre** (l'opérateur et un auditeur et, s'il est ajouté après le
  déploiement, le portefeuille de l'émetteur) est en outre autorisé sur **chaque** handle de solde, d'offre
  totale et de montant transféré créé tant qu'il est lecteur.
- Les lecteurs sont provisionnés comme `initialViewers` au déploiement (à partir de
  `registerwerk.contracts.confidential-operator-viewer.*` et `.confidential-auditor-viewer.*`) et gérés
  ensuite par `POST .../admin/confidential-add-viewer` / `-remove-viewer`.

`ERC7984ObserverAccess` n'est pas utilisé : seul le compte lui-même peut y désigner son observateur, ce qui
ne permet pas d'exprimer un droit de regard imposé par le registre.

Un contrat doté d'une ACL offre le même cloisonnement qu'un contrat par investisseur, au coût de déploiement
habituel et sans rapprochement de l'offre par investisseur.

---

## Ce que font les contrats { #what-the-contracts-do }

**Les deux standards**

- Transferts ERC-7984 : `confidentialTransfer`, `confidentialTransferFrom` et les variantes `…AndCall`. La
  délégation passe par des **opérateurs** (`setOperator(operator, until)`) ; il n'y a pas d'autorisation par
  montant.
- Un transfert que le solde non gelé ne couvre pas déplace **zéro** au lieu d'échouer (la règle d'ERC-7984,
  car un échec révélerait le solde). L'événement `ConfidentialTransfer` porte le handle du montant
  réellement déplacé.
- Les émissions et destructions sont des événements `ConfidentialTransfer` depuis ou vers l'adresse zéro.
- `requestSupplyDisclosure` / `fulfillSupplyDisclosure` : le registre rend le handle de l'offre totale
  déchiffrable publiquement ; n'importe qui relaie le texte en clair et la preuve de déchiffrement du KMS, et
  le contrat vérifie les signatures (`FHE.checkSignatures`) avant d'enregistrer le chiffre.
- Documents eWpG (`EwpgDocumentManagement`).

**`CONF_ERC20`** appartient au registre (`Ownable2Step`) : `confidentialMint`, `confidentialBurn`,
`setConfidentialFrozen` (gèle un montant chiffré d'un solde).

**`CONF_ERC3643`** dispose d'un rôle d'administrateur et d'un rôle d'agent :

- **Éligibilité :** le contrôle T-REX `IIdentityRegistry.isVerified` s'applique à tout destinataire et à
  l'expéditeur d'un transfert ordinaire.
- `pause` / `unpause`, `blockUser` / `unblockUser`, `setConfidentialFrozen`, `confidentialMint`,
  `confidentialBurn`, `recoverAddress`.
- **Corrections du registre :** `forceConfidentialTransferFrom` (eWpG §24 Berichtigung),
  `forceConfidentialBurn` (§26 Einziehung) et `recoverAddress` s'exécutent malgré une pause, une adresse
  bloquée, un montant gelé ou le veto d'une règle de transfert. L'exemption est liée à la fonction appelée :
  un module de règles qui rappelle le jeton pendant une correction n'en bénéficie pas.
- Les **règles de transfert** sont des modules hook ERC-7984 (`installModule`), par exemple
  `ERC7984BalanceCapHookModule` d'OpenZeppelin. Elles remplacent l'ancienne interface
  `IConfidentialCompliance`.

---

## Le cycle de chiffrement et de déchiffrement : qui fait quoi { #status }

| Acteur | Action | Comment | État |
|---|---|---|---|
| Investisseur | Révéler son solde | Navigateur : `FheClientService.userDecrypt` (le portefeuille signe une autorisation de déchiffrement) | Réalisé dans `frontend-customer` |
| Investisseur | Transfert confidentiel | Navigateur : `FheClientService.encrypt64`, puis le portefeuille soumet `confidentialTransfer` | Réalisé dans `frontend-customer` |
| Émetteur | Émission confidentielle | Le backend chiffre via le sidecar `zama-relayer`, puis soumet : `POST .../issuer/mint-confidential` | Réalisé |
| Émetteur | Révéler les soldes des titulaires | Navigateur, en tant que lecteur enregistré | Réalisé dans `frontend-customer` |
| Opérateur | Déchiffrement sans navigateur pour le rapprochement | La clé de lecteur dédiée du sidecar : `GET .../confidential-reconciliation` | Réalisé |
| Opérateur / auditeur | Révéler et rapprocher avec son propre portefeuille | `frontend-operator`, onglet **Confidential Balances** | Réalisé |
| Opérateur | Destruction forcée (§26) | `POST .../admin/force-burn-confidential` | Réalisé |
| Opérateur | Transfert forcé (§24), `CONF_ERC3643` | `POST .../admin/confidential-forced-transfer` | Réalisé |
| Opérateur | Pause, blocage et déblocage d'une adresse, `CONF_ERC3643` | `.../admin/confidential-pause`, `-unpause`, `-freeze`, `-unfreeze` (le gel générique y est aussi acheminé) | Réalisé |
| Opérateur | Geler un montant chiffré, récupérer une adresse, installer des modules de règles | fonctions du contrat uniquement | Pas de point de terminaison d'API |
| Régulateur | Divulgation publique de l'offre totale | on-chain `requestSupplyDisclosure` / `fulfillSupplyDisclosure` | Testé avec Foundry contre des mocks des contrats hôtes ; pas de point de terminaison d'API |
| — | Voie de paiement confidentielle (montants chiffrés dans la jambe espèces de la DvP) | — | Non réalisé |

**Ce qui a été éprouvé sur le testnet réel de Zama** (2026-11-28, données synthétiques) :
`/v1/encrypt-input` du sidecar et le chiffrement du client navigateur ont chacun produit un handle de
chiffré avec sa preuve d'entrée ; dans un navigateur sans interface soumis à la Content-Security-Policy des
portails, une demande de déchiffrement a sollicité du portefeuille une signature d'autorisation et a été
correctement refusée pour un compte sans autorisation ACL. **Non éprouvé :** un jeton confidentiel déployé ;
aucune transaction n'a donc été minée et aucun solde autorisé déchiffré sur un réseau réel. Les contrats sont
testés contre des mocks en clair des contrats hôtes (`contracts/test/mocks/MockFhevm.sol`).

---

## Déployer un actif confidentiel { #deploying-a-confidential-asset }

1. Déployez la factory sur une chaîne dotée du fhEVM de Zama :
   `forge script script/DeployConfidentialFactory.s.sol --rpc-url $ETH_SEPOLIA_RPC --broadcast`
   (elle reprend les adresses des contrats hôtes de `ZamaConfig`).
2. Affectez à `registerwerk.contracts.confidential-factory.<chain>` son adresse, et à
   `.confidential-operator-viewer.<chain>` / `.confidential-auditor-viewer.<chain>` les adresses de lecteur
   dédiées, limitées au déchiffrement.
3. Pour `CONF_ERC3643`, provisionnez un `IdentityRegistry` T-REX et définissez
   `registerwerk.contracts.confidential-identity-registry.<chain>` ; à défaut, le déploiement échoue.
4. Démarrez le sidecar (`docker compose --profile confidential up`) avec la clé du lecteur de l'opérateur,
   chiffrée sous enveloppe, et faites pointer le backend vers lui (`registerwerk.zama.relayer-url`). Voir
   [Opérateur : jetons confidentiels](../operator/blockchain/confidential-tokens.md).
5. Émettez l'actif en `CONF_ERC20` ou `CONF_ERC3643` sur `ETHEREUM` ou `POLYGON`.

Voir [EVM confidentielle](../blockchains/confidential-evm.md) pour la configuration de l'infrastructure.
