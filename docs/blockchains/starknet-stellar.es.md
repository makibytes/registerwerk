---
title: StarkNet y Stellar
description: Estado del soporte y configuración de las blockchains StarkNet (Cairo) y Stellar (Soroban).
---

# StarkNet y Stellar { #starknet-stellar }

Registerwerk incluye integraciones con Starknet y Stellar con límites operativos explícitos. Ninguna de
las dos debe considerarse validada para producción sin pruebas específicas de la red.

---

## StarkNet { #starknet }

StarkNet es un ZK-rollup sobre Ethereum que usa el lenguaje de contratos inteligentes **Cairo**. Ofrece
una seguridad equivalente a la de Ethereum con costes de transacción mucho menores.

### Tipos de token admitidos { #supported-token-types }

| Enum de token | Descripción |
|---|---|
| `STARKNET_ERC20` | Equivalente de ERC-20 en Cairo |
| `STARKNET_ERC3525` | ERC-3525 semifungible en Cairo — bonos por tramos |

### Estado { #status }

`StarknetTokenService` envía transacciones de versión 3: estima cada comisión con
`starknet_estimateFee`, fija los límites de recursos un 50 % por encima de la estimación y no envía si el
máximo posible supera `registerwerk.chains.starknet.max-fee-fri` (por defecto, 50 STRK). Los contratos de
token se despliegan mediante el
[Universal Deployer Contract](https://docs.openzeppelin.com/contracts-cairo/4.x/udc) de OpenZeppelin, por
lo que su dirección se conoce antes de que se confirme el despliegue. Un despliegue solo se confirma
cuando su transacción está `SUCCEEDED` y `ACCEPTED_ON_L1`; una transacción revertida o rechazada lo marca
como fallido. Las demás transacciones del registro siguen la misma regla: aceptadas en L2 siguen
pendientes, lo que puede durar horas. `StarknetTransferSyncService` indexa los eventos de transferencia de
ERC-20/ERC-3525.

`StarknetDevnetIT` recorre el camino contra starknet-devnet: despliegue de la cuenta, despliegue de ambos
tokens, emisión, una transferencia, finalidad e indexación. Se ejecuta en CI (y en local con
`STARKNET_DEVNET_IT=true`) en contenedores desechables; no se ha ejecutado contra Sepolia ni mainnet.

!!! note "Operaciones de Starknet desde el backend"
    Para el ERC-20 en Cairo, el backend incluye y retira titulares de la lista blanca, emite (una suscripción se
    liquida con la lista blanca y después la emisión), congela y descongela una dirección y fuerza una
    transferencia, firmado con la cuenta del registro. Un Sperrvermerk del §16 llega al ERC-20 y al ERC-3525 en
    Cairo como congelación; se da por confirmado cuando su bloque es final en L1, lo que puede tardar horas.
    Quemar, pausar y el límite de oferta no están conectados: aplíquelos en la cadena con herramientas externas y
    verifique el resultado.

### Contratos { #contracts }

Las fuentes en Cairo están en `contracts/cairo/` (Scarb 2.22.0, Starknet Foundry 0.65.0, fijados en
`.tool-versions`). `EwpgERC20` se basa en el componente ERC-20 de OpenZeppelin Cairo Contracts 4.0.1, con
los controles del registro (lista blanca, congelación, pausa, límite de suministro, operaciones forzosas,
traspaso en dos pasos) aplicados en su transfer hook. `EwpgERC3525` implementa ERC-3525 por sí mismo (no
existe una base en Cairo auditada). Ambos cuentan unidades enteras (0 decimales) y usan `ByteArray` para
nombres y símbolos. Los puntos de entrada siguen la nomenclatura de Starknet (`balance_of`, no
`balanceOf`).

### Preparación por red { #setup-per-network }

1. **Declare las clases de token** una vez, con una cuenta propia con fondos:

    ```bash
    cd contracts/cairo && scarb build
    sncast --account <declarer> declare --contract-name EwpgERC20 --url <rpc-url>
    sncast --account <declarer> declare --contract-name EwpgERC3525 --url <rpc-url>
    ```

    Asigne a `STARKNET_ERC20_CLASS_HASH` y `STARKNET_ERC3525_CLASS_HASH` los class hashes mostrados
    (`registerwerk.chains.starknet.erc20-class-hash`, `.erc3525-class-hash`). Sin ellos se rechaza el
    despliegue del contrato correspondiente.

2. **Elija la clase de cuenta.** Asigne a `STARKNET_ACCOUNT_CLASS_HASH` el class hash de una clase de
    cuenta de OpenZeppelin (argumento del constructor: la clave pública) declarada en la red. Las
    direcciones de las wallets del operador se derivan de ella, así que elíjala antes de crear wallets:
    cambiarla después no mueve las cuentas existentes.

3. **Cree el firmante.** En el portal del operador, genere (o importe) una wallet `STARKNET` y márquela
    como predeterminada de la cadena Starknet. En una cadena Starknet solo puede firmar una wallet de
    Starknet.

4. **Aporte fondos y despliegue la cuenta.** Envíe STRK a la dirección de la wallet y use **Deploy
    account** en la página de la wallet
    (`POST /api/v1/admin/starknet/chains/{chainConfigId}/account/deploy`; step-up y un segundo aprobador).
    La cuenta paga su propio despliegue.

Los class hashes son ajustes únicos, así que un despliegue del backend atiende las clases de una sola red
Starknet. Como los class hashes dependen solo del contenido de la clase, las mismas fuentes y el mismo
compilador dan el mismo hash en Sepolia y en mainnet.

### Redes { #networks }

| Red | Enum de red | Notas |
|---|---|---|
| StarkNet mainnet | `MAINNET` | Producción — class hash obligatorio |
| StarkNet Sepolia | `TESTNET` | Desarrollo/pruebas |

---

## Stellar { #stellar }

Los contratos inteligentes de Stellar se ejecutan en **Soroban**. Registerwerk despliega allí su propio
token regulado.

### Tipo de token admitido { #supported-token-type }

| Enum de token | Descripción |
|---|---|
| `SOROBAN_RWA` | Token RWA de OpenZeppelin Stellar Contracts, que cuenta unidades enteras (0 decimales) |

### Contratos { #stellar-contracts }

`contracts/soroban/` (Rust; soroban-sdk 28,
[OpenZeppelin Stellar Contracts](https://github.com/OpenZeppelin/stellar-contracts) 0.8.0, la versión que
fija la versión de soroban-sdk) contiene tres contratos. La cuenta del registro es administradora y
gestora de todos ellos.

| Contrato | Función |
|---|---|
| `registerwerk-rwa-token` | Emisión, quema, transferencia forzosa, recuperación, congelación total y parcial de direcciones, pausa. Se rechazan los destinos multiplexados, de modo que el titular siempre es visible |
| `registerwerk-identity-allowlist` | El verificador de identidad del token: la lista de titulares verificados del registro, con destinos de recuperación nominados. La identidad y el KYC permanecen fuera de la cadena |
| `registerwerk-compliance` | Los hooks de cumplimiento de OpenZeppelin, sin módulos |

Para compilar los contratos se necesita `stellar contract build` (stellar CLI).

### Preparación por red { #stellar-setup-per-network }

1. **Suba el código de los contratos** una vez, con una cuenta propia con fondos:

    ```bash
    cd contracts/soroban && stellar contract build
    for c in registerwerk_rwa_token registerwerk_identity_allowlist registerwerk_compliance; do
      stellar contract upload --wasm target/wasm32v1-none/release/$c.wasm --source-account <uploader> --network testnet
    done
    ```

    Asigne a `STELLAR_TOKEN_WASM_HASH`, `STELLAR_ALLOWLIST_WASM_HASH` y `STELLAR_COMPLIANCE_WASM_HASH`
    (`registerwerk.chains.stellar.*-wasm-hash`) los hashes mostrados.

2. **Configure Stellar RPC** para la cadena (portal del operador → nodos de red). La fila de testnet
    precargada usa `https://soroban-testnet.stellar.org`. La SDF no ofrece un RPC público de mainnet: la
    fila de mainnet precargada está deshabilitada, con una URL de relleno, hasta que configure la de un
    proveedor. El backend rechaza un nodo cuya frase de red no corresponda al tipo de red de la cadena.

3. **Cree el firmante:** una wallet `STELLAR` (semilla Ed25519), marcada como predeterminada de la cadena
    y con XLM (Friendbot en testnet).

### Estado { #stellar-status }

`SorobanTokenService` despliega un token en cuatro transacciones (cumplimiento, allowlist, token,
vinculación) y espera cada una; un ledger cerrado es final, así que un despliegue queda confirmado cuando
termina la llamada de despliegue. Cada comisión está limitada por
`registerwerk.chains.stellar.max-fee-stroops` (por defecto, 50 XLM). El sondeo de transacciones lee los
resultados con `getTransaction`.

`StellarTransferSyncService` anota, por despliegue, los eventos `transfer` (incluidas las transferencias
forzosas y las recuperaciones), `mint` y `burn` de Stellar RPC `getEvents`. Stellar RPC conserva los
eventos solo durante una ventana de retención de días: si un cursor queda fuera de ella, el indexador se
detiene con un error en lugar de saltarse el hueco, y un despliegue indexado por primera vez después de
esa ventana tiene un historial que conciliar desde un archivo.

`StellarQuickstartIT` compila los contratos, los sube a una red local, despliega mediante el backend,
incluye titulares en la allowlist, emite, transfiere a la fuerza, quema e indexa. Se ejecuta en CI (y en
local con `STELLAR_QUICKSTART_IT=true`) en contenedores desechables; no se ha ejecutado contra la testnet
pública ni mainnet.

!!! note "Operaciones de Stellar desde el backend"
    Para el token RWA de Soroban, el backend incluye y retira titulares de la allowlist, emite, congela y
    descongela una dirección y fuerza una transferencia, firmado con la cuenta del registro, que debe ser el
    gestor del token. Un Sperrvermerk del §16 llega al token como `set_address_frozen`. Quemar, pausar y los
    cambios de cumplimiento no están conectados: aplíquelos en la cadena con herramientas externas y verifique el
    resultado.
