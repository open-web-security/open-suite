package osertsuite.testkit;

import java.io.IOException;
import java.util.List;

/** The fuzz kit itself: a harness that finds nothing is only worth something if it would find something. */
public final class FuzzTest {

    private static final List<byte[]> SEEDS = List.of("GET /a HTTP/1.1\r\nHost: h\r\n\r\n".getBytes(), "0123456789".getBytes());

    private static String failureOf(Fuzz.Case c, Fuzz.Allowance allow) {
        try { Fuzz.target("kit-self-test", SEEDS, Fuzz.expecting(IOException.class), allow, c); }
        catch (AssertionError e) { return e.getMessage(); }
        return null;
    }

    public void run() {
        Harness.suite("fuzz kit");

        Harness.test("a parser that throws what it does not say it throws is caught, and the input is named in hex", Fuzz.body(() -> {
            String f = failureOf(in -> { if (in.length > 3 && in[3] == 'x') throw new IOException("fine"); throw new IllegalStateException("a bug"); }, Fuzz.Allowance.DEFAULT);
            Expect.notNull(f, "an IllegalStateException goes unnoticed");
            Expect.isTrue(f.contains("threw") && f.contains("input: "), "the failure says what was thrown and on which input: " + f);
        }));

        Harness.test("what the parser says it throws is not a failure", () ->
            Expect.isNull(failureOf(in -> { throw new IOException("not a request"); }, Fuzz.Allowance.DEFAULT), "an IOException is allowed"));

        Harness.test("a parser that makes room for what the input claims is caught", Fuzz.body(() -> {
            String f = failureOf(in -> { byte[] room = new byte[40_000_000]; room[0] = 1; }, new Fuzz.Allowance(1L << 20, 64));
            Expect.notNull(f, "a 40 MB allocation for a few bytes goes unnoticed");
            Expect.isTrue(f.contains("allocated"), "the failure says it was the allocation: " + f);
        }));

        Harness.test("a parser that does not come back is caught", Fuzz.body(() -> {
            long was = Fuzz.timeLimitMs;
            Fuzz.timeLimitMs = 300;   // a case that sleeps for a minute is past that
            String f;
            try { f = failureOf(in -> { if (in.length > 0) Thread.sleep(60_000); }, Fuzz.Allowance.DEFAULT); }
            finally { Fuzz.timeLimitMs = was; }
            Expect.notNull(f, "a hang goes unnoticed");
            Expect.isTrue(f.contains("did not come back"), "the failure says it hung: " + f);
        }));

        Harness.test("the same seed gives the same inputs", Fuzz.body(() -> {
            StringBuilder a = new StringBuilder(), b = new StringBuilder();
            Fuzz.target("repeat", SEEDS, Fuzz.expecting(IOException.class), Fuzz.Allowance.DEFAULT, in -> a.append(Fuzz.hex(in, 8)).append(';'));
            Fuzz.target("repeat", SEEDS, Fuzz.expecting(IOException.class), Fuzz.Allowance.DEFAULT, in -> b.append(Fuzz.hex(in, 8)).append(';'));
            Expect.equal(a.toString(), b.toString(), "two runs see the same inputs");
            Expect.isTrue(a.length() > 100, "and there are inputs");
        }));
    }
}
