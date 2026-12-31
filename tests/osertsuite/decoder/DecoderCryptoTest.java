package osertsuite.decoder;

import osertsuite.core.Bytes;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/** The Decoder's cryptographic operations against published test vectors (NIST SP 800-38A, McGrew-Viega GCM, RFC 4231, RFC 7515, jwt.io), and what they refuse. */
public final class DecoderCryptoTest {

    private static final HexFormat HEX = HexFormat.of();
    private static final String NIST_KEY = "2b7e151628aed2a6abf7158809cf4f3c";
    private static final String NIST_PLAIN = "6bc1bee22e409f96e93d7e117393172a" + "ae2d8a571e03ac9c9eb76fac45af8e51"
            + "30c81c46a35ce411e5fbc1191a0a52ef" + "f69f2445df4f9b17ad2b417be66c3710";

    private static Map<String, String> aes(String mode, String padding, String key, String iv, String where, String aad) {
        Map<String, String> m = new LinkedHashMap<>(CryptoOps.initial(new AesOp(true)));
        m.put("mode", mode); m.put("padding", padding); m.put("key", key); m.put("keyFormat", CryptoOps.HEX);
        m.put("iv", iv); m.put("ivWhere", where); m.put("aad", aad);
        return m;
    }

    private static final String GIVEN = "Use the IV above";
    private static final String FRONT = "In front of the data (put there when encrypting, read from there when decrypting)";

    private static String hex(byte[] b) { return HEX.formatHex(b); }

    private static byte[] run(CryptoOp op, byte[] in, Map<String, String> v) {
        try { return op.run(in, v); } catch (Transforms.Failure e) { throw new RuntimeException("failed: " + e.getMessage(), e); }
    }

    private static String refused(CryptoOp op, byte[] in, Map<String, String> v) {
        try { op.run(in, v); return null; } catch (Transforms.Failure e) { return e.getMessage(); }
    }

    public void run() {
        Harness.suite("decoder crypto");

        Harness.test("hashing by a name this JVM does not know says which name", () -> {
            String said = null;
            try { Transforms.apply(Transforms.HASH, "NOPE-9", Bytes.bytes("x")); } catch (Exception e) { said = e.getMessage(); }
            Expect.isTrue(said != null && said.contains("NOPE-9"), "the message names the algorithm: " + said);
        });
        CryptoOp enc = new AesOp(true), dec = new AesOp(false);

        Harness.test("AES matches the NIST test vectors in CBC, ECB and CTR, both ways", () -> {
            byte[] plain = HEX.parseHex(NIST_PLAIN);
            String cbc = "7649abac8119b246cee98e9b12e9197d" + "5086cb9b507219ee95db113a917678b2" + "73bed6b8e3c1743b7116e69e22229516" + "3ff1caa1681fac09120eca307586e1a7";
            Map<String, String> c = aes("CBC", "No padding", NIST_KEY, "000102030405060708090a0b0c0d0e0f", GIVEN, "");
            Expect.equal(hex(run(enc, plain, c)), cbc, "CBC encrypt");
            Expect.equal(hex(run(dec, HEX.parseHex(cbc), c)), NIST_PLAIN, "CBC decrypt");
            String ecb = "3ad77bb40d7a3660a89ecaf32466ef97" + "f5d3d58503b9699de785895a96fdbaaf" + "43b1cd7f598ece23881b00e3ed030688" + "7b0c785e27e8ad3f8223207104725dd4";
            Map<String, String> e = aes("ECB", "No padding", NIST_KEY, "", GIVEN, "");
            Expect.equal(hex(run(enc, plain, e)), ecb, "ECB encrypt, which has no IV");
            Expect.equal(hex(run(dec, HEX.parseHex(ecb), e)), NIST_PLAIN, "ECB decrypt");
            String ctr = "874d6191b620e3261bef6864990db6ce" + "9806f66b7970fdff8617187bb9fffdff" + "5ae4df3edbd5d35e5b4f09020db03eab" + "1e031dda2fbe03d1792170a0f3009cee";
            Map<String, String> t = aes("CTR", "No padding", NIST_KEY, "f0f1f2f3f4f5f6f7f8f9fafbfcfdfeff", GIVEN, "");
            Expect.equal(hex(run(enc, plain, t)), ctr, "CTR encrypt");
            Expect.equal(hex(run(dec, HEX.parseHex(ctr), t)), NIST_PLAIN, "CTR decrypt");
            Map<String, String> k256 = aes("CBC", "No padding", "603deb1015ca71be2b73aef0857d77811f352c073b6108d72d9810a30914dff4", "000102030405060708090a0b0c0d0e0f", GIVEN, "");
            Expect.isTrue(hex(run(enc, plain, k256)).startsWith("f58c4c04d6e5f1ba779eabfb5f7bfbd6"), "a 256-bit key");
            Map<String, String> k192 = aes("ECB", "No padding", "8e73b0f7da0e6452c810f32b809079e562f8ead2522c6b7b", "", GIVEN, "");
            Expect.isTrue(hex(run(enc, plain, k192)).startsWith("bd334f1d6e45f25ff712a214571fa5cc"), "a 192-bit key");
        });

        Harness.test("AES-GCM matches the published vector, and a changed byte, tag or associated data is refused", () -> {
            byte[] plain = HEX.parseHex("d9313225f88406e5a55909c5aff5269a86a7a9531534f7da2e4c303d8a318a721c3c0c95956809532fcf0e2449a6b525b16aedf5aa0de657ba637b391aafd255");
            String sealed = "42831ec2217774244b7221b784d0d49ce3aa212f2c02a4e035c17e2329aca12e21d514b25466931c7d8f6a5aac84aa051ba30b396a0aac973d58e091473f5985"
                    + "4d5c2af327cd64a62cf35abd2ba6fab4";
            Map<String, String> g = aes("GCM", "No padding", "feffe9928665731c6d6a8f9467308308", "cafebabefacedbaddecaf888", GIVEN, "");
            Expect.equal(hex(run(enc, plain, g)), sealed, "ciphertext and tag");
            Expect.equal(hex(run(dec, HEX.parseHex(sealed), g)), hex(plain), "and back");
            byte[] bad = HEX.parseHex(sealed);
            bad[3] ^= 1;
            Expect.isTrue(refused(dec, bad, g).startsWith("authentication failed"), "a changed byte of the data");
            bad = HEX.parseHex(sealed);
            bad[bad.length - 1] ^= 1;
            Expect.isTrue(refused(dec, bad, g).startsWith("authentication failed"), "a changed byte of the tag");
            Map<String, String> withAad = aes("GCM", "No padding", "feffe9928665731c6d6a8f9467308308", "cafebabefacedbaddecaf888", GIVEN, "header");
            byte[] sealedWithAad = run(enc, plain, withAad);
            Expect.equal(hex(run(dec, sealedWithAad, withAad)), hex(plain), "associated data is part of what is checked");
            Expect.isTrue(refused(dec, sealedWithAad, g) != null, "decrypting with other associated data fails");
            Expect.isFalse(hex(sealedWithAad).equals(sealed), "and it changes the tag");
        });

        Harness.test("PKCS#7 padding makes any length work, and the IV can travel in front of the data", () -> {
            byte[] hello = "hello".getBytes(StandardCharsets.UTF_8);
            Map<String, String> p = aes("CBC", "PKCS#7 padding", NIST_KEY, "000102030405060708090a0b0c0d0e0f", GIVEN, "");
            byte[] sealed = run(enc, hello, p);
            Expect.equal(sealed.length, 16, "five bytes pad to one block");
            Expect.equal(Bytes.str(run(dec, sealed, p)), "hello", "and back");
            Expect.equal(run(enc, new byte[0], p).length, 16, "empty data is one block of padding");
            Expect.equal(run(dec, run(enc, new byte[0], p), p).length, 0, "and back to nothing");

            Map<String, String> front = aes("CBC", "PKCS#7 padding", NIST_KEY, "000102030405060708090a0b0c0d0e0f", FRONT, "");
            byte[] joined = run(enc, hello, front);
            Expect.equal(hex(java.util.Arrays.copyOf(joined, 16)), "000102030405060708090a0b0c0d0e0f", "the IV given goes first");
            Expect.equal(Bytes.str(run(dec, joined, front)), "hello", "and is read from there");
            Map<String, String> random = aes("CBC", "PKCS#7 padding", NIST_KEY, "", FRONT, "");
            byte[] a = run(enc, hello, random), b = run(enc, hello, random);
            Expect.equal(a.length, 32, "with no IV given a new one is made and put in front");
            Expect.isFalse(hex(a).equals(hex(b)), "a different one each time");
            Expect.equal(Bytes.str(run(dec, a, random)), "hello", "and it decrypts");
            Map<String, String> gcmFront = aes("GCM", "No padding", NIST_KEY, "", FRONT, "");
            byte[] sealedGcm = run(enc, hello, gcmFront);
            Expect.equal(sealedGcm.length, 12 + 5 + 16, "a 12-byte IV, the data, a 16-byte tag");
            Expect.equal(Bytes.str(run(dec, sealedGcm, gcmFront)), "hello", "GCM with the IV in front");
        });

        Harness.test("AES says what is wrong with a key, an IV, or data, in words", () -> {
            byte[] data = new byte[16];
            Map<String, String> ok = aes("CBC", "No padding", NIST_KEY, "000102030405060708090a0b0c0d0e0f", GIVEN, "");
            Map<String, String> m = new LinkedHashMap<>(ok);
            m.put("key", "2b7e151628aed2a6abf7158809cf4f3c00");
            Expect.isTrue(refused(enc, data, m).contains("16, 24 or 32 bytes; this one is 17"), "key length: " + refused(enc, data, m));
            m.put("key", "abc");
            Expect.isTrue(refused(enc, data, m).contains("even number of hex digits"), "odd hex");
            m.put("key", "zz");
            Expect.isTrue(refused(enc, data, m).contains("hex"), "not hex");
            m.put("key", "");
            Expect.equal(refused(enc, data, m), "enter the key", "no key");
            m = new LinkedHashMap<>(ok); m.put("iv", "0001");
            Expect.isTrue(refused(enc, data, m).contains("needs a 16-byte IV; this one is 2"), "IV length");
            m.put("iv", "");
            Expect.equal(refused(enc, data, m), "enter the IV", "no IV");
            Expect.isTrue(refused(enc, new byte[5], ok).contains("whole number of 16-byte blocks"), "no padding, a short block");
            Map<String, String> p = new LinkedHashMap<>(ok); p.put("padding", "PKCS#7 padding");
            Expect.isTrue(refused(dec, new byte[5], p) != null, "a ciphertext that is not blocks");
            Expect.isTrue(refused(dec, new byte[16], p).contains("padding is wrong"), "sixteen zero bytes under this key do not end in padding");
            Map<String, String> front = new LinkedHashMap<>(ok); front.put("ivWhere", FRONT);
            Expect.isTrue(refused(dec, new byte[10], front).contains("shorter than the 16-byte IV"), "IV in front of too little");
            Map<String, String> base64 = new LinkedHashMap<>(ok);
            base64.put("keyFormat", CryptoOps.BASE64); base64.put("key", Base64Helper.of(HEX.parseHex(NIST_KEY)));
            Expect.equal(hex(run(enc, HEX.parseHex(NIST_PLAIN), base64)).substring(0, 32), "7649abac8119b246cee98e9b12e9197d", "a Base64 key");
            base64.put("key", "not base64!!");
            Expect.isTrue(refused(enc, data, base64).contains("not Base64"), "bad Base64");
            Map<String, String> text = new LinkedHashMap<>(ok);
            text.put("keyFormat", CryptoOps.TEXT); text.put("key", "0123456789abcdef");
            Expect.equal(run(enc, data, text).length, 16, "a 16-character text key is 16 bytes");
            text.put("key", "café-café-café");
            Expect.isTrue(refused(enc, data, text).contains("this one is"), "non-ASCII text counts its UTF-8 bytes");
        });

        Harness.test("HMAC matches RFC 4231, with the key as text, hex or Base64", () -> {
            HmacOp op = new HmacOp();
            Map<String, String> m = new LinkedHashMap<>(CryptoOps.initial(op));
            m.put("keyFormat", CryptoOps.HEX); m.put("key", "0b".repeat(20)); m.put("algorithm", "SHA-256");
            byte[] hi = "Hi There".getBytes(StandardCharsets.US_ASCII);
            Expect.equal(hex(run(op, hi, m)), "b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7", "test case 1, SHA-256");
            m.put("algorithm", "SHA-512");
            Expect.equal(hex(run(op, hi, m)), "87aa7cdea5ef619d4ff0b4241a1d6cb02379f4e2ce4ec2787ad0b30545e17cdedaa833b7d6b8a702038b274eaea3f4e4be9d914eeb61f1702e696c203a126854", "test case 1, SHA-512");
            m.put("keyFormat", CryptoOps.TEXT); m.put("key", "Jefe"); m.put("algorithm", "SHA-256");
            byte[] what = "what do ya want for nothing?".getBytes(StandardCharsets.US_ASCII);
            Expect.equal(hex(run(op, what, m)), "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843", "test case 2, a text key");
            String viaText = hex(run(op, what, m));
            m.put("keyFormat", CryptoOps.HEX); m.put("key", "4a656665");
            Expect.equal(hex(run(op, what, m)), viaText, "the same key in hex");
            m.put("keyFormat", CryptoOps.BASE64); m.put("key", "SmVmZQ");
            Expect.equal(hex(run(op, what, m)), viaText, "…and in Base64 without padding");
            m.put("key", "");
            Expect.equal(refused(op, what, m), "enter the key", "no key");
            for (String algorithm : new String[]{ "SHA-384", "SHA-1", "MD5" }) {
                m.put("keyFormat", CryptoOps.TEXT); m.put("key", "k"); m.put("algorithm", algorithm);
                Expect.isTrue(run(op, what, m).length > 0, algorithm + " works");
            }
            Expect.equal(run(op, new byte[0], m).length, 16, "an empty message has an HMAC too");
        });

        Harness.test("JWT signing with HS256 gives the well-known token, and verifying the RFC 7515 example gives its claims", () -> {
            CryptoOp sign = new JwtSignOp(), verify = new JwtVerifyOp();
            Map<String, String> s = new LinkedHashMap<>(CryptoOps.initial(sign));
            s.put("algorithm", "HS256"); s.put("key", "your-256-bit-secret"); s.put("keyFormat", CryptoOps.TEXT);
            String claims = "{\"sub\":\"1234567890\",\"name\":\"John Doe\",\"iat\":1516239022}";
            Expect.equal(Bytes.str(run(sign, claims.getBytes(StandardCharsets.UTF_8), s)),
                    "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIiwibmFtZSI6IkpvaG4gRG9lIiwiaWF0IjoxNTE2MjM5MDIyfQ.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c",
                    "the token jwt.io shows for these claims");
            Map<String, String> v = new LinkedHashMap<>(CryptoOps.initial(verify));
            v.put("keyFormat", CryptoOps.BASE64);
            v.put("key", "AyM1SysPpbyDfgZld3umj1qzKObwVMkoqQ-EstJQLr_T-1qS0gZH75aKtMN3Yj0iPS4hcgUuTwjAzZr1Z9CAow");
            String rfc = "eyJ0eXAiOiJKV1QiLA0KICJhbGciOiJIUzI1NiJ9.eyJpc3MiOiJqb2UiLA0KICJleHAiOjEzMDA4MTkzODAsDQogImh0dHA6Ly9leGFtcGxlLmNvbS9pc19yb290Ijp0cnVlfQ.dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
            Expect.equal(Bytes.str(run(verify, rfc.getBytes(StandardCharsets.US_ASCII), v)), "{\"iss\":\"joe\",\r\n \"exp\":1300819380,\r\n \"http://example.com/is_root\":true}", "RFC 7515 appendix A.1");
            s.put("kid", "k1"); s.put("typ", "");
            String token = Bytes.str(run(sign, claims.getBytes(StandardCharsets.UTF_8), s));
            Expect.equal(new String(Jwt.unb64(token.split("\\.")[0]), StandardCharsets.UTF_8), "{\"alg\":\"HS256\",\"kid\":\"k1\"}", "typ left out, kid put in: " + token);
            s.put("kid", "a\"b\\c"); s.put("typ", "JWT");
            token = Bytes.str(run(sign, claims.getBytes(StandardCharsets.UTF_8), s));
            Expect.equal(new String(Jwt.unb64(token.split("\\.")[0]), StandardCharsets.UTF_8), "{\"alg\":\"HS256\",\"typ\":\"JWT\",\"kid\":\"a\\\"b\\\\c\"}", "a kid with a quote and a backslash is escaped");
            Expect.isTrue(refused(sign, new byte[0], s).contains("no claims"), "nothing to sign");
            s.put("key", "");
            Expect.equal(refused(sign, claims.getBytes(StandardCharsets.UTF_8), s), "enter the secret", "no secret");
        });

        Harness.test("RS256 and ES256 sign and verify with PEM keys; a changed token, another key, or a key of the wrong kind is refused", () -> {
            try {
                java.security.KeyPairGenerator rsaGen = java.security.KeyPairGenerator.getInstance("RSA");
                rsaGen.initialize(2048);
                java.security.KeyPair rsa = rsaGen.generateKeyPair(), otherRsa = rsaGen.generateKeyPair();
                java.security.KeyPairGenerator ecGen = java.security.KeyPairGenerator.getInstance("EC");
                ecGen.initialize(new java.security.spec.ECGenParameterSpec("secp256r1"));
                java.security.KeyPair ec = ecGen.generateKeyPair();
                ecGen.initialize(new java.security.spec.ECGenParameterSpec("secp384r1"));
                java.security.KeyPair ec384 = ecGen.generateKeyPair();
                CryptoOp sign = new JwtSignOp(), verify = new JwtVerifyOp();
                byte[] claims = "{\"sub\":\"a\"}".getBytes(StandardCharsets.UTF_8);

                Map<String, String> s = new LinkedHashMap<>(CryptoOps.initial(sign));
                s.put("algorithm", "RS256"); s.put("key", pem("PRIVATE KEY", rsa.getPrivate().getEncoded()));
                String rs = Bytes.str(run(sign, claims, s));
                Map<String, String> v = new LinkedHashMap<>(CryptoOps.initial(verify));
                v.put("key", pem("PUBLIC KEY", rsa.getPublic().getEncoded()));
                Expect.equal(Bytes.str(run(verify, rs.getBytes(StandardCharsets.US_ASCII), v)), "{\"sub\":\"a\"}", "RS256 round trip");
                Expect.equal(Jwt.unb64(rs.split("\\.")[2]).length, 256, "a 2048-bit RSA signature is 256 bytes");
                String[] parts = rs.split("\\.");
                String tampered = parts[0] + "." + Jwt.b64("{\"sub\":\"admin\"}".getBytes(StandardCharsets.UTF_8)) + "." + parts[2];
                Expect.isTrue(refused(verify, tampered.getBytes(StandardCharsets.US_ASCII), v).contains("signature does not match"), "changed claims");
                v.put("key", pem("PUBLIC KEY", otherRsa.getPublic().getEncoded()));
                Expect.isTrue(refused(verify, rs.getBytes(StandardCharsets.US_ASCII), v).contains("signature does not match"), "another key");

                s.put("algorithm", "ES256"); s.put("key", pem("PRIVATE KEY", ec.getPrivate().getEncoded()));
                String es = Bytes.str(run(sign, claims, s));
                Expect.equal(Jwt.unb64(es.split("\\.")[2]).length, 64, "an ES256 signature is two 32-byte numbers side by side, not DER");
                v.put("key", pem("PUBLIC KEY", ec.getPublic().getEncoded()));
                Expect.equal(Bytes.str(run(verify, es.getBytes(StandardCharsets.US_ASCII), v)), "{\"sub\":\"a\"}", "ES256 round trip");
                String[] ep = es.split("\\.");
                byte[] sig = Jwt.unb64(ep[2]);
                sig[10] ^= 1;
                Expect.isTrue(refused(verify, (ep[0] + "." + ep[1] + "." + Jwt.b64(sig)).getBytes(StandardCharsets.US_ASCII), v).contains("signature does not match"), "a changed signature");
                Expect.isTrue(refused(verify, (ep[0] + "." + ep[1] + "." + Jwt.b64(new byte[10])).getBytes(StandardCharsets.US_ASCII), v).contains("signature does not match"), "a signature of the wrong length");

                s.put("algorithm", "ES256"); s.put("key", pem("PRIVATE KEY", ec384.getPrivate().getEncoded()));
                Expect.isTrue(refused(sign, claims, s).contains("P-256 key; this one is P-384"), "ES256 with a P-384 key: " + refused(sign, claims, s));
                s.put("algorithm", "RS256"); s.put("key", pem("PRIVATE KEY", ec.getPrivate().getEncoded()));
                Expect.isTrue(refused(sign, claims, s).contains("needs an RSA key; this is a EC key"), "RS256 with an EC key");
                s.put("algorithm", "ES384"); s.put("key", pem("PRIVATE KEY", ec384.getPrivate().getEncoded()));
                Expect.equal(Jwt.unb64(Bytes.str(run(sign, claims, s)).split("\\.")[2]).length, 96, "ES384 is 2 x 48 bytes");

                s.put("key", "not a pem");
                Expect.isTrue(refused(sign, claims, s).contains("PEM"), "text that is not PEM");
                s.put("key", "");
                Expect.isTrue(refused(sign, claims, s).contains("enter the key"), "no key");
                s.put("key", pem("PUBLIC KEY", ec384.getPublic().getEncoded()));
                Expect.isTrue(refused(sign, claims, s).contains("private key"), "a public key to sign with");
                v.put("key", pem("PRIVATE KEY", ec.getPrivate().getEncoded()));
                Expect.isTrue(refused(verify, es.getBytes(StandardCharsets.US_ASCII), v).contains("public key"), "a private key to check with");
            } catch (java.security.GeneralSecurityException e) { throw new RuntimeException(e); }
        });

        Harness.test("a token that is unsigned, of an unknown algorithm, malformed, or confused between a secret and a public key is not passed", () -> {
            CryptoOp verify = new JwtVerifyOp();
            Map<String, String> v = new LinkedHashMap<>(CryptoOps.initial(verify));
            v.put("key", "secret"); v.put("keyFormat", CryptoOps.TEXT);
            String none = Jwt.b64("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8)) + "." + Jwt.b64("{}".getBytes(StandardCharsets.UTF_8)) + ".";
            Expect.isTrue(refused(verify, none.getBytes(StandardCharsets.US_ASCII), v).contains("unsigned"), "alg none");
            String lower = Jwt.b64("{\"alg\":\"hs256\"}".getBytes(StandardCharsets.UTF_8)) + "." + Jwt.b64("{}".getBytes(StandardCharsets.UTF_8)) + ".AAAA";
            Expect.isTrue(refused(verify, lower.getBytes(StandardCharsets.US_ASCII), v).contains("not checked here"), "an algorithm name in the wrong case is not HS256");
            Expect.isTrue(refused(verify, "a.b".getBytes(StandardCharsets.US_ASCII), v).contains("three parts"), "two parts");
            Expect.isTrue(refused(verify, "a.b.c.d".getBytes(StandardCharsets.US_ASCII), v).contains("three parts"), "four parts");
            Expect.isTrue(refused(verify, "!!.b.c".getBytes(StandardCharsets.US_ASCII), v).contains("Base64URL"), "not Base64URL");
            String noAlg = Jwt.b64("{\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8)) + "." + Jwt.b64("{}".getBytes(StandardCharsets.UTF_8)) + ".AAAA";
            Expect.isTrue(refused(verify, noAlg.getBytes(StandardCharsets.US_ASCII), v).contains("names no algorithm"), "no alg");
            Expect.isTrue(refused(verify, new byte[0], v).contains("three parts"), "nothing");
            String hs = Jwt.b64("{\"alg\":\"HS256\"}".getBytes(StandardCharsets.UTF_8)) + "." + Jwt.b64("{}".getBytes(StandardCharsets.UTF_8)) + ".AAAA";
            v.put("key", "-----BEGIN PUBLIC KEY-----\nMFkw\n-----END PUBLIC KEY-----");
            Expect.isTrue(refused(verify, hs.getBytes(StandardCharsets.US_ASCII), v).contains("PEM key"), "an HS256 token checked with a PEM public key is refused, not checked");
            v.put("key", "other");
            Expect.isTrue(refused(verify, hs.getBytes(StandardCharsets.US_ASCII), v).contains("signature does not match"), "a wrong secret");
            Expect.isTrue(refused(verify, (" " + hs + "\n").getBytes(StandardCharsets.US_ASCII), v).contains("signature does not match"), "white space around the token is not part of it");
        });

        Harness.test("the list has each operation once, with settings that have names, and no operation throws anything but a refusal on any input", () -> {
            Set<String> labels = new HashSet<>();
            Expect.equal(CryptoOps.items()[0], "Crypto ...", "the prompt");
            for (CryptoOp op : CryptoOps.all()) {
                Expect.isTrue(labels.add(op.label()), "no name twice: " + op.label());
                Expect.isTrue(op.label().startsWith(" "), "the list's style: " + op.label());
                Expect.isTrue(CryptoOps.find(op.label()) == op && CryptoOps.find(op.label().strip().toUpperCase()) == op, "found by its name, with or without the space or case");
                Set<String> ids = new HashSet<>();
                for (CryptoOp.Setting st : op.settings()) {
                    Expect.isTrue(ids.add(st.id()), op.label() + ": setting named once: " + st.id());
                    if (st.kind() == CryptoOp.Kind.CHOICE) Expect.isTrue(st.choices().contains(st.initial()), st.id() + " starts as one of its choices");
                }
                Expect.equal(CryptoOps.initial(op).keySet(), ids, "a start value for each setting");
            }
            Expect.isNull(CryptoOps.find("nope"), "not there");
            Expect.isNull(CryptoOps.find(null), "no name");
            Random random = new Random(7);
            for (CryptoOp op : CryptoOps.all()) {
                Map<String, String> m = new LinkedHashMap<>(CryptoOps.initial(op));
                m.put("key", "0123456789abcdef0123456789abcdef"); m.put("iv", "000102030405060708090a0b0c0d0e0f");
                for (int i = 0; i < 200; i++) {
                    byte[] junk = new byte[random.nextInt(80)];
                    random.nextBytes(junk);
                    try { op.run(junk, m); } catch (Transforms.Failure expected) { /* a refusal */ }
                    catch (RuntimeException e) { throw new AssertionError(op.label() + " threw " + e + " for " + hex(junk)); }
                }
            }
        });

        Harness.test("in the Decoder an operation's result opens in the pane below and follows the data above it", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            try {
                DecoderTool tool = new DecoderTool();
                java.awt.Container[] page = new java.awt.Container[1];
                javax.swing.SwingUtilities.invokeAndWait(() -> page[0] = (java.awt.Container) tool.tabs()[0].component());
                javax.swing.JTextArea first = firstArea(page[0]);
                javax.swing.SwingUtilities.invokeAndWait(() -> first.setText("what do ya want for nothing?"));
                javax.swing.SwingUtilities.invokeAndWait(() -> { });
                java.lang.reflect.Field stagesField = DecoderTool.class.getDeclaredField("stages");
                stagesField.setAccessible(true);
                Class<?> stageClass = Class.forName("osertsuite.decoder.DecoderTool$Stage");
                java.lang.reflect.Method apply = DecoderTool.class.getDeclaredMethod("applyCrypto", stageClass, CryptoOp.class, Map.class);
                apply.setAccessible(true);
                HmacOp op = new HmacOp();
                Map<String, String> m = new LinkedHashMap<>(CryptoOps.initial(op));
                m.put("key", "Jefe"); m.put("keyFormat", CryptoOps.TEXT); m.put("algorithm", "SHA-256");
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    try { apply.invoke(tool, ((List<?>) stagesField.get(tool)).get(0), op, m); } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
                });
                java.lang.reflect.Field data = stageClass.getDeclaredField("data");
                data.setAccessible(true);
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    try {
                        List<?> stages = (List<?>) stagesField.get(tool);
                        Expect.equal(stages.size(), 2, "a pane for the result, and nothing after it");
                        Expect.equal(hex((byte[]) data.get(stages.get(1))), "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843", "the HMAC");
                    } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
                });
                javax.swing.SwingUtilities.invokeAndWait(() -> first.setText("another"));
                javax.swing.SwingUtilities.invokeAndWait(() -> { });
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    try { Expect.isFalse(hex((byte[]) data.get(((List<?>) stagesField.get(tool)).get(1))).startsWith("5bdcc146"), "editing the data above runs it again"); }
                    catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
                });
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("the settings window paints, gives what was entered on OK, and nothing on Cancel", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            CryptoOp sign = new JwtSignOp();
            java.util.List<Map<String, String>> chosen = new java.util.ArrayList<>();
            edt(() -> {
                javax.swing.JDialog d = CryptoSettingsDialog.dialog(null, sign, CryptoOps.initial(sign), chosen);
                Expect.isTrue(d.getWidth() > 300 && d.getHeight() > 150, "the window has a size: " + d.getWidth() + "x" + d.getHeight());
                java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(d.getWidth(), d.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
                java.awt.Graphics2D g = img.createGraphics();
                d.getContentPane().paint(g);
                g.dispose();
                java.util.List<javax.swing.JTextArea> areas = found(d.getContentPane(), javax.swing.JTextArea.class);
                Expect.equal(areas.size(), 1, "the key is a box of several lines");
                areas.get(0).setText("secret");
                java.util.List<javax.swing.JTextField> fields = found(d.getContentPane(), javax.swing.JTextField.class);
                fields.get(fields.size() - 1).setText("key-1");
                pushButton(d, "OK");
                Expect.isFalse(d.isDisplayable(), "OK closes the window");
            });
            Expect.equal(chosen.size(), 1, "OK gives the settings");
            Expect.equal(chosen.get(0).get("key"), "secret", "with the key as entered");
            Expect.equal(chosen.get(0).get("kid"), "key-1", "and the kid");
            Expect.equal(chosen.get(0).get("typ"), "JWT", "and an untouched setting as it began");

            java.util.List<Map<String, String>> none = new java.util.ArrayList<>();
            edt(() -> {
                javax.swing.JDialog d = CryptoSettingsDialog.dialog(null, sign, CryptoOps.initial(sign), none);
                pushButton(d, "Cancel");
                Expect.isFalse(d.isDisplayable(), "Cancel closes the window");
            });
            Expect.isTrue(none.isEmpty(), "Cancel gives nothing");
        });
    }

    private static javax.swing.JTextArea firstArea(java.awt.Container c) {
        for (java.awt.Component k : c.getComponents()) {
            if (k instanceof javax.swing.JTextArea a && a.isEditable()) return a;
            if (k instanceof java.awt.Container kc) { javax.swing.JTextArea in = firstArea(kc); if (in != null) return in; }
        }
        return null;
    }

    private static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n" + java.util.Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(der) + "\n-----END " + type + "-----\n";
    }

    /** Base64 as the test needs it, without depending on what is under test. */
    private static final class Base64Helper {
        static String of(byte[] b) { return java.util.Base64.getEncoder().encodeToString(b); }
    }

    private static void edt(Runnable r) {
        try { javax.swing.SwingUtilities.invokeAndWait(r); }
        catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException x) throw x;
            if (e.getCause() instanceof Error x) throw x;
            throw new RuntimeException(e.getCause());
        } catch (InterruptedException e) { throw new RuntimeException(e); }
    }

    private static <T> java.util.List<T> found(java.awt.Container c, Class<T> type) {
        java.util.List<T> out = new java.util.ArrayList<>();
        for (java.awt.Component k : c.getComponents()) {
            if (type.isInstance(k)) out.add(type.cast(k));
            if (k instanceof java.awt.Container kc) out.addAll(found(kc, type));
        }
        return out;
    }

    private static void pushButton(javax.swing.JDialog d, String text) {
        for (javax.swing.JButton b : found(d.getContentPane(), javax.swing.JButton.class)) if (text.equals(b.getText())) { b.doClick(); return; }
        throw new AssertionError("no " + text + " button");
    }
}
