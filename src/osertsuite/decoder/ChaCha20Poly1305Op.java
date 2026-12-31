package osertsuite.decoder;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** ChaCha20-Poly1305 (RFC 8439): the sealed data is the ciphertext followed by the 16-byte tag. */
final class ChaCha20Poly1305Op implements CryptoOp {

    private static final String GIVEN = "Use the nonce above", IN_FRONT = "In front of the data (put there when encrypting, read from there when decrypting)";
    private static final int KEY = 32, NONCE = 12, TAG = 16;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final boolean encrypt;

    ChaCha20Poly1305Op(boolean encrypt) { this.encrypt = encrypt; }

    @Override public String label() { return encrypt ? " ChaCha20-Poly1305 encrypt" : " ChaCha20-Poly1305 decrypt"; }

    @Override public List<Setting> settings() {
        return List.of(
                Setting.text("key", "Key (32 bytes)", ""),
                Setting.choice("keyFormat", "Key is written as", CryptoOps.KEY_FORMATS),
                Setting.text("nonce", "Nonce, as ASCII hex (12 bytes; never use one twice with a key)", ""),
                Setting.choice("nonceWhere", "Nonce is", GIVEN, IN_FRONT),
                Setting.text("aad", "Associated data (optional)", ""),
                Setting.choice("aadFormat", "Associated data is written as", CryptoOps.KEY_FORMATS));
    }

    @Override public byte[] run(byte[] input, Map<String, String> v) throws Transforms.Failure {
        byte[] key = CryptoOps.bytes(CryptoOps.get(v, "key"), CryptoOps.get(v, "keyFormat"), "key");
        if (key.length != KEY) throw new Transforms.Failure("a ChaCha20 key is " + KEY + " bytes; this one is " + key.length);
        boolean inFront = CryptoOps.get(v, "nonceWhere").equals(IN_FRONT);
        byte[] nonce, data = input;
        if (inFront && !encrypt) {
            if (input.length < NONCE) throw new Transforms.Failure("the data is shorter than the " + NONCE + "-byte nonce that should be in front of it");
            nonce = Arrays.copyOfRange(input, 0, NONCE);
            data = Arrays.copyOfRange(input, NONCE, input.length);
        } else if (inFront && CryptoOps.get(v, "nonce").isBlank()) {
            nonce = new byte[NONCE];
            RANDOM.nextBytes(nonce);
        } else {
            nonce = CryptoOps.bytes(CryptoOps.get(v, "nonce").strip(), CryptoOps.HEX, "nonce");
            if (nonce.length != NONCE) throw new Transforms.Failure("ChaCha20-Poly1305 needs a " + NONCE + "-byte nonce; this one is " + nonce.length);
        }
        if (!encrypt && data.length < TAG) throw new Transforms.Failure("the data is shorter than the " + TAG + "-byte tag that ends it");
        try {
            Cipher cipher = Cipher.getInstance("ChaCha20-Poly1305");
            cipher.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(key, "ChaCha20"), new IvParameterSpec(nonce));
            String aad = CryptoOps.get(v, "aad");
            if (!aad.isEmpty()) cipher.updateAAD(CryptoOps.bytes(aad, CryptoOps.get(v, "aadFormat"), "associated data"));
            byte[] out = cipher.doFinal(data);
            if (!(inFront && encrypt)) return out;
            byte[] joined = Arrays.copyOf(nonce, NONCE + out.length);
            System.arraycopy(out, 0, joined, NONCE, out.length);
            return joined;
        } catch (AEADBadTagException e) {
            throw new Transforms.Failure("authentication failed: the key, the nonce, the associated data or the data is wrong");
        } catch (GeneralSecurityException e) {
            throw new Transforms.Failure("ChaCha20-Poly1305 could not be set up: " + e.getMessage());
        }
    }
}
