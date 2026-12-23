package de.makibytes.registerwerk.blockchain.api;

import com.daml.ledger.javaapi.data.DamlRecord;
import com.daml.ledger.javaapi.data.Text;
import com.daml.ledger.javaapi.data.Transaction;
import de.makibytes.registerwerk.TestTransactions;
import de.makibytes.registerwerk.deployment.api.AssetBondTermsRepository;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.blockchain.events.CantonBondRedeemedEvent;
import de.makibytes.registerwerk.chain.api.CantonLedgerClient;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("CantonBondService — a redemption reaches the register")
class CantonBondServiceRedemptionTest {

    @Test
    @SuppressWarnings("unchecked")
    void theRedemptionIsAnnouncedInsideATransaction() {
        UUID deploymentId = UUID.randomUUID();
        UUID assetId = UUID.randomUUID();
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setAssetId(assetId);

        CantonLedgerClient client = mock(CantonLedgerClient.class);
        CantonLedgerAccess ledger = mock(CantonLedgerAccess.class);
        var target = new CantonLedgerAccess.Deployed(client, deployment,
                CantonInstrument.of("Registry::1220aa", assetId));
        // Like the real ledger access, run the operation on another thread, where no transaction is open.
        when(ledger.onDeployment(eq(deploymentId), any())).thenAnswer(call -> CompletableFuture.supplyAsync(
                () -> ((Function<CantonLedgerAccess.Deployed, Object>) call.getArgument(1)).apply(target)));
        when(client.activeContracts(any(), any())).thenReturn(List.of(new CantonLedgerClient.ActiveContract("bond",
                new DamlRecord(new DamlRecord.Field("assetId", new Text(assetId.toString()))))));
        Transaction transaction = mock(Transaction.class);
        when(transaction.getUpdateId()).thenReturn("update-1");
        when(client.submit(anyList(), anyList())).thenReturn(transaction);
        AssetLookupPort assets = mock(AssetLookupPort.class);
        when(assets.findById(assetId)).thenReturn(Optional.of(new AssetLookupPort.AssetInfo(assetId, "Bond", null,
                TokenStandard.DAML_BOND_FIXED, null, null, null, "A-1", null)));
        var published = new TestTransactions.Publisher();

        new CantonBondService(ledger, assets, mock(AssetBondTermsRepository.class), published,
                TestTransactions.executor())
                .redeem(deploymentId, Instant.parse("2030-01-01T00:00:00Z"), UUID.randomUUID())
                .join();

        assertThat(published.events).singleElement().isInstanceOf(CantonBondRedeemedEvent.class);
        assertThat(published.inTransaction).containsExactly(true);
    }
}
