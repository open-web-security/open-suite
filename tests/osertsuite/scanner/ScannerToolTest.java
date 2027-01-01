package osertsuite.scanner;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.SuiteContext;
import osertsuite.engine.ZapEngine;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;

import javax.swing.JComponent;
import javax.swing.JTable;
import javax.swing.JTextField;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** The two rule screens under Settings > Scanner: what they show of the engine's rules, and what they tell the engine. */
public final class ScannerToolTest {

    private static final int ENABLED = 0, ID = 1, STRENGTH = 3, THRESHOLD = 4;

    /** An engine with three rules of each kind. It lists what it was told, and can refuse to be told. */
    private static final class Engine implements AutoCloseable {
        final HttpServer server;
        final List<String> told = new CopyOnWriteArrayList<>();
        volatile boolean refusing;

        Engine() throws Exception {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", x -> {
                String path = x.getRequestURI().getPath(), body = "{\"Result\":\"OK\"}";
                int code = 200;
                if (path.contains("/view/version")) body = "{\"version\":\"1\"}";
                else if (path.contains("/view/scanners")) body = "{\"scanners\":["
                        + rule("10", "Cookie flags", true) + "," + rule("20", "Mixed content", false) + "," + rule("21", "Server header", true) + "]}";
                else if (refusing) { code = 400; body = "{\"code\":\"bad\",\"message\":\"no\"}"; }
                else told.add(path.replaceAll("^.*/(pscan|ascan)/action/|/$", "") + " "
                        + (x.getRequestURI().getQuery() + "&" + new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8))
                                .replaceAll("apikey=[^&]*|^null", "").replaceAll("&+", " ").strip());
                byte[] b = body.getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(code, b.length);
                x.getResponseBody().write(b);
                x.close();
            });
            server.start();
        }

        private static String rule(String id, String name, boolean on) {
            return "{\"id\":\"" + id + "\",\"name\":\"" + name + "\",\"quality\":\"release\",\"enabled\":\"" + on
                    + "\",\"alertThreshold\":\"DEFAULT\",\"attackStrength\":\"DEFAULT\"}";
        }

        ZapEngine attached() { return ZapEngine.attach("http://127.0.0.1:" + server.getAddress().getPort(), ""); }
        @Override public void close() { server.stop(0); }
    }

    private interface Visit { void to(Engine engine, SuiteContext ctx, JComponent screen, JTable table) throws Exception; }

    /** Open one of the two screens on an engine and load its rules. */
    private static void open(int tab, Visit visit) {
        try (Engine engine = new Engine()) {
            SuiteContext ctx = new SuiteContext();
            ZapEngine attached = engine.attached();
            JComponent screen = Screen.onEdt(() -> {
                ScannerTool tool = new ScannerTool(() -> attached);
                tool.init(ctx);
                return tool.tabs()[tab].component();
            });
            JTable table = Screen.first(screen, JTable.class);
            Screen.press(screen, "Refresh");
            Screen.await("the rules", () -> table.getRowCount() == 3);
            visit.to(engine, ctx, screen, table);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static void edit(JTable table, Object value, int row, int column) {
        Screen.onEdt(() -> { table.setValueAt(value, row, column); return null; });
    }

    private static void told(Engine engine, String... what) {
        Screen.await("the engine to be told " + List.of(what), () -> engine.told.size() >= what.length);
        Expect.equal(engine.told.stream().sorted().toList(), List.of(what), "what the engine was told");
    }

    public void run() {
        Harness.suite("scanner rule screens");

        Harness.test("without an engine both screens say how to get one", () -> {
            for (int tab = 0; tab < 2; tab++) {
                int t = tab;
                JComponent screen = Screen.onEdt(() -> {
                    ScannerTool tool = new ScannerTool(() -> null);
                    tool.init(new SuiteContext());
                    return tool.tabs()[t].component();
                });
                Screen.press(screen, "Refresh");
                Expect.isTrue(Screen.text(screen).contains("fetch-zap.sh"), "screen " + tab);
                Screen.press(screen, "Disable all");   // nothing to tell, and nobody to tell it
            }
        });

        Harness.test("the engine's passive rules are listed as it has them, and counted", () -> open(0, (engine, ctx, screen, table) -> {
            Expect.equal(table.getValueAt(1, ENABLED), false, "a rule that is off");
            Expect.equal(table.getValueAt(1, ID), 20, "its number");
            Expect.equal(table.getValueAt(1, THRESHOLD), "DEFAULT", "its threshold");
            Expect.isTrue(Screen.text(screen).contains("2 of 3 rules enabled"), "the count");
            Expect.isTrue(table.isCellEditable(0, THRESHOLD), "the threshold of a rule that is on can be set");
            Expect.isFalse(table.isCellEditable(1, THRESHOLD), "of one that is off it cannot");
        }));

        Harness.test("one passive rule is switched and its threshold set in the engine", () -> open(0, (engine, ctx, screen, table) -> {
            edit(table, true, 1, ENABLED);
            told(engine, "enableScanners ids=20");
            Expect.isTrue(Screen.text(screen).contains("3 of 3 rules enabled"), "the count follows");
            engine.told.clear();
            edit(table, "HIGH", 1, THRESHOLD);
            told(engine, "setScannerAlertThreshold id=20 alertThreshold=HIGH");
        }));

        Harness.test("a change to all passive rules is made to those the filter shows, and to no other", () -> open(0, (engine, ctx, screen, table) -> {
            JTextField filter = Screen.first(screen, JTextField.class);
            Screen.onEdt(() -> { filter.setText("COOKIE"); return null; });
            Expect.equal(table.getRowCount(), 1, "the filter takes either case");
            Expect.isTrue(Screen.text(screen).contains("2 of 3 rules enabled, 1 shown"), "the count says that some are hidden");
            Screen.press(screen, "Disable all");
            told(engine, "disableScanners ids=10");
            Screen.await("the count", () -> Screen.first(screen, JTable.class).getValueAt(0, ENABLED).equals(false));
            engine.told.clear();
            Screen.onEdt(() -> { filter.setText("2"); return null; });   // by number: 20 and 21
            Screen.press(screen, "Threshold low");
            told(engine, "setScannerAlertThreshold id=20 alertThreshold=LOW", "setScannerAlertThreshold id=21 alertThreshold=LOW");
            Screen.press(screen, "Clear");
            Expect.equal(table.getRowCount(), 3, "every rule again");
            Expect.equal(table.getValueAt(0, THRESHOLD), "DEFAULT", "the hidden rule kept its threshold");
        }));

        Harness.test("passive rules the engine would not change stay as they were on the screen, and an alert says so", () -> open(0, (engine, ctx, screen, table) -> {
            engine.refusing = true;
            Screen.press(screen, "Disable all");
            Screen.await("the alert", () -> !ctx.alerts().isEmpty());
            Expect.isTrue(ctx.alerts().get(0).message.contains("3 of 3 rules"), "how many: " + ctx.alerts().get(0).message);
            Expect.equal(table.getValueAt(0, ENABLED), true, "the rule is still on");
        }));

        Harness.test("one passive rule setting the engine refuses raises an alert that names the rule", () -> open(0, (engine, ctx, screen, table) -> {
            engine.refusing = true;
            edit(table, "HIGH", 0, THRESHOLD);
            Screen.await("the alert", () -> !ctx.alerts().isEmpty());
            Expect.isTrue(ctx.alerts().get(0).message.contains("threshold for passive rule 10"), "what it says: " + ctx.alerts().get(0).message);
        }));

        Harness.test("one active rule is switched, and its strength and threshold set, in the engine", () -> open(1, (engine, ctx, screen, table) -> {
            Expect.isTrue(Screen.text(screen).contains("2 of 3 active rules enabled"), "the count");
            Expect.isFalse(table.isCellEditable(1, STRENGTH), "the strength of a rule that is off cannot be set");
            edit(table, true, 1, ENABLED);
            told(engine, "enableScanners ids=20");
            engine.told.clear();
            edit(table, "INSANE", 1, STRENGTH);
            edit(table, "LOW", 1, THRESHOLD);
            told(engine, "setScannerAlertThreshold id=20 alertThreshold=LOW", "setScannerAttackStrength id=20 attackStrength=INSANE");
        }));

        Harness.test("all active rules are switched at once", () -> open(1, (engine, ctx, screen, table) -> {
            Screen.press(screen, "Disable all");
            told(engine, "disableScanners ids=10", "disableScanners ids=20", "disableScanners ids=21");
            Screen.await("the count", () -> Screen.text(screen).contains("0 of 3 active rules enabled"));
            Expect.equal(table.getValueAt(0, ENABLED), false, "the rule is off");
        }));

        Harness.test("an active rule setting the engine refuses raises an alert", () -> open(1, (engine, ctx, screen, table) -> {
            engine.refusing = true;
            edit(table, "HIGH", 0, STRENGTH);
            Screen.await("the alert", () -> !ctx.alerts().isEmpty());
            Expect.isTrue(ctx.alerts().get(0).message.contains("did not accept"), "what it says: " + ctx.alerts().get(0).message);
        }));
    }
}
