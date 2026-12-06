package de.makibytes.registerwerk.blockchain.api;

import de.makibytes.registerwerk.chain.api.ChainConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("ContractAddressConfig lookups by chain")
class ContractAddressConfigTest {

    private static ChainConfig chain(String identifier, ChainConfig.NetworkType network) {
        ChainConfig c = new ChainConfig();
        c.setIdentifier(identifier);
        c.setNetworkType(network);
        return c;
    }

    @Test
    @DisplayName("a chain named after its testnet finds the <chain>-<network> entry application.yml documents")
    void testnetIdentifierFindsNetworkKey() {
        ContractAddressConfig config = new ContractAddressConfig();
        config.getTrexFactory().put("ethereum-testnet", "0xTREX");

        assertThat(config.requireTrexFactory(chain("ETHEREUM_SEPOLIA", ChainConfig.NetworkType.TESTNET)))
                .isEqualTo("0xTREX");
        assertThat(config.requireTrexFactory(chain("ETHEREUM_HOLESKY", ChainConfig.NetworkType.TESTNET)))
                .isEqualTo("0xTREX");
    }

    @Test
    @DisplayName("a mainnet identifier keeps working, and an entry for the identifier wins over the network entry")
    void identifierKeyStillWorksAndWins() {
        ContractAddressConfig config = new ContractAddressConfig();
        config.getIdFactory().put("ethereum-mainnet", "0xMAIN");
        config.getTrexFactory().put("ethereum-testnet", "0xGENERIC");
        config.getTrexFactory().put("ethereum-sepolia", "0xSEPOLIA");

        assertThat(config.requireIdFactory(chain("ETHEREUM_MAINNET", ChainConfig.NetworkType.MAINNET)))
                .isEqualTo("0xMAIN");
        assertThat(config.requireTrexFactory(chain("ETHEREUM_SEPOLIA", ChainConfig.NetworkType.TESTNET)))
                .isEqualTo("0xSEPOLIA");
    }

    @Test
    @DisplayName("a missing or blank entry is refused and the message lists the keys tried")
    void missingEntryIsRefused() {
        ContractAddressConfig config = new ContractAddressConfig();
        config.getClaimIssuer().put("ethereum-testnet", " ");

        assertThatThrownBy(() -> config.requireClaimIssuer(chain("ETHEREUM_SEPOLIA", ChainConfig.NetworkType.TESTNET)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ETHEREUM_SEPOLIA")
                .hasMessageContaining("ethereum-sepolia")
                .hasMessageContaining("ethereum-testnet");
    }

    @Test
    @DisplayName("keys are derived from the identifier and the network")
    void keys() {
        assertThat(ContractAddressConfig.keysOf(chain("POLYGON_AMOY", ChainConfig.NetworkType.TESTNET)))
                .isEqualTo(List.of("polygon-amoy", "polygon-testnet"));
        assertThat(ContractAddressConfig.keysOf(chain("LOCAL", ChainConfig.NetworkType.TESTNET)))
                .isEqualTo(List.of("local"));
    }
}
