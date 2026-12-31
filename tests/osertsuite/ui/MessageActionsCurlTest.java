package osertsuite.ui;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

/**
 * "Copy as curl" is pasted into a terminal, so everything interpolated
 * into the command must be quoted as shell text, the URL included: a
 * captured request line is attacker-controlled.
 */
public final class MessageActionsCurlTest {

    public void run() {
        Harness.suite("copy as curl");

        Harness.test("a single quote in the URL is escaped like the headers are", () -> {
            HttpService svc = new HttpService("example.com", 80, false);
            HttpMessage req = new HttpMessage(Bytes.bytes("GET /x';id>/tmp/pwn;'/ HTTP/1.1\r\nHost: example.com\r\n\r\n"));
            String curl = MessageActions.curl(svc, req);
            Expect.isTrue(curl.contains("'http://example.com/x'\\'';id>/tmp/pwn;'\\''/'"),
                    "the URL is one quoted shell word: " + curl);
        });

        Harness.test("a method a shell would act on is one quoted word", () -> {
            HttpService svc = new HttpService("example.com", 80, false);
            HttpMessage req = new HttpMessage(Bytes.bytes("GET|id /a HTTP/1.1\r\nHost: example.com\r\n\r\n"));
            Expect.isTrue(MessageActions.curl(svc, req).startsWith("curl -i -s -k -X 'GET|id' "),
                    "the method is quoted: " + MessageActions.curl(svc, req));
            HttpMessage quote = new HttpMessage(Bytes.bytes("A'B /a HTTP/1.1\r\nHost: example.com\r\n\r\n"));
            Expect.isTrue(MessageActions.curl(svc, quote).startsWith("curl -i -s -k -X 'A'\\''B' "),
                    "a quote in the method is escaped: " + MessageActions.curl(svc, quote));
        });

        Harness.test("an ordinary request becomes the usual curl command", () -> {
            HttpService svc = new HttpService("example.com", 80, false);
            HttpMessage req = new HttpMessage(Bytes.bytes("GET /a?b=1 HTTP/1.1\r\nHost: example.com\r\n\r\n"));
            Expect.equal(MessageActions.curl(svc, req),
                    "curl -i -s -k -X GET -H 'Host: example.com' 'http://example.com/a?b=1'", "plain curl");
        });
    }
}
