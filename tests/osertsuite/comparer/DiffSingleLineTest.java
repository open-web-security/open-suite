package osertsuite.comparer;

import osertsuite.core.Bytes;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/**
 * A large item with no line breaks must still be compared, not shown whole as
 * changed.
 *
 * <p>Past the token cap both inputs become line tokens. When neither side holds
 * a line break that leaves one token each, so the line diff can only answer
 * "this token changed" and every byte of the item is coloured, even where the
 * two sides agree. The prefix/suffix split is the fallback the class documents
 * for exactly this case, and it is never reached, because the single line token
 * always fits the cell budget. A 20,000-byte body is compared byte by byte; one
 * byte more and the whole body is reported as modified.
 */
public final class DiffSingleLineTest {

    private static final int RUN = 30_000;

    public void run() {
        Harness.suite("comparer diff fallback");

        Harness.test("a large single line keeps the bytes both sides share", () -> {
            String x = "a".repeat(RUN) + "X" + "b".repeat(RUN);
            String y = "a".repeat(RUN) + "Y" + "b".repeat(RUN);

            List<Diff.Block> blocks = Diff.compare(Bytes.bytes(x), Bytes.bytes(y), false);

            Expect.equal(blocks.size(), 3, "blocks of a one-byte change in a large single line");
            Expect.equal(blocks.get(0).kind(), Diff.Kind.SAME, "the block holding the shared prefix");
            Expect.equal(blocks.get(0).left().length(), RUN, "the length of the shared prefix");
            Expect.equal(blocks.get(1).kind(), Diff.Kind.MODIFIED, "the block holding the changed byte");
            Expect.equal(blocks.get(1).left(), "X", "the changed byte on the left");
            Expect.equal(blocks.get(1).right(), "Y", "the changed byte on the right");
            Expect.equal(blocks.get(2).kind(), Diff.Kind.SAME, "the block holding the shared suffix");
            Expect.equal(blocks.get(2).left().length(), RUN, "the length of the shared suffix");
            Expect.equal(left(blocks), x, "the left pane text");
            Expect.equal(right(blocks), y, "the right pane text");
        });

        Harness.test("a word changed on a large single line colours only that word", () -> {
            StringBuilder x = new StringBuilder();
            StringBuilder y = new StringBuilder();
            for (int i = 0; i < 12_000; i++) {
                x.append('w').append(i).append(' ');
                y.append(i == 6_000 ? "changed" : "w" + i).append(' ');
            }

            List<Diff.Block> blocks = Diff.compare(Bytes.bytes(x.toString()), Bytes.bytes(y.toString()), true);

            Expect.equal(blocks.size(), 3, "blocks of a one-word change in a large single line");
            Expect.equal(blocks.get(1).kind(), Diff.Kind.MODIFIED, "the block holding the changed word");
            Expect.equal(blocks.get(1).left(), "w6000", "the changed word on the left");
            Expect.equal(blocks.get(1).right(), "changed", "the changed word on the right");
            Expect.equal(left(blocks), x.toString(), "the left pane text");
            Expect.equal(right(blocks), y.toString(), "the right pane text");
        });

        Harness.test("the same change under the cap is already shown byte by byte", () -> {
            // 18,001 bytes: under the 20,000-token cap, so the byte diff runs.
            String x = "a".repeat(9_000) + "X" + "b".repeat(9_000);
            String y = "a".repeat(9_000) + "Y" + "b".repeat(9_000);

            List<Diff.Block> blocks = Diff.compare(Bytes.bytes(x), Bytes.bytes(y), false);

            Expect.equal(blocks.size(), 3, "blocks of a one-byte change under the cap");
            Expect.equal(blocks.get(1).left(), "X", "the changed byte on the left");
        });

        Harness.test("a large multi-line pair is still aligned by line", () -> {
            StringBuilder x = new StringBuilder();
            StringBuilder y = new StringBuilder();
            for (int i = 0; i < 2_000; i++) {
                if (i == 1_000) y.append("inserted line\n");
                String line = "line " + i + " of a body large enough to pass the byte cap\n";
                x.append(line);
                y.append(line);
            }

            List<Diff.Block> blocks = Diff.compare(Bytes.bytes(x.toString()), Bytes.bytes(y.toString()), false);

            Expect.equal(blocks.size(), 3, "blocks of one inserted line in a large multi-line body");
            Expect.equal(blocks.get(1).kind(), Diff.Kind.ADDED, "the block holding the inserted line");
            Expect.equal(blocks.get(1).right(), "inserted line\n", "the inserted line");
            Expect.equal(left(blocks), x.toString(), "the left pane text");
            Expect.equal(right(blocks), y.toString(), "the right pane text");
        });
    }

    private static String left(List<Diff.Block> blocks) {
        StringBuilder out = new StringBuilder();
        for (Diff.Block b : blocks) out.append(b.left());
        return out.toString();
    }

    private static String right(List<Diff.Block> blocks) {
        StringBuilder out = new StringBuilder();
        for (Diff.Block b : blocks) out.append(b.right());
        return out.toString();
    }
}
