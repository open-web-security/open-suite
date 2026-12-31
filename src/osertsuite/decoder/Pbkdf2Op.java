package osertsuite.decoder;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Map;

/**
 * PBKDF2 key derivation (RFC 8018) with an HMAC of SHA-1 or SHA-2. The data is the password, read as UTF-8; the result is the derived
 * key's raw bytes, for the hex or Base64 encoding that follows.
 */
final class Pbkdf2Op implements CryptoOp {

    /**
     * Bounds that keep a typing mistake from hanging the window (the Decoder runs on every edit): the key's length, and the work, which
     * is the iterations times the number of hash-sized blocks the key needs.
     */
    static final int MOST_ITERATIONS = 5_000_000, MOST_BYTES = 1024;
    static final long MOST_WORK = 5_000_000L;

    @Override public String label() { return " PBKDF2 (derive a key)"; }

    @Override public List<Setting> settings() {
        return List.of(
                Setting.choice("hash", "Hash", "SHA-256", "SHA-1", "SHA-384", "SHA-512"),
                Setting.text("salt", "Salt", ""),
                Setting.choice("saltFormat", "Salt is written as", CryptoOps.KEY_FORMATS),
                Setting.text("iterations", "Iterations (1 to " + MOST_ITERATIONS + ")", "10000"),
                Setting.text("length", "Length of the key in bytes (1 to " + MOST_BYTES + ")", "32"));
    }

    @Override public byte[] run(byte[] input, Map<String, String> v) throws Transforms.Failure {
        byte[] salt = CryptoOps.bytes(CryptoOps.get(v, "salt"), CryptoOps.get(v, "saltFormat"), "salt");
        int iterations = number(CryptoOps.get(v, "iterations"), MOST_ITERATIONS, "iterations");
        int bytes = number(CryptoOps.get(v, "length"), MOST_BYTES, "length");
        String hash = CryptoOps.get(v, "hash");
        long blocks = (bytes + hashBytes(hash) - 1) / hashBytes(hash);
        if ((long) iterations * blocks > MOST_WORK)
            throw new Transforms.Failure("that is too much work for the window: iterations times the " + blocks + " " + hash + " block(s) the key needs must stay under " + MOST_WORK);
        String algorithm = "PBKDF2WithHmac" + hash.replace("-", "");
        String password;
        try {
            password = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(input)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            throw new Transforms.Failure("the password is not text in UTF-8, which is how it is read");
        }
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, bytes * 8);
        try {
            return SecretKeyFactory.getInstance(algorithm).generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new Transforms.Failure("PBKDF2 could not be set up: " + e.getMessage());
        } finally {
            spec.clearPassword();
        }
    }

    private static int hashBytes(String hash) {
        return switch (hash) { case "SHA-1" -> 20; case "SHA-384" -> 48; case "SHA-512" -> 64; default -> 32; };
    }

    private static int number(String text, int most, String what) throws Transforms.Failure {
        try {
            int n = Integer.parseInt(text.strip());
            if (n >= 1 && n <= most) return n;
        } catch (NumberFormatException e) { /* said below */ }
        throw new Transforms.Failure("the " + what + " must be a whole number from 1 to " + most);
    }
}
