package opensuite.ui;

import opensuite.core.ClipboardHistory;
import opensuite.testkit.Expect;
import opensuite.testkit.Harness;

import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.List;

/** Paste from the clipboard history: what is recorded on a copy or cut, and what the picker pastes. */
public final class PasteHistoryTest {

    private static void onEdt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); } catch (java.lang.reflect.InvocationTargetException e) { throw new RuntimeException(e.getCause()); } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static List<String> labels(JPopupMenu m) {
        List<String> out = new ArrayList<>();
        for (java.awt.Component c : m.getComponents()) if (c instanceof JMenuItem mi) out.add(mi.getText());
        return out;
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

        Harness.test("copying through the shared copy helper records the text", () -> {
            ClipboardHistory.shared().clear();
            MessageActions.clip("GET / HTTP/1.1");
            Expect.equal(ClipboardHistory.shared().entries(), List.of("GET / HTTP/1.1"), "recorded");
        });

        Harness.test("the picker lists each entry, newest first, and choosing one replaces the selection in a single undo step", () -> {
            ClipboardHistory h = new ClipboardHistory();
            h.add("first"); h.add("second\nline");
            onEdt(() -> {
                JTextArea a = new JTextArea("a [X] b");
                EditorKeys.install(a);
                a.select(2, 5);
                JPopupMenu m = EditorKeys.historyMenu(a, h);
                Expect.equal(labels(m), List.of("second line", "first"), "labels");
                ((JMenuItem) m.getComponent(0)).doClick(0);
                Expect.equal(a.getText(), "a second\nline b", "pasted over the selection");
                a.getActionMap().get("opensuite-undo").actionPerformed(new ActionEvent(a, 0, "undo"));
                Expect.equal(a.getText(), "a [X] b", "one undo takes it back");
            });
        });

        Harness.test("a copied entry that looks like a page is listed as plain text, in the label and the tip", () -> {
            ClipboardHistory h = new ClipboardHistory();
            h.add("<html><img src='http://attacker.invalid/x'>");
            onEdt(() -> {
                JTextArea a = new JTextArea("x");
                EditorKeys.install(a);
                JMenuItem item = (JMenuItem) EditorKeys.historyMenu(a, h).getComponent(0);
                Expect.isTrue(!javax.swing.plaf.basic.BasicHTML.isHTMLString(item.getText()), "label is not drawn as a page");
                Expect.isTrue(!javax.swing.plaf.basic.BasicHTML.isHTMLString(item.getToolTipText()), "tip is not drawn as a page");
            });
        });

        Harness.test("Ctrl+C in a read-only view is recorded too, and the view stays read-only", () -> {
            ClipboardHistory.shared().clear();
            onEdt(() -> {
                JTextArea v = new JTextArea("response body");
                v.setEditable(false);
                EditorKeys.install(v);
                v.select(0, 8);
                v.getActionMap().get("copy-to-clipboard").actionPerformed(new ActionEvent(v, 0, "copy"));
            });
            Expect.equal(ClipboardHistory.shared().entries(), List.of("response"), "recorded");
        });

        Harness.test("the picker on a pane that is not on screen does nothing instead of throwing", () -> {
            onEdt(() -> {
                JTextArea a = new JTextArea("x");
                EditorKeys.install(a);
                a.getActionMap().get("opensuite-paste-history").actionPerformed(new ActionEvent(a, 0, "pick"));
            });
        });

        Harness.test("with nothing recorded the picker says so and offers nothing to choose", () -> {
            onEdt(() -> {
                JTextArea a = new JTextArea("x");
                EditorKeys.install(a);
                JPopupMenu m = EditorKeys.historyMenu(a, new ClipboardHistory());
                Expect.equal(labels(m), List.of("Clipboard history is empty"), "label");
                Expect.isTrue(!((JMenuItem) m.getComponent(0)).isEnabled(), "disabled");
            });
        });

        Harness.test("the picker is an editor action bound to Ctrl+Shift+V by default, and not on a read-only one", () -> {
            onEdt(() -> {
                JTextArea edit = new JTextArea("x"), view = new JTextArea("x");
                view.setEditable(false);
                EditorKeys.install(edit);
                EditorKeys.install(view);
                Expect.isTrue(edit.getActionMap().get("opensuite-paste-history") != null, "the action exists on an editor");
                Expect.isTrue(view.getActionMap().get("opensuite-paste-history") == null, "none on a read-only view");
                Hotkeys.Action a = Hotkeys.bound(new opensuite.core.Settings(), "Ctrl+Shift+V");
                Expect.isTrue(a != null && a.name().equals("Paste from history"), "the default binding");
            });
        });
    }
}
