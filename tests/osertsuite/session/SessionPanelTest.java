package osertsuite.session;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;

import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JPasswordField;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.UIManager;
import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.function.Consumer;

/** Settings > Sessions: the rules, the macros and the cookie jar, as they are made and changed on the screen. */
public final class SessionPanelTest {

    private static final int RULES = 0, MACROS = 1;   // the tables, in the order they stand
    /** What Java's own dialogs have on their buttons, in the language of the machine. */
    private static final String OK = UIManager.getString("OptionPane.okButtonText"), CANCEL = UIManager.getString("OptionPane.cancelButtonText");
    private static final HttpService SHOP = new HttpService("shop.test", 443, true);

    private interface Visit { void to(SessionManager sm, SessionPanel panel, JTable rules, JTable macros) throws Exception; }

    private static void open(Visit visit) {
        try {
            SuiteContext ctx = new SuiteContext();
            SessionPanel panel = Screen.onEdt(() -> new SessionPanel(ctx));
            List<JTable> tables = Screen.all(panel, JTable.class);
            visit.to(ctx.sessions(), panel, tables.get(RULES), tables.get(MACROS));
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** The buttons beside one of the two tables: both have an Add, an Edit and so on. */
    private static Container beside(JTable table) {
        for (Container c = table.getParent(); c != null; c = c.getParent())
            if (Screen.all(c, javax.swing.JButton.class).stream().anyMatch(b -> "Duplicate".equals(b.getText()))) return c;
        throw new AssertionError("no buttons beside this table");
    }

    private static JTable extracted(Container editor) {
        for (JTable t : Screen.all(editor, JTable.class)) if (t.getColumnCount() == 3 && "Pattern".equals(t.getColumnName(2))) return t;
        throw new AssertionError("no list of extractions");
    }

    /** The part of the macro editor that lists what is taken from the responses. */
    private static Container extractions(Container editor) {
        Container c = extracted(editor);
        while (Screen.all(c, javax.swing.JButton.class).stream().noneMatch(b -> "Add".equals(b.getText()))) c = c.getParent();
        return c;
    }

    private static void doubleClick(JTable table) {
        java.awt.Rectangle cell = table.getCellRect(0, 0, true);
        table.dispatchEvent(new java.awt.event.MouseEvent(table, java.awt.event.MouseEvent.MOUSE_CLICKED, System.currentTimeMillis(), 0,
                (int) cell.getCenterX(), (int) cell.getCenterY(), 2, false, java.awt.event.MouseEvent.BUTTON1));
    }

    private static void select(JTable table, int row) { Screen.onEdt(() -> { table.setRowSelectionInterval(row, row); return null; }); }

    /** The field that stands after this label in a dialog's form. */
    private static <T extends Component> T field(Container form, String label, Class<T> type) {
        boolean past = false;
        for (Component c : Screen.all(form, Component.class)) {
            if (c instanceof javax.swing.JLabel l && label.equals(l.getText())) past = true;
            else if (past && type.isInstance(c)) return type.cast(c);
        }
        throw new AssertionError("no " + type.getSimpleName() + " after \"" + label + "\"");
    }

    private static void fill(Container form, Consumer<Container> with) { Screen.onEdt(() -> { with.accept(form); return null; }); }

    private static JCheckBox tick(Container form, String text) { return (JCheckBox) Screen.button(form, text); }

    private static String tools(JTable rules, int row) { return String.valueOf(rules.getValueAt(row, 2)); }

    private static Cookie cookie(String name) { return new Cookie(name, "1", "shop.test", "/", false, 0); }

    public void run() {
        Harness.suite("session settings");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("a rule is added with what was filled in, and governs the requests it covers", () -> open((sm, panel, rules, macros) -> {
            Screen.inDialog(beside(rules), "Add", form -> {
                fill(form, f -> {
                    field(f, "Rule description", JTextField.class).setText("  Log in ");
                    field(f, "Host (blank = all, *.example.com allowed)", JTextField.class).setText("shop.test");
                    for (String off : new String[]{"Proxy", "Intruder", "Sequencer", "Scanner"}) tick(f, off).setSelected(false);
                    field(f, "Authentication", JComboBox.class).setSelectedItem("Bearer token");
                    field(f, "Password, token or key", JPasswordField.class).setText("t0ken");
                });
                Screen.press(form, OK);
            });
            Expect.equal(sm.rules().size(), 2, "the rule is added to the one there was");
            Expect.equal(rules.getValueAt(1, 1), "Log in", "its name, trimmed");
            Expect.equal(tools(rules, 1), "Repeater", "its tools");
            HttpMessage covered = new HttpMessage("GET / HTTP/1.1\r\nHost: shop.test\r\n\r\n".getBytes()), not = covered.copy(), elsewhere = covered.copy();
            sm.beforeSend("repeater", SHOP, covered);
            sm.beforeSend("intruder", SHOP, not);
            sm.beforeSend("repeater", new HttpService("other.test", 443, true), elsewhere);
            Expect.equal(covered.header("Authorization"), "Bearer t0ken", "a request it covers");
            Expect.isNull(not.header("Authorization"), "one of a tool it does not cover");
            Expect.isNull(elsewhere.header("Authorization"), "one to another host");
        }));

        Harness.test("a rule for no tool is not taken for one for all tools: the editor asks for one", () -> open((sm, panel, rules, macros) -> {
            select(rules, 0);
            Screen.inDialog(beside(rules), "Edit", form -> {
                fill(form, f -> tick(f, "Scanner").setSelected(false));   // the one tool it had
                Screen.press(form, OK);
                Screen.press(Screen.dialogSaying("Tick at least one tool"), OK);
                Container again = Screen.dialogSaying("Rule description");
                fill(again, f -> tick(f, "Repeater").setSelected(true));
                Screen.press(again, OK);
            });
            Expect.equal(tools(rules, 0), "Repeater", "the tool that was chosen then");
        }));

        Harness.test("a rule for every tool is kept as one for all tools", () -> open((sm, panel, rules, macros) -> {
            select(rules, 0);
            Screen.inDialog(beside(rules), "Edit", form -> {
                fill(form, f -> { for (String t : SessionPanel.TOOLS) tick(f, SessionPanel.label(t)).setSelected(true); });
                Screen.press(form, OK);
            });
            Expect.equal(tools(rules, 0), "All tools", "as the list says it");
        }));

        Harness.test("a credential that is missing is asked for, and what was filled in is still there", () -> open((sm, panel, rules, macros) -> {
            Screen.inDialog(beside(rules), "Add", form -> {
                fill(form, f -> {
                    field(f, "Rule description", JTextField.class).setText("Key");
                    field(f, "Authentication", JComboBox.class).setSelectedItem("API key in a header");
                });
                Screen.press(form, OK);
                Screen.press(Screen.dialogSaying("Enter the key"), OK);
                Container again = Screen.dialogSaying("Rule description");
                Expect.equal(Screen.onEdt(() -> field(again, "Rule description", JTextField.class).getText()), "Key", "the name");
                Screen.press(again, CANCEL);
            });
            Expect.equal(sm.rules().size(), 1, "nothing was added");
        }));

        Harness.test("cancelling the editor changes nothing", () -> open((sm, panel, rules, macros) -> {
            select(rules, 0);
            Screen.inDialog(beside(rules), "Edit", form -> {
                fill(form, f -> { field(f, "Rule description", JTextField.class).setText("other"); tick(f, "Proxy").setSelected(true); });
                Screen.press(form, CANCEL);
            });
            Expect.equal(sm.rules().get(0).name, "Use cookies from the cookie jar", "its name");
            Expect.equal(tools(rules, 0), "Scanner", "its tools");
        }));

        Harness.test("a copy of a rule is a rule of its own, with everything the first has", () -> open((sm, panel, rules, macros) -> {
            SessionRule from = sm.rules().get(0);
            for (java.lang.reflect.Field f : SessionRule.class.getFields()) if (f.getType() == String.class) f.set(from, "value of " + f.getName());
            from.auth = SessionRule.Auth.BASIC;
            from.sign = SessionRule.Sign.values()[1];
            from.enabled = false;
            from.useCookieJar = false;
            from.trigger = SessionRule.Trigger.CONTAINS;
            select(rules, 0);
            Screen.press(beside(rules), "Duplicate");
            SessionRule copy = sm.rules().get(1);
            for (java.lang.reflect.Field f : SessionRule.class.getFields())
                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) Expect.equal(f.get(copy), f.get(from), f.getName());
            copy.tools.add("proxy");
            Expect.isFalse(from.tools.contains("proxy"), "changing the copy leaves the first alone");
        }));

        Harness.test("rules are moved, switched off and removed, and the screen keeps the moved one selected", () -> open((sm, panel, rules, macros) -> {
            SessionRule second = new SessionRule();
            second.name = "second";
            sm.rules().add(second);
            Screen.onEdt(() -> { panel.refreshAll(); return null; });
            select(rules, 1);
            Screen.press(beside(rules), "Up");
            Expect.equal(sm.rules().get(0).name, "second", "moved up");
            Expect.equal(rules.getSelectedRow(), 0, "and still selected");
            Screen.press(beside(rules), "Up");
            Expect.equal(sm.rules().get(0).name, "second", "the first has nowhere to go");
            Screen.onEdt(() -> { rules.setValueAt(false, 0, 0); return null; });
            Expect.isFalse(second.enabled, "switched off");
            Screen.press(beside(rules), "Remove");
            Expect.equal(sm.rules().size(), 1, "removed");
            Expect.isFalse(sm.rules().contains(second), "the one that was selected");
        }));

        Harness.test("a project that is opened shows its own rules and macros", () -> open((sm, panel, rules, macros) -> {
            SessionManager.State project = new SessionManager.State();
            project.rules = List.of(SessionManager.defaultRule(), new SessionRule(), new SessionRule());
            project.macros = List.of(new Macro("Log in"));
            int[] told = new int[2];
            Screen.onEdt(() -> {
                rules.getModel().addTableModelListener(e -> told[RULES]++);
                macros.getModel().addTableModelListener(e -> told[MACROS]++);
                return null;
            });
            sm.restore(project);
            Screen.await("the tables to be told", () -> told[RULES] > 0 && told[MACROS] > 0);
            Expect.equal(rules.getRowCount(), 3, "its rules");
            Expect.equal(macros.getValueAt(0, 0), "Log in", "its macro");
        }));

        Harness.test("a copy of a macro has a name no other has, and its own requests and extractions", () -> open((sm, panel, rules, macros) -> {
            Macro m = new Macro("Log in");
            m.items.add(new Macro.Item(SHOP, new HttpMessage("GET /login HTTP/1.1\r\n\r\n".getBytes())));
            m.extractions.add(new Extraction("token", Extraction.From.HEADER, "X-Token"));
            sm.macros().add(m);
            Screen.onEdt(() -> { panel.refreshAll(); return null; });
            for (int i = 0; i < 2; i++) { select(macros, 0); Screen.press(beside(macros), "Duplicate"); }
            Expect.equal(sm.macros().stream().map(x -> x.name).toList(), List.of("Log in", "Log in copy 2", "Log in copy"), "the names");
            Macro copy = sm.macros().get(1);
            Expect.equal(copy.items.get(0).request().path(), "/login", "its request");
            Expect.equal(copy.extractions.get(0).toString(), m.extractions.get(0).toString(), "its extraction");
            copy.items.clear();
            Expect.equal(m.items.size(), 1, "emptying the copy leaves the first alone");
        }));

        Harness.test("a macro that is renamed takes the rules that run it along", () -> open((sm, panel, rules, macros) -> {
            sm.macros().add(new Macro("Log in"));
            sm.macros().add(new Macro("Taken"));
            sm.rules().get(0).macroName = "Log in";
            Screen.onEdt(() -> { panel.refreshAll(); return null; });
            for (String[] c : new String[][]{ {"Sign in", "Sign in"}, {"Taken", "Sign in"}, {" ", "Sign in"} }) {
                select(macros, 0);
                Screen.inDialog(beside(macros), "Edit", form -> {
                    fill(form, f -> field(f, "Macro description:", JTextField.class).setText(c[0]));
                    Screen.press(form, "OK");
                });
                Expect.equal(sm.macros().get(0).name, c[1], "named \"" + c[0] + "\"");
                Expect.equal(sm.rules().get(0).macroName, c[1], "the rule that runs it");
            }
        }));

        Harness.test("a macro's requests are put in order, tried out, and put back when the editor is cancelled", () -> open((sm, panel, rules, macros) -> {
            java.util.List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();
            com.sun.net.httpserver.HttpServer site = com.sun.net.httpserver.HttpServer.create(
                    new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
            site.createContext("/", x -> {
                asked.add(x.getRequestURI().getPath());
                x.getResponseHeaders().set("X-Token", "t-" + asked.size());
                x.sendResponseHeaders(200, -1);
                x.close();
            });
            site.start();
            try {
                HttpService here = new HttpService("127.0.0.1", site.getAddress().getPort(), false);
                Macro m = new Macro("Log in");
                for (String path : new String[]{"/one", "/two", "/three"})
                    m.items.add(new Macro.Item(here, new HttpMessage(("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n").getBytes())));
                m.extractions.add(new Extraction("id", Extraction.From.COOKIE, "sid"));
                sm.macros().add(m);
                Screen.onEdt(() -> { panel.refreshAll(); return null; });
                select(macros, 0);
                Screen.inDialog(beside(macros), "Edit", editor -> {
                    JTable items = Screen.first(editor, JTable.class);
                    select(items, 0);
                    Screen.press(editor, "Move down");
                    Expect.equal(items.getSelectedRow(), 1, "the one that was moved stays selected");
                    select(items, 2);
                    Screen.press(editor, "Remove item");
                    Screen.inDialog(extractions(editor), "Add", form -> {
                        fill(form, f -> {
                            field(f, "Name", JTextField.class).setText("csrf");
                            field(f, "Source", JComboBox.class).setSelectedItem(Extraction.From.HEADER);
                            field(f, "Pattern, name or regex", JTextField.class).setText("X-Token");
                        });
                        Screen.press(form, OK);
                    });
                    JTable taken = extracted(editor);
                    select(taken, 0);
                    Screen.inDialog("an extraction's editor", (Runnable) () -> doubleClick(taken), form -> {
                        fill(form, f -> field(f, "Pattern, name or regex", JTextField.class).setText("other"));
                        Screen.press(form, OK);
                    });
                    Expect.equal(taken.getValueAt(0, 2), "other", "the extraction was changed");
                    Screen.press(editor, "Test macro");
                    Screen.await("the macro to end", () -> Screen.text(editor).contains("csrf=t-2"));
                    Expect.equal(asked, List.of("/two", "/one"), "what was sent, in the new order and without the one removed");
                    Screen.inDialog(editor, "Cancel", sure -> Screen.press(sure, "Yes"));
                });
                Expect.equal(m.items.stream().map(i -> i.request().path()).toList(), List.of("/one", "/two", "/three"), "its requests are back");
                Expect.equal(m.extractions.stream().map(Extraction::toString).toList(), List.of("id (" + Extraction.From.COOKIE + ": sid)"), "and what it extracts, as it was");
            } finally { site.stop(0); }
        }));

        Harness.test("the cookie removed from the jar is the one that was selected, whatever arrived since", () -> open((sm, panel, rules, macros) -> {
            sm.jar().set(cookie("b"));
            sm.jar().set(cookie("c"));
            Screen.press(panel, "Open cookie jar");
            javax.swing.JDialog jar = (javax.swing.JDialog) java.util.Arrays.stream(java.awt.Window.getWindows())
                    .filter(w -> w.isShowing() && w instanceof javax.swing.JDialog d && "Cookie jar".equals(d.getTitle())).findFirst().orElseThrow();
            try {
                JTable table = Screen.first(jar.getContentPane(), JTable.class);
                String chosen = String.valueOf(table.getValueAt(0, 1));
                select(table, 0);
                // As the proxy does while the window is open: the jar changes, the table does not until it is refreshed.
                sm.jar().remove(sm.jar().all().get(0));
                sm.jar().set(cookie("a"));
                sm.jar().set(cookie(chosen));
                Screen.press(jar.getContentPane(), "Remove");
                Expect.isFalse(sm.jar().all().stream().anyMatch(c -> c.name.equals(chosen)), "\"" + chosen + "\" is gone: " + sm.jar().all().stream().map(c -> c.name).toList());
                Expect.equal(sm.jar().all().size(), 2, "the others are kept");
                Screen.inDialog(jar.getContentPane(), "Add", form -> {
                    fill(form, f -> {
                        field(f, "Name", JTextField.class).setText(" sid ");
                        field(f, "Value", JTextField.class).setText("7");
                        field(f, "Domain", JTextField.class).setText("shop.test");
                        field(f, "Path", JTextField.class).setText("");
                    });
                    Screen.press(form, OK);
                });
                Cookie added = sm.jar().all().stream().filter(c -> c.name.equals("sid")).findFirst().orElseThrow();
                Expect.equal(added.value + added.domain + added.path, "7shop.test/", "the cookie added by hand, for every path");
                Screen.press(jar.getContentPane(), "Empty cookie jar");
                Expect.equal(table.getRowCount(), 0, "emptied");
            } finally { Screen.onEdt(() -> { jar.dispose(); return null; }); }
        }));
    }
}
