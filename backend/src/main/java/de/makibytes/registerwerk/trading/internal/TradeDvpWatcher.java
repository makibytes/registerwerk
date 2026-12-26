package de.makibytes.registerwerk.trading.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Reads every trade that can still change on chain and applies what is final. Not transactional itself: the chain
 * is read outside a transaction and each trade is applied in its own, so one unreadable trade holds up no other.
 */
@Component
class TradeDvpWatcher {

    private static final Logger log = LoggerFactory.getLogger(TradeDvpWatcher.class);

    private final TradeDvpRepository dvpRepository;
    private final DvpChain chain;
    private final TradeDvpService service;
    private final TradingProperties properties;

    TradeDvpWatcher(TradeDvpRepository dvpRepository, DvpChain chain, TradeDvpService service,
                    TradingProperties properties) {
        this.dvpRepository = dvpRepository;
        this.chain = chain;
        this.service = service;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${registerwerk.trading.dvp-poll-ms:10000}")
    @SchedulerLock(name = "tradeDvpWatch", lockAtMostFor = "PT10M")
    public void watch() {
        if (!properties.isEnabled()) {
            return;
        }
        for (UUID executionId : dvpRepository.findOpenExecutionIds()) {
            try {
                dvpRepository.findById(executionId)
                        .flatMap(chain::confirmed)
                        .ifPresent(onChain -> service.apply(executionId, onChain));
            } catch (RuntimeException e) {
                log.warn("Trade {} could not be brought up to date from the chain: {}", executionId, e.toString());
            }
        }
    }
}
