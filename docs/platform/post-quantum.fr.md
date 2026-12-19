---
title: Cryptographie post-quantique
description: Ce qui, dans Registerwerk, résisterait à un ordinateur quantique ou à une cassure de RSA et des courbes elliptiques, ce qui n’y résisterait pas, et ce qu’il faut configurer.
---

# Cryptographie post-quantique { #post-quantum-cryptography }

!!! note "Traduction par IA"
    Cette page a été traduite de l’anglais par une IA et n’a pas été relue par une personne. La
    [version anglaise](post-quantum.md) fait foi.

Un grand ordinateur quantique casserait les schémas à clé publique utilisés aujourd’hui (RSA et courbes elliptiques),
mais ne ferait qu’affaiblir les chiffrements symétriques et les fonctions de hachage. Une cassure purement
mathématique de RSA ou des courbes elliptiques aurait le même effet, peut-être sans préavis. Il en découle deux
risques :

- **Enregistrer maintenant, déchiffrer plus tard.** Le trafic ou les données enregistrés aujourd’hui pourraient être
  déchiffrés plus tard. Cela concerne les connexions et l’enveloppement des clés.
- **Falsifier.** Qui casse un schéma de signature peut signer à la place du détenteur de la clé, et produire des
  signatures qui paraissent anciennes. Cela compte pour les pouvoirs sur la chaîne et pour les preuves qui doivent
  rester fiables pendant des années.

!!! warning "La réponse courte"
    Les preuves d’audit, les jetons et les secrets propres à Registerwerk sont protégés par une cryptographie hybride ou
    symétrique. **Les portefeuilles des titulaires et, à moins de mettre en place le compte intelligent du registre, les
    pouvoirs de l’opérateur sur la chaîne ne le sont pas** : les chaînes vérifient des signatures sur courbes
    elliptiques. Les certificats TLS, les signatures PDF, la connexion des clients et la signature des versions publiées
    sont également classiques. Il s’agit d’un inventaire technique, pas d’une certification.

La manière de changer d’algorithme est décrite dans [Crypto-agilité](crypto-agility.md), la liste générée des
algorithmes dans l’[inventaire cryptographique](../compliance/crypto-inventory.md), et la conduite à tenir quand un
schéma est cassé dans le [guide de réaction](../operator/security/algorithm-break-playbook.md).

## Les données propres à Registerwerk { #registerwerks-own-data }

| Usage | Algorithme | Situation |
|---|---|---|
| Signatures des lignes, ancres et exports d’audit | hybride Ed25519 + ML-DSA-65 (FIPS 204), les deux doivent être valides | post-quantique ; hybride pour qu’une faille d’un seul schéma ne suffise pas. Une seconde famille post-quantique (SLH-DSA, FIPS 205) peut être [ajoutée par la politique](crypto-agility.md#purposes-and-policy) |
| Chaîne de hachage d’audit, empreintes des ancres et exports | SHA-384 | résistant au quantique |
| Emplacement des clés de signature | graine dans l’environnement (développement), jeton PKCS#11 3.2, AWS KMS, Cloud KMS | clés [PKCS#11](../operator/security/pkcs11-signing-keys.md) et [KMS](../operator/security/kms-signing-keys.md) |
| Magasins de clés des portefeuilles, secrets TOTP, de webhooks et de Travel Rule | enveloppe AEAD (AES-256-GCM selon la politique) avec une clé de données aléatoire | résistant |
| Enveloppement des clés de données | clés symétriques d’AWS KMS et de Cloud KMS ; `A256KW` sur Azure (Managed HSM requis) ; clé de développement avec HKDF-SHA-384 | résistant |
| Clé au repos du relayeur Zama | AEAD sous une clé dérivée par HKDF-SHA-384 | résistant |
| Jetons de Registerwerk (session, step-up, double validation) | HS512 | résistant |
| Authentification des messages de webhooks et de Travel Rule | HMAC-SHA-256 | résistant |
| Sauvegardes de base de données en stockage objet | AES-256 au repos, [selon les réglages](../operator/maintenance/backups.md) | résistant |

## Sur la chaîne { #on-chain }

C’est la chaîne qui décide quelles signatures elle vérifie. Un contrat peut décider pour lui-même : c’est là que
Registerwerk a un choix sur les chaînes EVM.

| Signature | Schéma | Après une cassure des courbes elliptiques |
|---|---|---|
| Transactions d’un portefeuille opérateur ordinaire (EVM) | secp256k1 | falsifiables : tous les rôles détenus par la clé |
| Opérations du [compte intelligent du registre](../operator/security/registry-smart-account.md) | secp256k1 **et** SLH-DSA-SHA2-128s | tiennent tant que SLH-DSA tient |
| Claims enregistrés par le `RegistryClaimIssuer` du compte | aucune par claim, l’opération du compte les enregistre | comme le compte |
| Claims signés pour un `ClaimIssuer` ONCHAINID (ERC-3643) | secp256k1 | falsifiables |
| Bons de parrainage de gas | `EwpgPaymaster` accepte tout signataire ERC-7913 ; le backend signe en secp256k1 | falsifiables |
| Consentements et preuves de portefeuilles (`OrgRegistry`, manifestes de dApps, Travel Rule) | ECDSA, ou la vérification propre au contrat du portefeuille (ERC-1271) | comme le portefeuille |
| Permis de jetons (EIP-2612, utilisés par le desk obligataire d’exemple) | ECDSA ; la norme ne prévoit pas de signature de contrat | comme la clé du titulaire |
| Compte à passkey (`EwpgPasskeyAccount`, contrat de référence que le backend n’utilise pas) | WebAuthn P-256 et une clé de gardien | falsifiable |
| Portefeuilles des titulaires | le schéma de la chaîne | falsifiables : [déplacez le titulaire](../operator/customers/key-migration.md) |
| Comptes Solana et Stellar | Ed25519 (l’adresse est la clé publique) | falsifiables |
| Comptes Starknet | courbe STARK | falsifiables |
| Canton | les clés du participant | décision du participant |
| Jetons confidentiels (Zama) | chiffrement à base de réseaux ; les permis de déchiffrement sont en ECDSA | le chiffrement tient, pas les permis |

!!! warning "Le compte intelligent a des limites"
    Son vérificateur SLH-DSA est un contrat propre à Registerwerk et **aucun tiers ne l’a audité** ; chaque opération
    coûte environ 0,8 million de gas de plus. Le compte protège les rôles qui lui ont été transférés, pas les
    portefeuilles des titulaires, ni les rôles laissés à l’ancienne clé, ni les contrats qui fixent une adresse au
    déploiement.

Dans le modèle de Registerwerk, c’est le registre, et non la chaîne, qui fait foi juridiquement : les positions sur une
chaîne exposée peuvent être gelées, corrigées et réémises par les voies de correction des §§ 24 et 26 eWpG. L’effet
juridique d’une telle correction dépend de l’opérateur, de l’instrument et de la juridiction
([notes sur l’eWpG](../legal/ewpg.md)).

## Connexions { #connections }

TLS 1.3 avec le groupe hybride `X25519MLKEM768` (X25519 et ML-KEM, FIPS 203) protège le trafic enregistré. Les deux
extrémités doivent le prendre en charge.

| Connexion | Situation |
|---|---|
| Du backend vers d’autres services en TLS (nœuds RPC, KMS, coffres de clés, SMTP, base de données) | proposé en premier, sans configuration, par Java 25.0.5 et par les moteurs Netty et gRPC des SDK cloud. Il est utilisé si l’autre extrémité le prend en charge. Un test échoue si une dépendance cesse de le proposer |
| Du backend vers un serveur SFTP (déclarations réglementaires) | échange de clés SSH hybride (`sntrup761x25519`, `mlkem768x25519`) proposé en premier |
| Relayeur Zama et autres services Node 26 | proposé en premier par défaut par Node |
| Du navigateur vers votre terminaison TLS | le serveur a besoin d’OpenSSL 3.5, de BoringSSL ou de Go 1.24 (ou plus récent) ; les navigateurs actuels le proposent |
| Kong 3.9.4 (`:8443`) | **non disponible** (OpenSSL 3.2). Terminez le TLS public devant Kong |
| PostgreSQL | **uniquement s’il est configuré**, voir ci-dessous |
| Entre les conteneurs d’une pile Compose ou d’un cluster | HTTP en clair ; le chiffrer relève d’une décision de maillage de services |

Les images de conteneurs de Registerwerk servent du HTTP en clair. TLS se termine sur votre ingress, votre répartiteur
de charge ou votre proxy inverse : c’est là que le trafic du navigateur obtient, ou non, le groupe hybride. Vérifiez un
point d’accès avec OpenSSL 3.5 ou plus récent :

```bash
echo | openssl s_client -connect <host>:443 -groups X25519MLKEM768 -brief
# expected: "Negotiated TLS1.3 group: X25519MLKEM768"
```

Si vous fixez `ssl_ecdh_curve` (nginx) ou `ssl-ecdh-curve` (ingress-nginx), placez `X25519MLKEM768` en premier ; une
liste sans lui supprime le groupe post-quantique. L’image du backend est construite à partir d’un tag mouvant
(`eclipse-temurin:25-jre-alpine`) : construisez avec `--pull` pour ne pas réutiliser un Java ancien en cache.

### PostgreSQL { #postgresql }

PostgreSQL 18 ne propose que des groupes classiques tant que `ssl_groups` ne dit pas le contraire.

Pour la pile Compose, une surcouche facultative crée une autorité de certification privée, active TLS avec le groupe
hybride en premier et fait vérifier au backend le certificat et le nom d’hôte :

```bash
docker compose -f docker-compose.yml -f docker-compose.pgtls.yml up --build
```

Avec elle, définissez `MONITORING_DB_SSLMODE=require` pour la pile de supervision. Ailleurs, réglez sur le serveur
`ssl_groups=X25519MLKEM768:X25519:prime256v1` (il lui faut OpenSSL 3.5) et donnez au backend
`DB_URL=jdbc:postgresql://<host>:5432/registerwerk?sslmode=verify-full&sslrootcert=<fichier de l’AC>`. Pour
CloudNativePG, voir `deploy/helm/registerwerk/examples/cnpg-cluster.yaml`. Une base de données gérée offre ce que son
fournisseur offre ; avec le Cloud SQL Auth Proxy, la connexion au-delà du pod est celle du proxy.

## Certificats, documents, connexion et versions publiées { #certificates-documents-sign-in-and-releases }

Ils restent classiques jusqu’à ce que la plateforme qui les définit change.

| Usage | Algorithme | En attente de |
|---|---|---|
| Certificats TLS, mTLS Travel Rule | RSA ou ECDSA | autorités de certification publiques et navigateurs. Ils authentifient au moment de la connexion : une cassure ultérieure n’expose donc pas le trafic enregistré |
| [Relevés du registre (PDF)](../operator/security/document-signing.md) | ECDSA P-384 par défaut, PAdES jusqu’à B-LTA | que les lecteurs PDF et eIDAS acceptent ML-DSA. Un relevé peut être [vérifié auprès du registre](../operator/security/document-signing.md#checking-a-statement-against-the-register) |
| Connexion des clients | RS256 | Microsoft Entra ID ou votre fournisseur d’identité. `ENTRA_ENABLED=false` revient à la connexion intégrée |
| Codes d’authentification (TOTP) | HMAC | non concernés : un hachage à clé |
| Jetons de l’API Chaincache | HMAC | non concernés |
| Images, SBOM et charts Helm d’une version | cosign sans clé : certificats et signatures de journal **ECDSA P-256** de Sigstore | que Sigstore adopte des signatures post-quantiques. D’ici là, conservez les empreintes de ce que vous avez déployé |

## À surveiller { #roadmap-to-watch }

- **Ethereum** : des projets ajoutent des précompilés pour les signatures post-quantiques (EIP-8051 pour ML-DSA,
  EIP-8052 pour Falcon). Le compte du registre désigne son vérificateur par une adresse : un nouveau peut donc remplacer
  l’actuel sans déplacer un rôle.
- **Solana, Stellar, Starknet, Canton** : Registerwerk adoptera ce que les chaînes livreront. Le
  [registre des capacités des chaînes](crypto-agility.md#chain-capabilities) consigne ce qui est prévu ou possible pour
  chacune.
- **Signatures PDF, certificats, fournisseurs d’identité, Sigstore** : quand ils accepteront des algorithmes
  post-quantiques.
