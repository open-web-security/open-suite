package osertsuite.comparer;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/**
 * A byte compare of two large items (the Comparer loads whole files) runs on
 * the EDT. Its memory must stay proportional to the input, or two files of a
 * few tens of MB exhaust the heap before the size caps are even consulted.
 */
public final class DiffMemoryTest {

    public void run() {
        Harness.suite("comparer diff memory");

        Harness.test("a byte compare of two 4 MB items allocates a bounded amount", () -> {
            byte[] a = new byte[4 << 20];
            byte[] b = new byte[4 << 20];
            new java.util.Random(1).nextBytes(a);
            new java.util.Random(2).nextBytes(b);
            com.sun.management.ThreadMXBean mx =
                    (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
            long before = mx.getCurrentThreadAllocatedBytes();
            List<Diff.Block> blocks = Diff.compare(a, b, false);
            long allocatedMb = (mx.getCurrentThreadAllocatedBytes() - before) >> 20;
            Expect.isFalse(blocks.isEmpty(), "the items differ");
            // 8 MB in; a few copies as strings is fine, one String object per byte is not.
            Expect.isTrue(allocatedMb < 96, "allocated " + allocatedMb + " MB for 8 MB of input");
        });
    }
}
