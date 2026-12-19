package de.makibytes.registerwerk.chain.internal;

import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapabilities;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapability;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapability.Status;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapabilityRepository;
import de.makibytes.registerwerk.chain.events.ChainCapabilityChangedEvent;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@Transactional
class ChainCryptoCapabilityService implements ChainCryptoCapabilities {

    private static final Pattern CLASS_HASH = Pattern.compile("0x[0-9a-fA-F]{1,64}");

    private final ChainCryptoCapabilityRepository repository;
    private final ChainConfigRepository chains;
    private final ApplicationEventPublisher events;
    private final String starknetAccountClassHash;

    ChainCryptoCapabilityService(ChainCryptoCapabilityRepository repository, ChainConfigRepository chains,
                                 ApplicationEventPublisher events,
                                 @Value("${registerwerk.chains.starknet.account-class-hash:}")
                                 String starknetAccountClassHash) {
        this.repository = repository;
        this.chains = chains;
        this.events = events;
        this.starknetAccountClassHash = starknetAccountClassHash == null ? "" : starknetAccountClassHash.strip();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ChainCryptoCapability> list() {
        return repository.findAllByOrderByChainConfigIdAscAccountModelAscSchemeAsc();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ChainCryptoCapability> forChain(UUID chainConfigId) {
        return repository.findByChainConfigIdOrderByAccountModelAscSchemeAsc(chainConfigId);
    }

    @Override
    public void ensureDefaults(ChainConfig chain) {
        for (ChainCapabilityDefaults.Default each : ChainCapabilityDefaults.forType(chain.getChainType())) {
            if (repository.findByChainConfigIdAndAccountModelAndScheme(chain.getId(), each.accountModel(),
                    each.scheme().id()).isPresent()) {
                continue;
            }
            // The class hash the deployment already configures becomes the starting value of the Starknet account.
            String classHash = chain.getChainType() == ChainConfig.ChainType.STARKNET && each.implemented()
                    && !starknetAccountClassHash.isEmpty() ? starknetAccountClassHash : null;
            repository.save(new ChainCryptoCapability(chain.getId(), each.accountModel(), each.scheme().id(),
                    each.status(), classHash, each.note()));
        }
    }

    @Override
    public void requireActive(UUID chainConfigId, String accountModel, AlgorithmId scheme) {
        Optional<ChainCryptoCapability> found = repository.findByChainConfigIdAndAccountModelAndScheme(
                chainConfigId, accountModel, scheme.id());
        ChainConfig chain = chains.findById(chainConfigId)
                .orElseThrow(() -> new EntityNotFoundException("ChainConfig", chainConfigId));
        if (found.isEmpty()) {
            // A chain created before the registry existed, or by code that does not go through the service.
            ensureDefaults(chain);
            found = repository.findByChainConfigIdAndAccountModelAndScheme(chainConfigId, accountModel, scheme.id());
        }
        Status status = found.map(ChainCryptoCapability::getStatus).orElse(null);
        if (status != Status.ACTIVE) {
            throw new InvalidStateTransitionException("Chain '" + chain.getIdentifier() + "' has no ACTIVE capability for "
                    + accountModel + " with " + scheme.id() + (status == null ? " (it is not in the capability registry)"
                    : " (it is " + status + ")") + ". An administrator can change that under Chain crypto.");
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> accountClassHash(UUID chainConfigId, String accountModel) {
        return repository.findByChainConfigIdOrderByAccountModelAscSchemeAsc(chainConfigId).stream()
                .filter(c -> c.getAccountModel().equals(accountModel) && c.getStatus() == Status.ACTIVE)
                .map(ChainCryptoCapability::getAccountClassHash)
                .filter(h -> h != null && !h.isBlank())
                .findFirst();
    }

    @Override
    public boolean implemented(ChainConfig.ChainType chainType, String accountModel, AlgorithmId scheme) {
        return ChainCapabilityDefaults.implemented(chainType, accountModel, scheme);
    }

    @Override
    public ChainCryptoCapability update(UUID id, Status status, String accountClassHash, String note, UUID actorId,
                                        String actorRole) {
        ChainCryptoCapability capability = repository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("ChainCryptoCapability", id));
        ChainConfig chain = chains.findById(capability.getChainConfigId())
                .orElseThrow(() -> new EntityNotFoundException("ChainConfig", capability.getChainConfigId()));
        AlgorithmId scheme = AlgorithmId.parse(capability.getScheme());
        if (status == Status.ACTIVE
                && !ChainCapabilityDefaults.implemented(chain.getChainType(), capability.getAccountModel(), scheme)) {
            throw new InvalidStateTransitionException("Registerwerk has no adapter for " + capability.getAccountModel()
                    + " with " + scheme.id() + " on " + chain.getChainType() + " chains, so it cannot be ACTIVE: use "
                    + "PLANNED or POSSIBLE to record that it is coming");
        }
        String hash = accountClassHash == null || accountClassHash.isBlank() ? null : accountClassHash.strip();
        if (hash != null) {
            if (!"STARKNET_ACCOUNT".equals(capability.getAccountModel())) {
                throw new IllegalArgumentException("Only a Starknet account has a class hash");
            }
            if (!CLASS_HASH.matcher(hash).matches()) {
                throw new IllegalArgumentException("accountClassHash must be a 0x-prefixed hex felt (up to 64 digits)");
            }
        }
        String cleanNote = note == null || note.isBlank() ? null : note.strip();
        Status from = capability.getStatus();
        boolean hashChanged = !Objects.equals(capability.getAccountClassHash(), hash);
        capability.update(status, hash, cleanNote, actorId);
        ChainCryptoCapability saved = repository.save(capability);
        events.publishEvent(new ChainCapabilityChangedEvent(saved.getId(), chain.getId(), chain.getIdentifier(),
                saved.getAccountModel(), saved.getScheme(), from.name(), status.name(), hashChanged, actorId,
                actorRole));
        return saved;
    }
}
