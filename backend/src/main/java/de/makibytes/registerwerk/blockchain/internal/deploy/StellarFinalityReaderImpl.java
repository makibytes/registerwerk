package de.makibytes.registerwerk.blockchain.internal.deploy;

import de.makibytes.registerwerk.blockchain.api.NativeTransactionOutcome;
import de.makibytes.registerwerk.blockchain.api.StellarFinalityReader;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
class StellarFinalityReaderImpl implements StellarFinalityReader {

    private final SorobanTokenService soroban;

    StellarFinalityReaderImpl(SorobanTokenService soroban) {
        this.soroban = soroban;
    }

    @Override
    public NativeTransactionOutcome read(UUID chainConfigId, String transactionHash) {
        return soroban.transactionOutcome(chainConfigId, transactionHash);
    }
}
