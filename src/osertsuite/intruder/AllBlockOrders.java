package osertsuite.intruder;

import java.util.Arrays;

/** Every different ordering of the blocks but the original, in order; for up to {@link #MAX_BLOCKS} blocks. */
final class AllBlockOrders implements Rearrangement {

    /** Most blocks whose every ordering is made: 8 blocks have 40,320, which fits {@link PayloadGenerator#CAP}; 9 have 362,880. */
    static final int MAX_BLOCKS = 8;

    @Override public String label() { return "every ordering of the blocks"; }

    @Override public String problem(BlockValue value) {
        return value.count() > MAX_BLOCKS
                ? osertsuite.i18n.I18n.t("{0} blocks have too many orderings; swap pairs of blocks instead, or use a larger block size.", value.count())
                : null;
    }

    @Override public long count(BlockValue value) {
        int n = value.count();
        if (n < 2) return 0;
        if (n > MAX_BLOCKS) return Long.MAX_VALUE;
        long[] sizes = new long[n];
        for (int d : value.ids()) sizes[d]++;
        long orderings = 1;
        for (int i = 2; i <= n; i++) orderings *= i;                       // n!, then divided by each group's factorial: exact at every step
        for (long g : sizes) for (long i = 2; i <= g; i++) orderings /= i;
        return orderings - 1;
    }

    @Override public void make(BlockValue value, PayloadCollector out) {
        if (value.count() < 2 || value.count() > MAX_BLOCKS) return;
        int[] id = value.ids();
        int[] first = new int[id.length];                                  // the first block of each id, which stands for all of them
        Arrays.fill(first, -1);
        for (int i = 0; i < id.length; i++) if (first[id[i]] < 0) first[id[i]] = i;
        int[] order = id.clone();
        Arrays.sort(order);                                                // the ids as they stand when sorted: the first ordering
        int[] blocks = new int[order.length];
        do {
            if (Arrays.equals(order, id)) continue;                        // the value as it was
            for (int k = 0; k < order.length; k++) blocks[k] = first[order[k]];
            if (!out.add(value.arranged(blocks))) return;
        } while (nextOrdering(order));
    }

    /** The next arrangement of the numbers in lexicographic order, in place; false after the last. */
    private static boolean nextOrdering(int[] a) {
        int i = a.length - 2;
        while (i >= 0 && a[i] >= a[i + 1]) i--;
        if (i < 0) return false;
        int j = a.length - 1;
        while (a[j] <= a[i]) j--;
        int t = a[i]; a[i] = a[j]; a[j] = t;
        for (int l = i + 1, r = a.length - 1; l < r; l++, r--) { t = a[l]; a[l] = a[r]; a[r] = t; }
        return true;
    }
}
