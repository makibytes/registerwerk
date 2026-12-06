---
title: Register units
description: The register counts whole units - how bond and fund tokens are deployed (decimals = 0), what the registry refuses on any other token, and what to do about it.
---

# Register units { #register-units }

**The register counts whole units. One token is one unit of the security.**

The register's amounts - a holder's nominal amount and every indexed transfer - are the token's **raw base
units**; the indexer writes them without scaling. Coupon and redemption maths (`amountPerUnit x nominal`), the
primary-market mint (the allocated amount is sent to the token as it is) and secondary trading (quantity and price
per unit) all read those amounts as whole units. On a token with 18 decimals every one of them would be wrong by a
factor of 10^18, so the registry does not scale: it deploys bond and fund tokens with `decimals = 0` and refuses to
run any of those flows on a token that does not count in whole units.

## What is deployed { #what-is-deployed }

| Standard | Decimals of a new deployment |
|---|---|
| ERC-20 (`EwpgERC20`), ERC-3643 (T-REX), ERC-721, ERC-1155, ERC-3525 (EVM and Starknet), SPL / Token-2022, Daml bonds | **0** |
| ERC-4626 / ERC-7540 vault shares (follow the underlying asset), confidential tokens, Canton tokens | not under the registry's control - recorded as *unknown*, **refused** |

The decimals are recorded on the deployment (`asset_deployment.token_decimals`). Deployments created before this
rule keep what the earlier code deployed (for example 18 for ERC-20 and ERC-3643), so they are refused too.

## Units and nominal value { #units-and-nominal }

A holder's count is a number of units. What one unit is worth is a separate figure: the bond's face value, or the
asset's denomination when there are no bond terms. The nominal amount the portals show is units × that value, in the
asset's currency.

- The **issue size** is a money amount, the total nominal in the asset's currency. An allocation is capped so that
  units × the value of one unit does not exceed it. The issuance wizard asks for a denomination together with an issue
  size, and the API refuses an issue size that is not a whole multiple of the denomination.
- The **amount due** of a subscription is allocated units × the value of one unit × the issue price (100 % unless the
  bond terms say otherwise), rounded in the currency's minor units, and is fixed when the allocation is made. An
  underpayment is refused.
- An asset with neither a face value nor a denomination **fails closed**: allocation and payment confirmation answer
  `409`. An asset created before this rule without a denomination needs one (an operator amendment) first.
- The portals show units and nominal in separate columns. An asset without a denomination shows units only and is left
  out of the currency totals.

## What is refused { #what-is-refused }

Any asset with a live (pending or confirmed) deployment whose decimals are not exactly 0 - including unknown - is
refused, fail closed, with a `409` that names the deployment and its decimals:

- **Corporate actions** (coupons, redemption, dividends, splits, calls): the record-date snapshot is not taken; the
  action is parked as `SNAPSHOT_BLOCKED` with the reason, audited and alerted, and retried every day.
- **Subscriptions**: allocation and settlement (the mint).
- **Trading**: creating a listing, buying and settling a trade.
- **Redemption**: starting the redemption of the asset (the burn amounts are the register's raw base units).

An asset without any deployment (an off-chain register) has nothing to scale and is not affected.

!!! warning "How to fix a refused asset"
    The token cannot be changed in place. Deploy the asset again with a whole-unit token (`decimals = 0`) and move
    the register to it. Nothing is paid, minted or traded in the meantime.
