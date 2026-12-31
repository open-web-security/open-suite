package osertsuite.core;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;

/** The one place a message digest is taken: published vectors, and a name this JVM does not know. */
public final class DigestsTest {

    private static byte[] abc() { return "abc".getBytes(StandardCharsets.US_ASCII); }

    public void run() {
        Harness.suite("shared digests");

        Harness.test("SHA-256, SHA-1 and MD5 give the published answers for abc", () -> {
            Expect.equal(Bytes.toHex(Digests.sha256(abc())), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", "SHA-256");
            Expect.equal(Bytes.toHex(Digests.of("SHA-1", abc())), "a9993e364706816aba3e25717850c26c9cd0d89d", "SHA-1");
            Expect.equal(Bytes.toHex(Digests.of("MD5", abc())), "900150983cd24fb0d6963f7d28e17f72", "MD5");
        });

        Harness.test("a digest of nothing is the digest of the empty message", () ->
                Expect.equal(Bytes.toHex(Digests.sha256(new byte[0])), "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", "empty"));

        Harness.test("sha256Hex takes the text as UTF-8", () -> {
            Expect.equal(Digests.sha256Hex("abc"), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", "ASCII text");
            Expect.equal(Digests.sha256Hex("caf\u00e9"), Bytes.toHex(Digests.sha256("caf\u00e9".getBytes(StandardCharsets.UTF_8))), "accented text");
        });

        Harness.test("an algorithm the JVM does not know is refused by name", () -> {
            String said = null;
            try { Digests.of("NOPE-9", abc()); } catch (IllegalArgumentException e) { said = e.getMessage(); }
            Expect.isTrue(said != null && said.contains("NOPE-9"), "the refusal names the algorithm");
        });
    }
}
