import type { Address, Hash, Hex } from 'viem';
import type { WalletService } from '../wallet/wallet.service';
import { dvpSettlementAbi } from '../wallet/abi/dvp-settlement.abi';
import type { TradeDvp } from '../models';

type WalletPort = Pick<WalletService, 'address' | 'connect' | 'ensureChain' | 'ensureAllowance' | 'writeContract' | 'waitForTransaction'>;

/** Connects, switches network and makes sure the wallet is the account the trade was agreed for. */
async function prepare(wallet: WalletPort, trade: TradeDvp, requiredWallet: string): Promise<Address> {
  if (!wallet.address()) await wallet.connect();
  await wallet.ensureChain(trade.chainId, trade.chainName);
  if (wallet.address()?.toLowerCase() !== requiredWallet.toLowerCase()) {
    throw new Error(`Switch your wallet to the account ${requiredWallet}: the trade was agreed for it.`);
  }
  return trade.settlementContract as Address;
}

async function send(wallet: WalletPort, contract: Address, functionName: string, args: readonly unknown[]): Promise<Hash> {
  const hash = await wallet.writeContract({ address: contract, abi: dvpSettlementAbi, functionName, args });
  await wallet.waitForTransaction(hash);
  return hash;
}

/** The buyer's payment goes into the contract, which releases it only against the agreed units. */
export async function payIn(wallet: WalletPort, trade: TradeDvp): Promise<Hash> {
  const contract = await prepare(wallet, trade, trade.buyerWallet);
  const amount = BigInt(trade.paymentAmount);
  await wallet.ensureAllowance(trade.paymentToken as Address, contract, amount);
  return send(wallet, contract, 'lockPayment', [
    trade.clientRef as Hex,
    trade.sellerWallet as Address,
    trade.assetToken as Address,
    BigInt(trade.assetAmount),
    trade.paymentToken as Address,
    amount,
    BigInt(Math.floor(Date.parse(trade.expiresAt) / 1000)),
  ]);
}

/** The seller's units go to the buyer and the payment to the seller, in one transaction or not at all. */
export async function deliver(wallet: WalletPort, trade: TradeDvp): Promise<Hash> {
  const contract = await prepare(wallet, trade, trade.sellerWallet);
  await wallet.ensureAllowance(trade.assetToken as Address, contract, BigInt(trade.assetAmount));
  return send(wallet, contract, 'settle', [trade.tradeId as Hex, trade.termsHash as Hex]);
}

/** Returns the payment to the buyer: the seller may at any time, the buyer after the deadline. */
export async function returnPayment(wallet: WalletPort, trade: TradeDvp): Promise<Hash> {
  const contract = await prepare(wallet, trade, trade.side === 'BUY' ? trade.buyerWallet : trade.sellerWallet);
  return send(wallet, contract, 'cancel', [trade.tradeId as Hex]);
}
