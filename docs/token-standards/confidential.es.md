---
title: Tokens confidenciales (Zama fhEVM)
description: Tokens ERC-20 y ERC-3643 que preservan la privacidad con el cifrado totalmente homomórfico de Zama — el ciclo completo de cifrado y descifrado, de principio a fin.
---

# Tokens confidenciales (Zama fhEVM) { #confidential-tokens-zama-fhevm }

Los tokens confidenciales usan **cifrado totalmente homomórfico (FHE)** para ocultar al público los saldos y
los importes de las transferencias, conservando las capacidades de cumplimiento y auditoría que exigen los
reguladores.

!!! warning "Registerwerk es el cliente"
    Las partes autorizadas a descifrar saldos confidenciales (emisores, inversores, el operador del registro
    y un auditor) actúan todas *a través* de Registerwerk, así que todo el ciclo de cifrado y descifrado
    forma parte de él: contratos, un sidecar relayer en el repositorio, servicios del backend e integración
    en el navegador en ambos portales. La [matriz de estado](#status) indica qué se ha probado contra una
    red real y qué no.

---

## Estándares confidenciales admitidos { #supported-confidential-standards }

| Estándar | Basado en | Estado cifrado |
|---|---|---|
| `CONF_ERC20` | token fungible confidencial ERC-7984 (`ERC7984Freezable`) | saldos `euint64`, importes de transferencia, suministro, importes congelados |
| `CONF_ERC3643` | token de activo real ERC-7984 (`ERC7984Rwa`, `ERC7984Hooked`) con un identity registry ERC-3643 | lo mismo; las identidades y la elegibilidad son públicas |

Ambos se basan en [OpenZeppelin Confidential Contracts](https://docs.openzeppelin.com/confidential-contracts)
0.5.3 y en `@fhevm/solidity` 0.13.4 de Zama. Fuentes: `contracts/src/confidential/`
(`EwpgConfidentialBase`, `ConfidentialERC20`, `ConfidentialERC3643`), desplegados mediante
`contracts/src/factory/EwpgConfidentialFactory.sol`. Ambos cuentan **unidades enteras**
(`decimals() == 0`), como cualquier otro token de unidades del registro.

---

## En qué cadenas funciona { #which-chains-run-this }

Zama despliega los contratos host de fhEVM en **Ethereum y Polygon**, con las testnets **Sepolia** y
**Polygon Amoy**; `ZamaConfig` de la biblioteca fijada contiene las direcciones de las cuatro, y
`AssetDeploymentService.FHEVM_CHAINS` acepta exactamente `ETHEREUM` y `POLYGON`. Además se aplica el
[control de Glamsterdam](../platform/glamsterdam.md): la configuración de la cadena debe estar marcada como
compatible con Amsterdam, lo que hoy solo es así de forma predeterminada para Sepolia.

El cifrado y descifrado en el navegador se limitan a **Sepolia y Polygon Amoy**. El relayer de mainnet de
Zama exige una clave de API, que no debe enviarse a un navegador, así que mainnet necesita antes un proxy de
relayer en el servidor.

Las direcciones de los contratos host de FHEVM se inyectan en la construcción
(`EwpgConfidentialBase.FhevmInfra`, `EwpgConfidentialFactory.setFhevmInfra`), así que un despliegue nuevo o
modificado de la infraestructura de Zama requiere configuración, no un cambio de contrato.

---

## Quién puede descifrar qué: el modelo de ACL de visores { #who-can-decrypt-what-the-viewer-acl-model }

Las concesiones de la ACL de Zama son acumulativas y por handle de texto cifrado: una vez que una dirección
recibe `allow` sobre un handle, esa concesión es permanente para ese handle (no hay revocación).
Registerwerk lo usa dentro de **un único contrato confidencial por activo**:

- **Cada titular puede descifrar el handle de su propio saldo**, y remitente y destinatario pueden descifrar
  el importe movido entre ellos (ambos son comportamientos de ERC-7984). A un titular nunca se le permite el
  saldo de otro.
- **Un pequeño conjunto de «visores» del registro** (el operador y un auditor y, si se desea, añadida tras el
  despliegue, la wallet propia del emisor) recibe además acceso a **todos** los handles de saldo,
  suministro total e importe transferido creados mientras es visor.
- Los visores se aprovisionan como `initialViewers` en el despliegue (desde
  `registerwerk.contracts.confidential-operator-viewer.*` y `.confidential-auditor-viewer.*`) y se
  gestionan después mediante `POST .../admin/confidential-add-viewer` / `-remove-viewer`.

No se usa `ERC7984ObserverAccess`: allí solo la propia cuenta puede nombrar a su observador, lo que no
permite expresar una visibilidad impuesta por el registro.

Un contrato con ACL ofrece el mismo aislamiento que un contrato por inversor, con un coste de despliegue
normal y sin conciliar el suministro por inversor.

---

## Qué hacen los contratos { #what-the-contracts-do }

**Ambos estándares**

- Transferencias ERC-7984: `confidentialTransfer`, `confidentialTransferFrom` y las variantes `…AndCall`.
  La delegación usa **operadores** (`setOperator(operator, until)`); no hay autorizaciones por importe.
- Una transferencia que el saldo no congelado no cubre mueve **cero** en lugar de revertir (la regla de
  ERC-7984, porque una reversión revelaría el saldo). El evento `ConfidentialTransfer` lleva el handle del
  importe realmente movido.
- Las emisiones y quemas son eventos `ConfidentialTransfer` desde o hacia la dirección cero.
- `requestSupplyDisclosure` / `fulfillSupplyDisclosure`: el registro hace descifrable públicamente el handle
  del suministro total; cualquiera puede retransmitir el texto claro y la prueba de descifrado del KMS, y el
  contrato verifica las firmas (`FHE.checkSignatures`) antes de registrar la cifra.
- Documentos eWpG (`EwpgDocumentManagement`).

**`CONF_ERC20`** es propiedad del registro (`Ownable2Step`): `confidentialMint`, `confidentialBurn`,
`setConfidentialFrozen` (congela un importe cifrado de un saldo).

**`CONF_ERC3643`** tiene un rol de administrador y uno de agente:

- **Elegibilidad:** la comprobación `IIdentityRegistry.isVerified` de T-REX se aplica a todo destinatario y
  al remitente de una transferencia ordinaria.
- `pause` / `unpause`, `blockUser` / `unblockUser`, `setConfidentialFrozen`, `confidentialMint`,
  `confidentialBurn`, `recoverAddress`.
- **Correcciones del registro:** `forceConfidentialTransferFrom` (eWpG §24 Berichtigung),
  `forceConfidentialBurn` (§26 Einziehung) y `recoverAddress` se ejecutan pese a una pausa, una dirección
  bloqueada, un importe congelado o el veto de una regla de transferencia. La excepción está ligada a la
  función llamada, así que un módulo de reglas que vuelva a entrar en el token durante una corrección no
  obtiene nada de ella.
- Las **reglas de transferencia** son módulos hook de ERC-7984 (`installModule`), por ejemplo
  `ERC7984BalanceCapHookModule` de OpenZeppelin. Sustituyen a la antigua interfaz
  `IConfidentialCompliance`.

---

## El ciclo de cifrado y descifrado: quién hace qué { #status }

| Actor | Acción | Cómo | Estado |
|---|---|---|---|
| Inversor | Revelar su saldo | Navegador: `FheClientService.userDecrypt` (la wallet firma un permiso de descifrado) | Implementado en `frontend-customer` |
| Inversor | Transferencia confidencial | Navegador: `FheClientService.encrypt64` y después la wallet envía `confidentialTransfer` | Implementado en `frontend-customer` |
| Emisor | Emisión confidencial | El backend cifra mediante el sidecar `zama-relayer` y envía: `POST .../issuer/mint-confidential` | Implementado |
| Emisor | Revelar los saldos de los titulares | Navegador, como visor registrado | Implementado en `frontend-customer` |
| Operador | Descifrado sin navegador para conciliar | La clave de visor dedicada del sidecar: `GET .../confidential-reconciliation` | Implementado |
| Operador / auditor | Revelar y conciliar con su propia wallet | `frontend-operator`, pestaña **Confidential Balances** | Implementado |
| Operador | Quema forzosa (§26) | `POST .../admin/force-burn-confidential` | Implementado |
| Operador | Transferencia forzosa (§24), `CONF_ERC3643` | `POST .../admin/confidential-forced-transfer` | Implementado |
| Operador | Pausar, bloquear y desbloquear una dirección, `CONF_ERC3643` | `.../admin/confidential-pause`, `-unpause`, `-freeze`, `-unfreeze` (la congelación genérica también se dirige ahí) | Implementado |
| Operador | Congelar un importe cifrado, recuperar una dirección, instalar módulos de reglas | solo funciones del contrato | Sin endpoint de API |
| Regulador | Divulgación pública del suministro total | on-chain `requestSupplyDisclosure` / `fulfillSupplyDisclosure` | Probado con Foundry contra mocks de los contratos host; sin endpoint de API |
| — | Vía de pago confidencial (importes cifrados en la pata de efectivo de la DvP) | — | No implementado |

**Qué se ha probado contra la testnet real de Zama** (2026-11-28, datos sintéticos): `/v1/encrypt-input`
del sidecar y el cifrado del cliente del navegador produjeron cada uno un handle de texto cifrado con su
prueba de entrada; en un navegador sin interfaz bajo la Content-Security-Policy de los portales, una
solicitud de descifrado pidió a la wallet una firma de permiso y fue rechazada correctamente para una cuenta
sin concesión en la ACL. **No probado:** un token confidencial desplegado, así que en ninguna red real se ha
minado una transacción ni descifrado un saldo concedido. Los contratos se prueban contra mocks en texto claro
de los contratos host (`contracts/test/mocks/MockFhevm.sol`).

---

## Desplegar un activo confidencial { #deploying-a-confidential-asset }

1. Despliegue la factory en una cadena con el fhEVM de Zama:
   `forge script script/DeployConfidentialFactory.s.sol --rpc-url $ETH_SEPOLIA_RPC --broadcast`
   (toma de `ZamaConfig` las direcciones de los contratos host).
2. Asigne a `registerwerk.contracts.confidential-factory.<chain>` su dirección, y a
   `.confidential-operator-viewer.<chain>` / `.confidential-auditor-viewer.<chain>` las direcciones de visor
   dedicadas, solo de descifrado.
3. Para `CONF_ERC3643`, aprovisione un `IdentityRegistry` de T-REX y configure
   `registerwerk.contracts.confidential-identity-registry.<chain>`; sin él, el despliegue falla.
4. Arranque el sidecar (`docker compose --profile confidential up`) con la clave del visor del operador
   cifrada en sobre y apunte el backend a él (`registerwerk.zama.relayer-url`). Consulte
   [Operador: tokens confidenciales](../operator/blockchain/confidential-tokens.md).
5. Emita el activo como `CONF_ERC20` o `CONF_ERC3643` en `ETHEREUM` o `POLYGON`.

Consulte [EVM confidencial](../blockchains/confidential-evm.md) para la configuración de la infraestructura.
