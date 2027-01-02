package osertsuite.ui;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;

import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.UIManager;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.Container;
import java.awt.Rectangle;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

/** The suite's file picker: what it lists, how a file is found in it and named, and what it asks before one is replaced. */
public final class FileChooserTest {

    private static final String OK = UIManager.getString("OptionPane.okButtonText"), YES = UIManager.getString("OptionPane.yesButtonText"),
            NO = UIManager.getString("OptionPane.noButtonText");
    private static final int NARROW = 0, NAME = 1;   // the two boxes, in the order they stand

    private interface Visit { void to(Path folder) throws Exception; }

    /** A folder with two folders and a few files in it, which is also the home folder while this lasts. */
    private static void in(Visit visit) {
        String home = System.getProperty("user.home");
        try {
            Path dir = Files.createTempDirectory("ot-picker").toRealPath();
            try {
                System.setProperty("user.home", dir.toString());
                Files.createDirectories(dir.resolve("reports"));
                Files.createDirectories(dir.resolve("Archive"));
                Files.writeString(dir.resolve("reports").resolve("old.html"), "old");
                Files.writeString(dir.resolve("big.txt"), "x".repeat(3000));
                Files.writeString(dir.resolve("small.txt"), "x");
                Files.writeString(dir.resolve("page.html"), "xx");
                Files.writeString(dir.resolve("~notes.txt"), "mine");
                visit.to(dir);
            } finally {
                System.setProperty("user.home", home);
                try (var all = Files.walk(dir)) { all.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
            }
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** Show a picker, do this in it, and give back what it answered: the files, or nothing when it was left without an answer. */
    private static List<String> answer(FileChooser fc, ToIntFunction<FileChooser> show, Consumer<Container> work) {
        int[] said = { -99 };
        Screen.inDialog("the picker", (Runnable) () -> said[0] = show.applyAsInt(fc), work);
        if (said[0] != JFileChooser.APPROVE_OPTION) return List.of();
        List<String> out = new ArrayList<>();
        for (File f : fc.isMultiSelectionEnabled() ? fc.getSelectedFiles() : new File[]{ fc.getSelectedFile() }) out.add(f.getPath());
        return out;
    }

    private static List<String> open(FileChooser fc, Consumer<Container> work) { return answer(fc, c -> c.showOpenDialog(null), work); }
    private static List<String> save(FileChooser fc, Consumer<Container> work) { return answer(fc, c -> c.showSaveDialog(null), work); }

    private static FileChooser at(Path folder) { return Screen.onEdt(() -> new FileChooser(folder.toFile())); }

    private static List<String> names(Container picker) {
        return Screen.onEdt(() -> {
            JTable t = Screen.first(picker, JTable.class);
            List<String> out = new ArrayList<>();
            for (int r = 0; r < t.getRowCount(); r++) out.add(((File) t.getValueAt(r, 0)).getName());
            return out;
        });
    }

    private static void type(Container picker, int box, String text) {
        Screen.onEdt(() -> { Screen.all(picker, JTextField.class).get(box).setText(text); return null; });
    }

    private static void select(Container picker, String... names) {
        Screen.onEdt(() -> {
            JTable t = Screen.first(picker, JTable.class);
            t.clearSelection();
            for (String n : names) { int r = names(picker).indexOf(n); t.addRowSelectionInterval(r, r); }
            return null;
        });
    }

    private static void doubleClick(Container picker, String name) {
        Screen.onEdt(() -> {
            JTable t = Screen.first(picker, JTable.class);
            Rectangle r = t.getCellRect(names(picker).indexOf(name), 0, true);
            for (int i = 0; i < 2; i++) Screen.mouse(t, (int) r.getCenterX(), (int) r.getCenterY(), false);
            return null;
        });
    }

    private static void leave(Container picker) { Screen.press(picker, "Cancel"); }

    public void run() {
        Harness.suite("file picker");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("folders come first, and the list is narrowed, filtered and sorted", () -> in(dir -> {
            FileChooser fc = at(dir);
            fc.addChoosableFileFilter(new FileNameExtensionFilter("Text", "txt"));
            fc.setFileFilter(fc.getAcceptAllFileFilter());
            Expect.equal(open(fc, picker -> {
                Expect.equal(names(picker), List.of("Archive", "reports", "big.txt", "page.html", "small.txt", "~notes.txt"), "by name, in either case");
                type(picker, NARROW, " PAGE");
                Expect.equal(names(picker), List.of("page.html"), "what has this in its name");
                type(picker, NARROW, "no such");
                Expect.isTrue(Screen.text(picker).contains("Nothing here matches \"no such\""), "and it says when nothing has");
                type(picker, NARROW, "");
                javax.swing.JComboBox<?> kinds = Screen.first(picker, javax.swing.JComboBox.class);
                Screen.onEdt(() -> { kinds.setSelectedItem("Text"); return null; });
                Expect.equal(names(picker), List.of("Archive", "reports", "big.txt", "small.txt", "~notes.txt"), "of one kind");
                JTable t = Screen.first(picker, JTable.class);
                for (String[] want : new String[][]{ {"small.txt", "~notes.txt", "big.txt"}, {"big.txt", "~notes.txt", "small.txt"} }) {
                    Screen.onEdt(() -> {
                        Rectangle r = t.getTableHeader().getHeaderRect(1);
                        Screen.mouse(t.getTableHeader(), (int) r.getCenterX(), (int) r.getCenterY(), false);
                        return null;
                    });
                    Expect.equal(names(picker), List.of("Archive", "reports", want[0], want[1], want[2]), "by size, and the other way round");
                }
                leave(picker);
            }), List.of(), "left without an answer");
        }));

        Harness.test("a folder is gone into and come back out of, and a file is taken with two presses", () -> in(dir ->
                Expect.equal(open(at(dir), picker -> {
                    doubleClick(picker, "reports");
                    Screen.await("the folder", () -> names(picker).equals(List.of("old.html")));
                    Screen.press(picker, dir.getFileName().toString());   // the step of the path before it
                    Expect.equal(names(picker).size(), 6, "back where it was");
                    doubleClick(picker, "reports");
                    Screen.await("the folder again", () -> names(picker).equals(List.of("old.html")));
                    doubleClick(picker, "old.html");
                }), List.of(dir.resolve("reports").resolve("old.html").toString()), "the file")));

        Harness.test("a file is named in the box: here, by its whole path, from home, or by a name that begins like home", () -> in(dir -> {
            String old = dir.resolve("reports").resolve("old.html").toString();
            for (String[] c : new String[][]{ {"big.txt", dir.resolve("big.txt").toString()}, {old, old}, {"~" + File.separator + "reports" + File.separator + "old.html", old},
                    {"~/reports/old.html", old}, {"~notes.txt", dir.resolve("~notes.txt").toString()} }) {
                Expect.equal(open(at(dir), picker -> {
                    type(picker, NAME, c[0]);
                    Screen.press(picker, "Open");
                }), List.of(c[1]), "\"" + c[0] + "\"");
            }
            Expect.equal(open(at(dir), picker -> {
                type(picker, NAME, "missing.txt");
                Screen.inDialog(picker, "Open", refusal -> {
                    Expect.isTrue(Screen.text(refusal).contains("There is no file of that name here"), "a file that is not there");
                    Screen.press(refusal, OK);
                });
                type(picker, NAME, "reports");
                Screen.press(picker, "Open");
                Expect.equal(names(picker), List.of("old.html"), "a folder that is named is gone into");
                leave(picker);
            }), List.of(), "no answer");
        }));

        Harness.test("saving over a file is asked about first, and a new name is not", () -> in(dir -> {
            Expect.equal(save(at(dir), picker -> {
                select(picker, "page.html");
                Screen.inDialog(picker, "Save", ask -> {
                    Expect.isTrue(Screen.text(ask).contains("already exists"), "it asks: " + Screen.text(ask));
                    Screen.press(ask, NO);
                });
                type(picker, NAME, "new.html");   // still open, to choose another
                Screen.press(picker, "Save");
            }), List.of(dir.resolve("new.html").toString()), "the new name, without a question");
            Expect.equal(save(at(dir), picker -> {
                select(picker, "page.html");
                Screen.inDialog(picker, "Save", ask -> Screen.press(ask, YES));
            }), List.of(dir.resolve("page.html").toString()), "the old one, once it is agreed to");
            Expect.equal(save(at(dir), picker -> {
                type(picker, NAME, "nowhere" + File.separator + "new.html");
                Screen.inDialog(picker, "Save", refusal -> Screen.press(refusal, OK));
                leave(picker);
            }), List.of(), "a folder that is not there is not saved in");
        }));

        Harness.test("several files are taken where several may be, and a folder where a folder is asked for", () -> in(dir -> {
            FileChooser many = at(dir);
            many.setMultiSelectionEnabled(true);
            Expect.equal(open(many, picker -> { select(picker, "big.txt", "small.txt"); Screen.press(picker, "Open"); }),
                    List.of(dir.resolve("big.txt").toString(), dir.resolve("small.txt").toString()), "both files");
            FileChooser folder = at(dir);
            folder.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            Expect.equal(open(folder, picker -> {
                Expect.equal(names(picker), List.of("Archive", "reports"), "folders alone are listed");
                Screen.inDialog("New folder", (Runnable) () -> ((JButton) Screen.tipped(picker, "New folder")).doClick(0), form -> {
                    Screen.onEdt(() -> { Screen.first(form, JTextField.class).setText(" fresh "); return null; });
                    Screen.press(form, OK);
                });
                Expect.isTrue(Files.isDirectory(dir.resolve("fresh")), "a folder is made here");
                Screen.press(picker, "Select folder");
            }), List.of(dir.resolve("fresh").toString()), "and is the one selected");
        }));

        Harness.test("files kept out of sight are shown when asked for, and the window has the product's name", () -> in(dir -> {
            if (osertsuite.core.Os.WINDOWS) return;   // a name does not hide a file there
            Files.writeString(dir.resolve(".secret"), "s");
            open(at(dir), picker -> {
                Expect.isFalse(names(picker).contains(".secret"), "out of sight");
                Screen.press(picker, "Show hidden files");
                Expect.isTrue(names(picker).contains(".secret"), "in sight");
                String plain = Screen.text(picker).replaceAll("<[^>]+>", "");
                Expect.isTrue(plain.contains("OSERT Suite") && !plain.contains("Open Suite"), "the name over the places");
                leave(picker);
            });
        }));
    }
}
