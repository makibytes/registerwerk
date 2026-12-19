---
title: Confidential Tokens (Zama fhEVM)
description: Privacy-preserving ERC-20 and ERC-3643 tokens using Zama's Fully Homomorphic Encryption — the complete encrypt/decrypt lifecycle, end to end.
---

# Confidential Tokens (Zama fhEVM)

Confidential tokens use **Fully Homomorphic Encryption (FHE)** to shield token balances and
transfer amounts from public view while preserving the compliance and audit capabilities
required by regulators.

!!! warning "Registerwerk is the client"
    The parties allowed to decrypt confidential balances (issuers, investors, the registry operator and
    an auditor) all act *through* Registerwerk, so the whole encrypt/decrypt lifecycle is part of it:
    contracts, an in-repo relayer sidecar, backend services and browser integration in both portals.
    The [status matrix](#status) says what has been exercised against a live network and what has not.

---

## Supported confidential standards

| Standard | Based on | Encrypted state |
|---|---|---|
| `CONF_ERC20` | ERC-7984 confidential fungible token (`ERC7984Freezable`) | `euint64` balances, transfer amounts, supply, frozen amounts |
| `CONF_ERC3643` | ERC-7984 real-world-asset token (`ERC7984Rwa`, `ERC7984Hooked`) with an ERC-3643 identity registry | the same; identities and eligibility are public |

Both are built on [OpenZeppelin Confidential Contracts](https://docs.openzeppelin.com/confidential-contracts)
0.5.3 and Zama's `@fhevm/solidity` 0.13.4. Sources: `contracts/src/confidential/`
(`EwpgConfidentialBase`, `ConfidentialERC20`, `ConfidentialERC3643`), deployed through
`contracts/src/factory/EwpgConfidentialFactory.sol`. Both count **whole units** (`decimals() == 0`),
like every other register-unit token.

---

## Which chains run this

Zama deploys the fhEVM host contracts on **Ethereum and Polygon**, with the testnets **Sepolia** and
**Polygon Amoy**; the pinned library's `ZamaConfig` carries the addresses for all four, and
`AssetDeploymentService.FHEVM_CHAINS` accepts exactly `ETHEREUM` and `POLYGON`. The
[Glamsterdam gate](../platform/glamsterdam.md) applies on top: the chain configuration must be marked
as supporting Amsterdam, which today is true by default for Sepolia only.

Browser-side encryption and decryption are limited to **Sepolia and Polygon Amoy**. Zama's mainnet
relayer requires an API key, which must not ship to a browser, so mainnet needs a server-side relayer
proxy first.

FHEVM host-contract addresses are injected at construction time
(`EwpgConfidentialBase.FhevmInfra`, `EwpgConfidentialFactory.setFhevmInfra`), so a changed or new
deployment of Zama's infrastructure needs configuration, not a contract change.

---

## Who can decrypt what — the viewer ACL model

Zama's ACL grants are additive and per ciphertext handle: once an address is `allow`ed on a handle,
that grant is permanent for that handle (there is no revocation). Registerwerk uses this within a
**single confidential contract per asset**:

- **Each holder can decrypt its own balance handle**, and sender and recipient can decrypt the amount
  that moved between them (both are ERC-7984 behaviour). A holder is never allowed on another
  holder's balance.
- **A small registry "viewer" set** (the operator and an auditor and, added after deployment if
  wanted, the issuer's own wallet) is additionally allowed on **every** balance, total-supply and
  transferred-amount handle created while it is a viewer.
- Viewers are provisioned as `initialViewers` at deploy time (from
  `registerwerk.contracts.confidential-operator-viewer.*` and `.confidential-auditor-viewer.*`) and
  managed later through `POST .../admin/confidential-add-viewer` / `-remove-viewer`.

`ERC7984ObserverAccess` is not used: there, only the account itself can appoint its observer, which
cannot express a view that the register imposes.

One contract with an ACL gives the same isolation as one contract per investor, at normal deployment
cost and without per-investor supply reconciliation.

---

## What the contracts do

**Both standards**

- ERC-7984 transfers: `confidentialTransfer`, `confidentialTransferFrom` and the `…AndCall` variants.
  Delegation uses **operators** (`setOperator(operator, until)`); there are no amount allowances.
- A transfer that the unfrozen balance cannot cover moves **zero** instead of reverting (the ERC-7984
  rule, since a revert would leak the balance). The `ConfidentialTransfer` event carries the handle of
  the amount that actually moved.
- Mints and burns are `ConfidentialTransfer` events from or to the zero address.
- `requestSupplyDisclosure` / `fulfillSupplyDisclosure`: the registry makes the total-supply handle
  publicly decryptable; anyone relays the cleartext and the KMS decryption proof, and the contract
  verifies the signatures (`FHE.checkSignatures`) before recording the figure.
- eWpG documents (`EwpgDocumentManagement`).

**`CONF_ERC20`** is owned by the registry (`Ownable2Step`): `confidentialMint`, `confidentialBurn`,
`setConfidentialFrozen` (freezes an encrypted amount of a balance).

**`CONF_ERC3643`** has an admin role and an agent role:

- **Eligibility:** the T-REX `IIdentityRegistry.isVerified` check applies to every recipient and to
  the sender of an ordinary transfer.
- `pause` / `unpause`, `blockUser` / `unblockUser`, `setConfidentialFrozen`, `confidentialMint`,
  `confidentialBurn`, `recoverAddress`.
- **Registry corrections:** `forceConfidentialTransferFrom` (eWpG §24 Berichtigung),
  `forceConfidentialBurn` (§26 Einziehung) and `recoverAddress` execute despite a pause, a blocked
  address, a frozen amount or a transfer rule's veto. The exemption is tied to the called function, so
  a rule module re-entering the token during a correction gets none of it.
- **Transfer rules** are ERC-7984 hook modules (`installModule`), for example OpenZeppelin's
  `ERC7984BalanceCapHookModule`. They replace the former `IConfidentialCompliance` interface.

---

## The encrypt/decrypt lifecycle — who does what {#status}

| Actor | Action | How | Status |
|---|---|---|---|
| Investor | Reveal own balance | Browser: `FheClientService.userDecrypt` (the wallet signs a decryption permit) | Built in `frontend-customer` |
| Investor | Confidential transfer | Browser: `FheClientService.encrypt64`, then the wallet submits `confidentialTransfer` | Built in `frontend-customer` |
| Issuer | Confidential mint | The backend encrypts through the `zama-relayer` sidecar, then submits: `POST .../issuer/mint-confidential` | Built |
| Issuer | Reveal holders' balances | Browser, as a registered viewer | Built in `frontend-customer` |
| Operator | Headless decrypt for reconciliation | The sidecar's dedicated viewer key: `GET .../confidential-reconciliation` | Built |
| Operator / auditor | Reveal and reconcile with their own wallet | `frontend-operator`, **Confidential Balances** tab | Built |
| Operator | Forced burn (§26) | `POST .../admin/force-burn-confidential` | Built |
| Operator | Forced transfer (§24), `CONF_ERC3643` | `POST .../admin/confidential-forced-transfer` | Built |
| Operator | Pause, block and unblock an address, `CONF_ERC3643` | `.../admin/confidential-pause`, `-unpause`, `-freeze`, `-unfreeze` (the generic freeze routes there too) | Built |
| Operator | Freeze an encrypted amount, recover an address, install rule modules | contract functions only | No API endpoint |
| Regulator | Public total-supply disclosure | on-chain `requestSupplyDisclosure` / `fulfillSupplyDisclosure` | Foundry-tested against host-contract mocks; no API endpoint |
| — | Confidential payment rail (encrypted amounts in the DvP cash leg) | — | Not built |

**What has been exercised against Zama's live testnet** (2026-11-28, synthetic data): the sidecar's
`/v1/encrypt-input` and the browser client's encryption each produced a ciphertext handle with its
input proof; in a headless browser under the portals' Content-Security-Policy, a decryption request
asked the wallet for one permit signature and was correctly refused for an account without an ACL
grant. **Not exercised:** a deployed confidential token, so no transaction has been mined and no
granted balance decrypted on a live network. The contracts are tested against cleartext mocks of the
host contracts (`contracts/test/mocks/MockFhevm.sol`).

---

## Deploying a confidential asset

1. Deploy the factory on a chain with Zama's fhEVM:
   `forge script script/DeployConfidentialFactory.s.sol --rpc-url $ETH_SEPOLIA_RPC --broadcast`
   (it takes the host-contract addresses from `ZamaConfig`).
2. Set `registerwerk.contracts.confidential-factory.<chain>` to its address, and
   `.confidential-operator-viewer.<chain>` / `.confidential-auditor-viewer.<chain>` to the dedicated
   decrypt-only viewer addresses.
3. For `CONF_ERC3643`, provision a T-REX `IdentityRegistry` and set
   `registerwerk.contracts.confidential-identity-registry.<chain>`; deployment fails if it is unset.
4. Start the sidecar (`docker compose --profile confidential up`) with the operator viewer's key,
   envelope-encrypted, and point the backend at it (`registerwerk.zama.relayer-url`). See
   [Operator: Confidential Tokens](../operator/blockchain/confidential-tokens.md).
5. Issue the asset as `CONF_ERC20` or `CONF_ERC3643` on `ETHEREUM` or `POLYGON`.

See [Confidential EVM](../blockchains/confidential-evm.md) for the infrastructure configuration.
