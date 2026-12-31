package osertsuite.discovery;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.fuzz.SeedsAccess;
import osertsuite.target.LinkFinder;
import osertsuite.testkit.Fuzz;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;

/** The links a page, a script, a site map or a robots file names, found in what a hostile server sends. */
public final class LinkFuzzTest {

    public void run() {
        Harness.suite("fuzz: the links a response names");

        Harness.test("the links of a response are found without a throw, a hang or an over-large allocation", () ->
            Fuzz.target("link-extractor", SeedsAccess.pages(), Fuzz.expecting(), Fuzz.Allowance.DEFAULT, input -> {
                HttpService site = new HttpService("example.com", 443, true);
                for (String path : new String[]{"/", "/a/b/c.html", "/robots.txt"})
                    LinkExtractor.links(new HttpMessage(input), path, site);
            }));

        Harness.test("the links of an html text, resolved against an address, are found as safely", () ->
            Fuzz.target("link-finder", SeedsAccess.pages(), Fuzz.expecting(), Fuzz.Allowance.DEFAULT, input -> {
                String html = new String(input, StandardCharsets.ISO_8859_1);
                LinkFinder.links("https://example.com/a/b?c=d", html);
                LinkFinder.links("not a url", html);
            }));
    }
}
