package osertsuite.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Message digests in one place, so no caller handles the checked exception for an algorithm every JVM has. */
public final class Digests {

    private Digests() {}

    /**
     * The digest of {@code data} by {@code algorithm}.
     *
     * @throws IllegalArgumentException when this JVM has no such algorithm; the message names it
     */
    public static byte[] of(String algorithm, byte[] data) {
        try {
            return MessageDigest.getInstance(algorithm).digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    public static byte[] sha256(byte[] data) { return of("SHA-256", data); }

    /** The SHA-256 of {@code text} as UTF-8, as lower-case hex. */
    public static String sha256Hex(String text) { return Bytes.toHex(sha256(text.getBytes(StandardCharsets.UTF_8))); }
}
