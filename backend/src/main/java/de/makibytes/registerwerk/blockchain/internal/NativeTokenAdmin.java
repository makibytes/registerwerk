package de.makibytes.registerwerk.blockchain.internal;

import de.makibytes.registerwerk.blockchain.internal.deploy.SorobanTokenAdminService;
import de.makibytes.registerwerk.blockchain.internal.deploy.StarknetErc20AdminService;
import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import org.springframework.stereotype.Component;

import java.math.BigInteger;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The register's token controls on the two chains with their own signing path: the Cairo ERC-20 on Starknet and
 * the Soroban RWA token on Stellar. {@link TokenAdminService} runs every register gate first and then calls the
 * matching operation here; each returns the transaction hash, which it records for the transaction poller.
 *
 * <p>Both tokens only credit a whitelisted (Soroban: allowlisted) recipient, so a subscription mint is a
 * whitelist followed by a mint, and the hashes of both are returned.
 */
@Component
class NativeTokenAdmin {

    /** A submission that does not come back in this time is reported as failed; nothing is recorded for it. */
    private static final Duration SUBMISSION_TIMEOUT = Duration.ofSeconds(180);

    /** Which native token an operation addresses. */
    enum Kind { STARKNET_ERC20, SOROBAN_RWA }

    /** The hashes of {@code whitelist} and the {@code mint} that followed it. */
    record WhitelistedMint(String whitelistTx, String mintTx) {}

    private final StarknetErc20AdminService starknet;
    private final SorobanTokenAdminService soroban;

    NativeTokenAdmin(StarknetErc20AdminService starknet, SorobanTokenAdminService soroban) {
        this.starknet = starknet;
        this.soroban = soroban;
    }

    /** The native token of a deployment, or null when it is an EVM (or another) token. */
    static Kind kindOf(AssetDeployment dep, TokenStandard standard) {
        if (dep.getChain() == Chain.STARKNET && standard == TokenStandard.STARKNET_ERC20) {
            return Kind.STARKNET_ERC20;
        }
        if (dep.getChain() == Chain.STELLAR && standard == TokenStandard.SOROBAN_RWA) {
            return Kind.SOROBAN_RWA;
        }
        return null;
    }

    String mint(Kind kind, UUID dep, String to, BigInteger amount) {
        return await(kind == Kind.STARKNET_ERC20 ? starknet.mint(dep, to, amount) : soroban.mint(dep, to, amount));
    }

    WhitelistedMint whitelistAndMint(Kind kind, UUID dep, String to, BigInteger amount) {
        String whitelist = whitelist(kind, dep, to);
        if (kind == Kind.STARKNET_ERC20) {
            starknet.awaitAccepted(dep, whitelist);
        }
        return new WhitelistedMint(whitelist, mint(kind, dep, to, amount));
    }

    String whitelist(Kind kind, UUID dep, String account) {
        return await(kind == Kind.STARKNET_ERC20 ? starknet.whitelist(dep, account) : soroban.whitelist(dep, account));
    }

    String unwhitelist(Kind kind, UUID dep, String account) {
        return await(kind == Kind.STARKNET_ERC20
                ? starknet.removeFromWhitelist(dep, account) : soroban.removeFromWhitelist(dep, account));
    }

    String freeze(Kind kind, UUID dep, String account, String reason) {
        return await(kind == Kind.STARKNET_ERC20
                ? starknet.freezeAddress(dep, account, reason) : soroban.setAddressFrozen(dep, account, true));
    }

    String unfreeze(Kind kind, UUID dep, String account) {
        return await(kind == Kind.STARKNET_ERC20
                ? starknet.unfreezeAddress(dep, account) : soroban.setAddressFrozen(dep, account, false));
    }

    String forcedTransfer(Kind kind, UUID dep, String from, String to, BigInteger amount, String legalBasis) {
        return await(kind == Kind.STARKNET_ERC20
                ? starknet.forcedTransfer(dep, from, to, amount, legalBasis)
                : soroban.forcedTransfer(dep, from, to, amount));
    }

    private static String await(CompletableFuture<String> submission) {
        try {
            String hash = submission.get(SUBMISSION_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            if (hash == null || hash.isBlank()) {
                throw new IllegalStateException("The chain returned no transaction hash");
            }
            return hash;
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw cause instanceof RuntimeException runtime ? runtime
                    : new IllegalStateException(cause.getMessage(), cause);
        } catch (TimeoutException e) {
            throw new IllegalStateException("The chain did not answer within " + SUBMISSION_TIMEOUT.toSeconds()
                    + " s; the operation may or may not have been sent", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while submitting", e);
        }
    }
}
