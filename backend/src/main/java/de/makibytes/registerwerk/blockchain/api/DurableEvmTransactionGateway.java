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
}
