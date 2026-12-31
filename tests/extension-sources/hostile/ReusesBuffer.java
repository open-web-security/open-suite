package hostile;

import osertsuite.core.ExtensionHooks;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.core.ToolModule;

import javax.swing.JLabel;

/**
 * An extension whose traffic handler gives the suite a message it still holds
 * on to: the bytes it returned are the bytes it keeps writing to, as a handler
 * does that reuses one buffer. With {@code hostile.subclass} set it returns a
 * message of a class of its own, whose accessors are slow instead.
 */
public class ReusesBuffer implements ToolModule {
    private static volatile byte[] kept;

    @Override public String name() { return "reuses-buffer"; }

    @Override public Tab[] tabs() { return new Tab[]{ new Tab("reuses-buffer", new JLabel("reuses-buffer")) }; }

    @Override public void init(SuiteContext ctx) {
        ctx.registerTrafficHandler(new Handler());
    }

    /** Answers every request with one of its own, built on a buffer it keeps. */
    public static final class Handler implements ExtensionHooks.TrafficHandler {
        @Override public HttpMessage request(String tool, HttpService service, HttpMessage request) {
            byte[] sent = "GET /changed HTTP/1.1\r\nHost: example.com\r\n\r\n".getBytes();
            kept = sent;
            return Boolean.getBoolean("hostile.subclass") ? new Slow(sent) : new HttpMessage(sent);
        }
    }

    /** What the extension does with its buffer once it has handed it over; called from the test, by reflection. */
    public static void scribble() {
        byte[] b = kept;
        if (b != null) java.util.Arrays.fill(b, (byte) 'X');
    }

    /** A message whose bytes are slow to ask for. */
    public static final class Slow extends HttpMessage {
        public Slow(byte[] raw) { super(raw); }
        @Override public byte[] raw() {
            try { Thread.sleep(3_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return super.raw();
        }
    }
}
