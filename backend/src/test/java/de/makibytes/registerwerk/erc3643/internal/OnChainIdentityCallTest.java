package de.makibytes.registerwerk.erc3643.internal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.DynamicArray;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Utf8String;
import org.web3j.abi.datatypes.generated.Bytes32;
import org.web3j.utils.Numeric;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The backend called {@code deployIdentityProxy}, which the pinned ONCHAINID {@code IdFactory} does not have. These
 * vectors come from {@code cast} and the factory's ABI ({@code contracts/out/IdFactory.sol/IdFactory.json}).
 */
@DisplayName("ONCHAINID identity creation call")
class OnChainIdentityCallTest {

    private static final UUID ENTITY = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static final String SIGNER = "0x70997970C51812dc3A010C7d01b50e0d17dc79C8";

    @Test
    @DisplayName("encodes to the selector of createIdentityWithManagementKeys(address,string,bytes32[])")
    void callMatchesTheFactoryAbi() {
        Function fn = new Function("createIdentityWithManagementKeys",
                List.of(new Address(OnChainIdService.anchorWallet(ENTITY)),
                        new Utf8String(OnChainIdService.salt(ENTITY)),
                        new DynamicArray<>(Bytes32.class, new Bytes32(OnChainIdService.managementKey(SIGNER)))),
                List.of());
        // cast sig "createIdentityWithManagementKeys(address,string,bytes32[])"
        assertThat(FunctionEncoder.encode(fn)).startsWith("0xfe5cd59a");
    }

    @Test
    @DisplayName("the management key is keccak256(abi.encode(address))")
    void managementKey() {
        // cast keccak $(cast abi-encode "f(address)" 0x7099...79C8)
        assertThat(Numeric.toHexString(OnChainIdService.managementKey(SIGNER)))
                .isEqualTo("0x7ceb58780fb137bb02223b79c88bc6404f736f8bb4d1f0895d9884122804fb73");
    }

    @Test
    @DisplayName("anchor wallet and salt are fixed per entity and differ between entities")
    void anchorAndSalt() {
        // last 20 bytes of: cast keccak "registerwerk.onchainid.anchor:123e4567-e89b-12d3-a456-426614174000"
        assertThat(OnChainIdService.anchorWallet(ENTITY)).isEqualTo("0x3dce55f6abb8f8d184b329daccce9d5bf50a6df5");
        assertThat(OnChainIdService.anchorWallet(UUID.randomUUID())).isNotEqualTo(OnChainIdService.anchorWallet(ENTITY));
        assertThat(OnChainIdService.salt(ENTITY)).isEqualTo("rw-123e4567-e89b-12d3-a456-426614174000");
    }

    @Test
    @DisplayName("the identity address is the second indexed argument of the factory's WalletLinked event")
    void extractIdentityAddress_fromWalletLinkedEvent() {
        // cast keccak "WalletLinked(address,address)"
        assertThat(OnchainIdentityReceiptListener.WALLET_LINKED_TOPIC)
                .isEqualTo("0x8e0c709111388f5480579514d86663489ab1f206fe6da1a0c4d03ac8c318b3c6");

        org.web3j.protocol.core.methods.response.TransactionReceipt r = new org.web3j.protocol.core.methods.response.TransactionReceipt();
        var unrelated = new org.web3j.protocol.core.methods.response.Log();
        unrelated.setTopics(List.of("0x" + "11".repeat(32)));
        unrelated.setData("0x" + "22".repeat(32));
        var linked = new org.web3j.protocol.core.methods.response.Log();
        linked.setTopics(List.of(OnchainIdentityReceiptListener.WALLET_LINKED_TOPIC,
                "0x000000000000000000000000" + "a1".repeat(20),
                "0x000000000000000000000000" + "b2".repeat(20)));
        linked.setData("0x");
        r.setLogs(List.of(unrelated, linked));

        assertThat(OnchainIdentityReceiptListener.extractIdentityAddress(r)).isEqualTo("0x" + "b2".repeat(20));
    }
}
