package de.makibytes.registerwerk.chain.web;

import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapabilities;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapability;
import de.makibytes.registerwerk.chain.web.dto.CryptoStatusResponse;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverride;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverrides;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The state of the emergency switch for the banner of both portals. Any signed-in user may read it: that an algorithm
 * is distrusted is something every user of the register should see. Which chains the operator can no longer sign on is
 * operational detail, so that list is only filled for staff roles.
 */
@RestController
@RequestMapping("/api/v1/crypto")
class CryptoStatusController {

    private static final Set<String> STAFF = Set.of("ROLE_REGISTRY_ADMIN", "ROLE_COMPLIANCE_OFFICER", "ROLE_AUDIT",
            "ROLE_RELATIONSHIP_MANAGER", "ROLE_SUPPORT_AGENT");

    private final CryptoPolicy policy;
    private final AlgorithmOverrides overrides;
    private final ChainCryptoCapabilities capabilities;
    private final ChainConfigRepository chains;

    CryptoStatusController(CryptoPolicy policy, AlgorithmOverrides overrides, ChainCryptoCapabilities capabilities,
                           ChainConfigRepository chains) {
        this.policy = policy;
        this.overrides = overrides;
        this.capabilities = capabilities;
        this.chains = chains;
    }

    @GetMapping("/status")
    public CryptoStatusResponse status(Authentication auth) {
        List<String> broken = new ArrayList<>();
        List<String> deprecated = new ArrayList<>();
        policy.overriddenStates().forEach((algorithm, state) -> {
            if (state == AlgorithmState.BROKEN) {
                broken.add(algorithm.id());
            } else if (state == AlgorithmState.DEPRECATED) {
                deprecated.add(algorithm.id());
            }
        });
        broken.sort(String::compareTo);
        deprecated.sort(String::compareTo);

        boolean staff = auth != null && auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority).anyMatch(STAFF::contains);
        List<AlgorithmOverride> open = overrides.open();
        List<CryptoStatusResponse.Window> windows = open.stream()
                .filter(o -> staff)
                .map(o -> new CryptoStatusResponse.Window(o.getAlgorithm(), o.getReason(), o.getExpiresAt()))
                .toList();

        List<CryptoStatusResponse.BlockedChain> blocked = new ArrayList<>();
        if (staff && !broken.isEmpty()) {
            Set<String> openAlgorithms = open.stream().map(AlgorithmOverride::getAlgorithm).collect(Collectors.toSet());
            Map<UUID, ChainConfig> byId = chains.findAll().stream()
                    .collect(Collectors.toMap(ChainConfig::getId, Function.identity()));
            for (ChainCryptoCapability capability : capabilities.list()) {
                ChainConfig chain = byId.get(capability.getChainConfigId());
                if (chain == null || capability.getStatus() != ChainCryptoCapability.Status.ACTIVE
                        || chain.getChainType() == ChainConfig.ChainType.CANTON
                        || !broken.contains(capability.getScheme())
                        || AlgorithmId.byId(capability.getScheme()).isEmpty()
                        || !capabilities.implemented(chain.getChainType(), capability.getAccountModel(),
                                AlgorithmId.parse(capability.getScheme()))) {
                    continue;
                }
                blocked.add(new CryptoStatusResponse.BlockedChain(chain.getIdentifier(), chain.getDisplayName(),
                        capability.getAccountModel(), capability.getScheme(),
                        openAlgorithms.contains(capability.getScheme())));
            }
            blocked.sort(java.util.Comparator.comparing(CryptoStatusResponse.BlockedChain::chainDisplayName));
        }
        return new CryptoStatusResponse(broken.isEmpty() ? "OK" : "BROKEN", broken, deprecated, windows, blocked);
    }
}
