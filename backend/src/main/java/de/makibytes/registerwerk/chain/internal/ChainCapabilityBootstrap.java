package de.makibytes.registerwerk.chain.internal;

import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapabilities;
import de.makibytes.registerwerk.chain.events.ChainAddedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Gives every chain the capabilities its type is known to have, so a newly added default reaches existing chains. */
@Component
@Order(0)
class ChainCapabilityBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ChainCapabilityBootstrap.class);

    private final ChainConfigRepository chains;
    private final ChainCryptoCapabilities capabilities;

    ChainCapabilityBootstrap(ChainConfigRepository chains, ChainCryptoCapabilities capabilities) {
        this.chains = chains;
        this.capabilities = capabilities;
    }

    /** A chain added at run time gets its capabilities in the same transaction. */
    @EventListener
    void on(ChainAddedEvent event) {
        chains.findById(event.chainConfigId()).ifPresent(capabilities::ensureDefaults);
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        int before = capabilities.list().size();
        chains.findAll().forEach(capabilities::ensureDefaults);
        int added = capabilities.list().size() - before;
        if (added > 0) {
            log.info("Chain crypto capability registry: added {} default capabilities", added);
        }
    }
}
