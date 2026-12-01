---
title: An issuance from start to finish
description: One bond from the issuer’s draft to the investors’ positions, in the customer and operator portals, with video and screenshots.
---

# An issuance from start to finish { #an-issuance-from-start-to-finish }

One bond goes from the issuer’s draft to two investors’ positions. The issuer and the investors use the customer portal; the registry staff use the operator portal. The pictures and the video come from a scripted run against the demo stack. All companies and people are fictitious.

!!! note "What is real here"
    The token is a real ERC-20 contract on the demo’s local development chain (Anvil, under Sepolia’s chain id). Nothing touches a public network. **No money moves:** the payment step records the registrar’s confirmation that cash arrived. The walkthrough shows how the software behaves, not that an issuance is lawful.

<video controls preload="metadata" width="100%" poster="../../assets/walkthrough/01-issuer-draft.png">
  <source src="../../assets/walkthrough/issuance.mp4" type="video/mp4">
  Your browser cannot play the video; the screenshots below show the same steps.
</video>

## 1. The issuer drafts a bond { #draft }

The issuer describes the instrument, picks the jurisdiction, attaches a term sheet, chooses Ethereum, testnet and ERC-20, and submits the draft for approval.

![The new-issuance form in the customer portal](../assets/walkthrough/01-issuer-draft.png)

## 2. The registrar reviews and approves { #review-and-approve }

The issuance appears in the operator portal. The KYC checklist on this screen informs the reviewer; approval is possible while it still reports missing documents, as it does for this demo company.

![The issuance under review in the operator portal](../assets/walkthrough/02-registrar-review.png)

## 3. The issuer deploys, the registrar issues { #deploy-and-issue }

The issuer deploys the token from the customer portal. Once the deployment is final, the registrar marks the asset as issued, which opens the primary market.

![The confirmed deployment](../assets/walkthrough/03-registrar-deployment.png)

## 4. Two investors subscribe { #subscribe }

Each investor enters the asset’s id, which the issuer shares with them, a wallet already bound to their company, and the amount. Together they ask for 12,000 units of an issue of 10,000.

![An investor’s subscription order](../assets/walkthrough/04-investor-order.png)

## 5. The registrar allocates { #allocate }

The second order is scaled down to 4,000 units. The customer portal has no screen on which an issuer allocates, although the API allows it.

![The allocation of an oversubscribed issue](../assets/walkthrough/05-registrar-allocation.png)

## 6. The investors accept { #accept }

Each investor accepts the allocation and receives a payment reference and deadline.

![The payment instructions after accepting](../assets/walkthrough/06-investor-payment.png)

## 7. The registrar confirms payment and files the settlement { #file-the-settlement }

With a one-time code the registrar confirms that the payment arrived. Settling also admits the investor’s wallet to the token, so it needs a **second approver**: the dialog files the exact request and waits. This bond has one unit per euro and no bond terms yet, so the software cannot compute the amount due and records the amount the registrar enters ([known limitations](../platform/known-limitations.md)).

![The settlement dialog waiting for a second approver](../assets/walkthrough/07-registrar-four-eyes.png)

## 8. A second person approves { #second-approval }

A compliance officer sees the exact request in their approval inbox and approves it with their own one-time code. The approval is single use and bound to this request.

![The request in the second approver’s inbox](../assets/walkthrough/08-approver-inbox.png)

## 9. The investor holds the position { #position }

The registrar then confirms with their own code. One `mintAndWhitelist` transaction whitelists the wallet and mints. The order stays pending until the mint is final and indexed, here by the [RPC fallback indexer](../operator/indexers/evm-rpc.md); the holder sync then credits the register.

![The new position in the investor’s portfolio](../assets/walkthrough/09-investor-position.png)

## 10. The issuer sees the register { #register }

The issuer’s view of the issuance lists both investors with their units.

![The register holders in the issuer’s view](../assets/walkthrough/10-issuer-register.png)

## Record it yourself { #record-it-yourself }

The script fails on page errors, console errors and failed requests. It needs a freshly seeded stack, because it creates this one bond.

```bash
docker compose down -v && docker compose up -d --build --wait   # with a copy of .env.example.test
cd docs && npm ci && npm run record:walkthrough && ./scripts/render-walkthrough.sh
```
