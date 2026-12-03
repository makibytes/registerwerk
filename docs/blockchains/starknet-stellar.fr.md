---
title: StarkNet et Stellar
description: État de la prise en charge et configuration des blockchains StarkNet (Cairo) et Stellar (Soroban).
---

# StarkNet et Stellar { #starknet-stellar }

Registerwerk contient des intégrations Starknet et Stellar aux limites opérationnelles explicites. Aucune
des deux ne doit être considérée comme validée pour la production sans tests propres au réseau.

---

## StarkNet { #starknet }

StarkNet est un ZK-rollup sur Ethereum qui utilise le langage de contrats intelligents **Cairo**. Il offre
une sécurité équivalente à celle d'Ethereum avec des coûts de transaction nettement inférieurs.

### Types de jetons pris en charge { #supported-token-types }

| Énumération | Description |
|---|---|
| `STARKNET_ERC20` | Équivalent Cairo d'ERC-20 |
| `STARKNET_ERC3525` | ERC-3525 semi-fongible en Cairo — obligations en tranches |

### Statut { #status }

`StarknetTokenService` envoie des transactions de version 3 : il estime chaque frais avec
`starknet_estimateFee`, fixe les bornes de ressources 50 % au-dessus de l'estimation et refuse d'envoyer
si le maximum possible dépasse `registerwerk.chains.starknet.max-fee-fri` (50 STRK par défaut). Les
contrats de jetons sont déployés au moyen de
l'[Universal Deployer Contract](https://docs.openzeppelin.com/contracts-cairo/4.x/udc) d'OpenZeppelin ;
leur adresse est donc connue avant la confirmation du déploiement. Un déploiement n'est confirmé que
lorsque sa transaction est `SUCCEEDED` et `ACCEPTED_ON_L1` ; une transaction annulée ou rejetée le marque
comme échoué. Les autres transactions du registre suivent la même règle : acceptées sur L2, elles restent
en attente, ce qui peut durer des heures. `StarknetTransferSyncService` indexe les événements de transfert
ERC-20/ERC-3525.

`StarknetDevnetIT` exécute le parcours contre starknet-devnet : déploiement du compte, déploiement des deux
jetons, émission, un transfert, finalité et indexation. Il s'exécute en CI (et en local avec
`STARKNET_DEVNET_IT=true`) dans des conteneurs jetables ; il n'a pas été exécuté contre Sepolia ni le
mainnet.

!!! note "Opérations Starknet depuis le backend"
    Pour l'ERC-20 Cairo, le backend ajoute et retire des titulaires de la liste blanche, émet (une souscription
    se règle par une liste blanche puis une émission), gèle et dégèle une adresse et force un transfert, signé avec
    le compte du registre. Un Sperrvermerk au titre du §16 atteint l'ERC-20 et l'ERC-3525 Cairo sous forme de gel ;
    il est confirmé lorsque son bloc est final sur L1, ce qui peut prendre des heures. La destruction, la pause et
    le plafond d'offre ne sont pas raccordés : appliquez-les sur la chaîne avec des outils externes et vérifiez le
    résultat.

### Contrats { #contracts }

Les sources Cairo se trouvent dans `contracts/cairo/` (Scarb 2.22.0, Starknet Foundry 0.65.0, épinglés dans
`.tool-versions`). `EwpgERC20` repose sur le composant ERC-20 d'OpenZeppelin Cairo Contracts 4.0.1, les
contrôles du registre (liste blanche, gel, pause, plafond d'émission, opérations forcées, passation en deux
étapes) étant appliqués dans son hook de transfert. `EwpgERC3525` implémente lui-même ERC-3525 (il
n'existe pas de base Cairo auditée). Les deux comptent des unités entières (0 décimale) et utilisent des
`ByteArray` pour les noms et symboles. Les points d'entrée suivent les conventions de nommage de Starknet
(`balance_of`, et non `balanceOf`).

### Mise en place par réseau { #setup-per-network }

1. **Déclarez les classes de jetons** une fois, avec un compte approvisionné qui vous appartient :

    ```bash
    cd contracts/cairo && scarb build
    sncast --account <declarer> declare --contract-name EwpgERC20 --url <rpc-url>
    sncast --account <declarer> declare --contract-name EwpgERC3525 --url <rpc-url>
    ```

    Affectez à `STARKNET_ERC20_CLASS_HASH` et `STARKNET_ERC3525_CLASS_HASH` les class hashes affichés
    (`registerwerk.chains.starknet.erc20-class-hash`, `.erc3525-class-hash`). Sans eux, le déploiement du
    contrat concerné est refusé.

2. **Choisissez la classe de compte.** Affectez à `STARKNET_ACCOUNT_CLASS_HASH` le class hash d'une classe
    de compte OpenZeppelin (argument du constructeur : la clé publique) déclarée sur le réseau. Les adresses
    des portefeuilles de l'opérateur en dérivent : choisissez-la avant de créer des portefeuilles, car la
    changer ensuite ne déplace pas les comptes existants.

3. **Créez le signataire.** Dans le portail opérateur, générez (ou importez) un portefeuille `STARKNET` et
    définissez-le comme portefeuille par défaut de la chaîne Starknet. Sur une chaîne Starknet, seul un
    portefeuille Starknet peut signer.

4. **Approvisionnez et déployez le compte.** Envoyez des STRK à l'adresse du portefeuille, puis utilisez
    **Deploy account** sur la page du portefeuille
    (`POST /api/v1/admin/starknet/chains/{chainConfigId}/account/deploy` ; step-up et second approbateur).
    Le compte paie son propre déploiement.

Les class hashes sont des réglages uniques : un déploiement du backend sert donc les classes d'un seul
réseau Starknet. Comme les class hashes ne dépendent que du contenu de la classe, les mêmes sources et le
même compilateur donnent le même hash sur Sepolia et sur le mainnet.

### Réseaux { #networks }

| Réseau | Énumération réseau | Remarques |
|---|---|---|
| StarkNet mainnet | `MAINNET` | Production — class hash obligatoire |
| StarkNet Sepolia | `TESTNET` | Développement/tests |

---

## Stellar { #stellar }

Les contrats intelligents de Stellar s'exécutent sur **Soroban**. Registerwerk y déploie son propre jeton
réglementé.

### Type de jeton pris en charge { #supported-token-type }

| Énumération | Description |
|---|---|
| `SOROBAN_RWA` | Jeton RWA d'OpenZeppelin Stellar Contracts, comptant des unités entières (0 décimale) |

### Contrats { #stellar-contracts }

`contracts/soroban/` (Rust ; soroban-sdk 28,
[OpenZeppelin Stellar Contracts](https://github.com/OpenZeppelin/stellar-contracts) 0.8.0, la version qui
fixe la version de soroban-sdk) contient trois contrats. Le compte du registre est administrateur et
gestionnaire de tous.

| Contrat | Rôle |
|---|---|
| `registerwerk-rwa-token` | Émission, destruction, transfert forcé, récupération, gel total ou partiel d'adresses, pause. Les destinations multiplexées sont refusées, de sorte que le titulaire est toujours visible |
| `registerwerk-identity-allowlist` | Le vérificateur d'identité du jeton : la liste des titulaires vérifiés du registre, avec des destinations de récupération nommées. L'identité et le KYC restent hors chaîne |
| `registerwerk-compliance` | Les hooks de conformité d'OpenZeppelin, sans modules |

La compilation des contrats nécessite `stellar contract build` (stellar CLI).

### Mise en place par réseau { #stellar-setup-per-network }

1. **Téléversez le code des contrats** une fois, avec un compte approvisionné qui vous appartient :

    ```bash
    cd contracts/soroban && stellar contract build
    for c in registerwerk_rwa_token registerwerk_identity_allowlist registerwerk_compliance; do
      stellar contract upload --wasm target/wasm32v1-none/release/$c.wasm --source-account <uploader> --network testnet
    done
    ```

    Affectez à `STELLAR_TOKEN_WASM_HASH`, `STELLAR_ALLOWLIST_WASM_HASH` et `STELLAR_COMPLIANCE_WASM_HASH`
    (`registerwerk.chains.stellar.*-wasm-hash`) les hashes affichés.

2. **Configurez Stellar RPC** pour la chaîne (portail opérateur → nœuds réseau). La ligne testnet
    préremplie utilise `https://soroban-testnet.stellar.org`. La SDF n'exploite pas de RPC mainnet public :
    la ligne mainnet préremplie est désactivée, avec une URL fictive, tant que vous n'avez pas saisi celle
    d'un fournisseur. Le backend refuse un nœud dont la phrase de réseau ne correspond pas au type de réseau
    de la chaîne.

3. **Créez le signataire :** un portefeuille `STELLAR` (graine Ed25519), défini par défaut pour la chaîne
    et approvisionné en XLM (Friendbot sur le testnet).

### Statut { #stellar-status }

`SorobanTokenService` déploie un jeton en quatre transactions (conformité, allowlist, jeton, liaison),
chacune étant attendue ; un ledger clos est final, un déploiement est donc confirmé dès que l'appel de
déploiement se termine. Chaque frais est plafonné par `registerwerk.chains.stellar.max-fee-stroops` (50 XLM
par défaut). Le sondage des transactions lit les résultats avec `getTransaction`.

`StellarTransferSyncService` comptabilise, par déploiement, les événements `transfer` (y compris les
transferts forcés et les récupérations), `mint` et `burn` de Stellar RPC `getEvents`. Stellar RPC ne
conserve les événements que pendant une fenêtre de rétention de quelques jours : un curseur qui en sort
arrête l'indexeur avec une erreur au lieu de sauter le trou, et un déploiement indexé pour la première fois
après cette fenêtre a un historique à rapprocher depuis une archive.

`StellarQuickstartIT` compile les contrats, les téléverse sur un réseau local, déploie via le backend,
ajoute des titulaires à l'allowlist, émet, transfère de force, détruit et indexe. Il s'exécute en CI (et en
local avec `STELLAR_QUICKSTART_IT=true`) dans des conteneurs jetables ; il n'a pas été exécuté contre le
testnet public ni le mainnet.

!!! note "Opérations Stellar depuis le backend"
    Pour le jeton RWA Soroban, le backend ajoute et retire des titulaires de l'allowlist, émet, gèle et dégèle
    une adresse et force un transfert, signé avec le compte du registre, qui doit être le gestionnaire du jeton.
    Un Sperrvermerk au titre du §16 atteint le jeton sous la forme de `set_address_frozen`. La destruction, la
    pause et les changements de conformité ne sont pas raccordés : appliquez-les sur la chaîne avec des outils
    externes et vérifiez le résultat.
