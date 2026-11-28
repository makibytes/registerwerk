package de.makibytes.registerwerk.blockchain.internal.deploy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.p2p.solanaj.core.AccountMeta;
import org.p2p.solanaj.core.PublicKey;
import org.p2p.solanaj.core.TransactionInstruction;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The Token-2022 encoder against the bytes the official {@code @solana-program/token-2022} client produces
 * for the same inputs ({@code solana-zk/tools/generate-token2022-golden.mjs}).
 */
@DisplayName("Token-2022 encoding matches the official client byte for byte")
class Token2022GoldenTest {

    private static final JsonNode GOLDEN = load();

    private static JsonNode load() {
        try (InputStream in = Token2022GoldenTest.class.getResourceAsStream("/solana/token2022-golden.json")) {
            return new ObjectMapper().readTree(in.readAllBytes());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static PublicKey key(String name) {
        return new PublicKey(GOLDEN.path("keys").path(name).asString());
    }

    private static final PublicKey PAYER = key("payer");
    private static final PublicKey MINT = key("mint");
    private static final PublicKey SOURCE = key("source");
    private static final PublicKey DESTINATION = key("destination");
    private static final PublicKey PROGRAM = Token2022.PROGRAM_ID;

    private static void assertMatches(String name, TransactionInstruction actual) {
        JsonNode expected = GOLDEN.path("instructions").path(name);
        assertThat(expected.isMissingNode()).as("golden vector " + name).isFalse();
        assertThat(actual.getProgramId().toBase58()).isEqualTo(expected.path("programId").asString());
        assertThat(HexFormat.of().formatHex(actual.getData())).as(name + " data")
                .isEqualTo(expected.path("data").asString());
        List<String> accounts = new ArrayList<>();
        for (AccountMeta meta : actual.getKeys()) {
            accounts.add(meta.getPublicKey().toBase58() + " "
                    + (meta.isWritable() ? "w" : "-") + (meta.isSigner() ? "s" : "-"));
        }
        List<String> expectedAccounts = new ArrayList<>();
        expected.path("accounts").forEach(a -> expectedAccounts.add(
                a.path("pubkey").asString() + " " + a.path("role").asString()));
        assertThat(accounts).as(name + " accounts").containsExactlyElementsOf(expectedAccounts);
    }

    @Test
    @DisplayName("mint and extension initialisation")
    void mintInitialisation() {
        assertMatches("initializeMint2", Token2022.initializeMint2(PROGRAM, MINT, 0, PAYER, PAYER));
        assertMatches("initializeMintCloseAuthority", Token2022.initializeMintCloseAuthority(MINT, PAYER));
        assertMatches("initializePermanentDelegate", Token2022.initializePermanentDelegate(MINT, PAYER));
        assertMatches("initializeDefaultAccountStateFrozen", Token2022.initializeDefaultAccountStateFrozen(MINT));
        assertMatches("initializePausableConfig", Token2022.initializePausableConfig(MINT, PAYER));
        assertMatches("initializeInterestBearingMint", Token2022.initializeInterestBearingMint(MINT, PAYER, (short) 0));
        assertMatches("initializeMetadataPointer", Token2022.initializeMetadataPointer(MINT, PAYER, MINT));
        assertMatches("initializeConfidentialTransferMint", Token2022.initializeConfidentialTransferMint(
                MINT, PAYER, false, HexFormat.of().parseHex(GOLDEN.path("keys").path("auditorHex").asString())));
        assertMatches("initializeTokenMetadata", Token2022.initializeTokenMetadata(MINT, PAYER, PAYER,
                GOLDEN.path("metadata").path("name").asString(),
                GOLDEN.path("metadata").path("symbol").asString(),
                GOLDEN.path("metadata").path("uri").asString()));
    }

    @Test
    @DisplayName("registry operations")
    void registryOperations() {
        assertMatches("freezeAccount", Token2022.freezeAccount(PROGRAM, SOURCE, MINT, PAYER));
        assertMatches("thawAccount", Token2022.thawAccount(PROGRAM, SOURCE, MINT, PAYER));
        assertMatches("pause", Token2022.pause(MINT, PAYER));
        assertMatches("resume", Token2022.resume(MINT, PAYER));
        assertMatches("transferChecked", Token2022.transferChecked(PROGRAM, SOURCE, MINT, DESTINATION, PAYER,
                new BigInteger("9007199254740993"), 0));
        assertMatches("burnChecked", Token2022.burnChecked(PROGRAM, SOURCE, MINT, PAYER, BigInteger.valueOf(7), 0));
        assertMatches("mintToChecked", Token2022TestInstructions.mintToChecked(MINT, DESTINATION, PAYER,
                BigInteger.valueOf(1500)));
        assertMatches("createAssociatedTokenIdempotent",
                Token2022TestInstructions.createAssociatedTokenIdempotent(PAYER, key("holder"), MINT));
    }

    @Test
    @DisplayName("mint account sizes, with and without the metadata the program appends")
    void mintSizes() {
        String name = GOLDEN.path("metadata").path("name").asString();
        String symbol = GOLDEN.path("metadata").path("symbol").asString();
        String uri = GOLDEN.path("metadata").path("uri").asString();
        int metadata = Token2022.tokenMetadataLength(name, symbol, uri);
        JsonNode sizes = GOLDEN.path("mintSizes");

        assertThat(SplExtensionSet.NONE.mintAccountSize()).isEqualTo(sizes.path("NONE").asInt());
        assertThat(SplExtensionSet.BOND.mintAccountSize()).isEqualTo(sizes.path("BOND").asInt());
        assertThat(SplExtensionSet.BOND.mintAccountSize() + metadata)
                .isEqualTo(sizes.path("BOND_WITH_METADATA").asInt());
        assertThat(SplExtensionSet.CONFIDENTIAL.mintAccountSize()).isEqualTo(sizes.path("CONFIDENTIAL").asInt());
        assertThat(SplExtensionSet.CONFIDENTIAL.mintAccountSize() + metadata)
                .isEqualTo(sizes.path("CONFIDENTIAL_WITH_METADATA").asInt());
    }

    @Test
    @DisplayName("amounts outside u64 and ElGamal keys that are not 32 bytes are refused")
    void refusesInvalidInput() {
        assertThatThrownBy(() -> Token2022.burnChecked(PROGRAM, SOURCE, MINT, PAYER, BigInteger.ONE.shiftLeft(64), 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Token2022.burnChecked(PROGRAM, SOURCE, MINT, PAYER, BigInteger.ZERO, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Token2022.initializeConfidentialTransferMint(MINT, PAYER, false, new byte[64]))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("32");
    }
}
