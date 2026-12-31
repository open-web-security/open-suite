package osertsuite.decoder;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The cryptographic operations the Decoder offers, in the order of its list, and what they share: reading a key as text, hex or Base64. */
final class CryptoOps {
    private CryptoOps() {}

    private static final List<CryptoOp> ALL = List.of(
            new AesOp(true), new AesOp(false), new DesOp(true), new DesOp(false),
            new ChaCha20Poly1305Op(true), new ChaCha20Poly1305Op(false), new Pbkdf2Op(), new HmacOp(), new JwtSignOp(), new JwtVerifyOp(),
            new RsaOp(true), new RsaOp(false));

    static List<CryptoOp> all() { return ALL; }

    /** The list's rows: the prompt, then each operation. */
    static String[] items() {
        List<String> out = new ArrayList<>(List.of("Crypto ..."));
        for (CryptoOp op : ALL) out.add(op.label());
        return out.toArray(new String[0]);
    }

    /** The operation with this name (in the list, or without the leading space), or null. */
    static CryptoOp find(String name) {
        String n = name == null ? "" : name.strip();
        for (CryptoOp op : ALL) if (op.label().strip().equalsIgnoreCase(n)) return op;
        return null;
    }

    /** The settings' starting values. */
    static Map<String, String> initial(CryptoOp op) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        for (CryptoOp.Setting s : op.settings()) out.put(s.id(), s.initial());
        return out;
    }

    static final String TEXT = "Text (UTF-8)", HEX = "ASCII hex", BASE64 = "Base64 or Base64URL";

    /** The formats a key can be written in. */
    static final String[] KEY_FORMATS = { TEXT, HEX, BASE64 };

    /** The key written as {@code value} in {@code format}; {@code what} names it in the messages. */
    static byte[] bytes(String value, String format, String what) throws Transforms.Failure {
        if (value == null || value.isEmpty()) throw new Transforms.Failure("enter the " + what);
        switch (format == null ? TEXT : format) {
            case HEX: {
                String h = value.replaceAll("[\\s:]", "");
                if (h.length() % 2 != 0 || !h.matches("[0-9a-fA-F]*")) throw new Transforms.Failure("the " + what + " is not an even number of hex digits");
                return java.util.HexFormat.of().parseHex(h);
            }
            case BASE64: {
                String b = value.replaceAll("\\s", "").replace('-', '+').replace('_', '/').replaceAll("=+$", "");
                try { return Base64.getDecoder().decode(b); }
                catch (IllegalArgumentException e) { throw new Transforms.Failure("the " + what + " is not Base64"); }
            }
            default:
                return value.getBytes(StandardCharsets.UTF_8);
        }
    }

    /** The setting's value, or "" when there is none. */
    static String get(Map<String, String> values, String id) {
        String v = values.get(id);
        return v == null ? "" : v;
    }

    /** {@code name} in lower case for comparing. */
    static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
}
