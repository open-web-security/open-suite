package osertsuite.intruder;

import osertsuite.core.HttpMessage;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import java.nio.charset.StandardCharsets;

/** Tests which attack results the view and capture filters want. */
public final class AttackFilterTest {

    private static HttpMessage msg(String s) { return new HttpMessage(s.getBytes(StandardCharsets.ISO_8859_1)); }

    private static ResultsWindow.Result result(String payload, int status, String body) {
        HttpMessage resp = status == 0 ? null : msg("HTTP/1.1 " + status + " X\r\nContent-Length: " + body.length() + "\r\n\r\n" + body);
        return new ResultsWindow.Result(1, payload, null, msg("GET /" + payload + " HTTP/1.1\r\n\r\n"), resp, status,
                resp == null ? 0 : resp.length(), 5, null, new Object[0]);
    }

    public void run() {
        Harness.suite("intruder attack filter");

        Harness.test("a new filter wants everything and says so", () -> {
            AttackFilter f = new AttackFilter();
            Expect.isTrue(f.all() && f.accepts(result("a", 200, "ok"), "", false) && f.accepts(result("a", 0, ""), "", false), "everything is wanted");
            Expect.isTrue("Showing all items".equals(f.summary("Showing all items")), "got " + f.summary("Showing all items"));
        });

        Harness.test("status classes are hidden one by one, and an unanswered request is not among them", () -> {
            AttackFilter f = new AttackFilter();
            f.show4xx = false; f.show5xx = false;
            Expect.isTrue(f.accepts(result("a", 200, "")  , "", false) && f.accepts(result("a", 302, ""), "", false), "2xx and 3xx stay");
            Expect.isTrue(!f.accepts(result("a", 404, ""), "", false) && !f.accepts(result("a", 503, ""), "", false), "4xx and 5xx go");
            Expect.isTrue(f.accepts(result("a", 0, ""), "", false), "no response is not a status class");
            Expect.isTrue("Hiding 4xx and 5xx responses".equals(f.summary("")), "got " + f.summary(""));
        });

        Harness.test("the search term looks in the payload, the request and the response", () -> {
            AttackFilter f = new AttackFilter();
            f.term = "WELCOME";
            Expect.isTrue(f.accepts(result("a", 200, "welcome back"), "", false), "case is ignored unless asked for");
            f.caseSensitive = true;
            Expect.isTrue(!f.accepts(result("a", 200, "welcome back"), "", false), "and kept when asked for");
            f.caseSensitive = false; f.negative = true;
            Expect.isTrue(!f.accepts(result("a", 200, "welcome back"), "", false) && f.accepts(result("a", 200, "denied"), "", false), "a negative search turns it round");
            f.negative = false; f.regex = true; f.term = "/adm.n\\b";
            Expect.isTrue(f.accepts(result("admin", 200, ""), "", false) && !f.accepts(result("user", 200, ""), "", false), "an expression is matched as one");
            f.term = "(";
            Expect.isTrue(!f.accepts(result("a", 200, "("), "", false), "an expression that does not compile matches nothing");
        });

        Harness.test("notes, highlights and unanswered requests", () -> {
            AttackFilter f = new AttackFilter();
            f.notesOnly = true;
            Expect.isTrue(f.accepts(result("a", 200, ""), "look", false) && !f.accepts(result("a", 200, ""), " ", false), "only rows with a comment");
            f.notesOnly = false; f.highlightedOnly = true;
            Expect.isTrue(f.accepts(result("a", 200, ""), "", true) && !f.accepts(result("a", 200, ""), "", false), "only highlighted rows");
            f.highlightedOnly = false; f.discardUnanswered = true;
            Expect.isTrue(!f.accepts(result("a", 0, ""), "", false) && f.accepts(result("a", 200, ""), "", false), "an unanswered request is discarded");
            Expect.isTrue("Discarding items without responses".equals(f.summary("")), "got " + f.summary(""));
        });

        Harness.test("every choice in the filter dialogs sits inside its group, at the font in use", () -> {
            if (java.awt.GraphicsEnvironment.isHeadless()) return;
            try {
                for (boolean capture : new boolean[] { false, true }) {
                    AttackFilterDialog[] d = new AttackFilterDialog[1];
                    javax.swing.SwingUtilities.invokeAndWait(() -> d[0] = new AttackFilterDialog(null, capture, new AttackFilter()));
                    javax.swing.SwingUtilities.invokeAndWait(() -> {
                        java.awt.Container root = d[0].getContentPane();
                        root.setSize(root.getPreferredSize());
                        root.doLayout();
                        int groups = 0;
                        for (java.awt.Component g : root.getComponents()) {
                            if (!(g instanceof javax.swing.JPanel p)) continue;
                            groups++;
                            for (java.awt.Component c : p.getComponents())
                                Expect.isTrue(c.getX() + c.getWidth() <= p.getWidth(), (capture ? "capture" : "view") + " filter: "
                                        + (c instanceof javax.swing.AbstractButton b ? b.getText() : c.getClass().getSimpleName())
                                        + " ends at " + (c.getX() + c.getWidth()) + " in a group " + p.getWidth() + " wide");
                            Expect.isTrue(g.getX() + g.getWidth() <= root.getWidth(), "a group stays inside the dialog");
                        }
                        Expect.equal(groups, capture ? 4 : 3, "the groups are all there");
                        for (java.awt.Component c : root.getComponents())
                            if (c instanceof javax.swing.JButton b)
                                Expect.isTrue(b.getX() + b.getWidth() <= root.getWidth(), b.getText() + " stays inside the dialog");
                        d[0].dispose();
                    });
                }
            } catch (java.lang.reflect.InvocationTargetException e) { throw new RuntimeException(e.getCause()); }
            catch (InterruptedException e) { throw new RuntimeException(e); }
        });
    }
}
