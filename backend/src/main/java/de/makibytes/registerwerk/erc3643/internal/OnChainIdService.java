package de.makibytes.registerwerk.erc3643.internal;

import de.makibytes.registerwerk.wallet.api.WalletRole;
import de.makibytes.registerwerk.erc3643.events.OnchainIdentityDeployedEvent;
import org.springframework.context.ApplicationEventPublisher;
import de.makibytes.registerwerk.blockchain.api.BlockchainTransactionService;
import de.makibytes.registerwerk.blockchain.api.DurableEvmTransactionGateway;
import de.makibytes.registerwerk.blockchain.api.EvmContractService;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.blockchain.api.ContractAddressConfig;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.erc3643.api.OnchainClaim;
import de.makibytes.registerwerk.erc3643.api.OnchainIdentity;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.erc3643.api.OnchainClaimRepository;
import de.makibytes.registerwerk.erc3643.api.OnchainIdentityRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.DynamicArray;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Utf8String;
import org.web3j.abi.datatypes.generated.Bytes32;
import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import de.makibytes.registerwerk.wallet.api.EvmSigner;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Manages ONCHAINID identity contracts for legal entities.
 *
 * <p>Each legal entity may have one ONCHAINID proxy deployed per chain.
 * The identity contract is the ERC-734/735-compatible contract that holds
 * KYC/AML claims issued by trusted issuers.
 */
@Service
@Transactional
public class OnChainIdService {

    private static final Logger log = LoggerFactory.getLogger(OnChainIdService.class);

    private final OnchainIdentityRepository identityRepository;
    private final OnchainClaimRepository claimRepository;
    private final ChainConfigRepository chainConfigRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final EvmContractService evmContractService;
    private final DurableEvmTransactionGateway evmTransactions;
    private final ContractAddressConfig contractAddressConfig;
    private final BlockchainTransactionService blockchainTransactionService;

    public OnChainIdService(
            OnchainIdentityRepository identityRepository,
            OnchainClaimRepository claimRepository,
            ChainConfigRepository chainConfigRepository,
            ApplicationEventPublisher eventPublisher,
            EvmContractService evmContractService,
            DurableEvmTransactionGateway evmTransactions,
            ContractAddressConfig contractAddressConfig,
            BlockchainTransactionService blockchainTransactionService) {
        this.identityRepository = identityRepository;
        this.claimRepository = claimRepository;
        this.chainConfigRepository = chainConfigRepository;
        this.eventPublisher = eventPublisher;
        this.evmContractService = evmContractService;
        this.evmTransactions = evmTransactions;
        this.contractAddressConfig = contractAddressConfig;
        this.blockchainTransactionService = blockchainTransactionService;
    }

    /**
     * Returns the existing ONCHAINID identity for a legal entity on a chain, or creates a new one.
     *
     * <p>If no identity record exists for the (legalEntityId, chainConfigId) pair, this method submits
     * {@code IdFactory.createIdentityWithManagementKeys} and persists a placeholder record. The placeholder's
     * {@code identityAddress} is replaced by {@link OnchainIdentityReceiptListener} from the factory's
     * {@code WalletLinked} event once the transaction is final.
     *
     * <p>The pinned ONCHAINID factory has no "deploy a proxy for this key" call: it creates an identity for a
     * <em>wallet</em> and refuses a second identity for the same wallet. The identity of a legal entity is managed
     * by the registry signer (its only MANAGEMENT key, so it can issue and revoke claims), and is linked to
     * {@link #anchorWallet(UUID)}, an address derived from the entity id that nobody holds a key for. The factory
     * is {@code onlyOwner}: the chain's registry signer must own it (see the ONCHAINID section of the ERC-3643
     * documentation).
     *
     * @param legalEntityId ID of the legal entity
     * @param chainConfigId ID of the chain configuration
     * @param actorId       ID of the user triggering identity creation (for audit); may be
     *                      {@code null} for system-initiated calls
     * @param actorRole     role of the triggering user (for audit)
     * @return the existing or newly created {@link OnchainIdentity}
     */
    public OnchainIdentity getOrCreate(UUID legalEntityId, UUID chainConfigId, UUID actorId, String actorRole) {
        Optional<OnchainIdentity> existing =
            identityRepository.findByLegalEntityIdAndChainConfigId(legalEntityId, chainConfigId);

        if (existing.isPresent()) {
            log.debug(
                "Found existing ONCHAINID identity for entity={} on chain={}",
                legalEntityId, chainConfigId);
            return existing.get();
        }

        log.info(
            "No ONCHAINID identity found for entity={} on chain={}. Deploying new proxy.",
            legalEntityId, chainConfigId);

        ChainConfig chainConfig = chainConfigRepository.findById(chainConfigId)
                .orElseThrow(() -> new EntityNotFoundException("ChainConfig", chainConfigId));

        String identityAddress = "0x-PENDING-ONCHAINID-" + UUID.randomUUID();
        String deployTxHash = null;

        // Outside the try: a chain without a factory is the operator's configuration to complete, not a failed
        // submission, and must reach them with its message.
        String idFactoryAddress = contractAddressConfig.requireIdFactory(chainConfig);

        try {
            EvmSigner signer = evmContractService.signer(chainConfigId, WalletRole.CLAIM_ISSUER);

            // IdFactory.createIdentityWithManagementKeys(address _wallet, string _salt, bytes32[] _managementKeys)
            // The registry signer is the identity's only management key; the salt makes the call idempotent per
            // entity (the factory refuses a salt twice).
            Function fn = new Function(
                    "createIdentityWithManagementKeys",
                    List.of(new Address(anchorWallet(legalEntityId)),
                            new Utf8String(salt(legalEntityId)),
                            new DynamicArray<>(Bytes32.class, new Bytes32(managementKey(signer.address())))),
                    List.of(new TypeReference<Address>() {})
            );
            Map<String, Object> params = Map.of(
                    "legalEntityId", legalEntityId.toString(),
                    "chainConfigId", chainConfigId.toString(),
                    "identityPlaceholder", identityAddress);
            deployTxHash = evmTransactions.submit(chainConfigId, WalletRole.CLAIM_ISSUER, idFactoryAddress, fn, params);
            blockchainTransactionService.record(
                    deployTxHash,
                    fn.getName(),
                    null,
                    null,
                    parseChain(chainConfig.getIdentifier()),
                    chainConfig.getNetworkType().name(),
                    idFactoryAddress,
                    params
            );
        } catch (Exception e) {
            throw new RuntimeException("createIdentityWithManagementKeys submission failed for entity=" + legalEntityId
                    + " on chain=" + chainConfigId + ": " + e.getMessage(), e);
        }

        OnchainIdentity identity = new OnchainIdentity();
        identity.setLegalEntityId(legalEntityId);
        identity.setChainConfigId(chainConfigId);
        identity.setIdentityAddress(identityAddress);
        identity.setDeployedAt(Instant.now());
        identity.setDeployedByTx(deployTxHash);

        OnchainIdentity saved = identityRepository.save(identity);

        eventPublisher.publishEvent(new OnchainIdentityDeployedEvent(saved.getId(), actorId, actorRole, java.util.Map.of()));

        return saved;
    }

    /** Salt of the entity's identity: unique per entity, so a retry cannot create a second identity. */
    static String salt(UUID legalEntityId) {
        return "rw-" + legalEntityId;
    }

    /**
     * The wallet the factory links the entity's identity to: the last 20 bytes of
     * {@code keccak256("registerwerk.onchainid.anchor:" + legalEntityId)}. It is unique per entity, controlled by
     * nobody, and never signs; the identity is managed through its management key instead.
     */
    static String anchorWallet(UUID legalEntityId) {
        byte[] hash = Hash.sha3(("registerwerk.onchainid.anchor:" + legalEntityId).getBytes(StandardCharsets.UTF_8));
        return Numeric.toHexString(Arrays.copyOfRange(hash, 12, 32));
    }

    /** ERC-734 key id of an address: {@code keccak256(abi.encode(address))}. */
    static byte[] managementKey(String address) {
        byte[] padded = Numeric.hexStringToByteArray(Numeric.toHexStringWithPrefixZeroPadded(
                Numeric.toBigInt(address), 64));
        return Hash.sha3(padded);
    }

    private String parseChain(String identifier) {
        int splitIndex = identifier.lastIndexOf('_');
        return splitIndex > 0 ? identifier.substring(0, splitIndex) : identifier;
    }

    /**
     * Finds an ONCHAINID identity by its primary key.
     */
    @Transactional(readOnly = true)
    public Optional<OnchainIdentity> findIdentityById(UUID identityId) {
        return identityRepository.findById(identityId);
    }

    /**
     * Finds an ONCHAINID identity for a legal entity on a specific chain, if one exists.
     *
     * @param legalEntityId ID of the legal entity
     * @param chainConfigId ID of the chain configuration
     * @return the identity record, or empty if none exists
     */
    @Transactional(readOnly = true)
    public Optional<OnchainIdentity> findIdentity(UUID legalEntityId, UUID chainConfigId) {
        return identityRepository.findByLegalEntityIdAndChainConfigId(legalEntityId, chainConfigId);
    }

    /**
     * Returns all ONCHAINID identities deployed for a legal entity across all chains.
     *
     * @param legalEntityId ID of the legal entity
     * @return list of identity records (may be empty)
     */
    @Transactional(readOnly = true)
    public List<OnchainIdentity> getIdentities(UUID legalEntityId) {
        return identityRepository.findByLegalEntityId(legalEntityId);
    }

    /**
     * Checks whether a legal entity holds all required and non-expired claims on a chain.
     *
     * <p>Returns {@code true} only if:
     * <ol>
     *   <li>An ONCHAINID identity exists for the entity on the chain</li>
     *   <li>Every topic in {@code requiredTopics} has at least one non-revoked, non-expired claim</li>
     * </ol>
     *
     * <p>{@code requiredTopics} is suite-scoped (see {@code IdentityRegistryService.isVerified},
     * which sources it from {@code Erc3643ClaimTopicRepository}), so a revoked AML/Accreditation
     * claim affects the result, not just KYC. An empty {@code requiredTopics} list vacuously
     * returns {@code true} for an existing identity, mirroring on-chain {@code IIdentityRegistry
     * .isVerified()}'s own behavior when a suite's {@code ClaimTopicsRegistry} is empty.
     *
     * @param legalEntityId  ID of the legal entity
     * @param chainConfigId  ID of the chain configuration
     * @param requiredTopics claim topics that must each have a valid claim
     * @return {@code true} if the entity is verified for token transfers
     */
    @Transactional(readOnly = true)
    public boolean isVerified(UUID legalEntityId, UUID chainConfigId, java.util.List<Long> requiredTopics) {
        Optional<OnchainIdentity> identity =
            identityRepository.findByLegalEntityIdAndChainConfigId(legalEntityId, chainConfigId);

        if (identity.isEmpty()) {
            log.debug(
                "isVerified=false: no ONCHAINID identity for entity={} on chain={}",
                legalEntityId, chainConfigId);
            return false;
        }

        java.util.List<OnchainClaim> claims =
                claimRepository.findByOnchainIdentityId(identity.get().getId());
        java.time.Instant now = java.time.Instant.now();
        boolean verified = requiredTopics.stream().allMatch(topic -> claims.stream().anyMatch(c ->
                c.getTopic() == topic
                && c.getRevokedAt() == null
                && (c.getExpiresAt() == null || c.getExpiresAt().isAfter(now))));
        log.debug("isVerified: entity={} chain={} requiredTopics={} verified={}",
                legalEntityId, chainConfigId, requiredTopics, verified);
        return verified;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

}
