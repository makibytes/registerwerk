package de.makibytes.registerwerk.blockchain.api;

import de.makibytes.registerwerk.wallet.api.WalletRole;
import org.web3j.abi.datatypes.Function;

import java.util.Map;
import java.util.UUID;

/**
 * Application-facing EVM write boundary: persist signed bytes in the caller's transaction,
 * broadcast only after commit, and retry the identical payload after ambiguous failures.
 */
public interface DurableEvmTransactionGateway {

    /** Signs with the wallet that holds {@code role} on the chain. */
    String submit(UUID chainConfigId, WalletRole role, String contractAddress,
            Function function, Map<String, Object> params);

    /**
     * Makes the role's smart account run {@code calls} in one transaction, all or nothing. The submission is recorded
     * under the last call, which is the one the caller waits for.
     *
     * @throws IllegalStateException if the role is held by an externally owned account
     */
    String submitBatch(UUID chainConfigId, WalletRole role, java.util.List<ContractCall> calls,
            Map<String, Object> params);
}
