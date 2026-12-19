---
title: EVM confidentielle (Zama fhEVM)
description: Sur quelles chaînes les contrats confidentiels de Registerwerk fonctionnent réellement et de quelle infrastructure ils ont besoin.
---

# EVM confidentielle (Zama fhEVM) { #confidential-evm-zama-fhevm }

Les contrats confidentiels de Registerwerk (`ConfidentialERC20`, `ConfidentialERC3643`) implémentent
**ERC-7984** sur le fhEVM de **Zama**. Versions épinglées :

| Élément | Paquet | Version |
|---|---|---|
| Bibliothèque FHE Solidity | `@fhevm/solidity` (avec `encrypted-types` 0.0.4) | 0.13.4 |
| Contrats de base des jetons | `@openzeppelin/confidential-contracts` | 0.5.3 |
| SDK du sidecar et du navigateur | `@zama-fhe/sdk` | 3.9.0 |

Les paquets de contrats sont épinglés par hash d'intégrité dans `contracts/package-lock.json` ; exécutez
`npm ci` dans `contracts/` avant de compiler. `@zama-fhe/sdk` remplace `@zama-fhe/relayer-sdk`, que Zama ne
prend plus en charge.

---

## Périmètre de chaînes configuré { #configured-chain-scope }

| Chaîne | Comportement de Registerwerk |
|---|---|
| Ethereum, Polygon (et leurs testnets) | Un déploiement confidentiel est accepté lorsque la factory du réseau est configurée et que la chaîne franchit le [contrôle Glamsterdam](../platform/glamsterdam.md). |
| Autres valeurs de `Chain` | Le déploiement confidentiel est refusé. |

La liste d'autorisation qui fait foi est `AssetDeploymentService.FHEVM_CHAINS`. Le FHE côté navigateur des
portails ne fonctionne que sur Sepolia et Polygon Amoy : le relayer mainnet de Zama exige une clé d'API,
qui doit rester sur un serveur.

---

## Configurer l'infrastructure { #configuring-the-infrastructure }

Chaque adresse de contrat hôte FHEVM est injectée :

```solidity
// EwpgConfidentialBase.FhevmInfra — passed to each token by EwpgConfidentialFactory
struct FhevmInfra {
    address aclAddress;
    address coprocessorAddress;   // the FHEVMExecutor
    address kmsVerifierAddress;
}
```

1. Déployez `EwpgConfidentialFactory` avec `script/DeployConfidentialFactory.s.sol`, qui lit les adresses
   de la chaîne cible dans le `ZamaConfig` de Zama. `setFhevmInfra` les modifie par la suite.
2. Affectez à `registerwerk.contracts.confidential-factory.<chain-identifier>` l'adresse de la factory
   (`ethereum-testnet`, `polygon-mainnet`, …).
3. Pour `CONF_ERC3643`, affectez à
   `registerwerk.contracts.confidential-identity-registry.<chain-identifier>` un `IdentityRegistry` T-REX
   déjà provisionné. La factory annule la transaction s'il s'agit de l'adresse zéro.
4. Affectez à `registerwerk.contracts.confidential-operator-viewer.<chain-identifier>` et à
   `.confidential-auditor-viewer.<chain-identifier>` les adresses de visualisation dédiées, limitées au
   déchiffrement, de l'opérateur et d'un auditeur. Elles deviennent dès le premier bloc des lecteurs de
   chaque jeton confidentiel déployé sur cette chaîne.

---

## Qui peut déchiffrer : le modèle d'ACL des lecteurs { #who-can-decrypt-the-viewer-acl-model }

Voir [Jetons confidentiels](../token-standards/confidential.md#who-can-decrypt-what-the-viewer-acl-model).
En bref : un titulaire peut déchiffrer son propre solde ; un petit ensemble de lecteurs du registre peut
déchiffrer chaque handle créé tant qu'il est lecteur. Ce mécanisme est implémenté une seule fois, dans
`EwpgConfidentialBase`.

---

## Déchiffrement : trois voies { #decryption-three-paths }

- Le **déchiffrement par l'utilisateur** (un titulaire révélant son solde, ou un lecteur en révélant un
  quelconque) se déroule entièrement côté client. Le portefeuille connecté signe une autorisation de
  déchiffrement et l'instance `@zama-fhe/sdk` du navigateur dialogue avec le relayer de Zama
  (`FheClientService` dans les deux portails). Le résultat est transmis chiffré vers une paire de clés de
  transport **ML-KEM** (post-quantique) que le navigateur conserve uniquement en mémoire, un jour au plus.
  Le backend ne voit jamais le texte en clair.
- **Déchiffrement par l'opérateur sans navigateur** (rapprochement) : le sidecar `zama-relayer` détient une
  clé de lecteur dédiée, limitée au déchiffrement, jamais un portefeuille signant des transactions. Voir
  `ConfidentialBalanceReconciliationService`.
- **Déchiffrement public** (`requestSupplyDisclosure` / `fulfillSupplyDisclosure`) : le registre marque le
  handle de l'offre totale comme déchiffrable publiquement ; n'importe qui récupère auprès du relayer le
  texte en clair et la preuve du KMS et soumet les deux, et le contrat vérifie les signatures du KMS avec
  `FHE.checkSignatures`. Les tests Foundry utilisent des mocks en clair des contrats hôtes
  (`contracts/test/mocks/MockFhevm.sol`, qui signent un condensé simplifié et non le véritable condensé
  EIP-712).

Les chiffrés FHE et le transport du déchiffrement reposent sur des réseaux euclidiens. Les **signatures**
du portefeuille, de la preuve d'entrée et du KMS restent en secp256k1 et ne résistent pas à l'informatique
quantique.

---

## Le sidecar { #the-sidecar }

`zama-relayer/` est le service Node propre à Registerwerk autour de `@zama-fhe/sdk` ; il existe parce que
Zama ne publie pas de client pour la JVM. Les portails dialoguent directement avec Zama et ne l'utilisent
jamais. Activez-le avec `docker compose --profile confidential up` ; les variables sont documentées dans la
section « Confidential tokens » de `.env.example`.

### Content-Security-Policy du navigateur { #browser-content-security-policy }

Les portails autorisent `connect-src` vers exactement deux hôtes Zama : le relayer de testnet
(`relayer.testnet.zama.org`) et le bucket S3 vers lequel il renvoie pour la clé publique FHE et la CRS. Si
Zama déplace ce bucket, le chiffrement dans le navigateur cesse de fonctionner jusqu'à la mise à jour de la
configuration nginx (`v2/keyurl` sur le relayer indique le bucket actuel). À la première utilisation, le SDK
teste la disponibilité des workers `blob:` et des requêtes `data:`. La politique refuse les deux, le SDK se
rabat sur une autre voie et la console du navigateur affiche deux messages CSP ; c'est attendu.

Voir [Jetons confidentiels](../token-standards/confidential.md) pour la matrice d'état et
[Confidential Transfer de SPL-2022](../token-standards/spl-2022.md) pour l'équivalent Solana, qui utilise
une autre cryptographie et ne partage aucun code avec celui-ci.
