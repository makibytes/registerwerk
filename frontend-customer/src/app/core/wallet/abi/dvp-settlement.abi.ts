/** The parts of `DvpSettlement.sol` a trade's two parties call, with the refusals a wallet should name. */
export const dvpSettlementAbi = [
  {
    type: 'function', name: 'lockPayment', stateMutability: 'nonpayable',
    inputs: [
      { name: 'clientRef', type: 'bytes32' },
      { name: 'seller', type: 'address' },
      { name: 'assetToken', type: 'address' },
      { name: 'assetAmount', type: 'uint256' },
      { name: 'paymentToken', type: 'address' },
      { name: 'paymentAmount', type: 'uint256' },
      { name: 'expiry', type: 'uint64' },
    ],
    outputs: [{ name: 'tradeId', type: 'bytes32' }],
  },
  {
    type: 'function', name: 'settle', stateMutability: 'nonpayable',
    inputs: [{ name: 'tradeId', type: 'bytes32' }, { name: 'expectedTermsHash', type: 'bytes32' }],
    outputs: [],
  },
  {
    type: 'function', name: 'cancel', stateMutability: 'nonpayable',
    inputs: [{ name: 'tradeId', type: 'bytes32' }],
    outputs: [],
  },
  { type: 'error', name: 'ContractPaused', inputs: [] },
  { type: 'error', name: 'TradeAlreadyExists', inputs: [{ name: 'tradeId', type: 'bytes32' }] },
  { type: 'error', name: 'TradeNotLocked', inputs: [{ name: 'tradeId', type: 'bytes32' }] },
  { type: 'error', name: 'TradeExpired', inputs: [{ name: 'tradeId', type: 'bytes32' }, { name: 'expiry', type: 'uint64' }] },
  { type: 'error', name: 'TradeNotExpired', inputs: [{ name: 'tradeId', type: 'bytes32' }, { name: 'expiry', type: 'uint64' }] },
  { type: 'error', name: 'InvalidTrade', inputs: [] },
  {
    type: 'error', name: 'TermsMismatch',
    inputs: [
      { name: 'tradeId', type: 'bytes32' },
      { name: 'expectedTermsHash', type: 'bytes32' },
      { name: 'actualTermsHash', type: 'bytes32' },
    ],
  },
  { type: 'error', name: 'PartyFrozen', inputs: [{ name: 'tradeId', type: 'bytes32' }, { name: 'party', type: 'address' }] },
] as const;
