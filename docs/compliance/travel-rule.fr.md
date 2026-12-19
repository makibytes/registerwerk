---
title: Travel Rule (TFR)
description: Implémentation de la Travel Rule IVMS-101 pour les transferts de crypto-actifs entre VASP.
---

# Travel Rule (TFR / IVMS-101) {#travel-rule-tfr-ivms-101}

!!! warning "EXTERNAL_REVIEW_REQUIRED"
    Cette page enregistre les mappages de contrôle prévus et le comportement actuel du référentiel. Elle ne
    constitue pas une preuve que l'opérateur ou la transaction est concerné, que toutes les données requises
    sont collectées ou échangées, ou qu'un transfert est conforme aux règles TFR/Travel Rule actuelles. Le
    champ d'application, les seuils, les contreparties, les exceptions, la protection des données et les
    preuves de protocole nécessitent un examen externe à jour.

Le **règlement sur les transferts de fonds (TFR)** — Règlement (UE) 2023/1113 — s'applique pleinement depuis le
30 décembre 2024. Il exige que les informations sur le donneur d'ordre et le bénéficiaire (structurées selon la
**norme IVMS-101**) accompagnent **chaque** transfert de crypto-actifs entre fournisseurs de services sur
crypto-actifs (CASP), **quel que soit le montant**. Contrairement aux virements en monnaie fiduciaire, le TFR
ne contient **aucun seuil de minimis** pour les transferts CASP vers CASP — ceci est confirmé par les lignes
directrices Travel Rule de l'EBA (EBA/GL/2024/11). Le montant de 1 000 € figurant dans le TFR ne concerne que
les transferts vers/depuis des **adresses auto-hébergées** : au-delà, l'art. 14(5) exige que le CASP d'origine
vérifie que l'adresse auto-hébergée est détenue ou contrôlée par son propre client.

---

## Ce qui déclenche la Travel Rule {#what-triggers-the-travel-rule}

Chaque transfert sortant de crypto-actifs est évalué. Les obligations diffèrent selon le type de contrepartie :

1. **Le portefeuille de destination appartient à un CASP/VASP connu** (via une recherche dans l'annuaire) → les
   informations complètes IVMS-101 sur le donneur d'ordre/bénéficiaire doivent être transmises, **quel que
   soit le montant**.
2. **La destination est une adresse auto-hébergée** → les informations sur le donneur d'ordre sont collectées
   et conservées localement ; au-delà de 1 000 €, le CASP d'origine doit en outre vérifier la
   propriété/le contrôle de l'adresse (art. 14(5) TFR).
3. Les transferts entre deux portefeuilles de la même entité juridique au sein du même CASP ne relèvent pas de
   l'obligation de transmission CASP à CASP, mais restent enregistrés.

Registerwerk vérifie ces conditions dans `TravelRuleService.evaluate()` avant d'exécuter toute opération
`forceTransfer` ou de mint externe.

---

## Structure de données IVMS-101 {#ivms-101-data-structure}

IVMS-101 (InterVASP Messaging Standard) définit un format structuré pour les informations sur le donneur
d'ordre et le bénéficiaire. L'enregistrement `Ivms101` de Registerwerk dans `travelrule/api/` correspond aux
champs de la recommandation 16 du GAFI :

```java
public record Ivms101(
    Person originator,       // IVMS101 Person: name, geographicAddress, nationalIdentification
    Person beneficiary,      // IVMS101 Person: name, geographicAddress, nationalIdentification
    String originatorVasp,   // LEI or BIC of the originating VASP
    String beneficiaryVasp,  // LEI or BIC of the beneficiary VASP
    BigDecimal amount,
    String currency,
    String transferRef       // Unique transfer reference
) {}
```

L'enregistrement `Person` comprend le nom, l'adresse et une ou plusieurs identifications nationales de la
personne physique ou morale (numéro de passeport, LEI, numéro d'identification fiscale).

---

## Flux de transfert {#transfer-flow}

```mermaid
sequenceDiagram
    participant Operator
    participant TravelRuleService
    participant VaspDirectory
    participant TravelRuleProtocolPort
    participant BeneficiaryVASP

    Operator->>TravelRuleService: forceTransfer(assetId, from, to, amount)
    TravelRuleService->>VaspDirectory: lookupVasp(toWalletAddress)
    VaspDirectory-->>TravelRuleService: VaspInfo (LEI, endpoint) or null
    alt Wallet belongs to known VASP
        TravelRuleService->>TravelRuleService: Build Ivms101 payload
        TravelRuleService->>TravelRuleProtocolPort: send(Ivms101)
        TravelRuleProtocolPort->>BeneficiaryVASP: IVMS-101 message
        BeneficiaryVASP-->>TravelRuleProtocolPort: ACK
        TravelRuleService->>TravelRuleService: Persist TravelRuleMessage (SENT)
    else Self-hosted address
        TravelRuleService->>TravelRuleService: Log exemption reason
    end
    TravelRuleService->>Blockchain: Execute on-chain transfer
```

---

## Adaptateur de protocole enfichable {#pluggable-protocol-adapter}

Différents VASP utilisent différents protocoles Travel Rule (TRP, Sygna Bridge, Notabene, OpenVASP).
Registerwerk utilise un port (`TravelRuleProtocolPort`) avec une implémentation sans opération par défaut
(`NoopTravelRuleAdapter`) et un emplacement d'adaptateur enfichable :

```java
public interface TravelRuleProtocolPort {
    void send(Ivms101 payload, String beneficiaryVaspEndpoint);
    TravelRuleMessage.Status getStatus(String transferRef);
}
```

Pour activer un véritable protocole en production, implémentez `TravelRuleProtocolPort` et enregistrez-le en
tant que bean Spring. Le `NoopTravelRuleAdapter` sera automatiquement supplanté par tout bean concret présent
dans le contexte de l'application.

---

## Messages Travel Rule entrants {#inbound-travel-rule-messages}

Registerwerk reçoit également des messages Travel Rule d'autres VASP lorsqu'ils transfèrent des jetons vers des
portefeuilles gérés par Registerwerk. Le point de terminaison de la boîte de réception :

```
POST /api/v1/public/travel-rule/inbox
```

Chaque VASP pair est enregistré par un `REGISTRY_ADMIN` (`POST /api/v1/compliance/travel-rule/peers`, step-up et second approbateur) et reçoit sa propre clé HMAC, affichée une seule fois. Une requête n'est acceptée que si toutes les conditions suivantes sont remplies :

- `X-Vasp-Id`, `X-Registerwerk-Timestamp` (secondes epoch, dans une fenêtre de 5 minutes) et `X-Registerwerk-Peer-Signature` se vérifient avec la clé de ce pair enregistré, et la signature n'a jamais été utilisée (cache anti-rejeu). La signature est `v1=<hex>`, le HMAC-SHA256 hexadécimal sur `timestamp|vaspId|sha256(body)` (une valeur hexadécimale seule compte toujours comme `v1`). Un autre MAC que la politique cryptographique accepte pour `travel-rule-mac` est désigné par son identifiant d'algorithme (`hmac-sha384=<hex>`) ; plusieurs entrées séparées par des virgules peuvent être envoyées, une seule valide suffit et une entrée au schéma inconnu est ignorée, de sorte qu'un pair peut envoyer les deux pendant qu'il change. Un algorithme déclaré `BROKEN` ne vérifie jamais ;
- enregistrer à nouveau un pair **remplace sa clé** ; la clé précédente reste vérifiable pendant `registerwerk.travel-rule.key-rotation-overlap-seconds` (24 heures par défaut) pour que le pair change sans interruption, et la réponse indique jusqu'à quand (`previousKeyValidUntil`). Envoyez `"immediate": true` (dans le portail opérateur : **Stop the previous key at once**) pour mettre fin au recouvrement sur-le-champ (fuite présumée) ; désactiver le pair écarte aussi la clé précédente ;
- `originatingVasp.vaspId` dans le payload correspond au pair authentifié ;
- l'expéditeur n'est ni bloqué ni révoqué dans le registre CASP (une livraison refusée est stockée comme `REJECTED_CASP` et auditée).

À réception :

1. Les numéros de compte et la référence de transfert sont validés ; le corps est limité à 256 Kio.
2. Le message est stocké sous le **pair authentifié** avec son hachage de payload et `transferDetails`. Une nouvelle livraison du même payload est idempotente ; un payload différent sous la même référence est également stocké, les deux lignes reçoivent le statut `CONFLICT` et un événement d'audit — un pair ne peut plus supprimer le message d'un autre en revendiquant la référence en premier.
3. Les messages incomplets (nom, adresse ou identification du donneur d'ordre/bénéficiaire manquants, TFR art. 16 §1) reçoivent le statut `INCOMPLETE`. Une tâche en arrière-plan relie chaque message au `token_transfer` indexé (`matched_transfer_id`). `GET /api/v1/compliance/travel-rule/open` liste tout ce qui requiert un opérateur.

!!! warning "Clé partagée"
    L'ancienne clé partagée `X-Travel-Rule-Api-Key` est obsolète : elle ne fonctionne qu'avec `registerwerk.travel-rule.legacy-shared-key=true` hors mode production, et `X-Vasp-Id` n'est alors **pas** authentifié. Registerwerk ne bloque pas les jetons crédités ; savoir si l'opérateur ou le dépositaire du titulaire est le CASP destinataire de référence est une question juridique ouverte (parquée T6-08).

---

## Annuaire VASP {#vasp-directory}

L'interface `VaspDirectoryPort` prend en charge la découverte enfichable de VASP :

- **Répertoire TRP** (stub par défaut) — le registre mondial de VASP géré par le consortium Travel Rule
  Protocol
- **Shyft Trust** — répertoire VASP alternatif
- Surcharge locale : les opérateurs peuvent enregistrer des correspondances VASP connues dans le portail
  d'administration

Les recherches VASP sont mises en cache pendant 30 secondes à l'aide de la configuration de cache Caffeine
existante.

---

## Matrice des obligations {#obligations-matrix}

| Scénario | Montant | Action |
|---|---|---|
| Transfert CASP vers CASP | **Tout montant** | Transmission complète IVMS-101 requise — aucun de minimis (TFR art. 14–16) |
| Portefeuille CASP vers auto-hébergé | ≤ 1 000 € | Collecter et conserver les informations sur le donneur d'ordre (`UNHOSTED_RECORDED`) |
| Portefeuille CASP vers auto-hébergé | > 1 000 € | Bloquer l'exécution jusqu'à vérification de la propriété/du contrôle de l'adresse (art. 14(5)) — `UNHOSTED_VERIFY_REQUIRED` |
| Auto-conservation au sein d'une même entité | Tout montant | Hors obligation de transmission CASP à CASP — enregistré |
| Contrepartie CASP mais aucun adaptateur de protocole configuré | Tout montant | **Le transfert est rejeté (fail closed)** — l'exécuter sans les informations requises violerait l'art. 14 |

Aucun appelant ne fournit actuellement de valorisation en EUR : une valeur inconnue est traitée comme supérieure à 1 000 € (fail closed ; source de valorisation parquée T6-06), c'est donc une preuve de contrôle de portefeuille (voir ci-dessous) qui libère un transfert vers un portefeuille auto-hébergé enregistré d'un titulaire. La valorisation sert **uniquement** de déclencheur de l'art. 14 §5 — jamais à omettre le message CASP-à-CASP.
du prix d'exercice NAV pour les jetons de coffre, et n'est utilisé **que** pour déclencher la vérification
auto-hébergée de l'art. 14(5) — jamais pour dispenser de la messagerie CASP à CASP.

---

## Contrôle d'autorisation de la contrepartie au titre de MiCA {#mica-counterparty-authorization-check}

La période de transition MiCA, à l'échelle de l'UE, se termine le **1er juillet 2026** (déclaration de l'ESMA,
17 avril 2026) — aucun État membre ne peut prolonger le régime transitoire au-delà de cette date. À compter de
cette échéance, fournir des services sur crypto-actifs dans l'UE sans autorisation CASP constitue une violation
du droit de l'UE, et les transferts vers de telles contreparties ne doivent pas être exécutés.

Registerwerk applique cette règle via le **registre d'autorisation CASP** (`/api/v1/compliance/casp-register`,
interface opérateur sous *Compliance → CASP Register*). Les responsables de conformité reflètent le statut du
registre ESMA / de l'autorité nationale compétente (NCA) pour chaque contrepartie Travel Rule :

| Statut de la contrepartie | Avant le 1er juillet 2026 | À partir du 1er juillet 2026 |
|---|---|---|
| `AUTHORIZED` | Autorisé (bloqué si `validUntil` est dépassé) | Autorisé (bloqué si `validUntil` est dépassé) |
| `TRANSITIONAL` | Autorisé | **Bloqué** — pas de régime transitoire prolongé |
| `NOT_AUTHORIZED` / `REVOKED` | **Bloqué** | **Bloqué** |
| Aucune inscription au registre | Autorisé avec avertissement | **Bloqué** (fail closed) ; les VASP hors UE exigent une entrée examinée `THIRD_COUNTRY_REVIEWED` |

Les tentatives bloquées sont enregistrées dans `travel_rule_message` avec le statut `BLOCKED_MICA` avant que le
transfert ne soit rejeté, de sorte que la piste d'audit conserve la trace de la tentative de transfert et de son
motif réglementaire. La date d'échéance est configurable via `registerwerk.travel-rule.mica-enforcement-date`.

---

## Enrichissement d'identité IVMS-101 {#ivms-101-identity-enrichment}

Les charges utiles sortantes sont enrichies à partir du registre des détenteurs d'actifs : le portefeuille du
donneur d'ordre est résolu vers le titulaire enregistré (`asset_holder` → `legal_entity`), et l'enregistrement
IVMS-101 porte le nom légal (`LEGL`), le LEI comme identification nationale `LEIX` lorsqu'il est disponible, le
numéro d'entité comme identification client, et le pays de résidence — conformément à l'art. 14(1) du TFR,
l'adresse du portefeuille seule ne satisfait pas aux exigences d'information. Le côté bénéficiaire n'est enrichi
que pour les transferts intra-registre ; pour les bénéficiaires externes, c'est le CASP homologue qui détient
l'identité.

---

## Importation groupée du registre CASP {#bulk-import-of-the-casp-register}

`POST /api/v1/compliance/casp-register/import` (interface opérateur : *Compliance → CASP Register →
Import CSV*) accepte un CSV avec les colonnes canoniques `legal_name`, `vasp_did` (ou `lei`, à partir duquel
`lei:<LEI>` est généré), `status`, et facultativement `home_member_state`, `authorization_id`, `valid_from`,
`valid_until`, `notes`. Le mappage des statuts tolère l'orthographe britannique de l'ESMA (« Authorised ») et
fait correspondre « Withdrawn » à `REVOKED`. L'import se fait au mieux ligne par ligne : les lignes valides sont
insérées/mises à jour (upsert) sur la clé `vaspDid`, les échecs étant signalés ligne par ligne.


## Livraison, preuves et contrôles du registre { #delivery-proofs-register-controls }

!!! note "La livraison sortante est attendue"
    Pour un bénéficiaire CASP, la ligne `PENDING_SEND` est d'abord validée, le message est envoyé et attendu (`registerwerk.travel-rule.send-timeout-seconds`, 15 par défaut), et seul un `SENT` confirmé permet de soumettre le transfert forcé on-chain. Un échec ou un délai dépassé enregistre `FAILED`, refuse l'opération, qui peut simplement être répétée ; il n'existe aucun contournement (parqué T6-06). Les lignes restées plus de 5 minutes en `PENDING_SEND` sont marquées `FAILED` par un sweeper avec alerte. La même porte s'applique aux transferts forcés ERC-20/721/1155 et ERC-3643.

Le message contient le VASP propre de l'opérateur (`registerwerk.travel-rule.own-vasp.did`/`lei`/`legal-name`, obligatoire en production), le VASP bénéficiaire résolu via l'annuaire (son propre point de terminaison sert à la livraison : https uniquement, pas d'adresses privées, `trp.allowed-hosts` optionnel) et `transferDetails` (quantité et symbole du jeton, contrat, date d'exécution). Si des données obligatoires du donneur d'ordre ou du bénéficiaire manquent, le transfert s'arrête avec le statut `INCOMPLETE_IVMS` et rien n'est envoyé.

**Preuves de contrôle de portefeuille (art. 14 §5).** Un transfert vers un portefeuille auto-hébergé d'un titulaire est libéré lorsqu'une preuve valide existe pour cette paire exacte (entité juridique, portefeuille) : un défi de message signé (`POST /api/v1/compliance/travel-rule/wallet-proofs/challenges`, puis `/{id}/signature`) ou une attestation d'opérateur avec note de justification obligatoire (step-up et second approbateur). Le message est enregistré comme `UNHOSTED_VERIFIED` avec l'identifiant de la preuve. Sans preuve, le transfert reste bloqué et l'erreur indique le point de terminaison. L'exemption interne au registre (`registerwerk.travel-rule.register-internal-exempt`) est désactivée par défaut car il s'agit d'une position juridique (parqué T6-06).

**Registre CASP.** La recherche s'effectue par DID, puis LEI, puis par dénomination unique. Les modifications, suppressions et importations exigent un step-up et un second approbateur ; lever un statut `NOT_AUTHORIZED`/`REVOKED` ou supprimer une telle ligne exige un `REGISTRY_ADMIN` comme approbateur. L'importation CSV se fait en deux étapes : `POST /casp-register/import/preview` renvoie le différentiel et un `diffDigest`, `POST /casp-register/import?diffDigest=...` le valide. Une entrée `THIRD_COUNTRY_REVIEWED` exige un examinateur, un second approbateur et une date d'expiration.

!!! warning "Hypothèses juridiques"
    L'applicabilité du TFR aux titres cryptographiques eWpG, l'exemption éventuelle des transferts ordonnés par un tribunal ou internes au registre, la source de valorisation en EUR et le traitement des VASP hors UE sont des décisions parquées (T6-06, T6-07). Le comportement décrit est la solution provisoire prudente, non une appréciation juridique.
