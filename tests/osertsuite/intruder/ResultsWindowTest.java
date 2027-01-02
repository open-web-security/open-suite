package osertsuite.intruder;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.SuiteContext;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;
import osertsuite.testkit.Screen;

import javax.swing.JCheckBox;
import javax.swing.JMenu;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.UIManager;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.event.WindowEvent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** An attack's window: what it shows and hides, what it saves, what becomes of the notes made in it, and what closing it does. */
public final class ResultsWindowTest {

    private static final String OK = UIManager.getString("OptionPane.okButtonText");

    private static HttpMessage msg(String s) { return new HttpMessage(s.getBytes(StandardCharsets.ISO_8859_1)); }

    private static ResultsWindow.Result result(int n, int status) {
        return new ResultsWindow.Result(n, "word" + n, new HttpService("shop.test", 80, false), msg("GET /" + n + " HTTP/1.1\r\n\r\n"),
                msg("HTTP/1.1 " + status + " X\r\nSet-Cookie: n=" + n + "; Path=/\r\n\r\nbody " + n), status, 6, 5, null, new Object[0]);
    }

    private interface Visit { void to(SuiteContext ctx, Path folder) throws Exception; }

    private static void in(Visit visit) {
        try {
            Path dir = Files.createTempDirectory("ot-attack").toRealPath();
            SuiteContext ctx = new SuiteContext();
            try { visit.to(ctx, dir); }
            finally {
                for (String k : new String[]{IntruderSettingsPanel.CLOSE_RUNNING, IntruderSettingsPanel.CLOSE_FINISHED}) ctx.settings().set(k, "ask");
                Screen.onEdt(() -> { for (java.awt.Frame f : java.awt.Frame.getFrames()) if (f instanceof ResultsWindow) f.dispose(); ResultsWindow.live().clear(); return null; });
                try (var all = Files.walk(dir)) { all.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
            }
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** The window of an attack with three results, answered 200, 302 and 404, that is still running. */
    private static ResultsWindow running(SuiteContext ctx) {
        ResultsWindow w = Screen.onEdt(() -> new ResultsWindow(ctx, 1, ResponseGrep.none(), new HttpService("shop.test", 80, false)));
        w.setTotal(4);
        w.addResult(result(1, 200));
        w.addResult(result(2, 302));
        w.addResult(result(3, 404));
        Screen.onEdt(() -> { w.setVisible(true); return null; });
        return w;
    }

    private static JTable table(ResultsWindow w) { return Screen.onEdt(() -> Screen.first(w.getContentPane(), JTable.class)); }

    /** The requests whose rows are shown, in order. */
    private static List<Object> shown(ResultsWindow w) {
        return Screen.onEdt(() -> {
            JTable t = table(w);
            List<Object> out = new ArrayList<>();
            for (int r = 0; r < t.getRowCount(); r++) out.add(t.getModel().getValueAt(t.convertRowIndexToModel(r), 0));
            return out;
        });
    }

    /** Open the menu of a row. What is chosen from it is chosen in the same go: a menu closes when its window loses the focus. */
    private static void rowMenu(ResultsWindow w, int request) {
        int row = shown(w).indexOf(request);
        Rectangle r = Screen.onEdt(() -> table(w).getCellRect(row, 0, true));
        Screen.mouse(table(w), r.x + 2, r.y + 2, true);
    }

    private static void comment(ResultsWindow w, int request, String words) {
        Screen.inDialog("Add comment", (Runnable) () -> { rowMenu(w, request); Screen.choose("Add comment"); }, ask -> {
            Screen.onEdt(() -> { Screen.first(ask, JTextField.class).setText(words); return null; });
            Screen.press(ask, OK);
        });
    }

    private static void highlight(ResultsWindow w, int request, String colour) {
        Screen.onEdt(() -> {
            rowMenu(w, request);
            JMenu colours = (JMenu) Screen.button(Screen.menu(), "Highlight");
            javax.swing.MenuSelectionManager.defaultManager().clearSelectedPath();
            Screen.button(colours.getPopupMenu(), colour).doClick(0);
            return null;
        });
    }

    /** The comments and highlights the window shows, by request. */
    private static String notes(ResultsWindow w) {
        return Screen.onEdt(() -> {
            StringBuilder sb = new StringBuilder();
            JTable t = table(w);
            for (Object n : new java.util.TreeSet<>(shown(w))) {
                int row = shown(w).indexOf(n), model = t.convertRowIndexToModel(row);
                t.clearSelection();
                java.awt.Color c = t.prepareRenderer(t.getCellRenderer(row, 0), row, 0).getBackground();
                String colour = "";
                for (String[] h : osertsuite.ui.Theme.HIGHLIGHTS) if (!h[0].isEmpty() && java.awt.Color.decode(h[0]).equals(c)) colour = h[1];
                sb.append(n).append('=').append(t.getModel().getValueAt(model, 10)).append('/').append(colour).append(' ');
            }
            return sb.toString().trim();
        });
    }

    private static void save(ResultsWindow w, String what, Path file) {
        Screen.inDialog("Save > " + what, (Runnable) () -> { Screen.press(w.getContentPane(), "Save"); Screen.choose(what); }, picker -> {
            Screen.onEdt(() -> { Screen.all(picker, JTextField.class).get(1).setText(file.toString()); return null; });
            Screen.press(picker, "Save");
        });
    }

    private static ResultsWindow open(SuiteContext ctx, Path file) {
        List<java.awt.Frame> before = List.of(java.awt.Frame.getFrames());
        Screen.inDialog("Open saved attack", (Runnable) () -> ResultsWindow.openSaved(ctx, null), picker -> {
            Screen.onEdt(() -> { Screen.all(picker, JTextField.class).get(1).setText(file.toString()); return null; });
            Screen.press(picker, "Open");
        });
        Screen.onEdt(() -> null);   // its rows are put in after it is shown
        for (java.awt.Frame f : java.awt.Frame.getFrames()) if (f instanceof ResultsWindow w && f.isShowing() && !before.contains(f)) return w;
        throw new AssertionError("the saved attack was not opened");
    }

    private static void close(ResultsWindow w) { Screen.onEdt(() -> { w.dispatchEvent(new WindowEvent(w, WindowEvent.WINDOW_CLOSING)); return null; }); }

    private static void close(ResultsWindow w, Consumer<Container> answer) {
        Screen.inDialog("closing", (Runnable) () -> w.dispatchEvent(new WindowEvent(w, WindowEvent.WINDOW_CLOSING)), answer);
    }

    /** Close a window whose file cannot be written: it says so, and then asks. */
    private static void unwritable(ResultsWindow w, String answer) {
        close(w, failure -> {
            Screen.press(failure, OK);
            Screen.await("the question", () -> java.util.Arrays.stream(java.awt.Window.getWindows()).anyMatch(d -> d.isShowing() && d instanceof osertsuite.ui.NoticeDialog));
            for (java.awt.Window d : java.awt.Window.getWindows())
                if (d.isShowing() && d instanceof osertsuite.ui.NoticeDialog n) Screen.press(n.getContentPane(), answer);
        });
    }

    private static List<Path> in(Path folder) throws java.io.IOException {
        if (!Files.isDirectory(folder)) return List.of();
        try (var all = Files.list(folder)) { return all.sorted().toList(); }
    }

    public void run() {
        Harness.suite("intruder results window");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;

        Harness.test("comments and highlights are kept with a saved attack, and come back with it", () -> in((ctx, dir) -> {
            ResultsWindow w = running(ctx);
            comment(w, 2, "goes to the \u00e4dmin page");
            highlight(w, 2, "Red");
            highlight(w, 3, "Blue");
            String made = "1=/ 2=goes to the \u00e4dmin page/red 3=/blue";
            Expect.equal(notes(w), made, "as they are made");
            w.finished();
            save(w, "Project File", dir.resolve("mine"));
            Path file = dir.resolve("mine.otattack");
            Expect.isTrue(Files.exists(file), "the file gets its ending");
            Expect.equal(notes(open(ctx, file)), made, "opened again");
        }));

        Harness.test("an attack without notes is saved as it always was, and one whose notes are damaged still opens", () -> in((ctx, dir) -> {
            ResultsWindow w = running(ctx);
            w.finished();
            save(w, "Project File", dir.resolve("plain.otattack"));
            byte[] saved = Files.readAllBytes(dir.resolve("plain.otattack"));
            var plain = new java.io.ByteArrayOutputStream();
            AttackFile.write(plain, w.getTitle(), List.of(), new Class<?>[0], List.of(result(1, 200), result(2, 302), result(3, 404)));
            Expect.isTrue(java.util.Arrays.equals(saved, plain.toByteArray()), "byte for byte");
            comment(w, 1, "hello");
            save(w, "Project File", dir.resolve("noted.otattack"));
            byte[] noted = Files.readAllBytes(dir.resolve("noted.otattack"));
            Expect.isTrue(java.util.Arrays.equals(saved, java.util.Arrays.copyOf(noted, saved.length)), "notes come after everything an older version reads");
            AttackFile.Saved cut = AttackFile.read(new java.io.ByteArrayInputStream(java.util.Arrays.copyOf(noted, noted.length - 3)));
            Expect.isTrue(cut.notesLost() && cut.notes().isEmpty() && cut.results().size() == 3, "its results, and that the notes are lost");
        }));

        Harness.test("notes made after an attack was saved by itself are in its file once the window is closed", () -> in((ctx, dir) -> {
            ctx.setProjectFile(dir.resolve("client.osertsuite").toFile());
            ResultsWindow w = running(ctx);
            w.setSaveToProject(true);
            w.finished();
            Path folder = dir.resolve("client.osertsuite.attacks");
            Screen.await("the attack to be saved", () -> folder.toFile().isDirectory() && folder.toFile().list().length == 1);
            comment(w, 3, "look here");
            close(w);
            Expect.isFalse(w.isDisplayable(), "the window is gone, without a question");
            Expect.equal(in(folder).size(), 1, "one file, not two");
            ResultsWindow again = open(ctx, in(folder).get(0));
            Expect.equal(notes(again), "1=/ 2=/ 3=look here/", "opened again");
            ResultsWindow other = running(ctx);
            other.setSaveToProject(true);
            other.finished();
            Screen.await("the next to be saved", () -> folder.toFile().list().length == 2);
            comment(other, 1, "by hand");
            Screen.onEdt(() -> { Screen.press(other.getContentPane(), "Save"); Screen.choose("Project File"); return null; });
            Expect.equal(in(folder).size(), 2, "saved by hand, into the file it has");
            highlight(other, 2, "Red");
            comment(again, 1, "two");
            boolean[] on = new boolean[1];
            Screen.inDialog("closing the suite", (Runnable) () -> on[0] = ResultsWindow.keepAllNotes(), ask -> Screen.press(ask, "Cancel"));
            Expect.isFalse(on[0], "the suite stays open when that is cancelled");
            Screen.inDialog("closing the suite", (Runnable) () -> on[0] = ResultsWindow.keepAllNotes(), ask -> Screen.press(ask, "Save"));
            Expect.isTrue(on[0] && Screen.onEdt(ResultsWindow::keepAllNotes), "and then goes, with nothing left to ask");
            for (Path p : in(folder)) {
                try (var bytes = Files.newInputStream(p)) { Expect.equal(AttackFile.read(bytes).notes().size(), 2, "both notes are in " + p.getFileName()); }
            }
        }));

        Harness.test("when notes cannot be written to the attack's file the window asks what to do, whatever is set for closing", () -> in((ctx, dir) -> {
            ctx.setProjectFile(dir.resolve("client.osertsuite").toFile());
            ctx.settings().set(IntruderSettingsPanel.CLOSE_FINISHED, "save");
            ResultsWindow w = running(ctx);
            w.setSaveToProject(true);
            w.finished();
            Path folder = dir.resolve("client.osertsuite.attacks");
            Screen.await("the attack to be saved", () -> folder.toFile().isDirectory() && folder.toFile().list().length == 1);
            Files.delete(in(folder).get(0));
            Files.delete(folder);
            Files.writeString(folder, "in the way");
            comment(w, 3, "look here");
            unwritable(w, "Cancel");
            Expect.isTrue(w.isShowing(), "the window and its notes are still there");
            unwritable(w, "Discard");
            Expect.isFalse(w.isDisplayable(), "and it can be closed");
        }));

        Harness.test("closing a saved attack asks about notes that were changed in it, and only about those", () -> in((ctx, dir) -> {
            ResultsWindow first = running(ctx);
            comment(first, 1, "old");
            first.finished();
            Path file = dir.resolve("a.otattack");
            save(first, "Project File", file);
            ResultsWindow same = open(ctx, file);
            close(same);
            Expect.isFalse(same.isDisplayable(), "nothing changed, nothing asked");
            ResultsWindow w = open(ctx, file);
            comment(w, 1, "new");
            close(w, ask -> Screen.press(ask, "Cancel"));
            Expect.isTrue(w.isShowing(), "still open");
            close(w, ask -> Screen.press(ask, "Save"));
            Expect.isFalse(w.isDisplayable(), "closed");
            ResultsWindow again = open(ctx, file);
            Expect.equal(again.getTitle(), w.getTitle(), "its title is not added to each time");
            Expect.equal(notes(again), "1=new/ 2=/ 3=/", "saved");
            comment(again, 1, "unwanted");
            close(again, ask -> Screen.press(ask, "Discard"));
            Expect.equal(notes(open(ctx, file)), "1=new/ 2=/ 3=/", "not saved");
        }));

        Harness.test("rows are hidden by the view filter and come back; the capture filter keeps results out while it is on", () -> in((ctx, dir) -> {
            ResultsWindow w = running(ctx);
            Expect.equal(shown(w), List.of(3, 2, 1), "the newest first");
            highlight(w, 1, "Green");
            filter(w, "View filter", dialog -> { tick(dialog, "4xx"); Screen.press(dialog, "Apply"); });
            Expect.equal(shown(w), List.of(2, 1), "without the 404");
            filter(w, "View filter", dialog -> { Screen.press(dialog, "Show all"); tick(dialog, "highlighted"); Screen.press(dialog, "Apply"); });
            Expect.equal(shown(w), List.of(1), "the highlighted one");
            filter(w, "View filter", dialog -> { Screen.press(dialog, "Hide all"); Screen.press(dialog, "Cancel"); });
            Expect.equal(shown(w), List.of(1), "a filter that is cancelled changes nothing");
            filter(w, "View filter", dialog -> { Screen.press(dialog, "Show all"); Screen.press(dialog, "Apply"); });
            filter(w, "Capture filter", dialog -> { tick(dialog, "2xx"); Screen.press(dialog, "Save settings"); });
            w.addResult(result(4, 200));
            Expect.equal(shown(w), List.of(4, 3, 2, 1), "the capture filter is not applied yet");
            Screen.press(w.getContentPane(), "Apply capture filter");
            w.addResult(result(5, 200));
            w.addResult(result(6, 302));
            Expect.equal(shown(w), List.of(6, 4, 3, 2, 1), "and then a 200 is not kept");
        }));

        Harness.test("columns are shown in their usual order, and the usual ones come back", () -> in((ctx, dir) -> {
            ResultsWindow w = running(ctx);
            List<String> usual = columns(w);
            Expect.isFalse(usual.contains("Cookies"), "left out at first: " + usual);
            column(w, "Cookies");
            Expect.equal(columns(w).indexOf("Cookies"), columns(w).indexOf("Length") + 1, "after Length");
            Expect.equal(Screen.onEdt(() -> table(w).getValueAt(0, columns(w).indexOf("Cookies"))), "n=3", "what the response set");
            column(w, "Payload");
            Expect.isFalse(columns(w).contains("Payload"), "hidden");
            column(w, "Restore default");
            Expect.equal(columns(w), usual, "as at first");
        }));

        Harness.test("the results, the responses and the configuration are saved to files", () -> in((ctx, dir) -> {
            ResultsWindow w = running(ctx);
            Screen.onEdt(() -> { w.setAttack(AttackType.SNIPER, new HttpService("shop.test", 80, false), "GET /\u00a7x\u00a7 HTTP/1.1\r\n\r\n", true,
                    Map.of("attackType", "SNIPER", "settings/k", "v\u00e4"), source -> { }); return null; });
            save(w, "Results table", dir.resolve("r.csv"));
            List<String> csv = Files.readAllLines(dir.resolve("r.csv"));
            Expect.isTrue(csv.size() == 4 && csv.get(0).startsWith("Request,Payload,Status code") && csv.get(3).startsWith("3,word3,404,"), "the table: " + csv);
            save(w, "Server responses", dir.resolve("r.txt"));
            String all = Files.readString(dir.resolve("r.txt"), StandardCharsets.ISO_8859_1);
            Expect.isTrue(all.startsWith("======== request 1 payload word1 ========\r\nHTTP/1.1 200 X\r\n") && all.contains("body 3"), "the responses: " + all);
            save(w, "Attack configuration", dir.resolve("c.properties"));
            Expect.equal(IntruderTool.configFrom(Files.readString(dir.resolve("c.properties"))), Map.of("attackType", "SNIPER", "settings/k", "v\u00e4"), "the configuration");
        }));

        Harness.test("closing a running attack asks: on in the background, or stopped; a finished one can stay in memory", () -> in((ctx, dir) -> {
            ResultsWindow w = running(ctx);
            int[] stopped = new int[1];
            boolean[] paused = new boolean[1];
            w.setOnClose(() -> stopped[0]++);
            w.setPauseControl(on -> paused[0] = on);
            Screen.onEdt(() -> { Screen.press(w.getContentPane(), "Attack"); Screen.choose("Pause"); return null; });
            Expect.isTrue(paused[0] && Screen.text(w.getContentPane()).contains("Paused"), "paused");
            Screen.onEdt(() -> { Screen.press(w.getContentPane(), "Attack"); Screen.choose("Resume"); return null; });
            Expect.isFalse(paused[0], "resumed");
            close(w, ask -> Screen.press(ask, "Continue in background"));
            Expect.isTrue(!w.isVisible() && stopped[0] == 0 && ResultsWindow.live().contains(w), "out of sight, and going on");
            Screen.onEdt(() -> { w.setVisible(true); return null; });
            w.finished();
            close(w, ask -> Screen.press(ask, "Keep in memory"));
            Expect.isTrue(!w.isVisible() && ResultsWindow.live().contains(w), "kept");
            ResultsWindow other = running(ctx);
            other.setOnClose(() -> stopped[0]++);
            close(other, ask -> {
                Screen.onEdt(() -> { Screen.first(ask, JCheckBox.class).setSelected(true); return null; });
                Screen.press(ask, "Discard");
            });
            Expect.isTrue(stopped[0] == 1 && !other.isDisplayable() && !ResultsWindow.live().contains(other), "stopped and gone");
            ResultsWindow third = running(ctx);
            third.setOnClose(() -> stopped[0]++);
            close(third);
            Expect.equal(stopped[0], 2, "the choice was to be remembered");
        }));
    }

    private static void filter(ResultsWindow w, String which, Consumer<Container> work) {
        Screen.inDialog(which, (Runnable) () -> Screen.all(w.getContentPane(), javax.swing.JButton.class).stream()
                .filter(b -> b.getText() != null && b.getText().startsWith(which)).findFirst().orElseThrow().doClick(0), work);
    }

    private static void tick(Container dialog, String words) {
        Screen.onEdt(() -> { Screen.all(dialog, JCheckBox.class).stream().filter(b -> b.getText().contains(words)).findFirst().orElseThrow().doClick(0); return null; });
    }

    private static List<String> columns(ResultsWindow w) {
        return Screen.onEdt(() -> {
            List<String> out = new ArrayList<>();
            for (int i = 0; i < table(w).getColumnCount(); i++) out.add(table(w).getColumnName(i));
            return out;
        });
    }

    private static void column(ResultsWindow w, String name) {
        Screen.onEdt(() -> { ((javax.swing.JButton) Screen.tipped(w.getContentPane(), "Columns")).doClick(0); Screen.choose(name); return null; });
    }
}
