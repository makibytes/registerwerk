import { Router, type Request, type Response } from 'express';
import type { RelayerConfig } from '../config.js';
import { getFheSdk } from '../fheSdk.js';
import { loadOperatorAccount } from '../operatorSigner.js';

/**
 * `POST /v1/operator-decrypt` — headless decryption for the registry operator/auditor viewer role, with no
 * browser or wallet involved (unlike an investor revealing their OWN balance, which is entirely client-side:
 * see the frontends' `FheClientService`). The Zama SDK signs the KMS decryption permit with the dedicated
 * operator-decrypt key (see `operatorSigner.ts`) over an ephemeral ML-KEM transport key pair, and reuses both
 * for `OPERATOR_DECRYPT_DURATION_DAYS`.
 *
 * Requires the operator-decrypt address to already be a registered viewer on the token being decrypted — the
 * KMS enforces that ACL server-side; an unregistered caller does not get a plausible-looking wrong answer,
 * the request fails.
 */
export function operatorDecryptRouter(config: RelayerConfig): Router {
  const router = Router();

  router.post('/', async (req: Request, res: Response) => {
    const { ciphertextHandle, contractAddress } = req.body ?? {};
    if (typeof ciphertextHandle !== 'string' || typeof contractAddress !== 'string') {
      res.status(400).json({ error: 'ciphertextHandle and contractAddress are required' });
      return;
    }

    try {
      loadOperatorAccount(config); // a clear error when no operator key is configured
      const results = await getFheSdk(config).decryption.decryptValues([
        {
          encryptedValue: ciphertextHandle as `0x${string}`,
          contractAddress: contractAddress as `0x${string}`,
        },
      ]);

      const values = Object.values(results);
      if (values.length !== 1) {
        res.status(502).json({
          error: `Expected exactly one decrypted value from the relayer, got ${values.length}`,
        });
        return;
      }
      const [value] = values;
      if (typeof value !== 'bigint') {
        res.status(502).json({
          error: `Expected a euint64 (bigint) result, got ${typeof value} — this handle may not be a euint64 handle`,
        });
        return;
      }
      res.json({ cleartext: value.toString() });
    } catch (err) {
      res.status(502).json({ error: `Relayer operator-decrypt failed: ${(err as Error).message}` });
    }
  });

  return router;
}
