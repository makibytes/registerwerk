package de.makibytes.registerwerk.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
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
 * V18 turns the one operator key per chain into wallets with keys and one default per chain and role. This starts
 * from the schema before it, with wallets and defaults as a running installation has them, migrates, and checks that
 * nothing an operator relied on changed: every wallet has its key recorded, and every role of a chain starts with the
 * wallet that was the chain's default.
 */
@Testcontainers
@DisplayName("V18: wallet keys, account models and role defaults")
class WalletKeysMigrationIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    private static Flyway flyway(DriverManagerDataSource ds, String target) {
        return Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(target).load();
    }

    @Test
    @DisplayName("existing wallets get a primary key and an account model, and a chain's one default becomes every role")
    void backfill() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        flyway(ds, "17").migrate();
        JdbcTemplate jdbc = new JdbcTemplate(ds);

        UUID evmChain = UUID.randomUUID(), starknetChain = UUID.randomUUID();
        jdbc.update("INSERT INTO chain_config (id, identifier, display_name, chain_type, network_type, rpc_url) "
                + "VALUES (?, 'v18-evm', 'E', 'EVM', 'TESTNET', 'http://x')", evmChain);
        jdbc.update("INSERT INTO chain_config (id, identifier, display_name, chain_type, network_type, rpc_url) "
                + "VALUES (?, 'v18-stark', 'S', 'STARKNET', 'TESTNET', 'http://x')", starknetChain);

        UUID software = UUID.randomUUID(), kms = UUID.randomUUID(), solana = UUID.randomUUID(),
                stark = UUID.randomUUID(), party = UUID.randomUUID();
        String wallet = "INSERT INTO operator_wallet (id, name, type, address, keystore_path, custody_type, key_reference) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)";
        jdbc.update(wallet, software, "soft", "EVM", "0xAAAA", "wallets/soft.json", "SOFTWARE", null);
        jdbc.update(wallet, kms, "kms", "EVM", "0xBBBB", null, "KMS", "projects/p/keys/k/versions/1");
        jdbc.update(wallet, solana, "sol", "SOLANA", "So1", "wallets/sol.bin", "SOFTWARE", null);
        jdbc.update(wallet, stark, "stark", "STARKNET", "0x01", "wallets/stark.bin", "SOFTWARE", null);
        jdbc.update(wallet, party, "party", "CANTON", "Reg::1220", null, "PARTICIPANT", "canton-chain");
        jdbc.update("INSERT INTO wallet_chain_default (chain_config_id, wallet_id) VALUES (?, ?)", evmChain, software);
        jdbc.update("INSERT INTO wallet_chain_default (chain_config_id, wallet_id) VALUES (?, ?)", starknetChain, stark);

        flyway(ds, "18").migrate();

        assertThat(jdbc.queryForMap("SELECT string_agg(name || ':' || account_model, ',' ORDER BY name) AS models "
                + "FROM operator_wallet").get("models"))
                .isEqualTo("kms:EOA,party:CANTON_PARTY,soft:EOA,sol:SOLANA_ACCOUNT,stark:STARKNET_ACCOUNT");

        List<Map<String, Object>> keys = jdbc.queryForList("SELECT w.name, k.key_type, k.custody_type, k.key_ref, "
                + "k.role, k.state FROM wallet_key k JOIN operator_wallet w ON w.id = k.wallet_id ORDER BY w.name");
        assertThat(keys).extracting(k -> k.get("name") + "|" + k.get("key_type") + "|" + k.get("custody_type") + "|"
                        + k.get("key_ref") + "|" + k.get("role") + "|" + k.get("state"))
                .containsExactly(
                        "kms|ecdsa-secp256k1|KMS|projects/p/keys/k/versions/1|PRIMARY|ACTIVE",
                        "soft|ecdsa-secp256k1|SOFTWARE|wallets/soft.json|PRIMARY|ACTIVE",
                        "sol|ed25519|SOFTWARE|wallets/sol.bin|PRIMARY|ACTIVE",
                        "stark|stark-ecdsa|SOFTWARE|wallets/stark.bin|PRIMARY|ACTIVE");

        assertThat(roles(jdbc, evmChain)).containsExactlyInAnyOrder("DEPLOYER", "TOKEN_ADMIN", "TOKEN_AGENT",
                "GAS_PAYER", "CLAIM_ISSUER", "ECOSYSTEM_OPERATOR");
        assertThat(roles(jdbc, starknetChain)).containsExactlyInAnyOrder("DEPLOYER", "TOKEN_ADMIN", "TOKEN_AGENT",
                "GAS_PAYER");
        assertThat(jdbc.queryForList("SELECT DISTINCT wallet_id FROM wallet_chain_default WHERE chain_config_id = ?",
                UUID.class, evmChain)).containsExactly(software);

        // One primary key at a time; an Ed25519 key may now sit in a KMS; one holder per chain and role.
        assertThatThrownBy(() -> jdbc.update("INSERT INTO wallet_key (wallet_id, key_type, custody_type, role) "
                + "VALUES (?, 'ed25519', 'EXTERNAL', 'PRIMARY')", solana))
                .hasMessageContaining("uq_wallet_key_primary");
        jdbc.update("INSERT INTO wallet_key (wallet_id, key_type, custody_type, key_ref, role) "
                + "VALUES (?, 'ml-dsa-65', 'KMS', 'projects/p/keys/pq/versions/1', 'RECOVERY')", solana);
        jdbc.update("INSERT INTO operator_wallet (name, type, account_model, address, custody_type, key_reference) "
                + "VALUES ('sol-kms', 'SOLANA', 'SOLANA_ACCOUNT', 'So2', 'KMS', 'projects/p/keys/ed/versions/1')");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO wallet_chain_default (chain_config_id, role, wallet_id) "
                + "VALUES (?, 'DEPLOYER', ?)", evmChain, kms))
                .hasMessageContaining("wallet_chain_default_pkey");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO wallet_chain_default (chain_config_id, role, wallet_id) "
                + "VALUES (?, 'ROOT', ?)", evmChain, kms))
                .hasMessageContaining("chk_wallet_chain_default_role");
    }

    private static List<String> roles(JdbcTemplate jdbc, UUID chain) {
        return jdbc.queryForList("SELECT role FROM wallet_chain_default WHERE chain_config_id = ?", String.class, chain);
    }
}
