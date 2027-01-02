package osertsuite.report;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.Issue;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;

import javax.swing.JTable;
import javax.swing.JTextField;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** The report wizard: its steps, the choices it passes on, the file it writes, and what it says when it cannot. */
public final class ReportWizardTest {

    private static Issue issue(String title, Issue.Severity severity) {
        return new Issue(title, severity, Issue.Confidence.FIRM, new HttpService("shop.test", 80, false), "/p", "q", "detail of " + title, "", "",
                new HttpMessage("GET /p HTTP/1.1\r\n\r\n".getBytes()), new HttpMessage("HTTP/1.1 200 OK\r\n\r\n".getBytes()));
    }

    private interface Visit { void to(ReportWizard wizard, Container screen, Path home) throws Exception; }

    private static void open(Visit visit) {
        String home = System.getProperty("user.home");
        try {
            Path dir = Files.createTempDirectory("ot-report").toRealPath();
            System.setProperty("user.home", dir.toString());
            ReportWizard w = Screen.onEdt(() -> new ReportWizard(null, List.of(issue("SQL injection", Issue.Severity.HIGH),
                    issue("Weak cookie", Issue.Severity.LOW), issue("Weak cookie", Issue.Severity.LOW)), "shop"));
            try { visit.to(w, w.getContentPane(), dir); }
            finally {
                Screen.onEdt(() -> { w.dispose(); return null; });
                System.setProperty("user.home", home);
                try (var all = Files.walk(dir)) { all.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
            }
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static void next(Container screen, int times) { for (int i = 0; i < times; i++) Screen.press(screen, "Next"); }

    /** The box with the file's name, which is the one that holds a path. */
    private static JTextField file(Container screen) {
        return Screen.onEdt(() -> Screen.all(screen, JTextField.class).stream().filter(f -> f.getText().contains(java.io.File.separator)).findFirst().orElseThrow());
    }

    public void run() {
        Harness.suite("report wizard");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("a report is written where it says, of the types that were left ticked", () -> open((w, screen, home) -> {
            next(screen, 3);
            JTable types = Screen.first(screen, JTable.class);
            Expect.equal(types.getValueAt(0, 1) + " " + types.getValueAt(0, 2) + ", " + types.getValueAt(1, 1) + " " + types.getValueAt(1, 2),
                    "SQL injection 1, Weak cookie 2", "the types, the most serious first, and how many of each");
            Screen.onEdt(() -> { types.setValueAt(false, 1, 0); return null; });
            next(screen, 1);
            Path file = Path.of(Screen.onEdt(() -> file(screen).getText()));
            Expect.isTrue(file.startsWith(home) && file.getFileName().toString().matches("shop-\\d{8}-\\d{6}\\.html"), "the name it suggests: " + file);
            next(screen, 1);
            Screen.await("the report", () -> Screen.text(screen).contains("Report completed"));
            String report = Files.readString(file);
            Expect.isTrue(report.contains("SQL injection") && !report.contains("Weak cookie"), "what is in it");
            Expect.isTrue(Screen.button(screen, "Close").isEnabled(), "and that is the end");
        }));

        Harness.test("going back for the other format changes the name it suggested, and not one that was typed", () -> open((w, screen, home) -> {
            next(screen, 4);
            for (int i = 0; i < 4; i++) Screen.press(screen, "Back");
            Screen.press(screen, "Export issue data (XML)");
            next(screen, 4);
            Expect.isTrue(Screen.onEdt(() -> file(screen).getText()).endsWith(".xml"), "XML: " + Screen.onEdt(() -> file(screen).getText()));
            String mine = home.resolve("mine.txt").toString();
            Screen.onEdt(() -> { file(screen).setText(mine); return null; });
            for (int i = 0; i < 4; i++) Screen.press(screen, "Back");
            Screen.press(screen, "Generate report (HTML)");
            next(screen, 4);
            Expect.equal(Screen.onEdt(() -> file(screen).getText()), mine, "the name that was typed");
            Expect.isTrue(Screen.onEdt(w::options).html, "in the format chosen last");
        }));

        Harness.test("a file that is there already is not written over without asking", () -> open((w, screen, home) -> {
            Path there = home.resolve("there.html");
            Files.writeString(there, "last month's report");
            next(screen, 4);
            Screen.onEdt(() -> { file(screen).setText(there.toString()); return null; });
            Screen.inDialog(screen, "Next", ask -> {
                Expect.isTrue(Screen.text(ask).contains("already exists"), "it asks: " + Screen.text(ask));
                Screen.press(ask, javax.swing.UIManager.getString("OptionPane.noButtonText"));
            });
            Expect.equal(Files.readString(there), "last month's report", "left as it was");
            Screen.inDialog(screen, "Next", ask -> Screen.press(ask, javax.swing.UIManager.getString("OptionPane.yesButtonText")));
            Screen.await("the report", () -> Screen.text(screen).contains("Report completed"));
            Expect.isTrue(Files.readString(there).contains("SQL injection"), "once agreed to it is replaced");
        }));

        Harness.test("a report that cannot be written says why, and can be put right", () -> open((w, screen, home) -> {
            next(screen, 4);
            Screen.onEdt(() -> { file(screen).setText(home.resolve("no such folder").resolve("r.html").toString()); return null; });
            next(screen, 1);
            Screen.await("the failure", () -> Screen.text(screen).contains("could not be written"));
            Screen.press(screen, "Back");
            Path good = home.resolve("r.html");
            Screen.onEdt(() -> { file(screen).setText(good.toString()); return null; });
            next(screen, 1);
            Screen.await("the report", () -> Screen.text(screen).contains("Report completed"));
            Expect.isTrue(Files.size(good) > 0, "it is there now");
        }));
    }
}
