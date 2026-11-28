/**
 * The Zama SDK instance this sidecar wraps (`@zama-fhe/sdk`, which drives `@fhevm/sdk`).
 *
 * One instance per process: encrypting needs the network's FHE public key (fetched from the relayer once),
 * and operator decryption reuses its decryption permit and ML-KEM transport key pair until they expire.
 * Both are kept in memory only, never persisted.
 */
import { MemoryStorage, ZamaSDK, createConfig } from '@zama-fhe/sdk';
import { mainnet, polygon, polygonAmoy, sepolia, type FheChain } from '@zama-fhe/sdk/chains';
import { node } from '@zama-fhe/sdk/node';
import { ViemProvider, ViemSigner } from '@zama-fhe/sdk/viem';
import { createPublicClient, createWalletClient, defineChain, http } from 'viem';
import type { RelayerConfig } from './config.js';
import { loadOperatorAccount } from './operatorSigner.js';

const PRESETS = { sepolia, mainnet, polygon, 'polygon-amoy': polygonAmoy } as const;

const SECONDS_PER_DAY = 86_400;

let cached: ZamaSDK | null = null;

export function getFheSdk(config: RelayerConfig): ZamaSDK {
  cached ??= createFheSdk(config);
  return cached;
}

/** Exposed for tests — allows resetting the module-level cache between test cases. */
export function _resetFheSdkCacheForTests(): void {
  cached?.terminate();
  cached = null;
}

/** The FHE chain definition: a Zama preset (with this deployment's RPC endpoint) or a fully custom one. */
export function fheChain(config: RelayerConfig): FheChain {
  const auth = config.relayerApiKey
    ? { auth: { __type: 'ApiKeyHeader' as const, value: config.relayerApiKey } }
    : {};
  if (config.preset === 'custom') {
    const custom = config.custom;
    if (!custom) {
      throw new Error('ZAMA_CONFIG_PRESET=custom requires the full custom.* configuration block.');
    }
    return { ...custom, id: config.chainId, network: config.networkUrl, registryAddress: undefined, ...auth };
  }
  return { ...PRESETS[config.preset], network: config.networkUrl, ...auth };
}

function createFheSdk(config: RelayerConfig): ZamaSDK {
  const chain = fheChain(config);
  const viemChain = defineChain({
    id: chain.id,
    name: `fhevm-${chain.id}`,
    nativeCurrency: { name: 'Ether', symbol: 'ETH', decimals: 18 },
    rpcUrls: { default: { http: [config.networkUrl] } },
  });
  const transport = http(config.networkUrl);
  // Without an operator key there is no signer: encryption and public decryption still work, operator
  // decryption is refused by the route (loadOperatorAccount).
  const signer = config.operatorDecryptPrivateKey
    ? new ViemSigner({
        walletClient: createWalletClient({ account: loadOperatorAccount(config), chain: viemChain, transport }),
      })
    : undefined;
  return new ZamaSDK(
    createConfig({
      chains: [chain],
      relayers: { [chain.id]: node() },
      provider: new ViemProvider({ publicClient: createPublicClient({ chain: viemChain, transport }) }),
      signer,
      storage: new MemoryStorage(),
      permitTTL: config.operatorDecryptDurationDays,
      transportKeyPairTTL: config.operatorDecryptDurationDays * SECONDS_PER_DAY,
      telemetry: 'off', // no SDK usage labels on relayer requests
    }),
  );
}
