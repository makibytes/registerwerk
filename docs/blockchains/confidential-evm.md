---
title: Confidential EVM (Zama fhEVM)
description: Which chains actually run Registerwerk's confidential contracts, and what infrastructure they need.
---

# Confidential EVM (Zama fhEVM)

Registerwerk's confidential contracts (`ConfidentialERC20`, `ConfidentialERC3643`) implement
**ERC-7984** on **Zama's** fhEVM. Pinned versions:

| Part | Package | Version |
|---|---|---|
| Solidity FHE library | `@fhevm/solidity` (with `encrypted-types` 0.0.4) | 0.13.4 |
| Token base contracts | `@openzeppelin/confidential-contracts` | 0.5.3 |
| Sidecar and browser SDK | `@zama-fhe/sdk` | 3.9.0 |

The contract packages are pinned by integrity hash in `contracts/package-lock.json`; run `npm ci` in
`contracts/` before building. `@zama-fhe/sdk` replaces `@zama-fhe/relayer-sdk`, which Zama no longer
supports.

---

## Configured chain scope

| Chain | Registerwerk behaviour |
|---|---|
| Ethereum, Polygon (and their testnets) | Confidential deployment is accepted when the network's factory is configured and the chain passes the [Glamsterdam gate](../platform/glamsterdam.md). |
| Other `Chain` values | Confidential deployment is rejected. |

`AssetDeploymentService.FHEVM_CHAINS` is the authoritative allowlist. The portals' browser-side FHE
works on Sepolia and Polygon Amoy only: Zama's mainnet relayer needs an API key, which must stay on a
server.

---

## Configuring the infrastructure

Every FHEVM host-contract address is injected:

```solidity
// EwpgConfidentialBase.FhevmInfra — passed to each token by EwpgConfidentialFactory
struct FhevmInfra {
    address aclAddress;
    address coprocessorAddress;   // the FHEVMExecutor
    address kmsVerifierAddress;
}
```

1. Deploy `EwpgConfidentialFactory` with `script/DeployConfidentialFactory.s.sol`, which reads the
   addresses for the target chain from Zama's `ZamaConfig`. `setFhevmInfra` changes them later.
2. Set `registerwerk.contracts.confidential-factory.<chain-identifier>` to the factory address
   (`ethereum-testnet`, `polygon-mainnet`, …).
3. For `CONF_ERC3643`, set `registerwerk.contracts.confidential-identity-registry.<chain-identifier>`
   to a provisioned T-REX `IdentityRegistry`. The factory reverts if it is the zero address.
4. Set `registerwerk.contracts.confidential-operator-viewer.<chain-identifier>` and
   `.confidential-auditor-viewer.<chain-identifier>` to the operator's and an auditor's dedicated
   decrypt-only viewer addresses. They become viewers of every confidential token deployed on that
   chain from its first block.

---

## Who can decrypt — the viewer ACL model

See [Confidential Tokens](../token-standards/confidential.md#who-can-decrypt-what-the-viewer-acl-model).
In short: a holder can decrypt its own balance; a small registry viewer set can decrypt every handle
created while it is a viewer. It is implemented once, in `EwpgConfidentialBase`.

---

## Decryption — three paths

- **User decryption** (a holder revealing its own balance, or a viewer revealing any balance) is
  entirely client-side. The connected wallet signs a decryption permit and the browser's
  `@zama-fhe/sdk` instance talks to Zama's relayer (`FheClientService` in both portals). The result
  travels encrypted to an **ML-KEM** (post-quantum) transport key pair that the browser keeps in
  memory only, for at most a day. The backend never sees the plaintext.
- **Headless operator decryption** (reconciliation, no browser): the `zama-relayer` sidecar holds a
  dedicated decrypt-only viewer key, never a transaction-signing wallet. See
  `ConfidentialBalanceReconciliationService`.
- **Public decryption** (`requestSupplyDisclosure` / `fulfillSupplyDisclosure`): the registry marks
  the total-supply handle publicly decryptable; anyone fetches the cleartext and the KMS proof from
  the relayer and submits both, and the contract verifies the KMS signatures with
  `FHE.checkSignatures`. The Foundry tests use cleartext mocks of the host contracts
  (`contracts/test/mocks/MockFhevm.sol`, which sign a simplified digest, not the real EIP-712 one).

The FHE ciphertexts and the decryption transport are lattice-based. The wallet, input-proof and KMS
**signatures** are still secp256k1 and are not quantum-safe.

---

## The sidecar

`zama-relayer/` is Registerwerk's own Node service around `@zama-fhe/sdk`; it exists because Zama
publishes no JVM client. The portals talk to Zama directly and never use it. Enable it with
`docker compose --profile confidential up`; the variables are documented in the "Confidential tokens"
section of `.env.example`.

### Browser Content-Security-Policy

The portals allow `connect-src` to exactly two Zama hosts: the testnet relayer
(`relayer.testnet.zama.org`) and the S3 bucket it points to for the FHE public key and CRS. If Zama
moves that bucket, browser encryption stops until the nginx configuration is updated (`v2/keyurl` on
the relayer names the current one). On first use the SDK probes for `blob:` workers and `data:`
fetches. The policy refuses both, the SDK falls back, and the browser console shows two CSP
messages; this is expected.

See [Confidential Tokens](../token-standards/confidential.md) for the status matrix and
[SPL-2022 Confidential Transfer](../token-standards/spl-2022.md) for the Solana equivalent, which
uses different cryptography and shares no code with this.
