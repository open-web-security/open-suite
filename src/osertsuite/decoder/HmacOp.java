package osertsuite.decoder;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Map;

/** A keyed hash (HMAC) of the data; the result is the raw bytes, for the hex or Base64 encoding that follows. */
final class HmacOp implements CryptoOp {

    @Override public String label() { return " HMAC"; }

    @Override public List<Setting> settings() {
        return List.of(
                Setting.choice("algorithm", "Hash", "SHA-256", "SHA-384", "SHA-512", "SHA-1", "MD5"),
                Setting.text("key", "Key", ""),
                Setting.choice("keyFormat", "Key is written as", CryptoOps.KEY_FORMATS));
    }

    @Override public byte[] run(byte[] input, Map<String, String> v) throws Transforms.Failure {
        byte[] key = CryptoOps.bytes(CryptoOps.get(v, "key"), CryptoOps.get(v, "keyFormat"), "key");
        String algorithm = "Hmac" + CryptoOps.get(v, "algorithm").replace("-", "");
        try {
            Mac mac = Mac.getInstance(algorithm);
            mac.init(new SecretKeySpec(key, algorithm));
            return mac.doFinal(input);
        } catch (GeneralSecurityException e) {
            throw new Transforms.Failure("HMAC could not be set up: " + e.getMessage());
        }
    }
}
