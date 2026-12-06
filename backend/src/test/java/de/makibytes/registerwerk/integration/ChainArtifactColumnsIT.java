package de.makibytes.registerwerk.integration;

import de.makibytes.registerwerk.MigratedDb;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Chain artefacts are not all 0x-hex of a fixed width. A Solana signature is 86-88 base58 characters and doubles
 * as the transaction id; a Solana mint is 43-44, a Stellar contract id 56; a Canton contract id is a long
 * package-qualified string; a smart-account (ERC-1271) or post-quantum signature is far longer than 65 bytes.
 * The columns that hold them must not be the thing that rejects them.
 */
@Testcontainers
@DisplayName("Columns holding chain artefacts fit non-EVM identifiers and long signatures")
class ChainArtifactColumnsIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    private static String base58Like(int length) {
        return "5".repeat(length);
    }

    @Test
    @DisplayName("blockchain_transaction stores a Solana signature, mint, Stellar contract id and a long Canton id")
    void blockchainTransactionFitsNonEvmArtefacts() {
        JdbcTemplate jdbc = MigratedDb.migrate(postgres).jdbc();

        String solanaSignature = base58Like(88);
        String solanaMint = base58Like(44);
        String stellarContract = "C" + "A".repeat(55);
        String cantonContract = "#" + "p".repeat(64) + ":Registerwerk.Bond:Token:" + "0".repeat(120);

        jdbc.update("""
                INSERT INTO blockchain_transaction
                    (tx_hash, contract_address, method_name, replaced_by_tx_hash, mined_tx_hash)
                VALUES (?, ?, 'solanaFreeze', ?, ?)""", solanaSignature, solanaMint, solanaSignature, solanaSignature);
        jdbc.update("INSERT INTO blockchain_transaction (tx_hash, contract_address, method_name) VALUES (?, ?, 'sorobanMint')",
                base58Like(64), stellarContract);
        jdbc.update("INSERT INTO blockchain_transaction (tx_hash, contract_address, method_name) VALUES (?, ?, 'cantonIssue')",
                base58Like(64), cantonContract);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM blockchain_transaction WHERE tx_hash = ?",
                Integer.class, solanaSignature)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT contract_address FROM blockchain_transaction WHERE method_name = 'cantonIssue'",
                String.class)).isEqualTo(cantonContract);
    }

    @Test
    @DisplayName("a dApp manifest signature is unbounded text, so an ERC-1271 or post-quantum signature fits")
    void manifestSignatureIsText() {
        JdbcTemplate jdbc = MigratedDb.migrate(postgres).jdbc();

        assertThat(jdbc.queryForObject("""
                SELECT data_type FROM information_schema.columns
                WHERE table_name = 'dapp_version' AND column_name = 'manifest_signature'""", String.class))
                .isEqualTo("text");
    }
}
