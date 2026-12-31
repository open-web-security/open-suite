package osertsuite.decoder;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * RSA encryption and decryption in the Decoder: ciphertexts made by OpenSSL are read back, what this encrypts is read back by this,
 * and what is refused (wrong key kind, wrong padding, data too long, an encrypted key) is said.
 */
public final class DecoderRsaTest {

    private static final String PRIVATE = """
-----BEGIN PRIVATE KEY-----
MIICeAIBADANBgkqhkiG9w0BAQEFAASCAmIwggJeAgEAAoGBANq1EzfuMlrUm7HX
R7wlIQBN5QaOkNDK6a2xMIOi39/vVosAwnj8jjGJIQ2WAbWIQWlDBQZB2MIM6bom
gxvZmqZAIX2JGmKPzpPKzJz6sR/cJ6vdXETYsIx/8byLaHBL35HsRAsrvLDdV7eo
hAjd7MW6HasB19b5gARTXHwn4NZlAgMBAAECgYAbWRctIED1sK5DX7sdoLrusc7Y
sg0TvrvXt1dsrno2I1R8Dz1CKbqSISab700JaR9czT+cl7FGGp1DZLtySRSYSBmX
5QtOdQo4JvNAMOSS1E5bw0VkvpkqSwiITy2H23cYIEQh2CcL6aNQrXNkB5tglZQP
AD8/U4YLfGy1D0gxBQJBAPpE/iq/nhILyizRIaBMBR1CMAMg73hVdAiwrfIRKsZ1
DK6xE05/ryjBfsi2G3XJTj7YzKFrJnehJefoY54VDJMCQQDftxLra+7fBEHxWHGC
K0JkJH1lDRGWxrc+x787GWMKrmolOy81xZRhXDPKJ2ksjcv7s69aY0TNzMgJy7Rz
Q+QnAkEAgg0oJv68HZSS0wc5+hqG7dVfLcEHr/h3+6wUOB5DpC1fEchiyAAB/aPP
Rm2bh3G8f1wZuif8LV5IXGKeoZ8+kQJBAMUx8pNhyGT8s8OxWhyLVTJAl+eC5YYq
E0xbdcz6S7sWkqnOyYZ0ap6HT39ZzfNf6fYsJN1fsz5Uy98WmDEiHvECQQDfLSEC
r1mhUQCcKq/B9InWb5O/CWAXhPrBhXYMjr3MrV7ZqnqSbfRELQ9ky2U20YhXtQL4
Uedr0PXIoOWa3qZp
-----END PRIVATE KEY-----
""";
    private static final String PUBLIC = """
-----BEGIN PUBLIC KEY-----
MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDatRM37jJa1Jux10e8JSEATeUG
jpDQyumtsTCDot/f71aLAMJ4/I4xiSENlgG1iEFpQwUGQdjCDOm6JoMb2ZqmQCF9
iRpij86Tysyc+rEf3Cer3VxE2LCMf/G8i2hwS9+R7EQLK7yw3Ve3qIQI3ezFuh2r
AdfW+YAEU1x8J+DWZQIDAQAB
-----END PUBLIC KEY-----
""";
    private static final String CERTIFICATE = """
-----BEGIN CERTIFICATE-----
MIIB9DCCAV2gAwIBAgIUbEu2vL8+VLXkRv/MwKDpyecatMwwDQYJKoZIhvcNAQEL
BQAwDDEKMAgGA1UEAwwBdDAeFw0yNjEyMTkwODMzMThaFw0zNjEyMTYwODMzMTha
MAwxCjAIBgNVBAMMAXQwgZ8wDQYJKoZIhvcNAQEBBQADgY0AMIGJAoGBANq1Ezfu
MlrUm7HXR7wlIQBN5QaOkNDK6a2xMIOi39/vVosAwnj8jjGJIQ2WAbWIQWlDBQZB
2MIM6bomgxvZmqZAIX2JGmKPzpPKzJz6sR/cJ6vdXETYsIx/8byLaHBL35HsRAsr
vLDdV7eohAjd7MW6HasB19b5gARTXHwn4NZlAgMBAAGjUzBRMB0GA1UdDgQWBBS8
+5rkf6+6yKLlAGAgn9a/oWbFUTAfBgNVHSMEGDAWgBS8+5rkf6+6yKLlAGAgn9a/
oWbFUTAPBgNVHRMBAf8EBTADAQH/MA0GCSqGSIb3DQEBCwUAA4GBAMwL3CoG/GS7
9SCgo79xPIzTd28/gkoslBKyaYGhdgpQONwlCRZQRO/6lvr6KrS1t1KL/kBbdcyX
RbgzsIthuxIz2cXRCPLmeB/Gdkpfv/htMwiipw+7V/MpUv4kFblqms+lm29aw45A
jMmJBjj88hjewcD66OvyU658Euzv/Vjl
-----END CERTIFICATE-----
""";
    private static final String EC_PRIVATE = """
-----BEGIN PRIVATE KEY-----
MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgF06/EzYp3GW455v3
UqV/4ZFzV0GzrwxCmZbErv+A1+ShRANCAASHjpMvQNOzkpGK3KJW2co68caHnBfk
8XlUJ48+DXL8J7q3jXSa1VVncNZKjewHvJYgGYwxWqcGGsWzti4KFPOo
-----END PRIVATE KEY-----
""";
    /** "attack at dawn", encrypted to PUBLIC by OpenSSL with each padding. */
    private static final String OAEP_SHA256 = "TKpjIJ2J3oCYFNi5OuQPc2va8UxgDkfObrOTXe4P1dHdKhC4fuJEY9uqsg8qqbmx01SvtqhbcUdNMRCm5TYoyFlPvqVR2Hsore25FA8Z4U769Nbk/dpU+p6T9K8efciaRdzimPQsERgbhYVvvaWEGzCmUIET6nMqLd3m/rdZPIc=";
    private static final String OAEP_SHA1 = "J1Pa3dxhhJ71Jw83GtDQj0YHHX6qImCAvn55e7tmt+l+SMv62ZmbOWa9k29XtoRpdFb1Vn3a4jJBFPtTPn40tIy3dccZP0XckwsMsyHmXWa9reHS7DRZ7vbU2AgkA49NNrtWN/5cfzGcQ12aNc+bnpJbjUK9jmr7A3yHINMhA5A=";
    private static final String PKCS1 = "YyHzKAUye4yIwdEIglKP95zr/SNLqwjl1jiRRDgkMcghKZfmTZ86q/XKIFzIJhlbmP+tCfsb21N+KwLPukgThqK1zmFFWacA5oWMZDOGDMtJJQOGEm9/wxLfNqPRRvwjApl58z3SluWJWfqHu0zG8GMKfqkWI5jNpuYzszFyRb8=";

    private static final String OAEP256 = "OAEP with SHA-256", OAEP1 = "OAEP with SHA-1", V15 = "PKCS#1 v1.5";

    private static Map<String, String> values(CryptoOp op, String... kv) {
        Map<String, String> m = new LinkedHashMap<>(CryptoOps.initial(op));
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    private static byte[] run(CryptoOp op, byte[] in, Map<String, String> v) {
        try { return op.run(in, v); } catch (Transforms.Failure e) { throw new RuntimeException("failed: " + e.getMessage(), e); }
    }

    private static String refused(CryptoOp op, byte[] in, Map<String, String> v) {
        try { op.run(in, v); return "(nothing was refused)"; } catch (Transforms.Failure e) { return e.getMessage(); }
    }

    private static byte[] utf8(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    public void run() {
        Harness.suite("decoder rsa");
        CryptoOp enc = CryptoOps.find("RSA encrypt"), dec = CryptoOps.find("RSA decrypt");

        Harness.test("the operations are in the Decoder's list", () -> {
            Expect.isTrue(enc != null, "RSA encrypt");
            Expect.isTrue(dec != null, "RSA decrypt");
        });

        Harness.test("decrypts what OpenSSL encrypted, for each padding", () -> {
            Expect.equal(new String(run(dec, Base64.getDecoder().decode(OAEP_SHA256), values(dec, "padding", OAEP256, "key", PRIVATE)), StandardCharsets.UTF_8), "attack at dawn", "OAEP SHA-256");
            Expect.equal(new String(run(dec, Base64.getDecoder().decode(OAEP_SHA1), values(dec, "padding", OAEP1, "key", PRIVATE)), StandardCharsets.UTF_8), "attack at dawn", "OAEP SHA-1");
            Expect.equal(new String(run(dec, Base64.getDecoder().decode(PKCS1), values(dec, "padding", V15, "key", PRIVATE)), StandardCharsets.UTF_8), "attack at dawn", "PKCS#1 v1.5");
        });

        Harness.test("what it encrypts is read back, with a public key or with a certificate, for each padding", () -> {
            for (String padding : new String[]{OAEP256, OAEP1, V15})
                for (String key : new String[]{PUBLIC, CERTIFICATE}) {
                    byte[] sealed = run(enc, utf8("hello"), values(enc, "padding", padding, "key", key));
                    Expect.equal(sealed.length, 128, "one RSA block of a 1024-bit key");
                    Expect.equal(new String(run(dec, sealed, values(dec, "padding", padding, "key", PRIVATE)), StandardCharsets.UTF_8), "hello", padding);
                }
        });

        Harness.test("encrypting twice gives different bytes (the padding is random)", () -> {
            Map<String, String> v = values(enc, "padding", OAEP256, "key", PUBLIC);
            Expect.isTrue(!java.util.Arrays.equals(run(enc, utf8("same"), v), run(enc, utf8("same"), v)), "random padding");
        });

        Harness.test("a padding that does not match is refused, not decoded to junk", () -> {
            String msg = refused(dec, Base64.getDecoder().decode(OAEP_SHA256), values(dec, "padding", OAEP1, "key", PRIVATE));
            Expect.isTrue(msg.contains("padding"), msg);
        });

        Harness.test("data too long for the key is refused with the limit", () -> {
            String msg = refused(enc, new byte[200], values(enc, "padding", V15, "key", PUBLIC));
            Expect.isTrue(msg.contains("at most 117"), msg);
            msg = refused(enc, new byte[100], values(enc, "padding", OAEP256, "key", PUBLIC));
            Expect.isTrue(msg.contains("at most 62"), msg);
        });

        Harness.test("the limits are exact: the longest data fits, one more byte does not", () -> {
            Expect.equal(run(enc, new byte[117], values(enc, "padding", V15, "key", PUBLIC)).length, 128, "117 with v1.5");
            Expect.equal(run(enc, new byte[62], values(enc, "padding", OAEP256, "key", PUBLIC)).length, 128, "62 with OAEP SHA-256");
            Expect.equal(run(enc, new byte[0], values(enc, "padding", OAEP256, "key", PUBLIC)).length, 128, "no data");
            Expect.isTrue(refused(enc, new byte[118], values(enc, "padding", V15, "key", PUBLIC)).contains("at most 117"), "118 with v1.5");
            Expect.isTrue(refused(enc, new byte[63], values(enc, "padding", OAEP256, "key", PUBLIC)).contains("at most 62"), "63 with OAEP SHA-256");
        });

        Harness.test("garbage of the right length, and the right data under the wrong key, are refused as not decrypting", () -> {
            Expect.isTrue(refused(dec, new byte[128], values(dec, "padding", OAEP256, "key", PRIVATE)).contains("did not decrypt"), "zeros");
            byte[] sealed = run(enc, utf8("x"), values(enc, "padding", OAEP256, "key", PUBLIC));
            sealed[5] ^= 1;
            Expect.isTrue(refused(dec, sealed, values(dec, "padding", OAEP256, "key", PRIVATE)).contains("did not decrypt"), "one bit changed");
        });

        Harness.test("a key too small for the padding, or too big for the window, is said", () -> {
            java.security.KeyPairGenerator g;
            try { g = java.security.KeyPairGenerator.getInstance("RSA"); } catch (java.security.GeneralSecurityException e) { throw new RuntimeException(e); }
            g.initialize(512);
            java.security.KeyPair small = g.generateKeyPair();
            String pem = "-----BEGIN PUBLIC KEY-----\n" + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(small.getPublic().getEncoded()) + "\n-----END PUBLIC KEY-----";
            String msg = refused(enc, utf8("x"), values(enc, "padding", OAEP256, "key", pem));
            Expect.isTrue(msg.contains("too small") && msg.contains("512"), msg);
            Expect.equal(run(enc, utf8("x"), values(enc, "padding", OAEP1, "key", pem)).length, 64, "SHA-1 OAEP fits a 512-bit key");
            g.initialize(8200);
            java.security.KeyPair big = g.generateKeyPair();
            String bigPem = "-----BEGIN PUBLIC KEY-----\n" + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(big.getPublic().getEncoded()) + "\n-----END PUBLIC KEY-----";
            msg = refused(enc, utf8("x"), values(enc, "key", bigPem));
            Expect.isTrue(msg.contains("too slow"), msg);
        });

        Harness.test("a saved RSA recipe leaves its key out and asks for it again", () -> {
            Recipe r = new Recipe("unseal", java.util.List.of(new Recipe.Step(Transforms.CRYPTO, "RSA decrypt", values(dec, "key", PRIVATE))));
            Recipe kept = r.withoutKeys();
            Expect.isTrue(!kept.text().contains("PRIVATE"), "the private key is not in the saved text");
            Expect.isTrue(Recipe.needsKey(kept.steps().get(0)), "the stored step asks for the key");
            Expect.isTrue(!Recipe.needsKey(r.steps().get(0)), "a step with its key does not");
        });

        Harness.test("ciphertext of the wrong length is refused", () -> {
            Expect.isTrue(refused(dec, new byte[10], values(dec, "padding", V15, "key", PRIVATE)).contains("128"), "short ciphertext");
        });

        Harness.test("the wrong kind of key is said", () -> {
            Expect.isTrue(refused(enc, utf8("x"), values(enc, "key", PRIVATE)).contains("public"), "a private key to encrypt with");
            Expect.isTrue(refused(dec, new byte[128], values(dec, "key", PUBLIC)).contains("private"), "a public key to decrypt with");
            Expect.isTrue(refused(dec, new byte[128], values(dec, "key", EC_PRIVATE)).contains("RSA"), "an EC key");
            Expect.isTrue(refused(enc, utf8("x"), values(enc, "key", "")).contains("key"), "no key");
            Expect.isTrue(refused(enc, utf8("x"), values(enc, "key", "not a key")).contains("PEM"), "not PEM");
        });
    }
}
