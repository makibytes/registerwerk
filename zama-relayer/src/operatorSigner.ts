import { privateKeyToAccount, type PrivateKeyAccount } from 'viem/accounts';
import type { RelayerConfig } from './config.js';

/**
 * The dedicated "operator-decrypt" account, whose signature on a decryption permit authorises headless
 * decryption for the registry operator/auditor viewer role (see {@link RelayerConfig.operatorDecryptPrivateKey}
 * for why it is deliberately NOT an on-chain transaction-signing wallet). Its address must be a registered
 * viewer (`isViewer(address)`) on the confidential token, or the KMS refuses to decrypt: an unregistered key
 * does not silently succeed.
 */
export function loadOperatorAccount(config: RelayerConfig): PrivateKeyAccount {
  if (!config.operatorDecryptPrivateKey) {
    throw new Error(
      'OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED is not configured — the headless operator/auditor decrypt ' +
      'path is unavailable until it is set. Encrypt-input and public-decrypt do not need this key.'
    );
  }
  return privateKeyToAccount(config.operatorDecryptPrivateKey);
}
