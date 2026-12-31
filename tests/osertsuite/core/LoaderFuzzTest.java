package osertsuite.core;

import osertsuite.fuzz.SeedsAccess;
import osertsuite.testkit.Fuzz;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** What the suite reads from a file or from a server's JSON, changed the way a damaged or hostile one is changed. */
public final class LoaderFuzzTest {

    private static byte[] json(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private static List<byte[]> jsonSeeds() {
        List<byte[]> r = new ArrayList<>();
        r.add(json("{\"a\":[1,2.5e3,-4,{\"b\":\"c\\u00e9\\n\"}],\"d\":{\"e\":null,\"f\":true,\"g\":false}}"));
        r.add(json("[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[1]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]"));
        r.add(json("{\"access_token\":\"abc\",\"expires_in\":3600,\"token_type\":\"Bearer\",\"scope\":\"a b\"}"));
        r.add(json("  \"just a string with \\\"escapes\\\" and \\ud83d\\ude00 \"  "));
        r.add(json("-0.5E+10"));
        return r;
    }

    private static byte[] serialized(Serializable o) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(b)) { oos.writeObject(o); }
        return b.toByteArray();
    }

    /** Reads every object the stream holds, the way a loader reads its blocks, and puts none of them to use. */
    private static void readAll(ObjectInputStream in) throws IOException, ClassNotFoundException {
        try (in) {
            for (int i = 0; i < 8; i++) in.readObject();
        } catch (java.io.EOFException end) { /* the end of the blocks */ }
    }

    public void run() {
        Harness.suite("fuzz: what the suite reads from a file or a server's JSON");

        Harness.test("JSON text is parsed without a throw other than the parser's own, a hang or an over-large allocation", () ->
            Fuzz.target("json", jsonSeeds(), Fuzz.expecting(RuntimeException.class), Fuzz.Allowance.DEFAULT, input -> {
                try {
                    JsonValue v = JsonValue.parse(new String(input, StandardCharsets.UTF_8));
                    v.kind(); v.isObject(); v.toString();
                    JsonValue.parse(new String(input, StandardCharsets.UTF_8), true);
                } catch (NullPointerException | IndexOutOfBoundsException | ClassCastException | NegativeArraySizeException | ArithmeticException e) {
                    throw new AssertionError("the parser let a " + e + " out, which is a bug in it, not a refusal of the text", e);
                }
            }));

        Harness.test("the records of a project file are read, or refused, as safely", Fuzz.body(() -> {
            HttpService svc = new HttpService("example.com", 443, true);
            LogEntry entry = new LogEntry("proxy", svc, new HttpMessage(SeedsAccess.requests().get(1)));
            Map<String, String> settings = new LinkedHashMap<>();
            settings.put("k", "v");
            settings.put("proxy.port", "8080");
            WebSocketMessage ws = new WebSocketMessage(1, "example.com", WebSocketMessage.Direction.C2S,
                    WebSocketMessage.Op.TEXT, "hello".getBytes(StandardCharsets.UTF_8), false);
            List<byte[]> seeds = new ArrayList<>();
            seeds.add(serialized(entry));
            seeds.add(serialized(ws));
            seeds.add(serialized(new Scope()));
            seeds.add(serialized((Serializable) settings));
            seeds.add(serialized(new ArrayList<>(List.of("a", "b", 3))));
            Fuzz.Allowance deserialising = new Fuzz.Allowance(40L << 20, 512);   // an array of references may be named up to 8 million long
            // A damaged stream can also come out of the JDK as a ClassCastException or a NullPointerException (a back reference
            // to the wrong kind of thing); the loaders catch every Exception and skip the record. An Error, an out of memory or
            // a stack overflow, is what they cannot take, and is not on this list.
            List<Class<? extends Throwable>> refusals = Fuzz.expecting(IOException.class, ClassNotFoundException.class, RuntimeException.class);
            // The records as the loaders read them: rebuilt, with the casts, the way a history entry and a frame are.
            Fuzz.target("project-entry-index", List.of(serialized(entry), serialized(ws)), refusals, deserialising, input ->
                LogEntry.fromIndex(input, null));
            Fuzz.target("project-ws-index", List.of(serialized(ws), serialized(entry)), refusals, deserialising, input ->
                WebSocketMessage.fromIndex(input, null));
            Fuzz.target("project-snapshot", seeds, refusals, deserialising, input ->
                readAll(ProjectObjectFilter.forSnapshot(new ByteArrayInputStream(input))));
            Fuzz.target("project-archive", seeds, refusals, deserialising, input ->
                readAll(ProjectObjectFilter.forArchive(new ByteArrayInputStream(input))));
        }));
    }
}
