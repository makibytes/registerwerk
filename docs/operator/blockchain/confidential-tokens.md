---
title: Confidential Tokens (Zama fhEVM)
---

# Confidential Token Setup (Zama fhEVM)

This guide covers deploying and administering Confidential ERC-20/ERC-3643 tokens using Zama's
fhEVM.

## Prerequisites

1. A chain with Zama's fhEVM: Ethereum or Polygon, or their testnets Sepolia and Polygon Amoy. It must
   be marked as [supporting Amsterdam](../../platform/glamsterdam.md) in the chain configuration
   (Sepolia is by default).
2. `EwpgConfidentialFactory` deployed there (`script/DeployConfidentialFactory.s.sol`) and set as
   `registerwerk.contracts.confidential-factory.<chain>`.
3. For `CONF_ERC3643`: a T-REX `IdentityRegistry` for that chain, set as
   `registerwerk.contracts.confidential-identity-registry.<chain>`. Deployment fails if it is unset.
4. The operator's and an auditor's decrypt-only viewer addresses, set as
   `registerwerk.contracts.confidential-operator-viewer.<chain>` and
   `.confidential-auditor-viewer.<chain>`. They become viewers of every confidential token deployed on
   that chain from its first block.
5. `zama-relayer` running (`docker compose --profile confidential up`) with the operator viewer's
   private key, **envelope-encrypted** (see [below](#the-relayer-sidecar)), and the backend's
   `registerwerk.zama.relayer-url` pointing at it.

## Deploying

Standard asset-deployment flow, same as any other standard:

```bash
curl -X POST http://localhost:48080/api/v1/assets/{assetId}/deploy \
  -H "Authorization: Bearer $OPERATOR_JWT" \
  -d '{ "chain": "ETHEREUM", "network": "TESTNET" }'
```

The backend routes `CONF_ERC20`/`CONF_ERC3643` to `ConfidentialErc20Service`/
`ConfidentialErc3643Service`, which call `EwpgConfidentialFactory.deployConfidentialErc20`/
`deployConfidentialErc3643` — real Web3j transactions, passing the configured operator/auditor
viewer addresses as `initialViewers`.

## Operator actions

All paths below start with `/api/v1/assets/{id}/deployments/{depId}`. "4-eyes" means step-up plus a
second approver bound to the request.

| Action | Endpoint | Notes |
|---|---|---|
| Confidential mint | `POST .../issuer/mint-confidential` | The sidecar encrypts the amount; no wallet needed. 4-eyes (`ISSUER_MINT_CONFIDENTIAL`); the destination must be a screened register holder, as for a plain mint |
| Forced burn (§26 Einziehung) | `POST .../admin/force-burn-confidential` | 4-eyes (`FORCE_BURN_EWG26`). On `CONF_ERC3643` it calls `forceConfidentialBurn`, which works despite a pause, block, freeze or rule module |
| Forced transfer (§24), `CONF_ERC3643` only | `POST .../admin/confidential-forced-transfer` | 4-eyes (`FORCED_TRANSFER_EWG24`) |
| Pause / unpause, `CONF_ERC3643` | `POST .../admin/confidential-pause`, `-unpause` | |
| Block / unblock an address, `CONF_ERC3643` | `POST .../admin/confidential-freeze`, `-unfreeze` (and the generic `/freeze`, `/unfreeze`) | Calls `blockUser` / `unblockUser`: the whole address, not an amount. Unblocking is 4-eyes (`UNFREEZE`) and refused under an active Sperrvermerk |
| Add a viewer | `POST .../admin/confidential-add-viewer` | 4-eyes (`CONFIDENTIAL_VIEWER_GRANT`). Applies to handles created from then on |
| Remove a viewer | `POST .../admin/confidential-remove-viewer` | Stops future grants only; Zama's ACL has no revocation |
| Register-to-chain reconciliation | `GET /api/v1/assets/{id}/confidential-reconciliation` | Decrypts every holder's balance with the sidecar's viewer key and compares it with the register. `REGISTRY_ADMIN` or `AUDIT` |
| Reveal with your own wallet | Operator Portal → Asset → **Confidential Balances** | Sepolia or Polygon Amoy; an independent cross-check of the headless reconciliation |
| Public supply disclosure | `requestSupplyDisclosure()`, then `fulfillSupplyDisclosure(requestId, cleartexts, proof)` | On-chain calls, no API endpoint. Each request is bound to the supply handle at request time; `lastDisclosedSupply` keeps the figure of the newest fulfilled request |

Freezing an encrypted **amount** (`setConfidentialFrozen`), `recoverAddress` and installing hook
modules have no API endpoint yet; they are contract calls by the token's agent or admin.

A submitted forced operation is checked against the receipt: the `ConfidentialTransfer` event's amount
handle is decrypted, because a transfer the balance cannot cover moves zero without reverting.

## The relayer sidecar {#the-relayer-sidecar}

`zama-relayer/` is Registerwerk's own service around `@zama-fhe/sdk`, built and shipped from this
repository. It encrypts amounts for backend-submitted transactions and performs headless decryption.
The portals talk to Zama's relayer directly and never use it.

The viewer key is only accepted envelope-encrypted. Generate a dedicated key (never a wallet that
signs transactions), wrap it once, offline:

```bash
cd zama-relayer
RELAYER_KEK_MASTER_KEY=<master-key> npm run wrap-operator-key -- <0x-private-key>
```

Set the output as `ZAMA_OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED` and the master key as
`ZAMA_RELAYER_KEK_MASTER_KEY`. The wrapped value is self-describing (an `RWK2` header, AES-256-GCM under an
HKDF-SHA-384 key); a value wrapped by an earlier version still works and the sidecar warns at start-up until you
wrap the key again. A plaintext `OPERATOR_DECRYPT_PRIVATE_KEY` makes the sidecar refuse to
start. Other variables: `ZAMA_CONFIG_PRESET` (`sepolia`, `mainnet`, `polygon`, `polygon-amoy` or
`custom`), `ZAMA_NETWORK_RPC_URL` (defaults to `ETH_SEPOLIA_RPC` in Compose),
`ZAMA_FHE_RELAYER_API_KEY` for a hosted relayer that authenticates, and on the backend
`REGISTERWERK_ZAMA_RELAYER_URL`.

```bash
docker compose --profile confidential up
```

### Relayer production mode and viewer-key revocation

!!! warning "Operator decrypt key handling"
    With `RELAYER_PRODUCTION_MODE=true` (the Helm chart's default; off in Compose) the sidecar refuses
    the environment-held KEK provider (`ENV_VAR`), because that secret sits beside the key it
    protects. The KMS providers (`RELAYER_KEK_PROVIDER=AWS_KMS|GCP_KMS|AZURE_KEY_VAULT`) are
    placeholders that report "not configured" until a vendor client is wired (parked decision T7-05),
    so today production mode needs the explicit, warning-logged exception
    `RELAYER_ALLOW_ENV_KEK=true`. It also requires `RELAYER_API_KEY` of at least 32 bytes and an
    explicit `OPERATOR_DECRYPT_DURATION_DAYS` (1 to 365, the KMS maximum; default 365): the lifetime
    of the sidecar's decryption permit and transport key pair (open decision T7-07). The sidecar keeps
    both in memory only.

If the viewer key may be compromised, revoke it per token:

1. `POST .../admin/confidential-remove-viewer` for that address on **every** confidential token it
   was registered on.
2. Generate a new key, register its address with `confidential-add-viewer` on each token, wrap it and
   redeploy the sidecar.
3. Removal stops future grants only: handles the old key could already decrypt stay decryptable.

## Balance decryption in the portals

Revealing a balance and encrypting a transfer amount happen **in the browser**: the connected wallet
signs a decryption permit and `@zama-fhe/sdk` talks to Zama's relayer directly (`FheClientService`:
investor reveal and transfer and issuer view in `frontend-customer`, the operator and auditor panel in
`frontend-operator`). The backend is not involved. This works on Sepolia and Polygon Amoy.
