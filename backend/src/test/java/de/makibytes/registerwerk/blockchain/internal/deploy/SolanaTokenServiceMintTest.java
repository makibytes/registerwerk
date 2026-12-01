package de.makibytes.registerwerk.blockchain.internal.deploy;

import de.makibytes.registerwerk.blockchain.api.BlockchainClientRegistry;
import de.makibytes.registerwerk.blockchain.api.SolanaProperties;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.finality.api.ChainSubmissionExecutor;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.p2p.solanaj.core.Account;
import org.p2p.solanaj.core.PublicKey;
import org.p2p.solanaj.core.Transaction;
import org.p2p.solanaj.core.TransactionInstruction;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("SolanaTokenService — the mint creation transaction")
class SolanaTokenServiceMintTest {

    private static final PublicKey REGISTRY = new Account().getPublicKey();
    private static final String LONG_NAME = "Musterhafen Infrastructure Green Bond 2030/31 Tranche B – ümlaut";

    private static List<TransactionInstruction> instructions(SplExtensionSet preset, PublicKey mint) {
        var metadata = preset.hasRegistryControls() ? new SolanaTokenService.Metadata(
                SolanaTokenService.truncateUtf8(LONG_NAME, 64), "DE000A3H2XS6",
                "urn:registerwerk:asset:" + UUID.randomUUID()) : null;
        return SolanaTokenService.mintInstructions(UUID.randomUUID(), REGISTRY, mint, Token2022.PROGRAM_ID,
                preset, metadata, new byte[32], 5_000_000L);
    }

    /** The first data bytes identify each Token-2022 instruction. */
    private static List<String> token2022Prefixes(List<TransactionInstruction> instructions) {
        return instructions.stream().filter(i -> i.getProgramId().equals(Token2022.PROGRAM_ID))
                .map(i -> HexFormat.of().formatHex(i.getData(), 0, 1)).toList();
    }

    @Test
    @DisplayName("BOND: all extensions before InitializeMint2, metadata after it; frozen by default and pausable")
    void bondOrder() {
        List<TransactionInstruction> ix = instructions(SplExtensionSet.BOND, new Account().getPublicKey());

        assertThat(token2022Prefixes(ix)).containsExactly(
                "19", "23", "1c", "2c", "21", "27", // close authority, delegate, default state, pausable, interest, pointer
                "14",                               // InitializeMint2
                "d2");                              // token metadata
    }

    @Test
    @DisplayName("CONFIDENTIAL: delegate, frozen default, pausable, pointer and confidential mint; no transfer hook")
    void confidentialOrder() {
        List<TransactionInstruction> ix = instructions(SplExtensionSet.CONFIDENTIAL, new Account().getPublicKey());

        assertThat(token2022Prefixes(ix)).containsExactly("23", "1c", "2c", "27", "1b", "14", "d2");
    }

    @Test
    @DisplayName("every preset fits into one Solana transaction (1232 bytes), even with the longest name")
    void fitsIntoOneTransaction() {
        for (SplExtensionSet preset : SplExtensionSet.values()) {
            Account payer = new Account();
            Account mint = new Account();
            Transaction transaction = new Transaction();
            SolanaTokenService.mintInstructions(UUID.randomUUID(), payer.getPublicKey(), mint.getPublicKey(),
                            Token2022.PROGRAM_ID, preset,
                            preset.hasRegistryControls() ? new SolanaTokenService.Metadata("N".repeat(64),
                                    "DE000A3H2XS6", "urn:registerwerk:asset:" + UUID.randomUUID()) : null,
                            new byte[32], 5_000_000L)
                    .forEach(transaction::addInstruction);
            transaction.setRecentBlockHash("11111111111111111111111111111111");
            transaction.sign(List.of(payer, mint));

            assertThat(transaction.serialize().length).as(preset.name()).isLessThanOrEqualTo(1232);
        }
    }

    @Test
    @DisplayName("a long asset name is cut at a character boundary")
    void truncatesAtCodePoint() {
        String cut = SolanaTokenService.truncateUtf8("a".repeat(63) + "ü", 64);

        assertThat(cut).isEqualTo("a".repeat(63));
        assertThat(cut.getBytes(StandardCharsets.UTF_8)).hasSizeLessThanOrEqualTo(64);
    }

    @Test
    @DisplayName("CONFIDENTIAL is refused before any RPC call unless the auditor key is 32 bytes of hex")
    void requiresAuditorKey() {
        SolanaProperties properties = mock(SolanaProperties.class);
        ChainConfigRepository chains = mock(ChainConfigRepository.class);
        SolanaTokenService service = new SolanaTokenService(mock(BlockchainClientRegistry.class),
                mock(WalletSigner.class), chains, properties, mock(ChainSubmissionExecutor.class),
                mock(AssetLookupPort.class));

        for (String invalid : new String[]{null, "", "00".repeat(64), "zz".repeat(32)}) {
            when(properties.getConfidentialTransferAuditorElgamalPubkey()).thenReturn(invalid);
            assertThatThrownBy(() -> service.createSplToken2022(
                    UUID.randomUUID(), Network.TESTNET, "", SplExtensionSet.CONFIDENTIAL))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("32 bytes");
        }
        verifyNoInteractions(chains);
    }
}
