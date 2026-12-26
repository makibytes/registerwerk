package de.makibytes.registerwerk.indexer.web.dto;

import de.makibytes.registerwerk.indexer.api.IndexerState;

import java.time.Instant;
import java.util.UUID;

public record IndexerStateResponse(
        UUID id,
        UUID chainConfigId,
        /** The chain's display name. The chain endpoints are the administrator's; this list is not. */
        String chainName,
        String indexerType,
        String status,
        Long lastSyncedBlock,
        Long lastFinalBlock,
        String lastSyncedSignature,
        Instant lastSyncedAt,
        int consecutiveErrors,
        String lastError
) {
    public static IndexerStateResponse from(IndexerState s, String chainName) {
        return new IndexerStateResponse(
                s.getId(), s.getChainConfigId(), chainName, s.getIndexerType().name(), s.getStatus().name(),
                s.getLastSyncedBlock(), s.getLastFinalBlock(), s.getLastSyncedSignature(),
                s.getLastSyncedAt(), s.getConsecutiveErrors(), s.getLastError()
        );
    }
}
