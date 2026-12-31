package osertsuite.core;

import com.sun.net.httpserver.HttpServer;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** The check for a newer release: nothing in a release's file is believed until the project's signature on it holds. */
public final class ReleaseCheckTest {

    private static final String SUM = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private static byte[] sign(PrivateKey key, byte[] text) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(key);
        s.update(text);
        return bytes(Base64.getEncoder().encodeToString(s.sign()) + "\n");
    }

    private static String refused(Runnable r) {
        try { r.run(); return ""; } catch (IllegalArgumentException e) { return e.getMessage(); }
    }

    public void run() {
        Harness.suite("the check for a newer release");

        Harness.test("a signed release file gives its tag and its files' checksums", () -> {
            try {
                KeyPair k = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
                byte[] text = bytes("osert-suite 20270102-030405\n" + SUM + "  osert-suite-linux-x64.appimage\n" + SUM.replace('0', 'f') + "  osert-suite-windows-x64.zip\n");
                ReleaseCheck.Release r = ReleaseCheck.read(text, sign(k.getPrivate(), text), k.getPublic());
                Expect.equal(r.tag(), "20270102-030405", "the tag");
                Expect.equal(r.files().size(), 2, "two files");
                Expect.equal(r.files().get("osert-suite-linux-x64.appimage"), SUM, "a file's checksum by its name");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a file that was changed, or signed by another key, is refused before anything in it is read", () -> {
            try {
                KeyPair ours = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
                KeyPair theirs = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
                byte[] text = bytes("osert-suite 20270102-030405\n" + SUM + "  osert-suite-linux-x64.appimage\n");
                byte[] sig = sign(ours.getPrivate(), text);
                byte[] later = bytes("osert-suite 20270102-030406\n" + SUM + "  osert-suite-linux-x64.appimage\n");
                Expect.isTrue(refused(() -> ReleaseCheck.read(later, sig, ours.getPublic())).contains("not the project's"), "one digit of the tag changed");
                byte[] swapped = bytes("osert-suite 20270102-030405\n" + SUM.replace('0', '1') + "  osert-suite-linux-x64.appimage\n");
                Expect.isTrue(refused(() -> ReleaseCheck.read(swapped, sig, ours.getPublic())).contains("not the project's"), "a checksum changed");
                byte[] theirSig = sign(theirs.getPrivate(), text);
                Expect.isTrue(refused(() -> ReleaseCheck.read(text, theirSig, ours.getPublic())).contains("not the project's"), "signed by another key");
                Expect.isTrue(refused(() -> ReleaseCheck.read(text, bytes("!!not base64!!"), ours.getPublic())).contains("Base64"), "a signature that is not one");
                Expect.isTrue(refused(() -> ReleaseCheck.read(text, new byte[0], ours.getPublic())).contains("not the project's"), "an empty signature");
                Expect.isTrue(refused(() -> ReleaseCheck.read(new byte[ReleaseCheck.MOST_BYTES + 1], sig, ours.getPublic())).contains("larger"), "a file too large to be a release's");
                Expect.isTrue(refused(() -> ReleaseCheck.read(null, sig, ours.getPublic())).contains("missing"), "no file");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a signed file that is not a release's is refused too", () -> {
            try {
                KeyPair k = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
                for (String bad : new String[] {
                        "something else\n",
                        "osert-suite latest\n",
                        "osert-suite 20270102-030405\nnot a checksum line\n",
                        "osert-suite 20270102-030405\n" + SUM + "  ../../etc/passwd\n",
                        "osert-suite 20270102-030405\n" + SUM.toUpperCase(java.util.Locale.ROOT) + "  a.zip\n",
                        "osert-suite 20270102-030405\n\n" + SUM + "  a.zip\n" }) {
                    byte[] text = bytes(bad);
                    byte[] sig = sign(k.getPrivate(), text);
                    Expect.isFalse(refused(() -> ReleaseCheck.read(text, sig, k.getPublic())).isEmpty(), "refused: " + bad.replace("\n", "\\n"));
                }
                byte[] bare = bytes("osert-suite 20270102-030405");
                Expect.equal(ReleaseCheck.read(bare, sign(k.getPrivate(), bare), k.getPublic()).files().size(), 0, "a release with no file listed yet is still a release");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a later tag is newer; an earlier one, the same one and a build with no tag are not", () -> {
            Expect.isTrue(ReleaseCheck.newer("20270102-030405", "20261225-174815"), "a later day");
            Expect.isTrue(ReleaseCheck.newer("20261225-174816", "20261225-174815"), "a second later");
            Expect.isFalse(ReleaseCheck.newer("20261225-174815", "20261225-174815"), "the same");
            Expect.isFalse(ReleaseCheck.newer("20261224-213734", "20261225-174815"), "an earlier one");
            Expect.isFalse(ReleaseCheck.newer("20270102-030405", "dev"), "a development build is never told it is behind");
            Expect.isFalse(ReleaseCheck.newer("zzzzzzzz-zzzzzz", "20261225-174815"), "a tag that is not a time");
            Expect.isFalse(ReleaseCheck.newer(null, "20261225-174815"), "no tag");
        });

        Harness.test("the project's own key is an Ed25519 key", () -> {
            String algorithm = ReleaseCheck.projectKey().getAlgorithm();
            Expect.isTrue("Ed25519".equals(algorithm) || "EdDSA".equals(algorithm), "the key's kind: " + algorithm);
        });

        Harness.test("a check fetches the two files, following the site's redirect, and says newer, current or why it cannot tell", () -> {
            try { overTheWire(); } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    private static void overTheWire() throws Exception {
        KeyPair k = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Map<String, byte[]> files = new ConcurrentHashMap<>();
        HttpServer web = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        // The release site answers the latest link with a redirect to where it keeps the file.
        web.createContext("/latest/", x -> {
            x.getResponseHeaders().add("Location", "/kept/" + x.getRequestURI().getPath().substring("/latest/".length()));
            x.sendResponseHeaders(302, -1);
            x.close();
        });
        web.createContext("/kept/", x -> {
            byte[] b = files.get(x.getRequestURI().getPath().substring("/kept/".length()));
            if (b == null) { x.sendResponseHeaders(404, -1); x.close(); return; }
            x.sendResponseHeaders(200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        web.start();
        try {
            String base = "http://127.0.0.1:" + web.getAddress().getPort() + "/latest/";
            ReleaseCheck.Outcome none = ReleaseCheck.check(base, k.getPublic(), "20261225-174815");
            Expect.equal(none.kind(), ReleaseCheck.Kind.UNKNOWN, "a site with no signed file: nothing can be told");
            Expect.isTrue(none.reason().contains("404"), "and the reason says what the site answered: " + none.reason());

            byte[] text = bytes("osert-suite 20270102-030405\n" + SUM + "  osert-suite-linux-x64.appimage\n");
            files.put("release.txt", text);
            files.put("release.txt.sig", sign(k.getPrivate(), text));
            ReleaseCheck.Outcome newer = ReleaseCheck.check(base, k.getPublic(), "20261225-174815");
            Expect.equal(newer.kind(), ReleaseCheck.Kind.NEWER, "a later release is out: " + newer.reason());
            Expect.equal(newer.tag(), "20270102-030405", "its tag");
            Expect.equal(ReleaseCheck.check(base, k.getPublic(), "20270102-030405").kind(), ReleaseCheck.Kind.CURRENT, "the build is that release");
            Expect.equal(ReleaseCheck.check(base, k.getPublic(), "20270303-000000").kind(), ReleaseCheck.Kind.CURRENT, "the build is later than the site's");

            // Someone who can change what the site serves names a release of their own.
            files.put("release.txt", bytes("osert-suite 20280101-000000\n" + SUM + "  osert-suite-linux-x64.appimage\n"));
            ReleaseCheck.Outcome forged = ReleaseCheck.check(base, k.getPublic(), "20261225-174815");
            Expect.equal(forged.kind(), ReleaseCheck.Kind.UNKNOWN, "a file the signature does not cover is not believed");
            Expect.isTrue(forged.reason().contains("not the project's"), "and the reason says so: " + forged.reason());
            // The project's real key does not hold for a file signed by the test's.
            files.put("release.txt", text);
            Expect.equal(ReleaseCheck.check(base, ReleaseCheck.projectKey(), "20261225-174815").kind(), ReleaseCheck.Kind.UNKNOWN, "signed by a key that is not the project's");

            files.put("release.txt", new byte[ReleaseCheck.MOST_BYTES + 1]);
            Expect.equal(ReleaseCheck.check(base, k.getPublic(), "20261225-174815").kind(), ReleaseCheck.Kind.UNKNOWN, "a file too large is not read");
        } finally {
            web.stop(0);
        }
        ReleaseCheck.Outcome gone = ReleaseCheck.check("http://127.0.0.1:1/latest/", k.getPublic(), "20261225-174815");
        Expect.equal(gone.kind(), ReleaseCheck.Kind.UNKNOWN, "a site that cannot be reached");
        Expect.isTrue(gone.reason().contains("could not be reached"), "and the reason says so: " + gone.reason());
    }
}
