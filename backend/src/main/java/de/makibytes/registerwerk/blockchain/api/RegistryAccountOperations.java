package de.makibytes.registerwerk.blockchain.api;

import de.makibytes.registerwerk.wallet.api.SmartAccountOperations;
import de.makibytes.registerwerk.wallet.api.SmartAccountSigner;
import org.springframework.stereotype.Component;
import org.web3j.protocol.Web3j;

import java.math.BigInteger;
import java.util.UUID;

/**
 * The transactions of a {@code RegistryAccount} about itself, as ordinary signed executions. Apart from
 * {@link RegistryAccountClient}, which {@link EvmContractService} uses, so the two do not depend on each other.
 */
@Component
class RegistryAccountOperations implements SmartAccountOperations {

    /** Used only when the node cannot estimate: the SLH-DSA verification alone costs about 0.8M gas. */
    private static final BigInteger GAS_FALLBACK = BigInteger.valueOf(1_500_000);

    private final RegistryAccountClient accounts;
    private final EvmContractService evm;

    RegistryAccountOperations(RegistryAccountClient accounts, EvmContractService evm) {
        this.accounts = accounts;
        this.evm = evm;
    }

    @Override
    public String proveOperable(UUID chainConfigId, SmartAccountSigner signer) {
        // The account calls itself with no data: its receive function, so nothing happens.
        return evm.send(chainConfigId, evm.evmClient(chainConfigId), signer, signer.address(), "0x", GAS_FALLBACK)
                .getTransactionHash();
    }

    @Override
    public String rotate(UUID chainConfigId, SmartAccountSigner current, SmartAccountSigner next) {
        Web3j web3j = evm.evmClient(chainConfigId);
        return evm.send(chainConfigId, web3j, current, current.address(),
                accounts.rotationCall(chainConfigId, web3j, next)).getTransactionHash();
    }
}
