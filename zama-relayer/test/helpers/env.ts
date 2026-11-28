import { EnvVarKekProvider } from '../../src/kekProvider.js';

export const API_KEY = 'test-relayer-api-key';
export const RPC_URL = 'http://rpc.test.invalid';
export const OPERATOR_KEY = `0x${'1'.repeat(64)}` as const;
export const MASTER_KEY = 'test-kek-master-key';

/** The minimum environment `loadConfig` needs, plus overrides. */
export const baseEnv = (extra: Record<string, string | undefined> = {}) =>
  ({ RELAYER_API_KEY: API_KEY, NETWORK_RPC_URL: RPC_URL, ...extra });

/** The operator-decrypt key as it is configured: envelope-encrypted with the env KEK. */
export function wrappedOperatorKey(rawKey: string = OPERATOR_KEY, masterKey: string = MASTER_KEY) {
  const wrapped = new EnvVarKekProvider(masterKey).wrap(Buffer.from(rawKey.slice(2), 'hex'));
  return { OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED: `0x${wrapped.toString('hex')}`, RELAYER_KEK_MASTER_KEY: masterKey };
}
