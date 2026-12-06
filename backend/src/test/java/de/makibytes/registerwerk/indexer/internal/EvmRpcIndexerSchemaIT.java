package de.makibytes.registerwerk.indexer.internal;

import de.makibytes.registerwerk.config.TestSecurityConfig;
import de.makibytes.registerwerk.indexer.api.IndexerState;
import de.makibytes.registerwerk.indexer.api.IndexerStateRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@Import(TestSecurityConfig.class)
@DisplayName("RPC indexer: its state and cursor rows are accepted by the migrated schema")
class EvmRpcIndexerSchemaIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    @Autowired IndexerStateRepository states;
    @Autowired IndexerDeploymentCursorRepository cursors;
    @Autowired JdbcTemplate jdbc;

    @Test
    @Transactional
    @DisplayName("EVM_RPC passes both indexer type constraints (unit tests with mocked repositories cannot see them)")
    void acceptsTheNewIndexerType() {
        UUID chainId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO chain_config (id, identifier, display_name, chain_type, network_type, rpc_url, enabled)
                VALUES (?, ?, 'RPC indexer IT', 'EVM', 'TESTNET', 'http://localhost:8545', true)
                """, chainId, "evm-rpc-" + chainId);
        IndexerState state = new IndexerState();
        state.setChainConfigId(chainId);
        state.setIndexerType(IndexerState.IndexerType.EVM_RPC);
        state.setStatus(IndexerState.IndexerStatus.ACTIVE);
        states.saveAndFlush(state);

        UUID issuerId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO legal_entity (id, entity_number, type, current_name)
                VALUES (?, ?, 'ISSUER', 'RPC indexer IT')
                """, issuerId, "IT-" + issuerId.toString().substring(0, 8));
        UUID assetId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();
        assertThat(jdbc.update("""
                INSERT INTO asset (id, asset_number, name, issuer_id, token_standard, status, onchain_level)
                VALUES (?, ?, 'RPC indexer IT', ?, 'ERC20', 'DRAFT', 'SIMPLE')
                """, assetId, "IT-" + assetId.toString().substring(0, 8), issuerId)).isEqualTo(1);
        jdbc.update("""
                INSERT INTO asset_deployment (id, asset_id, chain, network, chain_config_id, deployment_status)
                SELECT ?, id, 'ETHEREUM', 'TESTNET', ?, 'CONFIRMED' FROM asset WHERE id = ?
                """, deploymentId, chainId, assetId);
        IndexerDeploymentCursor cursor = new IndexerDeploymentCursor();
        cursor.setDeploymentId(deploymentId);
        cursor.setIndexerType(IndexerState.IndexerType.EVM_RPC);
        cursor.setCursorValue("42");

        cursors.saveAndFlush(cursor);

        assertThat(cursors.findByDeploymentIdAndIndexerType(deploymentId, IndexerState.IndexerType.EVM_RPC))
                .get().extracting(IndexerDeploymentCursor::getCursorValue).isEqualTo("42");
    }
}
