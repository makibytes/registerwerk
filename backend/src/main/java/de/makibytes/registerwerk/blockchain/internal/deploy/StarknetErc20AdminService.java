package de.makibytes.registerwerk.blockchain.internal.deploy;

import de.makibytes.registerwerk.blockchain.api.DeploymentChainConfig;
import de.makibytes.registerwerk.blockchain.api.StarknetFinalityReader;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigInteger;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Registry-operator controls of the Cairo ERC-20 on Starknet ({@code contracts/cairo/src/erc20/interface.cairo}),
 * signed with the registry account's STARK key through {@link StarknetTokenService#invokeContract}.
 *
 * <p>The contract exposes, all {@code only_registry}: {@code mint(to, amount: u256)}, {@code whitelist(account)} /
 * {@code remove_from_whitelist(account)}, {@code freeze_address(account, reason: felt252)} /
 * {@code unfreeze_address(account)} and {@code forced_transfer(from, to, amount: u256, legal_basis: felt252)}.
 * A recipient has to be whitelisted before it can receive a mint or a transfer.
 *
 * <p>Every method returns the transaction hash; the caller records it (the transaction poller reads its Starknet
 * outcome). The service does not decide whether an operation is allowed: the register gates in
 * {@code TokenAdminService} run first.
 */
@Service
public class StarknetErc20AdminService {

    private static final Logger log = LoggerFactory.getLogger(StarknetErc20AdminService.class);

    /** How long a whitelist is awaited before the mint that needs it is estimated. */
    private static final Duration INCLUSION_TIMEOUT = Duration.ofSeconds(90);
    private static final Duration INCLUSION_POLL = Duration.ofSeconds(2);
    private static final BigInteger MASK_128 = BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE);

    private final AssetDeploymentRepository deploymentRepository;
    private final ChainConfigRepository chainConfigRepository;
    private final StarknetTokenService starknet;

    public StarknetErc20AdminService(AssetDeploymentRepository deploymentRepository,
                                     ChainConfigRepository chainConfigRepository, StarknetTokenService starknet) {
        this.deploymentRepository = deploymentRepository;
        this.chainConfigRepository = chainConfigRepository;
        this.starknet = starknet;
    }

    public CompletableFuture<String> mint(UUID deploymentId, String to, BigInteger amount) {
        AssetDeployment dep = requireDeployment(deploymentId);
        log.info("Starknet ERC-20 mint to={} amount={} on deployment={}", to, amount, deploymentId);
        return invoke(dep, "mint", concat(List.of(StarknetTokenService.parseHexFelt(to)), u256(amount)));
    }

    public CompletableFuture<String> whitelist(UUID deploymentId, String account) {
        AssetDeployment dep = requireDeployment(deploymentId);
        log.info("Starknet ERC-20 whitelist={} on deployment={}", account, deploymentId);
        return invoke(dep, "whitelist", List.of(StarknetTokenService.parseHexFelt(account)));
    }

    public CompletableFuture<String> removeFromWhitelist(UUID deploymentId, String account) {
        AssetDeployment dep = requireDeployment(deploymentId);
        log.info("Starknet ERC-20 removeFromWhitelist={} on deployment={}", account, deploymentId);
        return invoke(dep, "remove_from_whitelist", List.of(StarknetTokenService.parseHexFelt(account)));
    }

    public CompletableFuture<String> freezeAddress(UUID deploymentId, String account, String reason) {
        AssetDeployment dep = requireDeployment(deploymentId);
        log.info("Starknet ERC-20 freezeAddress={} reason={} on deployment={}", account, reason, deploymentId);
        return invoke(dep, "freeze_address",
                List.of(StarknetTokenService.parseHexFelt(account), starknet.shortStringToFeltPublic(reason)));
    }

    public CompletableFuture<String> unfreezeAddress(UUID deploymentId, String account) {
        AssetDeployment dep = requireDeployment(deploymentId);
        log.info("Starknet ERC-20 unfreezeAddress={} on deployment={}", account, deploymentId);
        return invoke(dep, "unfreeze_address", List.of(StarknetTokenService.parseHexFelt(account)));
    }

    public CompletableFuture<String> forcedTransfer(UUID deploymentId, String from, String to, BigInteger amount,
                                                    String legalBasis) {
        AssetDeployment dep = requireDeployment(deploymentId);
        log.info("Starknet ERC-20 forcedTransfer from={} to={} amount={} on deployment={}",
                from, to, amount, deploymentId);
        return invoke(dep, "forced_transfer", concat(
                List.of(StarknetTokenService.parseHexFelt(from), StarknetTokenService.parseHexFelt(to)),
                u256(amount), List.of(starknet.shortStringToFeltPublic(legalBasis))));
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private CompletableFuture<String> invoke(AssetDeployment dep, String entryPoint, List<BigInteger> calldata) {
        return starknet.invokeContract(dep.getNetwork(), dep.getContractAddress(), entryPoint, calldata);
    }

    /**
     * Waits until the sequencer has accepted {@code transactionHash}. A Starknet account sends one transaction per
     * nonce and estimates the next against the pre-confirmed state, so an operation that needs an earlier one (a
     * mint needs the whitelist) has to wait for it.
     */
    public void awaitAccepted(UUID deploymentId, String transactionHash) {
        awaitAccepted(requireDeployment(deploymentId), transactionHash);
    }

    private void awaitAccepted(AssetDeployment dep, String transactionHash) {
        UUID chainConfigId = DeploymentChainConfig.resolve(chainConfigRepository, dep)
                .orElseThrow(() -> new IllegalStateException("No Starknet chain config for deployment " + dep.getId()))
                .getId();
        long deadline = System.nanoTime() + INCLUSION_TIMEOUT.toNanos();
        while (true) {
            StarknetFinalityReader.Result result = starknet.transactionResult(chainConfigId, transactionHash);
            switch (result.state()) {
                case INCLUDED, FINALIZED -> {
                    return;
                }
                case FAILED -> throw new IllegalStateException("The whitelist transaction " + transactionHash
                        + " failed: " + result.failure());
                case PENDING -> { }
            }
            if (System.nanoTime() >= deadline) {
                throw new IllegalStateException("The whitelist transaction " + transactionHash
                        + " was not accepted within " + INCLUSION_TIMEOUT.toSeconds() + " s; nothing was minted");
            }
            try {
                Thread.sleep(INCLUSION_POLL.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for " + transactionHash, e);
            }
        }
    }

    private AssetDeployment requireDeployment(UUID deploymentId) {
        AssetDeployment dep = deploymentRepository.findById(deploymentId)
                .orElseThrow(() -> new EntityNotFoundException("AssetDeployment", deploymentId));
        if (dep.getContractAddress() == null || dep.getContractAddress().startsWith("0x-PENDING")) {
            throw new IllegalStateException("Starknet ERC-20 not yet deployed: deploymentId=" + deploymentId);
        }
        return dep;
    }

    /** A Cairo {@code u256}: two felts, low then high 128 bits. */
    static List<BigInteger> u256(BigInteger value) {
        if (value.signum() < 0 || value.bitLength() > 256) {
            throw new IllegalArgumentException("Not a u256: " + value);
        }
        return List.of(value.and(MASK_128), value.shiftRight(128).and(MASK_128));
    }

    @SafeVarargs
    private static List<BigInteger> concat(List<BigInteger>... lists) {
        java.util.ArrayList<BigInteger> out = new java.util.ArrayList<>();
        for (List<BigInteger> list : lists) {
            out.addAll(list);
        }
        return out;
    }
}
