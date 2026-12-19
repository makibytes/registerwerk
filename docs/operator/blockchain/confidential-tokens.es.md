---
title: Tokens confidenciales (Zama fhEVM)
---

# Configuración de tokens confidenciales (Zama fhEVM) { #confidential-token-setup-zama-fhevm }

Esta guía trata el despliegue y la administración de tokens ERC-20/ERC-3643 confidenciales con el fhEVM de
Zama.

## Requisitos previos { #prerequisites }

1. Una cadena con el fhEVM de Zama: Ethereum o Polygon, o sus testnets Sepolia y Polygon Amoy. Debe estar
   marcada en la configuración de cadenas como [compatible con Amsterdam](../../platform/glamsterdam.md)
   (Sepolia lo está de forma predeterminada).
2. `EwpgConfidentialFactory` desplegada en ella (`script/DeployConfidentialFactory.s.sol`) y configurada
   como `registerwerk.contracts.confidential-factory.<chain>`.
3. Para `CONF_ERC3643`: un `IdentityRegistry` de T-REX para esa cadena, configurado como
   `registerwerk.contracts.confidential-identity-registry.<chain>`. Sin él, el despliegue falla.
4. Las direcciones de visor, solo de descifrado, del operador y de un auditor, configuradas como
   `registerwerk.contracts.confidential-operator-viewer.<chain>` y
   `.confidential-auditor-viewer.<chain>`. Pasan a ser visores de todos los tokens confidenciales
   desplegados en esa cadena desde su primer bloque.
5. `zama-relayer` en ejecución (`docker compose --profile confidential up`) con la clave privada del visor
   del operador **cifrada en sobre** (véase [más abajo](#the-relayer-sidecar)), y
   `registerwerk.zama.relayer-url` del backend apuntando a él.

## Despliegue { #deploying }

El flujo habitual de despliegue de un activo, igual que en cualquier otro estándar:

```bash
curl -X POST http://localhost:48080/api/v1/assets/{assetId}/deploy \
  -H "Authorization: Bearer $OPERATOR_JWT" \
  -d '{ "chain": "ETHEREUM", "network": "TESTNET" }'
```

El backend dirige `CONF_ERC20`/`CONF_ERC3643` a `ConfidentialErc20Service`/`ConfidentialErc3643Service`,
que llaman a `EwpgConfidentialFactory.deployConfidentialErc20`/`deployConfidentialErc3643`: transacciones
Web3j reales que pasan como `initialViewers` las direcciones de visor configuradas del operador y del
auditor.

## Acciones del operador { #operator-actions }

Todas las rutas siguientes comienzan por `/api/v1/assets/{id}/deployments/{depId}`. «Cuatro ojos» significa
step-up más un segundo aprobador cuya aprobación está vinculada a la solicitud.

| Acción | Endpoint | Notas |
|---|---|---|
| Emisión confidencial | `POST .../issuer/mint-confidential` | El sidecar cifra el importe; no hace falta wallet. Cuatro ojos (`ISSUER_MINT_CONFIDENTIAL`); el destino debe ser un titular inscrito y cribado, como en una emisión normal |
| Quema forzosa (§26 Einziehung) | `POST .../admin/force-burn-confidential` | Cuatro ojos (`FORCE_BURN_EWG26`). En `CONF_ERC3643` llama a `forceConfidentialBurn`, que funciona pese a pausa, bloqueo, congelación o módulo de reglas |
| Transferencia forzosa (§24), solo `CONF_ERC3643` | `POST .../admin/confidential-forced-transfer` | Cuatro ojos (`FORCED_TRANSFER_EWG24`) |
| Pausar / reanudar, `CONF_ERC3643` | `POST .../admin/confidential-pause`, `-unpause` | |
| Bloquear / desbloquear una dirección, `CONF_ERC3643` | `POST .../admin/confidential-freeze`, `-unfreeze` (y los genéricos `/freeze`, `/unfreeze`) | Llama a `blockUser` / `unblockUser`: la dirección completa, no un importe. Desbloquear requiere cuatro ojos (`UNFREEZE`) y se rechaza con un Sperrvermerk activo |
| Añadir un visor | `POST .../admin/confidential-add-viewer` | Cuatro ojos (`CONFIDENTIAL_VIEWER_GRANT`). Se aplica a los handles creados a partir de entonces |
| Quitar un visor | `POST .../admin/confidential-remove-viewer` | Solo detiene concesiones futuras; la ACL de Zama no tiene revocación |
| Conciliación del registro con la cadena | `GET /api/v1/assets/{id}/confidential-reconciliation` | Descifra el saldo de cada titular con la clave de visor del sidecar y lo compara con el registro. `REGISTRY_ADMIN` o `AUDIT` |
| Revelar con su propia wallet | Portal del operador → activo → **Confidential Balances** | Sepolia o Polygon Amoy; una comprobación cruzada independiente de la conciliación sin navegador |
| Divulgación pública del suministro | `requestSupplyDisclosure()` y luego `fulfillSupplyDisclosure(requestId, cleartexts, proof)` | Llamadas on-chain sin endpoint de API. Cada petición queda vinculada al handle del suministro en el momento de pedirla; `lastDisclosedSupply` guarda la cifra de la petición cumplida más reciente |

Congelar un **importe** cifrado (`setConfidentialFrozen`), `recoverAddress` e instalar módulos hook aún no
tienen endpoint de API; son llamadas al contrato por parte del agente o administrador del token.

Una operación forzosa enviada se comprueba con el recibo: se descifra el handle de importe del evento
`ConfidentialTransfer`, porque una transferencia que el saldo no cubre mueve cero sin revertir.

## El sidecar relayer { #the-relayer-sidecar }

`zama-relayer/` es el servicio propio de Registerwerk en torno a `@zama-fhe/sdk`, compilado y distribuido
desde este repositorio. Cifra los importes de las transacciones que envía el backend y descifra sin
navegador. Los portales se comunican directamente con el relayer de Zama y no lo usan nunca.

La clave de visor solo se acepta cifrada en sobre. Genere una clave dedicada (nunca una wallet que firme
transacciones) y envuélvala una sola vez, sin conexión:

```bash
cd zama-relayer
RELAYER_KEK_MASTER_KEY=<master-key> npm run wrap-operator-key -- <0x-private-key>
```

Configure el resultado como `ZAMA_OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED` y la clave maestra como
`ZAMA_RELAYER_KEK_MASTER_KEY`. El valor envuelto se describe a sí mismo (una cabecera `RWK2`, AES-256-GCM con una clave HKDF-SHA-384); un valor envuelto por una versión anterior sigue funcionando y el sidecar avisa al arrancar hasta que vuelva a envolver la clave. Con un `OPERATOR_DECRYPT_PRIVATE_KEY` en texto claro, el sidecar se niega a
arrancar. Otras variables: `ZAMA_CONFIG_PRESET` (`sepolia`, `mainnet`, `polygon`, `polygon-amoy` o
`custom`), `ZAMA_NETWORK_RPC_URL` (en Compose, por defecto `ETH_SEPOLIA_RPC`),
`ZAMA_FHE_RELAYER_API_KEY` para un relayer alojado que autentica y, en el backend,
`REGISTERWERK_ZAMA_RELAYER_URL`.

```bash
docker compose --profile confidential up
```

### Modo de producción del relayer y revocación de la clave de visor { #relayer-production-mode-and-viewer-key-revocation }

!!! warning "Gestión de la clave de descifrado del operador"
    Con `RELAYER_PRODUCTION_MODE=true` (valor por defecto del chart de Helm; desactivado en Compose), el
    sidecar rechaza el proveedor de KEK guardada en el entorno (`ENV_VAR`), porque ese secreto está junto a
    la clave que protege. Los proveedores KMS
    (`RELAYER_KEK_PROVIDER=AWS_KMS|GCP_KMS|AZURE_KEY_VAULT`) son marcadores de posición que informan «no
    configurado» hasta que se conecte un cliente del proveedor (decisión aplazada T7-05), así que hoy el
    modo de producción necesita la excepción explícita, registrada como advertencia,
    `RELAYER_ALLOW_ENV_KEK=true`. También exige un `RELAYER_API_KEY` de al menos 32 bytes y un
    `OPERATOR_DECRYPT_DURATION_DAYS` explícito (de 1 a 365, el máximo del KMS; por defecto 365): la vida
    del permiso de descifrado y del par de claves de transporte del sidecar (decisión abierta T7-07). El
    sidecar mantiene ambos solo en memoria.

Si la clave de visor pudiera estar comprometida, revóquela token por token:

1. `POST .../admin/confidential-remove-viewer` para esa dirección en **todos** los tokens confidenciales en
   los que estuviera registrada.
2. Genere una clave nueva, registre su dirección con `confidential-add-viewer` en cada token, envuélvala y
   vuelva a desplegar el sidecar.
3. Quitarla solo detiene concesiones futuras: los handles que la clave antigua ya podía descifrar siguen
   siendo descifrables.

## Descifrado de saldos en los portales { #balance-decryption-in-the-portals }

Revelar un saldo y cifrar un importe de transferencia ocurre **en el navegador**: la wallet conectada firma
un permiso de descifrado y `@zama-fhe/sdk` se comunica directamente con el relayer de Zama
(`FheClientService`: revelación y transferencia del inversor y vista del emisor en `frontend-customer`, y
el panel de operador y auditor en `frontend-operator`). El backend no interviene. Funciona en Sepolia y
Polygon Amoy.
