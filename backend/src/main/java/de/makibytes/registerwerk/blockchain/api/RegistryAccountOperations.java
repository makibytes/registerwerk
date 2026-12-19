package de.makibytes.registerwerk.blockchain.api;

import de.makibytes.registerwerk.wallet.api.SmartAccountOperations;
import de.makibytes.registerwerk.wallet.api.SmartAccountRecovery;
import de.makibytes.registerwerk.wallet.api.SmartAccountSigner;
import org.springframework.stereotype.Component;
import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.datatypes.Function;
import org.web3j.protocol.Web3j;
import org.web3j.utils.Numeric;

import java.math.BigInteger;
import java.util.List;
import java.util.UUID;

/**
 * The transactions of a {@code RegistryAccount} about itself. What the account has to decide goes through a signed
 * execution of its current keys; what anybody may send (proposing and executing a recovery) goes out as an ordinary
 * transaction of the gas payer. Apart from {@link RegistryAccountClient}, which {@link EvmContractService} uses, so
 * the two do not depend on each other.
 */
@Component
class RegistryAccountOperations implements SmartAccountOperations {

    /** Used only when the node cannot estimate: an SLH-DSA verification alone costs about 0.8M gas. */
    private static final BigInteger GAS_FALLBACK = BigInteger.valueOf(3_000_000);

    private final RegistryAccountClient accounts;
    private final EvmContractService evm;

    RegistryAccountOperations(RegistryAccountClient accounts, EvmContractService evm) {
        this.accounts = accounts;
        this.evm = evm;
    }

    @Override
    public String proveOperable(UUID chainConfigId, SmartAccountSigner signer) {
        // The account calls itself with no data: its receive function, so nothing happens.
        return asAccount(chainConfigId, signer, "0x");
    }

    @Override
    public String rotate(UUID chainConfigId, SmartAccountSigner current, SmartAccountSigner next) {
        Function call = accounts.rotationCall(chainConfigId, evm.evmClient(chainConfigId), next);
        return asAccount(chainConfigId, current, FunctionEncoder.encode(call));
    }

    @Override
    public SmartAccountRecovery recovery(UUID chainConfigId, String account) {
        return accounts.recovery(chainConfigId, account);
    }

    @Override
    public String recoveryKeyDigest(UUID chainConfigId, String account, byte[] recoveryPublicKey, long delaySeconds) {
        return Numeric.toHexString(accounts.recoveryKeyDigest(chainConfigId, account, recoveryPublicKey,
                delaySeconds));
    }

    @Override
    public String setRecoveryKey(UUID chainConfigId, SmartAccountSigner current, byte[] recoveryPublicKey,
                                 long delaySeconds, byte[] proof) {
        return asAccount(chainConfigId, current, FunctionEncoder.encode(
                accounts.setRecoveryKeyCall(chainConfigId, recoveryPublicKey, delaySeconds, proof)));
    }

    @Override
    public String recoveryDigest(UUID chainConfigId, SmartAccountSigner next) {
        return Numeric.toHexString(accounts.recoveryDigest(chainConfigId, next));
    }

    @Override
    public String proposeRecovery(UUID chainConfigId, SmartAccountSigner next, byte[] recoverySignature) {
        return fromGasPayer(chainConfigId, next.address(),
                accounts.proposeRecoveryCall(chainConfigId, next, recoverySignature));
    }

    @Override
    public String executeRecovery(UUID chainConfigId, SmartAccountSigner next) {
        return fromGasPayer(chainConfigId, next.address(), accounts.executeRecoveryCall(chainConfigId, next));
    }

    @Override
    public String cancelRecovery(UUID chainConfigId, SmartAccountSigner current) {
        return asAccount(chainConfigId, current,
                FunctionEncoder.encode(new Function("cancelRecovery", List.of(), List.of())));
    }

    private String asAccount(UUID chainConfigId, SmartAccountSigner signer, String data) {
        return evm.send(chainConfigId, evm.evmClient(chainConfigId), signer, signer.address(), data, GAS_FALLBACK)
                .getTransactionHash();
    }

    private String fromGasPayer(UUID chainConfigId, String account, Function call) {
        Web3j web3j = evm.evmClient(chainConfigId);
        return evm.send(chainConfigId, web3j, accounts.feePayer(chainConfigId), account,
                FunctionEncoder.encode(call), GAS_FALLBACK).getTransactionHash();
    }
}
