package de.makibytes.registerwerk.erc3643.web;

import de.makibytes.registerwerk.blockchain.BlockchainApi;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.erc3643.api.Erc3643IdentityRegistry;
import de.makibytes.registerwerk.erc3643.api.OnchainIdentityRepository;
import de.makibytes.registerwerk.erc3643.internal.IdentityRegistryService;
import de.makibytes.registerwerk.erc3643.web.dto.IdentityRegistryEntryResponse;
import de.makibytes.registerwerk.shared.api.AsyncDataStatus;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** Turns an identity-registry mirror row into what the portals show. */
@Component
class IdentityRegistryEntryMapper {

    private final IdentityRegistryService identityRegistryService;
    private final OnchainIdentityRepository identityRepo;
    private final LegalEntityRepository entityRepo;
    private final BlockchainApi blockchainApi;

    IdentityRegistryEntryMapper(IdentityRegistryService identityRegistryService,
                                OnchainIdentityRepository identityRepo,
                                LegalEntityRepository entityRepo,
                                BlockchainApi blockchainApi) {
        this.identityRegistryService = identityRegistryService;
        this.identityRepo = identityRepo;
        this.entityRepo = entityRepo;
        this.blockchainApi = blockchainApi;
    }

    IdentityRegistryEntryResponse toResponse(Erc3643IdentityRegistry entry) {
        var identity = identityRepo.findById(entry.getOnchainIdentityId()).orElse(null);
        String identityAddress = identity != null ? identity.getIdentityAddress() : null;
        UUID legalEntityId = identity != null ? identity.getLegalEntityId() : null;
        String entityName = legalEntityId != null
                ? entityRepo.findById(legalEntityId).map(e -> e.getCurrentName()).orElse(null)
                : null;
        boolean verified = identityRegistryService.isVerified(entry.getSuiteId(), entry.getWalletAddress());
        return new IdentityRegistryEntryResponse(
            entry.getId(), entry.getSuiteId(), entry.getWalletAddress(),
            entry.getOnchainIdentityId(), identityAddress, legalEntityId, entityName,
            entry.getCountryCode(), entry.getRegisteredAt(), entry.getRegisteredByTx(),
            syncStatus(entry, identityAddress), entry.isActive(), verified,
            null,
            null);
    }

    private AsyncDataStatus syncStatus(Erc3643IdentityRegistry entry, String identityAddress) {
        if (identityAddress == null || identityAddress.startsWith("0x-PENDING")) {
            return AsyncDataStatus.PENDING;
        }
        if (isTransactionPending(entry.getRegisteredByTx())) {
            return AsyncDataStatus.PENDING;
        }
        return AsyncDataStatus.READY;
    }

    private boolean isTransactionPending(String txHash) {
        if (txHash == null || txHash.isBlank()) return false;
        return blockchainApi.findByTxHash(txHash)
                .map(tx -> "PENDING".equals(tx.status()))
                .orElse(true);
    }
}
