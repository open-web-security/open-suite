import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

/** What the origin serves for one scenario: pages and files by path, each with its own think time. Built, then never changed. */
final class Site {
    record Resource(byte[] body, String type, int delayMs) {}

    final Map<String, Resource> resources = new LinkedHashMap<>();
    /** Whether a POST to any path is answered with a short body after reading its own; scenarios that post set it. */
    boolean acceptsPosts;

    Site add(String path, byte[] body, String type, int delayMs) { resources.put(path, new Resource(body, type, delayMs)); return this; }

    Site html(String path, String html, int delayMs) { return add(path, html.getBytes(StandardCharsets.UTF_8), "text/html; charset=utf-8", delayMs); }

    /** The same bytes every run, so a difference between runs is never a difference of content. */
    static byte[] filler(long seed, int size, String prefix) {
        Random r = new Random(seed);
        byte[] b = new byte[size];
        for (int i = 0; i < size; i++) b[i] = (byte) ('a' + r.nextInt(26));
        byte[] p = prefix.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(p, 0, b, 0, Math.min(p.length, size));
        return b;
    }

    /** A page of {@code count} sub-resources in the usual mix (a sixth stylesheets, a third async scripts, the rest images). */
    static Site page(int count, int delayMs) {
        Site s = new Site();
        StringBuilder html = new StringBuilder("<!doctype html><html><head><meta charset=utf-8><title>bench</title>\n");
        int css = count / 6, js = count / 3, img = count - css - js;
        for (int i = 0; i < css; i++) { html.append("<link rel=stylesheet href=\"/r/css/").append(i).append(".css\">\n"); s.add("/r/css/" + i + ".css", filler(i, 8 * 1024, "/* css */ "), "text/css", delayMs); }
        for (int i = 0; i < js; i++) { html.append("<script async src=\"/r/js/").append(i).append(".js\"></script>\n"); s.add("/r/js/" + i + ".js", filler(100 + i, 30 * 1024, "// js "), "application/javascript", delayMs); }
        html.append("</head><body><h1>benchmark page</h1>\n");
        for (int i = 0; i < img; i++) { html.append("<img width=8 height=8 src=\"/r/img/").append(i).append(".png\">\n"); s.add("/r/img/" + i + ".png", filler(200 + i, 12 * 1024, ""), "image/png", delayMs); }
        html.append("</body></html>\n");
        return s.html("/", html.toString(), delayMs);
    }
}
