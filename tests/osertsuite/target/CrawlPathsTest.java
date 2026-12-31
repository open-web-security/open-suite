package osertsuite.target;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.ArrayList;
import java.util.List;

/** The crawl paths: each page under the page whose link first led to it, named by that link's words. */
public final class CrawlPathsTest {

    private static SiteMap.Node page(String path, String referer, String body) {
        SiteMap.Node n = new SiteMap.Node(path, false);
        n.path = path;
        n.crawled = true;
        LogEntry e = new LogEntry("crawl", new HttpService("shop.test", 80, false), new HttpMessage(("GET " + path + " HTTP/1.1\r\nHost: shop.test\r\n"
                + (referer == null ? "" : "Referer: " + referer + "\r\n") + "\r\n").getBytes()));
        e.setResponse(new HttpMessage(("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: " + body.length() + "\r\n\r\n" + body).getBytes()));
        n.entry = e;
        return n;
    }

    public void run() {
        Harness.suite("crawl paths");
        Harness.test("each page sits under the page that first led to it, named by the link's words", () -> {
            SiteMap.Node home = page("/", null, "<a href=\"/products?cat=1\">our <b>products</b></a> <a href='/login'>Log in</a> <a href=/x></a>");
            SiteMap.Node products = page("/products?cat=1", "http://shop.test/", "<a href=\"item?id=7\">Item 7</a>");
            SiteMap.Node item = page("/item?id=7", "http://shop.test/products?cat=1", "");
            SiteMap.Node login = page("/login", "http://shop.test/", "");
            SiteMap.Node x = page("/x", "http://shop.test/", "");
            SiteMap.Node stray = page("/robots.txt", "http://elsewhere.test/", "");
            List<CrawlPaths.Step> steps = CrawlPaths.of(new ArrayList<>(List.of(item, login, home, products, x, stray)));
            List<String> seen = new ArrayList<>();
            for (CrawlPaths.Step s : steps) seen.add(s.node().path + " < " + (s.from() == null ? "top" : s.from().path) + " \"" + s.linkText() + "\"");
            Expect.equal(String.join(" | ", seen),
                    "/ < top \"null\" | /products?cat=1 < / \"our products\" | /item?id=7 < /products?cat=1 \"Item 7\" | /login < / \"Log in\" | /x < / \"null\" | /robots.txt < top \"null\"",
                    "in the order requested, under the page that led there, named by the link's words; from elsewhere: at the top");
        });
    }
}
