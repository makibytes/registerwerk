---
title: Criptografía poscuántica
description: Qué resistiría en Registerwerk a un ordenador cuántico o a una rotura de RSA y las curvas elípticas, qué no, y qué hay que configurar.
---

# Criptografía poscuántica { #post-quantum-cryptography }

!!! note "Traducción hecha por IA"
    Una IA tradujo esta página del inglés y ninguna persona la ha revisado. La referencia es la
    [versión en inglés](post-quantum.md).

Un gran ordenador cuántico rompería los esquemas de clave pública que se usan hoy (RSA y curvas elípticas), pero solo
debilitaría los cifrados simétricos y las funciones hash. Una rotura puramente matemática de RSA o de las curvas
elípticas tendría el mismo efecto, quizá sin aviso. De ello se siguen dos riesgos:

- **Capturar ahora, descifrar después.** El tráfico o los datos registrados hoy podrían descifrarse más tarde. Afecta a
  las conexiones y al envoltorio de claves.
- **Falsificar.** Quien rompa un esquema de firma puede firmar como el titular de la clave y producir firmas que
  parezcan antiguas. Importa para la autoridad en la cadena y para las pruebas que deben seguir siendo fiables durante
  años.

!!! warning "La respuesta corta"
    Las pruebas de auditoría, los tokens y los secretos propios de Registerwerk están protegidos con criptografía híbrida
    o simétrica. **Los monederos de los titulares y, salvo que configure la cuenta inteligente del registro, la autoridad
    del operador en la cadena no lo están**: las cadenas verifican firmas de curva elíptica. Los certificados TLS, las
    firmas PDF, el inicio de sesión de clientes y la firma de las versiones publicadas también son clásicos. Esto es un
    inventario de ingeniería, no una certificación.

Cómo cambiar la elección del algoritmo se describe en [Criptoagilidad](crypto-agility.md), la lista generada de
algoritmos en el [inventario criptográfico](../compliance/crypto-inventory.md) y qué hacer cuando un esquema se rompe
en la [guía de actuación](../operator/security/algorithm-break-playbook.md).

## Los datos propios de Registerwerk { #registerwerks-own-data }

| Uso | Algoritmo | Situación |
|---|---|---|
| Firmas de filas, anclas y exportaciones de auditoría | híbrido Ed25519 + ML-DSA-65 (FIPS 204), ambas deben verificar | poscuántico; híbrido para que no baste un fallo en un solo esquema. Puede [añadirse por política](crypto-agility.md#purposes-and-policy) una segunda familia poscuántica (SLH-DSA, FIPS 205) |
| Cadena hash de auditoría, resúmenes de anclas y exportaciones | SHA-384 | resistente a la computación cuántica |
| Dónde están las claves de firma | semilla en el entorno (desarrollo), token PKCS#11 3.2, AWS KMS, Cloud KMS | claves [PKCS#11](../operator/security/pkcs11-signing-keys.md) y [KMS](../operator/security/kms-signing-keys.md) |
| Almacenes de claves de monederos, secretos TOTP, de webhooks y de Travel Rule | sobre AEAD (AES-256-GCM por política) con clave de datos aleatoria | resistente |
| Envoltorio de las claves de datos | claves simétricas de AWS KMS y Cloud KMS; `A256KW` en Azure (requiere Managed HSM); clave de desarrollo con HKDF-SHA-384 | resistente |
| Clave en reposo del relayer de Zama | AEAD con una clave derivada por HKDF-SHA-384 | resistente |
| Tokens de Registerwerk (sesión, step-up, doble control) | HS512 | resistente |
| Autenticación de mensajes de webhooks y Travel Rule | HMAC-SHA-256 | resistente |
| Copias de la base de datos en almacenamiento de objetos | AES-256 en reposo, [según los ajustes](../operator/maintenance/backups.md) | resistente |

## En la cadena { #on-chain }

La cadena decide qué firmas verifica. Un contrato puede decidir por sí mismo; ahí Registerwerk tiene una elección en
las cadenas EVM.

| Firma | Esquema | Tras una rotura de las curvas elípticas |
|---|---|---|
| Transacciones de un monedero de operador corriente (EVM) | secp256k1 | falsificable: todos los roles que tenga la clave |
| Operaciones de la [cuenta inteligente del registro](../operator/security/registry-smart-account.md) | secp256k1 **y** SLH-DSA-SHA2-128s | aguanta mientras aguante SLH-DSA |
| Claims registrados por el `RegistryClaimIssuer` de la cuenta | ninguna por claim, los registra la operación de la cuenta | como la cuenta |
| Claims firmados para un `ClaimIssuer` de ONCHAINID (ERC-3643) | secp256k1 | falsificable |
| Vales de patrocinio de gas | `EwpgPaymaster` acepta cualquier firmante ERC-7913; el backend firma con secp256k1 | falsificable |
| Consentimiento y pruebas de monederos (`OrgRegistry`, manifiestos de dApps, Travel Rule) | ECDSA, o la comprobación propia del contrato del monedero (ERC-1271) | como el monedero |
| Permisos de token (EIP-2612, usados por la mesa de bonos de ejemplo) | ECDSA; el estándar no admite firma de contrato | como la clave del titular |
| Cuenta con passkey (`EwpgPasskeyAccount`, contrato de referencia que el backend no usa) | WebAuthn P-256 y una clave de guardián | falsificable |
| Monederos de los titulares | el esquema de la cadena | falsificable: [traslade al titular](../operator/customers/key-migration.md) |
| Cuentas de Solana y Stellar | Ed25519 (la dirección es la clave pública) | falsificable |
| Cuentas de Starknet | curva STARK | falsificable |
| Canton | las claves del participante | decisión del participante |
| Tokens confidenciales (Zama) | cifrado basado en retículos; los permisos de descifrado son ECDSA | el cifrado aguanta, los permisos no |

!!! warning "La cuenta inteligente tiene límites"
    Su verificador SLH-DSA es un contrato propio de Registerwerk y **ningún tercero lo ha auditado**; cada operación
    cuesta unos 0,8 millones de gas más. La cuenta protege los roles que se le han entregado, no los monederos de los
    titulares, ni los roles que se dejen en la clave antigua, ni los contratos que fijan una dirección al desplegarse.

En el modelo de Registerwerk, el registro, y no la cadena, es la constancia jurídica: las posiciones de una cadena
expuesta pueden bloquearse, corregirse y reemitirse por las vías de corrección de los §§ 24 y 26 eWpG. Que esa
corrección tenga efectos jurídicos depende del operador, del instrumento y de la jurisdicción
([notas sobre la eWpG](../legal/ewpg.md)).

## Conexiones { #connections }

TLS 1.3 con el grupo híbrido `X25519MLKEM768` (X25519 y ML-KEM, FIPS 203) protege el tráfico capturado. Ambos extremos
deben admitirlo.

| Conexión | Situación |
|---|---|
| Del backend a otros servicios por TLS (nodos RPC, KMS, almacenes de claves, SMTP, base de datos) | lo ofrecen primero, sin configuración, Java 25.0.5 y los motores Netty y gRPC de los SDK de nube. Se usa si el otro extremo lo admite. Una prueba falla si una dependencia deja de ofrecerlo |
| Del backend a un servidor SFTP (informes regulatorios) | intercambio de claves SSH híbrido (`sntrup761x25519`, `mlkem768x25519`) ofrecido primero |
| Relayer de Zama y demás servicios Node 26 | lo ofrece primero el propio Node |
| Del navegador a su terminador TLS | el servidor necesita OpenSSL 3.5, BoringSSL o Go 1.24 (o posterior); los navegadores actuales lo ofrecen |
| Kong 3.9.5 (`:8443`) | **no disponible** (OpenSSL 3.2). Termine el TLS público delante de Kong |
| PostgreSQL | **solo si se configura**, véase abajo |
| Entre los contenedores de un stack Compose o de un clúster | HTTP sin cifrar; cifrarlo es una decisión de malla de servicios |

Las imágenes de contenedor de Registerwerk sirven HTTP sin cifrar. El TLS termina en su ingress, balanceador o proxy
inverso, así que ahí es donde el tráfico del navegador obtiene o no el grupo híbrido. Compruebe un punto de acceso con
OpenSSL 3.5 o posterior:

```bash
echo | openssl s_client -connect <host>:443 -groups X25519MLKEM768 -brief
# expected: "Negotiated TLS1.3 group: X25519MLKEM768"
```

Si fija `ssl_ecdh_curve` (nginx) o `ssl-ecdh-curve` (ingress-nginx), ponga `X25519MLKEM768` en primer lugar; una lista
sin él elimina el grupo poscuántico. La imagen del backend se construye a partir de una etiqueta móvil
(`eclipse-temurin:25-jre-alpine`): construya con `--pull` para no reutilizar un Java antiguo en caché.

### PostgreSQL { #postgresql }

PostgreSQL 18 ofrece solo grupos clásicos mientras `ssl_groups` no diga otra cosa.

Para el stack Compose, una capa opcional crea una CA privada, activa TLS con el grupo híbrido primero y hace que el
backend verifique el certificado y el nombre del host:

```bash
docker compose -f docker-compose.yml -f docker-compose.pgtls.yml up --build
```

Con ella, defina `MONITORING_DB_SSLMODE=require` para el stack de monitorización. En otros entornos, configure en el
servidor `ssl_groups=X25519MLKEM768:X25519:prime256v1` (necesita OpenSSL 3.5) y dé al backend
`DB_URL=jdbc:postgresql://<host>:5432/registerwerk?sslmode=verify-full&sslrootcert=<archivo de la CA>`. Para
CloudNativePG, véase `deploy/helm/registerwerk/examples/cnpg-cluster.yaml`. Una base de datos gestionada ofrece lo que
ofrezca su proveedor; con el Cloud SQL Auth Proxy, la conexión más allá del pod es la del proxy.

## Certificados, documentos, inicio de sesión y versiones { #certificates-documents-sign-in-and-releases }

Siguen siendo clásicos hasta que cambie la plataforma que los define.

| Uso | Algoritmo | A qué se espera |
|---|---|---|
| Certificados TLS, mTLS de Travel Rule | RSA o ECDSA | autoridades de certificación públicas y navegadores. Autentican en el momento de la conexión, por lo que una rotura posterior no expone tráfico capturado |
| [Extractos del registro (PDF)](../operator/security/document-signing.md) | ECDSA P-384 por defecto, PAdES hasta B-LTA | que los lectores de PDF y eIDAS acepten ML-DSA. Un extracto puede [comprobarse contra el registro](../operator/security/document-signing.md#checking-a-statement-against-the-register) |
| Inicio de sesión de clientes | RS256 | Microsoft Entra ID o su proveedor de identidad. `ENTRA_ENABLED=false` vuelve al inicio de sesión integrado |
| Códigos del autenticador (TOTP) | HMAC | no afectado: un hash con clave |
| Tokens de la API de Chaincache | HMAC | no afectado |
| Imágenes, SBOM y charts de Helm de una versión | cosign sin claves: certificados y firmas de registro **ECDSA P-256** de Sigstore | que Sigstore adopte firmas poscuánticas. Hasta entonces, anote los resúmenes de lo desplegado |

## Qué vigilar { #roadmap-to-watch }

- **Ethereum**: hay borradores que añaden precompilados para firmas poscuánticas (EIP-8051 para ML-DSA, EIP-8052 para
  Falcon). La cuenta del registro nombra su verificador como una dirección, de modo que uno nuevo puede sustituir al
  actual sin mover ningún rol.
- **Solana, Stellar, Starknet, Canton**: Registerwerk adoptará lo que publiquen las cadenas. El
  [registro de capacidades de las cadenas](crypto-agility.md#chain-capabilities) anota lo previsto o posible en cada una.
- **Firmas PDF, certificados, proveedores de identidad, Sigstore**: cuando acepten algoritmos poscuánticos.
