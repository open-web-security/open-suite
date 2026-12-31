package hooked;

import osertsuite.core.ExtensionHooks;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.core.ToolModule;

import javax.swing.JComponent;
import javax.swing.JLabel;
import java.io.Serializable;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * An extension that uses the three hooks into the suite's own screens and
 * traffic: a message editor tab, a right-click menu item and a traffic
 * handler. Each notes the thread it ran on, which the test reads back through
 * the saved state. With the system property {@code hooked.slow} set, every
 * hook sleeps past the suite's time limits.
 */
public class HookedExtension implements ToolModule {
    static final List<String> seen = new CopyOnWriteArrayList<>();

    @Override public String name() { return "hooked"; }

    @Override public Tab[] tabs() { return new Tab[]{ new Tab("hooked", new JLabel("hooked")) }; }

    @Override public void init(SuiteContext ctx) {
        ctx.registerEditorTab((request, editable) -> { slow(); return new HookTab(editable); });
        ctx.registerMenuItems(context -> {
            slow();
            if (context.selected().isEmpty() && context.message() == null) return List.of();
            return List.of(new ExtensionHooks.MenuItem("Mark", () -> note("menu", context.tool())));
        });
        ctx.registerTrafficHandler(new Handler());
    }

    static void slow() {
        if (Boolean.getBoolean("hooked.slow")) {
            try { Thread.sleep(30_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    static void note(String what, String detail) { seen.add(what + ":" + detail + "@" + Thread.currentThread().getName()); }

    @Override public Serializable saveState() { return String.join(";", seen); }

    /** Shown for a message that carries an X-Hook header; in an editor that can change it, it adds X-Edited. */
    public static final class HookTab implements ExtensionHooks.EditorTab {
        private final boolean editable;
        private final JLabel label = new JLabel();
        private HttpMessage message;
        HookTab(boolean editable) { this.editable = editable; }
        @Override public String caption() { return "Hooked"; }
        @Override public JComponent component() { return label; }
        @Override public boolean enabledFor(HttpService service, HttpMessage m) { slow(); return m.hasHeader("X-Hook"); }
        @Override public void setMessage(HttpService service, HttpMessage m) { message = m; note("tab", m.header("X-Hook")); }
        @Override public HttpMessage edited() {
            if (!editable || message == null) return null;
            HttpMessage m = message.copy();
            m.setHeader("X-Edited", "yes");
            return m;
        }
    }

    /** Adds a header to every request, and one to every response, noting the tool that sent it. */
    public static final class Handler implements ExtensionHooks.TrafficHandler {
        @Override public HttpMessage request(String tool, HttpService service, HttpMessage request) {
            slow();
            note("request", tool);
            request.setHeader("X-Hooked-By", "hooked");
            return request;
        }
        @Override public HttpMessage response(String tool, HttpService service, HttpMessage request, HttpMessage response) {
            slow();
            response.setHeader("X-Hooked-Response", "yes");
            return response;
        }
    }
}
