package opensuite.decoder;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.util.Base64;

/** The parts of a JSON Web Token (RFC 7515 and 7519) that signing and checking share: Base64URL, and the signature over "header.payload". */
final class Jwt {
    private Jwt() {}

    static String b64(byte[] data) { return Base64.getUrlEncoder().withoutPadding().encodeToString(data); }

    /** Base64URL, with or without padding; null when it is not Base64URL. */
    static byte[] unb64(String s) {
        try { return Base64.getUrlDecoder().decode(s); } catch (IllegalArgumentException e) { return null; }
    }

    /** The signature of {@code signingInput} by an HMAC secret. */
    static byte[] signHmac(JwtAlgorithm a, byte[] secret, String signingInput) throws Transforms.Failure {
        if (secret.length == 0) throw new Transforms.Failure("enter the secret");
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance(a.jca);
            mac.init(new javax.crypto.spec.SecretKeySpec(secret, a.jca));
            return mac.doFinal(signingInput.getBytes(StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException e) { throw new Transforms.Failure("the signature could not be made: " + e.getMessage()); }
    }

    static byte[] signAsymmetric(JwtAlgorithm a, PrivateKey key, String signingInput) throws Transforms.Failure {
        try {
            Signature s = Signature.getInstance(a.jca);
            s.initSign(key);
            s.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            return s.sign();
        } catch (GeneralSecurityException e) { throw new Transforms.Failure("the signature could not be made: " + e.getMessage()); }
    }

    /** Whether the public key made the signature (for ECDSA, as the two numbers RFC 7518 writes, side by side). */
    static boolean checkAsymmetric(JwtAlgorithm a, PublicKey key, String signingInput, byte[] signature) throws Transforms.Failure {
        try {
            Signature s = Signature.getInstance(a.jca);
            s.initVerify(key);
            s.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            return s.verify(signature);
        } catch (java.security.SignatureException wrongShape) {
            return false;                                              // a signature of the wrong length or form is not this key's
        } catch (GeneralSecurityException e) { throw new Transforms.Failure("the signature could not be checked: " + e.getMessage()); }
    }

    /** Whether two signatures are equal, in time that does not say where they first differ. */
    static boolean same(byte[] a, byte[] b) { return MessageDigest.isEqual(a, b); }

    /** The text as a JSON string with its quotes. */
    static String json(String s) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> { if (c < 0x20) out.append(String.format("\\u%04x", (int) c)); else out.append(c); }
            }
        }
        return out.append('"').toString();
    }
}
