package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

import static de.makibytes.registerwerk.crypto.internal.Pkcs11Constants.*;

/**
 * The configured token: one module, one slot, one login that stays open for the life of the process. Every operation
 * runs in its own short session (PKCS#11 sessions are not safe for concurrent operations), and keys are looked up by
 * their RFC 7512 reference each time, so handles are never cached across sessions. When the token was reset,
 * logged out or replaced, the login is reopened once and the operation retried.
 */
@Component
class Pkcs11Token {

    private static final Logger log = LoggerFactory.getLogger(Pkcs11Token.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    /** Width of {@code crypto_key.key_ref}. */
    private static final int MAX_KEY_REF = 512;

    private final Pkcs11Properties properties;
    private final Pkcs11Mechanisms mechanisms;
    private volatile Login login;

    /** The library, the slot, and the session that keeps the user logged in. */
    private record Login(Cryptoki cryptoki, long slot, Cryptoki.TokenInfo info, long anchor) { }

    Pkcs11Token(Pkcs11Properties properties) {
        this.properties = properties;
        this.mechanisms = new Pkcs11Mechanisms(properties.getMechanisms());
    }

    boolean enabled() {
        return properties.isEnabled();
    }

    Pkcs11Mechanisms mechanisms() {
        return mechanisms;
    }

    Cryptoki.TokenInfo info() {
        return login().info();
    }

    /** Mechanisms the token reports for its slot. */
    Set<Long> supportedMechanisms() {
        return run(false, (cryptoki, session, slot) -> {
            Set<Long> out = new LinkedHashSet<>();
            for (long m : cryptoki.mechanisms(slot)) {
                out.add(m);
            }
            return out;
        });
    }

    /** Signs with the private key the reference names; the key must be of the algorithm's key type and parameter set. */
    byte[] sign(Pkcs11Uri key, AlgorithmId algorithm, byte[] message) {
        Pkcs11Mechanisms.Mechanism mechanism = mechanism(algorithm);
        return run(false, (cryptoki, session, slot) -> {
            long handle = findPrivateKey(cryptoki, session, key, mechanism);
            byte[] signature = cryptoki.sign(session, mechanism.sign(), handle, message);
            return mechanism.ecdsa() ? Pkcs11Mechanisms.ecdsaToDer(signature) : signature;
        });
    }

    /** Checks that the reference names exactly one private key of the right type, without using it. */
    void requireKey(Pkcs11Uri key, AlgorithmId algorithm) {
        Pkcs11Mechanisms.Mechanism mechanism = mechanism(algorithm);
        run(false, (cryptoki, session, slot) -> findPrivateKey(cryptoki, session, key, mechanism));
    }

    record Generated(Pkcs11Uri reference, byte[] spki) { }

    /**
     * Makes a key pair inside the token: the private key is a token object, private, sensitive and not extractable, and
     * can only sign. Label = the key id, id = 16 random bytes.
     */
    Generated generate(String label, AlgorithmId algorithm) {
        Pkcs11Mechanisms.Mechanism mechanism = mechanism(algorithm);
        byte[] id = new byte[16];
        RANDOM.nextBytes(id);
        byte[] labelBytes = label.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Pkcs11Uri reference = new Pkcs11Uri(login().info().label(), label, id);
        if (reference.format().length() > MAX_KEY_REF) {
            throw new Pkcs11Exception("The key reference " + reference + " is longer than " + MAX_KEY_REF
                    + " characters; use a shorter key id");
        }
        return run(true, (cryptoki, session, slot) -> {
            Pkcs11Template pub = new Pkcs11Template()
                    .ulong(CKA_CLASS, CKO_PUBLIC_KEY).ulong(CKA_KEY_TYPE, mechanism.keyType())
                    .bool(CKA_TOKEN, true).bool(CKA_VERIFY, true)
                    .bytes(CKA_LABEL, labelBytes).bytes(CKA_ID, id);
            Pkcs11Template priv = new Pkcs11Template()
                    .ulong(CKA_CLASS, CKO_PRIVATE_KEY).ulong(CKA_KEY_TYPE, mechanism.keyType())
                    .bool(CKA_TOKEN, true).bool(CKA_PRIVATE, true).bool(CKA_SENSITIVE, true)
                    .bool(CKA_EXTRACTABLE, false).bool(CKA_SIGN, true)
                    .bytes(CKA_LABEL, labelBytes).bytes(CKA_ID, id);
            if (mechanism.parameterSet() != null) {
                pub.ulong(CKA_PARAMETER_SET, mechanism.parameterSet());
            }
            if (mechanism.ecParams() != null) {
                pub.bytes(CKA_EC_PARAMS, mechanism.ecParams());
            }
            Cryptoki.KeyPair pair = cryptoki.generateKeyPair(session, mechanism.keyGen(), pub, priv);
            long attribute = mechanism.publicValue() == Pkcs11Mechanisms.PublicValue.VALUE ? CKA_VALUE : CKA_EC_POINT;
            byte[] value = cryptoki.attribute(session, pair.publicKey(), attribute);
            if (value == null) {
                destroyQuietly(cryptoki, session, pair.publicKey());
                destroyQuietly(cryptoki, session, pair.privateKey());
                throw new Pkcs11Exception("The token generated a " + algorithm + " key but does not return its public key");
            }
            return new Generated(reference, Pkcs11Mechanisms.spki(mechanism, value));
        });
    }

    /** Removes the private and public key objects a reference names (both share label and id). */
    void destroy(Pkcs11Uri key) {
        run(true, (cryptoki, session, slot) -> {
            for (long objectClass : new long[]{CKO_PRIVATE_KEY, CKO_PUBLIC_KEY}) {
                for (long handle : cryptoki.findObjects(session, template(key, objectClass), 4)) {
                    destroyQuietly(cryptoki, session, handle);
                }
            }
            return null;
        });
    }

    private static void destroyQuietly(Cryptoki cryptoki, long session, long handle) {
        try {
            cryptoki.destroyObject(session, handle);
        } catch (Pkcs11Exception e) {
            log.warn("PKCS#11: could not remove object {}: {}", handle, e.getMessage());
        }
    }

    private Pkcs11Mechanisms.Mechanism mechanism(AlgorithmId algorithm) {
        return mechanisms.of(algorithm).orElseThrow(() ->
                new Pkcs11Exception("The PKCS#11 backend does not sign with " + algorithm));
    }

    private long findPrivateKey(Cryptoki cryptoki, long session, Pkcs11Uri key, Pkcs11Mechanisms.Mechanism mechanism) {
        String tokenLabel = login().info().label();
        if (key.token() != null && !key.token().equals(tokenLabel)) {
            throw new Pkcs11Exception("Key " + key + " is on token '" + key.token() + "', but this deployment uses token '"
                    + tokenLabel + "'");
        }
        long[] found = cryptoki.findObjects(session, template(key, CKO_PRIVATE_KEY), 2);
        if (found.length == 0) {
            throw new Pkcs11Exception("No private key " + key + " on token '" + tokenLabel + "'");
        }
        if (found.length > 1) {
            throw new Pkcs11Exception("More than one private key matches " + key + "; name it by label and id");
        }
        Long keyType = cryptoki.ulongAttribute(session, found[0], CKA_KEY_TYPE);
        if (keyType == null || keyType != mechanism.keyType()) {
            throw new Pkcs11Exception("Key " + key + " is not a " + mechanism.algorithm() + " key (key type "
                    + (keyType == null ? "unknown" : "0x" + Long.toHexString(keyType)) + ")");
        }
        if (mechanism.parameterSet() != null) {
            Long set = cryptoki.ulongAttribute(session, found[0], CKA_PARAMETER_SET);
            if (set != null && !set.equals(mechanism.parameterSet())) {
                throw new Pkcs11Exception("Key " + key + " has parameter set " + set + ", not the one of "
                        + mechanism.algorithm() + " (" + mechanism.parameterSet() + ")");
            }
        }
        return found[0];
    }

    private static Pkcs11Template template(Pkcs11Uri key, long objectClass) {
        Pkcs11Template t = new Pkcs11Template().ulong(CKA_CLASS, objectClass);
        if (key.object() != null && !key.object().isEmpty()) {
            t.bytes(CKA_LABEL, key.object().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        if (key.id() != null && key.id().length > 0) {
            t.bytes(CKA_ID, key.id());
        }
        return t;
    }

    @FunctionalInterface
    private interface Work<T> {
        T run(Cryptoki cryptoki, long session, long slot);
    }

    private <T> T run(boolean readWrite, Work<T> work) {
        try {
            return once(readWrite, work);
        } catch (Pkcs11Exception e) {
            if (!e.sessionLost()) {
                throw e;
            }
            log.warn("PKCS#11: {}; logging in again", e.getMessage());
            synchronized (this) {
                login = null;
            }
            return once(readWrite, work);
        }
    }

    private <T> T once(boolean readWrite, Work<T> work) {
        Login current = login();
        long session = current.cryptoki().openSession(current.slot(),
                CKF_SERIAL_SESSION | (readWrite ? CKF_RW_SESSION : 0));
        try {
            return work.run(current.cryptoki(), session, current.slot());
        } finally {
            try {
                current.cryptoki().closeSession(session);
            } catch (Pkcs11Exception e) {
                log.debug("PKCS#11: closing session: {}", e.getMessage());
            }
        }
    }

    private Login login() {
        Login current = login;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (login == null) {
                login = open();
            }
            return login;
        }
    }

    private Login open() {
        if (!properties.isEnabled()) {
            throw new Pkcs11Exception("PKCS#11 signing is not enabled (registerwerk.crypto.pkcs11.enabled)");
        }
        if (properties.getPin().isEmpty()) {
            throw new Pkcs11Exception("REGISTERWERK_CRYPTO_PKCS11_PIN must be set when PKCS#11 signing is enabled");
        }
        Cryptoki cryptoki = CRYPTOKI.computeIfAbsent(properties.getLibrary(), Cryptoki::load);
        cryptoki.initialize(); // again after a C_Finalize by another component of the process
        long slot = -1;
        Cryptoki.TokenInfo info = null;
        StringBuilder seen = new StringBuilder();
        for (long candidate : cryptoki.slots()) {
            Cryptoki.TokenInfo candidateInfo = cryptoki.tokenInfo(candidate);
            seen.append(seen.isEmpty() ? "" : ", ").append('\'').append(candidateInfo.label()).append('\'');
            boolean wanted = properties.getTokenLabel().isEmpty() || properties.getTokenLabel().equals(candidateInfo.label());
            if (wanted) {
                if (slot >= 0) {
                    throw new Pkcs11Exception("More than one token matches; set registerwerk.crypto.pkcs11.token-label "
                            + "(tokens: " + seen + ")");
                }
                slot = candidate;
                info = candidateInfo;
            }
        }
        if (slot < 0) {
            throw new Pkcs11Exception("No token " + (properties.getTokenLabel().isEmpty() ? "" : "'"
                    + properties.getTokenLabel() + "' ") + "in " + cryptoki.library() + " (tokens: " + seen + ")");
        }
        long anchor = cryptoki.openSession(slot, CKF_SERIAL_SESSION);
        char[] pin = properties.getPin().toCharArray();
        try {
            cryptoki.login(anchor, CKU_USER, pin);
        } catch (Pkcs11Exception e) {
            try {
                cryptoki.closeSession(anchor);
            } catch (Pkcs11Exception ignored) {
                // the login failure is the error worth reporting
            }
            throw e;
        } finally {
            Arrays.fill(pin, '\0');
        }
        log.info("PKCS#11: logged in to token '{}' ({} {}) through {}", info.label(), info.manufacturer(), info.model(),
                cryptoki.library());
        return new Login(cryptoki, slot, info, anchor);
    }

    /** One binding per module path for the life of the JVM: a module is loaded and initialised once. */
    private static final java.util.concurrent.ConcurrentMap<String, Cryptoki> CRYPTOKI =
            new java.util.concurrent.ConcurrentHashMap<>();
}
