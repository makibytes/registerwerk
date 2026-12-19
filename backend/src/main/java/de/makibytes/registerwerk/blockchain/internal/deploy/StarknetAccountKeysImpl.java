package de.makibytes.registerwerk.blockchain.internal.deploy;

import de.makibytes.registerwerk.wallet.api.StarknetAccountKeys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigInteger;
import java.util.Arrays;

@Component
public class StarknetAccountKeysImpl implements StarknetAccountKeys {

    private final String accountClassHash;

    public StarknetAccountKeysImpl(@Value("${registerwerk.chains.starknet.account-class-hash:}") String accountClassHash) {
        this.accountClassHash = accountClassHash;
    }

    @Override
    public Key generate() {
        return keyOf(StarknetTokenService.randomBelowN());
    }

    @Override
    public Key fromPrivateKey(String privateKeyHex) {
        BigInteger scalar;
        try {
            scalar = StarknetTokenService.parseHexFelt(privateKeyHex.trim());
        } catch (RuntimeException notHex) {
            throw new IllegalArgumentException("A Starknet private key is a hexadecimal number");
        }
        if (!StarknetTokenService.isPrivateKey(scalar)) {
            throw new IllegalArgumentException("A Starknet private key must lie between 1 and the STARK curve order");
        }
        return keyOf(scalar);
    }

    @Override
    public byte[] publicKey(byte[] privateKey) {
        return fixed32(StarknetTokenService.publicKey(new BigInteger(1, privateKey)));
    }

    @Override
    public byte[] sign(byte[] privateKey, byte[] messageHash) {
        BigInteger[] rs = StarknetTokenService.starkSign(new BigInteger(1, privateKey), new BigInteger(1, messageHash));
        byte[] signature = new byte[64];
        System.arraycopy(fixed32(rs[0]), 0, signature, 0, 32);
        System.arraycopy(fixed32(rs[1]), 0, signature, 32, 32);
        return signature;
    }

    private static byte[] fixed32(BigInteger value) {
        byte[] raw = value.toByteArray();
        byte[] bytes = new byte[32];
        System.arraycopy(raw, Math.max(0, raw.length - 32), bytes, Math.max(0, 32 - raw.length),
                Math.min(32, raw.length));
        return bytes;
    }

    private Key keyOf(BigInteger scalar) {
        BigInteger classHash = StarknetTokenService.requireClassHash(accountClassHash, "operator account",
                "registerwerk.chains.starknet.account-class-hash");
        BigInteger address = StarknetTokenService.accountAddress(StarknetTokenService.publicKey(scalar), classHash);
        byte[] raw = scalar.toByteArray();
        byte[] bytes = new byte[32];
        // toByteArray may be shorter than 32 bytes, or carry a leading sign byte.
        System.arraycopy(raw, Math.max(0, raw.length - 32), bytes, Math.max(0, 32 - raw.length),
                Math.min(32, raw.length));
        Arrays.fill(raw, (byte) 0);
        return new Key(bytes, "0x" + address.toString(16));
    }
}
