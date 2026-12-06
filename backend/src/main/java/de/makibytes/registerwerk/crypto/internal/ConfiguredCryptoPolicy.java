package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.PurposePolicy;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@link CryptoPolicy} built from {@code registerwerk.crypto.*} on top of {@link DefaultPolicy}. A malformed value
 * stops start-up with the offending property in the message: a typo in an algorithm id must never fall back to a
 * default silently.
 */
@Component
public class ConfiguredCryptoPolicy implements CryptoPolicy {

    private final Map<AlgorithmId, AlgorithmState> overrides = new EnumMap<>(AlgorithmId.class);
    private final Map<CryptoPurpose, PurposePolicy> purposes = new EnumMap<>(CryptoPurpose.class);

    public ConfiguredCryptoPolicy(CryptoProperties properties) {
        properties.getAlgorithmStates().forEach((key, value) -> {
            String property = "registerwerk.crypto.algorithm-states." + key;
            AlgorithmId algorithm = AlgorithmId.byId(key).orElseThrow(() ->
                    new IllegalArgumentException(property + ": unknown algorithm; known: " + knownAlgorithms()));
            overrides.put(algorithm, parseState(property, value));
        });
        for (CryptoPurpose purpose : CryptoPurpose.values()) {
            purposes.put(purpose, DefaultPolicy.of(purpose));
        }
        properties.getPurposes().forEach((key, value) -> {
            String property = "registerwerk.crypto.purposes." + key;
            CryptoPurpose purpose = CryptoPurpose.byId(key).orElseThrow(() ->
                    new IllegalArgumentException(property + ": unknown purpose; known: "
                            + Arrays.stream(CryptoPurpose.values()).map(CryptoPurpose::id).toList()));
            purposes.put(purpose, build(property, purpose, value));
        });
    }

    @Override
    public AlgorithmState state(AlgorithmId algorithm) {
        return overrides.getOrDefault(algorithm, algorithm.defaultState());
    }

    @Override
    public PurposePolicy purpose(CryptoPurpose purpose) {
        return purposes.get(purpose);
    }

    @Override
    public Map<AlgorithmId, AlgorithmState> overriddenStates() {
        Map<AlgorithmId, AlgorithmState> out = new LinkedHashMap<>();
        overrides.forEach((algorithm, state) -> {
            if (state != algorithm.defaultState()) {
                out.put(algorithm, state);
            }
        });
        return Map.copyOf(out);
    }

    private static PurposePolicy build(String property, CryptoPurpose purpose, CryptoProperties.Purpose configured) {
        PurposePolicy defaults = DefaultPolicy.of(purpose);
        List<AlgorithmId> produce = configured.getProduce() == null || configured.getProduce().isBlank()
                ? defaults.produce() : suite(property + ".produce", configured.getProduce());
        List<List<AlgorithmId>> accept = new ArrayList<>();
        if (configured.getAccept().isEmpty()) {
            accept.addAll(defaults.accept());
        } else {
            for (String text : configured.getAccept()) {
                accept.add(suite(property + ".accept", text));
            }
        }
        if (accept.stream().noneMatch(candidate -> Sets.same(candidate, produce))) {
            accept.add(produce);
        }
        int minPq = configured.getMinUnbrokenPqLegs() != null ? configured.getMinUnbrokenPqLegs()
                : defaults.minUnbrokenPostQuantumLegs();
        try {
            return new PurposePolicy(purpose, produce, accept, minPq);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(property + ": " + e.getMessage(), e);
        }
    }

    private static List<AlgorithmId> suite(String property, String text) {
        List<AlgorithmId> out = new ArrayList<>();
        for (String part : text.split("\\+")) {
            out.add(AlgorithmId.byId(part.trim()).orElseThrow(() -> new IllegalArgumentException(
                    property + ": unknown algorithm '" + part.trim() + "'; known: " + knownAlgorithms())));
        }
        return out;
    }

    private static AlgorithmState parseState(String property, String value) {
        try {
            return AlgorithmState.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(property + ": '" + value + "' is not one of "
                    + Arrays.toString(AlgorithmState.values()), e);
        }
    }

    private static String knownAlgorithms() {
        return String.join(", ", Arrays.stream(AlgorithmId.values()).map(AlgorithmId::id).toList());
    }

    private static final class Sets {
        static boolean same(List<AlgorithmId> a, List<AlgorithmId> b) {
            return a.size() == b.size() && a.containsAll(b) && b.containsAll(a);
        }
    }
}
