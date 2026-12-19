package de.makibytes.registerwerk.crypto.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code registerwerk.crypto.*}. Every key is optional: an absent purpose uses {@link DefaultPolicy}.
 *
 * <pre>
 * registerwerk.crypto.algorithm-states.ed25519=BROKEN
 * registerwerk.crypto.purposes.audit-row.produce=ml-dsa-65+slh-dsa-sha2-128s
 * registerwerk.crypto.purposes.audit-row.accept=ml-dsa-65+slh-dsa-sha2-128s,ed25519+ml-dsa-65
 * registerwerk.crypto.purposes.audit-row.min-unbroken-pq-legs=1
 * </pre>
 *
 * <p>A suite is written {@code a+b}: the algorithms that together protect one artefact. Keys match without regard to
 * case, dashes, dots and underscores, so the same setting works as an environment variable.
 */
@Component
@ConfigurationProperties(prefix = "registerwerk.crypto")
public class CryptoProperties {

    /** Algorithm id → {@code RECOMMENDED | ACCEPTED | DEPRECATED | BROKEN}. */
    private Map<String, String> algorithmStates = new LinkedHashMap<>();

    /** Purpose id → settings. */
    private Map<String, Purpose> purposes = new LinkedHashMap<>();

    /**
     * Format of newly written secret envelopes: {@code v2} (self-describing, default) or {@code v1}. During a rolling
     * upgrade from a build that only reads {@code enc:v1:}, run {@code v1} until every node has the new build, then
     * switch to {@code v2}; the re-wrap job converts the stored values.
     */
    private String envelopeWriteFormat = "v2";

    /** Break-glass windows for algorithms declared BROKEN. */
    private BreakGlass breakGlass = new BreakGlass();

    public BreakGlass getBreakGlass() { return breakGlass; }

    public void setBreakGlass(BreakGlass breakGlass) { this.breakGlass = breakGlass; }

    /** How long an administrator may let a BROKEN algorithm keep signing on chain, for example to freeze tokens. */
    public static class BreakGlass {

        /** Length of a window when the request names none. */
        private int defaultMinutes = 60;

        /** The longest window a request may ask for. */
        private int maxMinutes = 1440;

        public int getDefaultMinutes() { return defaultMinutes; }

        public void setDefaultMinutes(int defaultMinutes) { this.defaultMinutes = defaultMinutes; }

        public int getMaxMinutes() { return maxMinutes; }

        public void setMaxMinutes(int maxMinutes) { this.maxMinutes = maxMinutes; }
    }

    public Map<String, String> getAlgorithmStates() { return algorithmStates; }

    public void setAlgorithmStates(Map<String, String> algorithmStates) { this.algorithmStates = algorithmStates; }

    public Map<String, Purpose> getPurposes() { return purposes; }

    public String getEnvelopeWriteFormat() { return envelopeWriteFormat; }

    public void setEnvelopeWriteFormat(String envelopeWriteFormat) { this.envelopeWriteFormat = envelopeWriteFormat; }

    /** The configured format; anything but {@code v1} or {@code v2} is a configuration error. */
    public de.makibytes.registerwerk.crypto.api.EnvelopeCipher.Format envelopeFormat() {
        String wanted = envelopeWriteFormat == null ? "v2" : envelopeWriteFormat.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (wanted) {
            case "v1" -> de.makibytes.registerwerk.crypto.api.EnvelopeCipher.Format.V1;
            case "v2", "" -> de.makibytes.registerwerk.crypto.api.EnvelopeCipher.Format.V2;
            default -> throw new IllegalStateException("registerwerk.crypto.envelope-write-format must be v1 or v2, not '"
                    + envelopeWriteFormat + "'");
        };
    }

    public void setPurposes(Map<String, Purpose> purposes) { this.purposes = purposes; }

    public static class Purpose {

        /** The suite new artefacts are made with, e.g. {@code ed25519+ml-dsa-65}. */
        private String produce;

        /** Every suite a verifier takes; the produce suite is added when it is missing. */
        private List<String> accept = new ArrayList<>();

        /** Signatures only: unbroken quantum-resistant legs a signature needs to count as evidence. */
        private Integer minUnbrokenPqLegs;

        public String getProduce() { return produce; }

        public void setProduce(String produce) { this.produce = produce; }

        public List<String> getAccept() { return accept; }

        public void setAccept(List<String> accept) { this.accept = accept; }

        public Integer getMinUnbrokenPqLegs() { return minUnbrokenPqLegs; }

        public void setMinUnbrokenPqLegs(Integer minUnbrokenPqLegs) { this.minUnbrokenPqLegs = minUnbrokenPqLegs; }
    }
}
