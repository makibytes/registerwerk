package de.makibytes.registerwerk.chain.web;

import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapabilities;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapability;
import de.makibytes.registerwerk.chain.web.dto.ChainCapabilityResponse;
import de.makibytes.registerwerk.chain.web.dto.ChainCapabilityUpdateRequest;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverrides;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.shared.SecurityUtils;
import de.makibytes.registerwerk.stepup.api.RequiresStepUp;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The chain crypto capability registry: which account models and signature schemes each chain can use, with what the
 * crypto policy currently says about the scheme. Editing a capability needs step-up.
 */
@RestController
@RequestMapping("/api/v1/admin/chain-capabilities")
class ChainCapabilityController {

    private final ChainCryptoCapabilities capabilities;
    private final ChainConfigRepository chains;
    private final CryptoPolicy policy;
    private final AlgorithmOverrides overrides;

    ChainCapabilityController(ChainCryptoCapabilities capabilities, ChainConfigRepository chains, CryptoPolicy policy,
                              AlgorithmOverrides overrides) {
        this.capabilities = capabilities;
        this.chains = chains;
        this.policy = policy;
        this.overrides = overrides;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('REGISTRY_ADMIN', 'COMPLIANCE_OFFICER', 'AUDIT')")
    public List<ChainCapabilityResponse> list() {
        Map<UUID, ChainConfig> byId = chains.findAll().stream()
                .collect(Collectors.toMap(ChainConfig::getId, Function.identity()));
        return capabilities.list().stream()
                .filter(c -> byId.containsKey(c.getChainConfigId()))
                .map(c -> respond(c, byId.get(c.getChainConfigId())))
                .sorted(java.util.Comparator.comparing(ChainCapabilityResponse::chainDisplayName)
                        .thenComparing(ChainCapabilityResponse::accountModel)
                        .thenComparing(ChainCapabilityResponse::scheme))
                .toList();
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('REGISTRY_ADMIN')")
    @RequiresStepUp(reason = "CHAIN_CAPABILITY_UPDATE")
    public ChainCapabilityResponse update(@PathVariable UUID id, @RequestBody @Valid ChainCapabilityUpdateRequest request,
                                          Authentication auth) {
        ChainCryptoCapability saved = capabilities.update(id, request.status(), request.accountClassHash(),
                request.note(), SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"));
        ChainConfig chain = chains.findById(saved.getChainConfigId()).orElseThrow();
        return respond(saved, chain);
    }

    private ChainCapabilityResponse respond(ChainCryptoCapability capability, ChainConfig chain) {
        AlgorithmId algorithm = AlgorithmId.byId(capability.getScheme()).orElse(null);
        AlgorithmState state = algorithm == null ? null : policy.state(algorithm);
        boolean implemented = algorithm != null
                && capabilities.implemented(chain.getChainType(), capability.getAccountModel(), algorithm);
        boolean windowOpen = algorithm != null && state == AlgorithmState.BROKEN && overrides.openFor(algorithm).isPresent();
        return ChainCapabilityResponse.of(capability, chain, state, implemented, windowOpen);
    }
}
