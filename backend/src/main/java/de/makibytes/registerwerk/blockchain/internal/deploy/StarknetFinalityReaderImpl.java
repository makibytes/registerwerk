package de.makibytes.registerwerk.blockchain.internal.deploy;

import de.makibytes.registerwerk.blockchain.api.StarknetFinalityReader;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
class StarknetFinalityReaderImpl implements StarknetFinalityReader {

    private final StarknetTokenService starknet;

    StarknetFinalityReaderImpl(StarknetTokenService starknet) {
        this.starknet = starknet;
    }

    @Override
    public Result read(UUID chainConfigId, String transactionHash) {
        return starknet.transactionResult(chainConfigId, transactionHash);
    }
}
