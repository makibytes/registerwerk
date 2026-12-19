---
title: Moving a holder to a new wallet
description: The holder key migration — how a holder whose wallet key is lost, stolen or no longer safe gets their positions onto a new wallet, and what happens to on-chain movements the registry did not make.
---

# Moving a holder to a new wallet

A holder's wallet key can be lost, stolen, or use a signature scheme that is no longer trusted. A **key migration**
moves that holder's positions to a new wallet without needing the old key. The register entry stays the same entry,
with its reference, third-party rights and restrictions; only the wallet address changes, after the chain has moved.

!!! note "Engineering behaviour, not a legal statement"
    Whether a change made this way has legal effect on the holder's rights depends on the operator, the instrument and
    the jurisdiction. Registerwerk records who asked, how the holder was identified, who approved and what moved. See
    the [eWpG notes](../../legal/ewpg.md).

## The steps

| Step | Who | Protection |
|---|---|---|
| Request: old wallet, new wallet, reason | The holder in the customer portal (**My positions → Move to a new wallet**), or a `REGISTRY_ADMIN` for them | A holder must sign a text with the new wallet if it is an EVM address |
| Identity check: method and where the evidence is filed | `REGISTRY_ADMIN` or `COMPLIANCE_OFFICER`, **not the person who filed the request** | Step-up |
| Freeze the old wallet (optional) | `REGISTRY_ADMIN` | None, like every freeze: it moves nothing |
| Move the positions | `REGISTRY_ADMIN` | Step-up and a second approver (`HOLDER_KEY_MIGRATION`) |
| Confirmation | The registry, from the indexed chain | — |

The operator side is **Key Migration** in the operator portal (`/api/v1/holder-key-migrations`).

A signature of the **old** key is never accepted as proof of anything: that key may be exactly the one that is broken
or stolen. Identify the holder another way (in person, video identification, a notarised declaration, a call back to
a contact you already have) and check that the new address really is theirs, above all where no signature could be
checked (non-EVM wallets and requests you file yourself).

A request is refused when the holder or either wallet is under a
[Sperrvermerk](../../compliance/sperrvermerk.md), the new wallet is registered to another holder or already holds one
of the assets, one of the wallets has another open migration or an open subscription order, or the new address is not
of the same kind of chain as the old one.

It can be rejected (operator) or withdrawn (holder, before the identity check) only while nothing has been sent.

## What moves how

| Position | How it moves |
|---|---|
| ERC-20 and ERC-3643 on an EVM chain, ERC-20 on Starknet | The registry forces the transfer. It is confirmed once the indexed, finalized balance of the old wallet is zero and the units are at the new one |
| Every other token standard, including Soroban (Stellar), Solana and Canton | Move the units with the standard's own tools, then **Record transfer**. It needs an indexed, finalized transfer from the old to the new wallet; on Solana and Stellar, where transfers between holders cannot be observed, a written statement of how you checked is accepted instead |
| An asset with no deployment | The register entry alone is re-pointed |

- **ERC-3643** needs the new wallet in the identity registry first. The first execution registers it; once that is
  confirmed, use **Send what is due** (with a second approver again).
- **Send what is due** is safe to repeat. It skips what is on its way and repeats what failed. A position that was not
  sent says why (for example, the deployment's indexer is behind).
- While a migration is under way, the new wallet has a temporary register entry of zero units, so that the transfer
  may go to it and the holder sync recognises it. It is closed when the units have arrived.
- Where the chain showed nothing at the old wallet (nothing minted yet), or cannot be observed, the register's own
  number of units is kept.
- The chain only ever receives the reference `Registerwerk holder key migration <id>`, no personal data.
- Record-date positions from before the move are attributed to the new wallet.

## What does not move

The page lists what the old wallet keeps, so that you can remove it: an organisation wallet binding
([binding a wallet](../../customer/workspaces/company-admin.md#binding-a-wallet)), a token administrator grant, or an open
lending position (which only its own key can close). The holder's old key keeps these rights until somebody removes
them.

A frozen old wallet **stays frozen**. Unfreezing is a separate action with a second approver, and after a theft there
is usually no reason to do it. The old wallet is taken off the token's whitelist or identity registry, so nothing
can be sent to it any more.

## Under a declared algorithm break

With an algorithm declared BROKEN, the registry refuses to sign with it, so the freeze and the forced transfer need a
[break-glass window](../security/algorithm-break-playbook.md#first-hour-contain). Open it for as long as the work
takes and close it afterwards. A new wallet of the same broken scheme is only an improvement while the old key is
exposed and the new one is not.

## Divergence cases

The registry watches for units that moved **without it**: every finalized transfer (not a mint) that it did not submit
itself,

- out of a wallet with an open migration, since the request was filed, and
- anywhere on a chain whose holder signature scheme is declared BROKEN, since the registry first saw it so.

A move from a replaced wallet to its new one is expected once the identity check is recorded, however it was made.
Each other one opens a case under **Key Migration** (`/api/v1/register-divergences`), raises the `RegisterDivergenceOpen`
alert (`registerwerk_register_divergence_open_cases`) and, for ERC-20, ERC-721, ERC-1155 and ERC-3643 tokens, submits
a **pause** of the token. The case says what happened to the pause; where the registry cannot pause (other standards,
or a broken algorithm without a break-glass window), pause it yourself.

!!! warning "A holder's own transfer counts too"
    The registry cannot tell a thief from the holder: a holder who still uses a wallet that is being migrated pauses
    the token for everybody. Tell holders to stop using the old wallet, or set
    `REGISTER_DIVERGENCE_AUTO_PAUSE=false` and pause by hand.

Compare the movement with the register, correct what needs correcting, and **Resolve** the case with what you found
(step-up). A paused token stays paused until you unpause it, which needs a second approver.

Only what the indexer records is seen: a chain without a working indexer is not watched, and transfers between
holders on Solana and Stellar are not observable at all.

Settings: [`REGISTER_DIVERGENCE_INTERVAL`, `_AUTO_PAUSE`, `_LOOKBACK`](../configuration/environment-settings.md#register-calendar-and-holder-sync).
