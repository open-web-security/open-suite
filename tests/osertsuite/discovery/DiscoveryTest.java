package osertsuite.discovery;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Tests content discovery: candidate building from words + extensions, the hit
 * rule, and a live forced-browse run against a local server that serves a known
 * set of 200s and 404s.
 */
public final class DiscoveryTest {

    public void run() {
        Harness.suite("content discovery");

        Harness.test("candidates add extensions only to extensionless words and dedupe", () -> {
            List<String> c = Wordlist.candidates(List.of("admin", "robots.txt", "#comment", "/api"), List.of("php", ".bak"));
            Expect.isTrue(c.contains("/admin"), "bare word");
            Expect.isTrue(c.contains("/admin.php"), "word + ext");
            Expect.isTrue(c.contains("/admin.bak"), "leading dot in ext handled");
            Expect.isTrue(c.contains("/robots.txt"), "word with its own extension kept");
            Expect.isFalse(c.contains("/robots.txt.php"), "no extension added to a dotted word");
            Expect.isTrue(c.contains("/api"), "leading slash stripped then re-added");
            Expect.isFalse(c.contains("/#comment"), "comment skipped");
        });

        Harness.test("the thread count a run may use is bounded, whatever was typed", () -> {
            Expect.equal(ContentDiscovery.boundedThreads(10), 10, "an ordinary count stands");
            Expect.equal(ContentDiscovery.boundedThreads(5000), ContentDiscovery.MAX_THREADS,
                    "a huge typed count is clamped, not turned into a huge pool");
            Expect.equal(ContentDiscovery.boundedThreads(0), 1, "zero still gets one thread");
        });

        Harness.test("the hit rule accepts everything except 404 and errors", () -> {
            Expect.isTrue(ContentDiscovery.isHit(200), "200 is a hit");
            Expect.isTrue(ContentDiscovery.isHit(302), "302 is a hit");
            Expect.isTrue(ContentDiscovery.isHit(401), "401 is a hit");
            Expect.isFalse(ContentDiscovery.isHit(404), "404 is not");
            Expect.isFalse(ContentDiscovery.isHit(0), "error is not");
        });

        Harness.test("a live run finds the served paths and skips the 404s", () -> {
            ServerSocket server;
            try { server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress()); }
            catch (Exception e) { throw new RuntimeException(e); }
            Thread t = new Thread(() -> serve(server), "disco-fake");
            t.setDaemon(true);
            t.start();

            ContentDiscovery disco = new ContentDiscovery(null); // null ctx: no store side effects
            ConcurrentHashMap<String, Integer> hits = new ConcurrentHashMap<>();
            CountDownLatch done = new CountDownLatch(1);
            List<String> paths = List.of("/admin", "/robots.txt", "/missing", "/nope", "/login");
            disco.start(new HttpService("127.0.0.1", server.getLocalPort(), false), paths, 3, 0,
                    new ContentDiscovery.Listener() {
                        public void hit(String path, int status, int length) { hits.put(path, status); }
                        public void progress(int d, int total) {}
                        public void finished() { done.countDown(); }
                    });
            try { Expect.isTrue(done.await(10, TimeUnit.SECONDS), "run finished in time"); }
            catch (InterruptedException e) { throw new RuntimeException(e); }
            try { server.close(); } catch (Exception ignored) {}

            Expect.isTrue(hits.containsKey("/admin"), "/admin found");
            Expect.isTrue(hits.containsKey("/login"), "/login found");
            Expect.isTrue(hits.containsKey("/robots.txt"), "/robots.txt found");
            Expect.isFalse(hits.containsKey("/missing"), "/missing (404) not reported");
            Expect.isFalse(hits.containsKey("/nope"), "/nope (404) not reported");
        });

        linkTests();
        crawlTests();
        hardeningTests();
    }

    private static final HttpService HOST = new HttpService("example.org", 80, false);

    private static HttpMessage reply(String status, String type, String body) {
        return new HttpMessage(Bytes.bytes("HTTP/1.1 " + status + "\r\nContent-Type: " + type
                + "\r\nContent-Length: " + body.length() + "\r\n\r\n" + body));
    }

    private static List<String> linksIn(String type, String body, String path) {
        return LinkExtractor.links(reply("200 OK", type, body), path, HOST);
    }

    private void linkTests() {
        Harness.test("the end of a run is the last thing its listener hears, however many threads it has", () -> {
            // Nothing listens there, so every question ends at once and the threads finish together.
            int nobody;
            try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { nobody = s.getLocalPort(); }
            catch (java.io.IOException e) { throw new RuntimeException(e); }
            CountDownLatch over = new CountDownLatch(1);
            List<Integer> heard = new CopyOnWriteArrayList<>();
            List<String> paths = new java.util.ArrayList<>();
            for (int i = 0; i < 64; i++) paths.add("/" + i);
            new ContentDiscovery(null).start(new HttpService("127.0.0.1", nobody, false), paths, 16, 0, new ContentDiscovery.Listener() {
                @Override public void hit(String path, int status, int length) { }
                @Override public void progress(int done, int total) {
                    if (done % 2 == 1) Thread.yield();
                    heard.add(done);
                }
                @Override public void finished() { heard.add(-1); over.countDown(); }
            });
            try { Expect.isTrue(over.await(30, TimeUnit.SECONDS), "the run ends"); Thread.sleep(50); }
            catch (InterruptedException e) { throw new RuntimeException(e); }
            List<Integer> want = new java.util.ArrayList<>();
            for (int i = 0; i <= 64; i++) want.add(i);
            want.add(-1);
            Expect.equal(heard, want, "each count in order, then the end");
        });

        Harness.test("links in a page are resolved against the page's own path", () -> {
            List<String> l = linksIn("text/html",
                    "<a href=\"d\">x</a><a href='../c'>y</a><a href=/abs>z</a><img src=\"//example.org/pic.png\">"
                            + "<form action=\"http://example.org/post\"></form>", "/a/b/page.html");
            Expect.equal(l, List.of("/a/b/d", "/a/c", "/abs", "/pic.png", "/post"), "relative, parent, absolute, scheme-relative, absolute URL");
        });

        Harness.test("other hosts and non-page schemes are left out, and so are queries and fragments", () -> {
            List<String> l = linksIn("text/html",
                    "<a href=\"https://evil.test/x\">a</a><a href=\"http://example.org:8080/y\">b</a>"
                            + "<a href=\"mailto:a@b.c\">c</a><a href=\"javascript:void(0)\">d</a><a href=\"#top\">e</a>"
                            + "<a href=\"/list?page=2#end\">f</a><a href=\"data:text/plain,hi\">g</a><a href=\"\">h</a>"
                            + "<a href=\"http://EXAMPLE.org/Mixed\">i</a>", "/");
            Expect.equal(l, List.of("/list", "/Mixed"), "only the same host and port, without query or fragment");
        });

        Harness.test("a link a page repeats is reported once, and a damaged one does not stop the rest", () -> {
            List<String> l = linksIn("text/html", "<a href=\"/a\"><a href=\"/a\"><a href=\"http://[bad\"><a href=\"/b c\">", "/");
            Expect.equal(l, List.of("/a", "/b%20c"), "once each; the bad one skipped; a space escaped");
        });

        Harness.test("a robots file gives its allowed and disallowed paths and its sitemap, wildcards trimmed", () -> {
            List<String> l = linksIn("text/plain", "User-agent: *\nDisallow: /private/\nAllow: /pub$\nDisallow: /tmp/*.js\n"
                    + "Sitemap: http://example.org/map.xml\nDisallow:\n", "/robots.txt");
            Expect.equal(l, List.of("/private/", "/pub", "/tmp/", "/map.xml"), "paths in order, nothing from an empty rule");
        });

        Harness.test("a robots file of blank lines is read in one pass, and an empty rule takes nothing from the next line", () -> {
            long t0 = System.nanoTime();
            linksIn("text/plain", "\n".repeat(200_000) + " \t\r\n".repeat(50_000), "/robots.txt");
            Expect.isTrue((System.nanoTime() - t0) / 1_000_000 < 3000, "finished quickly");
            Expect.equal(linksIn("text/plain", "Disallow:\n/next\n", "/robots.txt"), List.of(), "no path from an empty rule");
        });

        Harness.test("a plain text file other than robots is not read for links", () -> {
            Expect.equal(linksIn("text/plain", "see /secret here\nDisallow: /x", "/notes.txt"), List.of(), "no links");
        });

        Harness.test("a sitemap gives the addresses in its loc elements", () -> {
            List<String> l = linksIn("application/xml", "<urlset><url><loc>http://example.org/one</loc></url>"
                    + "<url><loc> /two </loc></url><url><loc>http://other.test/x</loc></url></urlset>", "/sitemap.xml");
            Expect.equal(l, List.of("/one", "/two"), "same-host entries only");
        });

        Harness.test("a script gives the paths in its quoted strings, and an inline script does too", () -> {
            Expect.equal(linksIn("application/javascript", "fetch(\"/api/users\");var u='/v2/items.json';x=\"//cdn.test/a\";y=\"/\";z=\"a/b\"", "/app.js"),
                    List.of("/api/users", "/v2/items.json"), "absolute paths only");
            Expect.equal(linksIn("text/html", "<script>load('/inline/path')</script><p>\"/not/code\"</p>", "/"),
                    List.of("/inline/path"), "script blocks, not page text");
        });

        Harness.test("a redirect's target is a link, and a body that is not text is not read", () -> {
            HttpMessage moved = new HttpMessage(Bytes.bytes("HTTP/1.1 302 Found\r\nLocation: /next/step?x=1\r\n\r\n"));
            Expect.equal(LinkExtractor.links(moved, "/", HOST), List.of("/next/step"), "the Location");
            Expect.equal(linksIn("image/png", "href=\"/x\"", "/pic.png"), List.of(), "an image is not parsed");
        });

        Harness.test("a page too large to read is cut short, not read whole", () -> {
            String big = "<a href=\"/early\">".concat(" ".repeat(LinkExtractor.MAX_BODY)).concat("<a href=\"/late\">");
            Expect.equal(linksIn("text/html", big, "/"), List.of("/early"), "only what is inside the limit");
        });
    }

    private void hardeningTests() {
        Harness.test("a body of unclosed tags is read in one pass, not one per tag", () -> {
            long t0 = System.nanoTime();
            String hostile = "<script>".repeat(100_000) + "<loc>".repeat(100_000);
            linksIn("text/html", hostile, "/");
            linksIn("application/xml", hostile, "/");
            Expect.isTrue((System.nanoTime() - t0) / 1_000_000 < 3000, "finished quickly");
        });

        Harness.test("a page whose own path holds odd characters still has its links read", () -> {
            Expect.equal(linksIn("text/html", "<a href=\"next\">", "/a{b}|c/page"), List.of("/a%7Bb%7D%7Cc/next"), "path escaped");
            Expect.equal(linksIn("text/html", "<a href=\"../../x\">", "/"), List.of("/x"), "above the root stops at the root");
        });

        Harness.test("links are kept to the site's own host, port and scheme", () -> {
            HttpService secure = new HttpService("example.org", 443, true);
            HttpService odd = new HttpService("example.org", 8080, false);
            HttpService v6 = new HttpService("::1", 8080, false);
            HttpMessage page = reply("200 OK", "text/html", "<a href=\"/a\"><a href=\"https://example.org/b\"><a href=\"http://example.org/c\">"
                    + "<a href=\"http://[::1]:8080/d\"><a href=\"//example.org:8080/e\">");
            Expect.equal(LinkExtractor.links(page, "/", secure), List.of("/a", "/b"), "https site");
            Expect.equal(LinkExtractor.links(page, "/", odd), List.of("/a", "/e"), "port 8080 site");
            Expect.equal(LinkExtractor.links(page, "/", v6), List.of("/a", "/d"), "IPv6 host");
        });
    }

    // A site whose pages link to each other: / -> /a (and offsite, logout, itself) ; /a -> /b ; /b -> /a.
    // Everything else is a 404. /hidden is served but linked from nowhere.
    private static final Map<String, String> SITE = Map.of(
            "/", "<a href=\"/a\">a</a><a href=\"http://other.test/z\">z</a><a href=\"/logout\">out</a><a href=\"/\">home</a>",
            "/a", "<a href=\"b\">b</a>",
            "/b", "<a href=\"/a\">back</a><a href=\"/missing\">gone</a>",
            "/hidden", "secret");
    private static final List<String> ASKED = new CopyOnWriteArrayList<>();

    private static List<String> run(ContentDiscovery d, List<String> words, boolean follow, int port) {
        CopyOnWriteArrayList<String> hits = new CopyOnWriteArrayList<>();
        CountDownLatch done = new CountDownLatch(1);
        ASKED.clear();
        d.start(new HttpService("127.0.0.1", port, false), "/", words, 3, 0, follow, new ContentDiscovery.Listener() {
            public void hit(String path, int status, int length) { hits.add(path); }
            public void progress(int dn, int total) {}
            public void finished() { done.countDown(); }
        });
        try { Expect.isTrue(done.await(10, TimeUnit.SECONDS), "run finished in time"); }
        catch (InterruptedException e) { throw new RuntimeException(e); }
        return hits;
    }

    private void crawlTests() {
        Harness.test("following links finds the pages the site links to, once each, and stays on the site", () -> {
            ServerSocket server;
            try { server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress()); }
            catch (Exception e) { throw new RuntimeException(e); }
            Thread t = new Thread(() -> serveSite(server), "disco-site");
            t.setDaemon(true);
            t.start();
            try {
                List<String> hits = run(new ContentDiscovery(null), List.of("/hidden", "/nothing"), true, server.getLocalPort());
                Expect.isTrue(hits.containsAll(List.of("/", "/a", "/b", "/hidden")), "linked pages and the word found: " + hits);
                Expect.equal(hits.stream().distinct().count(), (long) hits.size(), "each reported once: " + hits);
                Expect.isFalse(hits.contains("/missing"), "a linked page that is a 404 is not a hit");
                Expect.equal(ASKED.stream().filter("/a"::equals).count(), 1L, "a page two pages link to is fetched once");
                Expect.isFalse(ASKED.contains("/logout"), "a logout link is not followed: " + ASKED);
                Expect.isFalse(ASKED.contains("/z"), "another host's link is not followed");

                List<String> without = run(new ContentDiscovery(null), List.of("/hidden"), false, server.getLocalPort());
                Expect.equal(without, List.of("/hidden"), "with following off only the wordlist is tried");
            } finally { try { server.close(); } catch (Exception ignored) {} }
        });
    }

    private static void serveSite(ServerSocket server) {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                new Thread(() -> {
                    try (s) {
                        InputStream in = s.getInputStream();
                        StringBuilder head = new StringBuilder();
                        int b, state = 0;
                        while (state < 4 && (b = in.read()) >= 0) {
                            head.append((char) b);
                            if ((state == 0 || state == 2) && b == 13) state++;
                            else if ((state == 1 || state == 3) && b == 10) state++;
                            else state = 0;
                        }
                        String path = head.toString().split(" ")[1];
                        ASKED.add(path);
                        String body = SITE.get(path);
                        String resp = "HTTP/1.1 " + (body == null ? "404 Not Found" : "200 OK")
                                + "\r\nContent-Type: text/html\r\nContent-Length: " + (body == null ? 4 : body.length())
                                + "\r\nConnection: close\r\n\r\n" + (body == null ? "nope" : body);
                        s.getOutputStream().write(resp.getBytes(StandardCharsets.ISO_8859_1));
                    } catch (Exception ignored) {}
                }).start();
            } catch (Exception e) { return; }
        }
    }

    // A tiny server: 200 for /admin, /login, /robots.txt; 404 for everything else.
    private static void serve(ServerSocket server) {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                new Thread(() -> handle(s)).start();
            } catch (Exception e) { return; }
        }
    }

    private static void handle(Socket s) {
        try (s) {
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            StringBuilder head = new StringBuilder();
            int b, state = 0;
            while (state < 4 && (b = in.read()) >= 0) {
                head.append((char) b);
                if ((state == 0 || state == 2) && b == 13) state++;
                else if ((state == 1 || state == 3) && b == 10) state++;
                else state = 0;
            }
            String first = head.toString().split("\r\n", 2)[0];
            String path = first.split(" ").length >= 2 ? first.split(" ")[1] : "/";
            boolean ok = path.equals("/admin") || path.equals("/login") || path.equals("/robots.txt");
            String body = ok ? "found" : "nope";
            String resp = "HTTP/1.1 " + (ok ? "200 OK" : "404 Not Found")
                    + "\r\nContent-Length: " + body.length() + "\r\nConnection: close\r\n\r\n" + body;
            out.write(resp.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
        } catch (Exception ignored) {}
    }
}
