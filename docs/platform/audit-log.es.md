---
title: Registro de auditoría
description: Registro de auditoría de cadena hash a prueba de manipulaciones: esquema, verificación de integridad y gestión de particiones.
---

# Registro de auditoría { #audit-log }

Las rutas de aplicación auditadas emiten un `AuditEvent`; aún no se ha demostrado la cobertura para cada mutación de estado.
La tabla `audit_event` es de solo inserción (append-only), encadenada mediante hash y particionada por PostgreSQL por mes. Estos son solo controles técnicos: la integridad, la retención, la supervisión operativa y la adecuación legal según eWpG, GwG, DORA o GDPR requieren evidencia separada y revisión externa.

---

## Esquema { #schema }

Las columnas relevantes (las migraciones de `backend/src/main/resources/db/migration/` son la referencia autorizada):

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

## Cadena hash { #hash-chain }

Cada fila lleva:

- `prev_hash`: el `entry_hash` de la fila inmediatamente anterior (por `sequence_no`)
- `entry_hash`: `SHA-384(prev_hash ‖ canonical_json(row) ‖ sequence_no)`

El primer evento de la cadena no tiene `prev_hash`.

```mermaid
graph LR
    E1["seq=1<br/>prev_hash=null<br/>entry_hash=H1"] --> E2["seq=2<br/>prev_hash=H1<br/>entry_hash=H2"]
    E2 --> E3["seq=3<br/>prev_hash=H2<br/>entry_hash=H3"]
    E3 --> En["seq=n<br/>prev_hash=H(n-1)<br/>entry_hash=Hn"]
```

**Detección de manipulaciones:** si se modifica una fila, su `entry_hash` deja de coincidir con el hash
recalculado. El verificador informa del primer número de secuencia roto.

### Versiones de fila y algoritmos { #row-versions-and-algorithms }

| `canon_version` | Abarca | Hash | Firma |
|---|---|---|---|
| 1 | tipo de evento, sujeto, payload | SHA-256 | Ed25519 |
| 2 | además actor, rol, hora del evento, correlación, enlace de corrección y la versión | SHA-256 | Ed25519 |
| 3 | como la versión 2 | SHA-384 | híbrida Ed25519 + ML-DSA-65 (ambas deben verificarse) |
| 4 | como la versión 3 | SHA-384 | contenedor `RWS2`: una parte por algoritmo, cada una con su identificador de clave; dirigido por política |

Las filas nuevas son de la versión 4. Las antiguas se siguen verificando con sus propios algoritmos. Una vez
que existe una fila de la versión 3, **ninguna fila más antigua puede seguirla**. Sin esta regla, alguien
capaz de falsificar solo Ed25519 (un futuro ordenador cuántico) podría reescribir la historia como filas
«antiguas». Por eso todas las instancias del backend deben actualizarse a la vez: una instancia antigua que
escriba filas de la versión 2 junto a las nuevas rompe la verificación.

Una firma híbrida se guarda como `RWH1 ‖ Ed25519 (64 bytes) ‖ ML-DSA-65 (3309 bytes)`, unos 3,4 kB por
fila.


Una firma de la versión 4 es un contenedor `RWS2`: nombra el propósito y, para cada parte, el algoritmo y el **identificador de clave**, de modo que las claves de firma pueden sustituirse en mitad de la cadena sin romper las filas anteriores (véase [Cripto-agilidad](crypto-agility.md#the-audit-trail-on-the-module)). Una fila de la versión 4 con otra firma es una rotura de verificación. Los anclajes usan el mismo contenedor.

### Claves de firma { #signing-keys }

Configure `registerwerk.audit.signing.provider`:

| Proveedor | Claves | Uso |
|---|---|---|
| `AWS_KMS` | una clave `ECC_NIST_EDWARDS25519` y una `ML_DSA_65` (`…aws-kms.ed25519-key-id`, `…ml-dsa-key-id`) | producción |
| `GCP_KMS` | una versión de clave `EC_SIGN_ED25519` y una `PQ_SIGN_ML_DSA_65` (`…gcp-kms.key-version`, `…ml-dsa-key-version`) | producción |
| `ENV_VAR` | ambas derivadas de `…signing.seed` | solo desarrollo y pruebas; no admitido en modo de producción |

Azure Key Vault no ofrece ninguno de los dos algoritmos; una instalación en Azure puede usar claves en AWS o
GCP. La verificación se ejecuta dentro del backend contra las claves públicas, sin llamar al KMS. Consulte
[Criptografía poscuántica](post-quantum.md).

---

## Aplicación de solo inserción (append-only) { #append-only-enforcement }

Un disparador (trigger) de PostgreSQL en `audit_event` genera una excepción ante cualquier `UPDATE` o `DELETE`:

```sql
CREATE TRIGGER audit_event_no_update_delete
BEFORE UPDATE OR DELETE ON audit_event
FOR EACH ROW EXECUTE FUNCTION raise_immutable_exception();
```

Incluso el superusuario de la base de datos no puede modificar registros sin deshabilitar primero este disparador, lo que a su vez requiere un procedimiento de emergencia (break-glass) y genera una entrada de registro `pg_audit`.

---

## Ancla diaria { #daily-anchor }

Cada noche, `AuditAnchorService` firma la punta de la cadena, `H(sequence_no ‖ entry_hash)` con la función
hash de la fila anclada, y la guarda en la tabla inmutable `audit_chain_anchor`. Con
`registerwerk.audit.anchor-sink=s3`, el ancla se escribe además en un bucket S3 con Object Lock, de modo que
un atacante con acceso a la base de datos no puede reescribir el historial de anclas. El verificador
contrasta cada ancla con la cadena, así que se detecta la eliminación de filas posteriores a un ancla.

---

## Renovación de las pruebas { #evidence-renewal }

Las firmas no siguen siendo fiables para siempre: un algoritmo puede romperse, una clave puede filtrarse. Una
renovación de pruebas (al modo de un «evidence record» de RFC 4998) mantiene en pie las pruebas anteriores:

- `AuditEvidenceRenewalService` calcula sobre **todas las anclas, la renovación anterior y la punta de la cadena** un
  árbol de Merkle (disposición RFC 6962, hash según la política `audit-hash`), firma su raíz con la política
  `audit-anchor` (RWS2, con los algoritmos que la política produce *ahora*) y, con una autoridad de sellado de tiempo
  (`registerwerk.docsig.tsa-url`), hace sellar la declaración y la firma (RFC 3161). El registro va a la tabla inmutable
  `audit_evidence_renewal`.
- Se ejecuta desde la comprobación diaria de las 00:25 cuando la última renovación tiene más de
  `registerwerk.audit.evidence-renewal.interval` (`P30D`), y **de inmediato** cuando la política firma las anclas con
  otra suite o calcula los hashes con otro algoritmo que en la última renovación.
  `POST /api/v1/audit/evidence-renewals` (`REGISTRY_ADMIN`) renueva a petición; `GET /api/v1/audit/evidence-renewals`
  enumera las renovaciones con su declaración firmada, firma y sello de tiempo, de modo que un auditor pueda archivarlas
  y comprobar el token con `openssl ts -verify -data <timestampedData> -in <token> -CAfile <tsa-ca>`.
- Solo se renueva una cadena que se verifica, de modo que nunca avala algo que no se sostenía, y requiere un proveedor
  de firma.
- **Verificación.** El árbol de cada renovación se recalcula a partir de las anclas, la fila de la cadena en su punta y
  la renovación anterior; un ancla o una renovación reescritas, o un sello de tiempo sobre otros datos, es una rotura.
  La renovación más reciente cuya propia firma todavía cuenta *sostiene* la cadena hasta su punta: una firma de fila o de
  ancla que verifica pero ya no cuenta (su algoritmo declarado `BROKEN`, su clave marcada como comprometida después de la
  renovación) sigue siendo prueba. Todo lo posterior a esa punta tiene que contar por sí mismo.
- **El orden importa.** Renueve *antes* de declarar roto un algoritmo
  ([guía de actuación](../operator/security/algorithm-break-playbook.md)); una renovación hecha después de filtrarse una
  clave vincula lo que el poseedor de la clave ya haya podido escribir.
- **Límites.** Una renovación vuelve a firmar y a sellar; no vuelve a calcular los hashes de las filas. El hash propio de
  la cadena (SHA-384, SHA-256 para las filas anteriores a la versión híbrida) sigue siendo lo que liga cada fila a la
  punta, así que un hash de cadena debilitado exigiría una renovación sobre las propias filas. Las renovaciones no se
  publican en el bucket S3 de anclas; el sello de tiempo es su prueba externa, y la lista es lo que hay que archivar.

## Tipos de eventos { #event-types }

| Tipo de evento | Activador |
|---|---|
| `ASSET_CREATED` / `ASSET_DEPLOYED` / `ASSET_STATUS_CHANGED` | Ciclo de vida del activo |
| `KYC_SUBMITTED` / `KYC_APPROVED` / `KYC_REJECTED` / `KYC_EXPIRED` | Flujo de trabajo KYC |
| `HOLDER_BLOCK_CREATED` / `HOLDER_BLOCK_LIFTED` / `HOLDER_BLOCK_EXPIRY_REVIEW` | Sperrvermerk |
| `SCREENING_RUN_COMPLETED` / `SCREENING_HIT_ACCEPTED` | Filtrado de sanciones |
| `FORCE_TRANSFER` / `FORCE_BURN` / `FORCE_APPROVE` | Operaciones privilegiadas sobre tokens |
| `TOTP_ENROLLED` / `TOTP_RESET` / `DUAL_CONTROL_APPROVED` / `DUAL_CONTROL_BOOTSTRAP_USED` / `APPROVAL_REQUEST_CREATED` / `_APPROVED` / `_CLAIMED` | Autenticación reforzada (step-up) |
| `ADMIN_IMPERSONATION_STARTED` / `ADMIN_IMPERSONATION_HANDOFF_EXCHANGED` / `ADMIN_IMPERSONATION_ENDED` | Suplantación de administrador |
| `ICT_INCIDENT_CREATED` / `ICT_INCIDENT_RESOLVED` | Incidentes DORA |
| `REGREPORT_SUBMITTED` | Archivo MiFIR / DAC8 |
| `NATURAL_PERSON_REDACTED` | Borrado de GDPR |
| `AUDIT_ANCHOR` | Ancla hash diaria |

---

## Gestión de particiones { #partition-management }

`audit_event` está particionada por rango por `occurred_at` (particiones mensuales):

- Partición activa: `audit_event_YYYY_MM` para el mes actual
- Un trabajo `@Scheduled(cron = "0 0 1 1 * *")` crea los próximos 6 meses de particiones antes de tiempo
- `audit_event_default` detecta cualquier evento que quede fuera de una partición definida (nunca debería ocurrir si el trabajo se ejecuta correctamente)

!!! warning "Caducidad de la partición"
    El esquema inicial se envía con particiones durante 3 meses. El trabajo de creación de partición programada debe ejecutarse antes de que caduque la última partición, o los eventos caerán en `audit_event_default` (lo que desencadena un incidente DORA `MEDIUM` automáticamente).

---

## Verificando la cadena de auditoría { #verifying-the-audit-chain }

```
GET  /api/v1/audit/chain/status    # último resultado registrado (tarea nocturna o ejecución previa)
POST /api/v1/audit/chain/verify    # ejecutar ahora una verificación completa
```

Ambos exigen `REGISTRY_ADMIN` o `AUDIT`. La respuesta:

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

Si `valid` es `false` (`status` `BROKEN`), `firstBrokenSequenceNo` es el `sequence_no` de la primera entrada donde se rompe la cadena y `reason` indica el motivo. El veredicto se persiste y alimenta el indicador de salud, el indicador `registerwerk_audit_chain_valid` (`1` válida, `0` rota, `-1` ninguna ejecución registrada) y las alertas `AuditChainBroken`, `AuditChainUnverified` y `AuditChainVerificationStale`.

### Reconocer un veredicto BROKEN

Un veredicto roto mantiene `/actuator/health` en **DOWN** (la readiness no se ve afectada) hasta que se cumplan **ambas** condiciones: una ejecución **posterior** es válida, **y** la ejecución rota ha sido reconocida:

```
POST /api/v1/audit/verification/{verificationId}/ack?note=<texto libre>
```

El reconocimiento es exclusivo de `REGISTRY_ADMIN` y exige autenticación reforzada **y un segundo aprobador** (motivo `AUDIT_CHAIN_VERIFICATION_ACK`); la página del registro de auditoría del portal del operador tiene un botón para ello. Solo se puede reconocer una verificación rota, y una sola vez. Tras una restauración desde una copia de seguridad, ejecute `POST /api/v1/audit/chain/verify`, investigue cualquier resultado BROKEN y reconózcalo para que el indicador de salud pueda volver a UP.

---

## Modelo de integridad (canonicalización, anclas, reintento) { #integrity-model }

- **Versión canónica.** Cada fila lleva `canon_version` (véase la tabla anterior). A partir de la versión 2, el sobre abarca `eventType`, sujeto, payload, **id del actor, rol del actor, hora del evento (`occurred_at`, microsegundos desde la época), id de correlación y el enlace de corrección**, así que modificar cualquiera de ellos rompe la cadena. Una versión desconocida hace fallar la verificación.
- **Forma del contenido.** Se almacena exactamente lo que se ha resumido con el hash: los records pasan a ser objetos y **los decimales se guardan como cadenas** (`"1500.000000000000000000"`), de modo que cada dígito sobrevive a la columna `jsonb` y a cualquier analizador. Los números enteros siguen siendo números.
- **Hora del evento.** `occurred_at` se captura de forma síncrona al publicar el evento, no al escribirlo de forma asíncrona; `recorded_at` es la hora de inserción. Las acciones que un operador realiza en nombre de un cliente (suplantación) se registran con el rol `REGISTRY_ADMIN_IMPERSONATING` y un objeto `_imp` con hash (sesión, operador, entidad, modo).
- **La verificación** detecta: una primera fila que no es el origen de la cadena (cabecera truncada, partición eliminada), una última fila distinta de `audit_chain_tip`, filas eliminadas tras un ancla diaria firmada (`audit_chain_anchor`, publicada opcionalmente mediante un `AuditAnchorSink` externo) y una `entry_sig` ausente a partir del umbral de firma (primer número de secuencia firmado, de escritura única). Activar la firma más tarde no firma retroactivamente las filas anteriores.
- **Exportación probatoria.** `/audit/events/export[/signed]` está ordenada por `sequence_no` y comienza con un bloque `# key=value` (`firstSeq`, `lastSeq`, `rowCount`, `truncated`, `nextAfterSeq`, `tipSeq`, `tipEntryHash`); las filas incluyen `prevHash` y `entryHash`. La variante firmada contiene como máximo 10.000 filas (`X-Export-Truncated`); use `afterSeq` para continuar. Su firma se describe más abajo.
- **Las escrituras fallidas** se reintentan cada minuto (publicaciones de más de dos minutos) y, tras `registerwerk.audit.max-attempts` (20) intentos, se mueven a `audit_event_dead_letter`. Configure alertas sobre `registerwerk_audit_oldest_incomplete_seconds` y `registerwerk_audit_dead_letter_count`.
- **Propiedad de la tabla.** `REVOKE UPDATE, DELETE, TRUNCATE` y los disparadores WORM no vinculan al propietario de la tabla, por lo que el login de ejecución no debe ser propietario de `audit_event`. Use logins separados: el migrador/propietario (`DB_USER`, pasado a Flyway como `SPRING_FLYWAY_USER`) y el login de ejecución `registerwerk_app` (`DB_APP_USER`), que no tiene UPDATE, DELETE ni TRUNCATE sobre las tablas de auditoría ni CREATE sobre el esquema. En modo producción la comprobación de arranque falla cuando el login de ejecución es propietario de la tabla o aún tiene esos privilegios, o cuando ambos logins coinciden; `registerwerk.audit.allow-owner-runtime-role=true` es un reconocimiento explícito del riesgo transitorio solo para el caso del propietario. El modo producción también exige un proveedor de clave de firma.
- **Ancla externa.** Las anclas diarias pueden publicarse en un bucket S3 con Object Lock (`registerwerk.audit.anchor-sink=s3`, `none` por defecto), de modo que un atacante con acceso a la base de datos no pueda reescribir el historial de anclas; las publicaciones fallidas se reintentan cada hora y se cuentan (`registerwerk_audit_anchor_sink_failures_total`).

### Exportaciones firmadas y cómo verificarlas { #signed-exports-and-how-to-verify-them }

Una exportación firmada (`exportFormat=registerwerk-audit-export/4`) termina con un bloque final:

```
# digest-sha384=<SHA-384 of every byte before this line>
# signature-rws2=<base64>
```

La firma es un contenedor `RWS2` sobre el digest, hecho para el propósito `audit-export`: por defecto una parte Ed25519 y una ML-DSA-65, cada una con el identificador de la clave que la generó; todas deben verificarse. El digest y los identificadores de clave (`X-Export-Signature-Keys`) se repiten en cabeceras de respuesta; la firma en sí es demasiado grande para una cabecera. Verifíquela sin conexión con Node 24 o posterior y la lista de claves obtenida de forma independiente con `GET /api/v1/public/crypto/keys`:

```bash
node scripts/verify-audit-export.mjs audit-export-signed.csv keys.json
# treat an algorithm as broken, whatever the key states say
node scripts/verify-audit-export.mjs audit-export-signed.csv keys.json --broken ed25519
# older exports: format 3 with GET /api/v1/audit/signing-key, format 2 with the header value
node scripts/verify-audit-export.mjs old-export.csv signing-key.json --ed25519-signature <hex>
```

El resultado es `VERIFIED`; `VERIFIED (degraded)` cuando una parte ya no cuenta (su clave se marcó como comprometida o usted pasa `--broken`) pero las demás sostienen la confianza; o un fallo con código de salida 1: `NOT_EVIDENCE` (todas las partes verifican pero quedan pocas que cuenten; `--min-pq` fija cuántas resistentes a lo cuántico exige, por defecto 1) o `INVALID`. Las exportaciones de formato 3 y 2 siguen verificándose; el bloque final de una exportación de formato 4 no puede cambiarse por el antiguo, porque la línea de formato forma parte del contenido firmado.
