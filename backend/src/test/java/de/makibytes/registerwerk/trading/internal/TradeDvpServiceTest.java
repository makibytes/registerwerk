package de.makibytes.registerwerk.trading.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.finality.api.FinalityDecision;
import de.makibytes.registerwerk.finality.api.FinalityGate;
import de.makibytes.registerwerk.finality.api.FinalityLevel;
import de.makibytes.registerwerk.finality.api.GatedOperation;
import de.makibytes.registerwerk.trading.api.ListingStatus;
import de.makibytes.registerwerk.trading.api.SettlementStatus;
import de.makibytes.registerwerk.trading.api.TradeExecution;
import de.makibytes.registerwerk.trading.api.TradeExecutionRepository;
import de.makibytes.registerwerk.trading.api.TradeListing;
import de.makibytes.registerwerk.trading.api.TradeListingRepository;
import de.makibytes.registerwerk.trading.events.TradeDvpMismatchEvent;
import de.makibytes.registerwerk.trading.events.TradeDvpPaymentLockedEvent;
import de.makibytes.registerwerk.trading.events.TradeDvpReturnedEvent;
import de.makibytes.registerwerk.trading.events.TradeDvpSettledEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Trades that settle on chain: the register follows what the chain shows")
class TradeDvpServiceTest {

    private static final String NO_TRADE = "0x" + "0".repeat(64);

    private final TradeDvpRepository dvpRepository = mock(TradeDvpRepository.class);
    private final TradeExecutionRepository executionRepository = mock(TradeExecutionRepository.class);
    private final TradeListingRepository listingRepository = mock(TradeListingRepository.class);
    private final AssetRepository assetRepository = mock(AssetRepository.class);
    private final FinalityGate finalityGate = mock(FinalityGate.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final TradingProperties properties = new TradingProperties();
    private final DvpChain chain = mock(DvpChain.class);

    private TradeDvpService service;
    private TradeExecution execution;
    private TradeDvp terms;
    private TradeListing listing;

    @BeforeEach
    void setUp() {
        service = new TradeDvpService(dvpRepository, executionRepository, assetRepository,
                new TradeTransitions(executionRepository, listingRepository, events, properties),
                finalityGate, properties, events, chain,
                mock(de.makibytes.registerwerk.chain.api.ChainConfigRepository.class));

        listing = new TradeListing();
        listing.setQuantityTotal(BigDecimal.valueOf(100));
        listing.setQuantityAvailable(BigDecimal.valueOf(50));
        listing.setStatus(ListingStatus.PARTIALLY_FILLED);
        when(listingRepository.findByIdForUpdate(any())).thenReturn(Optional.of(listing));

        UUID id = UUID.randomUUID();
        execution = new TradeExecution();
        ReflectionTestUtils.setField(execution, "id", id);
        execution.setListingId(UUID.randomUUID());
        execution.setAssetId(UUID.randomUUID());
        execution.setBuyerEntityId(UUID.randomUUID());
        execution.setSellerEntityId(UUID.randomUUID());
        execution.setExecutedQuantity(BigDecimal.valueOf(50));
        execution.setOnChainSettlement(true);
        execution.setSettlementStatus(SettlementStatus.PENDING);
        when(executionRepository.findByIdForUpdate(id)).thenReturn(Optional.of(execution));

        terms = new TradeDvp(id, new TradeDvpPlanner.Venue(UUID.randomUUID(), 11155111L,
                "0x5fbdb2315678afecb367f032d93f642f64180aa3", "0xe7f1725e7734ce288f8367e1bb143e90bb3f0512",
                "0x9fe46736679d2d9a65f0992f2272de9f3c7fa6e0", 6, "aueur"),
                "0x90f79bf6eb2c4f870365e785982e1f101e93b906", "0x70997970c51812dc3a010c7d01b50e0d17dc79c8",
                BigInteger.valueOf(50), BigInteger.valueOf(5_000_000_000L), Instant.now().plus(1, ChronoUnit.DAYS));
        when(dvpRepository.findById(id)).thenReturn(Optional.of(terms));

        Asset asset = mock(Asset.class);
        when(assetRepository.findById(execution.getAssetId())).thenReturn(Optional.of(asset));
        when(finalityGate.check(any(), any(), any(), any()))
                .thenReturn(new FinalityDecision.Allowed(FinalityLevel.FINALIZED));
    }

    private void chainShows(DvpChain.State state, String termsHash) {
        service.apply(execution.getId(), new DvpChain.Trade(state, termsHash, Instant.now()));
    }

    private List<Object> published() {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, org.mockito.Mockito.atLeast(0)).publishEvent(captor.capture());
        return captor.getAllValues();
    }

    @Test
    @DisplayName("the agreed payment locked: the seller can deliver, and the units stay reserved")
    void paymentLocked() {
        chainShows(DvpChain.State.LOCKED, terms.getTermsHash());

        assertThat(execution.getSettlementStatus()).isEqualTo(SettlementStatus.PAYMENT_LOCKED);
        assertThat(SettlementStatus.RESERVING).contains(execution.getSettlementStatus());
        assertThat(execution.getPaymentReference()).isEqualTo(terms.getTradeId());
        assertThat(published()).hasExactlyElementsOfTypes(TradeDvpPaymentLockedEvent.class);
        assertThat(listing.getQuantityAvailable()).isEqualByComparingTo("50");
    }

    @Test
    @DisplayName("other terms paid in than agreed: nothing moves on, and it is reported once")
    void otherTermsLocked() {
        chainShows(DvpChain.State.LOCKED, "0x" + "1".repeat(64));
        chainShows(DvpChain.State.LOCKED, "0x" + "1".repeat(64));

        assertThat(execution.getSettlementStatus()).isEqualTo(SettlementStatus.PENDING);
        assertThat(terms.getProblem()).isEqualTo(TradeDvpService.MISMATCH_LOCKED);
        assertThat(published()).hasExactlyElementsOfTypes(TradeDvpMismatchEvent.class);
    }

    @Test
    @DisplayName("settled on chain: the trade is settled and no register balance is written")
    void settled() {
        execution.setSettlementStatus(SettlementStatus.PAYMENT_LOCKED);

        chainShows(DvpChain.State.SETTLED, terms.getTermsHash());

        assertThat(execution.getSettlementStatus()).isEqualTo(SettlementStatus.SETTLED);
        assertThat(execution.getSettledAt()).isNotNull();
        assertThat(terms.isChainClosed()).isTrue();
        assertThat(published()).hasExactlyElementsOfTypes(TradeDvpSettledEvent.class);
        // The holder sync takes the balances from the chain: the service has no way to write them.
        assertThat(TradeDvpService.class.getDeclaredFields())
                .noneMatch(field -> field.getType().getSimpleName().startsWith("AssetHolder"));
    }

    @Test
    @DisplayName("settled on chain after the register had cancelled it: the units are sold after all")
    void settledAfterCancel() {
        execution.setSettlementStatus(SettlementStatus.CANCELLED);
        listing.setQuantityAvailable(BigDecimal.valueOf(100));
        listing.setStatus(ListingStatus.OPEN);

        chainShows(DvpChain.State.SETTLED, terms.getTermsHash());

        assertThat(execution.getSettlementStatus()).isEqualTo(SettlementStatus.SETTLED);
        assertThat(listing.getQuantityAvailable()).isEqualByComparingTo("50");
    }

    @Test
    @DisplayName("payment returned on chain: cancelled, and the units are offered again")
    void returned() {
        execution.setSettlementStatus(SettlementStatus.PAYMENT_LOCKED);

        chainShows(DvpChain.State.CANCELLED, terms.getTermsHash());

        assertThat(execution.getSettlementStatus()).isEqualTo(SettlementStatus.CANCELLED);
        assertThat(listing.getQuantityAvailable()).isEqualByComparingTo("100");
        assertThat(terms.isChainClosed()).isTrue();
        assertThat(published()).hasExactlyElementsOfTypes(TradeDvpReturnedEvent.class);
    }

    @Test
    @DisplayName("nothing paid in yet: the trade waits until the deadline, then fails")
    void neverPaidIn() {
        chainShows(DvpChain.State.NONE, NO_TRADE);
        assertThat(execution.getSettlementStatus()).isEqualTo(SettlementStatus.PENDING);
        assertThat(terms.isChainClosed()).isFalse();

        service.apply(execution.getId(),
                new DvpChain.Trade(DvpChain.State.NONE, NO_TRADE, terms.getExpiresAt()));

        assertThat(execution.getSettlementStatus()).isEqualTo(SettlementStatus.FAILED);
        assertThat(listing.getQuantityAvailable()).isEqualByComparingTo("100");
        assertThat(terms.isChainClosed()).isTrue();
    }

    @Test
    @DisplayName("a payment still locked after the deadline stays reserved until it is returned")
    void lockedPastDeadline() {
        execution.setSettlementStatus(SettlementStatus.PAYMENT_LOCKED);

        service.apply(execution.getId(), new DvpChain.Trade(DvpChain.State.LOCKED, terms.getTermsHash(),
                terms.getExpiresAt().plusSeconds(3600)));

        assertThat(execution.getSettlementStatus()).isEqualTo(SettlementStatus.PAYMENT_LOCKED);
        assertThat(listing.getQuantityAvailable()).isEqualByComparingTo("50");
    }

    @Test
    @DisplayName("a quarantined chain is not followed")
    void quarantined() {
        when(finalityGate.check(any(), any(), any(), any())).thenReturn(new FinalityDecision.Blocked(
                GatedOperation.TRADE_SETTLEMENT_CONFIRM, execution.getAssetId(), FinalityLevel.FINALIZED,
                FinalityLevel.FINALIZED, FinalityDecision.Blocked.Reason.CHAIN_QUARANTINED, "quarantined"));

        chainShows(DvpChain.State.SETTLED, terms.getTermsHash());
        // Nor its "nothing was paid in" once the deadline has passed.
        service.apply(execution.getId(), new DvpChain.Trade(DvpChain.State.NONE, terms.getTermsHash(),
                terms.getExpiresAt().plusSeconds(60)));

        assertThat(execution.getSettlementStatus()).isEqualTo(SettlementStatus.PENDING);
        assertThat(terms.isChainClosed()).isFalse();
    }

    @Test
    @DisplayName("the terms are stored in the chain's units, with a deadline by the chain's clock")
    void open() {
        execution.setTotalPrice(new BigDecimal("5000.50"));
        execution.setWalletAddress("0x70997970c51812dc3a010c7d01b50e0d17dc79c8");
        TradeDvpPlanner.Venue venue = new TradeDvpPlanner.Venue(UUID.randomUUID(), 11155111L,
                "0x5fbdb2315678afecb367f032d93f642f64180aa3", "0xe7f1725e7734ce288f8367e1bb143e90bb3f0512",
                "0x9fe46736679d2d9a65f0992f2272de9f3c7fa6e0", 6, "aueur");
        Instant ahead = Instant.now().plus(10, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        when(chain.blockTime(venue.chainConfigId())).thenReturn(Optional.of(ahead), Optional.empty());
        ArgumentCaptor<TradeDvp> saved = ArgumentCaptor.forClass(TradeDvp.class);

        service.open(execution, venue, "0x90f79bf6eb2c4f870365e785982e1f101e93b906");
        service.open(execution, venue, "0x90f79bf6eb2c4f870365e785982e1f101e93b906");

        verify(dvpRepository, org.mockito.Mockito.times(2)).save(saved.capture());
        TradeDvp stored = saved.getAllValues().get(0);
        assertThat(stored.getAssetAmount()).isEqualTo(BigInteger.valueOf(50));
        assertThat(stored.getPaymentAmount()).isEqualTo(BigInteger.valueOf(5_000_500_000L));
        assertThat(stored.getExpiresAt()).isEqualTo(ahead.plus(properties.getDvpExpiry()));
        // Chain unreadable: by our own clock.
        assertThat(saved.getAllValues().get(1).getExpiresAt())
                .isBetween(Instant.now().plus(properties.getDvpExpiry()).minusSeconds(60),
                        Instant.now().plus(properties.getDvpExpiry()));
    }
}
