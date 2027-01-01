package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.AbstractButton;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JRadioButton;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** What is there already is not replaced without asking: a project by a new one, or a file by one that is saved. */
public final class AskBeforeReplacingTest {

    private static <T> List<T> all(Component c, Class<T> type) {
        List<T> out = new ArrayList<>();
        if (type.isInstance(c)) out.add(type.cast(c));
        if (c instanceof Container k) for (Component x : k.getComponents()) out.addAll(all(x, type));
        return out;
    }

    private static AbstractButton button(Component in, String text) {
        for (AbstractButton b : all(in, AbstractButton.class)) if (text.equals(b.getText())) return b;
        return null;
    }

    private static Object part(Object of, String name) throws ReflectiveOperationException {
        Field f = of.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(of);
    }

    /** Do this on the event thread, pressing {@code answers} one after another in the dialogs that open meanwhile. How many were pressed. */
    private static int answering(Runnable what, String... answers) throws Exception {
        int[] pressed = { 0 };
        long end = System.currentTimeMillis() + 20_000;
        SwingUtilities.invokeAndWait(() -> {
            Timer t = new Timer(50, null);
            t.setCoalesce(false);   // a press that opens the next dialog holds this until that one closes: it has to go on meanwhile
            t.addActionListener(e -> {
                Window[] open = Window.getWindows();
                for (int i = open.length - 1; i >= 0; i--) {
                    if (!(open[i] instanceof JDialog d) || !d.isShowing() || !d.isModal()) continue;
                    AbstractButton b = pressed[0] < answers.length ? button(d.getContentPane(), answers[pressed[0]]) : null;
                    if (b != null) { pressed[0]++; b.doClick(0); return; }
                    if (System.currentTimeMillis() > end) d.dispose();   // not the one expected: the test fails, and does not hang
                }
            });
            t.start();
            try { what.run(); } finally { t.stop(); }
        });
        return pressed[0];
    }

    public void run() {
        Harness.suite("asking before a file is replaced");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;
        String yes = UIManager.getString("OptionPane.yesButtonText"), no = UIManager.getString("OptionPane.noButtonText");

        Harness.test("a new project in the file of another asks first, and one in a new file does not", () -> {
            try {
                Path dir = Files.createTempDirectory("ot-replace").toRealPath(), old = Files.writeString(dir.resolve("client.osertsuite"), "a month of work");
                for (String answer : new String[]{ no, yes, null }) {
                    ProjectStartupDialog[] d = new ProjectStartupDialog[1];
                    int asked = answering(() -> {
                        try {
                            d[0] = new ProjectStartupDialog(null, "OSERT Suite");
                            ((JRadioButton) part(d[0], "newOnDisk")).doClick(0);
                            ((JTextField) part(d[0], "newFile")).setText((answer == null ? dir.resolve("new.osertsuite") : old).toString());
                            button(d[0].getContentPane(), "Next").doClick(0);
                        } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
                    }, answer == null ? new String[0] : new String[]{ answer });
                    Expect.equal(asked, answer == null ? 0 : 1, "times asked");
                    Expect.equal(d[0].proceeded(), answer != no, "it goes on after " + answer);
                    SwingUtilities.invokeAndWait(d[0]::dispose);
                }
                Files.delete(old);
                Files.delete(dir);
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a folder is no file for a new project, and the file keeps step with a name that is changed", () -> {
            try {
                Path dir = Files.createTempDirectory("ot-replace").toRealPath();
                ProjectStartupDialog[] d = new ProjectStartupDialog[1];
                int told = answering(() -> {
                    try {
                        d[0] = new ProjectStartupDialog(null, "OSERT Suite");
                        ((JRadioButton) part(d[0], "newOnDisk")).doClick(0);
                        ((JTextField) part(d[0], "newFile")).setText(dir.toString());
                        button(d[0].getContentPane(), "Next").doClick(0);
                    } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
                }, UIManager.getString("OptionPane.okButtonText"));
                Expect.equal(told, 1, "it says so");
                Expect.isFalse(d[0].proceeded(), "and stays");
                JTextField name = (JTextField) part(d[0], "newName"), file = (JTextField) part(d[0], "newFile");
                SwingUtilities.invokeAndWait(() -> file.setText(dir.resolve("client-2.osertsuite").toString()));
                SwingUtilities.invokeAndWait(() -> { });
                Expect.equal(name.getText(), "client-2.osertsuite", "the name follows the file");
                SwingUtilities.invokeAndWait(() -> { name.select(6, 8); name.replaceSelection("-3"); });   // as typing over what is selected does
                SwingUtilities.invokeAndWait(() -> { });
                Expect.equal(file.getText(), dir.resolve("client-3.osertsuite").toString(), "and the file follows the name");
                Expect.equal(name.getText(), "client-3.osertsuite", "which stays as it was typed");
                SwingUtilities.invokeAndWait(d[0]::dispose);
                Files.delete(dir);
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a file whose name begins with the sign for home can be chosen", () -> {
            try {
                Path dir = Files.createTempDirectory("ot-replace").toRealPath(), odd = Files.writeString(dir.resolve("~notes.txt"), "x");
                FileChooser[] fc = new FileChooser[1];
                int[] said = new int[1];
                answering(() -> {
                    fc[0] = new FileChooser(dir.toFile());
                    fc[0].setSelectedFile(odd.toFile());
                    said[0] = fc[0].showOpenDialog(null);
                }, "Open");
                Expect.equal(said[0] + " " + fc[0].getSelectedFile(), JFileChooser.APPROVE_OPTION + " " + odd, "the answer");
                Files.delete(odd);
                Files.delete(dir);
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("saving over a file asks first, unless the caller asks by itself", () -> {
            try {
                Path dir = Files.createTempDirectory("ot-replace").toRealPath(), old = Files.writeString(dir.resolve("report.html"), "old");
                for (boolean asks : new boolean[]{ true, false }) {
                    FileChooser[] fc = new FileChooser[1];
                    int[] said = new int[1];
                    int pressed = answering(() -> {
                        fc[0] = new FileChooser(dir.toFile());
                        fc[0].setSelectedFile(old.toFile());
                        fc[0].setAsksToReplace(asks);
                        said[0] = fc[0].showSaveDialog(null);
                    }, asks ? new String[]{ "Save", no, "Save", yes } : new String[]{ "Save" });
                    Expect.equal(pressed, asks ? 4 : 1, "No leaves it open to choose again, Yes saves");
                    Expect.equal(said[0] + " " + fc[0].getSelectedFile(), JFileChooser.APPROVE_OPTION + " " + old, "the answer");
                }
                Files.delete(old);
                Files.delete(dir);
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }
}
