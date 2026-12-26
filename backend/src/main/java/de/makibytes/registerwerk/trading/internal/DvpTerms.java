package de.makibytes.registerwerk.trading.internal;

import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.generated.Bytes32;
import org.web3j.abi.datatypes.generated.Uint256;
import org.web3j.abi.datatypes.generated.Uint64;
import org.web3j.abi.datatypes.generated.Uint8;
import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;

import java.math.BigInteger;
import java.util.List;
import java.util.UUID;

/**
 * The identifiers of a trade in {@code DvpSettlement}, computed the way the contract computes them
 * ({@code tradeIdFor} and {@code hashTerms}), so that the register recognises a trade on chain without relying on
 * anything a browser sends.
 */
final class DvpTerms {

    /** {@code LockedLeg.Payment}: the buyer pays in first. */
    private static final int PAYMENT_LEG = 1;

    private DvpTerms() {
    }

    static String clientRef(UUID executionId) {
        return Hash.sha3String("registerwerk-trade:" + executionId);
    }

    static String tradeId(long chainId, String contract, String buyer, String clientRef) {
        return hash(new Uint256(chainId), new Address(contract), new Address(buyer),
                new Bytes32(Numeric.hexStringToByteArray(clientRef)));
    }

    static String termsHash(String seller, String buyer, String assetToken, BigInteger assetAmount,
                            String paymentToken, BigInteger paymentAmount, long expiry) {
        return hash(new Address(seller), new Address(buyer), new Address(assetToken), new Uint256(assetAmount),
                new Address(paymentToken), new Uint256(paymentAmount), new Uint8(PAYMENT_LEG), new Uint64(expiry));
    }

    /** {@code keccak256(abi.encode(...))} of static values. */
    @SuppressWarnings("rawtypes")
    private static String hash(Type... values) {
        String encoded = FunctionEncoder.encodeConstructor(List.of(values));
        return Numeric.toHexString(Hash.sha3(Numeric.hexStringToByteArray(encoded)));
    }
}
