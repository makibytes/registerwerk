package de.makibytes.registerwerk.blockchain.web;

import de.makibytes.registerwerk.TestTransactions;
import de.makibytes.registerwerk.blockchain.api.BlockchainTransactionService;
import de.makibytes.registerwerk.blockchain.events.TokenAdminActionEvent;
import de.makibytes.registerwerk.blockchain.internal.SolanaTokenAdminService;
import de.makibytes.registerwerk.blockchain.web.dto.SolanaForceBurnRequest;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.kyc.api.OutboundDestinationGate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;

import java.math.BigInteger;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Solana token administration — the lending module hears of forced moves")
class SolanaTokenAdminEventTest {

    @Test
    void theActionIsAnnouncedInsideATransaction() {
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setAssetId(assetId);
        deployment.setChain(Chain.SOLANA);
        deployment.setNetwork(Network.TESTNET);
        AssetDeploymentRepository deployments = mock(AssetDeploymentRepository.class);
        when(deployments.findByIdAndAssetId(deploymentId, assetId)).thenReturn(Optional.of(deployment));
        var published = new TestTransactions.Publisher();

        new SolanaTokenAdminController(mock(SolanaTokenAdminService.class), deployments,
                mock(BlockchainTransactionService.class), published, mock(OutboundDestinationGate.class),
                TestTransactions.executor())
                .forceBurn(assetId, deploymentId,
                        new SolanaForceBurnRequest("So11111111111111111111111111111111111111112", BigInteger.ONE,
                                "court order"),
                        new TestingAuthenticationToken(UUID.randomUUID().toString(), "n/a", "ROLE_REGISTRY_ADMIN"));

        assertThat(published.events).singleElement().isInstanceOf(TokenAdminActionEvent.class);
        assertThat(published.inTransaction).containsExactly(true);
    }
}
