package de.makibytes.registerwerk.wallet.api;

import java.time.Instant;

/**
 * What a registry smart account says about its recovery.
 *
 * @param recoveryKey         the ERC-7913 key that may replace the signers, null when there is none
 * @param recoveryPublicKey   its SLH-DSA public key (hex), null when it is not a key behind the configured verifier
 * @param delaySeconds        wait between proposing and executing a recovery
 * @param proposedSignersHash hash of the signers proposed to replace the current ones, null when nothing is proposed
 * @param dueAt               from when the proposal can be executed, null when nothing is proposed
 */
public record SmartAccountRecovery(String recoveryKey, String recoveryPublicKey, long delaySeconds,
                                   String proposedSignersHash, Instant dueAt) {

    public boolean proposed() {
        return proposedSignersHash != null;
    }
}
