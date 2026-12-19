import { ConfidentialTransfer as ConfidentialTransferEvent } from '../generated/templates/ConfidentialERC20/ConfidentialERC20'
import { ConfidentialToken, ConfidentialTokenEvent } from '../generated/schema'
import { Address, BigInt, Bytes } from '@graphprotocol/graph-ts'

/**
 * `handle` is a bytes32 since fhevm-solidity 0.14 (it was a uint256 in FHEVM 0.6). The schema keeps it as a
 * BigInt, the same number as before, so consumers of the GraphQL API are unaffected: the 32 bytes are
 * big-endian, graph-ts reads them little-endian, hence the reversal.
 */
function handleAsBigInt(handle: Bytes): BigInt {
  return BigInt.fromUnsignedBytes(changetype<Bytes>(handle.slice(0).reverse()))
}

/**
 * Lifecycle-event ingestion for confidential (Zama fhEVM) tokens  —
 * previously no event-log ingestion existed for these contracts at all, so a holder-initiated
 * ConfidentialTransfer was invisible to the backend and could never be evaluated for Travel Rule.
 * `handle` stays an opaque FHE ciphertext handle here — only the backend's registered-viewer
 * operator-decrypt call (via the Zama Relayer) can ever turn it into a real amount.
 */
function newEvent(tokenId: string, txHash: string, logIndex: string, eventType: string): ConfidentialTokenEvent {
  let id = txHash + '-' + logIndex
  let e = new ConfidentialTokenEvent(id)
  e.token = tokenId
  e.eventType = eventType
  e.projectionStatus = 'EVENT_DERIVED'
  return e
}

/** ERC-7984 reports a mint as a transfer from, and a burn as a transfer to, the zero address. */
export function handleConfidentialTransfer(event: ConfidentialTransferEvent): void {
  let token = ConfidentialToken.load(event.address.toHexString())
  if (token == null) return

  let isMint = event.params.from.equals(Address.zero())
  let isBurn = event.params.to.equals(Address.zero())
  let e = newEvent(token.id, event.transaction.hash.toHexString(), event.logIndex.toString(),
    isMint ? 'MINT' : isBurn ? 'BURN' : 'TRANSFER')
  if (!isMint) e.from = event.params.from
  if (!isBurn) e.to = event.params.to
  e.handle = handleAsBigInt(event.params.amount)
  e.blockNumber = event.block.number
  e.blockTimestamp = event.block.timestamp
  e.transactionHash = event.transaction.hash
  e.logIndex = event.logIndex
  e.save()
}
