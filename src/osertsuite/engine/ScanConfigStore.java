package osertsuite.engine;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;

/**
 * Named scan configurations saved on disk, one properties file each under
 * {@code ~/.osertsuite/scan-configs}. The New scan wizard saves and loads them,
 * and Settings > Configuration library lists and removes them.
 */
public final class ScanConfigStore {

    private ScanConfigStore() {}

    private static final String EXT = ".properties";

    static Path dir() {
        return Path.of(System.getProperty("user.home"), ".osertsuite", "scan-configs");
    }

    /** A file-safe form of the name, keeping it readable. */
    private static String fileName(String name) {
        return name.trim().replaceAll("[^A-Za-z0-9 ._-]", "_") + EXT;
    }

    /** The saved names, sorted, ignoring case. */
    public static List<String> names() {
        List<String> out = new ArrayList<>();
        if (!Files.isDirectory(dir())) return out;
        try (Stream<Path> s = Files.list(dir())) {
            s.filter(p -> p.getFileName().toString().endsWith(EXT))
             .forEach(p -> {
                 String n = p.getFileName().toString();
                 out.add(n.substring(0, n.length() - EXT.length()));
             });
        } catch (IOException ignored) {}
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    public static boolean exists(String name) {
        return Files.exists(dir().resolve(fileName(name)));
    }

    public static void save(String name, ScanConfig c) throws IOException {
        Files.createDirectories(dir());
        Properties p = new Properties();
        p.setProperty("name", name.trim());
        p.setProperty("crawlDepth", String.valueOf(c.crawlDepth()));
        p.setProperty("crawlDurationMin", String.valueOf(c.crawlDurationMin()));
        p.setProperty("submitForms", String.valueOf(c.submitForms()));
        p.setProperty("ajaxSpider", String.valueOf(c.ajaxSpider()));
        p.setProperty("ajaxMaxDurationMin", String.valueOf(c.ajaxMaxDurationMin()));
        p.setProperty("ajaxMaxDepth", String.valueOf(c.ajaxMaxDepth()));
        p.setProperty("ajaxMaxStates", String.valueOf(c.ajaxMaxStates()));
        p.setProperty("attackStrength", c.attackStrength());
        p.setProperty("alertThreshold", c.alertThreshold());
        p.setProperty("injectableMask", String.valueOf(c.injectableMask()));
        p.setProperty("rpcMask", String.valueOf(c.rpcMask()));
        p.setProperty("delayMs", String.valueOf(c.delayMs()));
        p.setProperty("scanDurationMin", String.valueOf(c.scanDurationMin()));
        ScanConfig.Options o = c.more();
        p.setProperty("robots", String.valueOf(o.robots()));
        p.setProperty("sitemap", String.valueOf(o.sitemap()));
        p.setProperty("hiddenLinks", String.valueOf(o.hiddenLinks()));
        p.setProperty("clickAll", String.valueOf(o.clickAll()));
        p.setProperty("userAgent", o.userAgent());
        p.setProperty("crawlTimeoutSecs", String.valueOf(o.crawlTimeoutSecs()));
        p.setProperty("auditTimeoutSecs", String.valueOf(o.auditTimeoutSecs()));
        p.setProperty("maxLocations", String.valueOf(o.maxLocations()));
        p.setProperty("maxRequests", String.valueOf(o.maxRequests()));
        p.setProperty("graphqlCommon", String.valueOf(o.graphqlCommon()));
        p.setProperty("sitemapMax", String.valueOf(o.sitemapMax()));
        p.setProperty("apiDefinitions", String.valueOf(o.apiDefinitions()));
        p.setProperty("wsdl", String.valueOf(o.wsdl()));
        p.setProperty("graphql", String.valueOf(o.graphql()));
        p.setProperty("crawlPauseConsecutive", String.valueOf(o.crawlPause().consecutive()));
        p.setProperty("crawlPausePercent", String.valueOf(o.crawlPause().percent()));
        p.setProperty("auditPauseConsecutive", String.valueOf(o.auditPause().consecutive()));
        p.setProperty("auditPausePercent", String.valueOf(o.auditPause().percent()));
        p.setProperty("crawlRetries", String.valueOf(o.crawlRetries()));
        p.setProperty("authFailures", String.valueOf(o.authFailures()));
        p.setProperty("consolidatePassive", String.valueOf(o.consolidatePassive()));
        p.setProperty("maintainSession", String.valueOf(o.maintainSession()));
        p.setProperty("crawlStrategy", o.pace().strategy().name());
        p.setProperty("crawlSpeed", o.pace().speed().name());
        p.setProperty("checksEnable", String.join(",", o.checks().enable()));
        p.setProperty("checksDisable", String.join(",", o.checks().disable()));
        p.setProperty("pointsMax", String.valueOf(o.points().maxPerRequest()));
        p.setProperty("pointsFrequent", String.valueOf(o.points().frequentKinds()));
        p.setProperty("pointsFirstArrayOnly", String.valueOf(o.points().firstArrayElementOnly()));
        p.setProperty("pointsFailChecks", String.valueOf(o.points().failChecks()));
        if (o.skips() != null) {
            p.setProperty("skips", String.valueOf(o.skips().size()));
            for (int i = 0; i < o.skips().size(); i++) {
                ScanConfig.Skip s = o.skips().get(i);
                p.setProperty("skip." + i, s.allTests() + "\t" + s.parameter() + "\t" + s.matchType() + "\t" + s.expression());
            }
        }
        try (OutputStream out = Files.newOutputStream(dir().resolve(fileName(name)))) {
            p.store(out, "OSERT Suite scan configuration");
        }
    }

    public static ScanConfig load(String name) throws IOException {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(dir().resolve(fileName(name)))) {
            p.load(in);
        } catch (IllegalArgumentException damaged) {
            // A broken escape in the file is reported by Properties as an
            // IllegalArgumentException; the callers expect a file that will not
            // read to be an IOException, and let anything else through.
            throw new IOException("the saved configuration is damaged: " + damaged.getMessage(), damaged);
        }
        ScanConfig d = ScanConfig.preset("Balanced");   // defaults for anything missing
        return new ScanConfig(
                p.getProperty("name", name),
                num(p, "crawlDepth", d.crawlDepth()),
                num(p, "crawlDurationMin", d.crawlDurationMin()),
                bool(p, "submitForms", d.submitForms()),
                bool(p, "ajaxSpider", d.ajaxSpider()),
                num(p, "ajaxMaxDurationMin", d.ajaxMaxDurationMin()),
                num(p, "ajaxMaxDepth", d.ajaxMaxDepth()),
                num(p, "ajaxMaxStates", d.ajaxMaxStates()),
                p.getProperty("attackStrength", d.attackStrength()),
                p.getProperty("alertThreshold", d.alertThreshold()),
                num(p, "injectableMask", d.injectableMask()),
                num(p, "rpcMask", d.rpcMask()),
                num(p, "delayMs", d.delayMs()),
                num(p, "scanDurationMin", d.scanDurationMin()),
                options(p));
    }

    static ScanConfig.Options options(Properties p) {
        ScanConfig.Options d = ScanConfig.Options.DEFAULT;
        List<ScanConfig.Skip> skips = null;
        if (p.getProperty("skips") != null) {
            skips = new ArrayList<>();
            // Each skipped parameter is a line of its own, so the file cannot hold
            // more than it has lines; a damaged count past that would otherwise
            // be a loop of up to two billion lookups with the window frozen.
            for (int i = 0, n = Math.min(num(p, "skips", 0), p.size()); i < n; i++) {
                String[] f = p.getProperty("skip." + i, "").split("\t", 4);
                if (f.length == 4) skips.add(new ScanConfig.Skip(f[1], f[2], f[3], Boolean.parseBoolean(f[0])));
            }
        }
        return new ScanConfig.Options(bool(p, "robots", d.robots()), bool(p, "sitemap", d.sitemap()), bool(p, "hiddenLinks", d.hiddenLinks()), bool(p, "clickAll", d.clickAll()), p.getProperty("userAgent", d.userAgent()), num(p, "crawlTimeoutSecs", d.crawlTimeoutSecs()), num(p, "auditTimeoutSecs", d.auditTimeoutSecs()), num(p, "maxLocations", d.maxLocations()), num(p, "maxRequests", d.maxRequests()), skips, bool(p, "graphqlCommon", d.graphqlCommon()), num(p, "sitemapMax", d.sitemapMax()), bool(p, "apiDefinitions", d.apiDefinitions()), bool(p, "wsdl", d.wsdl()), bool(p, "graphql", d.graphql())).withCrawlPause(new ScanConfig.PauseLimits(num(p, "crawlPauseConsecutive", 0), num(p, "crawlPausePercent", 0))).withAuditPause(new ScanConfig.PauseLimits(num(p, "auditPauseConsecutive", 0), num(p, "auditPausePercent", 0))).withCrawlRetries(num(p, "crawlRetries", d.crawlRetries())).withAuthFailures(num(p, "authFailures", d.authFailures())).withConsolidatePassive(bool(p, "consolidatePassive", d.consolidatePassive())).withMaintainSession(bool(p, "maintainSession", d.maintainSession())).withPace(new CrawlPace(CrawlPace.strategyNamed(p.getProperty("crawlStrategy", "")), CrawlPace.speedNamed(p.getProperty("crawlSpeed", "")))).withChecks(new ScanConfig.CheckChoice(ids(p, "checksEnable"), ids(p, "checksDisable"))).withPoints(new ScanConfig.PointLimits(num(p, "pointsMax", 0), num(p, "pointsFrequent", 0), bool(p, "pointsFirstArrayOnly", false), num(p, "pointsFailChecks", 0)));
    }

    public static boolean delete(String name) {
        try { return Files.deleteIfExists(dir().resolve(fileName(name))); }
        catch (IOException e) { return false; }
    }

    private static int num(Properties p, String k, int def) {
        try { return Integer.parseInt(p.getProperty(k, String.valueOf(def)).trim()); }
        catch (NumberFormatException e) { return def; }
    }

    /** The numbers in a saved list, in a set: a number that is not one the engine gives is left out by the choice itself. */
    private static java.util.Set<String> ids(Properties p, String key) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        String text = p.getProperty(key, "");
        for (String id : text.split(",", ScanConfig.CheckChoice.MOST + 1)) if (!id.isBlank()) out.add(id.strip());
        return out;
    }

    private static boolean bool(Properties p, String k, boolean def) {
        return Boolean.parseBoolean(p.getProperty(k, String.valueOf(def)).trim());
    }
}
