package osertsuite.decoder;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/** PBKDF2, DES and 3DES, and ChaCha20-Poly1305 in the Decoder, against RFC 6070, RFC 8439 and published DES vectors, and what each refuses. */
public final class DecoderMoreCryptoTest {

    private static final HexFormat HEX = HexFormat.of();
    private static final String GIVEN = "Use the IV above";
    private static final String FRONT = "In front of the data (put there when encrypting, read from there when decrypting)";

    private static String hex(byte[] b) { return HEX.formatHex(b); }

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
        Harness.suite("decoder more crypto");
        CryptoOp kdf = new Pbkdf2Op();

        Harness.test("the new operations are in the Decoder's list", () -> {
            for (String n : new String[]{"PBKDF2 (derive a key)", "DES / 3DES encrypt", "DES / 3DES decrypt", "ChaCha20-Poly1305 encrypt", "ChaCha20-Poly1305 decrypt"})
                Expect.isTrue(CryptoOps.find(n) != null, n);
        });

        Harness.test("PBKDF2 matches RFC 6070 (HMAC-SHA1) and the known SHA-256 vector", () -> {
            Map<String, String> v = values(kdf, "hash", "SHA-1", "salt", "salt", "saltFormat", CryptoOps.TEXT, "iterations", "1", "length", "20");
            Expect.equal(hex(run(kdf, utf8("password"), v)), "0c60c80f961f0e71f3a9b524af6012062fe037a6", "1 iteration");
            v.put("iterations", "2");
            Expect.equal(hex(run(kdf, utf8("password"), v)), "ea6c014dc72d6f8ccd1ed92ace1d41f0d8de8957", "2 iterations");
            v.put("iterations", "4096");
            Expect.equal(hex(run(kdf, utf8("password"), v)), "4b007901b765489abead49d926f721d065a429c1", "4096 iterations");
            Map<String, String> s = values(kdf, "hash", "SHA-256", "salt", "73616c74", "saltFormat", CryptoOps.HEX, "iterations", "1", "length", "32");
            Expect.equal(hex(run(kdf, utf8("password"), s)), "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b", "SHA-256, salt given as hex");
        });

        Harness.test("PBKDF2 refuses what would not work or would hang", () -> {
            Map<String, String> ok = values(kdf, "salt", "s", "iterations", "10", "length", "16");
            Expect.isTrue(refused(kdf, utf8("p"), values(kdf, "salt", "", "iterations", "10", "length", "16")).contains("salt"), "no salt");
            Expect.isTrue(refused(kdf, utf8("p"), values(kdf, "salt", "s", "iterations", "0", "length", "16")).contains("iterations"), "zero iterations");
            Expect.isTrue(refused(kdf, utf8("p"), values(kdf, "salt", "s", "iterations", "x", "length", "16")).contains("iterations"), "not a number");
            Expect.isTrue(refused(kdf, utf8("p"), values(kdf, "salt", "s", "iterations", "999999999", "length", "16")).contains("iterations"), "too many iterations");
            Expect.isTrue(refused(kdf, utf8("p"), values(kdf, "salt", "s", "iterations", "10", "length", "0")).contains("length"), "no length");
            Expect.isTrue(refused(kdf, utf8("p"), values(kdf, "salt", "s", "iterations", "10", "length", "100000")).contains("length"), "huge length");
            Expect.equal(run(kdf, new byte[0], ok).length, 16, "an empty password still derives a key");
        });

        Harness.test("PBKDF2 refuses a password that is not UTF-8 text and work that would freeze the window", () -> {
            Map<String, String> v = values(kdf, "salt", "s", "iterations", "10", "length", "16");
            Expect.isTrue(refused(kdf, new byte[]{(byte) 0xff, (byte) 0xfe}, v).contains("UTF-8"), "not text");
            Map<String, String> big = values(kdf, "hash", "SHA-512", "salt", "s", "iterations", "5000000", "length", "1024");
            Expect.isTrue(refused(kdf, utf8("p"), big).contains("too much work"), "iterations times blocks");
            Map<String, String> sha512 = values(kdf, "hash", "SHA-512", "salt", "73616c74", "saltFormat", CryptoOps.HEX, "iterations", "1", "length", "64");
            Expect.equal(hex(run(kdf, utf8("password"), sha512)),
                    "867f70cf1ade02cff3752599a3a53dc4af34c7a669815ae5d513554e1c8cf252c02d470a285a0501bad999bfe943c08f050235d7d68b1da55e63f73b60a57fce", "SHA-512");
        });

        CryptoOp denc = new DesOp(true), ddec = new DesOp(false);

        Harness.test("DES and 3DES match published vectors in ECB and round-trip in CBC", () -> {
            byte[] plain = HEX.parseHex("0123456789abcdef");
            Map<String, String> des = values(denc, "mode", "ECB", "padding", "No padding", "key", "133457799bbcdff1", "keyFormat", CryptoOps.HEX);
            Expect.equal(hex(run(denc, plain, des)), "85e813540f0ab405", "single DES, the classic vector");
            Map<String, String> tdes = values(denc, "mode", "ECB", "padding", "No padding",
                    "key", "0123456789abcdef23456789abcdef01456789abcdef0123", "keyFormat", CryptoOps.HEX);
            byte[] now = utf8("Now is the time for all ");
            String sealed = "314f8327fa7a09a84362760cc13ba7daff55c5f80faaac45";
            Expect.equal(hex(run(denc, now, tdes)), sealed, "3DES with three keys (checked against OpenSSL des-ede3)");
            Expect.equal(new String(run(ddec, HEX.parseHex(sealed), tdes), StandardCharsets.UTF_8), "Now is the time for all ", "3DES decrypt");
            Map<String, String> two = values(denc, "mode", "ECB", "padding", "No padding", "key", "0123456789abcdef23456789abcdef01", "keyFormat", CryptoOps.HEX);
            Map<String, String> three = values(denc, "mode", "ECB", "padding", "No padding", "key", "0123456789abcdef23456789abcdef010123456789abcdef", "keyFormat", CryptoOps.HEX);
            Expect.equal(hex(run(denc, now, two)), hex(run(denc, now, three)), "a 16-byte key is K1 K2 K1");
            Map<String, String> cbc = values(denc, "mode", "CBC", "padding", "PKCS#7 padding", "key", "0123456789abcdef23456789abcdef01456789abcdef0123",
                    "keyFormat", CryptoOps.HEX, "iv", "0001020304050607", "ivWhere", GIVEN);
            byte[] odd = utf8("not a whole block");
            byte[] c = run(denc, odd, cbc);
            Expect.equal(c.length, 24, "padded to whole blocks");
            Expect.equal(new String(run(ddec, c, cbc), StandardCharsets.UTF_8), "not a whole block", "CBC round trip");
        });

        Harness.test("DES puts a new IV in front and reads it back from there", () -> {
            Map<String, String> v = values(denc, "mode", "CBC", "padding", "PKCS#7 padding", "key", "133457799bbcdff1", "keyFormat", CryptoOps.HEX,
                    "iv", "", "ivWhere", FRONT);
            byte[] c = run(denc, utf8("hello"), v);
            Expect.equal(c.length, 8 + 8, "the 8-byte IV and one block");
            Expect.equal(new String(run(ddec, c, v), StandardCharsets.UTF_8), "hello", "round trip");
        });

        Harness.test("DES refuses a key of the wrong size, a wrong IV, and bad padding", () -> {
            Map<String, String> v = values(denc, "mode", "CBC", "padding", "PKCS#7 padding", "key", "0011223344", "keyFormat", CryptoOps.HEX, "iv", "0001020304050607");
            Expect.isTrue(refused(denc, utf8("x"), v).contains("16 or 24"), "key size");
            v.put("key", "133457799bbcdff1"); v.put("iv", "0001");
            Expect.isTrue(refused(denc, utf8("x"), v).contains("8-byte IV"), "IV size");
            v.put("iv", "0001020304050607");
            Expect.isTrue(refused(ddec, utf8("12345678"), v).contains("padding"), "garbage does not decrypt");
            Expect.isTrue(refused(ddec, utf8("short"), v).contains("blocks"), "not whole blocks");
        });

        CryptoOp cenc = new ChaCha20Poly1305Op(true), cdec = new ChaCha20Poly1305Op(false);
        String key = "808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f";
        String nonce = "070000004041424344454647";
        String aad = "50515253c0c1c2c3c4c5c6c7";
        String text = "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.";

        Harness.test("ChaCha20-Poly1305 matches RFC 8439 section 2.8.2", () -> {
            Map<String, String> v = values(cenc, "key", key, "keyFormat", CryptoOps.HEX, "nonce", nonce, "nonceWhere", GIVEN, "aad", aad, "aadFormat", CryptoOps.HEX);
            byte[] sealed = run(cenc, utf8(text), v);
            Expect.isTrue(hex(sealed).startsWith("d31a8d34648e60db7b86afbc53ef7ec2"), "ciphertext");
            Expect.isTrue(hex(sealed).endsWith("1ae10b594f09e26a7e902ecbd0600691"), "tag");
            Expect.equal(new String(run(cdec, sealed, v), StandardCharsets.UTF_8), text, "decrypts");
        });

        Harness.test("ChaCha20-Poly1305 refuses a changed byte, wrong associated data, and bad sizes", () -> {
            Map<String, String> v = values(cenc, "key", key, "keyFormat", CryptoOps.HEX, "nonce", nonce, "nonceWhere", GIVEN, "aad", "a");
            byte[] sealed = run(cenc, utf8("secret"), v);
            byte[] bad = sealed.clone(); bad[0] ^= 1;
            Expect.isTrue(refused(cdec, bad, v).contains("authentication"), "changed byte");
            Map<String, String> other = new LinkedHashMap<>(v); other.put("aad", "b");
            Expect.isTrue(refused(cdec, sealed, other).contains("authentication"), "other associated data");
            Expect.isTrue(refused(cdec, new byte[5], v).contains("shorter"), "less than a tag");
            Map<String, String> k = new LinkedHashMap<>(v); k.put("key", "0011");
            Expect.isTrue(refused(cenc, utf8("x"), k).contains("32"), "key size");
            Map<String, String> n = new LinkedHashMap<>(v); n.put("nonce", "0011");
            Expect.isTrue(refused(cenc, utf8("x"), n).contains("12-byte"), "nonce size");
        });

        Harness.test("empty data, hex written with separators, and no padding on a partial block", () -> {
            Map<String, String> v = values(cenc, "key", key, "keyFormat", CryptoOps.HEX, "nonce", nonce, "nonceWhere", GIVEN);
            Expect.equal(run(cenc, new byte[0], v).length, 16, "empty data still gets a tag");
            Map<String, String> sep = new LinkedHashMap<>(v);
            sep.put("key", key.replaceAll("(..)", "$1:").replaceAll(":$", "")); sep.put("nonce", "07 00 00 00 40 41 42 43 44 45 46 47");
            Expect.equal(hex(run(cenc, utf8("x"), sep)), hex(run(cenc, utf8("x"), v)), "separators are ignored");
            Map<String, String> ecb = values(denc, "mode", "ECB", "padding", "No padding", "key", "133457799bbcdff1", "keyFormat", CryptoOps.HEX);
            Expect.isTrue(refused(denc, utf8("12345"), ecb).contains("blocks"), "a partial block cannot be encrypted without padding");
            Map<String, String> front = values(ddec, "mode", "CBC", "padding", "PKCS#7 padding", "key", "133457799bbcdff1", "keyFormat", CryptoOps.HEX, "ivWhere", FRONT);
            Expect.isTrue(refused(ddec, new byte[8], front) != null, "an IV with nothing after it is refused");
        });

        Harness.test("ChaCha20-Poly1305 puts a new nonce in front and reads it back from there", () -> {
            Map<String, String> v = values(cenc, "key", key, "keyFormat", CryptoOps.HEX, "nonce", "", "nonceWhere", FRONT);
            byte[] a = run(cenc, utf8("hi"), v), b = run(cenc, utf8("hi"), v);
            Expect.equal(a.length, 12 + 2 + 16, "nonce, text, tag");
            Expect.isTrue(!hex(a).equals(hex(b)), "a new nonce each time");
            Expect.equal(new String(run(cdec, a, v), StandardCharsets.UTF_8), "hi", "round trip");
        });
    }
}
