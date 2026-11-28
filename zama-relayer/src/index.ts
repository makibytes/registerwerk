import { loadConfig } from './config.js';
import { createServer } from './server.js';
import { getFheSdk } from './fheSdk.js';

async function main(): Promise<void> {
  const config = loadConfig();

  // Fail fast at boot rather than on the first request: fetching the FHE public key does real network
  // I/O against the relayer and the chain, so a misconfigured or unreachable network crash-loops the
  // container immediately instead of answering 502 on first use.
  await getFheSdk(config).relayer.fetchFheEncryptionKeyBytes();

  const app = createServer(config);
  app.listen(config.port, () => {
    // eslint-disable-next-line no-console
    console.log(
      `zama-relayer listening on :${config.port} (preset=${config.preset}, chainId=${config.chainId}, ` +
      `operator-decrypt=${config.operatorDecryptPrivateKey ? 'configured' : 'NOT configured'})`
    );
  });
}

main().catch((err) => {
  // eslint-disable-next-line no-console
  console.error('zama-relayer failed to start:', err);
  process.exit(1);
});
