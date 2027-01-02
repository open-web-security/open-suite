package osertsuite.extensions;

import osertsuite.script.ScriptKind;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;

import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.UIManager;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Consumer;

/** The script library worked as a person does: nothing that was written, in a file or still in the editor, is lost without a question. */
public final class ScriptLibraryTest {

    private static final String YES = UIManager.getString("OptionPane.yesButtonText"), NO = UIManager.getString("OptionPane.noButtonText"),
            OK = UIManager.getString("OptionPane.okButtonText");

    private interface Visit { void to(ScriptLibraryPanel panel, Path scripts) throws Exception; }

    /** A library of two custom actions, alpha and beta, for every kind or for one, in a window and in a home of its own. */
    private static void library(ScriptKind only, Visit visit) {
        String home = System.getProperty("user.home");
        try {
            Path dir = Files.createTempDirectory("ot-scripts").toRealPath();
            System.setProperty("user.home", dir.toString());
            Path actions = Files.createDirectories(ScriptKind.CUSTOM_ACTION.dir(ScriptKind.root()));
            write(actions.resolve("alpha.java"), "// alpha", 2_000);
            write(actions.resolve("beta.java"), "// beta", 1_000);
            ScriptLibraryPanel panel = Screen.onEdt(() -> new ScriptLibraryPanel(only, "t", "b", "e", "x", null));
            JFrame window = Screen.onEdt(() -> {
                JFrame w = new JFrame();
                w.setContentPane(panel);
                w.setSize(1200, 700);
                w.setVisible(true);
                return w;
            });
            try { visit.to(panel, actions); }
            finally {
                Screen.onEdt(() -> { window.dispose(); return null; });
                System.setProperty("user.home", home);
                try (var all = Files.walk(dir)) { all.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
            }
        } catch (Exception e) { throw new RuntimeException(e); }
        finally { System.setProperty("user.home", home); }
    }

    private static void write(Path file, String text, long time) throws java.io.IOException {
        Files.writeString(file, text);
        Files.setLastModifiedTime(file, FileTime.fromMillis(time));
    }

    /** Every script in a folder with its text, by name. */
    private static String files(Path folder) {
        try (var all = Files.list(folder)) {
            TreeMap<String, String> out = new TreeMap<>();
            for (Path p : all.toList()) out.put(p.getFileName().toString().replace(".java", ""), Files.readString(p));
            return out.toString();
        } catch (java.io.IOException e) { throw new RuntimeException(e); }
    }

    private static List<String> listed(ScriptLibraryPanel p) {
        return Screen.onEdt(() -> {
            JTable t = p.table();
            List<String> out = new java.util.ArrayList<>();
            for (int r = 0; r < t.getRowCount(); r++) out.add((String) t.getValueAt(r, 0));
            return out;
        });
    }

    private static void pick(ScriptLibraryPanel p, String name) { int row = listed(p).indexOf(name); p.table().setRowSelectionInterval(row, row); }
    private static void choose(ScriptLibraryPanel p, String name) { Screen.onEdt(() -> { pick(p, name); return null; }); }
    private static void chooseAsked(ScriptLibraryPanel p, String name, String answer) { Screen.inDialog("choosing " + name, (Runnable) () -> pick(p, name), ask -> Screen.press(ask, answer)); }
    private static void type(ScriptLibraryPanel p, String text) { Screen.onEdt(() -> { p.editor().setText(text); return null; }); }
    private static String editor(ScriptLibraryPanel p) { return Screen.onEdt(() -> p.editor().isShowing() ? p.editor().getText() : "(closed)"); }
    private static String chosen(ScriptLibraryPanel p) { return Screen.onEdt(() -> p.table().getSelectedRow() < 0 ? null : (String) p.table().getValueAt(p.table().getSelectedRow(), 0)); }

    /** The box with the name of the script in the editor. */
    private static JTextField name(ScriptLibraryPanel p) { return Screen.onEdt(() -> { List<JTextField> all = Screen.all(p, JTextField.class); return all.get(all.size() - 1); }); }
    private static void rename(ScriptLibraryPanel p, String name) { JTextField box = name(p); Screen.onEdt(() -> { box.setText(name); return null; }); }
    private static void tool(ScriptLibraryPanel p, String tip) { Screen.onEdt(() -> { press(p, tip); return null; }); }
    private static void press(ScriptLibraryPanel p, String tip) {
        for (javax.swing.JButton b : Screen.all(p, javax.swing.JButton.class)) if (tip.equals(b.getToolTipText()) || tip.equals(b.getText())) { b.doClick(0); return; }
        throw new AssertionError("no " + tip);
    }
    private static void asked(ScriptLibraryPanel p, String button, Consumer<Container> work) { Screen.inDialog(button, (Runnable) () -> press(p, button), work); }

    public void run() {
        Harness.suite("script library");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("a script is not saved over another without asking, under a new name or for the first time", () -> library(ScriptKind.CUSTOM_ACTION, (p, dir) -> {
            tool(p, "New");
            type(p, "// first");
            tool(p, "Save");
            Expect.equal(files(dir), "{Untitled=// first, alpha=// alpha, beta=// beta}", "a new one");
            tool(p, "New");
            type(p, "// second");
            asked(p, "Save", ask -> { Expect.isTrue(Screen.text(ask).contains("Untitled.java"), "it names the one that is there"); Screen.press(ask, NO); });
            Expect.equal(files(dir), "{Untitled=// first, alpha=// alpha, beta=// beta}", "the first is as it was");
            Expect.equal(editor(p), "// second", "and the second is still in the editor");
            rename(p, "gamma");
            tool(p, "Save");
            choose(p, "beta");
            rename(p, "alpha");
            asked(p, "Save", ask -> Screen.press(ask, NO));
            Expect.equal(files(dir), "{Untitled=// first, alpha=// alpha, beta=// beta, gamma=// second}", "renamed onto another");
            asked(p, "Save", ask -> Screen.press(ask, YES));
            Expect.equal(files(dir), "{Untitled=// first, alpha=// beta, gamma=// second}", "once that is agreed to");
        }));

        Harness.test("a script is renamed, in its case alone too", () -> library(ScriptKind.CUSTOM_ACTION, (p, dir) -> {
            choose(p, "alpha");
            rename(p, "Alpha");
            type(p, "// changed");
            tool(p, "Save");
            Expect.equal(files(dir), "{Alpha=// changed, beta=// beta}", "the file");
            Expect.equal(chosen(p) + " " + editor(p), "Alpha // changed", "and it is the one that is open");
        }));

        Harness.test("leaving a script that was changed asks: saved, given up, or stayed with", () -> library(ScriptKind.CUSTOM_ACTION, (p, dir) -> {
            choose(p, "alpha");
            choose(p, "beta");
            Expect.equal(editor(p), "// beta", "nothing changed, nothing asked");
            type(p, "// beta, better");
            chooseAsked(p, "alpha", "Cancel");
            Expect.equal(chosen(p) + " " + editor(p), "beta // beta, better", "stayed");
            chooseAsked(p, "alpha", "Discard");
            Expect.equal(chosen(p) + " " + editor(p), "alpha // alpha", "given up");
            type(p, "// alpha, better");
            chooseAsked(p, "beta", "Save");
            Expect.equal(chosen(p) + " " + editor(p), "beta // beta", "saved, and on to the other");
            Expect.equal(files(dir), "{alpha=// alpha, better, beta=// beta}", "what is in the files");
            type(p, "// more");
            asked(p, "New", ask -> Screen.press(ask, "Cancel"));
            Expect.equal(editor(p), "// more", "New asks too");
            tool(p, "Edit");
            Expect.equal(editor(p), "// more", "Edit on the script that is open leaves it as it is");
            tool(p, "Cancel");
            Expect.equal(editor(p), "// beta", "Cancel under the editor gives up the changes");
        }));

        Harness.test("searching the list leaves the editor alone", () -> library(ScriptKind.CUSTOM_ACTION, (p, dir) -> {
            choose(p, "alpha");
            type(p, "// half written");
            JTextField search = Screen.onEdt(() -> Screen.all(p, JTextField.class).get(0));
            for (String q : new String[]{"b", "be", ""}) Screen.onEdt(() -> { search.setText(q); return null; });
            Expect.equal(chosen(p) + " " + editor(p), "alpha // half written", "after looking for another");
            Screen.onEdt(() -> { search.setText("BET"); return null; });
            Expect.equal(listed(p), List.of("beta"), "what was found");
            Expect.equal(editor(p), "// half written", "still there");
            chooseAsked(p, "beta", "Discard");
            Expect.equal(editor(p), "// beta", "the one that was found");
        }));

        Harness.test("a script is duplicated as often as is asked, exported, and deleted once that is agreed to", () -> library(ScriptKind.CUSTOM_ACTION, (p, dir) -> {
            choose(p, "alpha");
            tool(p, "Duplicate");
            Expect.equal(chosen(p), "alpha copy", "the copy is open");
            choose(p, "alpha");
            tool(p, "Duplicate");
            Expect.equal(files(dir), "{alpha=// alpha, alpha copy=// alpha, alpha copy 2=// alpha, beta=// beta}", "a second copy");
            Path out = dir.resolveSibling("out.txt");
            asked(p, "Export", picker -> { Screen.onEdt(() -> { Screen.all(picker, JTextField.class).get(1).setText(out.toString()); return null; }); Screen.press(picker, "Save"); });
            Expect.equal(Files.readString(out), "// alpha", "exported");
            asked(p, "Delete", ask -> Screen.press(ask, UIManager.getString("OptionPane.cancelButtonText")));
            asked(p, "Delete", ask -> Screen.press(ask, OK));
            Expect.equal(files(dir), "{alpha=// alpha, alpha copy=// alpha, beta=// beta}", "deleted");
            Expect.equal(editor(p), "(closed)", "and the editor with it");
        }));

        Harness.test("an imported script asks before it replaces one, and goes where its function says", () -> library(null, (p, dir) -> {
            Path from = Files.createDirectories(dir.resolveSibling("elsewhere")).resolve("alpha.java");
            Files.writeString(from, "// another alpha");
            for (String answer : new String[]{NO, YES}) {
                asked(p, "Import", picker -> {
                    Screen.onEdt(() -> { Screen.all(picker, JTextField.class).get(1).setText(from.toString()); return null; });
                    Screen.press(picker, "Open");
                    Container kind = Screen.dialogSaying("Function of the imported script");
                    Screen.onEdt(() -> { Screen.first(kind, JComboBox.class).setSelectedItem(ScriptKind.CUSTOM_ACTION.label); return null; });
                    Screen.press(kind, OK);
                    Screen.press(Screen.dialogSaying("already exists"), answer);
                });
                Expect.equal(files(dir), answer.equals(NO) ? "{alpha=// alpha, beta=// beta}" : "{alpha=// another alpha, beta=// beta}", "answered " + answer);
            }
            Expect.equal(chosen(p) + " " + editor(p), "alpha // another alpha", "it is open");
        }));

        Harness.test("a script that was written elsewhere is read again, and while it is being changed here Save asks", () -> library(ScriptKind.CUSTOM_ACTION, (p, dir) -> {
            choose(p, "alpha");
            write(dir.resolve("alpha.java"), "// from another tab", 9_000);
            Screen.onEdt(() -> { p.reload(""); return null; });
            Expect.equal(editor(p), "// from another tab", "when the list is read again");
            write(dir.resolve("alpha.java"), "// and another", 9_000);
            Screen.onEdt(() -> { p.reveal("alpha"); return null; });
            Expect.equal(editor(p), "// and another", "when it is gone to, also with the time it had");
            write(dir.resolve("alpha.java"), "// a third", 12_000);
            tool(p, "Edit");
            Expect.equal(editor(p), "// a third", "and with Edit");
            type(p, "// being changed");
            write(dir.resolve("alpha.java"), "// outside again", 19_000);
            Screen.onEdt(() -> { p.reload(""); return null; });
            Expect.equal(editor(p), "// being changed", "not taken away");
            asked(p, "Save", ask -> Screen.press(ask, NO));
            Expect.equal(files(dir), "{alpha=// outside again, beta=// beta}", "nor is the other's work");
            asked(p, "Save", ask -> Screen.press(ask, YES));
            tool(p, "Save");
            Expect.equal(files(dir), "{alpha=// being changed, beta=// beta}", "asked once");
        }));

        Harness.test("a script that is not UTF-8 is shown, and one that cannot be read is not shown as empty", () -> library(ScriptKind.CUSTOM_ACTION, (p, dir) -> {
            Files.write(dir.resolve("alpha.java"), "// caf\u00e9".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
            choose(p, "alpha");
            Expect.equal(editor(p), "// caf\u00e9", "its text");
            tool(p, "Save");
            Expect.equal(files(dir), "{alpha=// caf\u00e9, beta=// beta}", "kept when it is saved");
            Files.delete(dir.resolve("beta.java"));
            Files.createDirectory(dir.resolve("beta.java"));   // there, and not to be read
            Screen.inDialog("choosing beta", (Runnable) () -> pick(p, "beta"), said -> { Expect.isTrue(Screen.text(said).contains("Could not read"), "it says so"); Screen.press(said, OK); });
            Expect.equal(editor(p), "(closed)", "no empty editor to save over it");
        }));

        Harness.test("a script keeps the file it has while its name is not changed, and is duplicated under the one it was just given", () -> library(ScriptKind.CUSTOM_ACTION, (p, dir) -> {
            Files.move(dir.resolve("alpha.java"), dir.resolve("alpha (1).java"));
            Screen.onEdt(() -> { p.reload(""); return null; });
            choose(p, "alpha (1)");
            type(p, "// changed");
            tool(p, "Save");
            Expect.equal(files(dir), "{alpha (1)=// changed, beta=// beta}", "a name this screen would not give");
            rename(p, "gamma");
            asked(p, "Duplicate", ask -> Screen.press(ask, "Save"));
            Expect.equal(files(dir), "{beta=// beta, gamma=// changed, gamma copy=// changed}", "renamed, and then copied");
            Expect.equal(chosen(p), "gamma copy", "the copy is open");
        }));

        Harness.test("a script and a link to it are not made one", () -> library(ScriptKind.CUSTOM_ACTION, (p, dir) -> {
            try { Files.createSymbolicLink(dir.resolve("link.java"), dir.resolve("alpha.java")); }
            catch (java.io.IOException | UnsupportedOperationException e) { return; }   // not allowed here
            Screen.onEdt(() -> { p.reload(""); return null; });
            choose(p, "alpha");
            rename(p, "link");
            asked(p, "Save", said -> { Expect.isTrue(Screen.text(said).contains("Could not save"), "it says so"); Screen.press(said, OK); });
            Expect.equal(files(dir), "{alpha=// alpha, beta=// beta, link=// alpha}", "nothing is lost");
        }));
    }
}
