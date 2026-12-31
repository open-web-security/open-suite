package osertsuite.decoder;

import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * DES and Triple DES encryption and decryption in CBC and ECB, for the old applications that still use them. A key of 8 bytes is single DES;
 * 16 bytes is two-key Triple DES (K1 K2 K1) and 24 bytes three-key.
 */
final class DesOp implements CryptoOp {

    private static final String CBC = "CBC", ECB = "ECB";
    private static final String PKCS7 = "PKCS#7 padding", NO_PADDING = "No padding";
    private static final String GIVEN = "Use the IV above", IN_FRONT = "In front of the data (put there when encrypting, read from there when decrypting)";
    private static final int BLOCK = 8;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final boolean encrypt;

    DesOp(boolean encrypt) { this.encrypt = encrypt; }

    @Override public String label() { return encrypt ? " DES / 3DES encrypt" : " DES / 3DES decrypt"; }

    @Override public List<Setting> settings() {
        return List.of(
                Setting.choice("mode", "Mode", CBC, ECB),
                Setting.choice("padding", "Padding", PKCS7, NO_PADDING),
                Setting.text("key", "Key (8 bytes: DES; 16 or 24 bytes: Triple DES)", ""),
                Setting.choice("keyFormat", "Key is written as", CryptoOps.KEY_FORMATS),
                Setting.text("iv", "IV, as ASCII hex (8 bytes; CBC only)", ""),
                Setting.choice("ivWhere", "IV is", GIVEN, IN_FRONT));
    }

    @Override public byte[] run(byte[] input, Map<String, String> v) throws Transforms.Failure {
        boolean cbc = CryptoOps.get(v, "mode").equals(CBC);
        byte[] key = CryptoOps.bytes(CryptoOps.get(v, "key"), CryptoOps.get(v, "keyFormat"), "key");
        if (key.length != 8 && key.length != 16 && key.length != 24)
            throw new Transforms.Failure("a DES key is 8 bytes, a Triple DES key 16 or 24; this one is " + key.length);
        boolean single = key.length == 8;
        if (key.length == 16) key = concat(key, Arrays.copyOfRange(key, 0, 8));
        boolean inFront = CryptoOps.get(v, "ivWhere").equals(IN_FRONT);
        byte[] iv = new byte[0], data = input;
        if (cbc) {
            if (inFront && !encrypt) {
                if (input.length < BLOCK) throw new Transforms.Failure("the data is shorter than the " + BLOCK + "-byte IV that should be in front of it");
                iv = Arrays.copyOfRange(input, 0, BLOCK);
                data = Arrays.copyOfRange(input, BLOCK, input.length);
            } else if (inFront && CryptoOps.get(v, "iv").isBlank()) {
                iv = new byte[BLOCK];
                RANDOM.nextBytes(iv);
            } else {
                iv = CryptoOps.bytes(CryptoOps.get(v, "iv").strip(), CryptoOps.HEX, "IV");
                if (iv.length != BLOCK) throw new Transforms.Failure("CBC needs an " + BLOCK + "-byte IV; this one is " + iv.length);
            }
        }
        String pad = CryptoOps.get(v, "padding").equals(NO_PADDING) ? "NoPadding" : "PKCS5Padding";
        try {
            Cipher cipher = Cipher.getInstance((single ? "DES/" : "DESede/") + (cbc ? CBC : ECB) + "/" + pad);
            SecretKeySpec k = new SecretKeySpec(key, single ? "DES" : "DESede");
            int op = encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE;
            if (cbc) cipher.init(op, k, new IvParameterSpec(iv)); else cipher.init(op, k);
            byte[] out = cipher.doFinal(data);
            return cbc && inFront && encrypt ? concat(iv, out) : out;
        } catch (IllegalBlockSizeException e) {
            throw new Transforms.Failure("the data is not a whole number of " + BLOCK + "-byte blocks, which this mode and padding need");
        } catch (BadPaddingException e) {
            throw new Transforms.Failure("the padding is wrong: the key or the IV is wrong, or the data is not what this mode made");
        } catch (GeneralSecurityException e) {
            throw new Transforms.Failure("DES could not be set up: " + e.getMessage());
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
}
