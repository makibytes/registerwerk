---
title: EVM confidencial (Zama fhEVM)
description: En qué cadenas funcionan realmente los contratos confidenciales de Registerwerk y qué infraestructura necesitan.
---

# EVM confidencial (Zama fhEVM) { #confidential-evm-zama-fhevm }

Los contratos confidenciales de Registerwerk (`ConfidentialERC20`, `ConfidentialERC3643`) implementan
**ERC-7984** sobre el fhEVM de **Zama**. Versiones fijadas:

| Parte | Paquete | Versión |
|---|---|---|
| Biblioteca FHE para Solidity | `@fhevm/solidity` (con `encrypted-types` 0.0.4) | 0.13.4 |
| Contratos base de token | `@openzeppelin/confidential-contracts` | 0.5.3 |
| SDK del sidecar y del navegador | `@zama-fhe/sdk` | 3.9.0 |

Los paquetes de contratos están fijados por hash de integridad en `contracts/package-lock.json`; ejecute
`npm ci` en `contracts/` antes de compilar. `@zama-fhe/sdk` sustituye a `@zama-fhe/relayer-sdk`, que Zama
ya no mantiene.

---

## Alcance de cadenas configurado { #configured-chain-scope }

| Cadena | Comportamiento de Registerwerk |
|---|---|
| Ethereum, Polygon (y sus testnets) | Se acepta un despliegue confidencial cuando la factory de la red está configurada y la cadena supera el [control de Glamsterdam](../platform/glamsterdam.md). |
| Otros valores de `Chain` | El despliegue confidencial se rechaza. |

La lista autorizada es `AssetDeploymentService.FHEVM_CHAINS`. El FHE en el navegador de los portales solo
funciona en Sepolia y Polygon Amoy: el relayer de mainnet de Zama necesita una clave de API, que debe
permanecer en un servidor.

---

## Configuración de la infraestructura { #configuring-the-infrastructure }

Todas las direcciones de los contratos host de FHEVM se inyectan:

```solidity
// EwpgConfidentialBase.FhevmInfra — passed to each token by EwpgConfidentialFactory
struct FhevmInfra {
    address aclAddress;
    address coprocessorAddress;   // the FHEVMExecutor
    address kmsVerifierAddress;
}
```

1. Despliegue `EwpgConfidentialFactory` con `script/DeployConfidentialFactory.s.sol`, que lee las
   direcciones de la cadena de destino en `ZamaConfig` de Zama. `setFhevmInfra` las cambia después.
2. Asigne a `registerwerk.contracts.confidential-factory.<chain-identifier>` la dirección de la factory
   (`ethereum-testnet`, `polygon-mainnet`, …).
3. Para `CONF_ERC3643`, asigne a `registerwerk.contracts.confidential-identity-registry.<chain-identifier>`
   un `IdentityRegistry` de T-REX ya aprovisionado. La factory revierte si es la dirección cero.
4. Asigne a `registerwerk.contracts.confidential-operator-viewer.<chain-identifier>` y
   `.confidential-auditor-viewer.<chain-identifier>` las direcciones de visor dedicadas, solo de
   descifrado, del operador y de un auditor. Pasan a ser visores de todos los tokens confidenciales
   desplegados en esa cadena desde su primer bloque.

---

## Quién puede descifrar: el modelo de ACL de visores { #who-can-decrypt-the-viewer-acl-model }

Consulte [Tokens confidenciales](../token-standards/confidential.md#who-can-decrypt-what-the-viewer-acl-model).
En resumen: un titular puede descifrar su propio saldo; un pequeño conjunto de visores del registro puede
descifrar todos los handles creados mientras es visor. Se implementa una sola vez, en
`EwpgConfidentialBase`.

---

## Descifrado: tres vías { #decryption-three-paths }

- El **descifrado por el usuario** (un titular que revela su propio saldo, o un visor que revela
  cualquiera) ocurre por completo en el cliente. La wallet conectada firma un permiso de descifrado y la
  instancia de `@zama-fhe/sdk` del navegador se comunica con el relayer de Zama (`FheClientService` en
  ambos portales). El resultado viaja cifrado a un par de claves de transporte **ML-KEM** (poscuántico)
  que el navegador mantiene solo en memoria, como máximo un día. El backend nunca ve el texto claro.
- **Descifrado del operador sin navegador** (conciliación): el sidecar `zama-relayer` tiene una clave de
  visor dedicada, solo de descifrado, nunca una wallet que firme transacciones. Véase
  `ConfidentialBalanceReconciliationService`.
- **Descifrado público** (`requestSupplyDisclosure` / `fulfillSupplyDisclosure`): el registro marca el
  handle del suministro total como descifrable públicamente; cualquiera obtiene del relayer el texto claro
  y la prueba del KMS y envía ambos, y el contrato verifica las firmas del KMS con
  `FHE.checkSignatures`. Las pruebas de Foundry usan mocks en texto claro de los contratos host
  (`contracts/test/mocks/MockFhevm.sol`, que firman un digest simplificado, no el real de EIP-712).

Los textos cifrados FHE y el transporte del descifrado se basan en retículos. Las **firmas** de la wallet,
de la prueba de entrada y del KMS siguen usando secp256k1 y no son resistentes a la computación cuántica.

---

## El sidecar { #the-sidecar }

`zama-relayer/` es el servicio Node propio de Registerwerk en torno a `@zama-fhe/sdk`; existe porque Zama
no publica un cliente para la JVM. Los portales se comunican directamente con Zama y no lo usan nunca.
Actívelo con `docker compose --profile confidential up`; las variables están documentadas en la sección
«Confidential tokens» de `.env.example`.

### Content-Security-Policy del navegador { #browser-content-security-policy }

Los portales permiten `connect-src` exactamente hacia dos hosts de Zama: el relayer de testnet
(`relayer.testnet.zama.org`) y el bucket S3 al que este apunta para la clave pública FHE y la CRS. Si Zama
traslada ese bucket, el cifrado en el navegador deja de funcionar hasta que se actualice la configuración
de nginx (`v2/keyurl` del relayer indica el actual). En el primer uso, el SDK comprueba si puede usar
workers `blob:` y peticiones `data:`. La política rechaza ambos, el SDK recurre a otra vía y la consola del
navegador muestra dos mensajes de CSP; es lo esperado.

Consulte [Tokens confidenciales](../token-standards/confidential.md) para la matriz de estado y
[Confidential Transfer de SPL-2022](../token-standards/spl-2022.md) para el equivalente en Solana, que usa
otra criptografía y no comparte código con esto.
