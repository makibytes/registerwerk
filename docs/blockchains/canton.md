---
title: Canton / Daml Ledger
description: Registerwerk's CIP-0056 registry and bond templates on Canton, and their production limits.
---

# Canton / Daml Ledger

Canton shows each participant only the parts of a transaction it is entitled to see. Registerwerk talks to a
participant's Ledger API v2 over gRPC (Daml Java bindings 3.7.5) and brings its own Daml package,
`registerwerk-registry` (`daml/`, SDK 3.7.4, Daml-LF 2.1): a registry that implements the released
version 1 of the Canton Network Token Standard (CIP-0056), and three bond templates.

!!! warning "Reference implementation"
    Verified against a Canton 3.7.5 sandbox. Nothing has been run against a public Canton Network
    synchronizer or a production participant.

## The registry

| Template | Role |
|---|---|
| `InstrumentRules` | One per instrument: the CIP-0056 `TransferFactory` and `AllocationFactory`, issuance, pause |
| `RegisteredHolding` | A position (CIP-0056 `Holding`): freeze, unfreeze, forced transfer, cancellation |
| `HolderEligibility` | The registry's approval that a party may receive the instrument |
| `RegisteredTransferOffer` | A pending transfer (`TransferInstruction`): the receiver accepts or rejects, the sender withdraws |
| `RegisteredAllocation` | Units set aside for one leg of a delivery-versus-payment settlement (`Allocation`) |

An instrument is identified by the registry party (`InstrumentId.admin`) and the Registerwerk asset id.
A deployment stores both as its contract address, `<admin party>#<asset id>`. Unlike contract ids, which
change with every choice, this address never changes.

Rules the templates enforce on the ledger:

- **Only the registry signs holdings.** The owner is an observer. The register can therefore correct,
  freeze and cancel positions without the holder's signature (§§ 24, 26 eWpG), as on the other chains.
- **Holders move units only through the factories**, with their own authority, to an eligible receiver, and
  only while the instrument is not paused. The check runs again when the receiver accepts. The registry
  supplies the current rules contract and the receiver's eligibility in the CIP-0056 choice context
  (`registerwerk.de/rules`, `registerwerk.de/receiver-eligibility`).
- **Inputs are fetched as the registry's own template.** Any party can write a template that implements the
  `Holding` interface and claims any instrument and amount. A factory that read inputs through the interface
  would turn such a claim into real units. The Daml tests include this attempt.
- **Whole units only.** Frozen and pending units cannot be spent. A pending transfer must be cancelled
  before the registry freezes or corrects its units.

## What the backend does

| Area | Implementation |
|---|---|
| Wallets | A Canton operator wallet is a party of the participant, which holds its keys (custody `PARTICIPANT`). Registerwerk allocates a new party or registers one the participant already hosts (`POST /api/v1/admin/wallets/canton-party`, step-up and second approver, reason `WALLET_CANTON_PARTY`). The chain's default wallet is the registry party of new instruments. |
| Deployment | `CANTON_TOKEN` creates `InstrumentRules`. `DAML_BOND_*` creates the rules and the bond contract in one transaction. |
| Registry operations | Issue (also records the receiver as eligible), forced transfer, freeze, unfreeze, cancellation, pause and resume, under `/api/v1/assets/{id}/deployments/{depId}/admin/`. `GET …/canton-holdings` lists the contract ids these take. |
| Register gates | A holding is looked up among the deployment's own instrument, so a request cannot reach another asset's units. Forced transfers check the Sperrvermerk on both parties and the Travel Rule. Unfreezing is refused while the owner is blocked. Issuance, forced transfer and cancellation are refused while the register is frozen. |
| Indexing | Resumable update stream over the CIP-0056 `Holding` interface. Only holdings of the registry's template signed by exactly the instrument's admin are booked. A split books the moved part; locking and freezing book nothing. |
| Finality | A committed update is final. |

**Not covered:** holder-initiated transfers and allocations are made by holders' own wallets through the
standard factories. Registerwerk offers no portal flow for them and no off-ledger registry API that serves
the choice context and disclosed contracts to external wallets; both would be needed before parties on
other participants can transfer. It also has no operation to revoke a `HolderEligibility`, and an active
Sperrvermerk is not propagated to Canton: freeze the affected holdings with the operations above.

Corporate-action `SETTLED` relies on the issuer/operator attestation workflow plus the committed lifecycle
choice. The bond choices record authorization on the ledger; they move neither cash nor holdings.

## Connection configuration

Use an explicit scheme. `grpcs://` (or `https://`) enables TLS; `grpc://` is explicit plaintext for local
development. A scheme-less value is accepted as plaintext with a warning and should not be used in
production.

```yaml
registerwerk:
  chains:
    canton:
      mainnet:
        ledger-api-url: "grpcs://participant.example.com:5001"
        synchronizer-id: ""           # id or alias; blank lets the participant choose
        user-id: "registerwerk"
        auth-token: "${CANTON_MAINNET_TOKEN}"
```

The synchronizer is resolved against the participant: a full id (`name::fingerprint`) is used as it is, an
alias is looked up among the connected synchronizers. The bearer token is only ever sent to the URL it is
configured for; a different URL in the chain or node settings gets no token. Only host and optional port
are accepted in URLs, and a token containing CR/LF is rejected.

The participant user needs `CanActAs` for the registry party (granted when Registerwerk allocates it on an
authenticated participant) and, for the indexer, `CanReadAsAnyParty`.

## Parties and privacy

The registry party signs the instrument's contracts. For bonds, the registry party is also the regulator
observer. The deployment's owner address, a Canton party, is the issuer observer; without one the registry
party stands in. A production setup should pass a distinct regulator party.

## Build and test

```bash
cd daml && dpm build && (cd test && dpm test)   # Daml Script tests
cd backend && ./mvnw verify                     # the Canton client and services are part of the normal build
CANTON_SANDBOX_IT=true ./mvnw verify            # additionally: DAR build and a Canton 3.7.5 sandbox in containers
```
