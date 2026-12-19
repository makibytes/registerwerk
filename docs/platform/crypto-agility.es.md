---
title: Criptoagilidad
description: Cómo Registerwerk elige los algoritmos criptográficos por política, firma con varios a la vez, rota claves sin invalidar pruebas antiguas y desactiva un algoritmo.
---

# Criptoagilidad { #crypto-agility }

!!! note "Traducción hecha por IA"
    Una IA tradujo esta página del inglés y ninguna persona la ha revisado. La referencia es la
    [versión en inglés](crypto-agility.md).

Registerwerk no fija sus algoritmos en el código. El módulo `crypto` toma la decisión: quien llama nombra un
**propósito** (una fila de auditoría, un token de sesión, un secreto en reposo) y el módulo devuelve el algoritmo que la
política del operador nombra para él. Todo lo que produce dice qué algoritmo y qué clave lo hicieron, de modo que cambiar
la política nunca deja inservibles los datos ya existentes. La [criptografía poscuántica](post-quantum.md) describe qué
resiste hoy a la computación cuántica; esta página describe el mecanismo que permite cambiar la elección.

!!! warning "Estado"
    La **pista de auditoría**, los **tokens** de Registerwerk, los **secretos en reposo**, los **PDF del registro**, las
    firmas de **Travel Rule** y los resúmenes de búsqueda almacenados pasan por el módulo. Los **monederos del
    operador** tienen roles y claves por cadena; solo la
    [cuenta inteligente del registro](../operator/security/registry-smart-account.md) firma con dos de ellas. Las firmas
    de webhooks también pasan por el módulo, con HMAC-SHA-256 fijado por su esquema `v1`. Los resúmenes de contenido
    almacenados todavía no llevan marcado su algoritmo. Para un uso que no se ha trasladado, cambiar un valor de la política no hace nada
    ([lo que esto no hace](#what-this-does-not-do)).

## Cómo encaja todo { #how-it-fits-together }

| Parte | Qué hace | Dónde |
|---|---|---|
| Registro de algoritmos y política | Identificadores, estados, qué produce y acepta cada propósito | `crypto/api`, `registerwerk.crypto.*` |
| Firmante, verificador, cifrado de sobre, resúmenes, MAC | La única forma de crear una primitiva criptográfica | `crypto/api`, `crypto/internal` |
| Registro de claves | Claves públicas, su estado y una referencia a la clave privada | tabla `crypto_key` |
| Fuentes de claves | Abren una clave privada: semilla del entorno, token PKCS#11, AWS KMS, Cloud KMS | `crypto/internal`, `audit/internal` |
| Compuerta de firma | Rechaza firmas en la cadena de un algoritmo `BROKEN` | `crypto`, `wallet` |
| Capacidades de las cadenas | Qué puede verificar cada cadena | módulo `chain` |

## Algoritmos, estados y el interruptor de emergencia { #algorithms-states-and-the-emergency-switch }

Cada algoritmo que Registerwerk puede nombrar tiene un identificador estable (`ml-dsa-65`, `ed25519`, `sha384`,
`hmac-sha512`, ...) y un estado. La lista completa con los valores por defecto se genera:
[inventario criptográfico](../compliance/crypto-inventory.md).

| Estado | Significado |
|---|---|
| `RECOMMENDED` | Preferido para datos nuevos |
| `ACCEPTED` | Sólido y en uso |
| `DEPRECATED` | Todavía se verifica; cada uso se cuenta y se registra |
| `BROKEN` | Nunca se produce, y una firma suya por sí sola nunca cuenta como prueba |

```properties
# The emergency switch: ECC-256 is no longer trusted.
registerwerk.crypto.algorithm-states.ed25519=BROKEN
registerwerk.crypto.algorithm-states.ecdsa-secp256k1=BROKEN
```

Declarar un algoritmo `BROKEN` no borra nada. Los artefactos nuevos ya no se hacen con él, una política que todavía
fuera a producir con él se rechaza al arrancar, y la verificación deja de contarlo (véase más abajo). Algunos algoritmos
se nombran solo porque una cadena los impone (`ecdsa-secp256k1`, `stark-ecdsa`, `falcon-512`); el backend no los
implementa en proceso, pero la política y las tablas de capacidades deben poder nombrarlos.

### Qué hace BROKEN en la cadena { #what-broken-does-on-chain }

Un monedero no puede elegir su algoritmo: una cuenta EVM firma con secp256k1, una cuenta de Solana con Ed25519. Por eso
cada firma que hace un monedero del operador pasa por una compuerta. Mientras su algoritmo sea `BROKEN`, la compuerta la
rechaza y la petición recibe HTTP 409 con el motivo; las direcciones, los saldos y las lecturas siguen funcionando.
Canton no se ve afectado: el participante guarda esas claves y firma.

Hay cosas que aún deben firmarse mientras se desconfía de un algoritmo, sobre todo pausar y congelar tokens. Para eso
existe una **ventana de emergencia** (break-glass): `POST /api/v1/admin/crypto/algorithm-overrides` (`REGISTRY_ADMIN` o
`COMPLIANCE_OFFICER`, step-up y un segundo aprobador) con el algoritmo, un motivo y una duración de como mucho
`registerwerk.crypto.break-glass.max-minutes` (por defecto 1440; `default-minutes` es 60). Mientras está abierta, las
firmas de ese algoritmo vuelven a pasar, todas, cada una contada y registrada. Puede haber una ventana abierta por
algoritmo; se cierra sola o con `DELETE .../algorithm-overrides/{id}`. Abrirla y cerrarla son eventos de auditoría.

`GET /api/v1/crypto/status` (cualquier usuario con sesión) dice si hay algo declarado roto; el personal ve además las
cadenas afectadas y las ventanas abiertas. Ambos portales muestran un aviso a partir de ello. Las métricas
`registerwerk_crypto_algorithm_broken`, `registerwerk_crypto_override_active`, `registerwerk_crypto_blocked_total` y
`registerwerk_crypto_override_use_total` sustentan las alertas de `monitoring/alerts/crypto.yml`.

Mientras un esquema de firma de los titulares sea BROKEN, cada movimiento en sus cadenas que el registro no haya enviado
abre un [caso de divergencia](../operator/customers/key-migration.md#divergence-cases), y los titulares cuyas claves ya
no son de fiar se trasladan a monederos nuevos mediante una
[migración de clave](../operator/customers/key-migration.md).

## Capacidades de las cadenas { #chain-capabilities }

Qué modelos de cuenta y esquemas de firma puede usar una cadena son datos, no código. El registro de capacidades
contiene, por cadena, pares de modelo de cuenta y algoritmo con un estado:

| Estado | Significado |
|---|---|
| `ACTIVE` | El backend tiene un adaptador y el operador lo permite. Solo un monedero así puede ser el predeterminado de la cadena |
| `PLANNED` | Previsto: se muestra para que los operadores vean lo que viene |
| `POSSIBLE` | Concebible cuando la cadena lo admita |
| `DISABLED` | Desactivado por el operador |

Cada cadena recibe, al arrancar y al añadirse, los pares que se sabe que tiene su tipo. Son `ACTIVE` la cuenta que ya
tiene (una EOA con secp256k1 en las cadenas EVM, la cuenta nativa en las demás) y, en las cadenas EVM,
`SMART_ACCOUNT_4337` con `slh-dsa-sha2-128s`, la
[cuenta inteligente del registro](../operator/security/registry-smart-account.md). Los demás pares poscuánticos están en
`PLANNED` o `POSSIBLE` y no pueden ponerse en `ACTIVE`, porque ningún adaptador firma con ellos.
`GET /api/v1/admin/chain-capabilities` los enumera con el estado del algoritmo según la política;
`PUT /api/v1/admin/chain-capabilities/{id}` (`REGISTRY_ADMIN`, step-up) cambia el estado, la nota y, para una cuenta de
Starknet, el class hash. Ese class hash sustituye a `registerwerk.chains.starknet.account-class-hash` al desplegar la
cuenta de la cadena; la dirección de un monedero se sigue derivando del ajuste común del despliegue cuando se crea el
monedero, y una discrepancia se rechaza en el despliegue.

## Propósitos y política { #purposes-and-policy }

Un propósito tiene una suite **de producción** (`produce`) y una lista de suites **aceptadas** (`accept`). Una suite se
escribe `a+b`: los algoritmos que juntos protegen un artefacto. En las firmas, cada algoritmo de la suite firma y todos
deben verificar; en un resumen, MAC o cifrado, una suite tiene exactamente uno.

Un propósito solo puede producir con un algoritmo para el que tiene una clave activa. Para la pista de auditoría, el
proveedor de firma configurado aporta Ed25519 y ML-DSA-65; cualquier otro algoritmo necesita una clave en un token o KMS
registrada y activada **antes** (véase [claves](#keys)), con el ajuste anterior todavía en vigor. El backend se niega a
arrancar cuando un ajuste `produce` de un propósito de auditoría nombra un algoritmo que nunca tuvo una clave activa,
porque no se podría registrar nada.

```properties
# New audit rows get two post-quantum signatures; rows signed under the old pair keep verifying.
# Needs an activated slh-dsa-sha2-128s key for audit-row.
registerwerk.crypto.purposes.audit-row.produce=ml-dsa-65+slh-dsa-sha2-128s
registerwerk.crypto.purposes.audit-row.accept=ml-dsa-65+slh-dsa-sha2-128s,ed25519+ml-dsa-65
registerwerk.crypto.purposes.audit-row.min-unbroken-pq-legs=1
```

- La suite de producción se acepta siempre. Sin lista `accept`, los valores por defecto siguen aceptados; una lista
  explícita **retira** todas las suites que no incluya.
- `min-unbroken-pq-legs` es el número de partes resistentes a la computación cuántica y no `BROKEN` que necesita una
  firma para contar como prueba.
- Las claves de configuración se comparan sin distinguir mayúsculas, guiones, puntos ni guiones bajos, de modo que cada
  ajuste funciona también como variable de entorno.
- Un error tipográfico detiene el arranque y nombra la propiedad y los valores válidos; nada cae en silencio en un valor
  por defecto.
- El **modo de producción** rechaza una política en la que las pruebas de larga duración (filas de auditoría, anclas,
  exportaciones) no tengan una parte de firma resistente y no rota, y rechaza cualquier política que produzca con un
  algoritmo `BROKEN`. Fuera de producción, los mismos hallazgos se registran. La excepción es `claim-signature`:
  ONCHAINID verifica secp256k1 y nada más, así que declararlo `BROKEN` solo se registra, y la
  [compuerta de firma](#what-broken-does-on-chain) rechaza en su lugar los claims.

Los valores por defecto reproducen lo que hacía el código antes de existir el módulo, así que introducirlo no cambia
nada por sí solo.

## Firmas compuestas { #composite-signatures }

Las firmas simples y compuestas usan el mismo contenedor, `RWS2`:

```text
"RWS2" | purpose | n | n x ( algorithm code | key id | signature )
```

Cada parte firma los datos precedidos del propósito y de la **lista completa de algoritmos**. En consecuencia:

- una parte recortada de una firma compuesta no verifica como firma independiente;
- una firma hecha para un propósito no verifica para otro;
- un byte cambiado en cualquier parte invalida toda la firma (Y, no O).

La verificación devuelve uno de cuatro resultados:

| Resultado | Cuándo |
|---|---|
| `EVIDENCE` | Todas las partes verifican; ninguna está obsoleta, rota o comprometida |
| `DEGRADED_EVIDENCE` | Todas verifican y quedan suficientes partes sanas, pero alguna está obsoleta, rota o comprometida |
| `NOT_EVIDENCE` | Todas verifican criptográficamente, pero quedan muy pocas partes sanas para apoyarse en ella |
| `INVALID` | Mal formada, propósito erróneo, una suite que la política no acepta, o una parte que no verifica |

Así, con `ed25519+ml-dsa-65` y Ed25519 declarado `BROKEN`, las firmas existentes siguen siendo prueba (degradada) por
ML-DSA; si también se declara roto ML-DSA, dejan de contar.

## Claves { #keys }

Las claves públicas, su estado y dónde vive la clave privada se guardan en `crypto_key`. Una firma nombra su clave, así
que una clave puede sustituirse sin invalidar lo que firmó.

| Estado | Firma | Verifica | Cuenta como prueba |
|---|---|---|---|
| `PENDING` | no (solo sus propias pruebas: el desafío de activación y una solicitud de certificado) | no | - |
| `ACTIVE` | sí (una por propósito y algoritmo) | sí | sí |
| `VERIFY_ONLY` | no | sí | sí |
| `COMPROMISED` | no | sí | **no** |

- **Registrar** (`POST /api/v1/admin/crypto/keys`): anota la clave pública (SubjectPublicKeyInfo en base64) y una
  referencia a la clave privada. Solo se almacenan referencias, nunca material de claves.
- **Activar** (`POST /api/v1/admin/crypto/keys/{kid}/activate`, step-up y un segundo aprobador): antes de que una clave
  pase a activa, se abre su mitad privada y firma un desafío aleatorio que la clave pública registrada debe verificar,
  así que una clave inaccesible, o que no es la que dice ser, nunca llega a estar activa. La clave activa anterior pasa a
  `VERIFY_ONLY`.
- **Marcar como comprometida** (`POST /api/v1/admin/crypto/keys/{kid}/compromise`, step-up y un segundo aprobador,
  motivo obligatorio): la clave deja de firmar y sus firmas dejan de contar. Si era la activa, **nada firma para ese
  propósito y algoritmo hasta que se active otra clave**. Falla en cerrado a propósito. La petición puede nombrar un
  `replacementKid` (una clave `PENDING` del mismo propósito y algoritmo), que se activa en el mismo paso. Para la clave
  de las filas de auditoría es obligatorio: el registro del compromiso es en sí una fila de auditoría y necesita una
  clave con la que firmarse.
- **Certificado** (`POST /api/v1/admin/crypto/keys/{kid}/csr`, step-up; después `POST .../{kid}/certificate`, step-up y
  un segundo aprobador): una clave cuyas firmas nombran un certificado X.509 (los PDF del registro) recibe una solicitud
  de certificado firmada en su custodia, y la cadena que emite la CA se adjunta tras comprobaciones (nombra esta clave,
  cada certificado está emitido por el siguiente, vigente ahora). Un certificado renovado sustituye al antiguo; el
  certificado no forma parte de la identidad de la clave. Véase
  [documentos del registro firmados](../operator/security/document-signing.md).
- Las filas nunca se borran y la identidad de una clave no puede cambiar: un disparador de base de datos lo rechaza, y el
  usuario de base de datos de la aplicación no tiene `DELETE` sobre la tabla. Cada paso es un evento de auditoría que
  nombra al segundo aprobador.
- `GET /api/v1/public/crypto/keys` enumera las claves públicas con su estado, para que un auditor pueda comprobar las
  pruebas sin fiarse de un volcado de la base de datos. `GET /api/v1/admin/crypto/policy` muestra la política efectiva.
- La verificación usa en proceso la clave pública almacenada, así que una caída del KMS o del HSM nunca impide comprobar
  las pruebas. Las búsquedas de claves se guardan en caché 30 segundos: en otro nodo, una clave marcada como
  comprometida puede seguir firmando hasta ese tiempo.

La mitad privada la abre una *fuente de claves* que un módulo aporta para un tipo de custodia. Los proveedores de firma
de auditoría (semilla del entorno, AWS KMS, GCP KMS) son fuentes de claves, y también lo es un **token PKCS#11 3.2**
(proveedor `PKCS11`): ML-DSA-44/65/87, SLH-DSA-SHA2-128s/192s/256s, Ed25519 y ECDSA P-256/P-384, para cualquier
propósito de firma. Una clave puede generarse dentro del token (`POST /api/v1/admin/crypto/keys/generate`, step-up) y
queda registrada como `PENDING`; véase
[claves poscuánticas en un token PKCS#11](../operator/security/pkcs11-signing-keys.md). Las claves en **AWS KMS y
Cloud KMS** (proveedores `AWS_KMS`, `GCP_KMS`: ML-DSA, SLH-DSA-SHA2-128s en Cloud KMS, Ed25519, ECDSA) sirven también
para cualquier propósito; se crean con código de infraestructura y se registran por referencia, leyendo el backend la
clave pública del KMS; véase [claves poscuánticas en un KMS de nube](../operator/security/kms-signing-keys.md).

## Rotación de claves y secretos { #rotating-keys-and-secrets }

| Qué | Cómo | Qué ocurre con lo antiguo |
|---|---|---|
| Clave de firma de auditoría | Registrar la nueva clave y activarla (step-up y un segundo aprobador) | Queda `VERIFY_ONLY`; las filas antiguas siguen verificando |
| Certificado de firma de documentos | Solicitud de certificado y subida de la cadena emitida ([documentos firmados](../operator/security/document-signing.md)) | Los documentos firmados conservan su certificado |
| Secreto de tokens (HS512) | Nuevo `JWT_DEV_SECRET`, el antiguo en `JWT_PREVIOUS_SECRETS` ([procedimiento](../operator/security/token-key-rotation.md)) | Verifica hasta que se elimine |
| Clave de cifrado de claves (KEK) | [Tarea de reenvoltorio](../operator/security/kek-rotation.md) | Los secretos pasan a la nueva versión |
| Clave de un monedero del operador | Nuevo monedero y traslado de los roles predeterminados ([claves y roles](../operator/security/wallet-keys-and-roles.md)) | Conserva los roles de contrato hasta que se traspasen |
| Claves o verificador de la cuenta inteligente del registro | La rotación de la cuenta, o su [clave de recuperación](../operator/security/registry-smart-account.md#recovery) | Se retiran de la cuenta; la dirección permanece |
| Clave de un par de Travel Rule | Sustituirla; ambas se aceptan durante un solapamiento ([Travel Rule](../compliance/travel-rule.md)) | Caduca tras el solapamiento |
| Monedero de un titular | [Migración de clave](../operator/customers/key-migration.md) | Congelado, fuera de la lista blanca |

Cuando es el propio algoritmo lo que está en duda, empiece por la
[guía de actuación](../operator/security/algorithm-break-playbook.md).

## La pista de auditoría en el módulo { #the-audit-trail-on-the-module }

- **Firmas.** Las filas escritas desde `canon_version` 4 llevan una firma RWS2: una parte por algoritmo, y cada una
  nombra la clave que la hizo. El hash de cadena es la misma cadena SHA-384 que en la versión 3; solo difiere el
  contenedor de la firma. Las anclas también son RWS2. Las filas de versión 3 siguen verificando, y ambas pueden
  intercalarse en una cadena.
- **Rotación en mitad de la cadena.** Una clave nueva hace filas nuevas; la antigua pasa a `VERIFY_ONLY` y las filas
  antiguas siguen verificando contra ella, localizada por su identificador. Las filas escritas antes de este cambio no
  tienen identificador: se comprueban contra todas las claves registradas de ese algoritmo que no estén comprometidas,
  así que una rotación posterior a la actualización no las rompe.
- **Arranque.** Se registran las claves públicas del proveedor configurado. La primera clave de un propósito y algoritmo
  pasa a activa sin ceremonia. Una clave *distinta* (por ejemplo, otro identificador de clave KMS) se registra como
  `PENDING` y así queda hasta activarse con step-up y un segundo aprobador; hasta entonces la firma falla en cerrado, y
  el registro de log nombra la clave que hay que activar. El proveedor de desarrollo derivado de la semilla es la
  excepción, porque sus claves cambian en cada arranque.
- **Degradación de formato.** Una fila de `canon_version` 4 cuya firma no es RWS2 es una rotura, así que una firma
  recortada o reetiquetada no puede pasar por un formato anterior.
- **Prueba.** Una parte hecha con una clave marcada como comprometida, o con un algoritmo `BROKEN`, sigue verificando
  pero no cuenta (también en los formatos antiguos: una firma solo Ed25519 o RWH1 cuyos algoritmos sean todos `BROKEN`
  no cuenta). Una fila necesita al menos una parte que cuente y, con la política por defecto, una parte resistente que
  cuente: una clave Ed25519 comprometida degrada las filas que firmó, y comprometer además la clave ML-DSA hace que las
  filas firmadas solo por estas dos dejen de contar como prueba.
- **Límites.** Una clave sustituida *antes* de este cambio no puede recuperarse de la base de datos; las filas firmadas
  con ella solo siguen verificando mientras su clave pública esté registrada, así que, al actualizar un despliegue que
  haya rotado claves de proveedor, registre las claves retiradas como `VERIFY_ONLY`. Una clave comprometida hace fallar
  todas las filas heredadas que firmó sin identificador de clave, porque no se distinguen de las firmadas por una clave
  aún de confianza.
- **Renovación de las pruebas.** Una renovación periódica firma un árbol de hashes sobre todas las anclas, la renovación
  anterior y la punta de la cadena con los algoritmos que la política produce ahora, con sello de tiempo de la TSA, y se
  ejecuta de inmediato cuando cambia la política de anclas o de hash. Las firmas que verifican pero ya no cuentan siguen
  siendo prueba cuando las cubre una renovación hecha antes; véase
  [renovación de las pruebas](audit-log.md#evidence-renewal).
- **Exportaciones.** La exportación firmada (`exportFormat=registerwerk-audit-export/4`) termina con una firma RWS2 con
  el propósito `audit-export`, hecha con la misma política y las mismas claves. `scripts/verify-audit-export.mjs` la
  comprueba fuera de Registerwerk contra `GET /api/v1/public/crypto/keys` y aplica las mismas reglas de prueba
  (`--broken` permite a un auditor tratar un algoritmo como roto antes de que lo haga el operador). Una prueba fija el
  contenedor y el mensaje firmado como vectores de referencia en ambas implementaciones.

## Tokens { #tokens }

Los tokens propios de Registerwerk (HS512) nombran su secreto de firma en una cabecera `kid` y se verifican contra un
llavero: el `JWT_DEV_SECRET` activo más los `JWT_PREVIOUS_SECRETS` que solo verifican, así que el secreto puede
sustituirse sin cerrar la sesión de nadie ([procedimiento](../operator/security/token-key-rotation.md)). El
decodificador de portadores consulta los estados de algoritmo de la política: un token firmado con un algoritmo declarado
`BROKEN` (RS256, ES256, EdDSA, HS512) se rechaza antes de cualquier verificación, que es el interruptor de emergencia del
inicio de sesión. El algoritmo HMAC del token de Chaincache es un ajuste (`CHAINCACHE_JWT_ALGORITHM`).

## Secretos en reposo { #secrets-at-rest }

Los secretos pequeños en columnas de la base de datos (semillas TOTP, claves de webhooks y Travel Rule, enlaces seguros
aún no entregados) se sellan como **sobre**: una clave de datos aleatoria de 256 bits por valor lo cifra con un AEAD, y
la clave de cifrado de claves de la plataforma (un KMS, un HSM o la clave de desarrollo del entorno) envuelve esa clave
de datos. El propósito `secret-at-rest` nombra el AEAD, y el propósito `wallet-keystore` hace lo mismo para los
almacenes de claves de software de los monederos.

```properties
# New secrets use ChaCha20-Poly1305; AES-256-GCM values stay readable (the default accept list keeps them).
registerwerk.crypto.purposes.secret-at-rest.produce=chacha20-poly1305
# Write the earlier format while a node that only reads enc:v1 is still in the fleet; the default is v2.
registerwerk.crypto.envelope-write-format=v2
```

| Formato | Forma almacenada | Qué dice de sí mismo |
|---|---|---|
| `enc:v1:` | `u16 wrappedDekLen \| wrappedDek \| iv \| ciphertext+tag` | nada: se sobrentiende AES-256-GCM |
| `enc:v2:` | `u16 aeadCode \| kekName \| kekVersion \| wrappedDek \| iv \| ciphertext+tag` | el AEAD (código del registro) y el proveedor y la versión de la KEK que envolvió la clave de datos |

- La **AAD** de quien llama (la identidad de la fila: usuario, suscripción, par) se autentica en ambos formatos, así que
  un valor no puede trasladarse a otra fila. El código de cifrado de la cabecera no se autentica por separado: un código
  cambiado hace fallar el descifrado en lugar de cambiar de cifrado.
- **`enc:v1` sigue siendo legible para siempre.** La tarea de reenvoltorio de la KEK
  ([procedimiento](../operator/security/kek-rotation.md)) reescribe un valor `v1` como `v2` cambiando el marco, sin
  descifrar el secreto, y la tarea nocturna lo hace tras una actualización.
- Un valor `v2` que nombra **otro proveedor de KEK** distinto del configurado se notifica como
  `foreign:<provider>:<version>` en el estado de la KEK. No puede abrirse hasta que ese proveedor vuelva a configurarse;
  mover datos entre proveedores no es algo que haga la tarea de reenvoltorio.
- Un cifrado declarado `BROKEN` se rechaza para valores **nuevos**, pero los antiguos siguen legibles para poder
  recifrarlos; una lista `accept` que omita un cifrado deja ilegibles sus valores, así que recifre antes.
- Los **almacenes de claves** de software usan su propio formato de archivo, versión 3: se registran el AEAD, el
  proveedor y la versión de la KEK, y se autentican el tipo y la ruta del almacén, de modo que un archivo no puede
  copiarse a otro monedero ni reetiquetarse de `raw` a `evm`. Los archivos de versión 2 (sin AAD) se siguen leyendo y la
  tarea de reenvoltorio los reescribe como versión 3, el único lugar donde una clave de monedero se descifra y vuelve a
  sellarse.
- El identificador de clave guardado junto a un secreto (`app_user.totp_secret_kid`, `travel_rule_peer.key_kid`) es ahora
  el identificador real del proveedor (`AWS_KMS:<key id>`, `ENV_VAR_KEK:v2`), no solo su nombre.
- La KEK del relayer de Zama sigue el mismo esquema: HKDF-SHA-384 a partir de la clave maestra y una cabecera `RWK2` con
  el código de cifrado, que es además la AAD. Un valor en el formato anterior del relayer se sigue leyendo y un aviso
  pide envolverlo de nuevo (`npm run wrap-operator-key`).

## Autenticación de mensajes { #message-authentication }

El buzón de Travel Rule nombra el esquema de cada firma: `v1=<hex>` es HMAC-SHA-256 (un valor hexadecimal solo se lee
como `v1`), y cualquier otro MAC que acepte el propósito `travel-rule-mac` se escribe con su identificador de algoritmo
(`hmac-sha384=<hex>`). Un par puede enviar varias entradas mientras cambia, un esquema desconocido se ignora y un
algoritmo declarado `BROKEN` nunca verifica. Sustituir la clave de un par mantiene válida la antigua durante un
solapamiento (24 horas por defecto, `registerwerk.travel-rule.key-rotation-overlap-seconds`), así que ninguna parte tiene
que cambiar en el mismo instante; véase la [página de Travel Rule](../compliance/travel-rule.md). Los webhooks ya
funcionan así (entradas `v1=`, una por secreto válido, durante un solapamiento de secretos); su código de firma todavía
llama a HMAC por su cuenta.

## Contraseñas y segundo factor { #passwords-and-the-second-factor }

Los **hashes de contraseña** nombran su esquema: `{bcrypt}$2a$…` o `{argon2}$argon2id$…`.
`registerwerk.auth.password-hash` (`REGISTERWERK_AUTH_PASSWORD_HASH`, por defecto `bcrypt`) decide en qué se escriben los
hashes nuevos; todos los esquemas siguen siendo legibles, y un hash sin prefijo es el hash bcrypt que guardaba la columna
antes de que los esquemas tuvieran nombre. En un inicio de sesión correcto, una cuenta cuyo hash no esté en el esquema
actual vuelve a calcularse a partir de la contraseña recién presentada, con comparación y sustitución para no
sobrescribir un cambio de contraseña simultáneo; si eso falla, el inicio de sesión no falla. Argon2 usa 16 MiB por hash
(valores por defecto v5.8 de Spring Security), así que dimensione la limitación de accesos y el heap antes de cambiar.
Una cuenta que no vuelva a iniciar sesión conserva su hash antiguo, tan fuerte como era.

Los **códigos del autenticador** (TOTP) pasan por el servicio MAC con el propósito `totp`, y cada alta registra el HMAC
con el que se creó (`app_user.totp_algorithm`; vacío significa SHA-1, como en todas las altas anteriores a la columna).
Las altas nuevas usan el algoritmo `produce` de la política y lo ponen en la URI `otpauth://`, así que cambiar la
política no rompe las aplicaciones de autenticación ya configuradas. Solo `hmac-sha1`, `hmac-sha256` y `hmac-sha512`
tienen nombre en esas aplicaciones. El valor por defecto sigue siendo SHA-1: Google Authenticator ignora `algorithm=` y
calcula siempre SHA-1, así que un alta hecha con otro hash nunca podrá verificarse allí. Súbalo solo para un parque de
aplicaciones que sepa que respeta el parámetro. Un alta cuyo algoritmo la política ya no acepte se rechaza con la
indicación de restablecerla; restablecer borra el algoritmo.

Un código TOTP es un hash con clave, así que un esquema ECC o RSA roto no le afecta. Lo que no puede cubrir es un token
de Entra falsificado: el step-up de clientes en modo Entra es el contexto de Conditional Access, y la única vía de
step-up orientada a clientes es la rotación del secreto de webhooks. La alternativa es `ENTRA_ENABLED=false` (véase la
[guía de actuación](../operator/security/algorithm-break-playbook.md)), que requiere credenciales locales para las
cuentas que deban seguir funcionando.

## Resúmenes { #digests }

Existen dos clases de resumen, separadas a propósito.

- **Resúmenes fijos** (`crypto.api.Hashes`): la clave con la que se busca un token con hash (tokens de acciones de
  usuario, de alta y de traspaso de suplantación), huellas de idempotencia, hashes de deduplicación de cribado y eventos,
  el hash del cuerpo dentro de una firma de par de Travel Rule, el SHA-384 de una exportación de auditoría firmada, el
  resumen de vinculación de una aprobación de doble control. Su algoritmo forma parte de una fila almacenada, del
  formato en el cable de un par o de una aprobación de 15 minutos, así que no sigue la política; cambiarlo implica migrar
  esas filas o pares.
- **Resúmenes según política** (`DigestService`, propósito `content-digest`): un resumen que es prueba sobre un contenido
  se escribe como `ContentDigest` etiquetado (`sha256:ab12...`, `sha384:...`); una cadena hexadecimal sola de 64
  caracteres se lee como SHA-256.

Los resúmenes de contenido almacenados de documentos, fichas de condiciones, extractos del registro, traspasos
registrales, resúmenes de pagos, condiciones de repo y atestaciones de medios de pago siguen siendo SHA-256 sin etiqueta
y pasan por `Hashes`. Etiquetarlos es una migración de datos (una docena de columnas miden 64 o 66 caracteres, el hash de
la ficha de condiciones puede leerse de una referencia de documento en la cadena, el portal del operador devuelve el
resumen de pago para confirmar una liquidación y el portal de clientes muestra el hash de las condiciones de repo), por
lo que figura abajo como trabajo pendiente y no se ha hecho en silencio.

## Monederos del operador: claves y roles { #operator-wallets-keys-and-roles }

La autoridad en la cadena era antes una clave por cadena: la misma dirección desplegaba los contratos, poseía los tokens,
actuaba como su agente, firmaba claims de ONCHAINID y operaba los registros del ecosistema. Una clave falsificada era
por tanto una falsificación de todo en esa cadena. El módulo de monederos separa ahora tres cosas (detalles y API en
[claves y roles de monederos](../operator/security/wallet-keys-and-roles.md)):

- **Roles.** Una cadena tiene un monedero predeterminado por rol (`DEPLOYER`, `TOKEN_ADMIN`, `TOKEN_AGENT`,
  `CLAIM_ISSUER`, `ECOSYSTEM_OPERATOR`, `PAYMASTER_VOUCHER`, `GAS_PAYER`), y cada llamada de firma pide el rol que
  necesita. Un rol que nadie tiene falla en cerrado en vez de tomar prestada la clave de otro. Los roles de claims,
  ecosistema y vales pueden pasarse hoy a otros monederos; desplegador, propietario y agente se mueven juntos porque los
  contratos desplegados los vinculan a una sola dirección del registro.
- **Claves.** Un monedero tiene una lista de claves, cada una con un identificador de algoritmo del registro, su custodia
  y un estado. La clave principal refleja la custodia del propio monedero; a su lado pueden anotarse claves de
  recuperación y de cofirma (una clave ML-DSA en un KMS, una clave de recuperación en frío), con step-up y un segundo
  aprobador. En cada clave se muestra el estado del algoritmo según la política, así que una clave cuyo algoritmo esté
  `deprecated` o `broken` se ve por monedero.
- **Modelo de cuenta.** `EOA`, `SMART_ACCOUNT_4337` y las cuentas nativas de las demás cadenas. La cuenta inteligente es
  la [cuenta inteligente del registro](../operator/security/registry-smart-account.md): una clave secp256k1 y una SLH-DSA
  deben firmar juntas, y sus claves y su verificador pueden cambiar sin mover un rol. Una
  [clave de recuperación](../operator/security/registry-smart-account.md#recovery) sin conexión puede sustituir una
  clave perdida tras un plazo.

Los servicios firman a través de un firmante opaco (`ChainSigner`): entregan lo que la cadena define como bytes firmados
y reciben la firma, y ningún código fuera del módulo de monederos puede ya leer una clave de Solana, Stellar o Starknet.
Las claves Ed25519 pueden guardarse en un token PKCS#11 o en un KMS de nube (`attach-key`), lo que permite que las claves
de operador de Solana y Stellar salgan de la memoria de la aplicación.

Las claves de recuperación anotadas, y las claves de cofirma de los monederos corrientes, no participan en la firma: eso
necesita que el modelo de cuenta de la cadena las verifique (las claves de recuperación anunciadas por Solana, por
ejemplo), que es trabajo pendiente, más abajo.

## Salvaguarda { #guardrail }

`CryptoPrimitivesArchTest` prohíbe crear `MessageDigest`, `Signature`, `Mac`, `Cipher`, `KeyPairGenerator`,
`KeyFactory`, `KeyGenerator`, `SecretKeyFactory`, `KeyAgreement` o `SecretKeySpec` fuera del módulo `crypto`. Los puntos
de llamada existentes están congelados en `backend/src/test/resources/archunit_store`; la lista solo puede menguar.

También se comprueba en la CI: el [inventario criptográfico](../compliance/crypto-inventory.md) generado y su CBOM
CycloneDX coinciden con el código; un simulacro arranca el backend con Ed25519 declarado `BROKEN` y verifica la pista de
auditoría; el token PKCS#11 y las firmas PDF se ejercitan contra SoftHSM y el validador EU DSS; y una prueba falla si
una conexión saliente deja de ofrecer [intercambio de claves poscuántico](post-quantum.md#connections).

## Lo que esto no hace { #what-this-does-not-do }

- No hace resistentes a la computación cuántica las firmas de las cadenas. Lo que verifica una cadena es decisión suya;
  véase la [guía de actuación ante un algoritmo de firma roto](../operator/security/algorithm-break-playbook.md).
- No modifica ningún artefacto existente. Cada módulo que pasa al módulo crypto mantiene legible su formato antiguo y
  solo lo convierte mediante una tarea explícita (el reenvoltorio de la KEK, una rotación de claves).
- Todavía no etiqueta los resúmenes de contenido almacenados (véase [Resúmenes](#digests)): cambiar hoy `content-digest`
  solo afecta al código que llama a `DigestService`, y ningún hash almacenado de documento o extracto lo hace.
- No da de antemano a las cuentas solo-Entra un segundo factor local: tras pasar al inicio de sesión integrado pueden
  entrar las cuentas de clientes que ya tengan contraseña local (la guía incluye la consulta).
- Salvo la cuenta inteligente del registro, no firma con ninguna clave que no sea la principal de un monedero. Las claves
  de recuperación y de cofirma de los monederos corrientes se anotan, se enumeran y se retiran, y los contratos siguen
  viendo una dirección por rol.
- No saca las claves de Starknet del almacén de claves: ningún HSM o KMS implementa la curva STARK.
- No detiene una firma hecha fuera del backend: un algoritmo `BROKEN` impide firmar al registro, no que la cadena acepte
  una firma falsificada.
- No migra secretos entre proveedores de KEK (por ejemplo, de la clave de desarrollo a un KMS). Elija el proveedor antes
  de que existan secretos reales, o vuelva a crear los secretos después del cambio.
