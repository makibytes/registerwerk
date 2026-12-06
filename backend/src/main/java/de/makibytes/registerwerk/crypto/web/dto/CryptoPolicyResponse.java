package de.makibytes.registerwerk.crypto.web.dto;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.PurposePolicy;

import java.util.Arrays;
import java.util.List;

/** The effective policy, as the operator portal and an auditor read it. */
public record CryptoPolicyResponse(List<AlgorithmView> algorithms, List<PurposeView> purposes) {

    public record AlgorithmView(String id, String kind, String family, boolean quantumResistant,
                                boolean softwareSupported, String state, String defaultState) {
    }

    public record PurposeView(String id, String kind, List<String> produce, List<List<String>> accept,
                              int minUnbrokenPqLegs, boolean postQuantumRequiredInProduction) {
    }

    public static CryptoPolicyResponse of(CryptoPolicy policy) {
        List<AlgorithmView> algorithms = Arrays.stream(AlgorithmId.values()).map(a -> {
            AlgorithmState state = policy.state(a);
            return new AlgorithmView(a.id(), a.kind().name(), a.family().name(), a.quantumResistant(),
                    a.softwareSupported(), state.name(), a.defaultState().name());
        }).toList();
        List<PurposeView> purposes = Arrays.stream(CryptoPurpose.values()).map(p -> {
            PurposePolicy pp = policy.purpose(p);
            return new PurposeView(p.id(), p.kind().name(), pp.produce().stream().map(AlgorithmId::id).toList(),
                    pp.accept().stream().map(s -> s.stream().map(AlgorithmId::id).toList()).toList(),
                    pp.minUnbrokenPostQuantumLegs(), p.postQuantumRequiredInProduction());
        }).toList();
        return new CryptoPolicyResponse(algorithms, purposes);
    }
}
