package osertsuite.race;

import osertsuite.core.Bytes;
import osertsuite.race.h2.Hpack;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.ArrayList;
import java.util.List;

/** HPACK, the header compression of HTTP/2 (RFC 7541). */
public final class HpackTest {

    /** A block that has to be refused. */
    private interface Codec {
        void run() throws Hpack.HpackException;
    }

    private static final String LOCATION = "https://www.example.com";
    private static final String DATE_21 = "Mon, 21 Oct 2013 20:13:21 GMT";
    private static final String DATE_22 = "Mon, 21 Oct 2013 20:13:22 GMT";
    private static final String COOKIE = "foo=ASDJKHQKBZXOQWEOPIUAXQWEOIU; max-age=3600; version=1";

    private static byte[] hex(String text) {
        String digits = text.replace(" ", "");
        byte[] out = new byte[digits.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(digits.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    /** Header fields from alternating names and values. */
    private static List<String[]> fields(String... namesAndValues) {
        List<String[]> out = new ArrayList<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            out.add(new String[]{namesAndValues[i], namesAndValues[i + 1]});
        }
        return out;
    }

    private static List<String[]> decode(Hpack.Decoder decoder, String block) {
        try {
            return decoder.decode(hex(block));
        } catch (Hpack.HpackException e) {
            throw new AssertionError("decoding " + block + " failed: " + e.getMessage());
        }
    }

    private static byte[] encode(Hpack.Encoder encoder, List<String[]> headers) {
        try {
            return encoder.encode(headers);
        } catch (Hpack.HpackException e) {
            throw new AssertionError("encoding failed: " + e.getMessage());
        }
    }

    /** The message of the refusal, or a failure if the block was accepted. */
    private static String refused(Codec body) {
        try {
            body.run();
        } catch (Hpack.HpackException e) {
            return e.getMessage() == null ? "" : e.getMessage();
        }
        throw new AssertionError("expected an HpackException");
    }

    private static void expectFields(List<String[]> actual, List<String[]> expected, String what) {
        Expect.equal(actual.size(), expected.size(), what + ": field count");
        for (int i = 0; i < expected.size(); i++) {
            Expect.equal(actual.get(i)[0], expected.get(i)[0], what + ": name of field " + i);
            Expect.equal(actual.get(i)[1], expected.get(i)[1], what + ": value of field " + i);
        }
    }

    public void run() {
        Harness.suite("race hpack");

        Harness.test("the four field representations of C.2 decode", () -> {
            expectFields(decode(new Hpack.Decoder(4096), "400a637573746f6d2d6b65790d637573746f6d2d686561646572"),
                    fields("custom-key", "custom-header"), "C.2.1 literal with indexing");
            expectFields(decode(new Hpack.Decoder(4096), "040c2f73616d706c652f70617468"),
                    fields(":path", "/sample/path"), "C.2.2 literal without indexing");
            expectFields(decode(new Hpack.Decoder(4096), "100870617373776f726406736563726574"),
                    fields("password", "secret"), "C.2.3 literal never indexed");
            expectFields(decode(new Hpack.Decoder(4096), "82"), fields(":method", "GET"), "C.2.4 indexed field");
            expectFields(decode(new Hpack.Decoder(4096), "bd"), fields("www-authenticate", ""),
                    "the last static entry, index 61, with no value");
        });

        Harness.test("the C.2 header lists round-trip through our encoder", () -> {
            List<List<String[]>> lists = List.of(
                    fields("custom-key", "custom-header"),
                    fields(":path", "/sample/path"),
                    fields("password", "secret"),
                    fields(":method", "GET"));
            Hpack.Encoder encoder = new Hpack.Encoder(4096);
            for (List<String[]> list : lists) {
                byte[] block = encode(encoder, list);
                Expect.equal(block[0] & 0xff, 0, "a literal without indexing starts with 0x00");
                expectFields(decode(new Hpack.Decoder(4096), Bytes.toHex(block)), list,
                        "round trip of " + list.get(0)[0]);
            }
        });

        Harness.test("the C.3 requests without Huffman decode in sequence", () -> {
            Hpack.Decoder decoder = new Hpack.Decoder(4096);
            expectFields(decode(decoder, "8286 8441 0f77 7777 2e65 7861 6d70 6c65 2e63 6f6d"),
                    fields(":method", "GET", ":scheme", "http", ":path", "/", ":authority", "www.example.com"),
                    "C.3.1 first request");
            expectFields(decode(decoder, "8286 84be 5808 6e6f 2d63 6163 6865"),
                    fields(":method", "GET", ":scheme", "http", ":path", "/", ":authority", "www.example.com",
                            "cache-control", "no-cache"),
                    "C.3.2 second request, :authority by dynamic index");
            expectFields(decode(decoder,
                            "8287 85bf 400a 6375 7374 6f6d 2d6b 6579 0c63 7573 746f 6d2d 7661 6c75 65"),
                    fields(":method", "GET", ":scheme", "https", ":path", "/index.html",
                            ":authority", "www.example.com", "custom-key", "custom-value"),
                    "C.3.3 third request, :authority by an older index");
        });

        Harness.test("the C.4 requests with Huffman decode in sequence", () -> {
            Hpack.Decoder decoder = new Hpack.Decoder(4096);
            expectFields(decode(decoder, "8286 8441 8cf1 e3c2 e5f2 3a6b a0ab 90f4 ff"),
                    fields(":method", "GET", ":scheme", "http", ":path", "/", ":authority", "www.example.com"),
                    "C.4.1 www.example.com");
            expectFields(decode(decoder, "8286 84be 5886 a8eb 1064 9cbf"),
                    fields(":method", "GET", ":scheme", "http", ":path", "/", ":authority", "www.example.com",
                            "cache-control", "no-cache"),
                    "C.4.2 no-cache");
            expectFields(decode(decoder, "8287 85bf 4088 25a8 49e9 5ba9 7d7f 8925 a849 e95b b8e8 b4bf"),
                    fields(":method", "GET", ":scheme", "https", ":path", "/index.html",
                            ":authority", "www.example.com", "custom-key", "custom-value"),
                    "C.4.3 custom-key and custom-value");
        });

        Harness.test("the C.5 responses decode with a table of 256 octets", () -> {
            Hpack.Decoder decoder = new Hpack.Decoder(256);
            expectFields(decode(decoder, "4803 3330 3258 0770 7269 7661 7465 611d 4d6f 6e2c 2032 3120 4f63 7420"
                            + "3230 3133 2032 303a 3133 3a32 3120 474d 546e 1768 7474 7073 3a2f 2f77 7777 2e65"
                            + "7861 6d70 6c65 2e63 6f6d"),
                    fields(":status", "302", "cache-control", "private", "date", DATE_21, "location", LOCATION),
                    "C.5.1 first response");
            expectFields(decode(decoder, "4803 3330 37c1 c0bf"),
                    fields(":status", "307", "cache-control", "private", "date", DATE_21, "location", LOCATION),
                    "C.5.2 second response, :status 302 evicted");
            expectFields(decode(decoder, "88c1 611d 4d6f 6e2c 2032 3120 4f63 7420 3230 3133 2032 303a 3133"
                            + "3a32 3220 474d 54c0 5a04 677a 6970 7738 666f 6f3d 4153 444a 4b48 514b 425a 584f"
                            + "5157 454f 5049 5541 5851 5745 4f49 553b 206d 6178 2d61 6765 3d33 3630 303b 2076"
                            + "6572 7369 6f6e 3d31"),
                    fields(":status", "200", "cache-control", "private", "date", DATE_22, "location", LOCATION,
                            "content-encoding", "gzip", "set-cookie", COOKIE),
                    "C.5.3 third response, evictions during the block");
        });

        Harness.test("the C.6 responses with Huffman decode with a table of 256 octets", () -> {
            Hpack.Decoder decoder = new Hpack.Decoder(256);
            expectFields(decode(decoder, "4882 6402 5885 aec3 771a 4b61 96d0 7abe 9410 54d4 44a8 2005 9504 0b81"
                            + "66e0 82a6 2d1b ff6e 919d 29ad 1718 63c7 8f0b 97c8 e9ae 82ae 43d3"),
                    fields(":status", "302", "cache-control", "private", "date", DATE_21, "location", LOCATION),
                    "C.6.1 first response");
            expectFields(decode(decoder, "4883 640e ffc1 c0bf"),
                    fields(":status", "307", "cache-control", "private", "date", DATE_21, "location", LOCATION),
                    "C.6.2 second response, :status 302 evicted");
            expectFields(decode(decoder, "88c1 6196 d07a be94 1054 d444 a820 0595 040b 8166 e084 a62d 1bff c05a"
                            + "839b d9ab 77ad 94e7 821d d7f2 e6c7 b335 dfdf cd5b 3960 d5af 2708 7f36 72c1 ab27 0fb5"
                            + "291f 9587 3160 65c0 03ed 4ee5 b106 3d50 07"),
                    fields(":status", "200", "cache-control", "private", "date", DATE_22, "location", LOCATION,
                            "content-encoding", "gzip", "set-cookie", COOKIE),
                    "C.6.3 third response, evictions during the block");
        });

        Harness.test("the encoder writes literal fields without indexing", () -> {
            List<String[]> headers = fields(":method", "GET", ":path", "/race", "x-empty", "",
                    "x-long", "a".repeat(200));
            byte[] block = encode(new Hpack.Encoder(4096), headers);
            Expect.equal(block[0] & 0xff, 0x00, "the block opens with the 0x00 of a literal without indexing");
            expectFields(decode(new Hpack.Decoder(4096), Bytes.toHex(block)), headers, "the same headers back");
        });

        Harness.test("a field is its 0x00 byte, the name and the value", () -> {
            byte[] block = encode(new Hpack.Encoder(4096), fields("x-empty", ""));
            Expect.equal(Bytes.toHex(block), "0007782d656d70747900", "seven name octets and an empty value");
        });

        Harness.test("a length of 127 or more takes a continuation octet", () -> {
            byte[] block = encode(new Hpack.Encoder(4096), fields("x-long", "a".repeat(200)));
            Expect.equal(block.length, 210, "zero, lengths, six name octets and 200 value octets");
            Expect.equal(block[8] & 0xff, 0x7f, "the 7-bit prefix is filled");
            Expect.equal(block[9] & 0xff, 200 - 127, "the rest follows in the next octet");
        });

        Harness.test("a dynamic table size update evicts and is honoured", () -> {
            Hpack.Decoder decoder = new Hpack.Decoder(4096);
            decode(decoder, "4001610131");           // a: 1, 34 octets
            decode(decoder, "4001620132");           // b: 2, 34 octets
            decode(decoder, "4001630133");           // c: 3, 34 octets, the table is 102
            expectFields(decode(decoder, "3f45be"), fields("c", "3"),
                    "a ceiling of 100 drops the oldest; index 62 is still the newest");
            Expect.isTrue(refused(() -> decoder.decode(hex("c0"))).contains("index 64"),
                    "the dropped entry can no longer be referenced");
        });

        Harness.test("an index past the table is refused", () -> {
            Expect.isTrue(refused(() -> new Hpack.Decoder(4096).decode(hex("be"))).contains("62"),
                    "index 62 with an empty dynamic table");
            Expect.isTrue(refused(() -> new Hpack.Decoder(4096).decode(hex("80"))).contains("index 0"),
                    "index zero is never valid");
        });

        Harness.test("bad Huffman padding is refused", () -> {
            Expect.isTrue(refused(() -> new Hpack.Decoder(4096).decode(hex("00016181ff"))).contains("padding"),
                    "eight one-bits cannot be padding, which stops at seven");
            Expect.isTrue(refused(() -> new Hpack.Decoder(4096).decode(hex("00016184ffffffff"))).contains("EOS"),
                    "the EOS code itself");
        });

        Harness.test("a truncated block is refused", () -> {
            Expect.isTrue(refused(() -> new Hpack.Decoder(4096).decode(hex("00"))).contains("truncated"),
                    "a name with no length");
            Expect.isTrue(refused(() -> new Hpack.Decoder(4096).decode(hex("0005616263"))).contains("truncated"),
                    "a value shorter than its length");
            Expect.isTrue(refused(() -> new Hpack.Decoder(4096).decode(hex("ff"))).contains("truncated"),
                    "an integer with no continuation");
        });

        Harness.test("a table size above the limit, or after a field, is refused", () -> {
            Expect.isTrue(refused(() -> new Hpack.Decoder(256).decode(hex("3fe11f"))).contains("4096"),
                    "a ceiling of 4096 against the allowed 256");
            Expect.isTrue(refused(() -> new Hpack.Decoder(4096).decode(hex("823f45"))).contains("after"),
                    "a size update after the first header field");
        });

        Harness.test("a realistic response block decodes", () -> {
            Hpack.Decoder decoder = new Hpack.Decoder(4096);
            String date = "Mon, 08 Dec 2026 12:00:00 GMT";
            String block = "88"                                                    // :status: 200
                    + "5f18" + Bytes.toHex(Bytes.bytes("text/html; charset=utf-8"))
                    + "5c04" + Bytes.toHex(Bytes.bytes("1234"))
                    + "611d" + Bytes.toHex(Bytes.bytes(date));
            expectFields(decode(decoder, block),
                    fields(":status", "200", "content-type", "text/html; charset=utf-8",
                            "content-length", "1234", "date", date),
                    "the response");
            expectFields(decode(decoder, "bebfc0"),
                    fields("date", date, "content-length", "1234", "content-type", "text/html; charset=utf-8"),
                    "the same fields by dynamic index in the next block");
        });
    }
}
