package de.makibytes.registerwerk.blockchain.api;

import com.daml.ledger.javaapi.data.Command;
import com.daml.ledger.javaapi.data.CreateCommand;
import com.daml.ledger.javaapi.data.DamlOptional;
import com.daml.ledger.javaapi.data.DamlRecord;
import com.daml.ledger.javaapi.data.ExerciseCommand;
import com.daml.ledger.javaapi.data.Numeric;
import com.daml.ledger.javaapi.data.Party;
import com.daml.ledger.javaapi.data.Text;
import com.daml.ledger.javaapi.data.Transaction;
import com.daml.ledger.javaapi.data.Value;
import de.makibytes.registerwerk.chain.api.CantonLedgerClient;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.kyc.api.HolderBlockGate;
import de.makibytes.registerwerk.shared.ComplianceGateException;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.travelrule.api.TravelRuleGate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("CantonTokenService — registry operations reach only this instrument's holdings, past the register gates")
class CantonTokenServiceTest {

    private static final String REGISTRY = "Registry::1220aa";
    private static final String ALICE = "Alice::1220bb";
    private static final String BOB = "Bob::1220cc";

    private final UUID deploymentId = UUID.randomUUID();
    private final UUID assetId = UUID.randomUUID();
    private final CantonInstrument instrument = CantonInstrument.of(REGISTRY, assetId);

    private final CantonLedgerClient client = mock(CantonLedgerClient.class);
    private final CantonLedgerAccess ledger = mock(CantonLedgerAccess.class);
    private final AssetLookupPort assets = mock(AssetLookupPort.class);
    private final HolderBlockGate blocks = mock(HolderBlockGate.class);
    private final TravelRuleGate travelRule = mock(TravelRuleGate.class);
    private final CantonTokenService service = new CantonTokenService(
            ledger, assets, blocks, travelRule, mock(ApplicationEventPublisher.class));

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setAssetId(assetId);
        deployment.setTokenDecimals(0);
        var target = new CantonLedgerAccess.Deployed(client, deployment, instrument);
        when(ledger.onDeployment(eq(deploymentId), any())).thenAnswer(call -> {
            try {
                return CompletableFuture.completedFuture(
                        ((Function<CantonLedgerAccess.Deployed, Object>) call.getArgument(1)).apply(target));
            } catch (RuntimeException e) {
                return CompletableFuture.failedFuture(e);
            }
        });
        when(assets.findById(assetId)).thenReturn(Optional.of(new AssetLookupPort.AssetInfo(assetId, "Bond", "DE000A",
                TokenStandard.CANTON_TOKEN, "CANTON", "TESTNET", UUID.randomUUID(), "A-1", "ISSUED")));
        Transaction transaction = mock(Transaction.class);
        when(transaction.getUpdateId()).thenReturn("update-1");
        when(client.submit(anyList(), anyList())).thenReturn(transaction);
        holdings(holding("own", instrument, ALICE, 100, null));
        when(client.activeContracts(REGISTRY, CantonRegistryModel.INSTRUMENT_RULES)).thenReturn(List.of(
                new CantonLedgerClient.ActiveContract("rules", record(
                        field("instrumentId", CantonRegistryModel.instrumentId(instrument))))));
    }

    private void holdings(CantonLedgerClient.ActiveContract... contracts) {
        when(client.activeContracts(REGISTRY, CantonRegistryModel.HOLDING)).thenReturn(Arrays.asList(contracts));
    }

    private static CantonLedgerClient.ActiveContract holding(
            String contractId, CantonInstrument of, String owner, long amount, String lockContext) {
        Value lock = lockContext == null ? DamlOptional.EMPTY : DamlOptional.of(record(
                field("context", DamlOptional.of(new Text(lockContext)))));
        return new CantonLedgerClient.ActiveContract(contractId, record(
                field("owner", new Party(owner)),
                field("instrumentId", CantonRegistryModel.instrumentId(of)),
                field("amount", new Numeric(BigDecimal.valueOf(amount).setScale(10))),
                field("lock", lock)));
    }

    private static DamlRecord.Field field(String label, Value value) {
        return new DamlRecord.Field(label, value);
    }

    private static DamlRecord record(DamlRecord.Field... fields) {
        return new DamlRecord(List.of(fields));
    }

    @SuppressWarnings("unchecked")
    private List<Command> submitted() {
        ArgumentCaptor<List<Command>> commands = ArgumentCaptor.forClass(List.class);
        verify(client).submit(eq(List.of(REGISTRY)), commands.capture());
        return commands.getValue();
    }

    private static void assertRefused(CompletableFuture<?> result, Class<? extends Throwable> cause) {
        assertThatThrownBy(result::join).hasCauseInstanceOf(cause);
    }

    @Test
    @DisplayName("holdings lists this instrument only, with freezes and pending locks told apart")
    void listsOwnHoldings() {
        when(ledger.read(deploymentId)).thenReturn(
                new CantonLedgerAccess.Deployed(client, new AssetDeployment(), instrument));
        holdings(holding("free", instrument, ALICE, 5, null),
                holding("frozen", instrument, ALICE, 6, CantonRegistryModel.FREEZE_CONTEXT),
                holding("pending", instrument, BOB, 7, "pending transfer"),
                holding("same-id-other-admin", new CantonInstrument("Mallory::1220", instrument.id()), BOB, 9, null),
                holding("other-asset", CantonInstrument.of(REGISTRY, UUID.randomUUID()), BOB, 9, null));

        assertThat(service.holdings(deploymentId)).containsExactly(
                new CantonTokenOperations.HoldingView("free", ALICE, new BigDecimal("5"), false, false),
                new CantonTokenOperations.HoldingView("frozen", ALICE, new BigDecimal("6"), true, false),
                new CantonTokenOperations.HoldingView("pending", BOB, new BigDecimal("7"), false, true));
    }

    @Test
    @DisplayName("another asset's holding is not found, and nothing is submitted")
    void refusesAnotherInstrumentsHolding() {
        holdings(holding("own", instrument, ALICE, 100, null),
                holding("foreign", CantonInstrument.of(REGISTRY, UUID.randomUUID()), ALICE, 100, null));

        assertRefused(service.burn(deploymentId, "foreign", BigDecimal.ONE, "reason", null, "REGISTRY_ADMIN"),
                EntityNotFoundException.class);
        assertRefused(service.forceTransfer(deploymentId, "foreign", BOB, BigDecimal.ONE, "reason", null, "x"),
                EntityNotFoundException.class);
        assertRefused(service.freezeHolding(deploymentId, "foreign", null, "x"), EntityNotFoundException.class);
        assertRefused(service.unfreezeHolding(deploymentId, "foreign", null, "x"), EntityNotFoundException.class);
        verify(client, never()).submit(anyList(), anyList());
    }

    @Test
    @DisplayName("a Sperrvermerk on the holding's owner or the recipient stops a forced transfer and an unfreeze")
    void sperrvermerk() {
        when(blocks.isBlocked(null, ALICE)).thenReturn(true);
        assertRefused(service.forceTransfer(deploymentId, "own", BOB, BigDecimal.ONE, "order", null, "x"),
                ComplianceGateException.class);
        assertRefused(service.unfreezeHolding(deploymentId, "own", null, "x"), ComplianceGateException.class);

        when(blocks.isBlocked(null, ALICE)).thenReturn(false);
        when(blocks.isBlocked(null, BOB)).thenReturn(true);
        assertRefused(service.forceTransfer(deploymentId, "own", BOB, BigDecimal.ONE, "order", null, "x"),
                ComplianceGateException.class);
        assertRefused(service.issue(deploymentId, BOB, BigDecimal.ONE, null, "x"), ComplianceGateException.class);
        verify(client, never()).submit(anyList(), anyList());
    }

    @Test
    @DisplayName("a forced transfer is screened by the Travel Rule with the holding's real owner")
    void forcedTransferUsesTheRealOwner() {
        service.forceTransfer(deploymentId, "own", BOB, BigDecimal.TEN, "court order", null, "x").join();

        ArgumentCaptor<TravelRuleGate.TransferContext> context =
                ArgumentCaptor.forClass(TravelRuleGate.TransferContext.class);
        verify(travelRule).enforceOutbound(context.capture());
        assertThat(context.getValue().toString()).contains(ALICE, BOB);
        assertThat(submitted()).singleElement().isInstanceOfSatisfying(ExerciseCommand.class, command -> {
            assertThat(command.getChoice()).isEqualTo("RegisteredHolding_ForceTransfer");
            assertThat(command.getContractId()).isEqualTo("own");
        });
    }

    @Test
    @DisplayName("fractions and non-positive amounts are refused")
    void wholeUnitsOnly() {
        for (String amount : List.of("0.5", "0", "-1")) {
            assertRefused(service.issue(deploymentId, BOB, new BigDecimal(amount), null, "x"),
                    IllegalArgumentException.class);
        }
        verify(client, never()).submit(anyList(), anyList());
    }

    @Test
    @DisplayName("issuance records a new holder as eligible in the same transaction")
    void issuanceAddsEligibility() {
        when(client.activeContracts(REGISTRY, CantonRegistryModel.ELIGIBILITY)).thenReturn(List.of());

        service.issue(deploymentId, BOB, BigDecimal.TEN, null, "x").join();

        List<Command> commands = submitted();
        assertThat(commands).hasSize(2);
        assertThat(commands.getFirst()).isInstanceOfSatisfying(CreateCommand.class,
                command -> assertThat(command.getTemplateId()).isEqualTo(CantonRegistryModel.ELIGIBILITY));
        assertThat(commands.get(1)).isInstanceOfSatisfying(ExerciseCommand.class,
                command -> assertThat(command.getChoice()).isEqualTo("InstrumentRules_Mint"));
    }

    @Test
    @DisplayName("an eligible holder is not recorded twice")
    void issuanceKeepsAnExistingEligibility() {
        when(client.activeContracts(REGISTRY, CantonRegistryModel.ELIGIBILITY)).thenReturn(List.of(
                new CantonLedgerClient.ActiveContract("e", record(
                        field("instrumentId", CantonRegistryModel.instrumentId(instrument)),
                        field("holder", new Party(BOB))))));

        service.issue(deploymentId, BOB, BigDecimal.TEN, null, "x").join();

        assertThat(submitted()).singleElement().isInstanceOf(ExerciseCommand.class);
    }
}
