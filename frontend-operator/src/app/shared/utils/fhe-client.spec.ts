import { describe, expect, it, vi } from 'vitest';
import { FHE_SUPPORTED_CHAIN_IDS, FheClient, loadZamaSdk, type FheSdkModules, type FheWallet } from '@registerwerk/ui';

const CONTRACT = '0x00000000000000000000000000000000000000c1' as const;
const USER = '0x00000000000000000000000000000000000000a1' as const;
const OTHER = '0x00000000000000000000000000000000000000a2' as const;
const HANDLE = `0x${'ab'.repeat(32)}` as const;
const SEPOLIA = 11155111;
const AMOY = 80002;

function fakeSdk(decrypted: Record<string, unknown> = { [HANDLE]: 42n }) {
  return {
    encrypt: vi.fn(async () => ({ encryptedValues: ['0x01ff'], inputProof: '0x0010' })),
    decryption: { decryptValues: vi.fn(async () => decrypted) },
    terminate: vi.fn(),
  };
}

async function setup(over: { provider?: unknown; decrypted?: Record<string, unknown> } = {}) {
  const real = await loadZamaSdk();
  const instances: ReturnType<typeof fakeSdk>[] = [];
  const createConfig = vi.fn((config: unknown) => config);
  const ZamaSDK = vi.fn(function () {
    const sdk = fakeSdk(over.decrypted);
    instances.push(sdk);
    return sdk;
  });
  const loadSdk = vi.fn(async () => ({ ...real, createConfig, ZamaSDK }) as unknown as FheSdkModules);
  let account: `0x${string}` | null = USER;
  const wallet = {
    injectedProvider: 'provider' in over ? over.provider : { request: vi.fn() },
    address: vi.fn(() => account),
  } satisfies FheWallet;
  return {
    client: new FheClient(wallet, loadSdk),
    wallet,
    loadSdk,
    createConfig,
    ZamaSDK,
    instances,
    switchAccount: (next: `0x${string}` | null) => (account = next),
  };
}

describe('FheClient', () => {
  it('creates one SDK instance per chain and account and shares it between concurrent callers', async () => {
    const { client, ZamaSDK } = await setup();
    await Promise.all([client.userDecrypt(HANDLE, CONTRACT, SEPOLIA), client.userDecrypt(HANDLE, CONTRACT, SEPOLIA)]);
    await client.encrypt64(CONTRACT, USER, 1n, SEPOLIA);
    expect(ZamaSDK).toHaveBeenCalledTimes(1);
  });

  it('keeps keys and permits in memory only, for one day, and sends no SDK telemetry', async () => {
    const { client, createConfig, wallet } = await setup();
    await client.userDecrypt(HANDLE, CONTRACT, SEPOLIA);
    const { MemoryStorage } = await loadZamaSdk();
    const config = createConfig.mock.calls[0][0] as Record<string, unknown>;
    expect(config['storage']).toBeInstanceOf(MemoryStorage);
    expect(config['permitStorage']).toBeUndefined();
    expect(config['permitTTL']).toBe(1);
    expect(config['transportKeyPairTTL']).toBe(86_400);
    expect(config['telemetry']).toBe('off');
    expect(config['runtime']).toEqual({ wasmAssetLoadMode: 'embedded-base64', singleThread: true });
    // Chain reads go through the wallet's provider, signatures through its account.
    expect(config['chains']).toEqual([expect.objectContaining({ id: SEPOLIA, network: wallet.injectedProvider })]);
    expect(config['walletClient']).toMatchObject({ account: { address: USER }, chain: { id: SEPOLIA } });
  });

  it('drops the previous instance, with its keys, when the account or the chain changes', async () => {
    const { client, instances, switchAccount } = await setup();
    await client.userDecrypt(HANDLE, CONTRACT, SEPOLIA);
    switchAccount(OTHER);
    await client.userDecrypt(HANDLE, CONTRACT, SEPOLIA);
    await client.userDecrypt(HANDLE, CONTRACT, AMOY);

    expect(instances).toHaveLength(3);
    expect(instances[0].terminate).toHaveBeenCalledTimes(1);
    expect(instances[1].terminate).toHaveBeenCalledTimes(1);
    expect(instances[2].terminate).not.toHaveBeenCalled();
  });

  it('forgets a failed creation, so the next call tries again', async () => {
    const { client, loadSdk } = await setup();
    loadSdk.mockRejectedValueOnce(new Error('chunk load failed'));
    await expect(client.userDecrypt(HANDLE, CONTRACT, SEPOLIA)).rejects.toThrow('chunk load failed');
    await expect(client.userDecrypt(HANDLE, CONTRACT, SEPOLIA)).resolves.toBe(42n);
  });

  it('needs a wallet provider and a connected account', async () => {
    const noProvider = await setup({ provider: undefined });
    await expect(noProvider.client.userDecrypt(HANDLE, CONTRACT, SEPOLIA)).rejects.toThrow(/Connect a wallet/);

    const noAccount = await setup();
    noAccount.switchAccount(null);
    await expect(noAccount.client.userDecrypt(HANDLE, CONTRACT, SEPOLIA)).rejects.toThrow('Wallet not connected.');
    expect(noAccount.loadSdk).not.toHaveBeenCalled();
  });

  it('supports the testnets only, on every call', async () => {
    const { client } = await setup();
    expect(FHE_SUPPORTED_CHAIN_IDS).toEqual([SEPOLIA, AMOY]);
    await client.userDecrypt(HANDLE, CONTRACT, SEPOLIA);
    await expect(client.userDecrypt(HANDLE, CONTRACT, 1)).rejects.toThrow(/got chainId=1/);
    await expect(client.encrypt64(CONTRACT, USER, 5n, 137)).rejects.toThrow(/got chainId=137/);
  });

  it('has a Zama chain preset for every supported chain', async () => {
    const { chainPresets } = await loadZamaSdk();
    expect([...chainPresets.keys()]).toEqual(FHE_SUPPORTED_CHAIN_IDS);
  });

  it('decrypts one handle of one contract and rejects an unexpected result shape', async () => {
    const { client, instances } = await setup();
    await expect(client.userDecrypt(HANDLE, CONTRACT, SEPOLIA)).resolves.toBe(42n);
    expect(instances[0].decryption.decryptValues).toHaveBeenCalledWith([
      { encryptedValue: HANDLE, contractAddress: CONTRACT },
    ]);

    const wrongShape = await setup({ decrypted: { [HANDLE]: 'not a bigint' } });
    await expect(wrongShape.client.userDecrypt(HANDLE, CONTRACT, SEPOLIA)).rejects.toThrow(/Unexpected decrypt result/);
  });

  it('encrypt64 returns the handle and the input proof', async () => {
    const { client, instances } = await setup();
    await expect(client.encrypt64(CONTRACT, USER, 7n, SEPOLIA)).resolves.toEqual({ handle: '0x01ff', inputProof: '0x0010' });
    expect(instances[0].encrypt).toHaveBeenCalledWith({
      values: [{ type: 'euint64', value: 7n }],
      contractAddress: CONTRACT,
      userAddress: USER,
    });
  });
});
