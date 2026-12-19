package de.makibytes.registerwerk.blockchain.web;

import de.makibytes.registerwerk.blockchain.api.BlockchainTransactionService;
import de.makibytes.registerwerk.blockchain.api.RequestEvidence;
import de.makibytes.registerwerk.blockchain.events.StarknetAccountDeploymentSubmittedEvent;
import de.makibytes.registerwerk.blockchain.internal.deploy.StarknetTokenService;
import de.makibytes.registerwerk.blockchain.web.dto.TxSubmissionResponse;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.idempotency.api.RequiresIdempotencyKey;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.shared.SecurityUtils;
import de.makibytes.registerwerk.stepup.api.RequiresStepUp;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionException;

/**
 * The signer account of a Starknet chain. A Starknet wallet can only send transactions once its account
 * contract is deployed, which the account pays for itself: fund the wallet address with STRK, then deploy.
 */
@RestController
@RequestMapping("/api/v1/admin/starknet/chains/{chainConfigId}/account")
@PreAuthorize("hasRole('REGISTRY_ADMIN')")
public class StarknetAccountController {

    private final StarknetTokenService starknet;
    private final ChainConfigRepository chains;
    private final BlockchainTransactionService transactions;
    private final ApplicationEventPublisher events;

    public StarknetAccountController(StarknetTokenService starknet, ChainConfigRepository chains,
                                     BlockchainTransactionService transactions, ApplicationEventPublisher events) {
        this.starknet = starknet;
        this.chains = chains;
        this.transactions = transactions;
        this.events = events;
    }

    @GetMapping
    public StarknetTokenService.AccountStatus status(@PathVariable UUID chainConfigId) {
        return starknet.accountStatus(chainConfigId);
    }

    @PostMapping("/deploy")
    @RequiresStepUp(requireSecondApprover = true, reason = "STARKNET_ACCOUNT_DEPLOY")
    @RequiresIdempotencyKey
    public ResponseEntity<TxSubmissionResponse> deploy(@PathVariable UUID chainConfigId, Authentication auth) {
        ChainConfig chain = chains.findById(chainConfigId)
                .orElseThrow(() -> new EntityNotFoundException("ChainConfig", chainConfigId));
        StarknetTokenService.StarknetDeployment deployment = join(chainConfigId);
        UUID actorId = SecurityUtils.extractUserId(auth);
        String actorRole = SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN");
        Map<String, Object> details = Map.of("accountAddress", deployment.contractAddress(),
                "txHash", deployment.txHash(), "chain", chain.getIdentifier());
        events.publishEvent(new StarknetAccountDeploymentSubmittedEvent(chainConfigId, actorId, actorRole, details,
                RequestEvidence.approverId()));
        UUID txId = transactions.recordPrepared(deployment.txHash(), "starknetDeployAccount", chainConfigId,
                "STARKNET", chain.getNetworkType().name(), deployment.contractAddress(), details,
                auth.getName(), actorRole);
        return ResponseEntity.accepted().body(new TxSubmissionResponse(txId));
    }

    /** Waits for the submission and rethrows its cause, so refusals keep their HTTP status. */
    private StarknetTokenService.StarknetDeployment join(UUID chainConfigId) {
        try {
            return starknet.deployAccount(chainConfigId).join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
    }
}
