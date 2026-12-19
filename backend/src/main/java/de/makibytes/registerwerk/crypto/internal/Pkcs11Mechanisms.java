package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import org.bouncycastle.asn1.ASN1Encoding;
import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.DERSequence;
import org.bouncycastle.asn1.edec.EdECObjectIdentifiers;
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers;
import org.bouncycastle.asn1.sec.SECObjectIdentifiers;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers;

import java.io.IOException;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static de.makibytes.registerwerk.crypto.internal.Pkcs11Constants.*;

/**
 * Which PKCS#11 mechanisms implement an algorithm: the PKCS#11 3.2 numbers by default, overridable per algorithm for a
 * token that still uses vendor-defined ones ({@code registerwerk.crypto.pkcs11.mechanisms.<algorithm>.*}). Also turns
 * what a token returns into what the rest of the module verifies: public keys into SubjectPublicKeyInfo, ECDSA
 * {@code r||s} into DER.
 */
final class Pkcs11Mechanisms {

    /** Where the token keeps the public key bytes. */
    enum PublicValue { VALUE, EC_POINT }

    record Mechanism(AlgorithmId algorithm, long keyType, long keyGen, long sign, Long parameterSet, byte[] ecParams,
                     PublicValue publicValue, ASN1ObjectIdentifier spkiOid, ASN1ObjectIdentifier curve) {

        boolean ecdsa() {
            return curve != null;
        }
    }

    private static final byte[] ED25519_PARAMS = der(EdECObjectIdentifiers.id_Ed25519);

    private final Map<AlgorithmId, Mechanism> mechanisms = new EnumMap<>(AlgorithmId.class);

    Pkcs11Mechanisms(Map<String, Pkcs11Properties.MechanismOverride> overrides) {
        put(pq(AlgorithmId.ML_DSA_44, CKK_ML_DSA, CKM_ML_DSA_KEY_PAIR_GEN, CKM_ML_DSA, CKP_ML_DSA_44, NISTObjectIdentifiers.id_ml_dsa_44));
        put(pq(AlgorithmId.ML_DSA_65, CKK_ML_DSA, CKM_ML_DSA_KEY_PAIR_GEN, CKM_ML_DSA, CKP_ML_DSA_65, NISTObjectIdentifiers.id_ml_dsa_65));
        put(pq(AlgorithmId.ML_DSA_87, CKK_ML_DSA, CKM_ML_DSA_KEY_PAIR_GEN, CKM_ML_DSA, CKP_ML_DSA_87, NISTObjectIdentifiers.id_ml_dsa_87));
        put(pq(AlgorithmId.SLH_DSA_SHA2_128S, CKK_SLH_DSA, CKM_SLH_DSA_KEY_PAIR_GEN, CKM_SLH_DSA, CKP_SLH_DSA_SHA2_128S,
                NISTObjectIdentifiers.id_slh_dsa_sha2_128s));
        put(pq(AlgorithmId.SLH_DSA_SHA2_192S, CKK_SLH_DSA, CKM_SLH_DSA_KEY_PAIR_GEN, CKM_SLH_DSA, CKP_SLH_DSA_SHA2_192S,
                NISTObjectIdentifiers.id_slh_dsa_sha2_192s));
        put(pq(AlgorithmId.SLH_DSA_SHA2_256S, CKK_SLH_DSA, CKM_SLH_DSA_KEY_PAIR_GEN, CKM_SLH_DSA, CKP_SLH_DSA_SHA2_256S,
                NISTObjectIdentifiers.id_slh_dsa_sha2_256s));
        put(new Mechanism(AlgorithmId.ED25519, CKK_EC_EDWARDS, CKM_EC_EDWARDS_KEY_PAIR_GEN, CKM_EDDSA, null,
                ED25519_PARAMS, PublicValue.EC_POINT, EdECObjectIdentifiers.id_Ed25519, null));
        put(new Mechanism(AlgorithmId.ECDSA_P256, CKK_EC, CKM_EC_KEY_PAIR_GEN, CKM_ECDSA_SHA256, null,
                der(SECObjectIdentifiers.secp256r1), PublicValue.EC_POINT, X9ObjectIdentifiers.id_ecPublicKey,
                SECObjectIdentifiers.secp256r1));
        put(new Mechanism(AlgorithmId.ECDSA_P384, CKK_EC, CKM_EC_KEY_PAIR_GEN, CKM_ECDSA_SHA384, null,
                der(SECObjectIdentifiers.secp384r1), PublicValue.EC_POINT, X9ObjectIdentifiers.id_ecPublicKey,
                SECObjectIdentifiers.secp384r1));
        overrides.forEach((id, override) -> {
            AlgorithmId algorithm = AlgorithmId.byId(id).orElseThrow(() ->
                    new IllegalStateException("registerwerk.crypto.pkcs11.mechanisms: unknown algorithm '" + id + "'"));
            Mechanism base = mechanisms.get(algorithm);
            if (base == null) {
                throw new IllegalStateException("registerwerk.crypto.pkcs11.mechanisms: " + algorithm
                        + " is not an algorithm the PKCS#11 backend signs with");
            }
            put(new Mechanism(algorithm, number(override.getKeyType(), base.keyType()),
                    number(override.getKeyGen(), base.keyGen()), number(override.getSign(), base.sign()),
                    override.getParameterSet() == null || override.getParameterSet().isBlank() ? base.parameterSet()
                            : Long.valueOf(number(override.getParameterSet(), 0)),
                    base.ecParams(), base.publicValue(), base.spkiOid(), base.curve()));
        });
    }

    private static Mechanism pq(AlgorithmId algorithm, long keyType, long keyGen, long sign, long parameterSet,
                                ASN1ObjectIdentifier oid) {
        return new Mechanism(algorithm, keyType, keyGen, sign, parameterSet, null, PublicValue.VALUE, oid, null);
    }

    private void put(Mechanism mechanism) {
        mechanisms.put(mechanism.algorithm(), mechanism);
    }

    private static long number(String value, long fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String v = value.trim().toLowerCase(Locale.ROOT);
        try {
            return v.startsWith("0x") ? Long.parseUnsignedLong(v.substring(2), 16) : Long.parseUnsignedLong(v);
        } catch (NumberFormatException e) {
            throw new IllegalStateException("registerwerk.crypto.pkcs11.mechanisms: '" + value + "' is not a number", e);
        }
    }

    Optional<Mechanism> of(AlgorithmId algorithm) {
        return Optional.ofNullable(mechanisms.get(algorithm));
    }

    Map<AlgorithmId, Mechanism> all() {
        return Map.copyOf(mechanisms);
    }

    /** The SubjectPublicKeyInfo of a public key as the token returned it. */
    static byte[] spki(Mechanism mechanism, byte[] tokenValue) {
        try {
            if (mechanism.publicValue() == PublicValue.VALUE) {
                return new SubjectPublicKeyInfo(new AlgorithmIdentifier(mechanism.spkiOid()), tokenValue).getEncoded(ASN1Encoding.DER);
            }
            byte[] point = unwrapOctetString(tokenValue);
            AlgorithmIdentifier id = mechanism.curve() == null ? new AlgorithmIdentifier(mechanism.spkiOid())
                    : new AlgorithmIdentifier(mechanism.spkiOid(), mechanism.curve());
            return new SubjectPublicKeyInfo(id, point).getEncoded(ASN1Encoding.DER);
        } catch (IOException e) {
            throw new Pkcs11Exception("Cannot encode the " + mechanism.algorithm() + " public key: " + e.getMessage());
        }
    }

    /**
     * {@code CKA_EC_POINT} is a DER OCTET STRING in PKCS#11; some tokens return the bare point. A value that is a
     * well-formed OCTET STRING of exactly its own length is unwrapped, anything else is taken as the bare point.
     */
    static byte[] unwrapOctetString(byte[] value) {
        if (value.length >= 2 && value[0] == 0x04) {
            int length = value[1] & 0xFF;
            int header = 2;
            if (length == 0x81 && value.length >= 3) {
                length = value[2] & 0xFF;
                header = 3;
            } else if (length > 0x7F) {
                return value;
            }
            if (header + length == value.length) {
                return Arrays.copyOfRange(value, header, value.length);
            }
        }
        return value;
    }

    /** PKCS#11 ECDSA signatures are {@code r||s}; the JCA verifier reads DER. */
    static byte[] ecdsaToDer(byte[] raw) {
        if (raw.length == 0 || raw.length % 2 != 0) {
            throw new Pkcs11Exception("An ECDSA signature from the token has an odd length (" + raw.length + ")");
        }
        int half = raw.length / 2;
        try {
            return new DERSequence(new ASN1Integer[]{
                    new ASN1Integer(new BigInteger(1, Arrays.copyOfRange(raw, 0, half))),
                    new ASN1Integer(new BigInteger(1, Arrays.copyOfRange(raw, half, raw.length)))})
                    .getEncoded(ASN1Encoding.DER);
        } catch (IOException e) {
            throw new Pkcs11Exception("Cannot encode an ECDSA signature: " + e.getMessage());
        }
    }

    private static byte[] der(ASN1ObjectIdentifier oid) {
        try {
            return oid.getEncoded(ASN1Encoding.DER);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
