---
title: Canton Token and Daml Bonds
description: The CIP-0056 CANTON_TOKEN standard and Registerwerk's Daml bond templates on Canton.
---

# Canton Token and Daml Bonds

Registerwerk's Daml package `registerwerk-registry` contains a registry for the Canton Network Token
Standard (CIP-0056, version 1 interfaces) and three bond templates under `Registerwerk.Bond.*`. The bond
templates model an eWpG instrument's terms and on-ledger lifecycle. They are not Daml Finance templates,
and their choices move neither cash nor holdings. The [Canton chain page](../blockchains/canton.md)
describes the registry, the backend operations and their limits.

## Supported types

| Token enum | On the ledger | Lifecycle |
|---|---|---|
| `CANTON_TOKEN` | `InstrumentRules`; positions are CIP-0056 holdings | Issue, forced transfer, freeze, cancellation, pause |
| `DAML_BOND_FIXED` | `FixedRateBond` + `InstrumentRules` | Coupon authorization, redemption, early call |
| `DAML_BOND_FLOATING` | `FloatingRateBond` + `InstrumentRules` | Rate fixing plus the fixed-bond lifecycle |
| `DAML_BOND_ZERO` | `ZeroCouponBond` + `InstrumentRules` | Redemption, early call |

Bond positions are holdings of the instrument with the same asset id, so the token operations apply to
bonds too. Suspending a bond means pausing its instrument. All of them count whole units.

## Terms mapping

`AssetBondTerms` is encoded into `EwpgBondTerms`: asset ID, face value, ISO currency, issue and maturity
dates, day-count convention, payment frequency, callability and call schedule. The instrument-specific
fields are the fixed coupon rate, the reference rate, spread and latest fixing, or the issue price. Complete
terms are validated before any command is built.

The registry party signs the bond contract; the issuer and the regulator observe it. Non-terminal choices
(`PayCoupon`, `FixRate`) replace the contract, so the backend looks up the live contract on the ledger
before each choice instead of storing its id.

## Lifecycle and settlement meaning

`PayCoupon`, `Redeem` and `EarlyCall` are ledger records of registry authorization and lifecycle, not
payment instructions to holders. The backend's corporate-action flow requires issuer attestation and a
separate operator confirmation before dispatch; after the Daml choice commits, it records the action as
settled. This is suitable only where that dual-control attestation is the authoritative evidence that the
external cash and holding legs were completed. Otherwise, integrate a payment adapter and reconciliation
proof before using the `SETTLED` state operationally. After redemption, cancel the positions with the
cancellation operation.

## Build verification

```bash
cd daml && dpm build && (cd test && dpm test)
cd ../backend && CANTON_SANDBOX_IT=true ./mvnw verify
```

The Daml tests cover the templates' rules; the sandbox test runs the backend against a real participant.
Neither proves conformance with a particular synchronizer, party topology or production setup.
