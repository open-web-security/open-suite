package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;

import javax.swing.JRadioButton;
import javax.swing.JTextField;
import javax.swing.UIManager;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;

/** The start screen's New project: a project that is there already is not replaced by an empty one without asking. */
public final class StartupNewProjectTest {

    private static Object part(ProjectStartupDialog d, String name) {
        try { Field f = ProjectStartupDialog.class.getDeclaredField(name); f.setAccessible(true); return f.get(d); }
        catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
    }

    public void run() {
        Harness.suite("start screen, new project");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("a new project in the file of another asks first, and one in a new file does not", () -> {
            try {
                Path dir = Files.createTempDirectory("ot-new-project").toRealPath(), old = dir.resolve("client.osertsuite");
                Files.writeString(old, "a month of work");
                for (String way : new String[]{"no", "yes", "elsewhere"}) {
                    ProjectStartupDialog d = Screen.onEdt(() -> new ProjectStartupDialog(null, "OSERT Suite"));
                    try {
                        Screen.onEdt(() -> {
                            ((JRadioButton) part(d, "newOnDisk")).doClick(0);
                            ((JTextField) part(d, "newFile")).setText((way.equals("elsewhere") ? dir.resolve("new.osertsuite") : old).toString());
                            return null;
                        });
                        if (way.equals("elsewhere")) Screen.press(d.getContentPane(), "Next");
                        else Screen.inDialog(d.getContentPane(), "Next", ask -> {
                            Expect.isTrue(Screen.text(ask).contains("already exists"), "it asks: " + Screen.text(ask));
                            Screen.press(ask, UIManager.getString(way.equals("yes") ? "OptionPane.yesButtonText" : "OptionPane.noButtonText"));
                        });
                        Expect.equal(d.proceeded(), !way.equals("no"), "it goes on: " + way);
                    } finally { Screen.onEdt(() -> { d.dispose(); return null; }); }
                }
                Files.delete(old);
                Files.delete(dir);
            } catch (java.io.IOException e) { throw new RuntimeException(e); }
        });
    }
}
