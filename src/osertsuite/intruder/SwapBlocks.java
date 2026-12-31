package osertsuite.intruder;

/** Exchanges two blocks at a time: every pair of blocks that differ, lower block first, in order. */
final class SwapBlocks implements Rearrangement {

    @Override public String label() { return "swap each pair of blocks"; }

    @Override public String problem(BlockValue value) { return null; }

    @Override public long count(BlockValue value) {
        int[] id = value.ids();
        long[] sizes = new long[id.length];
        for (int d : id) sizes[d]++;
        long n = id.length, pairs = n * (n - 1) / 2;
        for (long g : sizes) pairs -= g * (g - 1) / 2;                     // pairs of equal blocks change nothing
        return pairs;
    }

    @Override public void make(BlockValue value, PayloadCollector out) {
        int[] id = value.ids();
        int n = id.length;
        // runEnd[j]: where the run of equal blocks that j starts ends, so a block equal to i is skipped in one step.
        int[] runEnd = new int[n];
        for (int j = n - 1; j >= 0; j--) runEnd[j] = j + 1 < n && id[j + 1] == id[j] ? runEnd[j + 1] : j + 1;
        for (int i = 0; i < n - 1; i++)
            for (int j = i + 1; j < n; ) {
                if (id[j] == id[i]) { j = runEnd[j]; continue; }
                if (!out.add(value.swapped(i, j))) return;
                j++;
            }
    }
}
