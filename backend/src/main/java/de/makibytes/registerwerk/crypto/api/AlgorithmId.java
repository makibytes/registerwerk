package de.makibytes.registerwerk.crypto.api;

import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Every algorithm Registerwerk can name in a policy or in a stored artefact. The {@link #id()} is the stable string
 * used in configuration and text formats; the {@link #code()} is the 16-bit number used in binary formats. Neither may
 * ever change or be reused.
 *
 * <p>An algorithm with no {@link #jcaName()} is listed because a chain or a standard dictates it (secp256k1, the
 * STARK curve, Falcon on Solana, Keccak): policy, capability tables and the break switch must be able to name it, but
 * the software backend does not implement it.
 */
public enum AlgorithmId {

    // ── signatures: classical ────────────────────────────────────────────────────────────────────────────────
    ED25519("ed25519", 0x0001, Kind.SIGNATURE, Family.ECC, "Ed25519", null, 64, AlgorithmState.ACCEPTED),
    ECDSA_P256("ecdsa-p256", 0x0002, Kind.SIGNATURE, Family.ECC, "SHA256withECDSA", null, 72, AlgorithmState.ACCEPTED),
    ECDSA_P384("ecdsa-p384", 0x0003, Kind.SIGNATURE, Family.ECC, "SHA384withECDSA", null, 104, AlgorithmState.ACCEPTED),
    /** Dictated by Ethereum and compatible chains. */
    ECDSA_SECP256K1("ecdsa-secp256k1", 0x0004, Kind.SIGNATURE, Family.ECC, null, null, 72, AlgorithmState.ACCEPTED),
    /** Dictated by Starknet's account class. */
    STARK_ECDSA("stark-ecdsa", 0x0005, Kind.SIGNATURE, Family.ECC, null, null, 64, AlgorithmState.ACCEPTED),
    RSA_PKCS1_SHA256("rsa-pkcs1-sha256", 0x0006, Kind.SIGNATURE, Family.RSA, "SHA256withRSA", null, 512,
            AlgorithmState.ACCEPTED),

    // ── signatures: lattice (FIPS 204, FN-DSA) ───────────────────────────────────────────────────────────────
    ML_DSA_44("ml-dsa-44", 0x0101, Kind.SIGNATURE, Family.LATTICE, "ML-DSA-44", null, 2420, AlgorithmState.ACCEPTED),
    ML_DSA_65("ml-dsa-65", 0x0102, Kind.SIGNATURE, Family.LATTICE, "ML-DSA-65", null, 3309, AlgorithmState.RECOMMENDED),
    ML_DSA_87("ml-dsa-87", 0x0103, Kind.SIGNATURE, Family.LATTICE, "ML-DSA-87", null, 4627, AlgorithmState.ACCEPTED),
    /** Falcon / FN-DSA: Solana's chosen scheme. Listed for policy and capability tables; not implemented here. */
    FALCON_512("falcon-512", 0x0111, Kind.SIGNATURE, Family.LATTICE, null, null, 666, AlgorithmState.ACCEPTED),
    FALCON_1024("falcon-1024", 0x0112, Kind.SIGNATURE, Family.LATTICE, null, null, 1280, AlgorithmState.ACCEPTED),

    // ── signatures: hash-based (FIPS 205) ────────────────────────────────────────────────────────────────────
    SLH_DSA_SHA2_128S("slh-dsa-sha2-128s", 0x0201, Kind.SIGNATURE, Family.HASH_BASED, "SLH-DSA-SHA2-128S", "BC",
            7856, AlgorithmState.RECOMMENDED),
    SLH_DSA_SHA2_192S("slh-dsa-sha2-192s", 0x0202, Kind.SIGNATURE, Family.HASH_BASED, "SLH-DSA-SHA2-192S", "BC",
            16224, AlgorithmState.ACCEPTED),
    SLH_DSA_SHA2_256S("slh-dsa-sha2-256s", 0x0203, Kind.SIGNATURE, Family.HASH_BASED, "SLH-DSA-SHA2-256S", "BC",
            29792, AlgorithmState.ACCEPTED),

    // ── digests ──────────────────────────────────────────────────────────────────────────────────────────────
    SHA_256("sha256", 0x1001, Kind.DIGEST, Family.HASH, "SHA-256", null, 32, AlgorithmState.ACCEPTED),
    SHA_384("sha384", 0x1002, Kind.DIGEST, Family.HASH, "SHA-384", null, 48, AlgorithmState.RECOMMENDED),
    SHA_512("sha512", 0x1003, Kind.DIGEST, Family.HASH, "SHA-512", null, 64, AlgorithmState.ACCEPTED),
    SHA3_256("sha3-256", 0x1004, Kind.DIGEST, Family.HASH, "SHA3-256", null, 32, AlgorithmState.ACCEPTED),
    SHA3_384("sha3-384", 0x1005, Kind.DIGEST, Family.HASH, "SHA3-384", null, 48, AlgorithmState.ACCEPTED),
    /** Dictated by the EVM. */
    KECCAK_256("keccak-256", 0x1010, Kind.DIGEST, Family.HASH, null, null, 32, AlgorithmState.ACCEPTED),

    // ── message authentication ───────────────────────────────────────────────────────────────────────────────
    HMAC_SHA256("hmac-sha256", 0x2001, Kind.MAC, Family.SYMMETRIC, "HmacSHA256", null, 32, AlgorithmState.ACCEPTED),
    HMAC_SHA384("hmac-sha384", 0x2002, Kind.MAC, Family.SYMMETRIC, "HmacSHA384", null, 48, AlgorithmState.ACCEPTED),
    HMAC_SHA512("hmac-sha512", 0x2003, Kind.MAC, Family.SYMMETRIC, "HmacSHA512", null, 64, AlgorithmState.RECOMMENDED),
    /**
     * For TOTP, where authenticator apps (RFC 6238) leave no choice. HMAC does not depend on SHA-1's collision
     * resistance, so this is not deprecated by default; an operator who wants a signal can declare it.
     */
    HMAC_SHA1("hmac-sha1", 0x2010, Kind.MAC, Family.SYMMETRIC, "HmacSHA1", null, 20, AlgorithmState.ACCEPTED),

    // ── authenticated encryption ─────────────────────────────────────────────────────────────────────────────
    AES_256_GCM("aes-256-gcm", 0x3001, Kind.AEAD, Family.SYMMETRIC, "AES/GCM/NoPadding", null, 0,
            AlgorithmState.RECOMMENDED),
    /** The second AEAD, so that a change of cipher is a configuration change and not a code change. */
    CHACHA20_POLY1305("chacha20-poly1305", 0x3002, Kind.AEAD, Family.SYMMETRIC, "ChaCha20-Poly1305", null, 0,
            AlgorithmState.ACCEPTED),

    // ── key encapsulation ────────────────────────────────────────────────────────────────────────────────────
    ML_KEM_768("ml-kem-768", 0x4001, Kind.KEM, Family.LATTICE, "ML-KEM-768", null, 0, AlgorithmState.RECOMMENDED),
    /** X25519 and ML-KEM-768 combined, as TLS 1.3 negotiates it (X25519MLKEM768). */
    X25519_ML_KEM_768("x25519-ml-kem-768", 0x4002, Kind.KEM, Family.HYBRID, null, null, 0, AlgorithmState.RECOMMENDED);

    /** What an algorithm does. A purpose accepts only algorithms of its own kind. */
    public enum Kind { SIGNATURE, DIGEST, MAC, AEAD, KEM }

    /** The mathematical family, which decides whether a quantum computer threatens it. */
    public enum Family {
        ECC(false), RSA(false), LATTICE(true), HASH_BASED(true), SYMMETRIC(true), HASH(true), HYBRID(true);

        private final boolean quantumResistant;

        Family(boolean quantumResistant) {
            this.quantumResistant = quantumResistant;
        }
    }

    private static final Map<String, AlgorithmId> BY_ID =
            Arrays.stream(values()).collect(Collectors.toUnmodifiableMap(AlgorithmId::id, Function.identity()));
    private static final Map<String, AlgorithmId> BY_NORMALIZED =
            Arrays.stream(values()).collect(Collectors.toUnmodifiableMap(a -> normalize(a.id), Function.identity()));
    private static final Map<Integer, AlgorithmId> BY_CODE =
            Arrays.stream(values()).collect(Collectors.toUnmodifiableMap(AlgorithmId::code, Function.identity()));

    private final String id;
    private final int code;
    private final Kind kind;
    private final Family family;
    private final String jcaName;
    private final String jcaProvider;
    private final int maxOutputBytes;
    private final AlgorithmState defaultState;

    AlgorithmId(String id, int code, Kind kind, Family family, String jcaName, String jcaProvider,
                int maxOutputBytes, AlgorithmState defaultState) {
        this.id = id;
        this.code = code;
        this.kind = kind;
        this.family = family;
        this.jcaName = jcaName;
        this.jcaProvider = jcaProvider;
        this.maxOutputBytes = maxOutputBytes;
        this.defaultState = defaultState;
    }

    /** Stable text identifier, e.g. {@code ml-dsa-65}. */
    public String id() { return id; }

    /** Stable 16-bit identifier for binary formats. */
    public int code() { return code; }

    public Kind kind() { return kind; }

    public Family family() { return family; }

    /** The JCA algorithm name, or null when the software backend does not implement the algorithm. */
    public String jcaName() { return jcaName; }

    /** The JCA provider that has to supply it, or null for the JDK's own. */
    public String jcaProvider() { return jcaProvider; }

    /** Signatures: the longest encoding. Digests and MACs: the output length. Otherwise 0. */
    public int maxOutputBytes() { return maxOutputBytes; }

    public AlgorithmState defaultState() { return defaultState; }

    public boolean quantumResistant() { return family.quantumResistant; }

    public boolean softwareSupported() { return jcaName != null; }

    public static Optional<AlgorithmId> byId(String id) {
        return Optional.ofNullable(id == null ? null : BY_NORMALIZED.get(normalize(id)));
    }

    /**
     * Lower case with everything but letters and digits removed, so {@code ml-dsa-65}, {@code ML_DSA_65} and
     * {@code ml.dsa.65} (what an environment variable name turns into) are the same key.
     */
    public static String normalize(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            if (Character.isLetterOrDigit(c)) {
                out.append(Character.toLowerCase(c));
            }
        }
        return out.toString();
    }

    public static Optional<AlgorithmId> byCode(int code) {
        return Optional.ofNullable(BY_CODE.get(code));
    }

    /** Like {@link #byId} but names the offending value and the valid ones. */
    public static AlgorithmId parse(String id) {
        return byId(id).orElseThrow(() -> new IllegalArgumentException(
                "Unknown algorithm '" + id + "'; known: " + String.join(", ", BY_ID.keySet().stream().sorted().toList())));
    }

    @Override
    public String toString() {
        return id;
    }
}
