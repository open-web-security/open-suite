package osertsuite.report;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.Issue;
import osertsuite.core.LogEntry;
import osertsuite.core.JsonValue;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.util.List;

/**
 * Tests the exporters: the issue report (HTML/XML) carries and escapes the
 * findings, and the traffic exports produce valid CSV and parseable HAR JSON.
 */
public final class ExportTest {

    private static Issue sample() {
        return Issue.builder("Reflected <XSS>")
                .high().certain()
                .service(new HttpService("app.example.com", 443, true))
                .path("/search").param("q")
                .detail("User input reflected unencoded.")
                .remediation("Encode on output.")
                .evidence("<script>alert(1)</script>")
                .cwe(79)
                .build();
    }

    private static LogEntry entry() {
        HttpService svc = new HttpService("app.example.com", 443, true);
        LogEntry e = new LogEntry("proxy", svc,
                new HttpMessage(Bytes.bytes("GET /x?a=1 HTTP/1.1\r\nHost: app.example.com\r\n\r\n")));
        e.setResponse(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: 2\r\n\r\nhi")));
        e.setDurationMillis(42);
        return e;
    }

    public void run() {
        Harness.suite("export");

        Harness.test("findings at several sites are reported site by site", () -> {
            Issue a1 = Issue.builder("First at A").high().certain().service(new HttpService("a.example.com", 443, true)).path("/one").build();
            Issue b1 = Issue.builder("Only at B").high().certain().service(new HttpService("b.example.com", 80, false)).path("/two").build();
            Issue a2 = Issue.builder("Second at A").high().certain().service(new HttpService("a.example.com", 443, true)).path("/three").build();
            String html = Export.issuesHtml(List.of(a1, b1, a2));
            Expect.isTrue(html.contains("<h2>Sites</h2>"), "a list of the sites first");
            Expect.isTrue(html.contains(">https://a.example.com</h1>") && html.contains(">http://b.example.com</h1>"), "a heading for each site");
            int first = html.indexOf("First at A"), second = html.indexOf("Second at A"), other = html.indexOf("Only at B");
            Expect.isTrue(first < second && second < other, "a site's findings are together, sites in the order first seen");
        });

        Harness.test("findings at one site have no site headings", () -> {
            String html = Export.issuesHtml(List.of(sample()));
            Expect.isTrue(!html.contains("<h2>Sites</h2>"), "nothing to group");
        });

        Harness.test("the HTML report includes the finding and escapes markup", () -> {
            String html = Export.issuesHtml(List.of(sample()));
            Expect.isTrue(html.contains("Reflected &lt;XSS&gt;"), "title escaped");
            Expect.isTrue(html.contains("CWE-79"), "cwe present");
            Expect.isTrue(html.contains("Encode on output."), "remediation present");
            Expect.isFalse(html.contains("<script>alert(1)</script>"), "evidence markup not left raw");
        });

        Harness.test("the XML report is well-formed-ish and escapes entities", () -> {
            String xml = Export.issuesXml(List.of(sample()));
            Expect.isTrue(xml.startsWith("<?xml"), "xml prolog");
            Expect.isTrue(xml.contains("<title>Reflected &lt;XSS&gt;</title>"), "escaped title element");
            Expect.isTrue(xml.contains("<cwe>79</cwe>"), "cwe element");
        });

        Harness.test("a finding from a custom check says so, in the HTML and the XML", () -> {
            Issue i = Issue.builder("Reflected <XSS>").high().certain().service(new HttpService("app.example.com", 443, true))
                    .path("/search").param("q").detail("d").check("Leaked AWS key").build();
            Expect.isTrue(Export.issuesHtml(List.of(i)).contains("Raised by: custom check Leaked AWS key"), "html");
            Expect.isTrue(Export.issuesXml(List.of(i)).contains("<raisedBy>custom check Leaked AWS key</raisedBy>"), "xml");
            Expect.isFalse(Export.issuesHtml(List.of(sample())).contains("Raised by"), "none for a built-in finding");
        });

        Harness.test("the items XML parses when notes and paths hold characters XML forbids", () -> {
            LogEntry e = entry();
            e.setNotes("vertical\u000Btab, nul\u0000 and unit\u001F separator");
            StringBuilder out = new StringBuilder();
            try {
                Export.writeItems(out, List.of(e), true);
            } catch (java.io.IOException ex) { throw new RuntimeException(ex); }
            String err = null;
            try {
                javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                        .parse(new java.io.ByteArrayInputStream(out.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            } catch (Exception ex) {
                err = ex.getMessage();
            }
            Expect.isNull(err, "items XML parse error: " + err);
        });

        Harness.test("traffic CSV has a header and one row per entry", () -> {
            String csv = Export.trafficCsv(List.of(entry(), entry()));
            String[] lines = csv.split("\n");
            Expect.isTrue(lines[0].startsWith("number,time,tool,method,url"), "header");
            Expect.equal(lines.length, 3, "header + two rows");
        });

        Harness.test("CSV export neutralises spreadsheet formula triggers and preserves plain values", () -> {
            Expect.equal(Export.csv(null), "", "null normalises to empty");
            Expect.equal(Export.csv(""), "", "empty preserved");
            Expect.equal(Export.csv("a\nb"), "\"a\nb\"", "LF multiline quoted without formula prefix");
            Expect.equal(Export.csv("=CMD('calc')"), "'=CMD('calc')", "equals trigger prefixed");
            Expect.equal(Export.csv("+1+1"), "'+1+1", "plus trigger prefixed");
            Expect.equal(Export.csv("-1+1"), "'-1+1", "minus trigger prefixed");
            Expect.equal(Export.csv("@SUM(A1:A2)"), "'@SUM(A1:A2)", "at trigger prefixed");
            Expect.equal(Export.csv("\t=1+1"), "'\t=1+1", "leading tab prefixed");
            Expect.equal(Export.csv("\r=1+1"), "\"'\r=1+1\"", "leading CR prefixed and quoted");
            Expect.equal(Export.csv("  =1+1"), "'  =1+1", "leading spaces before formula trigger prefixed");
            Expect.equal(Export.csv("=1,2\"3"), "\"'=1,2\"\"3\"", "formula with comma and quote quoted after prefix");
            Expect.equal(Export.csv("https://app.example.com/search?q=1"), "https://app.example.com/search?q=1", "plain URL untouched");

            HttpService svc = new HttpService("app.example.com", 443, true);
            LogEntry e = new LogEntry("=HYPERLINK(\"http://evil\",\"click\")", svc,
                    new HttpMessage(Bytes.bytes("GET /=1+1 HTTP/1.1\r\nHost: app.example.com\r\n\r\n")));
            String row = Export.trafficCsv(List.of(e)).split("\n")[1];
            Expect.isTrue(row.contains("\"'=HYPERLINK(\"\"http://evil\"\",\"\"click\"\")\""),
                    "untrusted traffic field neutralised in CSV row");
        });

        Harness.test("traffic HAR is valid JSON with an entries array", () -> {
            String har = Export.trafficHar(List.of(entry()));
            JsonValue v = JsonValue.parse(har);     // throws / returns null if malformed
            Expect.notNull(v, "HAR parsed as JSON");
            Expect.isTrue(har.contains("\"entries\""), "has entries");
            Expect.isTrue(har.contains("\"status\":200"), "response status recorded");
        });
    }
}
