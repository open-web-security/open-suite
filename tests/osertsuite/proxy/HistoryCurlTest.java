package osertsuite.proxy;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/**
 * Copy as curl from the Proxy history menu. The command is pasted into a
 * terminal and the request it is made from came from a web page, so nothing
 * in the request line may end a quoted word.
 */
public final class HistoryCurlTest {

    private static String curl(String requestLine) {
        HttpService svc = new HttpService("example.com", 80, false);
        HttpMessage req = new HttpMessage(Bytes.bytes(requestLine + "\r\nHost: example.com\r\nX-A: b\\'c\r\n\r\n"));
        return HistoryContextMenu.curl(new LogEntry("proxy", svc, req));
    }

    public void run() {
        Harness.suite("proxy history copy as curl");

        Harness.test("a quote in the path stays inside the quoted URL", () -> {
            String c = curl("GET /x';id;'/ HTTP/1.1");
            Expect.isTrue(c.endsWith("'http://example.com/x'\\'';id;'\\''/'"), "the URL is one quoted word: " + c);
        });

        Harness.test("a backslash before a quote in a header does not end the word", () -> {
            String c = curl("GET /a HTTP/1.1");
            Expect.isTrue(c.contains("-H 'X-A: b\\'\\''c' "), "the header is one quoted word: " + c);
        });

        Harness.test("a method a shell would act on is quoted", () -> {
            String c = curl("GET|id /a HTTP/1.1");
            Expect.isTrue(c.startsWith("curl -i -s -k -X 'GET|id' "), "the method is quoted: " + c);
        });
    }
}
