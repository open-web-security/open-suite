package osertsuite.decoder;

import osertsuite.core.Bytes;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Random;

/**
 * Base64 from the wire is often the URL-safe alphabet with the padding left
 * off, as every JWT is. The decoder skipped the characters it did not know,
 * so a token holding '-' or '_' came back as different bytes with no error,
 * and junk that held no base64 character at all came back as nothing.
 */
public final class DecoderBase64Test {

    private static byte[] dec(String in) {
        try { return Transforms.decode("base64", Bytes.bytes(in)); } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static String utf8(byte[] b) { return new String(b, StandardCharsets.UTF_8); }

    /** "decoded to [...]", "refused" or "threw <kind>", so one assertion can see every outcome. */
    private static String outcome(String in) {
        try {
            return "decoded to " + Arrays.toString(Transforms.decode("base64", Bytes.bytes(in)));
        } catch (Transforms.Failure e) {
            return "refused";
        } catch (Exception e) {
            return "threw " + e.getClass().getSimpleName();
        }
    }

    public void run() {
        Harness.suite("decoder base64");

        Harness.test("the URL-safe alphabet decodes to the bytes it stands for", () -> {
            byte[] data = { (byte) 0xfb, (byte) 0xff, (byte) 0xbf };
            String standard = Base64.getEncoder().encodeToString(data);      // +/+/  - both differing characters
            String urlSafe = Base64.getUrlEncoder().encodeToString(data);    // -_-_
            Expect.equal(standard, "+/+/", "the sample uses both characters that differ");
            Expect.isTrue(Arrays.equals(data, dec(standard)), "standard " + standard);
            Expect.isTrue(Arrays.equals(data, dec(urlSafe)), "url-safe " + urlSafe);
        });

        Harness.test("a URL-safe token without padding decodes to the text it holds", () -> {
            String token = "eyJxIjoiPz8_Pj4-In0";     // base64url of {"q":"???>>>"}
            String text = "{\"q\":\"???>>>\"}";
            Expect.isTrue(token.indexOf('-') >= 0 && token.indexOf('_') >= 0, "the token holds both characters that differ");
            Expect.equal(utf8(dec(token)), text, "payload of " + token);
        });

        Harness.test("URL-safe tokens of every length round-trip", () -> {
            Random random = new Random(19);
            for (int size = 0; size <= 70; size++) {
                byte[] data = new byte[size];
                random.nextBytes(data);
                String token = Base64.getUrlEncoder().withoutPadding().encodeToString(data);
                Expect.isTrue(Arrays.equals(data, dec(token)), size + " bytes as " + token);
            }
        });

        Harness.test("padding may be left off, and whitespace may break the lines", () -> {
            Expect.equal(utf8(dec("aGVsbG8")), "hello", "unpadded");
            Expect.equal(utf8(dec("aGVs\r\nbG8")), "hello", "wrapped and unpadded");
            Expect.equal(utf8(dec(" aGVsbG8= ")), "hello", "surrounded by spaces");
            Expect.equal(dec("").length, 0, "empty stays empty");
        });

        Harness.test("what is not base64 is refused, not skipped", () -> {
            for (String bad : new String[] { "!!!!", "aGVsbG8=!!!", "aGVs bG8=*", "a", "aGVsbG8=x", "aGVsbG8=-", "QQ==QQ==", "=" }) {
                Expect.equal(outcome(bad), "refused", "'" + bad + "'");
            }
        });

        Harness.test("smart decode recognises a token in the URL-safe alphabet", () -> {
            Expect.equal(Transforms.guess(Bytes.bytes("+_-_")), " base64", "url-safe guess");
        });
    }
}
