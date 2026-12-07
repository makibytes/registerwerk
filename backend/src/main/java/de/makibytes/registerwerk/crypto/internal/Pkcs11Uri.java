package de.makibytes.registerwerk.crypto.internal;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The part of RFC 7512 ({@code pkcs11:token=...;object=...;id=%01%02;type=private}) that names one private key on one
 * token. The PIN never travels in a key reference: {@code pin-value} and {@code pin-source} are refused, as are query
 * attributes ({@code ?module-path=...}); the module and PIN come from configuration only.
 */
record Pkcs11Uri(String token, String object, byte[] id) {

    private static final Set<String> ALLOWED = Set.of("token", "object", "id", "type", "manufacturer", "model", "serial");

    Pkcs11Uri {
        if ((object == null || object.isEmpty()) && (id == null || id.length == 0)) {
            throw new IllegalArgumentException("A PKCS#11 key reference names the key by object (label) or id");
        }
        id = id == null ? null : id.clone();
    }

    static Pkcs11Uri parse(String uri) {
        if (uri == null || !uri.startsWith("pkcs11:")) {
            throw new IllegalArgumentException("A PKCS#11 key reference is an RFC 7512 URI starting with 'pkcs11:'");
        }
        String path = uri.substring("pkcs11:".length());
        if (path.contains("?")) {
            throw new IllegalArgumentException("PKCS#11 URI query attributes (module, PIN) are not accepted in a key "
                    + "reference; the module and PIN come from configuration");
        }
        Map<String, String> attributes = new LinkedHashMap<>();
        for (String part : path.split(";")) {
            if (part.isEmpty()) {
                continue;
            }
            int eq = part.indexOf('=');
            if (eq <= 0) {
                throw new IllegalArgumentException("Malformed PKCS#11 URI attribute '" + part + "'");
            }
            String name = part.substring(0, eq).toLowerCase(Locale.ROOT);
            if (!ALLOWED.contains(name)) {
                throw new IllegalArgumentException("PKCS#11 URI attribute '" + name + "' is not accepted in a key reference");
            }
            if (attributes.put(name, part.substring(eq + 1)) != null) {
                throw new IllegalArgumentException("PKCS#11 URI attribute '" + name + "' appears twice");
            }
        }
        String type = attributes.get("type");
        if (type != null && !"private".equals(decodeText(type))) {
            throw new IllegalArgumentException("A signing key reference names the private key (type=private), not " + type);
        }
        String token = attributes.containsKey("token") ? decodeText(attributes.get("token")) : null;
        String object = attributes.containsKey("object") ? decodeText(attributes.get("object")) : null;
        byte[] id = attributes.containsKey("id") ? decode(attributes.get("id")) : null;
        return new Pkcs11Uri(token, object, id);
    }

    /** The canonical form: token, object, id (all percent-encoded), type=private. */
    String format() {
        StringBuilder out = new StringBuilder("pkcs11:");
        boolean first = true;
        if (token != null) {
            out.append("token=").append(encode(token.getBytes(StandardCharsets.UTF_8), false));
            first = false;
        }
        if (object != null && !object.isEmpty()) {
            out.append(first ? "" : ";").append("object=").append(encode(object.getBytes(StandardCharsets.UTF_8), false));
            first = false;
        }
        if (id != null && id.length > 0) {
            out.append(first ? "" : ";").append("id=").append(encode(id, true));
        }
        return out.append(";type=private").toString();
    }

    @Override
    public byte[] id() {
        return id == null ? null : id.clone();
    }

    private static String decodeText(String value) {
        return new String(decode(value), StandardCharsets.UTF_8);
    }

    private static byte[] decode(String value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '%') {
                if (i + 2 >= value.length()) {
                    throw new IllegalArgumentException("Truncated percent-encoding in PKCS#11 URI");
                }
                out.write(HexFormat.fromHexDigits(value, i + 1, i + 3));
                i += 2;
            } else {
                int codePoint = value.codePointAt(i);
                byte[] bytes = new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8);
                out.write(bytes, 0, bytes.length);
                i += Character.charCount(codePoint) - 1;
            }
        }
        return out.toByteArray();
    }

    /** RFC 7512 section 2.3: unreserved characters stay, everything else is %XX; an id is always fully encoded. */
    private static String encode(byte[] bytes, boolean all) {
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) {
            int c = b & 0xFF;
            boolean unreserved = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '.' || c == '_' || c == '~';
            if (unreserved && !all) {
                out.append((char) c);
            } else {
                out.append('%').append(HexFormat.of().withUpperCase().toHexDigits((byte) c));
            }
        }
        return out.toString();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Pkcs11Uri u && format().equals(u.format());
    }

    @Override
    public int hashCode() {
        return format().hashCode();
    }

    @Override
    public String toString() {
        return format();
    }
}
