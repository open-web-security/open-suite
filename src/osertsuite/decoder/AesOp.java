package osertsuite.decoder;

import javax.crypto.AEADBadTagException;
import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** AES encryption and decryption, in the usual modes, for looking at what an application does with a key it holds. */
final class AesOp implements CryptoOp {

    private static final String CBC = "CBC", ECB = "ECB", CTR = "CTR", GCM = "GCM";
    private static final String PKCS7 = "PKCS#7 padding", NO_PADDING = "No padding";
    private static final String GIVEN = "Use the IV above", IN_FRONT = "In front of the data (put there when encrypting, read from there when decrypting)";

    /** Length in bytes of the IV of each mode, and of AES's blocks. */
    private static final int BLOCK = 16, GCM_IV = 12, GCM_TAG_BITS = 128;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final boolean encrypt;

    AesOp(boolean encrypt) { this.encrypt = encrypt; }

    @Override public String label() { return encrypt ? " AES encrypt" : " AES decrypt"; }

    @Override public List<Setting> settings() {
        return List.of(
                Setting.choice("mode", "Mode", CBC, ECB, CTR, GCM),
                Setting.choice("padding", "Padding (CBC and ECB)", PKCS7, NO_PADDING),
                Setting.text("key", "Key (16, 24 or 32 bytes)", ""),
                Setting.choice("keyFormat", "Key is written as", CryptoOps.KEY_FORMATS),
                Setting.text("iv", "IV, as ASCII hex (12 bytes for GCM, 16 for CBC and CTR)", ""),
                Setting.choice("ivWhere", "IV is", GIVEN, IN_FRONT),
                Setting.text("aad", "Associated data (GCM, optional, UTF-8)", ""));
    }

    @Override public byte[] run(byte[] input, Map<String, String> v) throws Transforms.Failure {
        String mode = CryptoOps.get(v, "mode");
        byte[] key = CryptoOps.bytes(CryptoOps.get(v, "key"), CryptoOps.get(v, "keyFormat"), "key");
        if (key.length != 16 && key.length != 24 && key.length != 32)
            throw new Transforms.Failure("an AES key is 16, 24 or 32 bytes; this one is " + key.length);
        boolean inFront = CryptoOps.get(v, "ivWhere").equals(IN_FRONT);
        int ivLength = mode.equals(ECB) ? 0 : mode.equals(GCM) ? GCM_IV : BLOCK;
        byte[] iv = new byte[0];
        byte[] data = input;
        if (ivLength > 0) {
            if (inFront && !encrypt) {
                if (input.length < ivLength) throw new Transforms.Failure("the data is shorter than the " + ivLength + "-byte IV that should be in front of it");
                iv = Arrays.copyOfRange(input, 0, ivLength);
                data = Arrays.copyOfRange(input, ivLength, input.length);
            } else if (inFront && CryptoOps.get(v, "iv").isBlank()) {
                iv = new byte[ivLength];
                RANDOM.nextBytes(iv);                                    // encrypting with no IV given: a new one, which goes in front
            } else {
                iv = CryptoOps.bytes(CryptoOps.get(v, "iv").strip(), CryptoOps.HEX, "IV");
                if (iv.length != ivLength) throw new Transforms.Failure(mode + " needs a " + ivLength + "-byte IV; this one is " + iv.length);
            }
        }
        try {
            Cipher cipher = Cipher.getInstance(transformation(mode, CryptoOps.get(v, "padding")));
            SecretKeySpec k = new SecretKeySpec(key, "AES");
            int op = encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE;
            if (mode.equals(ECB)) cipher.init(op, k);
            else if (mode.equals(GCM)) cipher.init(op, k, new GCMParameterSpec(GCM_TAG_BITS, iv));
            else cipher.init(op, k, new IvParameterSpec(iv));
            String aad = CryptoOps.get(v, "aad");
            if (mode.equals(GCM) && !aad.isEmpty()) cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            byte[] out = cipher.doFinal(data);
            if (!(inFront && encrypt) || ivLength == 0) return out;
            byte[] joined = new byte[iv.length + out.length];
            System.arraycopy(iv, 0, joined, 0, iv.length);
            System.arraycopy(out, 0, joined, iv.length, out.length);
            return joined;
        } catch (AEADBadTagException e) {
            throw new Transforms.Failure("authentication failed: the key, the IV, the associated data or the data is wrong");
        } catch (IllegalBlockSizeException e) {
            throw new Transforms.Failure("the data is not a whole number of " + BLOCK + "-byte blocks, which this mode and padding need");
        } catch (BadPaddingException e) {
            throw new Transforms.Failure("the padding is wrong: the key or the IV is wrong, or the data is not what this mode made");
        } catch (GeneralSecurityException e) {
            throw new Transforms.Failure("AES could not be set up: " + e.getMessage());
        }
    }

    private static String transformation(String mode, String padding) {
        String pad = mode.equals(CTR) || mode.equals(GCM) || padding.equals(NO_PADDING) ? "NoPadding" : "PKCS5Padding";
        return "AES/" + mode + "/" + pad;
    }
}
