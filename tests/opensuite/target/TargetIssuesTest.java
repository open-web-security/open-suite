package opensuite.target;

import opensuite.core.HttpService;
import opensuite.core.Issue;
import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

/**
 * The Target tab's Issues pane is the one place every finding shows, from the live audit and from every scan: an issue shows
 * under each address it was found at, not only the first.
 */
public final class TargetIssuesTest {

    private static Issue issue(String title, HttpService service, String path, String source) {
        Issue i = new Issue(title, Issue.Severity.LOW, Issue.Confidence.FIRM, service, path, "", "detail", "background", "remediation", null, null);
        i.setSource(source);
        return i;
    }

    private static SiteMap.Node node(HttpService service, String path) {
        SiteMap.Node n = new SiteMap.Node(path == null ? service.host() : path, path == null);
        n.service = service;
        n.path = path == null ? "" : path;
        return n;
    }

    public void run() {
        Harness.suite("the Target tab's issues");

        Harness.test("an issue found at several addresses shows under each of them, not only where it was seen first", () -> {
            HttpService shop = HttpService.of("shop.test", 443, true);
            Issue header = issue("Content Security Policy (CSP) Header Not Set", shop, "/", "Live audit");
            header.addLocation("/api/v1/payments/search", "");
            header.addLocation("/account/settings", "theme");
            Expect.isTrue(TargetTool.issueUnder(header, node(shop, null)), "under the host");
            Expect.isTrue(TargetTool.issueUnder(header, node(shop, "/")), "under the address it was first seen at");
            Expect.isTrue(TargetTool.issueUnder(header, node(shop, "/api/v1/payments/search")), "under a later address");
            Expect.isTrue(TargetTool.issueUnder(header, node(shop, "/api/")), "under a folder above a later address");
            Expect.isTrue(TargetTool.issueUnder(header, node(shop, "/account/settings")), "under a later address that came with a parameter");
            Expect.isFalse(TargetTool.issueUnder(header, node(shop, "/other")), "not under an address it was never found at");
        });

        Harness.test("an issue is of its own server: not another host's, another port's, or the same host over the other scheme", () -> {
            HttpService shop = HttpService.of("shop.test", 443, true);
            Issue one = issue("X", shop, "/a", "Scan 1");
            Expect.isFalse(TargetTool.issueUnder(one, node(HttpService.of("other.test", 443, true), null)), "another host");
            Expect.isFalse(TargetTool.issueUnder(one, node(HttpService.of("shop.test", 8443, true), null)), "another port");
            Expect.isFalse(TargetTool.issueUnder(one, node(HttpService.of("shop.test", 443, false), null)), "the other scheme");
            Expect.isTrue(TargetTool.issueUnder(one, node(HttpService.of("SHOP.test", 443, true), "/a")), "its own, whatever the case of the name");
        });

        Harness.test("what the live audit and several scans find is one list, each finding kept once with everyone who found it", () -> {
            SuiteContext ctx = new SuiteContext();
            HttpService shop = HttpService.of("shop.test", 443, true);
            ctx.addIssue(issue("Cookie without Secure flag", shop, "/login", "Live audit"));
            ctx.addIssue(issue("Cookie without Secure flag", shop, "/login", "Scan 1"));
            ctx.addIssue(issue("Cross Site Scripting (Reflected)", shop, "/search", "Scan 2"));
            Expect.equal(ctx.issues().size(), 2, "two findings, the one raised twice kept once");
            Issue cookie = ctx.issues().get(0);
            Expect.isTrue(cookie.foundBy("Live audit") && cookie.foundBy("Scan 1"), "found by the live audit and by the scan");
            SiteMap.Node login = node(shop, "/login"), search = node(shop, "/search"), host = node(shop, null);
            int underLogin = 0, underSearch = 0, underHost = 0;
            for (Issue i : ctx.issues()) { if (TargetTool.issueUnder(i, login)) underLogin++; if (TargetTool.issueUnder(i, search)) underSearch++; if (TargetTool.issueUnder(i, host)) underHost++; }
            Expect.equal(underLogin, 1, "the live audit's finding shows under its address");
            Expect.equal(underSearch, 1, "the scan's under its own");
            Expect.equal(underHost, 2, "and both under the host");
        });
    }
}
