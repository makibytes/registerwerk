package de.makibytes.registerwerk.blockchain.internal;

import de.makibytes.registerwerk.wallet.api.WalletRole;
import de.makibytes.registerwerk.blockchain.api.ContractCall;
import de.makibytes.registerwerk.blockchain.api.DurableEvmSubmissionPort;
import de.makibytes.registerwerk.blockchain.api.DurableEvmTransactionGateway;
import de.makibytes.registerwerk.shared.AfterCommit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.web3j.abi.datatypes.Function;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
class DurableEvmTransactionGatewayImpl implements DurableEvmTransactionGateway {

    private final DurableEvmSubmissionPort submissions;

    DurableEvmTransactionGatewayImpl(DurableEvmSubmissionPort submissions) {
        this.submissions = submissions;
    }

    @Override
    @Transactional
    public String submit(UUID chainConfigId, WalletRole role, String contractAddress,
            Function function, Map<String, Object> params) {
        return dispatchAfterCommit(submissions.prepare(chainConfigId, role, contractAddress, function, params));
    }

    @Override
    @Transactional
    public String submitBatch(UUID chainConfigId, WalletRole role, List<ContractCall> calls,
            Map<String, Object> params) {
        return dispatchAfterCommit(submissions.prepareBatch(chainConfigId, role, calls, params));
    }

    private String dispatchAfterCommit(DurableEvmSubmissionPort.PreparedSubmission prepared) {
        AfterCommit.run(() -> {
            try {
                submissions.dispatch(prepared.id());
            } catch (RuntimeException ignored) {
                // PREPARED is the durable retry signal. The fleet-single dispatcher will send
                // these exact signed bytes; never turn an after-commit RPC failure into a false
                // rollback signal for the already committed business intent.
            }
        });
        return prepared.txHash();
    }
}
