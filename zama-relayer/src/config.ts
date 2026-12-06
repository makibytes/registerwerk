/**
 * Environment-driven configuration for the relayer sidecar.
 *
 * The network is either one of Zama's chain presets (their host-contract addresses and relayer URL come from
 * `@zama-fhe/sdk/chains`) or "custom", where every address is read from the environment, mirroring the
 * Solidity side's injected `FhevmInfra`. The RPC endpoint is always configured explicitly.
 */
import { createKekProvider } from './kekProvider.js';
import { fromHex } from './hex.js';

export const PRESET_NAMES = ['sepolia', 'mainnet', 'polygon', 'polygon-amoy', 'custom'] as const;
export type Preset = (typeof PRESET_NAMES)[number];

type HexAddress = `0x${string}`;

export interface RelayerConfig {
  port: number;
  /** Only used for preset === 'custom'; a preset brings its own chain id. */
  chainId: number;
  preset: Preset;
  /** Ethereum/Polygon JSON-RPC endpoint of the configured network. */
  networkUrl: string;
  /** Only for preset === 'custom': everything a Zama chain preset would otherwise provide. */
  custom?: {
    relayerUrl: string;
    gatewayChainId: number;
    aclContractAddress: HexAddress;
    kmsContractAddress: HexAddress;
    inputVerifierContractAddress: HexAddress;
    verifyingContractAddressDecryption: HexAddress;
    verifyingContractAddressInputVerification: HexAddress;
  };
  /** Zama hosted-relayer API key (`FHE_RELAYER_API_KEY`), required by hosted relayers that authenticate. */
  relayerApiKey?: string;
  /**
   * The dedicated "operator-decrypt" key, used ONLY to sign decryption permits for the registry
   * operator/auditor viewer role (see `routes/operatorDecrypt.ts`). Deliberately NOT any chain's on-chain
   * transaction-signing wallet: a compromised sidecar could then decrypt balances it is a viewer on, but
   * not move funds. Its address must be a registered viewer (`addViewer` / the factory's
   * `initialViewers`) on the confidential tokens the operator reconciles.
   *
   * It is only accepted envelope-encrypted: `OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED` +
   * `RELAYER_KEK_MASTER_KEY` (AES-256-GCM under an HKDF-SHA-384 key, {@link createKekProvider}, the
   * backend's `EnvVarKekProvider` scheme), unwrapped once at boot. Produce it offline with
   * `npm run wrap-operator-key -- <rawKeyHex>` when provisioning or rotating the key.
   */
  operatorDecryptPrivateKey?: HexAddress;
  /** How long a decryption permit stays valid, in days. */
  operatorDecryptDurationDays: number;
  /**
   * Shared-secret bearer token every `/v1/*` request must present. Required, like the backend's
   * `JWT_DEV_SECRET`: this sidecar's decrypt capability is at least as sensitive as the backend's
   * JWT-gated endpoints, so there is no disabled-by-default toggle.
   */
  apiKey: string;
}

/**
 * `RELAYER_PRODUCTION_MODE=true` is the dedicated switch for the hardening below. It is NOT keyed
 * off NODE_ENV: the Dockerfile bakes NODE_ENV=production into every image, so the Compose demo
 * relayer would otherwise already run "in production".
 */
function isTrue(env: NodeJS.ProcessEnv, name: string): boolean {
  return (env[name] ?? '').trim().toLowerCase() === 'true';
}

/** The shortest `RELAYER_API_KEY` production mode accepts (bytes), as for the backend's `JWT_DEV_SECRET`. */
const MIN_PRODUCTION_API_KEY_BYTES = 32;

/**
 * An integer from the environment within [min, max]. `Number('abc')` is NaN and `Number('')` is 0; a NaN
 * port or an EIP-712 `durationDays` would only fail much later, far from the typo that caused it.
 */
function intEnv(env: NodeJS.ProcessEnv, name: string, fallback: number, min: number, max: number): number {
  const raw = (env[name] ?? '').trim();
  const value = raw === '' ? fallback : Number(raw);
  if (!Number.isInteger(value) || value < min || value > max) {
    throw new Error(`${name} must be an integer between ${min} and ${max}, got: ${raw === '' ? fallback : raw}`);
  }
  return value;
}

function requireEnv(env: NodeJS.ProcessEnv, name: string): string {
  const value = env[name];
  if (!value || value.trim() === '') {
    throw new Error(`Missing required environment variable: ${name}`);
  }
  return value;
}

export function loadConfig(env: NodeJS.ProcessEnv = process.env): RelayerConfig {
  const preset = (env.ZAMA_CONFIG_PRESET ?? 'sepolia').toLowerCase() as Preset;
  if (!PRESET_NAMES.includes(preset)) {
    throw new Error(`ZAMA_CONFIG_PRESET must be one of ${PRESET_NAMES.join(', ')}, got: ${preset}`);
  }

  const productionMode = isTrue(env, 'RELAYER_PRODUCTION_MODE');
  if (productionMode && (env.OPERATOR_DECRYPT_DURATION_DAYS ?? '').trim() === '') {
    // The viewer decryption permit is signed once and valid this long; the default (365) is too long to
    // adopt silently, so production mode makes the choice explicit (T7-07).
    throw new Error(
      'RELAYER_PRODUCTION_MODE=true requires OPERATOR_DECRYPT_DURATION_DAYS to be set explicitly'
    );
  }

  const config: RelayerConfig = {
    port: intEnv(env, 'PORT', 3001, 1, 65535),
    chainId: intEnv(env, 'CHAIN_ID', 11155111, 1, Number.MAX_SAFE_INTEGER),
    preset,
    networkUrl: requireEnv(env, 'NETWORK_RPC_URL'),
    relayerApiKey: env.FHE_RELAYER_API_KEY?.trim() || undefined,
    // The KMS accepts a decryption permit of at most 365 days.
    operatorDecryptDurationDays: intEnv(env, 'OPERATOR_DECRYPT_DURATION_DAYS', 365, 1, 365),
    apiKey: requireEnv(env, 'RELAYER_API_KEY'),
  };

  if (preset === 'custom') {
    const address = (name: string) => requireEnv(env, name) as HexAddress;
    config.custom = {
      relayerUrl: requireEnv(env, 'RELAYER_URL'),
      gatewayChainId: intEnv(env, 'GATEWAY_CHAIN_ID', Number.NaN, 1, Number.MAX_SAFE_INTEGER),
      aclContractAddress: address('ACL_CONTRACT_ADDRESS'),
      kmsContractAddress: address('KMS_CONTRACT_ADDRESS'),
      inputVerifierContractAddress: address('INPUT_VERIFIER_CONTRACT_ADDRESS'),
      verifyingContractAddressDecryption: address('VERIFYING_CONTRACT_ADDRESS_DECRYPTION'),
      verifyingContractAddressInputVerification: address('VERIFYING_CONTRACT_ADDRESS_INPUT_VERIFICATION'),
    };
  }

  if (productionMode && Buffer.byteLength(config.apiKey, 'utf8') < MIN_PRODUCTION_API_KEY_BYTES) {
    throw new Error(
      `RELAYER_PRODUCTION_MODE=true requires RELAYER_API_KEY to be at least ${MIN_PRODUCTION_API_KEY_BYTES} bytes ` +
      '(it is the only credential in front of the decryption capability)'
    );
  }

  config.operatorDecryptPrivateKey = resolveOperatorDecryptPrivateKey(env, productionMode);

  return config;
}

function resolveOperatorDecryptPrivateKey(
  env: NodeJS.ProcessEnv, productionMode: boolean
): HexAddress | undefined {
  if ((env.OPERATOR_DECRYPT_PRIVATE_KEY ?? '').trim() !== '') {
    // Refused rather than ignored: a deployment that still sets it would silently lose operator decrypt.
    throw new Error(
      'OPERATOR_DECRYPT_PRIVATE_KEY (plaintext) is no longer accepted: wrap the key with ' +
      '`npm run wrap-operator-key` and set OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED + RELAYER_KEK_MASTER_KEY'
    );
  }
  const wrapped = env.OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED;
  if (!wrapped || wrapped.trim() === '') {
    return undefined;
  }
  const providerName = (env.RELAYER_KEK_PROVIDER ?? 'ENV_VAR').trim() || 'ENV_VAR';

  // Production mode: with the ENV_VAR provider the KEK master key sits in the same environment as the
  // wrapped key, so wrapping buys nothing. Refused unless explicitly acknowledged; a KMS provider is the
  // real fix (T7-05).
  if (productionMode && providerName === 'ENV_VAR') {
    if (!isTrue(env, 'RELAYER_ALLOW_ENV_KEK')) {
      throw new Error(
        'RELAYER_PRODUCTION_MODE=true refuses the ENV_VAR KEK provider (the secret sits beside the key ' +
        'it protects). Use a KMS provider (RELAYER_KEK_PROVIDER=AWS_KMS|GCP_KMS|AZURE_KEY_VAULT) or ' +
        'acknowledge the exception with RELAYER_ALLOW_ENV_KEK=true.'
      );
    }
    // eslint-disable-next-line no-console
    console.warn(
      'RELAYER_ALLOW_ENV_KEK=true: running production mode with an environment-held KEK. This is an ' +
      'acknowledged exception, not a recommended setup.'
    );
  }

  const provider = createKekProvider(providerName, env);
  let unwrapped: Buffer;
  try {
    const wrappedBytes = Buffer.from(fromHex(wrapped));
    unwrapped = provider.unwrap(wrappedBytes);
    if (provider.isLegacy?.(wrappedBytes)) {
      // eslint-disable-next-line no-console
      console.warn(
        'OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED is in the earlier wrap format (SHA-256 key, no header). It still works; ' +
        'wrap the key again with `npm run wrap-operator-key` to move it to the current format.'
      );
    }
  } catch (e) {
    throw new Error(
      'Failed to unwrap OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED — check RELAYER_KEK_MASTER_KEY matches the ' +
      'key it was wrapped with.', { cause: e }
    );
  }
  const rawKey = `0x${unwrapped.toString('hex')}`;
  if (!/^0x[0-9a-fA-F]{64}$/.test(rawKey)) {
    throw new Error('OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED did not unwrap to a 32-byte hex private key');
  }
  return rawKey as HexAddress;
}
