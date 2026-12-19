---
title: Crypto-agilité
description: Comment Registerwerk choisit ses algorithmes cryptographiques par politique, signe avec plusieurs à la fois, fait tourner les clés sans invalider les preuves anciennes et désactive un algorithme.
---

# Crypto-agilité { #crypto-agility }

!!! note "Traduction par IA"
    Cette page a été traduite de l’anglais par une IA et n’a pas été relue par une personne. La
    [version anglaise](crypto-agility.md) fait foi.

Registerwerk n’écrit pas ses algorithmes en dur. Le module `crypto` détient le choix : l’appelant nomme un **usage**
(une ligne d’audit, un jeton de session, un secret au repos) et le module renvoie l’algorithme que la politique de
l’opérateur désigne pour lui. Tout ce qu’il produit indique quel algorithme et quelle clé l’ont fait, si bien que changer
la politique ne laisse jamais inutilisables des données existantes. La
[cryptographie post-quantique](post-quantum.md) décrit ce qui résiste aujourd’hui au quantique ; cette page décrit le
mécanisme qui permet de changer de choix.

!!! warning "État"
    La **piste d’audit**, les **jetons** de Registerwerk, les **secrets au repos**, les **PDF du registre**, les
    signatures **Travel Rule** et les empreintes de recherche stockées passent par le module. Les **portefeuilles
    opérateur** détiennent des rôles et des clés par chaîne ; seul le
    [compte intelligent du registre](../operator/security/registry-smart-account.md) signe avec deux d’entre elles. Les
    signatures des webhooks passent elles aussi par le module, avec HMAC-SHA-256 fixé par leur schéma `v1`. Les empreintes
    de contenu stockées ne sont pas encore étiquetées avec leur algorithme. Pour un usage non migré, modifier une valeur de politique ne change rien
    ([ce que cela ne fait pas](#what-this-does-not-do)).

## Comment les pièces s’assemblent { #how-it-fits-together }

| Élément | Ce qu’il fait | Où |
|---|---|---|
| Registre des algorithmes et politique | Identifiants, états, ce que chaque usage produit et accepte | `crypto/api`, `registerwerk.crypto.*` |
| Signature, vérification, chiffrement par enveloppe, empreintes, MAC | La seule façon de créer une primitive cryptographique | `crypto/api`, `crypto/internal` |
| Registre des clés | Clés publiques, leur état et une référence à la clé privée | table `crypto_key` |
| Sources de clés | Ouvrent une clé privée : graine d’environnement, jeton PKCS#11, AWS KMS, Cloud KMS | `crypto/internal`, `audit/internal` |
| Barrière de signature | Refuse les signatures sur la chaîne d’un algorithme `BROKEN` | `crypto`, `wallet` |
| Capacités des chaînes | Ce que chaque chaîne sait vérifier | module `chain` |

## Algorithmes, états et interrupteur d’urgence { #algorithms-states-and-the-emergency-switch }

Chaque algorithme que Registerwerk sait nommer a un identifiant stable (`ml-dsa-65`, `ed25519`, `sha384`,
`hmac-sha512`, ...) et un état. La liste complète avec les valeurs par défaut est générée :
[inventaire cryptographique](../compliance/crypto-inventory.md).

| État | Signification |
|---|---|
| `RECOMMENDED` | À préférer pour les nouvelles données |
| `ACCEPTED` | Solide et utilisé |
| `DEPRECATED` | Se vérifie encore ; chaque usage est compté et journalisé |
| `BROKEN` | Jamais produit, et une signature de cet algorithme ne compte jamais à elle seule comme preuve |

```properties
# The emergency switch: ECC-256 is no longer trusted.
registerwerk.crypto.algorithm-states.ed25519=BROKEN
registerwerk.crypto.algorithm-states.ecdsa-secp256k1=BROKEN
```

Déclarer un algorithme `BROKEN` ne supprime rien. Les nouveaux artefacts ne sont plus faits avec lui, une politique qui
produirait encore avec lui est refusée au démarrage, et la vérification cesse de le compter (voir ci-dessous). Certains
algorithmes ne sont nommés que parce qu’une chaîne les impose (`ecdsa-secp256k1`, `stark-ecdsa`, `falcon-512`) ; le
backend ne les implémente pas en processus, mais la politique et les tables de capacités doivent pouvoir les nommer.

### Ce que BROKEN fait sur la chaîne { #what-broken-does-on-chain }

Un portefeuille ne peut pas choisir son algorithme : un compte EVM signe en secp256k1, un compte Solana en Ed25519. Toute
signature d’un portefeuille opérateur passe donc par une barrière. Tant que son algorithme est `BROKEN`, la barrière la
refuse et la requête reçoit HTTP 409 avec le motif ; les adresses, les soldes et les lectures continuent de fonctionner.
Canton n’est pas concerné : le participant détient ces clés et signe.

Certaines choses doivent encore être signées pendant qu’un algorithme est suspect, avant tout la mise en pause et le gel
de jetons. Il existe pour cela une **fenêtre de secours** (break-glass) :
`POST /api/v1/admin/crypto/algorithm-overrides` (`REGISTRY_ADMIN` ou `COMPLIANCE_OFFICER`, step-up et un second
approbateur) avec l’algorithme, un motif et une durée d’au plus `registerwerk.crypto.break-glass.max-minutes` (1440 par
défaut ; `default-minutes` vaut 60). Tant qu’elle est ouverte, les signatures de cet algorithme repassent, toutes, chacune
comptée et journalisée. Une seule fenêtre par algorithme peut être ouverte ; elle se referme d’elle-même ou avec
`DELETE .../algorithm-overrides/{id}`. L’ouverture et la fermeture sont des événements d’audit.

`GET /api/v1/crypto/status` (tout utilisateur connecté) indique si quelque chose est déclaré cassé ; le personnel voit
aussi les chaînes touchées et les fenêtres ouvertes. Les deux portails en tirent un bandeau. Les métriques
`registerwerk_crypto_algorithm_broken`, `registerwerk_crypto_override_active`, `registerwerk_crypto_blocked_total` et
`registerwerk_crypto_override_use_total` alimentent les alertes de `monitoring/alerts/crypto.yml`.

Tant qu’un schéma de signature des titulaires est BROKEN, tout mouvement sur ses chaînes que le registre n’a pas soumis
ouvre un [dossier de divergence](../operator/customers/key-migration.md#divergence-cases), et les titulaires dont les clés
ne sont plus fiables sont déplacés vers de nouveaux portefeuilles par une
[migration de clé](../operator/customers/key-migration.md).

## Capacités des chaînes { #chain-capabilities }

Les modèles de compte et les schémas de signature qu’une chaîne peut utiliser sont des données, pas du code. Le registre
des capacités contient, par chaîne, des couples modèle de compte et algorithme avec un statut :

| Statut | Signification |
|---|---|
| `ACTIVE` | Le backend a un adaptateur et l’opérateur l’autorise. Seul un tel portefeuille peut devenir celui par défaut de la chaîne |
| `PLANNED` | Prévu : affiché pour que les opérateurs voient ce qui vient |
| `POSSIBLE` | Envisageable dès que la chaîne le prendra en charge |
| `DISABLED` | Désactivé par l’opérateur |

Chaque chaîne reçoit, au démarrage et à son ajout, les couples que son type est connu pour avoir. Sont `ACTIVE` le compte
qu’elle a déjà (un EOA en secp256k1 sur les chaînes EVM, le compte natif sur les autres) et, sur les chaînes EVM,
`SMART_ACCOUNT_4337` avec `slh-dsa-sha2-128s`, le
[compte intelligent du registre](../operator/security/registry-smart-account.md). Les autres couples post-quantiques sont
`PLANNED` ou `POSSIBLE` et ne peuvent pas passer à `ACTIVE`, car aucun adaptateur ne signe avec eux.
`GET /api/v1/admin/chain-capabilities` les liste avec l’état de l’algorithme d’après la politique ;
`PUT /api/v1/admin/chain-capabilities/{id}` (`REGISTRY_ADMIN`, step-up) modifie le statut, la note et, pour un compte
Starknet, le class hash. Ce class hash remplace `registerwerk.chains.starknet.account-class-hash` pour le déploiement du
compte de la chaîne ; l’adresse d’un portefeuille reste dérivée du réglage commun au déploiement lors de sa création, et
une discordance est refusée au déploiement.

## Usages et politique { #purposes-and-policy }

Un usage a une suite de **production** (`produce`) et une liste de suites **acceptées** (`accept`). Une suite s’écrit
`a+b` : les algorithmes qui protègent ensemble un artefact. Pour les signatures, chaque algorithme de la suite signe et
tous doivent se vérifier ; pour une empreinte, un MAC ou un chiffrement, une suite en compte exactement un.

Un usage ne peut produire qu’avec un algorithme pour lequel il a une clé active. Pour la piste d’audit, le fournisseur de
signature configuré apporte Ed25519 et ML-DSA-65 ; tout autre algorithme demande une clé dans un jeton ou un KMS,
enregistrée et activée **d’abord** (voir [les clés](#keys)), l’ancien réglage restant en place. Le backend refuse de
démarrer lorsqu’un réglage `produce` d’un usage d’audit nomme un algorithme qui n’a jamais eu de clé active, car rien ne
pourrait être enregistré.

```properties
# New audit rows get two post-quantum signatures; rows signed under the old pair keep verifying.
# Needs an activated slh-dsa-sha2-128s key for audit-row.
registerwerk.crypto.purposes.audit-row.produce=ml-dsa-65+slh-dsa-sha2-128s
registerwerk.crypto.purposes.audit-row.accept=ml-dsa-65+slh-dsa-sha2-128s,ed25519+ml-dsa-65
registerwerk.crypto.purposes.audit-row.min-unbroken-pq-legs=1
```

- La suite de production est toujours acceptée. Sans liste `accept`, les valeurs par défaut restent acceptées ; une liste
  explicite **retire** toute suite qu’elle omet.
- `min-unbroken-pq-legs` est le nombre de composantes résistantes au quantique et non `BROKEN` qu’une signature doit avoir
  pour compter comme preuve.
- Les clés de configuration sont comparées sans tenir compte de la casse, des tirets, des points ni des traits de
  soulignement : chaque réglage fonctionne donc aussi comme variable d’environnement.
- Une faute de frappe arrête le démarrage et nomme la propriété et les valeurs valides ; rien ne retombe en silence sur
  une valeur par défaut.
- Le **mode production** refuse une politique où les preuves de longue durée (lignes d’audit, ancres, exports) n’ont pas de
  composante de signature résistante et non cassée, et refuse toute politique qui produirait avec un algorithme `BROKEN`.
  Hors production, les mêmes constats sont journalisés. L’exception est `claim-signature` : ONCHAINID vérifie secp256k1 et
  rien d’autre ; le déclarer `BROKEN` est donc seulement journalisé, et la
  [barrière de signature](#what-broken-does-on-chain) refuse les claims à la place.

Les valeurs par défaut reproduisent ce que faisait le code avant le module : son introduction ne change rien par
elle-même.

## Signatures composites { #composite-signatures }

Les signatures simples et composites utilisent le même conteneur, `RWS2` :

```text
"RWS2" | purpose | n | n x ( algorithm code | key id | signature )
```

Chaque composante signe les données préfixées de l’usage et de la **liste complète des algorithmes**. Par conséquent :

- une composante détachée d’un composite ne se vérifie pas comme signature autonome ;
- une signature faite pour un usage ne se vérifie pas pour un autre ;
- un octet modifié dans une composante invalide toute la signature (ET, et non OU).

La vérification renvoie l’un de quatre résultats :

| Résultat | Quand |
|---|---|
| `EVIDENCE` | Toutes les composantes se vérifient ; aucune n’est obsolète, cassée ou compromise |
| `DEGRADED_EVIDENCE` | Toutes se vérifient et assez de composantes saines subsistent, mais l’une est obsolète, cassée ou compromise |
| `NOT_EVIDENCE` | Toutes se vérifient cryptographiquement, mais trop peu de composantes saines subsistent pour s’y fier |
| `INVALID` | Mal formée, mauvais usage, suite non acceptée par la politique, ou composante qui ne se vérifie pas |

Ainsi, avec `ed25519+ml-dsa-65` et Ed25519 déclaré `BROKEN`, les signatures existantes restent des preuves (dégradées)
grâce à ML-DSA ; si ML-DSA est lui aussi déclaré cassé, elles cessent de compter.

## Clés { #keys }

Les clés publiques, leur état et l’emplacement de la clé privée sont tenus dans `crypto_key`. Une signature nomme sa clé :
une clé peut donc être remplacée sans invalider ce qu’elle a signé.

| État | Signe | Vérifie | Compte comme preuve |
|---|---|---|---|
| `PENDING` | non (seulement ses propres preuves : le défi d’activation et une demande de certificat) | non | - |
| `ACTIVE` | oui (une par usage et algorithme) | oui | oui |
| `VERIFY_ONLY` | non | oui | oui |
| `COMPROMISED` | non | oui | **non** |

- **Enregistrer** (`POST /api/v1/admin/crypto/keys`) : consigne la clé publique (SubjectPublicKeyInfo en base64) et une
  référence à la clé privée. Seules des références sont stockées, jamais de matériel de clé.
- **Activer** (`POST /api/v1/admin/crypto/keys/{kid}/activate`, step-up et un second approbateur) : avant qu’une clé ne
  devienne active, sa partie privée est ouverte et signe un défi aléatoire que la clé publique enregistrée doit
  vérifier ; une clé injoignable, ou qui n’est pas celle qu’elle prétend être, ne devient donc jamais active. La clé
  active précédente passe à `VERIFY_ONLY`.
- **Marquer compromise** (`POST /api/v1/admin/crypto/keys/{kid}/compromise`, step-up et un second approbateur, motif
  obligatoire) : la clé cesse de signer et ses signatures cessent de compter. Si c’était la clé active, **rien ne signe
  pour cet usage et cet algorithme tant qu’une autre clé n’est pas activée**. L’échec en mode fermé est voulu. La requête
  peut nommer un `replacementKid` (une clé `PENDING` du même usage et algorithme), activée dans la même étape. Pour la clé
  des lignes d’audit, c’est obligatoire : l’enregistrement de la compromission est lui-même une ligne d’audit et a besoin
  d’une clé pour être signé.
- **Certificat** (`POST /api/v1/admin/crypto/keys/{kid}/csr`, step-up ; puis `POST .../{kid}/certificate`, step-up et un
  second approbateur) : une clé dont les signatures nomment un certificat X.509 (les PDF du registre) obtient une demande
  de certificat signée dans sa conservation, et la chaîne émise par l’AC est rattachée après contrôles (elle nomme cette
  clé, chaque certificat est émis par le suivant, valide à ce jour). Un certificat renouvelé remplace l’ancien ; le
  certificat ne fait pas partie de l’identité de la clé. Voir
  [documents de registre signés](../operator/security/document-signing.md).
- Les lignes ne sont jamais supprimées et l’identité d’une clé ne peut pas changer : un déclencheur de base de données le
  refuse, et l’identifiant de base de données de l’application n’a pas le droit `DELETE` sur la table. Chaque étape est un
  événement d’audit qui nomme le second approbateur.
- `GET /api/v1/public/crypto/keys` liste les clés publiques avec leur état, afin qu’un auditeur puisse vérifier les
  preuves sans se fier à un export de la base. `GET /api/v1/admin/crypto/policy` montre la politique effective.
- La vérification utilise en processus la clé publique stockée : une panne de KMS ou de HSM n’empêche donc jamais de
  vérifier les preuves. Les recherches de clés sont mises en cache 30 secondes : sur un autre nœud, une clé marquée
  compromise peut continuer à signer pendant ce délai.

La partie privée est ouverte par une *source de clés* qu’un module apporte pour un mode de conservation. Les fournisseurs
de signature d’audit (graine d’environnement, AWS KMS, GCP KMS) sont des sources de clés, tout comme un **jeton PKCS#11
3.2** (fournisseur `PKCS11`) : ML-DSA-44/65/87, SLH-DSA-SHA2-128s/192s/256s, Ed25519 et ECDSA P-256/P-384, pour tout usage
de signature. Une clé peut être générée dans le jeton (`POST /api/v1/admin/crypto/keys/generate`, step-up) et est alors
enregistrée `PENDING` ; voir
[clés post-quantiques dans un jeton PKCS#11](../operator/security/pkcs11-signing-keys.md). Les clés **AWS KMS et Cloud
KMS** (fournisseurs `AWS_KMS`, `GCP_KMS` : ML-DSA, SLH-DSA-SHA2-128s sur Cloud KMS, Ed25519, ECDSA) servent aussi à tout
usage ; elles sont créées par du code d’infrastructure et enregistrées par référence, le backend lisant la clé publique
dans le KMS ; voir [clés post-quantiques dans un KMS cloud](../operator/security/kms-signing-keys.md).

## Rotation des clés et des secrets { #rotating-keys-and-secrets }

| Quoi | Comment | Ce qu’il advient de l’ancien |
|---|---|---|
| Clé de signature d’audit | Enregistrer la nouvelle clé, puis l’activer (step-up et un second approbateur) | Reste `VERIFY_ONLY` ; les anciennes lignes continuent de se vérifier |
| Certificat de signature de documents | Demande de certificat, puis dépôt de la chaîne émise ([documents signés](../operator/security/document-signing.md)) | Les documents signés gardent leur certificat |
| Secret des jetons (HS512) | Nouveau `JWT_DEV_SECRET`, l’ancien dans `JWT_PREVIOUS_SECRETS` ([procédure](../operator/security/token-key-rotation.md)) | Vérifie jusqu’à son retrait |
| Clé de chiffrement de clés (KEK) | [Tâche de réenveloppement](../operator/security/kek-rotation.md) | Les secrets passent à la nouvelle version |
| Clé d’un portefeuille opérateur | Nouveau portefeuille, puis déplacement des rôles par défaut ([clés et rôles](../operator/security/wallet-keys-and-roles.md)) | Garde les rôles de contrat jusqu’à leur transfert |
| Clés ou vérificateur du compte intelligent du registre | La rotation du compte, ou sa [clé de secours](../operator/security/registry-smart-account.md#recovery) | Retirés du compte ; son adresse demeure |
| Clé d’un pair Travel Rule | La remplacer ; les deux sont acceptées pendant un recouvrement ([Travel Rule](../compliance/travel-rule.md)) | Expire après le recouvrement |
| Portefeuille d’un titulaire | [Migration de clé](../operator/customers/key-migration.md) | Gelé, retiré de la liste blanche |

Quand c’est l’algorithme lui-même qui est en cause, commencez par le
[guide de réaction](../operator/security/algorithm-break-playbook.md).

## La piste d’audit sur le module { #the-audit-trail-on-the-module }

- **Signatures.** Les lignes écrites à partir de `canon_version` 4 portent une signature RWS2 : une composante par
  algorithme, chacune nommant la clé qui l’a faite. L’empreinte de chaîne reste la même chaîne SHA-384 que la version 3 ;
  seul le conteneur de signature diffère. Les ancres sont aussi en RWS2. Les lignes de version 3 continuent de se
  vérifier, et les deux peuvent s’intercaler dans une chaîne.
- **Rotation au milieu d’une chaîne.** Une nouvelle clé produit de nouvelles lignes ; l’ancienne passe à `VERIFY_ONLY` et
  les anciennes lignes continuent de se vérifier avec elle, retrouvée par son identifiant. Les lignes écrites avant ce
  changement n’ont pas d’identifiant : elles sont contrôlées avec toutes les clés enregistrées de cet algorithme qui ne
  sont pas compromises, de sorte qu’une rotation après la mise à niveau ne les casse pas.
- **Démarrage.** Les clés publiques du fournisseur configuré sont enregistrées. La première clé d’un usage et d’un
  algorithme devient active sans cérémonie. Une clé *différente* (un autre identifiant de clé KMS, par exemple) est
  enregistrée `PENDING` et le reste jusqu’à son activation avec step-up et second approbateur ; d’ici là la signature
  échoue en mode fermé, et le journal nomme la clé à activer. Le fournisseur de développement dérivé de la graine fait
  exception, car ses clés changent à chaque démarrage.
- **Rétrogradation.** Une ligne `canon_version` 4 dont la signature n’est pas RWS2 constitue une rupture : une signature
  amputée ou réétiquetée ne peut donc pas passer pour un format plus ancien.
- **Preuve.** Une composante faite avec une clé marquée compromise, ou avec un algorithme `BROKEN`, se vérifie toujours
  mais ne compte pas (y compris dans les anciens formats : une signature Ed25519 seule ou RWH1 dont tous les algorithmes
  sont `BROKEN` ne compte pas). Une ligne doit avoir au moins une composante qui compte et, avec la politique par défaut,
  une composante résistante qui compte : une clé Ed25519 compromise dégrade les lignes qu’elle a signées, et compromettre
  aussi la clé ML-DSA fait que les lignes signées par ces deux seules clés cessent de compter comme preuve.
- **Limites.** Une clé remplacée *avant* ce changement ne peut pas être reconstituée depuis la base ; les lignes qu’elle a
  signées ne se vérifient que tant que sa clé publique est enregistrée : à la mise à niveau d’un déploiement qui a fait
  tourner des clés de fournisseur, enregistrez les clés retirées comme `VERIFY_ONLY`. Une clé compromise fait échouer
  toutes les anciennes lignes qu’elle a signées sans identifiant de clé, car on ne peut pas les distinguer de celles d’une
  clé encore fiable.
- **Renouvellement des preuves.** Un renouvellement périodique signe un arbre de hachage sur toutes les ancres, le
  renouvellement précédent et la tête de la chaîne avec les algorithmes que la politique produit maintenant, horodaté par
  la TSA, et s’exécute immédiatement quand la politique des ancres ou de hachage change. Les signatures qui se vérifient
  mais ne comptent plus restent des preuves là où un renouvellement antérieur les couvre ; voir
  [renouvellement des preuves](audit-log.md#evidence-renewal).
- **Exports.** L’export signé (`exportFormat=registerwerk-audit-export/4`) se termine par une signature RWS2 sous l’usage
  `audit-export`, produite par la même politique et les mêmes clés. `scripts/verify-audit-export.mjs` la contrôle en dehors
  de Registerwerk avec `GET /api/v1/public/crypto/keys` et applique les mêmes règles de preuve (`--broken` permet à un
  auditeur de traiter un algorithme comme cassé avant que l’opérateur ne le fasse). Un test fige le conteneur et le message
  signé comme vecteurs de référence dans les deux implémentations.

## Jetons { #tokens }

Les jetons propres à Registerwerk (HS512) nomment leur secret de signature dans un en-tête `kid` et sont vérifiés contre
un trousseau : le `JWT_DEV_SECRET` actif et les `JWT_PREVIOUS_SECRETS` qui ne servent qu’à vérifier, de sorte que le
secret peut être remplacé sans déconnecter personne ([procédure](../operator/security/token-key-rotation.md)). Le décodeur
de jetons porteurs consulte les états d’algorithme de la politique : un jeton signé avec un algorithme déclaré `BROKEN`
(RS256, ES256, EdDSA, HS512) est refusé avant toute vérification ; c’est l’interrupteur d’urgence de la connexion.
L’algorithme HMAC du jeton Chaincache est un réglage (`CHAINCACHE_JWT_ALGORITHM`).

## Secrets au repos { #secrets-at-rest }

Les petits secrets des colonnes de base de données (graines TOTP, clés des webhooks et de Travel Rule, liens sécurisés pas
encore remis) sont scellés en **enveloppe** : une clé de données aléatoire de 256 bits par valeur la chiffre avec un AEAD,
et la clé de chiffrement de clés de la plateforme (un KMS, un HSM ou la clé de développement d’environnement) enveloppe
cette clé de données. L’usage `secret-at-rest` désigne l’AEAD, et l’usage `wallet-keystore` fait de même pour les magasins
de clés logiciels des portefeuilles.

```properties
# New secrets use ChaCha20-Poly1305; AES-256-GCM values stay readable (the default accept list keeps them).
registerwerk.crypto.purposes.secret-at-rest.produce=chacha20-poly1305
# Write the earlier format while a node that only reads enc:v1 is still in the fleet; the default is v2.
registerwerk.crypto.envelope-write-format=v2
```

| Format | Forme stockée | Ce qu’il dit de lui-même |
|---|---|---|
| `enc:v1:` | `u16 wrappedDekLen \| wrappedDek \| iv \| ciphertext+tag` | rien : AES-256-GCM est sous-entendu |
| `enc:v2:` | `u16 aeadCode \| kekName \| kekVersion \| wrappedDek \| iv \| ciphertext+tag` | l’AEAD (code du registre), et le fournisseur et la version de la KEK qui a enveloppé la clé de données |

- L’**AAD** de l’appelant (l’identité de la ligne : utilisateur, abonnement, pair) est authentifiée dans les deux formats :
  une valeur ne peut donc pas être déplacée sur une autre ligne. Le code de chiffrement de l’en-tête n’est pas authentifié
  séparément : un code modifié fait échouer le déchiffrement au lieu de changer de chiffrement.
- **`enc:v1` reste lisible pour toujours.** La tâche de réenveloppement de la KEK
  ([procédure](../operator/security/kek-rotation.md)) réécrit une valeur `v1` en `v2` en changeant le cadre, sans
  déchiffrer le secret, et la tâche de nuit le fait après une mise à niveau.
- Une valeur `v2` qui nomme **un autre fournisseur de KEK** que celui configuré est signalée comme
  `foreign:<provider>:<version>` dans l’état de la KEK. Elle ne peut pas être ouverte tant que ce fournisseur n’est pas
  reconfiguré ; déplacer des données entre fournisseurs n’est pas le rôle de la tâche de réenveloppement.
- Un chiffrement déclaré `BROKEN` est refusé pour les **nouvelles** valeurs, mais les anciennes restent lisibles pour être
  rechiffrées ; une liste `accept` qui omet un chiffrement rend ses valeurs illisibles : rechiffrez d’abord.
- Les **magasins de clés** logiciels ont leur propre format de fichier, version 3 : l’AEAD, le fournisseur et la version de
  la KEK y sont consignés, et le type et le chemin du magasin sont authentifiés, de sorte qu’un fichier ne peut pas être
  copié vers un autre portefeuille ni réétiqueté de `raw` en `evm`. Les fichiers de version 2 (sans AAD) sont encore lus et
  réécrits en version 3 par la tâche de réenveloppement, seul endroit où une clé de portefeuille est déchiffrée puis
  rescellée.
- L’identifiant de clé conservé à côté d’un secret (`app_user.totp_secret_kid`, `travel_rule_peer.key_kid`) est désormais
  le véritable identifiant de clé du fournisseur (`AWS_KMS:<key id>`, `ENV_VAR_KEK:v2`), et non seulement son nom.
- La KEK du relayeur Zama suit le même schéma : HKDF-SHA-384 à partir de la clé maîtresse et un en-tête `RWK2` portant le
  code de chiffrement, qui est aussi l’AAD. Une valeur à l’ancien format du relayeur est encore lue et un avertissement
  demande de la réencapsuler (`npm run wrap-operator-key`).

## Authentification des messages { #message-authentication }

La boîte de réception Travel Rule nomme le schéma de chaque signature : `v1=<hex>` est un HMAC-SHA-256 (une valeur
hexadécimale seule est lue comme `v1`), et tout autre MAC accepté par l’usage `travel-rule-mac` s’écrit avec son
identifiant d’algorithme (`hmac-sha384=<hex>`). Un pair peut envoyer plusieurs entrées pendant la transition, un schéma
inconnu est ignoré et un algorithme déclaré `BROKEN` ne vérifie jamais. Remplacer la clé d’un pair garde l’ancienne
valable pendant un recouvrement (24 heures par défaut, `registerwerk.travel-rule.key-rotation-overlap-seconds`) : aucune
des parties n’a à changer au même instant ; voir la [page Travel Rule](../compliance/travel-rule.md). Les webhooks
fonctionnent déjà ainsi (entrées `v1=`, une par secret valide, pendant un recouvrement de secrets) ; leur code de signature
appelle encore HMAC lui-même.

## Mots de passe et second facteur { #passwords-and-the-second-factor }

Les **empreintes de mot de passe** nomment leur schéma : `{bcrypt}$2a$…` ou `{argon2}$argon2id$…`.
`registerwerk.auth.password-hash` (`REGISTERWERK_AUTH_PASSWORD_HASH`, `bcrypt` par défaut) décide du schéma d’écriture des
nouvelles empreintes ; chaque schéma reste lisible, et une empreinte sans préfixe est l’empreinte bcrypt que la colonne
contenait avant que les schémas soient nommés. Lors d’une connexion réussie, un compte dont l’empreinte n’est pas au schéma
courant est recalculé à partir du mot de passe qui vient d’être présenté, par comparaison et échange, pour ne jamais
écraser un changement de mot de passe simultané ; un échec de cette opération ne fait jamais échouer la connexion. Argon2
utilise 16 Mio par empreinte (valeurs par défaut v5.8 de Spring Security) : dimensionnez la limitation des connexions et le
tas avant de basculer. Un compte qui ne se reconnecte jamais garde son ancienne empreinte, aussi solide qu’auparavant.

Les **codes d’authentification** (TOTP) passent par le service MAC sous l’usage `totp`, et chaque inscription consigne le
HMAC avec lequel elle a été faite (`app_user.totp_algorithm` ; vide signifie SHA-1, comme pour toutes les inscriptions
antérieures à la colonne). Les nouvelles inscriptions utilisent l’algorithme `produce` de la politique et le placent dans
l’URI `otpauth://` : changer la politique ne casse donc pas les applications déjà configurées. Seuls `hmac-sha1`,
`hmac-sha256` et `hmac-sha512` ont un nom dans ces applications. La valeur par défaut reste SHA-1 : Google Authenticator
ignore `algorithm=` et calcule toujours en SHA-1, de sorte qu’une inscription faite avec un autre hachage ne pourra jamais
s’y vérifier. Ne le relevez que pour un parc d’applications dont vous savez qu’il respecte le paramètre. Une inscription
dont l’algorithme n’est plus accepté par la politique est refusée avec l’instruction de la réinitialiser ; la
réinitialisation efface l’algorithme.

Un code TOTP est un hachage à clé : un schéma ECC ou RSA cassé ne le touche pas. Ce qu’il ne peut pas couvrir, c’est un
jeton Entra falsifié : le step-up des clients en mode Entra est le contexte d’accès conditionnel, et la seule voie de
step-up côté client est la rotation du secret des webhooks. Le repli est `ENTRA_ENABLED=false` (voir le
[guide de réaction](../operator/security/algorithm-break-playbook.md)), qui exige des identifiants locaux pour les comptes
qui doivent continuer à fonctionner.

## Empreintes { #digests }

Il existe deux sortes d’empreintes, volontairement séparées.

- **Empreintes fixes** (`crypto.api.Hashes`) : la clé par laquelle on recherche un jeton haché (jetons d’action utilisateur,
  d’intégration et de passage de relais d’emprunt d’identité), les empreintes d’idempotence, les hachages de
  déduplication du filtrage et des événements, l’empreinte du corps dans une signature de pair Travel Rule, le SHA-384 d’un
  export d’audit signé, l’empreinte de liaison d’une approbation à double validation. Leur algorithme fait partie d’une
  ligne stockée, du format d’échange d’un pair ou d’une approbation de 15 minutes : il ne suit donc pas la politique ; le
  changer impose de migrer ces lignes ou ces pairs.
- **Empreintes selon la politique** (`DigestService`, usage `content-digest`) : une empreinte qui fait preuve d’un contenu
  est écrite comme `ContentDigest` étiqueté (`sha256:ab12...`, `sha384:...`) ; une chaîne hexadécimale nue de 64
  caractères est lue comme SHA-256.

Les empreintes de contenu stockées des documents, fiches de conditions, relevés du registre, transferts de registre,
empreintes de paiements, conditions de repo et attestations de moyens de paiement sont encore des SHA-256 nus et passent
par `Hashes`. Les étiqueter est une migration de données (une douzaine de colonnes font 64 ou 66 caractères, l’empreinte de
la fiche de conditions peut être lue dans une référence de document sur la chaîne, le portail opérateur renvoie l’empreinte
de paiement pour confirmer un règlement et le portail client affiche celle des conditions de repo) ; c’est pourquoi cela
figure ci-dessous comme travail à faire plutôt que d’être fait en silence.

## Portefeuilles opérateur : clés et rôles { #operator-wallets-keys-and-roles }

L’autorité sur la chaîne était auparavant une clé par chaîne : la même adresse déployait les contrats, possédait les
jetons, agissait comme leur agent, signait les claims ONCHAINID et exploitait les registres de l’écosystème. Une clé
falsifiée était donc une falsification de tout sur cette chaîne. Le module des portefeuilles sépare désormais trois choses
(détails et API dans [clés et rôles des portefeuilles](../operator/security/wallet-keys-and-roles.md)) :

- **Rôles.** Une chaîne a un portefeuille par défaut par rôle (`DEPLOYER`, `TOKEN_ADMIN`, `TOKEN_AGENT`, `CLAIM_ISSUER`,
  `ECOSYSTEM_OPERATOR`, `PAYMASTER_VOUCHER`, `GAS_PAYER`), et chaque appel de signature demande le rôle qu’il lui faut. Un
  rôle que personne ne détient échoue en mode fermé au lieu d’emprunter la clé d’un autre. Les rôles de claims,
  d’écosystème et de bons peuvent dès aujourd’hui passer à d’autres portefeuilles ; le déployeur, le propriétaire et
  l’agent se déplacent ensemble, car les contrats déployés les lient à une seule adresse de registre.
- **Clés.** Un portefeuille a une liste de clés, chacune désignée par un identifiant d’algorithme du registre, avec son
  mode de conservation et un état. La clé principale reflète la conservation du portefeuille ; des clés de secours et de
  cosignature (une clé ML-DSA dans un KMS, une clé de secours hors ligne) peuvent être consignées à côté, avec step-up et
  second approbateur. L’état de l’algorithme selon la politique est montré sur chaque clé : une clé dont l’algorithme est
  `deprecated` ou `broken` est donc visible par portefeuille.
- **Modèle de compte.** `EOA`, `SMART_ACCOUNT_4337` et les comptes natifs des autres chaînes. Le compte intelligent est le
  [compte intelligent du registre](../operator/security/registry-smart-account.md) : une clé secp256k1 et une clé SLH-DSA
  doivent signer ensemble, et ses clés et son vérificateur peuvent changer sans déplacer un rôle. Une
  [clé de secours](../operator/security/registry-smart-account.md#recovery) hors ligne peut remplacer une clé perdue après
  un délai.

Les services signent au moyen d’un signataire opaque (`ChainSigner`) : ils remettent ce que la chaîne définit comme octets
signés et reçoivent la signature, et aucun code hors du module des portefeuilles ne peut plus lire une clé Solana, Stellar
ou Starknet. Les clés Ed25519 peuvent être conservées dans un jeton PKCS#11 ou un KMS cloud (`attach-key`), ce qui permet
aux clés opérateur Solana et Stellar de quitter la mémoire de l’application.

Les clés de secours consignées, et les clés de cosignature des portefeuilles ordinaires, ne participent pas à la
signature : il faudrait que le modèle de compte de la chaîne les vérifie (les clés de secours annoncées par Solana, par
exemple), ce qui reste à faire, voir ci-dessous.

## Garde-fou { #guardrail }

`CryptoPrimitivesArchTest` interdit de créer `MessageDigest`, `Signature`, `Mac`, `Cipher`, `KeyPairGenerator`,
`KeyFactory`, `KeyGenerator`, `SecretKeyFactory`, `KeyAgreement` ou `SecretKeySpec` hors du module `crypto`. Les appels
existants sont gelés dans `backend/src/test/resources/archunit_store` ; la liste ne peut que rétrécir.

La CI vérifie aussi que l’[inventaire cryptographique](../compliance/crypto-inventory.md) généré et son CBOM CycloneDX
correspondent au code ; qu’un exercice démarre le backend avec Ed25519 déclaré `BROKEN` et vérifie la piste d’audit ; que
le jeton PKCS#11 et les signatures PDF sont mis à l’épreuve avec SoftHSM et le validateur EU DSS ; et un test échoue si une
connexion sortante cesse de proposer l’[échange de clés post-quantique](post-quantum.md#connections).

## Ce que cela ne fait pas { #what-this-does-not-do }

- Cela ne rend pas les signatures des chaînes résistantes au quantique. Ce qu’une chaîne vérifie relève de cette chaîne ;
  voir le [guide de réaction à un algorithme de signature cassé](../operator/security/algorithm-break-playbook.md).
- Cela ne modifie aucun artefact existant sur place. Chaque module qui passe au module crypto garde son ancien format
  lisible et ne le convertit que par une tâche explicite (le réenveloppement de la KEK, une rotation de clés).
- Cela n’étiquette pas encore les empreintes de contenu stockées (voir [Empreintes](#digests)) : modifier aujourd’hui
  `content-digest` n’affecte que le code qui appelle `DigestService`, et aucune empreinte stockée de document ou de relevé
  ne le fait.
- Cela ne donne pas à l’avance un second facteur local aux comptes uniquement Entra : après le passage à la connexion
  intégrée, seuls peuvent se connecter les comptes clients qui ont déjà un mot de passe local (le guide contient la
  requête).
- En dehors du compte intelligent du registre, cela ne signe avec aucune autre clé que la clé principale d’un
  portefeuille. Les clés de secours et de cosignature des portefeuilles ordinaires sont consignées, listées et retirées, et
  les contrats voient toujours une seule adresse par rôle.
- Cela ne sort pas les clés Starknet du magasin de clés : aucun HSM ni KMS n’implémente la courbe STARK.
- Cela n’empêche pas une signature faite hors du backend : un algorithme `BROKEN` empêche le registre de signer, pas la
  chaîne d’accepter une signature falsifiée.
- Cela ne migre pas les secrets d’un fournisseur de KEK à l’autre (par exemple de la clé de développement vers un KMS).
  Choisissez le fournisseur avant qu’il n’existe de vrais secrets, ou recréez les secrets après le changement.
