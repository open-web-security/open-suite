package osertsuite.report;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.Issue;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The XML issue reports declare XML 1.0, but the evidence and (when not
 * base64-encoded) the response come from the server under test and may hold
 * control characters such as NUL or 0x01, which XML 1.0 forbids even as
 * character references. The report must still parse.
 */
public final class ReportXmlWellFormedTest {

    private static Issue binaryIssue() {
        String body = "PNG\u0000\u0001\u0002\u001b data";
        return Issue.builder("Information disclosure").medium().certain()
                .service(HttpService.parse("http://app.example/")).path("/img")
                .evidence("leak\u0000\u0001here")
                .request(new HttpMessage(Bytes.bytes("GET /img HTTP/1.1\r\nHost: app.example\r\n\r\n")))
                .response(new HttpMessage(Bytes.bytes("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\n\r\n" + body)))
                .build();
    }

    private static String parseError(String xml) {
        try {
            DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            return null;
        } catch (Exception e) {
            return e.getMessage();
        }
    }

    public void run() {
        Harness.suite("report: XML stays well-formed with control characters");

        Harness.test("xmlEsc escapes the markup characters and the quote, and drops what XML 1.0 forbids", () ->
                Expect.equal(Report.xmlEsc("a\u0001\"<&>"), "a&quot;&lt;&amp;&gt;", "escaped, then cleaned"));

        Harness.test("the report wizard's XML parses when the evidence and response hold control characters", () -> {
            Report.Options o = new Report.Options();
            o.html = false;
            o.base64 = false;
            o.responses = Report.Messages.FULL;
            String err = parseError(Report.xml(List.of(binaryIssue()), o));
            Expect.isNull(err, "Report.xml parse error");
        });

        Harness.test("the quick issue export XML parses when the evidence holds control characters", () -> {
            String err = parseError(Export.issuesXml(List.of(binaryIssue())));
            Expect.isNull(err, "Export.issuesXml parse error");
        });
    }
}
