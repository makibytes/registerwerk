---
title: Journal d'audit
description: Journal d'audit de chaîne de hachage inviolable : schéma, vérification de l'intégrité et gestion des partitions.
---

# Journal d'audit { #audit-log }

Les chemins d'application audités émettent un `AuditEvent` ; la couverture n'est pas encore prouvée pour chaque mutation d'état.
La table `audit_event` est en ajout uniquement, chaînée par hachage et partitionnée par PostgreSQL par mois. Il s'agit uniquement de contrôles techniques
: l'exhaustivité, la conservation, la surveillance opérationnelle et l'adéquation juridique sous
eWpG, GwG, DORA ou RGPD nécessitent des preuves distinctes et un examen externe.

---

## Schéma { #schema }

Les colonnes pertinentes (les migrations de `backend/src/main/resources/db/migration/` font foi) :

```sql
CREATE TABLE audit_event (
    id                UUID,
    event_type        VARCHAR,
    subject_type      VARCHAR,
    subject_id        UUID,
    actor_id          UUID,         -- NULL for system-initiated events
    actor_role        VARCHAR,
    payload           JSONB,
    occurred_at       TIMESTAMPTZ,  -- event time, captured at publish
    sequence_no       BIGINT,       -- from audit_event_seq, reserved under the chain-tip lock
    prev_hash         BYTEA,
    entry_hash        BYTEA,        -- SHA-384 from canon_version 3 (SHA-256 before)
    entry_sig         BYTEA,        -- hybrid Ed25519 + ML-DSA-65 from canon_version 3 (Ed25519 before)
    reverses_event_id UUID,
    correlation_id    UUID,
    canon_version     SMALLINT,     -- which envelope and algorithms the row uses
    recorded_at       TIMESTAMPTZ   -- insert time
) PARTITION BY RANGE (occurred_at);
```

---

## Chaîne de hachage { #hash-chain }

Chaque ligne porte :

- `prev_hash` : l'`entry_hash` de la ligne immédiatement précédente (selon `sequence_no`)
- `entry_hash` : `SHA-384(prev_hash ‖ canonical_json(row) ‖ sequence_no)`

Le premier événement de la chaîne n'a pas de `prev_hash`.

```mermaid
graph LR
    E1["seq=1<br/>prev_hash=null<br/>entry_hash=H1"] --> E2["seq=2<br/>prev_hash=H1<br/>entry_hash=H2"]
    E2 --> E3["seq=3<br/>prev_hash=H2<br/>entry_hash=H3"]
    E3 --> En["seq=n<br/>prev_hash=H(n-1)<br/>entry_hash=Hn"]
```

**Détection des altérations :** si une ligne est modifiée, son `entry_hash` ne correspond plus au hachage
recalculé. Le vérificateur signale le premier numéro de séquence rompu.

### Versions de ligne et algorithmes { #row-versions-and-algorithms }

| `canon_version` | Couvre | Hachage | Signature |
|---|---|---|---|
| 1 | type d'événement, sujet, charge utile | SHA-256 | Ed25519 |
| 2 | en plus acteur, rôle, heure de l'événement, corrélation, lien de correction et version | SHA-256 | Ed25519 |
| 3 | comme la version 2 | SHA-384 | hybride Ed25519 + ML-DSA-65 (les deux doivent être valides) |
| 4 | comme la version 3 | SHA-384 | conteneur `RWS2` : une partie par algorithme, chacune avec son identifiant de clé ; piloté par la politique |

Les nouvelles lignes sont en version 4. Les anciennes continuent d'être vérifiées avec leurs propres
algorithmes. Dès qu'une ligne de version 3 existe, **aucune ligne plus ancienne ne peut la suivre**. Sans
cette règle, quelqu'un capable de forger le seul Ed25519 (un futur ordinateur quantique) pourrait réécrire
l'historique sous forme de lignes « anciennes ». Toutes les instances du backend doivent donc être mises à
niveau ensemble : une ancienne instance qui écrit des lignes de version 2 à côté des nouvelles rompt la
vérification.

Une signature hybride est stockée sous la forme `RWH1 ‖ Ed25519 (64 octets) ‖ ML-DSA-65 (3309 octets)`,
soit environ 3,4 ko par ligne.


Une signature de version 4 est un conteneur `RWS2` : il nomme la finalité et, pour chaque partie, l'algorithme et l'**identifiant de clé**, de sorte que les clés de signature peuvent être remplacées au milieu de la chaîne sans casser les lignes antérieures (voir [Crypto-agilité](crypto-agility.md#the-audit-trail-on-the-module)). Une ligne de version 4 dont la signature est d'un autre format est une rupture de vérification. Les ancrages utilisent le même conteneur.

### Clés de signature { #signing-keys }

Définissez `registerwerk.audit.signing.provider` :

| Fournisseur | Clés | Usage |
|---|---|---|
| `AWS_KMS` | une clé `ECC_NIST_EDWARDS25519` et une clé `ML_DSA_65` (`…aws-kms.ed25519-key-id`, `…ml-dsa-key-id`) | production |
| `GCP_KMS` | une version de clé `EC_SIGN_ED25519` et une `PQ_SIGN_ML_DSA_65` (`…gcp-kms.key-version`, `…ml-dsa-key-version`) | production |
| `ENV_VAR` | toutes deux dérivées de `…signing.seed` | développement et tests uniquement ; refusé en mode production |

Azure Key Vault ne propose aucun des deux algorithmes ; une installation Azure peut utiliser des clés dans
AWS ou GCP. La vérification s'exécute dans le backend avec les clés publiques, sans appeler le KMS. Voir
[Cryptographie post-quantique](post-quantum.md).

---

## Application par ajout uniquement { #append-only-enforcement }

Un déclencheur PostgreSQL sur `audit_event` lève une exception sur tout `UPDATE` ou `DELETE` :

```sql
CREATE TRIGGER audit_event_no_update_delete
BEFORE UPDATE OR DELETE ON audit_event
FOR EACH ROW EXECUTE FUNCTION raise_immutable_exception();
```

Même le superutilisateur de la base de données ne peut pas modifier les enregistrements sans désactiver au préalable ce déclencheur, qui lui-même nécessite une procédure de type « bris de glace » et génère une entrée de journal `pg_audit`.

---

## Ancre quotidienne { #daily-anchor }

Chaque nuit, `AuditAnchorService` signe la pointe de la chaîne, `H(sequence_no ‖ entry_hash)` avec la
fonction de hachage de la ligne ancrée, et l'enregistre dans la table immuable `audit_chain_anchor`. Avec
`registerwerk.audit.anchor-sink=s3`, l'ancre est aussi écrite dans un bucket S3 avec Object Lock, de sorte
qu'un attaquant ayant accès à la base ne peut pas réécrire l'historique des ancres. Le vérificateur confronte
chaque ancre à la chaîne : la suppression de lignes postérieures à une ancre est détectée.

---

## Renouvellement des preuves { #evidence-renewal }

Les signatures ne restent pas fiables indéfiniment : un algorithme peut être cassé, une clé peut fuiter. Un
renouvellement de preuves (à la manière d’un « evidence record » selon la RFC 4998) maintient les preuves anciennes :

- `AuditEvidenceRenewalService` calcule sur **toutes les ancres, le renouvellement précédent et la tête de la chaîne** un
  arbre de Merkle (disposition RFC 6962, hachage selon la politique `audit-hash`), signe sa racine sous la politique
  `audit-anchor` (RWS2, avec les algorithmes que la politique produit *maintenant*) et, avec une autorité d’horodatage
  (`registerwerk.docsig.tsa-url`), fait horodater la déclaration et la signature (RFC 3161). L’enregistrement va dans la
  table immuable `audit_evidence_renewal`.
- Il est lancé par le contrôle quotidien de 00 h 25 lorsque le dernier renouvellement date de plus de
  `registerwerk.audit.evidence-renewal.interval` (`P30D`), et **immédiatement** lorsque la politique signe les ancres avec
  une autre suite ou hache avec un autre algorithme qu’au dernier renouvellement.
  `POST /api/v1/audit/evidence-renewals` (`REGISTRY_ADMIN`) renouvelle à la demande ;
  `GET /api/v1/audit/evidence-renewals` liste les renouvellements avec leur déclaration signée, leur signature et leur
  horodatage, afin qu’un auditeur puisse les archiver et vérifier le jeton avec
  `openssl ts -verify -data <timestampedData> -in <token> -CAfile <tsa-ca>`.
- Un renouvellement n’est fait que pour une chaîne qui se vérifie : il ne cautionne donc jamais ce qui ne tenait pas. Il
  nécessite un fournisseur de signature.
- **Vérification.** L’arbre de chaque renouvellement est recalculé à partir des ancres, de la ligne de chaîne à sa tête
  et du renouvellement précédent ; une ancre ou un renouvellement réécrits, ou un horodatage portant sur d’autres données,
  constituent une rupture. Le renouvellement le plus récent dont la propre signature compte encore *porte* la chaîne
  jusqu’à sa tête : une signature de ligne ou d’ancre qui se vérifie mais ne compte plus (algorithme déclaré `BROKEN`, clé
  marquée compromise après le renouvellement) reste une preuve. Tout ce qui suit cette tête doit compter par soi-même.
- **L’ordre compte.** Renouvelez *avant* de déclarer un algorithme cassé
  ([guide de réaction](../operator/security/algorithm-break-playbook.md)) ; un renouvellement fait après la fuite d’une
  clé lie tout ce que le détenteur de la clé a pu écrire.
- **Limites.** Un renouvellement signe et horodate à nouveau ; il ne recalcule pas le hachage des lignes. Le hachage
  propre à la chaîne (SHA-384, SHA-256 pour les lignes antérieures à la version hybride) reste ce qui lie chaque ligne à
  la tête : un hachage de chaîne affaibli exigerait un renouvellement sur les lignes elles-mêmes. Les renouvellements ne
  sont pas publiés dans le bucket S3 des ancres ; l’horodatage est leur preuve extérieure, et la liste est ce qu’il faut
  archiver.

## Types d'événements { #event-types }

| Type d'événement | Déclencheur |
|---|---|
| `ASSET_CREATED` / `ASSET_DEPLOYED` / `ASSET_STATUS_CHANGED` | Cycle de vie des actifs |
| `KYC_SUBMITTED` / `KYC_APPROVED` / `KYC_REJECTED` / `KYC_EXPIRED` | Flux de travail KYC |
| `HOLDER_BLOCK_CREATED` / `HOLDER_BLOCK_LIFTED` / `HOLDER_BLOCK_EXPIRY_REVIEW` | Sperrvermerk (blocage du titulaire) |
| `SCREENING_RUN_COMPLETED` / `SCREENING_HIT_ACCEPTED` | Contrôle des sanctions |
| `FORCE_TRANSFER` / `FORCE_BURN` / `FORCE_APPROVE` | Opérations de jetons privilégiés |
| `TOTP_ENROLLED` / `TOTP_RESET` / `DUAL_CONTROL_APPROVED` / `DUAL_CONTROL_BOOTSTRAP_USED` / `APPROVAL_REQUEST_CREATED` / `_APPROVED` / `_CLAIMED` | Step-up (authentification renforcée) |
| `ADMIN_IMPERSONATION_STARTED` / `ADMIN_IMPERSONATION_HANDOFF_EXCHANGED` / `ADMIN_IMPERSONATION_ENDED` | Mode support administrateur (impersonation) |
| `ICT_INCIDENT_CREATED` / `ICT_INCIDENT_RESOLVED` | Incidents DORA |
| `REGREPORT_SUBMITTED` | Dépôt MiFIR / DAC8 |
| `NATURAL_PERSON_REDACTED` | Effacement RGPD |
| `AUDIT_ANCHOR` | Ancrage de hachage quotidien |

---

## Gestion des partitions { #partition-management }

`audit_event` est partitionné en plage par `occurred_at` (partitions mensuelles) :

- Partition active : `audit_event_YYYY_MM` pour le mois en cours
- Un travail `@Scheduled(cron = "0 0 1 1 * *")` crée les 6 prochains mois de partitions à l'avance
- `audit_event_default` détecte tous les événements qui se situent en dehors d'une partition définie (ne devrait jamais se produire si le travail s'exécute correctement)

!!! warning "Expiration des partitions"
    Le schéma initial est livré avec les partitions pendant 3 mois. La tâche de création de partition planifiée doit être exécutée avant l'expiration de la dernière partition, sinon les événements tomberont dans `audit_event_default` (ce qui déclenche automatiquement un incident DORA `MEDIUM`).

---

## Vérification de la chaîne d'audit { #verifying-the-audit-chain }

```
GET  /api/v1/audit/chain/status    # dernier résultat enregistré (tâche nocturne ou exécution précédente)
POST /api/v1/audit/chain/verify    # lancer une vérification complète maintenant
```

Les deux exigent `REGISTRY_ADMIN` ou `AUDIT`. La réponse :

```json
{
  "valid": true,
  "rowsChecked": 1847293,
  "firstBrokenSequenceNo": null,
  "checkedAt": "2026-05-22T03:00:00Z",
  "reason": null,
  "status": "VALID",
  "verificationId": "6d1f..."
}
```

Si `valid` vaut `false` (`status` `BROKEN`), `firstBrokenSequenceNo` est le `sequence_no` de la première entrée où la chaîne est rompue et `reason` en donne la cause. Le verdict est persisté et alimente l'indicateur de santé, la jauge `registerwerk_audit_chain_valid` (`1` valide, `0` rompue, `-1` aucune exécution enregistrée) et les alertes `AuditChainBroken`, `AuditChainUnverified` et `AuditChainVerificationStale`.

### Acquitter un verdict BROKEN

Un verdict rompu maintient `/actuator/health` à **DOWN** (la readiness n'est pas affectée) tant que **les deux** conditions ne sont pas réunies : une exécution **ultérieure** est valide, **et** l'exécution rompue a été acquittée :

```
POST /api/v1/audit/verification/{verificationId}/ack?note=<texte libre>
```

L'acquittement est réservé à `REGISTRY_ADMIN` et exige une authentification renforcée **et un deuxième approbateur** (motif `AUDIT_CHAIN_VERIFICATION_ACK`) ; la page du journal d'audit du portail opérateur propose un bouton d'acquittement. Seule une vérification rompue peut être acquittée, et une seule fois. Après une restauration depuis une sauvegarde, lancez `POST /api/v1/audit/chain/verify`, examinez tout résultat BROKEN, puis acquittez-le pour que l'indicateur de santé puisse revenir à UP.

---

## Modèle d'intégrité (canonisation, ancres, reprise) { #integrity-model }

- **Version canonique.** Chaque ligne porte `canon_version` (voir le tableau ci-dessus). À partir de la version 2, l'enveloppe couvre `eventType`, le sujet, la charge utile, **l'identifiant et le rôle de l'acteur, l'heure de l'événement (`occurred_at`, microsecondes depuis l'époque), l'identifiant de corrélation et le lien de correction** : modifier l'un d'eux rompt la chaîne. Une version inconnue fait échouer la vérification.
- **Forme du contenu.** Le contenu enregistré est exactement celui qui a été haché : les records deviennent des objets et **les nombres décimaux sont enregistrés sous forme de chaînes** (`"1500.000000000000000000"`), pour que chaque chiffre survive à la colonne `jsonb` et à tout analyseur. Les nombres entiers restent des nombres.
- **Heure de l'événement.** `occurred_at` est capturée de façon synchrone à la publication de l'événement, et non lors de l'écriture asynchrone ; `recorded_at` est l'heure d'insertion. Les actions effectuées par un opérateur agissant au nom d'un client (usurpation d'identité) sont enregistrées avec le rôle `REGISTRY_ADMIN_IMPERSONATING` et un objet `_imp` haché (session, opérateur, entité, mode).
- **La vérification** détecte : une première ligne qui n'est pas l'origine de la chaîne (tête tronquée, partition supprimée), une dernière ligne différente de `audit_chain_tip`, des lignes supprimées après une ancre quotidienne signée (`audit_chain_anchor`, publiée en option via un `AuditAnchorSink` externe) et une `entry_sig` absente à partir du seuil de signature (premier numéro de séquence signé, inscriptible une seule fois). Activer la signature plus tard ne signe pas rétroactivement les lignes antérieures.
- **Export probant.** `/audit/events/export[/signed]` est trié par `sequence_no` et commence par un bloc `# key=value` (`firstSeq`, `lastSeq`, `rowCount`, `truncated`, `nextAfterSeq`, `tipSeq`, `tipEntryHash`) ; les lignes comprennent `prevHash` et `entryHash`. La variante signée contient au plus 10 000 lignes (`X-Export-Truncated`) ; utilisez `afterSeq` pour continuer. Sa signature est décrite ci-dessous.
- **Les écritures échouées** sont retentées chaque minute (publications de plus de deux minutes) puis, après `registerwerk.audit.max-attempts` (20) tentatives, déplacées vers `audit_event_dead_letter`. Alertez sur `registerwerk_audit_oldest_incomplete_seconds` et `registerwerk_audit_dead_letter_count`.
- **Propriété de la table.** `REVOKE UPDATE, DELETE, TRUNCATE` et les déclencheurs WORM ne lient pas le propriétaire de la table ; le compte d'exécution ne doit donc pas posséder `audit_event`. Utilisez des comptes distincts : le migrateur/propriétaire (`DB_USER`, transmis à Flyway par `SPRING_FLYWAY_USER`) et le compte d'exécution `registerwerk_app` (`DB_APP_USER`), qui ne détient ni UPDATE, DELETE ou TRUNCATE sur les tables d'audit ni CREATE sur le schéma. En mode production, la vérification au démarrage échoue lorsque le compte d'exécution possède la table ou détient encore ces privilèges, ou lorsque les deux comptes sont identiques ; `registerwerk.audit.allow-owner-runtime-role=true` est une reconnaissance explicite du risque transitoire pour le seul cas du propriétaire. Le mode production exige aussi un fournisseur de clé de signature.
- **Ancre externe.** Les ancres quotidiennes peuvent être publiées dans un bucket S3 avec Object Lock (`registerwerk.audit.anchor-sink=s3`, `none` par défaut), de sorte qu'un attaquant ayant accès à la base ne puisse pas réécrire l'historique des ancres ; les publications échouées sont retentées toutes les heures et comptées (`registerwerk_audit_anchor_sink_failures_total`).

### Exports signés et leur vérification { #signed-exports-and-how-to-verify-them }

Un export signé (`exportFormat=registerwerk-audit-export/4`) se termine par un bloc final :

```
# digest-sha384=<SHA-384 of every byte before this line>
# signature-rws2=<base64>
```

La signature est un conteneur `RWS2` sur le condensé, établi pour la finalité `audit-export` : par défaut une partie Ed25519 et une partie ML-DSA-65, chacune avec l'identifiant de la clé qui l'a produite ; toutes doivent être valides. Le condensé et les identifiants de clé (`X-Export-Signature-Keys`) sont répétés dans des en-têtes de réponse ; la signature elle-même est trop volumineuse pour un en-tête. Vérifiez hors ligne avec Node 24 ou plus récent et la liste de clés obtenue indépendamment via `GET /api/v1/public/crypto/keys` :

```bash
node scripts/verify-audit-export.mjs audit-export-signed.csv keys.json
# treat an algorithm as broken, whatever the key states say
node scripts/verify-audit-export.mjs audit-export-signed.csv keys.json --broken ed25519
# older exports: format 3 with GET /api/v1/audit/signing-key, format 2 with the header value
node scripts/verify-audit-export.mjs old-export.csv signing-key.json --ed25519-signature <hex>
```

Le résultat est `VERIFIED` ; `VERIFIED (degraded)` lorsqu'une partie ne compte plus (sa clé a été marquée compromise ou vous passez `--broken`) mais que les autres portent la confiance ; ou un échec avec le code de sortie 1 : `NOT_EVIDENCE` (toutes les parties sont valides mais trop peu comptent ; `--min-pq` fixe combien de parties résistantes au quantique vous exigez, 1 par défaut) ou `INVALID`. Les exports aux formats 3 et 2 restent vérifiables ; le bloc final d'un export au format 4 ne peut pas être remplacé par l'ancien, car la ligne de format fait partie du contenu signé.
