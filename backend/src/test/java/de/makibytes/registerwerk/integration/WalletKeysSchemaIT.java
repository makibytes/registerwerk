package de.makibytes.registerwerk.integration;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * The database keeps the wallet rules itself: one active primary key per account, one wallet per chain and role, only
 * known roles, and opaque custody (PKCS#11, KMS) for any key type except a Canton party, whose participant holds it.
 */
@Testcontainers
@DisplayName("Schema rules for wallet keys, custody and role defaults")
class WalletKeysSchemaIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    @Test
    void theDatabaseRefusesASecondPrimaryKeyASecondDefaultAndAnUnknownRole() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        JdbcTemplate jdbc = new JdbcTemplate(ds);

        UUID chain = UUID.randomUUID(), software = UUID.randomUUID(), solana = UUID.randomUUID();
        jdbc.update("INSERT INTO chain_config (id, identifier, display_name, chain_type, network_type, rpc_url) "
                + "VALUES (?, 'wallet-schema-evm', 'E', 'EVM', 'TESTNET', 'http://x')", chain);
        String wallet = "INSERT INTO operator_wallet (id, name, type, account_model, address, keystore_path) "
                + "VALUES (?, ?, ?, ?, ?, ?)";
        jdbc.update(wallet, software, "soft", "EVM", "EOA", "0xAAAA", "wallets/soft.json");
        jdbc.update(wallet, solana, "sol", "SOLANA", "SOLANA_ACCOUNT", "So1", "wallets/sol.bin");
        String primary = "INSERT INTO wallet_key (wallet_id, key_type, custody_type, role) "
                + "VALUES (?, 'ed25519', 'EXTERNAL', 'PRIMARY')";
        jdbc.update(primary, solana);
        String dflt = "INSERT INTO wallet_chain_default (chain_config_id, role, wallet_id) VALUES (?, ?, ?)";
        jdbc.update(dflt, chain, "DEPLOYER", software);

        assertThatThrownBy(() -> jdbc.update(primary, solana)).hasMessageContaining("uq_wallet_key_primary");
        jdbc.update("INSERT INTO wallet_key (wallet_id, key_type, custody_type, key_ref, role) "
                + "VALUES (?, 'ml-dsa-65', 'KMS', 'projects/p/keys/pq/versions/1', 'RECOVERY')", solana);
        jdbc.update("INSERT INTO operator_wallet (name, type, account_model, address, custody_type, key_reference) "
                + "VALUES ('sol-kms', 'SOLANA', 'SOLANA_ACCOUNT', 'So2', 'KMS', 'projects/p/keys/ed/versions/1')");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO operator_wallet (name, type, account_model, address, "
                + "custody_type, key_reference) VALUES ('party-kms', 'CANTON', 'CANTON_PARTY', 'Reg::1', 'KMS', 'x')"))
                .hasMessageContaining("chk_wallet_custody_reference");
        assertThatThrownBy(() -> jdbc.update(dflt, chain, "DEPLOYER", solana))
                .hasMessageContaining("wallet_chain_default_pkey");
        assertThatThrownBy(() -> jdbc.update(dflt, chain, "ROOT", software))
                .hasMessageContaining("chk_wallet_chain_default_role");
    }
}
