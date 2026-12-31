package osertsuite.proxy;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;

/** The history filter window's "Filter by method" box. */
public final class FilterDialogMethodTest {

    private static final List<String> LABELS = List.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS", "Other");

    private static void onEdt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); }
        catch (java.lang.reflect.InvocationTargetException e) { throw new RuntimeException(e.getCause()); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    private static void collect(Component c, List<AbstractButton> out) {
        if (c instanceof AbstractButton b) out.add(b);
        if (c instanceof Container k) for (Component x : k.getComponents()) collect(x, out);
    }

    private static AbstractButton button(FilterDialog d, String text) {
        List<AbstractButton> all = new ArrayList<>();
        collect(d.getContentPane(), all);
        for (AbstractButton b : all) if (text.equals(b.getText())) return b;
        return null;
    }

    /** The boxes under the "Filter by method" heading, in order. */
    private static List<String> methodBoxes(FilterDialog d) {
        List<String> out = new ArrayList<>();
        for (String l : LABELS) if (button(d, l) instanceof JCheckBox) out.add(l);
        return out;
    }

    public void run() {
        Harness.suite("history filter window: method");
        if (java.awt.GraphicsEnvironment.isHeadless()) return;   // a window needs a display

        Harness.test("a history window has a box for each method, ticked when its requests are shown", () -> onEdt(() -> {
            HistoryFilter f = new HistoryFilter();
            f.setMethodShown("HEAD", false);
            FilterDialog d = new FilterDialog(null, "HTTP history filter", f, false, () -> { });
            try {
                Expect.equal(methodBoxes(d), LABELS, "the eight boxes");
                for (String l : LABELS) Expect.equal(((JCheckBox) button(d, l)).isSelected(), !l.equals("HEAD"), l);
            } finally { d.dispose(); }
        }));

        Harness.test("unticking a method and applying hides it; ticking it again shows it", () -> onEdt(() -> {
            HistoryFilter f = new HistoryFilter();
            int[] applied = { 0 };
            FilterDialog d = new FilterDialog(null, "HTTP history filter", f, false, () -> applied[0]++);
            try {
                button(d, "POST").doClick(0);
                button(d, "Other").doClick(0);
                button(d, "Apply").doClick(0);
                Expect.equal(applied[0], 1, "applied");
                Expect.isTrue(!f.methodShown("POST") && !f.methodShown(HistoryFilter.OTHER_METHOD) && f.methodShown("GET"), "POST and Other hidden");
                button(d, "POST").doClick(0);
                button(d, "Apply").doClick(0);
                Expect.isTrue(f.methodShown("POST") && !f.methodShown(HistoryFilter.OTHER_METHOD), "POST shown again");
            } finally { d.dispose(); }
        }));

        Harness.test("Show all ticks every method, and Revert puts back what the window opened with", () -> onEdt(() -> {
            HistoryFilter f = new HistoryFilter();
            f.setMethodShown("PUT", false);
            FilterDialog d = new FilterDialog(null, "HTTP history filter", f, false, () -> { });
            try {
                button(d, "GET").doClick(0);
                button(d, "Show all").doClick(0);
                for (String l : LABELS) Expect.isTrue(((JCheckBox) button(d, l)).isSelected(), l + " ticked by Show all");
                button(d, "Revert changes").doClick(0);
                Expect.isTrue(!((JCheckBox) button(d, "PUT")).isSelected() && ((JCheckBox) button(d, "GET")).isSelected(), "back as opened");
            } finally { d.dispose(); }
        }));

        Harness.test("the site map's window, and one with groups of its own (Organizer), have the method box too", () -> onEdt(() -> {
            FilterDialog site = new FilterDialog(null, "Site map filter", HistoryFilter.siteMapDefaults(), true, () -> { });
            java.util.Map<String, java.util.Map<String, Boolean>> groups = new java.util.LinkedHashMap<>();
            groups.put("Filter by tool", new java.util.LinkedHashMap<>(java.util.Map.of("Proxy", true)));
            FilterDialog organizer = new FilterDialog(null, "Organizer filter", new HistoryFilter(), false, groups, () -> { });
            try {
                Expect.equal(methodBoxes(site).size(), LABELS.size(), "in the site map's");
                Expect.equal(methodBoxes(organizer).size(), LABELS.size(), "beside a table's own groups");
            } finally { site.dispose(); organizer.dispose(); }
        }));
    }
}
