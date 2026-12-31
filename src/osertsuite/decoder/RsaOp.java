package osertsuite.decoder;

import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.interfaces.RSAKey;
import java.security.spec.AlgorithmParameterSpec;
import java.security.spec.MGF1ParameterSpec;
import java.util.List;
import java.util.Map;

/**
 * RSA encryption with a public key or certificate, and decryption with a private key, both given as PEM text. The data is raw bytes
 * (decode Base64 or hex first, encode after). One RSA block at most: the data must fit the key, less the padding.
 */
final class RsaOp implements CryptoOp {

    /** The paddings: the name in the list, the JCA transformation, the hash of OAEP (null for v1.5), and the bytes of a block that the padding takes. */
    private enum Padding {
        OAEP_SHA256("OAEP with SHA-256", "RSA/ECB/OAEPPadding", "SHA-256", MGF1ParameterSpec.SHA256, 2 * 32 + 2),
        OAEP_SHA1("OAEP with SHA-1", "RSA/ECB/OAEPPadding", "SHA-1", MGF1ParameterSpec.SHA1, 2 * 20 + 2),
        PKCS1("PKCS#1 v1.5", "RSA/ECB/PKCS1Padding", null, null, 11);

        final String label, transformation, hash;
        final MGF1ParameterSpec mgf;
        final int overhead;

        Padding(String label, String transformation, String hash, MGF1ParameterSpec mgf, int overhead) {
            this.label = label; this.transformation = transformation; this.hash = hash; this.mgf = mgf; this.overhead = overhead;
        }

        static Padding named(String label) {
            for (Padding p : values()) if (p.label.equals(label)) return p;
            return OAEP_SHA256;
        }

        /** OAEP with the same hash for the label and for MGF1, which is what OpenSSL's {@code rsa_oaep_md} does (Java would use SHA-1 for MGF1). */
        AlgorithmParameterSpec spec() {
            return hash == null ? null : new OAEPParameterSpec(hash, "MGF1", mgf, PSource.PSpecified.DEFAULT);
        }
    }

    /** The largest modulus read: the Decoder reruns on every edit, and a private-key operation on a huge key takes seconds. */
    static final int MOST_KEY_BITS = 8192;

    private final boolean encrypt;

    RsaOp(boolean encrypt) { this.encrypt = encrypt; }

    @Override public String label() { return encrypt ? " RSA encrypt" : " RSA decrypt"; }

    @Override public List<Setting> settings() {
        return List.of(
                Setting.choice("padding", "Padding (the data is raw bytes: decode Base64 or hex first)",
                        Padding.OAEP_SHA256.label, Padding.OAEP_SHA1.label, Padding.PKCS1.label),
                Setting.multiline("key", encrypt ? "Public key or certificate (PEM)" : "Private key (PEM, not password protected)"));
    }

    @Override public byte[] run(byte[] input, Map<String, String> v) throws Transforms.Failure {
        String pem = CryptoOps.get(v, "key");
        Key key = encrypt ? JwtKeys.publicKey(pem) : JwtKeys.privateKey(pem);
        if (!(key instanceof RSAKey rsa)) throw new Transforms.Failure("RSA needs an RSA key; this key is of another kind (" + key.getAlgorithm() + ")");
        Padding padding = Padding.named(CryptoOps.get(v, "padding"));
        int bits = rsa.getModulus().bitLength();
        if (bits > MOST_KEY_BITS) throw new Transforms.Failure("this key is " + bits + " bits; keys over " + MOST_KEY_BITS + " are too slow for the window");
        int blockBytes = (bits + 7) / 8;
        int most = blockBytes - padding.overhead;
        if (most < 1)
            throw new Transforms.Failure("a " + bits + "-bit key is too small for " + padding.label + "; use a larger key or a padding with less overhead");
        if (encrypt && input.length > most)
            throw new Transforms.Failure("this key encrypts at most " + most + " bytes with " + padding.label + "; the data is " + input.length);
        if (!encrypt && input.length != blockBytes)
            throw new Transforms.Failure("RSA ciphertext is one block, " + blockBytes + " bytes for this key; the data is " + input.length);
        try {
            Cipher cipher = Cipher.getInstance(padding.transformation);
            cipher.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, key, padding.spec());
            return cipher.doFinal(input);
        } catch (BadPaddingException e) {
            throw new Transforms.Failure("the data did not decrypt with this key and padding (a different padding, key or data)");
        } catch (IllegalBlockSizeException e) {
            throw new Transforms.Failure("the data does not fit this key: " + e.getMessage());
        } catch (GeneralSecurityException e) {
            throw new Transforms.Failure("RSA could not be set up: " + e.getMessage());
        }
    }
}
