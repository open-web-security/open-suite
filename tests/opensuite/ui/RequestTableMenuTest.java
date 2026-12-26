package opensuite.ui;

import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.SuiteContext;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Every table that lists requests has the rows' right-click menu: the Logger, the search and find windows, the Locator. */
public final class RequestTableMenuTest {

    private static void walk(Component c, List<JTable> out) {
        if (c instanceof JTable t) out.add(t);
        if (c instanceof Container k) for (Component each : k.getComponents()) walk(each, out);
    }

    /** The tables under {@code root} that have the rows' menu. */
    private static int withMenu(Component root) {
        List<JTable> tables = new ArrayList<>();
        walk(root, tables);
        int n = 0;
        for (JTable t : tables) if (t.getClientProperty(Hotkeys.MENU) != null) n++;
        return n;
    }

    public void run() {
        Harness.suite("the right-click menu on tables of requests");

        Harness.test("the Logger, the Locator, the search window and the find window each give their request rows the menu", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    SuiteContext ctx = new SuiteContext();
                    opensuite.logger.LoggerTool logger = new opensuite.logger.LoggerTool();
                    logger.init(ctx);
                    Expect.equal(withMenu((Component) logger.tabs()[0].component()), 1, "the Logger's table");

                    opensuite.locator.LocatorTool locator = new opensuite.locator.LocatorTool();
                    locator.init(ctx);
                    Expect.equal(withMenu((Component) locator.tabs()[0].component()), 1, "the Locator's results (its list of watches holds no requests)");

                    Window search = new SearchWindow(ctx);
                    try { Expect.equal(withMenu(search), 1, "the search window's results"); } finally { search.dispose(); }

                    HttpService svc = HttpService.of("example.test", 80, false);
                    HttpMessage req = new HttpMessage("GET / HTTP/1.1\r\nHost: example.test\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                    Window find = new opensuite.engagement.FindWindow(ctx, opensuite.engagement.FindWindow.Kind.values()[0], svc, req);
                    try { Expect.equal(withMenu(find), 1, "the find window's results"); } finally { find.dispose(); }
                });
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
