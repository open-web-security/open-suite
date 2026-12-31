package osertsuite.engine;

import osertsuite.gate.RecordWalk;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The engine's record of requests as the add-on hands it over: the records after the one the caller has, read by number, so
 * that an answer costs what it gives however long the record is.
 */
public final class RecordWalkTest {

    /** A record of requests: what is under each number, and which numbers were read. */
    private static final class Records implements RecordWalk.Reader<String> {
        final Map<Integer, String> held = new HashMap<>();
        final List<Integer> read = new ArrayList<>();
        int last;

        Records write(int from, int to) { for (int i = from; i <= to; i++) held.put(i, "r" + i); last = Math.max(last, to); return this; }

        @Override public String read(int id) throws Exception {
            read.add(id);
            String r = held.get(id);
            if ("unreadable".equals(r)) throw new Exception("malformed header");
            return r;
        }
    }

    public void run() {
        Harness.suite("the engine's record of requests, read by number");

        Harness.test("the records after the one the caller has are given oldest first, and no more than asked for", () -> {
            Records r = new Records().write(1, 10);
            RecordWalk.Walk<String> w = RecordWalk.after(3, r.last, 4, r);
            Expect.equal(w.found(), List.of("r4", "r5", "r6", "r7"), "the four after the third");
            Expect.equal(w.next(), 7, "the caller is at the last one given");
            Expect.isTrue(w.more(), "and is told there are more");
            Expect.equal(w.skipped(), 0, "none was passed over");
            w = RecordWalk.after(w.next(), r.last, 4, r);
            Expect.equal(w.found(), List.of("r8", "r9", "r10"), "the rest");
            Expect.equal(w.next(), 10, "up to the last written");
            Expect.isFalse(w.more(), "with no more to ask for");
        });

        Harness.test("only the numbers asked about are read, however long the record is", () -> {
            Records r = new Records().write(1, 400_000);
            RecordWalk.Walk<String> w = RecordWalk.after(1000, r.last, 500, r);
            Expect.equal(w.found().size(), 500, "five hundred are given");
            Expect.equal(r.read.size(), 500, "and five hundred are read, not all that are left");
            Expect.equal(r.read.get(0), 1001, "from the one after the caller's");
            Expect.isTrue(w.more(), "the rest are for the next answer");
        });

        Harness.test("a caller that has everything is given nothing and stays where it is", () -> {
            Records r = new Records().write(1, 5);
            RecordWalk.Walk<String> w = RecordWalk.after(5, r.last, 500, r);
            Expect.isTrue(w.found().isEmpty(), "nothing new");
            Expect.equal(w.next(), 5, "the place is kept");
            Expect.isFalse(w.more(), "no more");
            Expect.isTrue(r.read.isEmpty(), "nothing is read");
            w = RecordWalk.after(9, r.last, 500, r);
            Expect.equal(w.next(), 9, "a place past the end is kept too, not taken back");
        });

        Harness.test("a number with no record is passed over without counting, one that cannot be read is counted and said", () -> {
            Records r = new Records().write(1, 8);
            r.held.remove(2);
            r.held.remove(3);
            r.held.put(5, "unreadable");
            RecordWalk.Walk<String> w = RecordWalk.after(0, r.last, 4, r);
            Expect.equal(w.found(), List.of("r1", "r4", "r6"), "what could be read, in order");
            Expect.equal(w.skipped(), 1, "the one that could not is said");
            Expect.equal(w.next(), 6, "the fourth record looked at was number 6: the two numbers without a record are not among the four");
            Expect.isTrue(w.more(), "7 and 8 are left");
        });

        Harness.test("a long run of numbers without a record ends an answer, and the next goes on from there", () -> {
            Records r = new Records().write(1, 2);
            r.write(100_001, 100_003);   // everything between was taken out again
            int most = 10, calls = 0, at = 0;
            List<String> all = new ArrayList<>();
            while (true) {
                RecordWalk.Walk<String> w = RecordWalk.after(at, r.last, most, r);
                calls++;
                all.addAll(w.found());
                Expect.isTrue(w.next() > at || !w.more(), "each answer moves the caller on");
                Expect.isTrue(w.next() - at <= most * RecordWalk.NUMBERS_PER_RECORD, "and tries no more numbers than its share");
                at = w.next();
                if (!w.more()) break;
            }
            Expect.equal(all, List.of("r1", "r2", "r100001", "r100002", "r100003"), "every record is given once, in order");
            Expect.equal(at, 100_003, "the caller ends at the last written");
            Expect.isTrue(calls > 1, "over more than one answer");
        });
    }
}
