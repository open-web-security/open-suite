package osertsuite.dashboard;

import com.sun.net.httpserver.HttpServer;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.core.SuiteContext;
import osertsuite.engine.ScanAuth;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;

import javax.swing.JCheckBox;
import javax.swing.JList;
import javax.swing.JPasswordField;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.UIManager;
import java.awt.Container;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;

/** The scan wizard's Application login step: what is chosen on it, and what the scan is then told to do. */
public final class ApplicationLoginPanelTest {

    private static final String BROWSER = "Use the browser's session (log in to the application in the browser first)",
            CREDENTIALS = "Log in with a username and password", NOBODY = "Do not log in";
    /** What Java's own dialogs have on their buttons, in the language of the machine. */
    private static final String OK = UIManager.getString("OptionPane.okButtonText"), CANCEL = UIManager.getString("OptionPane.cancelButtonText");

    /** A site whose account page greets who is signed in, which takes the cookie sid=1, and shows anyone else a login page. */
    private static final class Site implements AutoCloseable {
        final HttpServer server;
        final HttpService service;
        final SuiteContext ctx = new SuiteContext();
        volatile int delay;   // ms before an answer

        Site() throws Exception {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", x -> {
                try { Thread.sleep(delay); } catch (InterruptedException e) { return; }
                String cookies = String.valueOf(x.getRequestHeaders().getFirst("Cookie"));
                byte[] b = (cookies.matches(".*\\bsid=1\\b.*") ? "Signed in as alice" : "Please log in").getBytes();
                x.sendResponseHeaders(200, b.length);
                x.getResponseBody().write(b);
                x.close();
            });
            server.start();
            service = new HttpService("127.0.0.1", server.getAddress().getPort(), false);
        }

        /** The browser asks for a page through the proxy, with these headers. */
        Site browsed(String path, String... headers) {
            StringBuilder sb = new StringBuilder("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1:" + service.port() + "\r\nUser-Agent: TheBrowser/1\r\n");
            for (String h : headers) sb.append(h).append("\r\n");
            LogEntry e = new LogEntry("proxy", service, new HttpMessage((sb + "\r\n").getBytes()));
            e.setResponse(new HttpMessage("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: 2\r\n\r\nok".getBytes()));
            ctx.store().add(e);
            return this;
        }

        @Override public void close() { server.stop(0); }
    }

    private interface Visit { void to(Site site, ApplicationLoginPanel panel) throws Exception; }

    private static void open(Visit visit) {
        try (Site site = new Site()) {
            ApplicationLoginPanel panel = Screen.onEdt(() -> new ApplicationLoginPanel(site.ctx, () -> List.of(site.service.url() + "/")));
            visit.to(site, panel);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static void refresh(ApplicationLoginPanel panel) { Screen.onEdt(() -> { panel.refresh(); return null; }); }
    private static ScanAuth auth(ApplicationLoginPanel panel) { return Screen.onEdt(panel::auth); }

    private static JTable table(Container in, String column) {
        for (JTable t : Screen.all(in, JTable.class))
            for (int c = 0; c < t.getColumnCount(); c++) if (column.equals(t.getColumnName(c))) return t;
        throw new AssertionError("no table with a column " + column);
    }

    /** The nearest part of the screen around a table that has a button of this name: several lists have an Add or a Remove. */
    private static Container with(JTable table, String button) {
        for (Container c = table; c != null; c = c.getParent())
            if (Screen.all(c, javax.swing.AbstractButton.class).stream().anyMatch(b -> button.equals(b.getText()))) return c;
        throw new AssertionError("no " + button + " near this table");
    }

    private static void select(JTable t, int row) { Screen.onEdt(() -> { t.setRowSelectionInterval(row, row); return null; }); }

    private static void type(Container form, int field, String text) {
        Screen.onEdt(() -> { Screen.all(form, JTextField.class).get(field).setText(text); return null; });
    }

    private static List<String> headers(List<ScanAuth.Header> hs) { return hs.stream().map(h -> h.name() + ": " + h.value()).toList(); }

    public void run() {
        Harness.suite("application login step");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("the browser's session is offered as soon as there is one, and what is unticked is not sent", () -> open((site, panel) -> {
            refresh(panel);
            Expect.equal(auth(panel).mode, ScanAuth.Mode.NONE, "nobody has logged in yet");
            site.browsed("/me", "Cookie: sid=1; theme=dark", "Authorization: Bearer abc");
            refresh(panel);
            JTable sent = table(panel, "Send");
            Expect.equal(sent.getRowCount(), 3, "each cookie, and the header");
            ScanAuth all = auth(panel);
            Expect.equal(all.mode, ScanAuth.Mode.BROWSER, "the browser's session is chosen by itself");
            Expect.equal(headers(all.headers), List.of("Cookie: sid=1; theme=dark", "Authorization: Bearer abc"), "what is sent");
            Expect.equal(headers(all.extra), List.of("User-Agent: TheBrowser/1"), "under the browser's own name");
            for (int r = 0; r < 3; r++) if (!"Cookie: sid".equals(sent.getValueAt(r, 2))) { int row = r; Screen.onEdt(() -> { sent.setValueAt(false, row, 0); return null; }); }
            site.browsed("/me", "Cookie: sid=1; theme=light", "Authorization: Bearer def");
            refresh(panel);
            ScanAuth some = auth(panel);
            Expect.equal(headers(some.headers), List.of("Cookie: sid=1"), "what is ticked, also after the list is read again");
            Expect.equal(List.copyOf(some.dropCookies), List.of(site.service.url() + "\ntheme"), "a cookie left out stays out when the browser sends it again");
        }));

        Harness.test("a choice made by hand is kept, and a browser session that is missing is told to the scan", () -> open((site, panel) -> {
            Screen.press(panel, BROWSER);
            refresh(panel);
            Expect.isTrue(Screen.text(panel).contains("No session observed for " + site.service.url()), "the step says there is none");
            Expect.isTrue(auth(panel).sessionMissing, "and so will the scan");
            Screen.press(panel, NOBODY);
            site.browsed("/me", "Cookie: sid=1");
            refresh(panel);
            Expect.equal(auth(panel).mode, ScanAuth.Mode.NONE, "no login was asked for");
            Expect.isFalse(auth(panel).sessionMissing, "and none is missed");
        }));

        Harness.test("credentials are added, changed and deleted, and the selected ones are logged in with", () -> open((site, panel) -> {
            Screen.press(panel, CREDENTIALS);
            Expect.isTrue(panel.problem() != null, "with none there is nobody to log in as");
            JTable list = table(panel, "Username");
            Container near = with(list, "New");
            Screen.inDialog(near, "New", form -> {
                type(form, 1, "alice");
                Screen.inDialog(form, "OK", complaint -> {
                    Expect.isTrue(Screen.text(complaint).contains("Enter a label"), "a label is asked for");
                    Screen.press(complaint, OK);
                });
                type(form, 0, " Alice ");
                Screen.onEdt(() -> { Screen.first(form, JPasswordField.class).setText("pa ss"); return null; });
                Screen.press(form, "OK");
            });
            Screen.inDialog(near, "New", form -> { type(form, 0, "Bob"); type(form, 1, "bob"); Screen.press(form, "OK"); });
            Expect.equal(list.getValueAt(0, 0), "Alice", "the label, trimmed");
            Expect.equal(auth(panel).username, "bob", "the one just added is selected");
            select(list, 0);
            ScanAuth a = auth(panel);
            Expect.equal(a.mode + " " + a.username + " " + a.password, "CREDENTIALS alice pa ss", "the selected one");
            Screen.inDialog(near, "Edit", form -> { type(form, 1, "eve"); Screen.press(form, "Cancel"); });
            Expect.equal(list.getValueAt(0, 1), "alice", "an edit that was cancelled");
            select(list, 0);
            Screen.inDialog(near, "Edit", form -> { type(form, 1, "alice2"); Screen.press(form, "OK"); });
            Expect.equal(list.getValueAt(0, 1), "alice2", "an edit that was kept");
            Expect.isNull(panel.problem(), "there is somebody to log in as");
            for (int i = 0; i < 2; i++) { select(list, 0); Screen.press(near, "Delete"); }
            Expect.isTrue(panel.problem() != null, "and again there is not");
        }));

        Harness.test("who the scan logs in as stays the one selected when it is edited, and is always shown", () -> open((site, panel) -> {
            Screen.press(panel, CREDENTIALS);
            JTable list = table(panel, "Username");
            Container near = with(list, "New");
            for (String who : new String[]{"alice", "bob", "carol"})
                Screen.inDialog(near, "New", form -> { type(form, 0, who); type(form, 1, who); Screen.press(form, "OK"); });
            select(list, 1);
            Screen.inDialog(near, "Edit", form -> { type(form, 0, "Bob"); Screen.press(form, "OK"); });
            Expect.equal(auth(panel).username, "bob", "after an edit");
            Expect.equal(list.getSelectedRow(), 1, "and the list shows it");
            Screen.press(near, "Delete");
            Expect.equal(list.getValueAt(list.getSelectedRow(), 1), auth(panel).username, "after one is deleted, the list shows who is next");
        }));

        Harness.test("a session check is not made with the session of somebody else than the scan logs in as", () -> open((site, panel) -> {
            site.browsed("/me");
            Screen.press(panel, CREDENTIALS);
            JTable list = table(panel, "Username");
            Container near = with(list, "New"), checks = with(table(panel, "Logged-in text"), "Verify");
            for (String who : new String[]{"alice", "bob"})
                Screen.inDialog(near, "New", form -> { type(form, 0, who); type(form, 1, who); Screen.press(form, "OK"); });
            List<ScanAuth.Header> session = List.of(new ScanAuth.Header(site.service.url(), "Cookie", "sid=1"));
            Screen.onEdt(() -> { panel.loggedIn(panel.credentials().get(0), session, List.of(), "Login completed"); return null; });
            Screen.inDialog(checks, "Add...", form -> {   // bob is selected, and it was alice who logged in
                Expect.isTrue(Screen.text(form).contains("Press Test login first"), "it asks for a login as the one selected");
                Screen.press(form, OK);
            });
            select(list, 0);
            Screen.inDialog(checks, "Add...", form -> {
                Expect.isTrue(Screen.text(form).contains("1 of 1 shown"), "for alice a request can be chosen");
                Screen.press(form, "Cancel");
            });
            Screen.inDialog(near, "Edit", form -> { type(form, 1, "alice2"); Screen.press(form, "OK"); });
            Screen.inDialog(checks, "Add...", form -> {
                Expect.isTrue(Screen.text(form).contains("Press Test login first"), "a login that was changed has to be tried again");
                Screen.press(form, OK);
            });
        }));

        Harness.test("a scan that is to log in with credentials does not start without any", () -> {
            NewScanWizard w = Screen.onEdt(() -> new NewScanWizard(new SuiteContext(), null));
            try {
                Screen.onEdt(() -> {
                    w.startOn("http://shop.test/");
                    ((javax.swing.JRadioButton) part(w, "typeCrawlAudit")).doClick(0);
                    ((javax.swing.JComboBox<?>) part(part(w, "webConfig"), "preset")).setSelectedIndex(0);
                    return null;
                });
                Screen.press(w.login(), CREDENTIALS);
                Screen.press(w.getContentPane(), "Scan");
                Expect.isFalse(w.started(), "nothing started");
                Expect.isTrue(w.problem().contains("credentials"), "it says why: " + w.problem());
                Expect.isTrue(shown(w.login(), w), "the step where they are added is opened");
                Screen.press(w.login(), NOBODY);
                Screen.press(w.getContentPane(), "Scan");
                Expect.isTrue(w.started(), "without a login it starts");
            } finally { Screen.onEdt(() -> { w.dispose(); return null; }); }
        });

        for (boolean added : new boolean[]{false, true}) Harness.test("a scan of an API, which has no login step, takes nothing from what was chosen there before"
                + (added ? "" : ", and is not stopped by it"), () -> {
            NewScanWizard w = Screen.onEdt(() -> new NewScanWizard(new SuiteContext(), null));
            try {
                Screen.press(w.login(), CREDENTIALS);
                if (added) Screen.inDialog(w.login(), "New", form -> { type(form, 0, "alice"); type(form, 1, "alice"); Screen.press(form, "OK"); });
                Screen.onEdt(() -> {
                    ((javax.swing.JRadioButton) part(w, "typeApiOnly")).doClick(0);
                    w.apiDefinition().parse("{\"openapi\":\"3.0.0\",\"servers\":[{\"url\":\"https://api.test\"}],\"paths\":{\"/a\":{\"get\":{}}}}", "api.json");
                    ((javax.swing.JComboBox<?>) part(part(w, "apiConfig"), "preset")).setSelectedIndex(0);
                    return null;
                });
                Screen.press(w.getContentPane(), "Scan");
                Expect.isTrue(w.started(), "it starts: " + w.problem());
                Expect.equal(w.scanAuth().mode, ScanAuth.Mode.NONE, "without a login that is nowhere to be seen");
            } finally { Screen.onEdt(() -> { w.dispose(); return null; }); }
        });

        Harness.test("a header typed in goes with every request, if its name is one", () -> open((site, panel) -> {
            JTable extra = Screen.all(panel, JTable.class).stream().filter(t -> t.getColumnCount() == 2 && t.getColumnName(0).equals("Header")).findFirst().orElseThrow();
            Container near = with(extra, "Add");
            Screen.inDialog(near, "Add", form -> {
                type(form, 0, "not a name");
                Screen.press(form, OK);
                Screen.press(Screen.dialogSaying("Invalid header name"), OK);
            });
            Screen.inDialog(near, "Add", form -> { type(form, 0, "X-Team: "); type(form, 1, " red "); Screen.press(form, OK); });
            Screen.inDialog(near, "Add", form -> { type(form, 0, "User-Agent"); type(form, 1, "mine"); Screen.press(form, OK); });
            Expect.equal(headers(auth(panel).extra), List.of("X-Team: red", "User-Agent: mine"), "the two that were good");
            site.browsed("/me", "Cookie: sid=1");
            refresh(panel);
            Expect.equal(headers(auth(panel).extra), List.of("X-Team: red", "User-Agent: mine"), "a name of the user's own is kept over the browser's");
            select(extra, 0);
            Screen.press(near, "Remove");
            Expect.equal(headers(auth(panel).extra), List.of("User-Agent: mine"), "the other is left");
        }));

        Harness.test("pages to leave alone are typed or picked, the ones that log out picked already", () -> open((site, panel) -> {
            site.browsed("/").browsed("/news").browsed("/user/logout?x=1").browsed("/admin/delete");
            String at = site.service.url();
            Screen.inDialog(panel, "Enter URL...", form -> {
                Screen.onEdt(() -> {
                    for (JTextArea a : Screen.all(form, JTextArea.class)) if (a.isEditable()) a.setText(" /private/* \n\n/private/*\n" + at + "/news");
                    return null;
                });
                Screen.press(form, OK);
            });
            Expect.equal(auth(panel).avoid, List.of("/private/*", at + "/news"), "what was typed, once each");
            Screen.inDialog(panel, "Select...", form -> {
                JList<?> pages = Screen.first(form, JList.class);
                Expect.equal(pages.getModel().getElementAt(0), at + "/user/logout", "the page that logs out comes first");
                type(form, 0, "delete");
                Screen.onEdt(() -> { pages.setSelectedIndex(0); return null; });
                Expect.isTrue(Screen.text(form).contains("1 of 2 shown, 2 selected"), "what was picked before the search stays picked");
                Screen.press(form, OK);
            });
            Expect.equal(auth(panel).avoid, List.of("/private/*", at + "/news", at + "/user/logout", at + "/admin/delete"), "both were added");
        }));

        Harness.test("the session options are kept on OK and left on Cancel", () -> open((site, panel) -> {
            site.browsed("/me", "Cookie: sid=1");
            refresh(panel);
            for (String button : new String[]{CANCEL, OK}) {
                Screen.inDialog(panel, "Options...", form -> {
                    Screen.onEdt(() -> {
                        Screen.button(form, "Continue the scan and only report it").doClick(0);
                        ((JCheckBox) Screen.button(form, "Log in again when the session ends (username and password only)")).setSelected(false);
                        Screen.first(form, JTextField.class).setText("nonce, ,stamp nonce");
                        return null;
                    });
                    Screen.press(form, button);
                });
                ScanAuth a = auth(panel);
                boolean kept = button.equals(OK);
                Expect.equal(a.pauseOnLoss, !kept, "pausing, after " + button);
                Expect.equal(a.relogin, !kept, "logging in again, after " + button);
                Expect.equal(List.copyOf(a.formTokens), kept ? List.of("nonce", "stamp") : List.of(), "form tokens, after " + button);
            }
            Expect.isTrue(Screen.text(panel).contains("the scan continues and reports it"), "the step says what happens when the session ends");
        }));

        Harness.test("a session check is proven on the application before it can be added, and then tells what the login needs", () -> open((site, panel) -> {
            site.browsed("/public").browsed("/me", "Cookie: sid=1; theme=dark");
            refresh(panel);
            JTable checks = table(panel, "Logged-in text");
            Container near = with(checks, "Verify");
            Screen.press(panel, "Find required");
            Expect.isTrue(Screen.text(panel).contains("Add and verify a session check first"), "without a check there is nothing to go by");
            Screen.inDialog(near, "Add...", form -> {
                JTextField search = Screen.all(form, JTextField.class).get(0), text = Screen.all(form, JTextField.class).get(1);
                JList<?> requests = Screen.first(form, JList.class);
                Expect.isTrue(Screen.text(form).contains("2 of 2 shown"), "both pages are offered");
                Screen.onEdt(() -> { search.setText("ME"); return null; });
                Expect.isTrue(Screen.text(form).contains("1 of 2 shown"), "one is found");
                Screen.onEdt(() -> { requests.setSelectedIndex(0); return null; });
                Screen.await("both answers", () -> Screen.text(form).contains("Signed in as alice") && Screen.text(form).contains("Please log in"));
                Expect.isFalse(Screen.button(form, "OK").isEnabled(), "nothing is proven yet");
                Screen.onEdt(() -> { text.setText("nobody says this"); return null; });
                Screen.press(form, "Verify");
                Screen.await("the verdict", () -> Screen.button(form, "Verify").isEnabled() && !Screen.text(form).contains("Verifying..."));
                Expect.isFalse(Screen.button(form, "OK").isEnabled(), "text that is not there proves nothing");
                Screen.onEdt(() -> { text.setText("Signed in as"); return null; });
                Screen.press(form, "Verify");
                Screen.await("the proof", () -> Screen.button(form, "OK").isEnabled());
                Screen.onEdt(() -> { text.setText("Signed in"); return null; });
                Expect.isFalse(Screen.button(form, "OK").isEnabled(), "other text has to be proven again");
                Screen.press(form, "Verify");
                Screen.await("the proof", () -> Screen.button(form, "OK").isEnabled());
                Screen.press(form, "OK");
            });
            Expect.equal(checks.getValueAt(0, 1), "Signed in", "the check is listed");
            Expect.equal(auth(panel).checks.size(), 1, "and goes with the scan");
            site.delay = 200;
            Screen.press(panel, "Find required");
            JTable sent = table(panel, "Send");
            refresh(panel);   // as going to another step and back does, while the requests are still on their way
            Screen.await("what is needed", () -> !"".equals(sent.getValueAt(1, 4)));
            site.delay = 0;
            for (int r = 0; r < 2; r++)
                Expect.equal(sent.getValueAt(r, 4), "Cookie: sid".equals(sent.getValueAt(r, 2)) ? "yes" : "no", sent.getValueAt(r, 2) + " is needed");
            site.server.removeContext("/");   // the application changes: the check no longer holds
            Screen.press(near, "Verify");
            Screen.await("the verdict", () -> Screen.button(near, "Verify").isEnabled());
            Expect.isFalse(auth(panel).checks.get(0).usable, "a check that fails is not relied on");
            Screen.press(panel, NOBODY);
            Expect.equal(auth(panel).checks.size(), 0, "a scan without a login has none");
        }));

        Harness.test("a header of the application's own can be marked as carrying its session", () -> open((site, panel) -> {
            java.util.Set<String> before = java.util.Set.copyOf(ScanAuth.MARKED);
            try {
                site.browsed("/me", "Accept: */*", "Sec-Fetch-Mode: cors", "X-Shop-Pass: p1");
                refresh(panel);
                Expect.equal(table(panel, "Send").getRowCount(), 0, "not known for one");
                Screen.inDialog(panel, "Mark header...", form -> {
                    JList<?> names = Screen.first(form, JList.class);
                    Expect.equal(names.getModel().getSize(), 1, "the headers every browser sends are not offered");
                    Screen.onEdt(() -> { names.setSelectedIndex(0); return null; });
                    Screen.press(form, OK);
                });
                Expect.equal(headers(auth(panel).headers), List.of("X-Shop-Pass: p1"), "it is the session now");
            } finally { ScanAuth.MARKED.retainAll(before); }
        }));
    }

    /** Whether a part of a window that is not open yet would be seen in it: it and all it stands in are switched to. */
    private static boolean shown(java.awt.Component c, java.awt.Window in) {
        for (; c != null && c != in; c = c.getParent()) if (!c.isVisible()) return false;
        return true;
    }

    private static Object part(Object of, String name) {
        try { java.lang.reflect.Field f = of.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(of); }
        catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
    }
}
