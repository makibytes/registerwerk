package de.makibytes.registerwerk.admin.web.dto;

import de.makibytes.registerwerk.crypto.api.AlgorithmOverride;

import java.time.Instant;
import java.util.UUID;

public record AlgorithmOverrideResponse(UUID id, String algorithm, String reason, UUID grantedBy, UUID approvedBy,
                                        Instant grantedAt, Instant expiresAt, Instant revokedAt, boolean open) {

    public static AlgorithmOverrideResponse from(AlgorithmOverride o) {
        return new AlgorithmOverrideResponse(o.getId(), o.getAlgorithm(), o.getReason(), o.getGrantedBy(),
                o.getApprovedBy(), o.getGrantedAt(), o.getExpiresAt(), o.getRevokedAt(), o.isOpenAt(Instant.now()));
    }
}
