package opensuite.race;

import opensuite.core.HttpClient;
import opensuite.core.HttpMessage;
import opensuite.core.HttpMode;
import opensuite.core.HttpService;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** When the one-connection HTTP/2 batch may take a group, and what it says when it may not. */
public final class SinglePacketH2Test {

    private static final HttpService SVC = new HttpService("example.test", 443, true);

    private static List<RaceRequest> requests(int n, HttpMode mode) {
        List<RaceRequest> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            HttpMessage req = new HttpMessage(("GET /r" + (i + 1) + " HTTP/1.1\r\nHost: example.test\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            HttpClient.Options opt = new HttpClient.Options();
            opt.mode = mode;
            out.add(new RaceRequest("tab " + (i + 1), SVC, req, opt));
        }
        return out;
    }

    public void run() {
        Harness.suite("single packet h2");

        Harness.test("a group with an HTTP/1 tab is declined, with the reason", () -> {
            SinglePacketH2 sender = new SinglePacketH2();
            List<RaceRequest> rs = requests(2, HttpMode.HTTP_2);
            rs.get(1).options().mode = HttpMode.HTTP_1;
            Expect.isNull(sender.send(1, rs, 1000), "declined");
            Expect.isTrue(sender.refusal().contains("HTTP/2"), "the reason: " + sender.refusal());
        });

        Harness.test("a group whose tabs target different servers is declined", () -> {
            SinglePacketH2 sender = new SinglePacketH2();
            List<RaceRequest> rs = requests(2, HttpMode.HTTP_2);
            rs.set(1, new RaceRequest("tab 2", new HttpService("other.test", 443, true),
                    rs.get(1).request(), rs.get(1).options()));
            Expect.isNull(sender.send(1, rs, 1000), "declined");
            Expect.isTrue(sender.refusal().contains("one server"), "the reason: " + sender.refusal());
        });

        Harness.test("auto is declined: the protocol is not known before the connection", () -> {
            SinglePacketH2 sender = new SinglePacketH2();
            Expect.isNull(sender.send(1, requests(2, HttpMode.AUTO), 1000), "declined");
            Expect.isTrue(sender.refusal().contains("HTTP/2"), "the reason: " + sender.refusal());
        });

        Harness.test("a CONNECT or a request with no target is declined", () -> {
            SinglePacketH2 sender = new SinglePacketH2();
            List<RaceRequest> connect = requests(1, HttpMode.HTTP_2);
            connect.set(0, new RaceRequest("tab 1", SVC,
                    new HttpMessage("CONNECT example.test:443 HTTP/1.1\r\nHost: example.test\r\n\r\n"
                            .getBytes(StandardCharsets.ISO_8859_1)), connect.get(0).options()));
            Expect.isNull(sender.send(1, connect, 1000), "CONNECT declined");
            Expect.isTrue(sender.refusal().contains("method"), sender.refusal());

            List<RaceRequest> noTarget = requests(1, HttpMode.HTTP_2);
            noTarget.set(0, new RaceRequest("tab 1", SVC,
                    new HttpMessage("GET  HTTP/1.1\r\nHost: example.test\r\n\r\n"
                            .getBytes(StandardCharsets.ISO_8859_1)), noTarget.get(0).options()));
            Expect.isNull(sender.send(1, noTarget, 1000), "no target declined");
            Expect.isTrue(sender.refusal().contains("path"), sender.refusal());
        });

        Harness.test("a cancel before the send starts sends nothing and is reported", () -> {
            SinglePacketH2 sender = new SinglePacketH2();
            sender.cancel();
            Round round = sender.send(1, requests(2, HttpMode.HTTP_2), 1000);
            Expect.notNull(round, "a round");
            for (Outcome o : round.outcomes()) Expect.equal(o.error(), "cancelled", "each tab says it was cancelled");
        });

        Harness.test("the settle is 100 ms", () -> {
            Expect.equal(SinglePacketH2.SETTLE_MILLIS, 100, "a 100 ms settle");
        });
    }
}
