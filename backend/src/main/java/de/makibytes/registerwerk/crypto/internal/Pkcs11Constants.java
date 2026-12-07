package de.makibytes.registerwerk.crypto.internal;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The PKCS#11 numbers the binding uses, as defined by PKCS#11 3.2 (OASIS). {@code Pkcs11TokenDrill} compares every
 * value here with the header of the token it runs against, so a typo cannot survive the drill.
 */
final class Pkcs11Constants {

    private Pkcs11Constants() {
    }

    // attributes
    static final long CKA_CLASS = 0x0L;
    static final long CKA_TOKEN = 0x1L;
    static final long CKA_PRIVATE = 0x2L;
    static final long CKA_LABEL = 0x3L;
    static final long CKA_VALUE = 0x11L;
    static final long CKA_KEY_TYPE = 0x100L;
    static final long CKA_ID = 0x102L;
    static final long CKA_SENSITIVE = 0x103L;
    static final long CKA_SIGN = 0x108L;
    static final long CKA_VERIFY = 0x10AL;
    static final long CKA_EXTRACTABLE = 0x162L;
    static final long CKA_EC_PARAMS = 0x180L;
    static final long CKA_EC_POINT = 0x181L;
    static final long CKA_PARAMETER_SET = 0x61DL;

    // object classes
    static final long CKO_PUBLIC_KEY = 2L;
    static final long CKO_PRIVATE_KEY = 3L;

    // key types
    static final long CKK_EC = 0x3L;
    static final long CKK_EC_EDWARDS = 0x40L;
    static final long CKK_ML_KEM = 0x49L;
    static final long CKK_ML_DSA = 0x4AL;
    static final long CKK_SLH_DSA = 0x4BL;

    // mechanisms
    static final long CKM_ML_KEM_KEY_PAIR_GEN = 0xFL;
    static final long CKM_ML_KEM = 0x17L;
    static final long CKM_ML_DSA_KEY_PAIR_GEN = 0x1CL;
    static final long CKM_ML_DSA = 0x1DL;
    static final long CKM_SLH_DSA_KEY_PAIR_GEN = 0x2DL;
    static final long CKM_SLH_DSA = 0x2EL;
    static final long CKM_EC_KEY_PAIR_GEN = 0x1040L;
    static final long CKM_ECDSA = 0x1041L;
    static final long CKM_ECDSA_SHA256 = 0x1044L;
    static final long CKM_ECDSA_SHA384 = 0x1045L;
    static final long CKM_EC_EDWARDS_KEY_PAIR_GEN = 0x1055L;
    static final long CKM_EDDSA = 0x1057L;

    // parameter sets
    static final long CKP_ML_DSA_44 = 1L;
    static final long CKP_ML_DSA_65 = 2L;
    static final long CKP_ML_DSA_87 = 3L;
    static final long CKP_SLH_DSA_SHA2_128S = 1L;
    static final long CKP_SLH_DSA_SHA2_192S = 5L;
    static final long CKP_SLH_DSA_SHA2_256S = 9L;

    // users, flags
    static final long CKU_USER = 1L;
    static final long CKF_RW_SESSION = 1L << 1;
    static final long CKF_SERIAL_SESSION = 1L << 2;
    static final long CKF_OS_LOCKING_OK = 1L << 1;

    /** CK_UNAVAILABLE_INFORMATION: (CK_ULONG) -1. */
    static final long CK_UNAVAILABLE_INFORMATION = -1L;

    // return values
    static final long CKR_OK = 0x0L;
    static final long CKR_HOST_MEMORY = 0x2L;
    static final long CKR_GENERAL_ERROR = 0x5L;
    static final long CKR_FUNCTION_FAILED = 0x6L;
    static final long CKR_ARGUMENTS_BAD = 0x7L;
    static final long CKR_ATTRIBUTE_SENSITIVE = 0x11L;
    static final long CKR_ATTRIBUTE_TYPE_INVALID = 0x12L;
    static final long CKR_ATTRIBUTE_VALUE_INVALID = 0x13L;
    static final long CKR_DATA_LEN_RANGE = 0x21L;
    static final long CKR_DEVICE_ERROR = 0x30L;
    static final long CKR_DEVICE_MEMORY = 0x31L;
    static final long CKR_DEVICE_REMOVED = 0x32L;
    static final long CKR_KEY_HANDLE_INVALID = 0x60L;
    static final long CKR_KEY_TYPE_INCONSISTENT = 0x63L;
    static final long CKR_KEY_FUNCTION_NOT_PERMITTED = 0x68L;
    static final long CKR_MECHANISM_INVALID = 0x70L;
    static final long CKR_MECHANISM_PARAM_INVALID = 0x71L;
    static final long CKR_OBJECT_HANDLE_INVALID = 0x82L;
    static final long CKR_OPERATION_ACTIVE = 0x90L;
    static final long CKR_OPERATION_NOT_INITIALIZED = 0x91L;
    static final long CKR_PIN_INCORRECT = 0xA0L;
    static final long CKR_PIN_LOCKED = 0xA4L;
    static final long CKR_SESSION_CLOSED = 0xB0L;
    static final long CKR_SESSION_COUNT = 0xB1L;
    static final long CKR_SESSION_HANDLE_INVALID = 0xB3L;
    static final long CKR_SIGNATURE_INVALID = 0xC0L;
    static final long CKR_TEMPLATE_INCOMPLETE = 0xD0L;
    static final long CKR_TEMPLATE_INCONSISTENT = 0xD1L;
    static final long CKR_TOKEN_NOT_PRESENT = 0xE0L;
    static final long CKR_TOKEN_WRITE_PROTECTED = 0xE2L;
    static final long CKR_USER_ALREADY_LOGGED_IN = 0x100L;
    static final long CKR_USER_NOT_LOGGED_IN = 0x101L;
    static final long CKR_USER_TYPE_INVALID = 0x103L;
    static final long CKR_DOMAIN_PARAMS_INVALID = 0x130L;
    static final long CKR_CURVE_NOT_SUPPORTED = 0x140L;
    static final long CKR_BUFFER_TOO_SMALL = 0x150L;
    static final long CKR_CRYPTOKI_NOT_INITIALIZED = 0x190L;
    static final long CKR_CRYPTOKI_ALREADY_INITIALIZED = 0x191L;

    private static final Map<Long, String> RV_NAMES = new HashMap<>();

    static {
        for (var field : Pkcs11Constants.class.getDeclaredFields()) {
            if (field.getName().startsWith("CKR_") && field.getType() == long.class) {
                try {
                    RV_NAMES.put(field.getLong(null), field.getName());
                } catch (IllegalAccessException e) {
                    throw new ExceptionInInitializerError(e);
                }
            }
        }
    }

    /** {@code CKR_PIN_INCORRECT (0xa0)}; a value without a name here is shown as hex only. */
    static String rvName(long rv) {
        String hex = "0x" + Long.toHexString(rv).toLowerCase(Locale.ROOT);
        String name = RV_NAMES.get(rv);
        return name == null ? hex : name + " (" + hex + ")";
    }

    /** Every named constant, for the drill's comparison with the token's header. */
    static Map<String, Long> all() {
        Map<String, Long> all = new HashMap<>();
        for (var field : Pkcs11Constants.class.getDeclaredFields()) {
            if (field.getName().startsWith("CK") && field.getType() == long.class
                    && !field.getName().equals("CK_UNAVAILABLE_INFORMATION")) {
                try {
                    all.put(field.getName(), field.getLong(null));
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        return all;
    }
}
