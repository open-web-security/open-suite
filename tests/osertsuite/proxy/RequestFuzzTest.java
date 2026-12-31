package osertsuite.proxy;

import osertsuite.core.Bytes;
import osertsuite.core.HttpMessage;
import osertsuite.fuzz.SeedsAccess;
import osertsuite.testkit.Fuzz;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;

/** What a browser sends the proxy, changed in the ways a hostile or broken client changes it. */
public final class RequestFuzzTest {

    public void run() {
        Harness.suite("fuzz: what a client sends the proxy");

        Harness.test("a request read the way the proxy reads it, and looked into, does not throw, hang or over-allocate", () ->
            Fuzz.target("proxy-request", SeedsAccess.requests(), Fuzz.expecting(IOException.class), Fuzz.Allowance.DEFAULT, input -> {
                InputStream in = new ByteArrayInputStream(input);
                byte[] line = ProxyServer.readStartLine(in);
                byte[] head = ProxyServer.readHead(in);
                HttpMessage m = new HttpMessage(Bytes.concat(line, head));
                SeedsAccess.lookInto(m);
                byte[] body = ProxyServer.readBody(in, m);
                m.setBody(body);
                m.updateContentLength();
                SeedsAccess.lookInto(m);
                ProxyServer.isConnect(line);
            }));
    }
}
