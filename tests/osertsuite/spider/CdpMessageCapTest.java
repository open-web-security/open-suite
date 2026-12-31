package osertsuite.spider;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;

/**
 * A fragmented CDP text message is accumulated until its last fragment.
 * Past the cap the message is dropped (and its remaining fragments
 * discarded) instead of growing the buffer without bound, and the
 * next whole message still dispatches.
 */
public final class CdpMessageCapTest {

    private static Cdp cdp(List<String> events) throws Exception {
        Constructor<Cdp> ctor = Cdp.class.getDeclaredConstructor(HttpClient.class, WebSocket.class);
        ctor.setAccessible(true);
        Cdp cdp = ctor.newInstance(null, null);
        cdp.onEvent((method, params) -> events.add(method));
        return cdp;
    }

    private static void fragment(Cdp cdp, CharSequence data, boolean last) throws Exception {
        Method m = Cdp.class.getDeclaredMethod("handleText", CharSequence.class, boolean.class);
        m.setAccessible(true);
        m.invoke(cdp, data, last);
    }

    private static int buffered(Cdp cdp) throws Exception {
        Field f = Cdp.class.getDeclaredField("textBuf");
        f.setAccessible(true);
        return ((StringBuilder) f.get(cdp)).length();
    }

    public void run() {
        Harness.suite("cdp fragmented message cap");

        Harness.test("an over-cap fragmented message is discarded and the next message still arrives", () -> {
            try {
                List<String> events = new ArrayList<>();
                Cdp cdp = cdp(events);
                String chunk = "x".repeat(100_000);
                for (int i = 0; i < 90; i++) fragment(cdp, chunk, false);   // 9M chars, no last fragment yet
                Expect.isTrue(buffered(cdp) < 1_000_000,
                        "nothing of the oversize message is retained while it is still arriving, buffered=" + buffered(cdp));
                fragment(cdp, "tail", true);
                fragment(cdp, "{\"method\":\"Page.loadEventFired\",\"params\":{}}", true);
                Expect.equal(events, List.of("Page.loadEventFired"), "the next whole message dispatches");
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("an ordinary fragmented message still reassembles", () -> {
            try {
                List<String> events = new ArrayList<>();
                Cdp cdp = cdp(events);
                fragment(cdp, "{\"method\":\"Page.load", false);
                fragment(cdp, "EventFired\",\"params\":{}}", true);
                Expect.equal(events, List.of("Page.loadEventFired"), "fragments reassemble and dispatch");
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
