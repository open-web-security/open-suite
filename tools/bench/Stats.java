import java.util.Arrays;
import java.util.Random;

/** The statistics of a comparison: robust summaries and tests that assume nothing about the shape of load times. */
final class Stats {
    private Stats() { }

    static double median(double[] v) { return percentile(v, 0.5); }

    static double iqr(double[] v) { return percentile(v, 0.75) - percentile(v, 0.25); }

    static double percentile(double[] v, double q) {
        if (v.length == 0) return 0;
        double[] s = v.clone();
        Arrays.sort(s);
        double pos = q * (s.length - 1);
        int lo = (int) Math.floor(pos), hi = (int) Math.ceil(pos);
        return s[lo] + (s[hi] - s[lo]) * (pos - lo);
    }

    /** The 95% percentile-bootstrap interval of {@code median(x) - median(y)}; the same seed gives the same interval. */
    static double[] differenceInterval(double[] x, double[] y) {
        Random r = new Random(42);
        double[] d = new double[10_000];
        for (int i = 0; i < d.length; i++) d[i] = median(resample(x, r)) - median(resample(y, r));
        return new double[]{percentile(d, 0.025), percentile(d, 0.975)};
    }

    private static double[] resample(double[] v, Random r) {
        double[] o = new double[v.length];
        for (int i = 0; i < o.length; i++) o[i] = v[r.nextInt(v.length)];
        return o;
    }

    /** Two-sided Mann-Whitney U test (normal approximation, continuity correction, ties ranked together). */
    static double mannWhitneyP(double[] x, double[] y) {
        int n = x.length, m = y.length;
        double[][] all = new double[n + m][];
        for (int i = 0; i < n; i++) all[i] = new double[]{x[i], 0};
        for (int i = 0; i < m; i++) all[n + i] = new double[]{y[i], 1};
        Arrays.sort(all, (a, b) -> Double.compare(a[0], b[0]));
        double rankSumX = 0;
        for (int i = 0; i < all.length; ) {
            int j = i;
            while (j < all.length && all[j][0] == all[i][0]) j++;
            double rank = (i + 1 + j) / 2.0;
            for (int k = i; k < j; k++) if (all[k][1] == 0) rankSumX += rank;
            i = j;
        }
        double u = rankSumX - n * (n + 1) / 2.0, mean = n * m / 2.0, sd = Math.sqrt(n * m * (n + m + 1) / 12.0);
        if (sd == 0) return 1;
        return 2 * (1 - 0.5 * (1 + erf((Math.abs(u - mean) - 0.5) / sd / Math.sqrt(2))));
    }

    private static double erf(double x) {   // Abramowitz and Stegun 7.1.26, accurate to 1.5e-7
        double t = 1 / (1 + 0.3275911 * Math.abs(x));
        double y = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * Math.exp(-x * x);
        return x >= 0 ? y : -y;
    }

    /** Checks the statistics against known answers; the harness runs this first, so a broken test cannot give a confident report. */
    static void selfTest() {
        double[] a = {1, 2, 3, 4, 5};
        check(median(a) == 3, "median");
        check(percentile(a, 0.25) == 2 && percentile(a, 0.75) == 4, "quartiles");
        check(iqr(a) == 2, "iqr");
        double[] same = mannWhitneySame();
        check(mannWhitneyP(same, same) > 0.99, "the same sample twice is not different");
        double[] low = new double[30], high = new double[30];
        for (int i = 0; i < 30; i++) { low[i] = 100 + i % 5; high[i] = 200 + i % 5; }
        check(mannWhitneyP(low, high) < 0.001, "two clearly parted samples differ");
        double[] ci = differenceInterval(high, low);
        check(ci[0] > 90 && ci[1] < 110, "the interval holds the true difference of 100: " + ci[0] + " to " + ci[1]);
        double[] ciSame = differenceInterval(low, low);
        check(ciSame[0] <= 0 && ciSame[1] >= 0, "the interval of a sample against itself holds zero");
    }

    private static double[] mannWhitneySame() { return new double[]{3, 1, 4, 1, 5, 9, 2, 6, 5, 3, 5, 8, 9, 7, 9}; }

    private static void check(boolean ok, String what) { if (!ok) throw new IllegalStateException("statistics self-test failed: " + what); }
}
