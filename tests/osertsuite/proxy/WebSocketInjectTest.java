package osertsuite.proxy;

import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.core.WebSocketMessage;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Injecting frames into a live proxy relay, towards the server and towards the client. */
public final class WebSocketInjectTest {

    public void run() {
        Harness.suite("websocket inject");

        Harness.test("a relay can be injected towards server and client, masked correctly", () -> {
            SuiteContext ctx = new SuiteContext();
            ByteArrayOutputStream toServer = new ByteArrayOutputStream();
            ByteArrayOutputStream toClient = new ByteArrayOutputStream();
            WebSocketConnection c = new WebSocketConnection(ctx, new HttpService("h", 80, false),
                    toClient, toServer, List.of());
            try {
                c.sendToServer(1, "hi".getBytes(StandardCharsets.UTF_8));
                byte[] rawServer = toServer.toByteArray();
                Expect.isTrue((rawServer[1] & 0x80) != 0, "client-to-server frames are masked");
                WebSocketFrame sf = WebSocketFrame.read(new ByteArrayInputStream(rawServer));
                Expect.equal(sf.opcode, 1, "opcode towards server");
                Expect.equal(new String(sf.payload, StandardCharsets.UTF_8), "hi", "payload towards server");

                c.sendToClient(1, "back".getBytes(StandardCharsets.UTF_8));
                byte[] rawClient = toClient.toByteArray();
                Expect.isTrue((rawClient[1] & 0x80) == 0, "server-to-client frames are not masked");
                WebSocketFrame cf = WebSocketFrame.read(new ByteArrayInputStream(rawClient));
                Expect.equal(cf.opcode, 1, "opcode towards client");
                Expect.equal(new String(cf.payload, StandardCharsets.UTF_8), "back", "payload towards client");

                // Binary too.
                int endOfFirst = toServer.size();
                c.sendToServer(2, new byte[]{0, 1, 2, (byte) 255});
                byte[] rawAll = toServer.toByteArray();
                WebSocketFrame bf = WebSocketFrame.read(new ByteArrayInputStream(
                        java.util.Arrays.copyOfRange(rawAll, endOfFirst, rawAll.length)));
                Expect.equal(bf.opcode, 2, "binary opcode");
                Expect.equal(bf.payload.length, 4, "binary payload");

                int recorded = 0;
                for (WebSocketMessage m : ctx.wsStore().all()) recorded++;
                Expect.equal(recorded, 3, "injected data frames are recorded in the WebSocket store");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }
}
