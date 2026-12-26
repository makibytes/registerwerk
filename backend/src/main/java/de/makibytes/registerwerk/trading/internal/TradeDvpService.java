package de.makibytes.registerwerk.trading.internal;

import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.finality.api.FinalityDecision;
import de.makibytes.registerwerk.finality.api.FinalityGate;
import de.makibytes.registerwerk.finality.api.FinalityLevel;
import de.makibytes.registerwerk.finality.api.GatedOperation;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import de.makibytes.registerwerk.trading.api.SettlementStatus;
import de.makibytes.registerwerk.trading.api.TradeExecution;
import de.makibytes.registerwerk.trading.api.TradeExecutionRepository;
import de.makibytes.registerwerk.trading.events.TradeDvpMismatchEvent;
import de.makibytes.registerwerk.trading.events.TradeDvpPaymentLockedEvent;
import de.makibytes.registerwerk.trading.events.TradeDvpReturnedEvent;
import de.makibytes.registerwerk.trading.events.TradeDvpSettledEvent;
import de.makibytes.registerwerk.trading.web.dto.TradeDvpResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigInteger;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The register's side of a trade that settles delivery versus payment. The chain is the only source: nothing a
 * browser sends moves such a trade on. Register balances are not touched here either - the holder sync takes them
 * from the chain, so moving them as well would count the units twice.
 */
@Service
public class TradeDvpService {

    private static final Logger log = LoggerFactory.getLogger(TradeDvpService.class);

    static final String MISMATCH_LOCKED = "The amounts or wallets paid in on chain are not the agreed ones. "
            + "The seller must not deliver; the buyer can take the payment back after the deadline.";
    static final String MISMATCH_SETTLED = "The trade settled on chain on different terms than agreed.";

    private final TradeDvpRepository dvpRepository;
    private final TradeExecutionRepository executionRepository;
    private final AssetRepository assetRepository;
    private final TradeTransitions transitions;
    private final FinalityGate finalityGate;
    private final TradingProperties properties;
    private final ApplicationEventPublisher eventPublisher;
    private final DvpChain chain;
    private final ChainConfigRepository chains;

    TradeDvpService(TradeDvpRepository dvpRepository, TradeExecutionRepository executionRepository,
                    AssetRepository assetRepository, TradeTransitions transitions, FinalityGate finalityGate,
                    TradingProperties properties, ApplicationEventPublisher eventPublisher, DvpChain chain,
                    ChainConfigRepository chains) {
        this.dvpRepository = dvpRepository;
        this.executionRepository = executionRepository;
        this.assetRepository = assetRepository;
        this.transitions = transitions;
        this.finalityGate = finalityGate;
        this.properties = properties;
        this.eventPublisher = eventPublisher;
        this.chain = chain;
        this.chains = chains;
    }

    /** Writes down what the two parties agreed, in the units the chain counts in. */
    @Transactional(propagation = Propagation.MANDATORY)
    void open(TradeExecution execution, TradeDvpPlanner.Venue venue, String sellerWallet) {
        BigInteger assetAmount = execution.getExecutedQuantity().toBigIntegerExact();
        BigInteger paymentAmount = execution.getTotalPrice().movePointRight(venue.paymentDecimals())
                .toBigIntegerExact();
        // The contract measures the deadline by the chain's clock. A chain that runs ahead (a test chain that was
        // moved forward) would otherwise refuse the payment as already late.
        Instant now = Instant.now();
        Instant start = chain.blockTime(venue.chainConfigId()).filter(now::isBefore).orElse(now);
        dvpRepository.save(new TradeDvp(execution.getId(), venue, sellerWallet, execution.getWalletAddress(),
                assetAmount, paymentAmount, start.plus(properties.getDvpExpiry())));
    }

    /**
     * What a party needs to sign its side of the trade, with what the chain shows right now. Reads the chain, so it
     * deliberately runs outside a transaction.
     *
     * @param refusal why the compliance gates do not allow the signature that is due; null if they do
     */
    public TradeDvpResponse describe(TradeExecution execution, UUID viewerEntityId, String refusal) {
        TradeDvp terms = dvpRepository.findById(execution.getId())
                .orElseThrow(() -> new EntityNotFoundException("TradeDvp", execution.getId()));
        Optional<DvpChain.Trade> now = chain.latest(terms);
        // The next block carries at least the present time, and a test chain may be ahead of it.
        Instant chainTime = now.map(DvpChain.Trade::blockTime).filter(Instant.now()::isBefore).orElse(Instant.now());
        return new TradeDvpResponse(
                execution.getId(),
                viewerEntityId.equals(execution.getBuyerEntityId()) ? "BUY" : "SELL",
                terms.getChainId(),
                chains.findById(terms.getChainConfigId()).map(ChainConfig::getDisplayName).orElse(null),
                terms.getSettlementContract(),
                terms.getClientRef(),
                terms.getTradeId(),
                terms.getSellerWallet(),
                terms.getBuyerWallet(),
                terms.getAssetToken(),
                terms.getAssetAmount().toString(),
                terms.getPaymentToken(),
                terms.getPaymentAmount().toString(),
                terms.getPaymentDecimals(),
                execution.getCurrency(),
                terms.getExpiresAt(),
                terms.getTermsHash(),
                now.map(trade -> trade.state().name()).orElse(null),
                !chainTime.isBefore(terms.getExpiresAt()),
                terms.getProblem(),
                refusal);
    }

    /**
     * Refuses a register-side cancellation once money is in the contract: the chain, not the register, then decides
     * what happens to it.
     */
    void requireNothingPaidIn(UUID executionId) {
        DvpChain.Trade now = dvpRepository.findById(executionId).flatMap(chain::latest)
                .orElseThrow(() -> new InvalidStateTransitionException(
                        "The chain cannot be read right now, so the trade cannot be cancelled. Try again shortly."));
        if (now.state() != DvpChain.State.NONE) {
            throw new InvalidStateTransitionException("The payment is already locked on chain. Ask the seller to "
                    + "return it, or take it back after the deadline.");
        }
    }

    /** Applies what the chain shows for a trade at its newest final block. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void apply(UUID executionId, DvpChain.Trade onChain) {
        TradeExecution execution = executionRepository.findByIdForUpdate(executionId).orElse(null);
        TradeDvp terms = dvpRepository.findById(executionId).orElse(null);
        if (execution == null || terms == null || terms.isChainClosed()) {
            return;
        }
        if (blocked(execution)) {
            return;   // asked again at the next run
        }
        if (onChain.state() == DvpChain.State.NONE) {
            expireIfNeverPaidIn(execution, terms, onChain);
            return;
        }
        boolean agreed = terms.getTermsHash().equalsIgnoreCase(onChain.termsHash());
        switch (onChain.state()) {
            case LOCKED -> locked(execution, terms, agreed);
            case SETTLED -> settled(execution, terms, agreed);
            case CANCELLED -> returned(execution, terms);
            case NONE -> throw new IllegalStateException("handled above");
        }
    }

    private void expireIfNeverPaidIn(TradeExecution execution, TradeDvp terms, DvpChain.Trade onChain) {
        // The contract refuses to lock after the deadline, so a final block past it with no trade is the end.
        if (onChain.blockTime().isBefore(terms.getExpiresAt())) {
            return;
        }
        terms.close();
        if (execution.getSettlementStatus() == SettlementStatus.PENDING) {
            transitions.failNeverPaidIn(execution);
        }
    }

    private void locked(TradeExecution execution, TradeDvp terms, boolean agreed) {
        if (!agreed) {
            flag(terms, MISMATCH_LOCKED);
            return;
        }
        if (execution.getSettlementStatus() != SettlementStatus.PENDING) {
            return;
        }
        execution.setSettlementStatus(SettlementStatus.PAYMENT_LOCKED);
        execution.setPaymentDeclaredAt(Instant.now());
        execution.setPaymentReference(terms.getTradeId());
        executionRepository.save(execution);
        eventPublisher.publishEvent(new TradeDvpPaymentLockedEvent(execution.getId(), terms.getTradeId(),
                execution.getBuyerEntityId(), execution.getSellerEntityId()));
    }

    private void settled(TradeExecution execution, TradeDvp terms, boolean agreed) {
        terms.close();
        boolean reserving = SettlementStatus.RESERVING.contains(execution.getSettlementStatus());
        if (!agreed) {
            flag(terms, MISMATCH_SETTLED);
            if (reserving) {
                transitions.failAndRestore(execution, MISMATCH_SETTLED);
            }
            return;
        }
        if (!reserving) {
            // Cancelled or failed in the register, delivered on chain all the same: the chain is what happened.
            transitions.takeListingAvailability(execution);
        }
        execution.setSettlementStatus(SettlementStatus.SETTLED);
        execution.setSettledAt(Instant.now());
        execution.setPaymentReference(terms.getTradeId());
        execution.setFailureReason(null);
        executionRepository.save(execution);
        eventPublisher.publishEvent(new TradeDvpSettledEvent(execution.getId(), terms.getTradeId()));
    }

    private void returned(TradeExecution execution, TradeDvp terms) {
        terms.close();
        if (SettlementStatus.RESERVING.contains(execution.getSettlementStatus())) {
            transitions.cancelReturned(execution);
        }
        eventPublisher.publishEvent(new TradeDvpReturnedEvent(execution.getId(), terms.getTradeId()));
    }

    private void flag(TradeDvp terms, String problem) {
        if (problem.equals(terms.getProblem())) {
            return;
        }
        terms.setProblem(problem);
        eventPublisher.publishEvent(new TradeDvpMismatchEvent(terms.getExecutionId(), terms.getTradeId(), problem));
        log.warn("Trade {}: {}", terms.getExecutionId(), problem);
    }

    /** A quarantined chain or an unresolved compensation on the asset: the register does not follow it for now. */
    private boolean blocked(TradeExecution execution) {
        return assetRepository.findById(execution.getAssetId())
                .map(asset -> finalityGate.check(GatedOperation.TRADE_SETTLEMENT_CONFIRM, asset.getId(),
                        asset.getTokenStandard(), FinalityLevel.FINALIZED) instanceof FinalityDecision.Blocked)
                .orElse(false);
    }
}
