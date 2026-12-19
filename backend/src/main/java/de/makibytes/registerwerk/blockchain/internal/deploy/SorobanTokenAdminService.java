package de.makibytes.registerwerk.blockchain.internal.deploy;

import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.stellar.sdk.scval.Scv;
import org.stellar.sdk.xdr.SCVal;

import java.math.BigInteger;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Registry-operator controls of the Soroban RWA token on Stellar ({@code contracts/soroban}), signed by the
 * registry account, which is admin and manager of the token, its compliance contract and its allowlist.
 *
 * <ul>
 *   <li>{@code mint(to, amount, operator)}, {@code forced_transfer(from, to, amount, operator)}</li>
 *   <li>{@code set_address_frozen(account, freeze, operator)}: the holder-level freeze</li>
 *   <li>{@code allow(account, operator)} / {@code disallow(account, operator)} on the token's identity verifier
 *       (the allowlist contract): only an allowed account can receive units. The verifier's address is read from
 *       the token ({@code identity_verifier()}), so nothing extra has to be stored per deployment.</li>
 * </ul>
 *
 * <p>Each call waits for its ledger ({@link SorobanTokenService#invoke}), so a whitelist and the mint after it
 * cannot be reordered. Methods return the transaction hash.
 */
@Service
public class SorobanTokenAdminService {

    private static final Logger log = LoggerFactory.getLogger(SorobanTokenAdminService.class);

    private final AssetDeploymentRepository deploymentRepository;
    private final SorobanTokenService soroban;

    public SorobanTokenAdminService(AssetDeploymentRepository deploymentRepository, SorobanTokenService soroban) {
        this.deploymentRepository = deploymentRepository;
        this.soroban = soroban;
    }

    public CompletableFuture<String> mint(UUID deploymentId, String to, BigInteger amount) {
        AssetDeployment dep = requireDeployment(deploymentId);
        log.info("Soroban mint to={} amount={} on deployment={}", to, amount, deploymentId);
        return soroban.invoke(dep.getNetwork(), dep.getContractAddress(), "mint",
                List.of(Scv.toAddress(to), units(amount), operator(dep)));
    }

    public CompletableFuture<String> whitelist(UUID deploymentId, String account) {
        AssetDeployment dep = requireDeployment(deploymentId);
        log.info("Soroban allow={} on deployment={}", account, deploymentId);
        return soroban.invoke(dep.getNetwork(), verifier(dep), "allow", List.of(Scv.toAddress(account), operator(dep)));
    }

    public CompletableFuture<String> removeFromWhitelist(UUID deploymentId, String account) {
        AssetDeployment dep = requireDeployment(deploymentId);
        log.info("Soroban disallow={} on deployment={}", account, deploymentId);
        return soroban.invoke(dep.getNetwork(), verifier(dep), "disallow",
                List.of(Scv.toAddress(account), operator(dep)));
    }

    public CompletableFuture<String> setAddressFrozen(UUID deploymentId, String account, boolean frozen) {
        AssetDeployment dep = requireDeployment(deploymentId);
        log.info("Soroban set_address_frozen={} frozen={} on deployment={}", account, frozen, deploymentId);
        return soroban.invoke(dep.getNetwork(), dep.getContractAddress(), "set_address_frozen",
                List.of(Scv.toAddress(account), Scv.toBoolean(frozen), operator(dep)));
    }

    public CompletableFuture<String> forcedTransfer(UUID deploymentId, String from, String to, BigInteger amount) {
        AssetDeployment dep = requireDeployment(deploymentId);
        log.info("Soroban forced_transfer from={} to={} amount={} on deployment={}", from, to, amount, deploymentId);
        return soroban.invoke(dep.getNetwork(), dep.getContractAddress(), "forced_transfer",
                List.of(Scv.toAddress(from), Scv.toAddress(to), units(amount), operator(dep)));
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** The allowlist contract the token asks whether an account may hold units. */
    private String verifier(AssetDeployment dep) {
        SCVal address = soroban.read(dep.getNetwork(), dep.getContractAddress(), "identity_verifier", List.of());
        return Scv.fromAddress(address).toString();
    }

    private SCVal operator(AssetDeployment dep) {
        return Scv.toAddress(soroban.registryAccount(dep.getNetwork()));
    }

    /** The token counts whole units as {@code i128}. */
    static SCVal units(BigInteger amount) {
        if (amount.signum() <= 0 || amount.bitLength() > 126) {
            throw new IllegalArgumentException("Not a valid unit amount: " + amount);
        }
        return Scv.toInt128(amount);
    }

    private AssetDeployment requireDeployment(UUID deploymentId) {
        AssetDeployment dep = deploymentRepository.findById(deploymentId)
                .orElseThrow(() -> new EntityNotFoundException("AssetDeployment", deploymentId));
        if (dep.getContractAddress() == null || dep.getContractAddress().startsWith("0x-PENDING")) {
            throw new IllegalStateException("Soroban token not yet deployed: deploymentId=" + deploymentId);
        }
        return dep;
    }
}
