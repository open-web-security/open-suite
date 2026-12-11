import opensuite.core.SuiteContext;
import opensuite.proxy.ProxyServer;

import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * How much the proxy adds to a browser, measured the way browser benchmarks are: a real Chromium on a fixed page, every
 * sample in a cold browser context, the configurations interleaved in rotating order, a discarded warm-up, medians with
 * bootstrap intervals and a rank test, and an A/A control that says how much difference is only noise.
 * See tools/bench/README.md.
 */
public final class Bench {

    /** One way of loading: not through the proxy, or through it with some system properties set (a tuning). */
    private record Config(String name, boolean viaProxy, Map<String, String> properties) {}

    private record Sample(Map<String, Double> metrics) {}

    public static void main(String[] args) throws Exception {
        int samples = 30, warmup = 3;
        String chrome = null;
        Path out = Path.of("bench-out");
        List<String> chosen = new ArrayList<>();
        Map<String, Map<String, String>> tunings = new LinkedHashMap<>();
        Map<String, String> baselineProperties = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--samples" -> samples = Integer.parseInt(args[++i]);
                case "--warmup" -> warmup = Integer.parseInt(args[++i]);
                case "--scenarios" -> chosen.addAll(Arrays.asList(args[++i].split(",")));
                case "--tuning" -> { String[] t = args[++i].split("=", 2); tunings.put(t[0], properties(t[1])); }
                case "--baseline" -> baselineProperties.putAll(properties(args[++i]));
                case "--out" -> out = Path.of(args[++i]);
                case "--chrome" -> chrome = args[++i];
                case "--list" -> { Scenario.all().forEach((n, s) -> System.out.println(n + ": " + s.about())); return; }
                default -> throw new IllegalArgumentException("unknown option " + args[i] + " (see tools/bench/README.md)");
            }
        }
        Stats.selfTest();
        Map<String, Scenario> all = Scenario.all();
        if (chosen.isEmpty()) chosen.addAll(List.of("page", "warm", "listener"));
        for (String c : chosen) if (!all.containsKey(c)) throw new IllegalArgumentException("no scenario " + c + "; the scenarios are " + all.keySet());
        Files.createDirectories(out);

        // Every property a tuning sets is cleared for the baseline (the build's own value) unless --baseline pins it, so a tuning is only ever the difference.
        Set<String> touched = new LinkedHashSet<>(baselineProperties.keySet());
        tunings.values().forEach(t -> touched.addAll(t.keySet()));
        List<Config> configs = new ArrayList<>();
        configs.add(new Config("direct", false, Map.of()));
        configs.add(new Config("proxy-baseline", true, baselineProperties));
        configs.add(new Config("proxy-baseline-repeat (A/A)", true, baselineProperties));
        tunings.forEach((name, props) -> {
            Map<String, String> merged = new LinkedHashMap<>(baselineProperties);
            merged.putAll(props);
            configs.add(new Config("proxy-" + name, true, merged));
        });

        StringBuilder report = new StringBuilder("# Proxy page-load benchmark\n" + environment());
        try (Origin origin = new Origin(); Browser browser = new Browser(chrome)) {
            report.append("\n- browser: ").append(browser.version).append(" (headless)\n");
            SuiteContext ctx = new SuiteContext();
            ProxyServer proxy = new ProxyServer(ctx, Files.createTempDirectory("bench-ca"));
            int port;
            try (java.net.ServerSocket s = new java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { port = s.getLocalPort(); }
            proxy.listeners().get(0).port = port;
            proxy.listeners().get(0).http2 = false;   // both legs HTTP/1.1, so that the proxy is the only difference
            proxy.startAll();
            try {
                for (String name : chosen) {
                    Scenario sc = all.get(name);
                    System.out.println("scenario " + name + ": " + sc.about());
                    try (AutoCloseable condition = sc.condition(ctx)) {
                        origin.serve(sc.site());
                        report.append(run(sc, configs, touched, samples, warmup, origin, browser, port, out));
                    }
                }
            } finally {
                proxy.stopAll();
            }
        }
        Files.writeString(out.resolve("report.md"), report);
        System.out.println(report);
        System.exit(0);
    }

    private static Map<String, String> properties(String spec) {
        Map<String, String> m = new LinkedHashMap<>();
        // Properties are separated by ";" (or by "," when none holds a ";"), so that a value may itself be a list.
        for (String kv : spec.split(spec.contains(";") ? ";" : ",")) {
            String[] p = kv.split(":", 2);
            if (p.length < 2) throw new IllegalArgumentException("a property is written key:value, not \"" + kv + "\"");
            m.put(p[0], p[1]);
        }
        return m;
    }

    private static String run(Scenario sc, List<Config> configs, Set<String> touched, int samples, int warmup, Origin origin, Browser browser,
                              int proxyPort, Path out) throws Exception {
        String url = "https://127.0.0.1:" + origin.port() + "/";
        Map<String, List<Sample>> got = new LinkedHashMap<>();
        configs.forEach(c -> got.put(c.name(), new ArrayList<>()));
        for (int w = 0; w < warmup; w++) for (Config c : configs) sample(sc, c, touched, url, origin, browser, proxyPort);
        for (int i = 0; i < samples; i++) {
            for (int k = 0; k < configs.size(); k++) {   // rotating order: none is always first or last
                Config c = configs.get((i + k) % configs.size());
                got.get(c.name()).add(sample(sc, c, touched, url, origin, browser, proxyPort));
            }
            if ((i + 1) % 10 == 0) System.out.println("  " + (i + 1) + "/" + samples + " rounds");
        }
        touched.forEach(System::clearProperty);
        Files.writeString(out.resolve("samples-" + sc.name() + ".csv"), csv(got));
        return table(sc, got, samples, warmup);
    }

    private static Sample sample(Scenario sc, Config c, Set<String> touched, String url, Origin origin, Browser browser, int proxyPort) throws Exception {
        touched.forEach(System::clearProperty);
        c.properties().forEach(System::setProperty);
        if (sc.coldPool()) closeKeptConnections();
        origin.resetCounters();
        Thread.sleep(150);   // let the machine settle after the last context was torn down
        Map<String, Double> m = new LinkedHashMap<>(browser.measure(url, c.viaProxy() ? "http://127.0.0.1:" + proxyPort : null, sc.script()));
        m.put("origin_connections", (double) origin.connections());
        m.put("origin_requests", (double) origin.requests());
        return new Sample(m);
    }

    /** Ask the HTTP client to close what it keeps, when this build can; a build with no such method keeps nothing. */
    private static void closeKeptConnections() {
        try { opensuite.core.HttpClient.class.getMethod("closeIdle").invoke(null); }
        catch (NoSuchMethodException none) { /* nothing is kept */ }
        catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    private static double[] values(List<Sample> l, String metric) { return l.stream().mapToDouble(s -> s.metrics().getOrDefault(metric, 0.0)).toArray(); }

    private static String csv(Map<String, List<Sample>> got) {
        List<String> keys = new ArrayList<>(got.values().iterator().next().get(0).metrics().keySet());
        StringBuilder sb = new StringBuilder("config," + String.join(",", keys) + "\n");
        got.forEach((name, list) -> list.forEach(s -> {
            sb.append(name);
            for (String k : keys) sb.append(',').append(s.metrics().getOrDefault(k, 0.0));
            sb.append('\n');
        }));
        return sb.toString();
    }

    private static String table(Scenario sc, Map<String, List<Sample>> got, int samples, int warmup) {
        String p = sc.primary();
        StringBuilder sb = new StringBuilder("\n## Scenario " + sc.name() + ": " + sc.about() + "\n\n" + samples + " samples each, " + warmup + " warm-up rounds discarded. The compared number is `" + p + "` (ms).\n\n");
        List<String> others = new ArrayList<>(got.values().iterator().next().get(0).metrics().keySet());
        others.remove(p);
        sb.append("| configuration | ").append(p).append(" median | IQR | p90 | min | ").append(String.join(" (median) | ", others)).append(" (median) |\n|---|---|---|---|---|")
                .append("---|".repeat(others.size())).append('\n');
        got.forEach((name, list) -> {
            double[] v = values(list, p);
            sb.append(String.format("| %s | %.0f | %.0f | %.0f | %.0f |", name, Stats.median(v), Stats.iqr(v), Stats.percentile(v, 0.9), Arrays.stream(v).min().orElse(0)));
            for (String o : others) sb.append(String.format(" %.0f |", Stats.median(values(list, o))));
            sb.append('\n');
        });
        sb.append("\nDifference of the median with a 95% bootstrap interval and a Mann-Whitney p-value:\n\n| comparison | difference (ms) | 95% interval | p | reading |\n|---|---|---|---|---|\n");
        List<String> names = new ArrayList<>(got.keySet());
        for (String metric : sc.compared()) {
            String tag = sc.compared().size() > 1 ? metric + ": " : "";
            compare(sb, got, metric, "proxy-baseline", "direct", tag + "what the proxy costs");
            compare(sb, got, metric, "proxy-baseline-repeat (A/A)", "proxy-baseline", tag + "A/A: the same configuration twice, so noise");
            for (String n : names.subList(3, names.size())) {
                compare(sb, got, metric, n, "proxy-baseline", tag + "the tuning against the baseline");
                compare(sb, got, metric, n, "direct", tag + "what is left over direct");
            }
        }
        double[] base = values(got.get("proxy-baseline"), p);
        double spread = Stats.iqr(base) / Math.max(1, Stats.median(base));
        sb.append(String.format("%nSpread of the baseline (IQR over median): %.1f%%. %s%n", spread * 100,
                spread > 0.15 ? "High: the machine was busy, so distrust small differences and run again." : "Within what a quiet machine gives."));
        return sb.toString();
    }

    private static void compare(StringBuilder sb, Map<String, List<Sample>> got, String metric, String a, String b, String what) {
        double[] x = values(got.get(a), metric), y = values(got.get(b), metric);
        double[] ci = Stats.differenceInterval(x, y);
        double p = Stats.mannWhitneyP(x, y);
        String reading = (ci[0] > 0 || ci[1] < 0) && p < 0.05 ? "a real difference" : "no difference beyond noise";
        sb.append(String.format("| %s vs %s | %+.0f | %+.0f to %+.0f | %.3f | %s: %s |%n", a, b, Stats.median(x) - Stats.median(y), ci[0], ci[1], p, what, reading));
    }

    private static String environment() {
        StringBuilder sb = new StringBuilder("\n- date: " + java.time.Instant.now());
        sb.append("\n- java: ").append(System.getProperty("java.version")).append(", ").append(Runtime.getRuntime().availableProcessors()).append(" cores");
        try { sb.append("\n- load average at start: ").append(Files.readString(Path.of("/proc/loadavg")).split(" ")[0]); } catch (Exception ignored) { }
        sb.append("\n- os: ").append(System.getProperty("os.name")).append(' ').append(System.getProperty("os.version"));
        return sb.toString();
    }
}
