package de.makibytes.registerwerk.registertransfer.web;

import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigration;
import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigrationItem;
import de.makibytes.registerwerk.registertransfer.api.RegisterDivergenceCase;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

final class KeyMigrationDtos {

    private KeyMigrationDtos() {}

    record OperatorRequest(@NotNull UUID legalEntityId,
                           @NotBlank @Size(max = 255) String oldWalletAddress,
                           @NotBlank @Size(max = 255) String newWalletAddress,
                           @NotBlank @Size(max = 1000) String reason,
                           @Size(max = 65536) String signature) {}

    record HolderRequest(@NotBlank @Size(max = 255) String oldWalletAddress,
                         @NotBlank @Size(max = 255) String newWalletAddress,
                         @NotBlank @Size(max = 1000) String reason,
                         @Size(max = 65536) String signature) {}

    record MessageRequest(@NotBlank @Size(max = 255) String oldWalletAddress,
                          @NotBlank @Size(max = 255) String newWalletAddress) {}

    record MessageResponse(String message) {}

    record IdentityRequest(@NotNull HolderKeyMigration.IdentityMethod method,
                           @NotBlank @Size(max = 1000) String evidence) {}

    record RecordTransferRequest(@Size(max = 128) String txHash, @Size(max = 1000) String statement) {}

    record ReasonRequest(@NotBlank @Size(max = 1000) String reason) {}

    record ResolveRequest(@NotBlank @Size(max = 1000) String resolution) {}

    record ItemView(UUID id, UUID assetId, String assetName, String isin, UUID deploymentId, String chain,
                    HolderKeyMigrationItem.Mode mode, HolderKeyMigrationItem.Status status, BigDecimal amount,
                    boolean frozen, String txHash, String note) {}

    record MigrationView(UUID id, UUID legalEntityId, String legalEntityName, String oldWalletAddress,
                         String newWalletAddress, String reason, HolderKeyMigration.Status status,
                         HolderKeyMigration.NewWalletProof newWalletProof, Instant requestedAt,
                         HolderKeyMigration.IdentityMethod identityMethod, String identityEvidence,
                         Instant identityVerifiedAt, Instant approvedAt, Instant completedAt, String closedReason,
                         List<ItemView> items, List<String> warnings) {}

    record Position(UUID assetId, String assetName, String isin, BigDecimal nominalAmount) {}

    record WalletPositions(String walletAddress, List<Position> positions) {}

    record DivergenceView(UUID id, UUID assetId, String assetName, UUID deploymentId, String txHash,
                          String fromAddress, String toAddress, BigDecimal amount, Instant occurredAt,
                          RegisterDivergenceCase.DetectionReason detectionReason, UUID migrationId,
                          RegisterDivergenceCase.Status status, String pauseOutcome, Instant openedAt,
                          Instant resolvedAt, String resolution) {}
}
