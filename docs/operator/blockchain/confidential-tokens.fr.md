---
title: Jetons confidentiels (Zama fhEVM)
---

# Mise en place des jetons confidentiels (Zama fhEVM) { #confidential-token-setup-zama-fhevm }

Ce guide traite du déploiement et de l'administration de jetons ERC-20/ERC-3643 confidentiels avec le
fhEVM de Zama.

## Prérequis { #prerequisites }

1. Une chaîne dotée du fhEVM de Zama : Ethereum ou Polygon, ou leurs testnets Sepolia et Polygon Amoy.
   Elle doit être marquée comme [compatible avec Amsterdam](../../platform/glamsterdam.md) dans la
   configuration des chaînes (Sepolia l'est par défaut).
2. `EwpgConfidentialFactory` déployée sur cette chaîne (`script/DeployConfidentialFactory.s.sol`) et
   définie comme `registerwerk.contracts.confidential-factory.<chain>`.
3. Pour `CONF_ERC3643` : un `IdentityRegistry` T-REX pour cette chaîne, défini comme
   `registerwerk.contracts.confidential-identity-registry.<chain>`. S'il n'est pas défini, le déploiement
   échoue.
4. Les adresses de lecteur, limitées au déchiffrement, de l'opérateur et d'un auditeur, définies comme
   `registerwerk.contracts.confidential-operator-viewer.<chain>` et
   `.confidential-auditor-viewer.<chain>`. Elles deviennent dès le premier bloc des lecteurs de chaque
   jeton confidentiel déployé sur cette chaîne.
5. `zama-relayer` en fonctionnement (`docker compose --profile confidential up`) avec la clé privée du
   lecteur de l'opérateur **chiffrée sous enveloppe** (voir [ci-dessous](#the-relayer-sidecar)), et
   `registerwerk.zama.relayer-url` du backend pointant vers lui.

## Déploiement { #deploying }

Le parcours habituel de déploiement d'un actif, comme pour tout autre standard :

```bash
curl -X POST http://localhost:48080/api/v1/assets/{assetId}/deploy \
  -H "Authorization: Bearer $OPERATOR_JWT" \
  -d '{ "chain": "ETHEREUM", "network": "TESTNET" }'
```

Le backend achemine `CONF_ERC20`/`CONF_ERC3643` vers `ConfidentialErc20Service`/
`ConfidentialErc3643Service`, qui appellent
`EwpgConfidentialFactory.deployConfidentialErc20`/`deployConfidentialErc3643` : de véritables transactions
Web3j, qui transmettent comme `initialViewers` les adresses de lecteur configurées de l'opérateur et de
l'auditeur.

## Actions de l'opérateur { #operator-actions }

Tous les chemins ci-dessous commencent par `/api/v1/assets/{id}/deployments/{depId}`. « Quatre yeux »
signifie step-up plus un second approbateur dont l'approbation est liée à la requête.

| Action | Point de terminaison | Remarques |
|---|---|---|
| Émission confidentielle | `POST .../issuer/mint-confidential` | Le sidecar chiffre le montant ; aucun portefeuille n'est nécessaire. Quatre yeux (`ISSUER_MINT_CONFIDENTIAL`) ; la destination doit être un titulaire inscrit et filtré, comme pour une émission ordinaire |
| Destruction forcée (§26 Einziehung) | `POST .../admin/force-burn-confidential` | Quatre yeux (`FORCE_BURN_EWG26`). Sur `CONF_ERC3643`, elle appelle `forceConfidentialBurn`, qui fonctionne malgré une pause, un blocage, un gel ou un module de règles |
| Transfert forcé (§24), `CONF_ERC3643` uniquement | `POST .../admin/confidential-forced-transfer` | Quatre yeux (`FORCED_TRANSFER_EWG24`) |
| Pause / reprise, `CONF_ERC3643` | `POST .../admin/confidential-pause`, `-unpause` | |
| Bloquer / débloquer une adresse, `CONF_ERC3643` | `POST .../admin/confidential-freeze`, `-unfreeze` (et les génériques `/freeze`, `/unfreeze`) | Appelle `blockUser` / `unblockUser` : l'adresse entière, pas un montant. Le déblocage exige quatre yeux (`UNFREEZE`) et il est refusé sous un Sperrvermerk actif |
| Ajouter un lecteur | `POST .../admin/confidential-add-viewer` | Quatre yeux (`CONFIDENTIAL_VIEWER_GRANT`). S'applique aux handles créés à partir de ce moment |
| Retirer un lecteur | `POST .../admin/confidential-remove-viewer` | N'arrête que les autorisations futures ; l'ACL de Zama n'a pas de révocation |
| Rapprochement registre-chaîne | `GET /api/v1/assets/{id}/confidential-reconciliation` | Déchiffre le solde de chaque titulaire avec la clé de lecteur du sidecar et le compare au registre. `REGISTRY_ADMIN` ou `AUDIT` |
| Révéler avec votre propre portefeuille | Portail opérateur → actif → **Confidential Balances** | Sepolia ou Polygon Amoy ; un contrôle croisé indépendant du rapprochement sans navigateur |
| Divulgation publique de l'offre | `requestSupplyDisclosure()`, puis `fulfillSupplyDisclosure(requestId, cleartexts, proof)` | Appels on-chain, sans point de terminaison d'API. Chaque demande est liée au handle de l'offre au moment de la demande ; `lastDisclosedSupply` conserve le chiffre de la demande honorée la plus récente |

Le gel d'un **montant** chiffré (`setConfidentialFrozen`), `recoverAddress` et l'installation de modules
hook n'ont pas encore de point de terminaison d'API ; ce sont des appels au contrat par l'agent ou
l'administrateur du jeton.

Une opération forcée soumise est vérifiée à partir du reçu : le handle de montant de l'événement
`ConfidentialTransfer` est déchiffré, car un transfert que le solde ne couvre pas déplace zéro sans
annuler la transaction.

## Le sidecar relayer { #the-relayer-sidecar }

`zama-relayer/` est le service propre à Registerwerk autour de `@zama-fhe/sdk`, construit et livré depuis
ce dépôt. Il chiffre les montants des transactions soumises par le backend et effectue le déchiffrement
sans navigateur. Les portails dialoguent directement avec le relayer de Zama et ne l'utilisent jamais.

La clé de lecteur n'est acceptée que chiffrée sous enveloppe. Générez une clé dédiée (jamais un
portefeuille qui signe des transactions) et enveloppez-la une fois, hors ligne :

```bash
cd zama-relayer
RELAYER_KEK_MASTER_KEY=<master-key> npm run wrap-operator-key -- <0x-private-key>
```

Définissez le résultat comme `ZAMA_OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED` et la clé maîtresse comme
`ZAMA_RELAYER_KEK_MASTER_KEY`. La valeur encapsulée se décrit elle-même (un en-tête `RWK2`, AES-256-GCM sous une clé HKDF-SHA-384) ; une valeur encapsulée par une version antérieure fonctionne toujours et le sidecar avertit au démarrage tant que vous n'avez pas réencapsulé la clé. Avec un `OPERATOR_DECRYPT_PRIVATE_KEY` en clair, le sidecar refuse de
démarrer. Autres variables : `ZAMA_CONFIG_PRESET` (`sepolia`, `mainnet`, `polygon`, `polygon-amoy` ou
`custom`), `ZAMA_NETWORK_RPC_URL` (par défaut `ETH_SEPOLIA_RPC` dans Compose),
`ZAMA_FHE_RELAYER_API_KEY` pour un relayer hébergé qui authentifie et, côté backend,
`REGISTERWERK_ZAMA_RELAYER_URL`.

```bash
docker compose --profile confidential up
```

### Mode production du relayer et révocation de la clé de lecteur { #relayer-production-mode-and-viewer-key-revocation }

!!! warning "Gestion de la clé de déchiffrement de l'opérateur"
    Avec `RELAYER_PRODUCTION_MODE=true` (valeur par défaut du chart Helm ; désactivé dans Compose), le
    sidecar refuse le fournisseur de KEK conservée dans l'environnement (`ENV_VAR`), car ce secret se
    trouve à côté de la clé qu'il protège. Les fournisseurs KMS
    (`RELAYER_KEK_PROVIDER=AWS_KMS|GCP_KMS|AZURE_KEY_VAULT`) sont des emplacements réservés qui signalent
    « non configuré » tant qu'aucun client du fournisseur n'est branché (décision suspendue T7-05) ;
    aujourd'hui, le mode production requiert donc l'exception explicite, journalisée comme avertissement,
    `RELAYER_ALLOW_ENV_KEK=true`. Il exige aussi un `RELAYER_API_KEY` d'au moins 32 octets et un
    `OPERATOR_DECRYPT_DURATION_DAYS` explicite (1 à 365, le maximum du KMS ; 365 par défaut) : la durée de
    vie de l'autorisation de déchiffrement et de la paire de clés de transport du sidecar (décision ouverte
    T7-07). Le sidecar conserve les deux uniquement en mémoire.

Si la clé de lecteur a pu être compromise, révoquez-la jeton par jeton :

1. `POST .../admin/confidential-remove-viewer` pour cette adresse sur **chaque** jeton confidentiel où elle
   était enregistrée.
2. Générez une nouvelle clé, enregistrez son adresse avec `confidential-add-viewer` sur chaque jeton,
   enveloppez-la et redéployez le sidecar.
3. Le retrait n'arrête que les autorisations futures : les handles que l'ancienne clé pouvait déjà
   déchiffrer restent déchiffrables.

## Déchiffrement des soldes dans les portails { #balance-decryption-in-the-portals }

La révélation d'un solde et le chiffrement d'un montant de transfert se font **dans le navigateur** : le
portefeuille connecté signe une autorisation de déchiffrement et `@zama-fhe/sdk` dialogue directement avec
le relayer de Zama (`FheClientService` : révélation et transfert par l'investisseur et vue de l'émetteur
dans `frontend-customer`, panneau opérateur et auditeur dans `frontend-operator`). Le backend n'intervient
pas. Cela fonctionne sur Sepolia et Polygon Amoy.
