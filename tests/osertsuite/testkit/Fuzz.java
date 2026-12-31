package osertsuite.testkit;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Feeds a parser bytes it was not written for, and says what it did with them.
 *
 * <p>A parser of what a browser or a server sends has three ways to fail a test that checks only the answers it
 * gives to good input: it throws something it never said it throws (a bug, and in a proxy that is one connection or a
 * thread lost), it does not come back, or it makes room for what the input <em>claims</em> and not for what the input
 * <em>is</em>. This kit takes seed inputs that are valid, changes them in the ways real attackers and broken peers do
 * (a flipped bit, a number made huge, a field repeated a thousand times, a cut in the middle), and runs the parser on each
 * result under all three checks.
 *
 * <p>The runs are repeatable: the same seed gives the same inputs. A failure names the input in hex, so it is a test of
 * its own to keep. The default is small enough to run with the suite; for a long run set
 * {@code -Dosertsuite.fuzz.iterations=200000} and, for other inputs, {@code -Dosertsuite.fuzz.seed=N}.
 */
public final class Fuzz {
    public static final long SEED = Long.getLong("osertsuite.fuzz.seed", 20261221L);
    public static final int ITERATIONS = Integer.getInteger("osertsuite.fuzz.iterations", 1500);
    /** How long one case may take; the kit's own test shortens it. */
    static volatile long timeLimitMs = Long.getLong("osertsuite.fuzz.timeLimitMs", 5000L);

    /**
     * What the calling thread has allocated so far. A JVM that cannot say would make every allocation check pass,
     * so it is asked to, and a test that cannot be made to measure fails instead of passing.
     */
    public static long allocatedBytes() {
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!mx.isThreadAllocatedMemorySupported()) throw new AssertionError("this JVM cannot say what a thread allocates, so no allocation can be checked");
        if (!mx.isThreadAllocatedMemoryEnabled()) mx.setThreadAllocatedMemoryEnabled(true);
        return mx.getCurrentThreadAllocatedBytes();
    }

    /** A test body that may throw what the code under test throws. */
    public interface Body { void run() throws Exception; }

    /** A body as a {@code Runnable} for the harness: a checked exception from the code under test fails the test. */
    public static Runnable body(Body b) {
        return () -> {
            try { b.run(); }
            catch (RuntimeException | Error e) { throw e; }
            catch (Exception e) { throw new AssertionError("unexpected " + e, e); }
        };
    }

    /** One parser run on one input. */
    public interface Case { void run(byte[] input) throws Exception; }

    /** What may be allocated for an input: a fixed part, and a part for each byte the input has. */
    public record Allowance(long fixedBytes, long perInputByte) {
        public static final Allowance DEFAULT = new Allowance(8L << 20, 64);
        long of(int inputLength) { return fixedBytes + perInputByte * inputLength; }
    }

    private static final byte[] INTERESTING = {0, 1, 0x7f, (byte) 0x80, (byte) 0xff, '\r', '\n', ':', ' ', ';', '\t', '%', '0', '9', 'f', '-'};

    /**
     * Run {@code c} on the seeds themselves and on {@code ITERATIONS} changes of them. {@code expected} are the exception
     * types the parser says it throws for input that is not what it should be: any other is a failure.
     */
    public static void target(String name, List<byte[]> seeds, List<Class<? extends Throwable>> expected, Allowance allow, Case c) {
        Random rnd = new Random(SEED ^ name.hashCode());
        List<byte[]> inputs = new ArrayList<>(seeds);
        for (int i = 0; i < ITERATIONS; i++) {
            byte[] base = seeds.get(rnd.nextInt(seeds.size()));
            byte[] other = seeds.get(rnd.nextInt(seeds.size()));
            int changes = 1 + rnd.nextInt(4);
            byte[] x = base;
            for (int k = 0; k < changes; k++) x = change(x, other, rnd);
            inputs.add(x);
        }
        for (int i = 0; i < inputs.size(); i++) check(name, i, inputs.get(i), expected, allow, c);
    }

    @SafeVarargs
    public static List<Class<? extends Throwable>> expecting(Class<? extends Throwable>... types) { return List.of(types); }

    private static void check(String name, int n, byte[] input, List<Class<? extends Throwable>> expected, Allowance allow, Case c) {
        allocatedBytes();   // fails here, once and plainly, on a JVM that cannot measure
        Throwable[] thrown = new Throwable[1];
        long[] allocated = new long[1];
        Thread t = new Thread(() -> {
            long before = allocatedBytes();
            try { c.run(input.clone()); }
            catch (Throwable e) { thrown[0] = e; }
            allocated[0] = allocatedBytes() - before;
        }, "fuzz-" + name);
        t.setDaemon(true);
        t.start();
        long limit = timeLimitMs;
        try { t.join(limit); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (t.isAlive()) {
            t.interrupt();   // a sleep or a wait ends; a thread that spins is left, and the failure names the input that made it
            fail(name, n, input, "did not come back in " + limit + " ms");
        }
        Throwable e = thrown[0];
        if (e instanceof AssertionError && expected.stream().noneMatch(k -> k.isInstance(e))) {
            fail(name, n, input, "the case itself failed: " + e.getMessage());
        }
        if (e != null) {
            boolean said = false;
            for (Class<? extends Throwable> k : expected) if (k.isInstance(e)) said = true;
            if (!said) fail(name, n, input, "threw " + e + " where only " + expected + " are meant to be thrown\n" + trace(e));
        }
        if (allocated[0] > allow.of(input.length)) {
            fail(name, n, input, "allocated " + allocated[0] + " bytes for an input of " + input.length + " (allowed " + allow.of(input.length) + ")");
        }
    }

    private static String trace(Throwable e) {
        StringBuilder b = new StringBuilder();
        StackTraceElement[] st = e.getStackTrace();
        for (int i = 0; i < Math.min(6, st.length); i++) b.append("    at ").append(st[i]).append('\n');
        return b.toString();
    }

    private static void fail(String name, int n, byte[] input, String what) {
        throw new AssertionError("fuzz " + name + " (seed " + SEED + ", input " + n + ", " + input.length + " bytes): " + what
                + "\n  input: " + hex(input, 400));
    }

    public static String hex(byte[] b, int max) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < Math.min(b.length, max); i++) s.append(String.format("%02x", b[i]));
        return b.length > max ? s + "..." : s.toString();
    }

    /** One change to {@code a}: {@code other} is where a splice takes its piece from. */
    static byte[] change(byte[] a, byte[] other, Random r) {
        if (a.length == 0) return new byte[]{(byte) r.nextInt(256)};
        int at = r.nextInt(a.length);
        switch (r.nextInt(10)) {
            case 0: { byte[] x = a.clone(); x[at] ^= (byte) (1 << r.nextInt(8)); return x; }
            case 1: { byte[] x = a.clone(); x[at] = INTERESTING[r.nextInt(INTERESTING.length)]; return x; }
            case 2: { byte[] x = a.clone(); x[at] = (byte) r.nextInt(256); return x; }
            case 3: { int n = 1 + r.nextInt(8); byte[] x = new byte[a.length + n]; System.arraycopy(a, 0, x, 0, at);
                for (int i = 0; i < n; i++) x[at + i] = (byte) r.nextInt(256); System.arraycopy(a, at, x, at + n, a.length - at); return x; }
            case 4: { int n = 1 + r.nextInt(Math.min(16, a.length - at)); byte[] x = new byte[a.length - n];
                System.arraycopy(a, 0, x, 0, at); System.arraycopy(a, at + n, x, at, a.length - at - n); return x; }
            case 5: return java.util.Arrays.copyOf(a, at);   // cut short: a peer that went quiet or closed
            case 6: { int n = 1 + r.nextInt(Math.min(32, a.length - at)); int times = 2 + r.nextInt(40);
                byte[] x = new byte[a.length + n * (times - 1)]; System.arraycopy(a, 0, x, 0, at + n);
                for (int i = 1; i < times; i++) System.arraycopy(a, at, x, at + n * i, n);
                System.arraycopy(a, at + n, x, at + n * times, a.length - at - n); return x; }   // a piece said again and again
            case 7: { String num = r.nextBoolean() ? "99999999999999999999" : r.nextBoolean() ? "2147483648" : "-1";   // a number made huge, or negative
                byte[] d = num.getBytes(); byte[] x = new byte[a.length + d.length]; System.arraycopy(a, 0, x, 0, at);
                System.arraycopy(d, 0, x, at, d.length); System.arraycopy(a, at, x, at + d.length, a.length - at); return x; }
            case 8: { int n = Math.min(other.length, 1 + r.nextInt(24)); int from = r.nextInt(Math.max(1, other.length - n + 1));
                byte[] x = new byte[a.length + n]; System.arraycopy(a, 0, x, 0, at); System.arraycopy(other, from, x, at, n);
                System.arraycopy(a, at, x, at + n, a.length - at); return x; }   // a piece of another valid input
            default: { int n = 1 + r.nextInt(4000); byte[] x = new byte[a.length + n]; System.arraycopy(a, 0, x, 0, at);
                java.util.Arrays.fill(x, at, at + n, (byte) (r.nextBoolean() ? 'A' : '9')); System.arraycopy(a, at, x, at + n, a.length - at); return x; }   // a long run
        }
    }
}
