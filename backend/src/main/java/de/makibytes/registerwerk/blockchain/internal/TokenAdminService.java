package de.makibytes.registerwerk.blockchain.internal;

import de.makibytes.registerwerk.wallet.api.WalletRole;
import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.shared.RegisterFreeze;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.Bool;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Utf8String;
import org.web3j.abi.datatypes.generated.Uint256;

import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.blockchain.api.BlockchainTransactionService;
import de.makibytes.registerwerk.blockchain.api.EvmContractService;
import de.makibytes.registerwerk.blockchain.api.TokenAdminPort;
import de.makibytes.registerwerk.blockchain.api.ZamaRelayerClient;
import de.makibytes.registerwerk.blockchain.events.TokenAdminActionEvent;
import de.makibytes.registerwerk.chain.api.ChainDescriptor;
import de.makibytes.registerwerk.kyc.api.HolderBlockGate;
import de.makibytes.registerwerk.kyc.api.OutboundDestinationGate;
import de.makibytes.registerwerk.blockchain.api.RequestEvidence;
import de.makibytes.registerwerk.travelrule.api.TravelRuleGate;

/**
 * Registry-operator administrative controls for ERC-20, ERC-721, and ERC-1155 token contracts.
 *
 * <p>All write operations submit transactions asynchronously and return a tracking UUID.
 * The client polls {@code GET /api/v1/transactions/{txId}} for status. Every operation also
 * publishes a {@link TokenAdminActionEvent} to the tamper-evident audit log (eWpRV §6) via
 * {@link #submitAdmin}, the single chokepoint all of these calls funnel through.
 *
 * <p>Regulatory basis:
 * <ul>
 *   <li>{@link #pause} / {@link #unpause}     — MiCAR Art. 36, 84; eWpG §24</li>
 *   <li>{@link #freezeAddress}                — AWG §17, GwG §40; MiCAR Art. 36</li>
 *   <li>{@link #unfreezeAddress}              — lift sanctions freeze</li>
 *   <li>{@link #whitelist}                    — add to on-chain transfer whitelist</li>
 *   <li>{@link #unwhitelist}                  — remove from on-chain transfer whitelist</li>
 *   <li>{@link #forcedTransfer}               — eWpG §24 Berichtigung (BaFin/court order)</li>
 *   <li>{@link #forcedTransferSingle}         — ERC-1155: forced transfer of specific token id</li>
 *   <li>{@link #forcedApprove}                — regulatory approval override</li>
 *   <li>{@link #forceBurn}                    — eWpG §26 Einziehung (compulsory cancellation)</li>
 *   <li>{@link #forceBurnSingle}              — ERC-1155: forced burn of specific token id</li>
 *   <li>{@link #setSupplyCap}                 — MiCAR Art. 46 (regulatory issuance ceiling)</li>
 * </ul>
 */
@Service
@Transactional
public class TokenAdminService implements TokenAdminPort {

    private static final Logger log = LoggerFactory.getLogger(TokenAdminService.class);
    private static final UUID SYSTEM_ACTOR = new UUID(0L, 0L);

    private final AssetDeploymentRepository deploymentRepository;
    private final AssetLookupPort assetLookupPort;
    private final EvmContractService evmContractService;
    private final de.makibytes.registerwerk.blockchain.api.DurableEvmTransactionGateway durableTransactions;
    private final BlockchainTransactionService txService;
    private final TravelRuleGate travelRuleGate;
    private final HolderBlockGate holderBlockGate;
    private final OutboundDestinationGate destinationGate;
    private final ApplicationEventPublisher eventPublisher;
    private final ZamaRelayerClient zamaRelayerClient;
    private final SolanaTokenAdminService solanaTokenAdminService;
    private final NativeTokenAdmin nativeTokens;

    public TokenAdminService(
            AssetDeploymentRepository deploymentRepository,
            AssetLookupPort assetLookupPort,
            EvmContractService evmContractService,
            de.makibytes.registerwerk.blockchain.api.DurableEvmTransactionGateway durableTransactions,
            BlockchainTransactionService txService,
            TravelRuleGate travelRuleGate,
            HolderBlockGate holderBlockGate,
            OutboundDestinationGate destinationGate,
            ApplicationEventPublisher eventPublisher,
            ZamaRelayerClient zamaRelayerClient,
            SolanaTokenAdminService solanaTokenAdminService,
            NativeTokenAdmin nativeTokens) {
        this.solanaTokenAdminService = solanaTokenAdminService;
        this.nativeTokens = nativeTokens;
        this.deploymentRepository = deploymentRepository;
        this.assetLookupPort = assetLookupPort;
        this.evmContractService = evmContractService;
        this.durableTransactions = durableTransactions;
        this.txService = txService;
        this.travelRuleGate = travelRuleGate;
        this.holderBlockGate = holderBlockGate;
        this.destinationGate = destinationGate;
        this.eventPublisher = eventPublisher;
        this.zamaRelayerClient = zamaRelayerClient;
    }

    // ── Pause / Unpause (MiCAR Art. 36, 84; eWpG §24) ────────────────────────

    @Override
    public UUID pause(UUID deploymentId, UUID actorId, String actorRole) {
        log.info("ADMIN pause on deployment={}", deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        AssetLookupPort.AssetInfo asset = requireEvmToken(dep);
        return submitAdmin(dep, asset, new Function("pause", Collections.emptyList(), Collections.emptyList()),
                "pause", Map.of(), actorId, actorRole);
    }

    public UUID unpause(UUID deploymentId, UUID actorId, String actorRole) {
        log.info("ADMIN unpause on deployment={}", deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        AssetLookupPort.AssetInfo asset = requireEvmToken(dep);
        return submitAdmin(dep, asset, new Function("unpause", Collections.emptyList(), Collections.emptyList()),
                "unpause", Map.of(), actorId, actorRole);
    }

    // ── Address freeze (AWG §17, GwG §40; MiCAR Art. 36) ─────────────────────

    /**
     * Freezes {@code walletAddress}. Covers ERC-20/721/1155 and, for the §16 eWpG Sperrvermerk sync (H5), the
     * ERC-4626/7540 vault shares ({@code EwpgCompliance.freezeAddress}, the same control as on ERC-20) and the
     * confidential ERC-3643 ({@code ERC7984Rwa.blockUser}). ERC-3525 has its own admin service and
     * plain ERC-3643 goes through {@code Erc3643LifecycleService}.
     */
    public UUID freezeAddress(UUID deploymentId, String walletAddress, String reason, String legalBasis,
                               UUID actorId, String actorRole) {
        log.info("ADMIN freezeAddress={} on deployment={}", walletAddress, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        NativeTokenAdmin.Kind nativeKind = nativeKind(dep);
        if (nativeKind != null) {
            String tx = nativeTokens.freeze(nativeKind, dep.getId(), walletAddress, reason);
            return recordAdmin(dep, dep.getAssetId(), tx, "freezeAddress",
                    Map.of("address", walletAddress, "reason", reason, "legalBasis", legalBasis), actorId, actorRole);
        }
        AssetLookupPort.AssetInfo asset = requireEvmToken(dep, true);
        if (asset.tokenStandard() == TokenStandard.CONF_ERC3643) {
            Function confidential = new Function("blockUser",
                    Collections.singletonList(new Address(walletAddress)), Collections.emptyList());
            return submitAdmin(dep, asset, confidential, "confidentialSetAddressFrozen",
                    Map.of("address", walletAddress, "frozen", true, "reason", reason, "legalBasis", legalBasis),
                    actorId, actorRole);
        }
        Function fn = new Function("freezeAddress",
                Arrays.asList(new Address(walletAddress), new Utf8String(reason)),
                Collections.emptyList());
        return submitAdmin(dep, asset, fn, "freezeAddress",
                Map.of("address", walletAddress, "reason", reason, "legalBasis", legalBasis), actorId, actorRole);
    }

    /**
     * Manual unfreeze. Refused while an ACTIVE §16 eWpG Sperrvermerk covers the wallet (T3-16):
     * a court-ordered freeze is lifted by lifting the block (4-eyes, audited), which the
     * Sperrvermerk sync listener propagates via {@link #unfreezeAfterBlockLift}.
     */
    public UUID unfreezeAddress(UUID deploymentId, String walletAddress, UUID actorId, String actorRole) {
        requireNotBlocked(walletAddress);
        return doUnfreezeAddress(deploymentId, walletAddress, actorId, actorRole);
    }

    /** {@inheritDoc} Always runs as the SYSTEM actor; skips the block check by design. */
    @Override
    public UUID unfreezeAfterBlockLift(UUID deploymentId, String walletAddress) {
        return doUnfreezeAddress(deploymentId, walletAddress, SYSTEM_ACTOR, "SYSTEM");
    }

    private UUID doUnfreezeAddress(UUID deploymentId, String walletAddress, UUID actorId, String actorRole) {
        log.info("ADMIN unfreezeAddress={} on deployment={}", walletAddress, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        NativeTokenAdmin.Kind nativeKind = nativeKind(dep);
        if (nativeKind != null) {
            String tx = nativeTokens.unfreeze(nativeKind, dep.getId(), walletAddress);
            return recordAdmin(dep, dep.getAssetId(), tx, "unfreezeAddress", Map.of("address", walletAddress),
                    actorId, actorRole);
        }
        AssetLookupPort.AssetInfo asset = requireEvmToken(dep, true);
        if (asset.tokenStandard() == TokenStandard.CONF_ERC3643) {
            Function confidential = new Function("unblockUser",
                    Collections.singletonList(new Address(walletAddress)), Collections.emptyList());
            return submitAdmin(dep, asset, confidential, "confidentialSetAddressFrozen",
                    Map.of("address", walletAddress, "frozen", false), actorId, actorRole);
        }
        Function fn = new Function("unfreezeAddress",
                Collections.singletonList(new Address(walletAddress)),
                Collections.emptyList());
        return submitAdmin(dep, asset, fn, "unfreezeAddress", Map.of("address", walletAddress), actorId, actorRole);
    }

    // ── Whitelist management ──────────────────────────────────────────────────

    /** Adds {@code walletAddress} to the on-chain transfer whitelist. */
    @Override
    public UUID whitelist(UUID deploymentId, String walletAddress, UUID actorId, String actorRole) {
        log.info("ADMIN whitelist={} on deployment={}", walletAddress, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        NativeTokenAdmin.Kind nativeKind = nativeKind(dep);
        if (nativeKind != null) {
            requireNotBlocked(walletAddress);
            destinationGate.require(dep.getAssetId(), walletAddress, "whitelist");
            String tx = nativeTokens.whitelist(nativeKind, dep.getId(), walletAddress);
            return recordAdmin(dep, dep.getAssetId(), tx, "whitelist", Map.of("address", walletAddress),
                    actorId, actorRole);
        }
        AssetLookupPort.AssetInfo asset = requireEvmToken(dep);
        requireNotBlocked(walletAddress);
        destinationGate.require(dep.getAssetId(), walletAddress, "whitelist");
        Function fn = new Function("whitelist",
                Collections.singletonList(new Address(walletAddress)),
                Collections.emptyList());
        return submitAdmin(dep, asset, fn, "whitelist", Map.of("address", walletAddress), actorId, actorRole);
    }

    /** Removes {@code walletAddress} from the on-chain transfer whitelist. */
    @Override
    public UUID unwhitelist(UUID deploymentId, String walletAddress, UUID actorId, String actorRole) {
        log.info("ADMIN removeFromWhitelist={} on deployment={}", walletAddress, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        NativeTokenAdmin.Kind nativeKind = nativeKind(dep);
        if (nativeKind != null) {
            String tx = nativeTokens.unwhitelist(nativeKind, dep.getId(), walletAddress);
            return recordAdmin(dep, dep.getAssetId(), tx, "removeFromWhitelist", Map.of("address", walletAddress),
                    actorId, actorRole);
        }
        AssetLookupPort.AssetInfo asset = requireEvmToken(dep);
        Function fn = new Function("removeFromWhitelist",
                Collections.singletonList(new Address(walletAddress)),
                Collections.emptyList());
        return submitAdmin(dep, asset, fn, "removeFromWhitelist", Map.of("address", walletAddress), actorId, actorRole);
    }

    // ── Forced transfer — eWpG §24 Berichtigung ───────────────────────────────

    @Override
    public UUID forcedTransfer(UUID deploymentId, String from, String to, BigInteger value, String legalBasis,
                               UUID actorId, String actorRole) {
        log.info("ADMIN forcedTransfer from={} to={} value={} on deployment={}", from, to, value, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        AssetLookupPort.AssetInfo asset = requireTokenForForcedTransfer(dep);
        RegisterFreeze.requireOpen(asset.status(), asset.id(), "forcedTransfer");
        if (asset.tokenStandard() == TokenStandard.ERC1155) {
            throw new IllegalArgumentException(
                    "forcedTransfer is not available for ERC-1155 tokens (it would only target token id 0) "
                    + "— use forcedTransferSingle to target a specific token id");
        }
        requireLegalBasis(legalBasis);
        requireNotBlocked(from);
        requireNotBlocked(to);
        destinationGate.require(dep.getAssetId(), to, "forcedTransfer");
        // TFR Reg (EU) 2023/1113: deliver (await) / record Travel Rule information before
        // submitting the on-chain transfer. No EUR valuation is available at this layer (parked T6-06:
        // unknown = above the Art. 14(5) threshold); the instructed token amount travels in transferDetails.
        travelRuleGate.enforceOutbound(travelRuleContext(dep, asset, from, to, value));
        NativeTokenAdmin.Kind nativeKind = NativeTokenAdmin.kindOf(dep, asset.tokenStandard());
        if (nativeKind != null) {
            String tx = nativeTokens.forcedTransfer(nativeKind, dep.getId(), from, to, value, legalBasis);
            return recordAdmin(dep, asset.id(), tx, "forcedTransfer",
                    Map.of("from", from, "to", to, "value", value.toString(), "legalBasis", legalBasis),
                    actorId, actorRole);
        }
        Function fn = new Function(
                forcedTransferMethodName(asset.tokenStandard()),
                Arrays.asList(new Address(from), new Address(to), new Uint256(value), new Utf8String(legalBasis)),
                Collections.emptyList());
        return submitAdmin(dep, asset, fn, "forcedTransfer",
                Map.of("from", from, "to", to, "value", value.toString(), "legalBasis", legalBasis),
                actorId, actorRole);
    }

    /**
     * ERC-1155 only: forces transfer of {@code amount} of token {@code id} from {@code from} to {@code to}.
     */
    public UUID forcedTransferSingle(UUID deploymentId, String from, String to,
                                     BigInteger id, BigInteger amount, String legalBasis,
                                     UUID actorId, String actorRole) {
        log.info("ADMIN forcedTransferSingle id={} amount={} on deployment={}", id, amount, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        AssetLookupPort.AssetInfo asset = requireEvmToken(dep);
        RegisterFreeze.requireOpen(asset.status(), asset.id(), "forcedTransferSingle");
        requireLegalBasis(legalBasis);
        requireNotBlocked(from);
        requireNotBlocked(to);
        destinationGate.require(dep.getAssetId(), to, "forcedTransferSingle");
        travelRuleGate.enforceOutbound(travelRuleContext(dep, asset, from, to, amount));
        if (asset.tokenStandard() != TokenStandard.ERC1155) {
            throw new IllegalArgumentException("forcedTransferSingle is only available for ERC-1155 tokens");
        }
        Function fn = new Function("forcedTransferSingle",
                Arrays.asList(new Address(from), new Address(to), new Uint256(id),
                        new Uint256(amount), new Utf8String(legalBasis)),
                Collections.emptyList());
        return submitAdmin(dep, asset, fn, "forcedTransferSingle",
                Map.of("from", from, "to", to, "id", id.toString(),
                        "amount", amount.toString(), "legalBasis", legalBasis),
                actorId, actorRole);
    }

    // ── Forced approve ────────────────────────────────────────────────────────

    public UUID forcedApprove(UUID deploymentId, String owner, String spender, BigInteger value, String legalBasis,
                              UUID actorId, String actorRole) {
        log.info("ADMIN forcedApprove owner={} spender={} value={} on deployment={}", owner, spender, value, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        AssetLookupPort.AssetInfo asset = requireEvmToken(dep);
        RegisterFreeze.requireOpen(asset.status(), asset.id(), "forcedApprove");
        requireLegalBasis(legalBasis);
        requireNotBlocked(owner);
        destinationGate.require(dep.getAssetId(), spender, "forcedApprove");
        Function fn = new Function(
                forcedApproveMethodName(asset.tokenStandard()),
                Arrays.asList(new Address(owner), new Address(spender), new Uint256(value), new Utf8String(legalBasis)),
                Collections.emptyList());
        return submitAdmin(dep, asset, fn, "forcedApprove",
                Map.of("owner", owner, "spender", spender, "value", value.toString(), "legalBasis", legalBasis),
                actorId, actorRole);
    }

    // ── Forced burn — eWpG §26 Einziehung ────────────────────────────────────

    @Override
    public UUID forceBurn(UUID deploymentId, String from, BigInteger value, String legalBasis,
                          UUID actorId, String actorRole) {
        log.info("ADMIN forceBurn from={} value={} on deployment={}", from, value, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        AssetLookupPort.AssetInfo asset = requireEvmToken(dep);
        RegisterFreeze.requireOpen(asset.status(), asset.id(), "forceBurn");
        if (asset.tokenStandard() == TokenStandard.ERC1155) {
            throw new IllegalArgumentException(
                    "forceBurn is not available for ERC-1155 tokens (it would only target token id 0) "
                    + "— use forceBurnSingle to target a specific token id");
        }
        requireLegalBasis(legalBasis);
        requireNotBlocked(from);
        Function fn = new Function("forceBurn",
                Arrays.asList(new Address(from), new Uint256(value), new Utf8String(legalBasis)),
                Collections.emptyList());
        return submitAdmin(dep, asset, fn, "forceBurn",
                Map.of("from", from, "value", value.toString(), "legalBasis", legalBasis), actorId, actorRole);
    }

    /**
     * ERC-1155 only: forces burn of {@code amount} of token {@code id} from {@code from}.
     */
    @Override
    public UUID forceBurnSingle(UUID deploymentId, String from, BigInteger id, BigInteger amount, String legalBasis,
                                UUID actorId, String actorRole) {
        log.info("ADMIN forceBurnSingle id={} amount={} on deployment={}", id, amount, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        AssetLookupPort.AssetInfo asset = requireEvmToken(dep);
        RegisterFreeze.requireOpen(asset.status(), asset.id(), "forceBurnSingle");
        if (asset.tokenStandard() != TokenStandard.ERC1155) {
            throw new IllegalArgumentException("forceBurnSingle is only available for ERC-1155 tokens");
        }
        requireLegalBasis(legalBasis);
        requireNotBlocked(from);
        Function fn = new Function("forceBurnSingle",
                Arrays.asList(new Address(from), new Uint256(id), new Uint256(amount), new Utf8String(legalBasis)),
                Collections.emptyList());
        return submitAdmin(dep, asset, fn, "forceBurnSingle",
                Map.of("from", from, "id", id.toString(), "amount", amount.toString(), "legalBasis", legalBasis),
                actorId, actorRole);
    }

    // ── Confidential force-burn (eWpG §26 Einziehung, ERC-7984 encrypted amounts) ─────────────

    /**
     * Forced burn on a confidential (Zama fhEVM) token.
     * {@code ConfidentialERC20.confidentialBurn}/{@code ConfidentialERC3643.confidentialBurn}
     * are already {@code onlyOwner}/{@code onlyAgent}-gated — i.e. already exactly the forced-burn
     * primitive, no separate contract method is needed. What this adds is encrypting
     * {@code amount} into a ciphertext handle + input proof before submitting it, via the
     * {@link ZamaRelayerClient} (a companion relayer sidecar — see that interface's class-level
     * note on what is and is not verified end-to-end here).
     */
    public UUID confidentialForceBurn(UUID deploymentId, String from, BigInteger amount, String legalBasis,
                                       UUID actorId, String actorRole) {
        log.info("ADMIN confidentialForceBurn from={} on deployment={}", from, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        AssetLookupPort.AssetInfo asset = assetLookupPort.findById(dep.getAssetId())
                .orElseThrow(() -> new de.makibytes.registerwerk.shared.EntityNotFoundException("Asset", dep.getAssetId()));
        if (asset.tokenStandard() != TokenStandard.CONF_ERC20 && asset.tokenStandard() != TokenStandard.CONF_ERC3643) {
            throw new IllegalArgumentException("confidentialForceBurn is only available for confidential token standards");
        }
        if (!zamaRelayerClient.isConfigured()) {
            throw new IllegalStateException(
                    "Confidential force-burn requires a configured Zama relayer sidecar "
                    + "(registerwerk.zama.relayer-url) to encrypt the burn amount.");
        }
        requireNotBlocked(from);
        String operatorAddress = evmContractService.signer(
                new ChainDescriptor(dep.getChain(), dep.getNetwork()), WalletRole.TOKEN_AGENT).address();
        ZamaRelayerClient.EncryptedInput encrypted =
                zamaRelayerClient.encryptInput(dep.getContractAddress(), operatorAddress, amount);

        // ERC-3643: forceConfidentialBurn overrides pause, block and frozen amounts (eWpG §26). The
        // confidential ERC-20 burns with the owner's confidentialBurn, which respects a frozen amount: lift
        // the freeze first.
        String burnFunction = asset.tokenStandard() == TokenStandard.CONF_ERC3643
                ? "forceConfidentialBurn" : "confidentialBurn";
        Function fn = new Function(burnFunction,
                Arrays.asList(
                        new Address(from),
                        new org.web3j.abi.datatypes.generated.Bytes32(
                                org.web3j.utils.Numeric.hexStringToByteArray(encrypted.ciphertextHandle())),
                        new org.web3j.abi.datatypes.DynamicBytes(
                                org.web3j.utils.Numeric.hexStringToByteArray(encrypted.inputProofHex()))
                ),
                Collections.emptyList());
        return submitAdmin(dep, asset, fn, "confidentialForceBurn",
                Map.of("from", from, "amount", amount.toString(), "legalBasis", legalBasis), actorId, actorRole);
    }

    // ── Confidential issuance (issuer/operator minting, encrypted amounts) ───────────────────

    /**
     * Confidential mint — the ERC-7984/ERC-3643 encrypted-amount equivalent of {@link #mint}.
     * Same encrypt-then-submit shape as {@link #confidentialForceBurn}: the amount is encrypted
     * server-side via {@link ZamaRelayerClient} (there is no browser/wallet in an
     * issuer-initiated mint any more than in an operator-initiated force-burn — an investor's own
     * confidential TRANSFER, by contrast, is encrypted client-side by the frontend and never
     * reaches this method).
     */
    public UUID confidentialMint(UUID deploymentId, String toAddress, BigInteger amount,
                                  UUID actorId, String actorRole) {
        log.info("ISSUER confidentialMint to={} on deployment={}", toAddress, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        AssetLookupPort.AssetInfo asset = assetLookupPort.findById(dep.getAssetId())
                .orElseThrow(() -> new EntityNotFoundException("Asset", dep.getAssetId()));
        if (asset.tokenStandard() != TokenStandard.CONF_ERC20 && asset.tokenStandard() != TokenStandard.CONF_ERC3643) {
            throw new IllegalArgumentException("confidentialMint is only available for confidential token standards");
        }
        if (!zamaRelayerClient.isConfigured()) {
            throw new IllegalStateException(
                    "Confidential mint requires a configured Zama relayer sidecar "
                    + "(registerwerk.zama.relayer-url) to encrypt the mint amount.");
        }
        requireNotBlocked(toAddress);
        destinationGate.require(dep.getAssetId(), toAddress, "confidentialMint");
        String operatorAddress = evmContractService.signer(
                new ChainDescriptor(dep.getChain(), dep.getNetwork()), WalletRole.TOKEN_AGENT).address();
        ZamaRelayerClient.EncryptedInput encrypted =
                zamaRelayerClient.encryptInput(dep.getContractAddress(), operatorAddress, amount);

        Function fn = new Function("confidentialMint",
                Arrays.asList(
                        new Address(toAddress),
                        new org.web3j.abi.datatypes.generated.Bytes32(
                                org.web3j.utils.Numeric.hexStringToByteArray(encrypted.ciphertextHandle())),
                        new org.web3j.abi.datatypes.DynamicBytes(
                                org.web3j.utils.Numeric.hexStringToByteArray(encrypted.inputProofHex()))
                ),
                Collections.emptyList());
        return submitAdmin(dep, asset, fn, "confidentialMint",
                Map.of("toAddress", toAddress, "amount", amount.toString()), actorId, actorRole);
    }

    // ── Confidential viewer ACL (who besides the holder can decrypt a balance) ───────────────

    /**
     * Grants {@code viewerAddress} decrypt rights on every holder's (and total supply's) FUTURE
     * balance handle on this confidential token — see {@code ConfidentialERC20.addViewer}'s doc
     * comment for the "additive, not retroactive" ACL semantics. Typically used to add an
     * auditor, or an issuer's own wallet, after deployment (the operator's and initially
     * configured auditor's viewer addresses are already granted at deploy time — see
     * {@code ContractAddressConfig.confidentialInitialViewers}).
     */
    public UUID confidentialAddViewer(UUID deploymentId, String viewerAddress, UUID actorId, String actorRole) {
        log.info("ADMIN confidentialAddViewer={} on deployment={}", viewerAddress, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        AssetLookupPort.AssetInfo asset = requireConfidentialToken(dep);
        RegisterFreeze.requireOpen(asset.status(), asset.id(), "confidentialMint");
        RegisterFreeze.requireOpen(asset.status(), asset.id(), "confidentialForceBurn");
        Function fn = new Function("addViewer",
                Collections.singletonList(new Address(viewerAddress)), Collections.emptyList());
        return submitAdmin(dep, asset, fn, "confidentialAddViewer", Map.of("viewer", viewerAddress), actorId, actorRole);
    }

    /**
     * Stops granting {@code viewerAddress} decrypt rights on FUTURE balance mutations — does NOT
     * revoke already-granted access to existing ciphertext handles (Zama's ACL has no revoke
     * primitive; see {@code ConfidentialERC20.removeViewer}'s doc comment).
     */
    public UUID confidentialRemoveViewer(UUID deploymentId, String viewerAddress, UUID actorId, String actorRole) {
        log.info("ADMIN confidentialRemoveViewer={} on deployment={}", viewerAddress, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        AssetLookupPort.AssetInfo asset = requireConfidentialToken(dep);
        Function fn = new Function("removeViewer",
                Collections.singletonList(new Address(viewerAddress)), Collections.emptyList());
        return submitAdmin(dep, asset, fn, "confidentialRemoveViewer", Map.of("viewer", viewerAddress), actorId, actorRole);
    }

    private AssetLookupPort.AssetInfo requireConfidentialToken(AssetDeployment dep) {
        AssetLookupPort.AssetInfo asset = assetLookupPort.findById(dep.getAssetId())
                .orElseThrow(() -> new EntityNotFoundException("Asset", dep.getAssetId()));
        if (asset.tokenStandard() != TokenStandard.CONF_ERC20 && asset.tokenStandard() != TokenStandard.CONF_ERC3643) {
            throw new IllegalArgumentException("This operation is only available for confidential token standards");
        }
        return asset;
    }

    // ── Confidential ERC-3643 pause / freeze  ───────────
    //
    // ConfidentialERC3643 (OpenZeppelin ERC7984Rwa) implements pause()/unpause() and
    // blockUser/unblockUser — the eWpG §24/MiCAR Art. 36,84 corrective-action machinery every
    // other T-REX-family token exposes — but confidential deployments are routed to neither this
    // class's plaintext pause()/freezeAddress() (requireEvmToken() rejects CONF_ERC3643,
    // redirecting it to Erc3643LifecycleService) nor Erc3643LifecycleService (which needs an
    // Erc3643Suite row that EwpgConfidentialFactory deployments never have). These take no
    // encrypted arguments, so no relayer round-trip is needed.

    public UUID confidentialPause(UUID deploymentId, UUID actorId, String actorRole) {
        log.info("ADMIN confidentialPause on deployment={}", deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        AssetLookupPort.AssetInfo asset = requireConfidentialErc3643Token(dep);
        Function fn = new Function("pause", Collections.emptyList(), Collections.emptyList());
        return submitAdmin(dep, asset, fn, "confidentialPause", Map.of(), actorId, actorRole);
    }

    public UUID confidentialUnpause(UUID deploymentId, UUID actorId, String actorRole) {
        log.info("ADMIN confidentialUnpause on deployment={}", deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        AssetLookupPort.AssetInfo asset = requireConfidentialErc3643Token(dep);
        Function fn = new Function("unpause", Collections.emptyList(), Collections.emptyList());
        return submitAdmin(dep, asset, fn, "confidentialUnpause", Map.of(), actorId, actorRole);
    }

    /**
     * Blocks or unblocks an address on the confidential ERC-3643 token ({@code ERC7984Rwa.blockUser} /
     * {@code unblockUser}); one method covers both directions of the operator's freeze switch.
     */
    public UUID confidentialSetAddressFrozen(UUID deploymentId, String walletAddress, boolean frozen,
                                             UUID actorId, String actorRole) {
        log.info("ADMIN confidentialSetAddressFrozen={} frozen={} on deployment={}",
                walletAddress, frozen, deploymentId);
        if (!frozen) {
            // Same rule as unfreezeAddress (T3-16): no manual release under an ACTIVE Sperrvermerk.
            requireNotBlocked(walletAddress);
        }
        AssetDeployment dep = requireDeployment(deploymentId);
        AssetLookupPort.AssetInfo asset = requireConfidentialErc3643Token(dep);
        Function fn = new Function(frozen ? "blockUser" : "unblockUser",
                Collections.singletonList(new Address(walletAddress)), Collections.emptyList());
        return submitAdmin(dep, asset, fn, "confidentialSetAddressFrozen",
                Map.of("address", walletAddress, "frozen", frozen), actorId, actorRole);
    }

    /**
     * eWpG §24 Berichtigung on a confidential (Zama fhEVM) ERC-3643 token.
     * {@code ConfidentialERC3643.forceConfidentialTransferFrom(address,address,externalEuint64,bytes)} —
     * unlike {@code pause}/{@code unpause}/{@code blockUser} above, this one DOES take an
     * encrypted argument (the amount), so it needs the same relayer round-trip as
     * {@link #confidentialForceBurn}/{@link #confidentialMint}. Confidential ERC-20 has no
     * {@code forcedTransfer} equivalent, so this is CONF_ERC3643-only (see
     * {@link #requireConfidentialErc3643Token}), unlike {@code confidentialForceBurn} which
     * covers both confidential standards.
     */
    public UUID confidentialForcedTransfer(UUID deploymentId, String from, String to, BigInteger amount,
                                           String legalBasis, UUID actorId, String actorRole) {
        log.info("ADMIN confidentialForcedTransfer from={} to={} on deployment={}", from, to, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        AssetLookupPort.AssetInfo asset = requireConfidentialErc3643Token(dep);
        RegisterFreeze.requireOpen(asset.status(), asset.id(), "confidentialForcedTransfer");
        if (!zamaRelayerClient.isConfigured()) {
            throw new IllegalStateException(
                    "Confidential forced-transfer requires a configured Zama relayer sidecar "
                    + "(registerwerk.zama.relayer-url) to encrypt the transfer amount.");
        }
        requireLegalBasis(legalBasis);
        requireNotBlocked(from);
        requireNotBlocked(to);
        destinationGate.require(dep.getAssetId(), to, "confidentialForcedTransfer");
        travelRuleGate.enforceOutbound(travelRuleContext(dep, asset, from, to, amount));
        String operatorAddress = evmContractService.signer(
                new ChainDescriptor(dep.getChain(), dep.getNetwork()), WalletRole.TOKEN_AGENT).address();
        ZamaRelayerClient.EncryptedInput encrypted =
                zamaRelayerClient.encryptInput(dep.getContractAddress(), operatorAddress, amount);

        Function fn = new Function("forceConfidentialTransferFrom",
                Arrays.asList(
                        new Address(from),
                        new Address(to),
                        new org.web3j.abi.datatypes.generated.Bytes32(
                                org.web3j.utils.Numeric.hexStringToByteArray(encrypted.ciphertextHandle())),
                        new org.web3j.abi.datatypes.DynamicBytes(
                                org.web3j.utils.Numeric.hexStringToByteArray(encrypted.inputProofHex()))
                ),
                Collections.emptyList());
        return submitAdmin(dep, asset, fn, "confidentialForcedTransfer",
                Map.of("from", from, "to", to, "amount", amount.toString(), "legalBasis", legalBasis),
                actorId, actorRole);
    }

    private AssetLookupPort.AssetInfo requireConfidentialErc3643Token(AssetDeployment dep) {
        AssetLookupPort.AssetInfo asset = assetLookupPort.findById(dep.getAssetId())
                .orElseThrow(() -> new EntityNotFoundException("Asset", dep.getAssetId()));
        if (asset.tokenStandard() != TokenStandard.CONF_ERC3643) {
            throw new IllegalArgumentException("This operation is only available for confidential ERC-3643 tokens");
        }
        return asset;
    }

    // ── Standard issuance (issuer minting/burning) ────────────────────────────

    @Override
    public UUID mint(UUID deploymentId, String toAddress, BigInteger amount, UUID actorId, String actorRole) {
        log.info("Issuer MINT to={} amount={} on deployment={}", toAddress, amount, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        if (dep.getChain() == Chain.SOLANA) {
            return mintOnSolana(dep, toAddress, amount, actorId, actorRole);
        }
        NativeTokenAdmin.Kind nativeKind = nativeKind(dep);
        if (nativeKind != null) {
            requireMintable(dep, requireAsset(dep), toAddress);
            String tx = nativeTokens.mint(nativeKind, dep.getId(), toAddress, amount);
            return recordAdmin(dep, dep.getAssetId(), tx, "mint",
                    Map.of("toAddress", toAddress, "amount", amount.toString()), actorId, actorRole);
        }
        AssetLookupPort.AssetInfo asset = requireEvmToken(dep);
        requireMintable(dep, asset, toAddress);
        Function fn = new Function("mint",
                Arrays.asList(new Address(toAddress), new Uint256(amount)),
                Collections.emptyList());
        return submitAdmin(dep, asset, fn, "mint", Map.of("toAddress", toAddress, "amount", amount.toString()),
                actorId, actorRole);
    }

    @Override
    public UUID mintToSubscriber(UUID deploymentId, String toAddress, BigInteger amount, UUID actorId,
                                 String actorRole) {
        log.info("Subscription MINT to={} amount={} on deployment={}", toAddress, amount, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        NativeTokenAdmin.Kind nativeKind = nativeKind(dep);
        if (nativeKind != null) {
            requireMintable(dep, requireAsset(dep), toAddress);
            NativeTokenAdmin.WhitelistedMint sent = nativeTokens.whitelistAndMint(nativeKind, dep.getId(), toAddress, amount);
            recordAdmin(dep, dep.getAssetId(), sent.whitelistTx(), "whitelist", Map.of("address", toAddress),
                    actorId, actorRole);
            return recordAdmin(dep, dep.getAssetId(), sent.mintTx(), "mint",
                    Map.of("toAddress", toAddress, "amount", amount.toString()), actorId, actorRole);
        }
        AssetLookupPort.AssetInfo asset = requireEvmToken(dep);
        if (asset.tokenStandard() != TokenStandard.ERC20) {
            throw new IllegalArgumentException(
                    "mintAndWhitelist exists on ERC-20 tokens only, not " + asset.tokenStandard());
        }
        requireMintable(dep, asset, toAddress);
        Function fn = new Function("mintAndWhitelist",
                Arrays.asList(new Address(toAddress), new Uint256(amount)),
                Collections.emptyList());
        return submitAdmin(dep, asset, fn, "mintAndWhitelist",
                Map.of("toAddress", toAddress, "amount", amount.toString()), actorId, actorRole);
    }

    /** The gates every mint passes: open register, no holder block, an eligible register holder as destination. */
    private void requireMintable(AssetDeployment dep, AssetLookupPort.AssetInfo asset, String toAddress) {
        RegisterFreeze.requireOpen(asset.status(), asset.id(), "mint");
        requireNotBlocked(toAddress);
        destinationGate.require(dep.getAssetId(), toAddress, "mint");
    }

    /** {@link SolanaTokenAdminService#mintToHolder} runs the register-freeze and Sperrvermerk gates. */
    private UUID mintOnSolana(AssetDeployment dep, String ownerWallet, BigInteger amount, UUID actorId,
                              String actorRole) {
        destinationGate.require(dep.getAssetId(), ownerWallet, "mint");
        String signature = solanaTokenAdminService.mintToHolder(dep.getId(), ownerWallet, amount);
        return recordAdmin(dep, dep.getAssetId(), signature, "solanaMint",
                Map.of("toAddress", ownerWallet, "amount", amount.toString()), actorId, actorRole);
    }

    public UUID regularBurn(UUID deploymentId, String fromAddress, BigInteger amount, UUID actorId, String actorRole) {
        log.info("Issuer BURN from={} amount={} on deployment={}", fromAddress, amount, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        AssetLookupPort.AssetInfo asset = requireEvmToken(dep);
        RegisterFreeze.requireOpen(asset.status(), asset.id(), "regularBurn");
        // EwpgERC20.burn(from, amount) burns from ANY address, so this is as much a §26
        // Einziehung as forceBurn and gets the same Sperrvermerk gate (T3-01).
        requireNotBlocked(fromAddress);
        Function fn = new Function("burn",
                Arrays.asList(new Address(fromAddress), new Uint256(amount)),
                Collections.emptyList());
        return submitAdmin(dep, asset, fn, "burn", Map.of("fromAddress", fromAddress, "amount", amount.toString()),
                actorId, actorRole);
    }

    // ── Supply cap — MiCAR Art. 46 ────────────────────────────────────────────

    public UUID setSupplyCap(UUID deploymentId, BigInteger newCap, UUID actorId, String actorRole) {
        log.info("ADMIN setSupplyCap={} on deployment={}", newCap, deploymentId);
        AssetDeployment dep = requireDeployment(deploymentId);
        AssetLookupPort.AssetInfo asset = requireEvmToken(dep);
        Function fn = new Function("setSupplyCap",
                Collections.singletonList(new Uint256(newCap)),
                Collections.emptyList());
        return submitAdmin(dep, asset, fn, "setSupplyCap", Map.of("newCap", newCap.toString()), actorId, actorRole);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * §16 eWpG Sperrvermerk — a wallet under an active legal block (court order, pledge,
     * insolvency, etc.) must not be whitelisted, minted to, or have tokens moved/burned/approved
     * on its behalf, regardless of KYC/screening status. Checked by wallet address only: at this
     * layer the caller does not always have the corresponding {@code LegalEntity} on hand, and a
     * block may itself be registered against only a wallet address (see {@link HolderBlockGate}).
     */
    private void requireNotBlocked(String walletAddress) {
        if (holderBlockGate.isBlocked(null, walletAddress)) {
            throw new de.makibytes.registerwerk.shared.ComplianceGateException(
                    "Wallet " + walletAddress + " is subject to an active §16 eWpG Sperrvermerk "
                    + "(legal block) — operation refused.");
        }
    }

    /** P4C-2: a forced operation needs a real legal basis (order / instruction), not a blank or a placeholder. */
    static void requireLegalBasis(String legalBasis) {
        if (legalBasis == null || legalBasis.trim().length() < 10) {
            throw new IllegalArgumentException(
                    "legalBasis is required for forced operations (at least 10 characters: order, authority, reference).");
        }
    }

    /** Travel Rule context shared by every admin value-moving path (6-26/6-27). */
    private static TravelRuleGate.TransferContext travelRuleContext(AssetDeployment dep,
            AssetLookupPort.AssetInfo asset, String from, String to, BigInteger amount) {
        return new TravelRuleGate.TransferContext(dep.getAssetId(), from, to,
                new java.math.BigDecimal(amount),
                de.makibytes.registerwerk.blockchain.api.EvmUtils.tokenSymbol(asset.name()), dep.getContractAddress());
    }

    private AssetDeployment requireDeployment(UUID deploymentId) {
        return deploymentRepository.findById(deploymentId)
                .orElseThrow(() -> new EntityNotFoundException("AssetDeployment", deploymentId));
    }

    private AssetLookupPort.AssetInfo requireEvmToken(AssetDeployment dep) {
        return requireEvmToken(dep, false);
    }

    private AssetLookupPort.AssetInfo requireAsset(AssetDeployment dep) {
        return assetLookupPort.findById(dep.getAssetId())
                .orElseThrow(() -> new EntityNotFoundException("Asset", dep.getAssetId()));
    }

    /** The native token (Cairo ERC-20 on Starknet, Soroban RWA on Stellar) of a deployment, else null. */
    private NativeTokenAdmin.Kind nativeKind(AssetDeployment dep) {
        return NativeTokenAdmin.kindOf(dep, requireAsset(dep).tokenStandard());
    }

    private AssetLookupPort.AssetInfo requireTokenForForcedTransfer(AssetDeployment dep) {
        AssetLookupPort.AssetInfo asset = requireAsset(dep);
        return NativeTokenAdmin.kindOf(dep, asset.tokenStandard()) != null ? asset : requireEvmToken(dep);
    }

    /**
     * @param addressFreezeOnly the caller only freezes/unfreezes one address, a control that the vault shares
     *        (ERC-4626/7540, via {@code EwpgCompliance}) and the confidential ERC-3643 expose on this port even
     *        though every other admin operation of those standards goes through their own services
     */
    private AssetLookupPort.AssetInfo requireEvmToken(AssetDeployment dep, boolean addressFreezeOnly) {
        AssetLookupPort.AssetInfo asset = assetLookupPort.findById(dep.getAssetId())
                .orElseThrow(() -> new de.makibytes.registerwerk.shared.EntityNotFoundException("Asset", dep.getAssetId()));
        TokenStandard standard = asset.tokenStandard();
        if (NativeTokenAdmin.kindOf(dep, standard) != null) {
            throw new UnsupportedOperationException("On " + dep.getChain() + " the register can whitelist, mint, "
                    + "freeze and unfreeze addresses and force a transfer; this operation is not available.");
        }
        if (addressFreezeOnly && (standard == TokenStandard.ERC4626 || standard == TokenStandard.ERC7540
                || standard == TokenStandard.CONF_ERC3643)) {
            requireDeployedContract(dep);
            return asset;
        }
        if (standard == TokenStandard.ERC3643 || standard == TokenStandard.CONF_ERC3643) {
            throw new IllegalArgumentException(
                    "ERC-3643 admin operations go through Erc3643LifecycleService (/erc3643 endpoints).");
        }
        if (standard == TokenStandard.CONF_ERC20) {
            throw new UnsupportedOperationException(
                    "Confidential ERC-20 admin controls require Zama fhEVM support (not yet implemented).");
        }
        if (standard == TokenStandard.SPL || standard == TokenStandard.SPL_2022) {
            throw new UnsupportedOperationException(
                    "SPL token admin controls go through SolanaTokenAdminService (implementation).");
        }
        if (standard == TokenStandard.SPL_2022_BOND || standard == TokenStandard.SPL_2022_CONFIDENTIAL) {
            throw new UnsupportedOperationException(
                    "Token-2022 extension-preset admin operations go through SolanaTokenAdminService (implementation).");
        }
        if (standard == TokenStandard.ERC3525 || standard == TokenStandard.STARKNET_ERC3525) {
            throw new IllegalArgumentException(
                    "ERC-3525 and Starknet SFT admin operations (slot pause, token freeze, forcedTransferValue) " +
                    "go through Erc3525AdminService (/api/v1/deployments/{id}/slots and /tokens endpoints).");
        }
        if (standard == TokenStandard.ERC4626 || standard == TokenStandard.ERC7540) {
            throw new IllegalArgumentException(
                    "ERC-4626/7540 vault admin operations (NAV strike, request fulfillment) " +
                    "go through Erc4626AdminService and Erc7540AdminService " +
                    "(/api/v1/deployments/{id}/nav-strike and /vault-requests endpoints).");
        }
        if (standard == TokenStandard.DAML_BOND_FIXED || standard == TokenStandard.DAML_BOND_FLOATING
                || standard == TokenStandard.DAML_BOND_ZERO) {
            throw new IllegalArgumentException(
                    "Registerwerk Daml bond lifecycle operations (coupon authorization, rate fixing, redemption, early call) " +
                    "go through CantonBondOperations (/api/v1/deployments/{id}/coupon-payment etc.).");
        }
        requireDeployedContract(dep);
        return asset;
    }

    private static void requireDeployedContract(AssetDeployment dep) {
        if (dep.getContractAddress() == null || dep.getContractAddress().startsWith("0x-PENDING")) {
            throw new IllegalStateException("Token contract is not yet deployed for deployment=" + dep.getId());
        }
    }

    /**
     * Submits the on-chain transaction and publishes a {@link TokenAdminActionEvent} to the
     * audit log — the single chokepoint every public method in this class funnels through,
     * so wiring the audit publish here covers the entire EVM admin/correction surface.
     */
    private UUID submitAdmin(AssetDeployment dep, AssetLookupPort.AssetInfo asset, Function fn, String methodName,
                              Map<String, Object> params, UUID actorId, String actorRole) {
        String txHash = durableTransactions.submit(
                requireChainConfigId(dep), WalletRole.TOKEN_AGENT, dep.getContractAddress(), fn, params);
        return recordAdmin(dep, asset.id(), txHash, methodName, params, actorId, actorRole);
    }

    /** Audit event and the {@code blockchain_transaction} row of one submitted admin transaction. */
    private UUID recordAdmin(AssetDeployment dep, UUID assetId, String txHash, String methodName,
                             Map<String, Object> params, UUID actorId, String actorRole) {
        Map<String, Object> auditParams = params;
        String caseReference = RequestEvidence.caseReference();
        if (caseReference != null) {
            auditParams = new java.util.LinkedHashMap<>(params);
            auditParams.put("caseReference", caseReference);
        }
        // P4C-4: the validated second approver of this request lands in the audit payload
        // (AuditEvent.from) and, via BlockchainTransactionService.record, on blockchain_transaction.
        eventPublisher.publishEvent(new TokenAdminActionEvent(dep.getId(), methodName, actorId, actorRole,
                auditParams, RequestEvidence.approverId(), RequestEvidence.requestId()));

        return txService.record(txHash, methodName, dep.getId(), assetId,
                dep.getChain().name(), dep.getNetwork().name(), dep.getContractAddress(), params);
    }

    private UUID requireChainConfigId(AssetDeployment deployment) {
        if (deployment.getChainConfigId() == null) {
            throw new IllegalStateException(
                    "Confirmed EVM deployment is missing chainConfigId: " + deployment.getId());
        }
        return deployment.getChainConfigId();
    }

    private static String forcedTransferMethodName(TokenStandard standard) {
        return switch (standard) {
            case ERC20, ERC721 -> "forcedTransfer";
            // ERC1155 is rejected earlier in forcedTransfer() — it must go through
            // forcedTransferSingle so the caller-supplied token id is honored instead
            // of silently defaulting to id 0.
            default -> throw new UnsupportedOperationException(
                    "Forced transfer method mapping is not defined for token standard: " + standard);
        };
    }

    private static String forcedApproveMethodName(TokenStandard standard) {
        return switch (standard) {
            case ERC20, ERC721, ERC1155 -> "forcedApprove";
            default -> throw new UnsupportedOperationException(
                    "Forced approve method mapping is not defined for token standard: " + standard);
        };
    }
}
