package de.makibytes.registerwerk.blockchain.internal;

import de.makibytes.registerwerk.blockchain.api.BlockchainClientRegistry;
import de.makibytes.registerwerk.chain.api.CantonLedgerClient;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.wallet.api.CantonParties;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
class CantonPartiesImpl implements CantonParties {

    private final BlockchainClientRegistry registry;
    private final ChainConfigRepository chains;

    CantonPartiesImpl(BlockchainClientRegistry registry, ChainConfigRepository chains) {
        this.registry = registry;
        this.chains = chains;
    }

    @Override
    public String allocate(UUID chainConfigId, String partyIdHint) {
        return client(chainConfigId).allocateParty(partyIdHint);
    }

    @Override
    public boolean isHosted(UUID chainConfigId, String partyId) {
        return client(chainConfigId).isLocalParty(partyId);
    }

    private CantonLedgerClient client(UUID chainConfigId) {
        ChainConfig chain = chains.findById(chainConfigId)
                .orElseThrow(() -> new EntityNotFoundException("ChainConfig", chainConfigId));
        return registry.getCantonClientByIdentifier(chain.getIdentifier());
    }
}
