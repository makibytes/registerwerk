import { TradeExecution } from '../../core/models';

/** Disputing moves the trade to PAYMENT_UNRESOLVED; the reservation is NOT released (8A-07). */
export const PAYMENT_DISPUTED_TOAST =
  "Payment disputed. The trade is now 'payment unresolved'; the units stay reserved until a registry operator resolves it.";

/** A FAILED trade with a declared payment was not auto-released: say so instead of "units were released". */
export function failedExplanation(trade: Pick<TradeExecution, 'paymentReference' | 'paymentDeclaredAt'>): string {
  return trade.paymentReference || trade.paymentDeclaredAt
    ? 'A payment was declared; the units were not automatically released - contact the registry operator.'
    : 'The trade did not go through. The units were released.';
}

/** What a status means for a trade that settles on chain; null where the general wording already fits. */
export function onChainExplanation(trade: Pick<TradeExecution, 'settlementStatus' | 'failureReason'>): string | null {
  switch (trade.settlementStatus) {
    case 'PENDING':
      return 'The units are reserved. The buyer pays into the settlement contract; the register follows the chain.';
    case 'PAYMENT_LOCKED':
      return 'The payment is in the settlement contract. The seller delivers and is paid in one transaction.';
    case 'SETTLED':
      return 'Settled on chain: units and payment changed hands in one transaction.';
    case 'CANCELLED':
      return trade.failureReason ?? null;
    default:
      return null;
  }
}
