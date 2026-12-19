package de.makibytes.registerwerk.crypto.internal;

import java.lang.foreign.AddressLayout;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static de.makibytes.registerwerk.crypto.internal.Pkcs11Constants.CKF_OS_LOCKING_OK;
import static de.makibytes.registerwerk.crypto.internal.Pkcs11Constants.CKR_BUFFER_TOO_SMALL;
import static de.makibytes.registerwerk.crypto.internal.Pkcs11Constants.CKR_CRYPTOKI_ALREADY_INITIALIZED;
import static de.makibytes.registerwerk.crypto.internal.Pkcs11Constants.CKR_OK;
import static de.makibytes.registerwerk.crypto.internal.Pkcs11Constants.CKR_USER_ALREADY_LOGGED_IN;
import static de.makibytes.registerwerk.crypto.internal.Pkcs11Constants.CK_UNAVAILABLE_INFORMATION;

/**
 * A thin binding of the PKCS#11 function list through the Foreign Function and Memory API (JDK 22+), because
 * SunPKCS11 in JDK 25 does not know the PKCS#11 3.2 mechanisms (ML-DSA, SLH-DSA, ML-KEM). Only the functions the
 * signing backend needs are bound, all through {@code C_GetFunctionList}: the classic function list stays valid in
 * PKCS#11 3.2, and the 3.2 mechanisms are used through the ordinary {@code C_SignInit}/{@code C_Sign}.
 *
 * <p><b>LP64 only.</b> {@code CK_ULONG} is bound as 64 bits and the structures with natural alignment, which is the
 * ABI of Linux and macOS on x86-64 and AArch64. Windows (32-bit {@code CK_ULONG}, packed structures) is refused.
 *
 * <p>The library is never finalized: another component of the same process (SunPKCS11 for the wallet's EVM keys) may
 * use the same module, and {@code C_Finalize} would end its sessions too. For the same reason an already initialised
 * module is accepted.
 */
final class Cryptoki {

    private static final ValueLayout.OfLong ULONG = ValueLayout.JAVA_LONG;
    private static final AddressLayout PTR = ValueLayout.ADDRESS;
    private static final ValueLayout.OfByte BBOOL = ValueLayout.JAVA_BYTE;

    static final long MECHANISM_SIZE = 24;
    static final long ATTRIBUTE_SIZE = 24;
    private static final long TOKEN_INFO_SIZE = 208;
    private static final long INIT_ARGS_SIZE = 48;
    private static final int FUNCTION_COUNT = 68;

    // indices into CK_FUNCTION_LIST, after the 2-byte CK_VERSION padded to pointer alignment
    private static final int C_INITIALIZE = 0;
    private static final int C_GET_SLOT_LIST = 4;
    private static final int C_GET_TOKEN_INFO = 6;
    private static final int C_GET_MECHANISM_LIST = 7;
    private static final int C_OPEN_SESSION = 12;
    private static final int C_CLOSE_SESSION = 13;
    private static final int C_LOGIN = 18;
    private static final int C_DESTROY_OBJECT = 22;
    private static final int C_GET_ATTRIBUTE_VALUE = 24;
    private static final int C_FIND_OBJECTS_INIT = 26;
    private static final int C_FIND_OBJECTS = 27;
    private static final int C_FIND_OBJECTS_FINAL = 28;
    private static final int C_SIGN_INIT = 42;
    private static final int C_SIGN = 43;
    private static final int C_GENERATE_KEY_PAIR = 59;

    private final String library;
    private final MethodHandle initialize;
    private final MethodHandle getSlotList;
    private final MethodHandle getTokenInfo;
    private final MethodHandle getMechanismList;
    private final MethodHandle openSession;
    private final MethodHandle closeSession;
    private final MethodHandle login;
    private final MethodHandle destroyObject;
    private final MethodHandle getAttributeValue;
    private final MethodHandle findObjectsInit;
    private final MethodHandle findObjects;
    private final MethodHandle findObjectsFinal;
    private final MethodHandle signInit;
    private final MethodHandle sign;
    private final MethodHandle generateKeyPair;

    private Cryptoki(String library, MemorySegment functions) {
        this.library = library;
        Linker linker = Linker.nativeLinker();
        initialize = bind(linker, functions, C_INITIALIZE, PTR);
        getSlotList = bind(linker, functions, C_GET_SLOT_LIST, BBOOL, PTR, PTR);
        getTokenInfo = bind(linker, functions, C_GET_TOKEN_INFO, ULONG, PTR);
        getMechanismList = bind(linker, functions, C_GET_MECHANISM_LIST, ULONG, PTR, PTR);
        openSession = bind(linker, functions, C_OPEN_SESSION, ULONG, ULONG, PTR, PTR, PTR);
        closeSession = bind(linker, functions, C_CLOSE_SESSION, ULONG);
        login = bind(linker, functions, C_LOGIN, ULONG, ULONG, PTR, ULONG);
        destroyObject = bind(linker, functions, C_DESTROY_OBJECT, ULONG, ULONG);
        getAttributeValue = bind(linker, functions, C_GET_ATTRIBUTE_VALUE, ULONG, ULONG, PTR, ULONG);
        findObjectsInit = bind(linker, functions, C_FIND_OBJECTS_INIT, ULONG, PTR, ULONG);
        findObjects = bind(linker, functions, C_FIND_OBJECTS, ULONG, PTR, ULONG, PTR);
        findObjectsFinal = bind(linker, functions, C_FIND_OBJECTS_FINAL, ULONG);
        signInit = bind(linker, functions, C_SIGN_INIT, ULONG, PTR, ULONG);
        sign = bind(linker, functions, C_SIGN, ULONG, PTR, ULONG, PTR, PTR);
        generateKeyPair = bind(linker, functions, C_GENERATE_KEY_PAIR, ULONG, PTR, PTR, ULONG, PTR, ULONG, PTR, PTR);
    }

    /** Loads the module, resolves its function list and initialises it for multi-threaded use (OS locking). */
    static Cryptoki load(String library) {
        if (PTR.byteSize() != 8 || ULONG.byteSize() != 8
                || System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            throw new Pkcs11Exception("The PKCS#11 binding supports LP64 platforms (Linux, macOS) only");
        }
        if (library == null || library.isBlank() || !Files.isRegularFile(Path.of(library))) {
            throw new Pkcs11Exception("registerwerk.crypto.pkcs11.library must name a readable PKCS#11 module, not '"
                    + library + "'");
        }
        SymbolLookup lookup = SymbolLookup.libraryLookup(Path.of(library), Arena.global());
        MemorySegment getFunctionList = lookup.find("C_GetFunctionList").orElseThrow(() ->
                new Pkcs11Exception(library + " does not export C_GetFunctionList; it is not a PKCS#11 module"));
        MethodHandle gfl = Linker.nativeLinker().downcallHandle(getFunctionList, FunctionDescriptor.of(ULONG, PTR));
        MemorySegment functions;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(PTR);
            check("C_GetFunctionList", (long) invoke(gfl, out));
            functions = out.get(PTR, 0).reinterpret(PTR.byteSize() * (FUNCTION_COUNT + 1));
        }
        if (functions.equals(MemorySegment.NULL)) {
            throw new Pkcs11Exception(library + " returned no function list");
        }
        Cryptoki cryptoki = new Cryptoki(library, functions);
        cryptoki.initialize();
        return cryptoki;
    }

    private static MethodHandle bind(Linker linker, MemorySegment functions, int index, ValueLayout... args) {
        MemorySegment address = functions.get(PTR, PTR.byteSize() * (index + 1L));
        if (address.equals(MemorySegment.NULL)) {
            throw new Pkcs11Exception("The PKCS#11 module does not implement function #" + index);
        }
        return linker.downcallHandle(address, FunctionDescriptor.of(ULONG, args));
    }

    String library() {
        return library;
    }

    /** Initialises the module; an already initialised module (another component, or this binding) is accepted. */
    void initialize() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment args = arena.allocate(INIT_ARGS_SIZE, 8);
            args.set(ULONG, 32, CKF_OS_LOCKING_OK);
            long rv = (long) invoke(initialize, args);
            if (rv != CKR_CRYPTOKI_ALREADY_INITIALIZED) {
                check("C_Initialize", rv);
            }
        }
    }

    /** Slots with a token present. */
    long[] slots() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment count = arena.allocate(ULONG);
            check("C_GetSlotList", (long) invoke(getSlotList, (byte) 1, MemorySegment.NULL, count));
            long n = count.get(ULONG, 0);
            if (n == 0) {
                return new long[0];
            }
            MemorySegment list = arena.allocate(ULONG, n);
            check("C_GetSlotList", (long) invoke(getSlotList, (byte) 1, list, count));
            return list.asSlice(0, ULONG.byteSize() * count.get(ULONG, 0)).toArray(ULONG);
        }
    }

    record TokenInfo(String label, String manufacturer, String model, String serial) { }

    TokenInfo tokenInfo(long slot) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment info = arena.allocate(TOKEN_INFO_SIZE, 8);
            check("C_GetTokenInfo", (long) invoke(getTokenInfo, slot, info));
            return new TokenInfo(padded(info, 0, 32), padded(info, 32, 32), padded(info, 64, 16), padded(info, 80, 16));
        }
    }

    private static String padded(MemorySegment segment, long offset, int length) {
        byte[] bytes = segment.asSlice(offset, length).toArray(ValueLayout.JAVA_BYTE);
        return new String(bytes, StandardCharsets.UTF_8).strip();
    }

    long[] mechanisms(long slot) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment count = arena.allocate(ULONG);
            check("C_GetMechanismList", (long) invoke(getMechanismList, slot, MemorySegment.NULL, count));
            long n = count.get(ULONG, 0);
            if (n == 0) {
                return new long[0];
            }
            MemorySegment list = arena.allocate(ULONG, n);
            check("C_GetMechanismList", (long) invoke(getMechanismList, slot, list, count));
            return list.asSlice(0, ULONG.byteSize() * count.get(ULONG, 0)).toArray(ULONG);
        }
    }

    long openSession(long slot, long flags) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment handle = arena.allocate(ULONG);
            check("C_OpenSession", (long) invoke(openSession, slot, flags, MemorySegment.NULL, MemorySegment.NULL, handle));
            return handle.get(ULONG, 0);
        }
    }

    void closeSession(long session) {
        check("C_CloseSession", (long) invoke(closeSession, session));
    }

    void login(long session, long userType, char[] pin) {
        byte[] bytes = new String(pin).getBytes(StandardCharsets.UTF_8);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment p = arena.allocate(Math.max(1, bytes.length));
            MemorySegment.copy(bytes, 0, p, ValueLayout.JAVA_BYTE, 0, bytes.length);
            long rv = (long) invoke(login, session, userType, p, (long) bytes.length);
            p.fill((byte) 0);
            if (rv != CKR_USER_ALREADY_LOGGED_IN) {
                check("C_Login", rv);
            }
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    void destroyObject(long session, long object) {
        check("C_DestroyObject", (long) invoke(destroyObject, session, object));
    }

    /** Handles of the objects matching the template; at most {@code max}. */
    long[] findObjects(long session, Pkcs11Template template, int max) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment t = template.build(arena);
            check("C_FindObjectsInit", (long) invoke(findObjectsInit, session, t, (long) template.size()));
            try {
                MemorySegment handles = arena.allocate(ULONG, max);
                MemorySegment count = arena.allocate(ULONG);
                check("C_FindObjects", (long) invoke(findObjects, session, handles, (long) max, count));
                return handles.asSlice(0, ULONG.byteSize() * count.get(ULONG, 0)).toArray(ULONG);
            } finally {
                check("C_FindObjectsFinal", (long) invoke(findObjectsFinal, session));
            }
        }
    }

    /** The value of one attribute, or null when the token says it is unavailable (absent, sensitive or unknown). */
    byte[] attribute(long session, long object, long type) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment template = arena.allocate(ATTRIBUTE_SIZE, 8);
            template.set(ULONG, 0, type);
            template.set(PTR, 8, MemorySegment.NULL);
            template.set(ULONG, 16, 0L);
            long rv = (long) invoke(getAttributeValue, session, object, template, 1L);
            long length = template.get(ULONG, 16);
            if (rv != CKR_OK || length == CK_UNAVAILABLE_INFORMATION) {
                if (rv == Pkcs11Constants.CKR_ATTRIBUTE_SENSITIVE || rv == Pkcs11Constants.CKR_ATTRIBUTE_TYPE_INVALID
                        || length == CK_UNAVAILABLE_INFORMATION) {
                    return null;
                }
                check("C_GetAttributeValue", rv);
            }
            MemorySegment value = arena.allocate(Math.max(1, length), 8);
            template.set(PTR, 8, value);
            template.set(ULONG, 16, length);
            check("C_GetAttributeValue", (long) invoke(getAttributeValue, session, object, template, 1L));
            return value.asSlice(0, template.get(ULONG, 16)).toArray(ValueLayout.JAVA_BYTE);
        }
    }

    /** A {@code CK_ULONG} attribute, or null when unavailable. */
    Long ulongAttribute(long session, long object, long type) {
        byte[] value = attribute(session, object, type);
        if (value == null || value.length != ULONG.byteSize()) {
            return null;
        }
        return MemorySegment.ofArray(value).get(ValueLayout.JAVA_LONG_UNALIGNED, 0);
    }

    /** {@code C_SignInit} + {@code C_Sign} in one go, with the length query the standard prescribes. */
    byte[] sign(long session, long mechanism, long key, byte[] data) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment m = mechanism(arena, mechanism);
            check("C_SignInit", (long) invoke(signInit, session, m, key));
            MemorySegment in = arena.allocate(Math.max(1, data.length));
            MemorySegment.copy(data, 0, in, ValueLayout.JAVA_BYTE, 0, data.length);
            MemorySegment length = arena.allocate(ULONG);
            check("C_Sign", (long) invoke(sign, session, in, (long) data.length, MemorySegment.NULL, length));
            MemorySegment out = arena.allocate(Math.max(1, length.get(ULONG, 0)));
            long rv = (long) invoke(sign, session, in, (long) data.length, out, length);
            if (rv == CKR_BUFFER_TOO_SMALL) {
                out = arena.allocate(Math.max(1, length.get(ULONG, 0)));
                rv = (long) invoke(sign, session, in, (long) data.length, out, length);
            }
            check("C_Sign", rv);
            return out.asSlice(0, length.get(ULONG, 0)).toArray(ValueLayout.JAVA_BYTE);
        }
    }

    record KeyPair(long publicKey, long privateKey) { }

    KeyPair generateKeyPair(long session, long mechanism, Pkcs11Template publicTemplate, Pkcs11Template privateTemplate) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment m = mechanism(arena, mechanism);
            MemorySegment pub = publicTemplate.build(arena);
            MemorySegment priv = privateTemplate.build(arena);
            MemorySegment hPub = arena.allocate(ULONG);
            MemorySegment hPriv = arena.allocate(ULONG);
            check("C_GenerateKeyPair", (long) invoke(generateKeyPair, session, m, pub, (long) publicTemplate.size(),
                    priv, (long) privateTemplate.size(), hPub, hPriv));
            return new KeyPair(hPub.get(ULONG, 0), hPriv.get(ULONG, 0));
        }
    }

    /** A {@code CK_MECHANISM} without a parameter: the pure (non-pre-hash) variant with an empty context. */
    private static MemorySegment mechanism(Arena arena, long type) {
        MemorySegment m = arena.allocate(MECHANISM_SIZE, 8);
        m.set(ULONG, 0, type);
        m.set(PTR, 8, MemorySegment.NULL);
        m.set(ULONG, 16, 0L);
        return m;
    }

    static void check(String function, long rv) {
        if (rv != CKR_OK) {
            throw new Pkcs11Exception(function, rv);
        }
    }

    private static Object invoke(MethodHandle handle, Object... args) {
        try {
            return handle.invokeWithArguments(args);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new Pkcs11Exception("PKCS#11 call failed: " + t);
        }
    }

    /** Names the bound functions in function-list order, for the drill's comparison with the header. */
    static List<String> boundFunctions() {
        List<String> names = new ArrayList<>();
        for (var field : Cryptoki.class.getDeclaredFields()) {
            if (field.getName().startsWith("C_") && field.getType() == int.class) {
                try {
                    names.add(field.getInt(null) + ":" + field.getName());
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        return names;
    }
}
