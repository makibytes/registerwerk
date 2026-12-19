import type { ZamaSDK } from '@zama-fhe/sdk';
import type { FheChain } from '@zama-fhe/sdk/chains';
import type { Address, EIP1193Provider } from 'viem';

/*
 * Browser-side Zama SDK integration, shared by the operator and the customer portal: client-side encryption of
 * an amount for a confidential contract call, and reveal of ONE ciphertext handle, authorised by a decryption
 * permit the connected wallet signs. The plaintext of a reveal is protected in transit by an ML-KEM
 * (post-quantum) transport key pair. The backend and the `zama-relayer` sidecar are never in this path; they
 * serve only the headless operator/issuer flows.
 *
 * No Angular DI in here (each app wraps this in a one-line @Injectable over its own WalletService), and the SDK
 * (WASM) is loaded on first use, so nothing that imports `@registerwerk/ui` pays for it.
 *
 * Scoped to the testnets, whose Zama relayer needs no API key: Ethereum Sepolia and Polygon Amoy
 * (docs/blockchains/confidential-evm.md). The mainnet relayer authenticates every request, and an API key must
 * not ship to a browser, so mainnet needs a server-side relayer proxy first.
 */

/** What the client needs from an app's wallet service. */
export interface FheWallet {
  /** The raw EIP-1193 provider: all chain reads and signatures go through it, never the registry's RPC. */
  readonly injectedProvider: unknown;
  address(): Address | null;
}

export const FHE_SUPPORTED_CHAIN_IDS: readonly number[] = [11155111, 80002];

/** Lifetime of the decryption permit and its transport key pair; both live in memory only. */
const PERMIT_DAYS = 1;
const SECONDS_PER_DAY = 86_400;

/** The SDK modules this client uses, loaded together on first use (injectable for tests). */
export async function loadZamaSdk() {
  const [core, web, viemAdapter, chains, viem] = await Promise.all([
    import('@zama-fhe/sdk'),
    import('@zama-fhe/sdk/web'),
    import('@zama-fhe/sdk/viem'),
    import('@zama-fhe/sdk/chains'),
    import('viem'),
  ]);
  return {
    ZamaSDK: core.ZamaSDK,
    MemoryStorage: core.MemoryStorage,
    web: web.web,
    createConfig: viemAdapter.createConfig,
    chainPresets: new Map<number, FheChain>([chains.sepolia, chains.polygonAmoy].map((c) => [c.id, c])),
    createPublicClient: viem.createPublicClient,
    createWalletClient: viem.createWalletClient,
    custom: viem.custom,
    defineChain: viem.defineChain,
  };
}

export type FheSdkModules = Awaited<ReturnType<typeof loadZamaSdk>>;

interface Session {
  readonly key: string;
  readonly provider: unknown;
  readonly sdk: Promise<ZamaSDK>;
}

export class FheClient {
  private session: Session | null = null;

  constructor(
    private readonly wallet: FheWallet,
    private readonly loadSdk: () => Promise<FheSdkModules> = loadZamaSdk,
  ) {}

  /**
   * The SDK instance for one chain, wallet provider and account, shared by concurrent callers. Switching any of
   * the three terminates the previous instance, which drops its keys and permits. A failed creation is
   * forgotten, so the next call tries again instead of replaying the first error until the page is reloaded.
   */
  private sdkFor(chainId: number): Promise<ZamaSDK> {
    if (!FHE_SUPPORTED_CHAIN_IDS.includes(chainId)) {
      throw new Error(
        `Confidential-token support is only configured for Ethereum Sepolia and Polygon Amoy ` +
        `(chainId=${FHE_SUPPORTED_CHAIN_IDS.join(' or ')}) in this build - got chainId=${chainId}. ` +
        `See docs/blockchains/confidential-evm.md.`,
      );
    }
    const provider = this.wallet.injectedProvider;
    if (!provider) {
      throw new Error('Connect a wallet before using confidential-token features.');
    }
    const account = this.wallet.address();
    if (!account) {
      throw new Error('Wallet not connected.');
    }
    const key = `${chainId}:${account.toLowerCase()}`;
    if (this.session?.key === key && this.session.provider === provider) {
      return this.session.sdk;
    }
    this.dropSession();
    const session: Session = { key, provider, sdk: this.createSdk(chainId, provider as EIP1193Provider, account) };
    this.session = session;
    session.sdk.catch(() => {
      if (this.session === session) {
        this.session = null;
      }
    });
    return session.sdk;
  }

  private dropSession(): void {
    const previous = this.session;
    this.session = null;
    previous?.sdk.then((sdk) => sdk.terminate(), () => undefined);
  }

  private async createSdk(chainId: number, provider: EIP1193Provider, account: Address): Promise<ZamaSDK> {
    const m = await this.loadSdk();
    const preset = m.chainPresets.get(chainId);
    if (!preset) {
      throw new Error(`The Zama SDK has no chain preset for chainId=${chainId}.`);
    }
    const chain: FheChain = { ...preset, network: provider };
    const viemChain = m.defineChain({
      id: chainId,
      name: `fhevm-${chainId}`,
      nativeCurrency: { name: 'Native', symbol: 'NATIVE', decimals: 18 },
      rpcUrls: { default: { http: [] } },
    });
    const transport = m.custom(provider);
    return new m.ZamaSDK(
      m.createConfig({
        chains: [chain],
        // Encryption stays on the main thread and the WASM is embedded in the bundle, so the portals' CSP
        // needs neither blob: workers nor cross-origin isolation.
        relayers: { [chainId]: m.web({ offloadEncrypt: false }) },
        runtime: { wasmAssetLoadMode: 'embedded-base64', singleThread: true },
        publicClient: m.createPublicClient({ chain: viemChain, transport }),
        walletClient: m.createWalletClient({ account, chain: viemChain, transport }),
        // The SDK would default to IndexedDB; decryption keys are never written to disk.
        storage: new m.MemoryStorage(),
        permitTTL: PERMIT_DAYS,
        transportKeyPairTTL: PERMIT_DAYS * SECONDS_PER_DAY,
        telemetry: 'off',
      }),
    );
  }

  /**
   * Encrypts `value` client-side for a confidential contract call (for example the amount of a
   * `confidentialTransfer`): the plaintext never leaves the browser except as ciphertext plus a ZK input proof.
   */
  async encrypt64(
    contractAddress: Address,
    userAddress: Address,
    value: bigint,
    chainId: number,
  ): Promise<{ handle: `0x${string}`; inputProof: `0x${string}` }> {
    const sdk = await this.sdkFor(chainId);
    const encrypted = await sdk.encrypt({
      values: [{ type: 'euint64', value }],
      contractAddress,
      userAddress,
    });
    return { handle: encrypted.encryptedValues[0], inputProof: encrypted.inputProof };
  }

  /**
   * Reveals ONE ciphertext handle. Succeeds only if the connected address has been granted decrypt rights on it
   * (the holder on their own balance, or a registered viewer - see `EwpgConfidentialBase`'s viewer note); any
   * other wallet gets a real KMS rejection, not a fabricated value. The first reveal for a contract asks the
   * wallet to sign a permit; later ones reuse it until it expires.
   */
  async userDecrypt(handle: `0x${string}`, contractAddress: Address, chainId: number): Promise<bigint> {
    const sdk = await this.sdkFor(chainId);
    const results = await sdk.decryption.decryptValues([{ encryptedValue: handle, contractAddress }]);
    const values = Object.values(results);
    if (values.length !== 1 || typeof values[0] !== 'bigint') {
      throw new Error('Unexpected decrypt result shape from the Zama relayer.');
    }
    return values[0];
  }
}
