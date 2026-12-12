package de.makibytes.registerwerk.wallet.web.dto;

import de.makibytes.registerwerk.wallet.api.SmartAccountRecovery;

import java.time.Instant;

/** See {@link SmartAccountRecovery}. */
public record WalletRecoveryResponse(String recoveryKey, String recoveryPublicKey, long delaySeconds,
                                     boolean proposed, String proposedSignersHash, Instant dueAt) {

    public static WalletRecoveryResponse from(SmartAccountRecovery recovery) {
        return new WalletRecoveryResponse(recovery.recoveryKey(), recovery.recoveryPublicKey(),
                recovery.delaySeconds(), recovery.proposed(), recovery.proposedSignersHash(), recovery.dueAt());
    }
}
