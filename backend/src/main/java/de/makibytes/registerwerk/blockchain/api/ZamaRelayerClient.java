package de.makibytes.registerwerk.blockchain.api;

import java.math.BigInteger;

/**
 * Backend-side client for Registerwerk's own `zama-relayer` sidecar (`zama-relayer/` at the repo
 * root — wraps {@code @zama-fhe/sdk}; Zama publishes no Java/JVM client, hence
 * the sidecar). This interface covers exactly the flows that genuinely have no browser/wallet in
 * the loop:
 * <ul>
 *   <li>{@link #encryptInput} — server-side equivalent of the browser SDK's
 *       {@code euint64} encryption, producing a ciphertext handle plus the ZK
 *       input proof a confidential contract call requires. Used for operator/issuer-initiated
 *       confidential mint and confidential forceBurn ({@code ConfidentialTokenAdminService},
 *       {@code TokenAdminService.confidentialForceBurn}).</li>
 *   <li>{@link #requestOperatorDecrypt} — headless decryption for the registry operator/auditor
 *       viewer role (e.g. {@code ConfidentialBalanceReconciliationService} comparing an on-chain
 *       confidential balance against the register's plaintext {@code AssetHolder.nominalAmount}).
 *       The sidecar signs a decryption permit over an ML-KEM transport key pair with a dedicated
 *       decrypt-only key (never an on-chain transaction-signing wallet) and completes the decrypt
 *       in one round trip, reusing the permit until it expires. It only succeeds if that key's
 *       address is a registered viewer ({@code isViewer}) on the token in question.</li>
 *   <li>{@link #requestPublicDecrypt} — the oracle/public decryption path (see
 *       {@code EwpgConfidentialBase.requestSupplyDisclosure}/{@code fulfillSupplyDisclosure}):
 *       submits a ciphertext handle to the Relayer's KMS and returns the cleartext, for values a
 *       contract has already made publicly decryptable — no signature/viewer check needed.</li>
 * </ul>
 *
 * <p><b>What this deliberately does NOT cover:</b> an investor/issuer/operator revealing their
 * OWN balance in the browser, and an investor encrypting a confidential-transfer amount, are
 * both handled entirely client-side by the frontends' {@code FheClientService} calling
 * {@code @zama-fhe/sdk} directly against Zama's relayer — this
 * backend/sidecar is never in that path, by design (the backend must never see a plaintext
 * balance it isn't itself authorized to view).
 */
public interface ZamaRelayerClient {

    /** Whether the relayer sidecar is actually configured. */
    boolean isConfigured();

    record EncryptedInput(String ciphertextHandle, String inputProofHex) {}

    /**
     * Encrypts {@code plaintextValue} for use as an input to a confidential contract call at
     * {@code contractAddress}, authorized for {@code userAddress} (the address that will submit
     * the transaction — typically the registry's own operator wallet for operator-initiated
     * confidential actions).
     */
    EncryptedInput encryptInput(String contractAddress, String userAddress, BigInteger plaintextValue);

    /**
     * Headless decrypt of {@code ciphertextHandle} using the sidecar's dedicated operator-decrypt
     * key — see the class-level note. Fails loudly (not silently) if that key is not a registered
     * viewer on {@code contractAddress}, or if the sidecar's operator-decrypt key is unconfigured.
     */
    BigInteger requestOperatorDecrypt(String ciphertextHandle, String contractAddress);

    /**
     * Requests the Relayer's KMS publicly decrypt {@code ciphertextHandle} — used for values a
     * contract itself made publicly decryptable (see {@code FHE.makePubliclyDecryptable} in the
     * confidential contracts), not a specific user's private balance. The sidecar's response also
     * carries {@code abiEncodedClearValues} and {@code decryptionProof}, which a caller that wants
     * to put the value on chain submits to the contract ({@code FHE.checkSignatures}); this method
     * only returns the cleartext.
     */
    BigInteger requestPublicDecrypt(String ciphertextHandle);
}
