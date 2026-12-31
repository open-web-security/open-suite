package osertsuite.ui;

import osertsuite.core.ClipboardHistory;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/** Paste from history: what is recorded on a copy, cut or paste, and the box that pastes an entry again. */
public final class PasteHistoryTest {

    private static void onEdt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); }
        catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof Error err) throw err;
            throw new RuntimeException(e.getCause());
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static List<String> listed(PasteHistory.Box box) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < box.model.size(); i++) out.add(box.model.get(i).entry());
        return out;
    }

    /** Press a key in the box's search field, as the keyboard would. */
    private static void press(PasteHistory.Box box, int code) {
        Object name = box.field.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke(code, 0));
        box.field.getActionMap().get(name).actionPerformed(new ActionEvent(box.field, ActionEvent.ACTION_PERFORMED, ""));
    }

    private static String clipboardText() {
        try { return (String) Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor); }
        catch (Exception e) { return null; }
    }

    private static void layoutAll(Container c) {
        c.doLayout();
        for (Component k : c.getComponents()) if (k instanceof Container cc) layoutAll(cc);
    }

    private static boolean paints(JComponent c, int w, int h, Color colour) {
        c.setSize(w, h);
        layoutAll(c);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        c.paint(g);
        g.dispose();
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) if (img.getRGB(x, y) == colour.getRGB()) return true;
        return false;
    }

    public void run() {
        Harness.suite("paste from history");

        Harness.test("copying and cutting selected text in an editor records it, and an empty selection records nothing", () -> {
            ClipboardHistory.shared().clear();
            onEdt(() -> {
                JTextArea a = new JTextArea("hello world");
                EditorKeys.install(a);
                a.select(0, 5);
                a.getActionMap().get("copy-to-clipboard").actionPerformed(new ActionEvent(a, 0, "copy"));
                a.select(6, 11);
                a.getActionMap().get("cut-to-clipboard").actionPerformed(new ActionEvent(a, 0, "cut"));
                a.select(0, 0);
                a.getActionMap().get("copy-to-clipboard").actionPerformed(new ActionEvent(a, 0, "copy"));
                Expect.equal(a.getText(), "hello ", "the cut still cuts");
            });
            Expect.equal(ClipboardHistory.shared().entries(), List.of("world", "hello"), "both, newest first");
        });

        Harness.test("a paste in an editor records what it pastes, which may come from another program", () -> {
            ClipboardHistory.shared().clear();
            onEdt(() -> {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection("pasted from elsewhere"), null);
                JTextArea a = new JTextArea("");
                EditorKeys.install(a);
                a.getActionMap().get("paste-from-clipboard").actionPerformed(new ActionEvent(a, 0, "paste"));
                Expect.equal(a.getText(), "pasted from elsewhere", "the paste still pastes");
            });
            Expect.equal(ClipboardHistory.shared().entries(), List.of("pasted from elsewhere"), "recorded");
        });

        Harness.test("copying through the shared copy helper records the text", () -> {
            ClipboardHistory.shared().clear();
            MessageActions.clip("GET / HTTP/1.1");
            Expect.equal(ClipboardHistory.shared().entries(), List.of("GET / HTTP/1.1"), "recorded");
        });

        Harness.test("Ctrl+C in a read-only view is recorded too, and the view stays read-only", () -> {
            ClipboardHistory.shared().clear();
            onEdt(() -> {
                JTextArea v = new JTextArea("response body");
                v.setEditable(false);
                EditorKeys.install(v);
                v.select(0, 8);
                v.getActionMap().get("copy-to-clipboard").actionPerformed(new ActionEvent(v, 0, "copy"));
                Expect.isFalse(v.isEditable(), "still read-only");
            });
            Expect.equal(ClipboardHistory.shared().entries(), List.of("response"), "recorded");
        });

        Harness.test("the box lists the entries newest first, and Enter pastes the highlighted one over the selection in one undo step", () -> {
            ClipboardHistory.shared().clear();
            onEdt(() -> {
                JTextArea a = new JTextArea("a [X] b");
                EditorKeys.install(a);
                a.select(2, 5);
                PasteHistory.Box box = new PasteHistory.Box(a, List.of("second\nline", "first"));
                Expect.equal(listed(box), List.of("second\nline", "first"), "newest first");
                Expect.equal(box.list.getSelectedIndex(), 0, "the first highlighted");
                press(box, KeyEvent.VK_DOWN);
                Expect.equal(box.list.getSelectedIndex(), 1, "Down moves the highlight");
                press(box, KeyEvent.VK_DOWN);
                Expect.equal(box.list.getSelectedIndex(), 1, "and stops at the last");
                press(box, KeyEvent.VK_UP);
                press(box, KeyEvent.VK_ENTER);
                Expect.equal(a.getText(), "a second\nline b", "pasted over the selection");
                a.getActionMap().get("osertsuite-undo").actionPerformed(new ActionEvent(a, 0, "undo"));
                Expect.equal(a.getText(), "a [X] b", "one undo takes it back");
            });
            Expect.equal(clipboardText(), "second\nline", "the entry pasted is on the clipboard");
            Expect.equal(ClipboardHistory.shared().entries().get(0), "second\nline", "and first in the history");
        });

        Harness.test("typing narrows the list without regard to case, and with nothing matching only the field is left", () -> {
            onEdt(() -> {
                JTextArea a = new JTextArea("");
                EditorKeys.install(a);
                PasteHistory.Box box = new PasteHistory.Box(a, List.of("value-105", "value-104", "other", "Value-10"));
                box.field.setText("VALUE-10");
                Expect.equal(listed(box), List.of("value-105", "value-104", "Value-10"), "matching entries, in order");
                Expect.equal(box.list.getSelectedIndex(), 0, "the first highlighted");
                Expect.isTrue(box.scroll.isVisible(), "the list shows");
                box.field.setText("ue-9 x");
                Expect.equal(listed(box), List.of(), "nothing matches");
                Expect.isFalse(box.scroll.isVisible(), "no list");
                Expect.equal(box.heightFor(1000), PasteHistory.Box.headHeight() + PasteHistory.Box.emptyHeight(), "only the field");
                press(box, KeyEvent.VK_ENTER);
                Expect.equal(a.getText(), "", "Enter with nothing listed pastes nothing");
                box.field.setText("");
                Expect.equal(listed(box).size(), 4, "every entry again when the search is cleared");
            });
        });

        Harness.test("with nothing recorded the box is the search field alone, with no message", () -> {
            onEdt(() -> {
                JTextArea a = new JTextArea("x");
                EditorKeys.install(a);
                PasteHistory.Box box = new PasteHistory.Box(a, List.of());
                Expect.equal(box.model.size(), 0, "no entries");
                Expect.isFalse(box.scroll.isVisible(), "no list");
                Expect.equal(box.field.getClientProperty("JTextField.placeholderText"), "Search clipboard history...", "the field says what it is for");
                Expect.isTrue(paints(box, 553, box.heightFor(400), Theme.BORDER), "it paints, with its line under the field");
            });
        });

        Harness.test("an entry is shown on one line, with its number of lines when it has more than one, and is drawn cut short", () -> {
            PasteHistory.Item two = PasteHistory.Item.of("first line of two\r\nsecond   line of two\n");
            Expect.equal(two.folded(), "first line of two second line of two", "white space folded");
            Expect.equal(two.lines(), 2, "two lines");
            Expect.equal(PasteHistory.Item.of("one").lines(), 1, "one line");
            String surrogates = "a".repeat(PasteHistory.Item.SHOWN - 1) + "😀😀";
            PasteHistory.Item cut = PasteHistory.Item.of(surrogates);
            Expect.equal(cut.shown().length(), PasteHistory.Item.SHOWN - 1, "cut before a pair, not through it");
            Expect.equal(cut.folded(), surrogates, "the search still sees all of it");
        });

        Harness.test("the box paints its rows, the highlighted one in the selection colour", () -> {
            onEdt(() -> {
                JTextArea a = new JTextArea("");
                EditorKeys.install(a);
                PasteHistory.Box box = new PasteHistory.Box(a, List.of("<html><b>not markup</b>", "x".repeat(600), "two\nlines"));
                box.field.setText("not");
                Expect.isTrue(paints(box, 553, box.heightFor(400), Theme.ACCENT_LIGHT), "the highlighted row");
                Component row = box.list.getCellRenderer().getListCellRendererComponent(box.list, box.model.get(0), 0, true, false);
                Expect.isFalse(row instanceof JLabel, "rows are drawn as plain text, never through a label that reads markup");
            });
        });

        Harness.test("opened from an editor in a window, the box sits at the top centre, takes the keyboard, and Escape gives it back", () -> {
            ClipboardHistory.shared().clear();
            ClipboardHistory.shared().add("kept");
            JFrame[] frame = new JFrame[1];
            JTextArea[] area = new JTextArea[1];
            try {
                onEdt(() -> {
                    frame[0] = new JFrame();
                    JTabbedPane tabs = new JTabbedPane();
                    area[0] = new JTextArea("");
                    EditorKeys.install(area[0]);
                    tabs.addTab("Repeater", new JScrollPane(area[0]));
                    frame[0].setContentPane(tabs);
                    frame[0].setSize(1000, 700);
                    frame[0].setVisible(true);
                    frame[0].validate();   // the tab strip's height is known before the box is placed under it
                    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection("on the clipboard"), null);
                    PasteHistory.open(area[0]);
                    PasteHistory.Box box = PasteHistory.openIn(frame[0].getRootPane());
                    Expect.isTrue(box != null && box.isOpen(), "open");
                    Expect.equal(listed(box), List.of("on the clipboard", "kept"), "what is on the clipboard is offered first");
                    JLayeredPane layers = frame[0].getLayeredPane();
                    Rectangle b = box.getBounds();
                    Expect.equal(b.width, Ui.em(553), "its width");
                    Expect.isTrue(Math.abs(b.x + b.width / 2 - layers.getWidth() / 2) <= 1, "centred: " + b);
                    Expect.equal(b.y, PasteHistory.top(area[0], layers), "under the tool tabs");
                    Expect.equal(b.height, PasteHistory.Box.headHeight() + 2 * PasteHistory.Box.rowHeight(), "two rows high");
                });
                onEdt(() -> { });   // the field takes the keyboard on the next turn
                onEdt(() -> {
                    PasteHistory.Box box = PasteHistory.openIn(frame[0].getRootPane());
                    press(box, KeyEvent.VK_ESCAPE);
                    Expect.isFalse(box.isOpen(), "Escape closes it");
                    Expect.isTrue(PasteHistory.openIn(frame[0].getRootPane()) == null, "nothing left in the window");
                    Expect.equal(area[0].getText(), "", "nothing pasted");
                });
            } finally {
                onEdt(() -> { if (frame[0] != null) frame[0].dispose(); });
            }
        });

        Harness.test("the box opens only for an editor that is on screen and can be typed in", () -> {
            onEdt(() -> {
                JTextArea a = new JTextArea("x");
                EditorKeys.install(a);
                a.getActionMap().get("osertsuite-paste-history").actionPerformed(new ActionEvent(a, 0, "pick"));
                Expect.isTrue(PasteHistory.openIn(SwingUtilities.getRootPane(a)) == null, "not on screen: nothing opens");
            });
        });

        Harness.test("the box is an editor action bound to Ctrl+Shift+V by default, not on a read-only view, and not in a plain field", () -> {
            onEdt(() -> {
                JTextArea edit = new JTextArea("x"), view = new JTextArea("x");
                view.setEditable(false);
                EditorKeys.install(edit);
                EditorKeys.install(view);
                Expect.isTrue(edit.getActionMap().get("osertsuite-paste-history") != null, "the action exists on an editor");
                Expect.isTrue(view.getActionMap().get("osertsuite-paste-history") == null, "none on a read-only view");
                Hotkeys.Action a = Hotkeys.bound(new osertsuite.core.Settings(), "Ctrl+Shift+V");
                Expect.isTrue(a != null && a.name().equals("Paste from history"), "the default binding");
                JPanel holder = new JPanel();
                JTextField search = new JTextField();
                holder.add(search);
                holder.putClientProperty(Hotkeys.MENU, (java.util.function.Supplier<JPopupMenu>) () -> {
                    JPopupMenu m = new JPopupMenu();
                    m.add(new JMenuItem("Paste from history"));
                    return m;
                });
                Expect.isFalse(Hotkeys.perform(a, search, null), "a search field takes no part, even inside something whose menu has the item");
            });
        });
    }
}
