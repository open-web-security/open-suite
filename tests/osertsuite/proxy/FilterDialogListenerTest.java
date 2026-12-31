package osertsuite.proxy;

import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.core.LogEntry;
import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;

/** The HTTP history filter's "Filter by listener", and the extension rules that grey each other. */
public final class FilterDialogListenerTest {

    private static void onEdt(Runnable r) {
        try { SwingUtilities.invokeAndWait(r); }
        catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof Error err) throw err;
            throw new RuntimeException(e.getCause());
        }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    private static <T> List<T> all(Component c, Class<T> type) {
        List<T> out = new ArrayList<>();
        if (type.isInstance(c)) out.add(type.cast(c));
        if (c instanceof Container k) for (Component x : k.getComponents()) out.addAll(all(x, type));
        return out;
    }

    private static AbstractButton button(FilterDialog d, String text) {
        for (AbstractButton b : all(d.getContentPane(), AbstractButton.class)) if (text.equals(b.getText())) return b;
        return null;
    }

    private static List<String> titles(FilterDialog d) {
        List<String> out = new ArrayList<>();
        for (JComponent c : all(d.getContentPane(), JComponent.class))
            if (c.getBorder() instanceof TitledBorder t) out.add(t.getTitle());
        return out;
    }

    /** The field beside the "Port" label. */
    private static JTextField port(FilterDialog d) {
        for (JLabel l : all(d.getContentPane(), JLabel.class)) {
            if (!"Port".equals(l.getText())) continue;
            for (JTextField f : all(l.getParent(), JTextField.class)) return f;
        }
        return null;
    }

    private static LogEntry entry(int listener) {
        LogEntry e = new LogEntry("proxy", new HttpService("a.test", 80, false), new HttpMessage("GET / HTTP/1.1\r\nHost: a.test\r\n\r\n".getBytes()));
        e.setListenerPort(listener);
        return e;
    }

    public void run() {
        Harness.suite("history filter: listener and extension rules");

        Harness.test("a listener's port shows only what came in on it; blank, or a filter saved before, shows every listener", () -> {
            HistoryFilter f = new HistoryFilter();
            Expect.isTrue(f.test(entry(8080)) && f.test(entry(8081)) && f.test(entry(0)), "blank: all");
            f.listenerPort = " 8081 ";
            Expect.isFalse(f.test(entry(8080)), "another listener hidden");
            Expect.isTrue(f.test(entry(8081)), "its own shown");
            Expect.isFalse(f.isEverything(), "a filter in force");
            Expect.equal(f.summary(), "Showing only listener 8081", "the bar says so");
            f.extHideOn = true;
            Expect.isTrue(f.summary().endsWith("; showing only listener 8081"), "after the other parts: " + f.summary());
            f.extHideOn = false;
            Expect.equal(f.copy().listenerPort, " 8081 ", "copied");
            f.listenerPort = "ab";
            Expect.isFalse(f.test(entry(8080)), "text that is not a port: nothing came in on it");
            f.listenerPort = null;
            Expect.isTrue(f.test(entry(8080)), "null, as a filter saved before reads back: all");
            f.listenerPort = "8080";
            f.showAll();
            Expect.equal(f.listenerPort, "", "Show all clears it");
        });

        if (java.awt.GraphicsEnvironment.isHeadless()) return;   // the windows need a display

        Harness.test("the HTTP history window has Filter by listener; typing a port and applying sets it", () -> onEdt(() -> {
            HistoryFilter f = new HistoryFilter();
            FilterDialog d = FilterDialog.forProxyHistory(null, f, () -> { });
            try {
                Expect.isTrue(titles(d).contains("Filter by listener"), "the box: " + titles(d));
                JTextField p = port(d);
                Expect.isTrue(p != null, "a Port field");
                p.setText("8082");
                button(d, "Apply").doClick(0);
                Expect.equal(f.listenerPort, "8082", "applied");
                button(d, "Show all").doClick(0);
                Expect.equal(p.getText(), "", "Show all empties it");
                p.setText("9");
                button(d, "Revert changes").doClick(0);
                Expect.equal(p.getText(), "", "Revert puts back what the window opened with");
            } finally { d.dispose(); }
            FilterDialog again = FilterDialog.forProxyHistory(null, f, () -> { });
            try {
                Expect.equal(port(again).getText(), "8082", "opened again, it shows the port in force");
            } finally { d.dispose(); }
        }));

        Harness.test("the other filter windows have no listener box, and leave a chosen port alone", () -> onEdt(() -> {
            HistoryFilter f = new HistoryFilter();
            f.listenerPort = "8081";
            FilterDialog logger = new FilterDialog(null, "Logger view filter", f, false, () -> { });
            FilterDialog site = new FilterDialog(null, "Site map filter", HistoryFilter.siteMapDefaults(), true, () -> { });
            try {
                Expect.isFalse(titles(logger).contains("Filter by listener"), "Logger");
                Expect.isFalse(titles(site).contains("Filter by listener"), "site map");
                button(logger, "Apply").doClick(0);
                Expect.equal(f.listenerPort, "8081", "untouched");
            } finally { logger.dispose(); site.dispose(); }
        }));

        Harness.test("Escape closes the window as Cancel does, applying nothing", () -> onEdt(() -> {
            HistoryFilter f = new HistoryFilter();
            int[] applied = { 0 };
            FilterDialog d = FilterDialog.forProxyHistory(null, f, () -> applied[0]++);
            try {
                d.setVisible(false);
                d.pack();
                d.addNotify();
                port(d).setText("8081");
                java.awt.event.ActionListener esc = d.getRootPane().getActionForKeyStroke(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0));
                Expect.isTrue(esc != null, "Escape is bound");
                esc.actionPerformed(new java.awt.event.ActionEvent(d.getRootPane(), 0, "escape"));
                Expect.isFalse(d.isDisplayable(), "closed");
                Expect.equal(applied[0], 0, "nothing applied");
                Expect.equal(f.listenerPort, "", "the port typed is not kept");
            } finally { d.dispose(); }
        }));

        Harness.test("ticking Show only greys Hide, and ticking Hide greys Show only, until it is unticked", () -> onEdt(() -> {
            HistoryFilter f = new HistoryFilter();
            f.extShowOnlyOn = false; f.extHideOn = true;
            FilterDialog d = FilterDialog.forProxyHistory(null, f, () -> { });
            try {
                AbstractButton only = button(d, "Show only:"), hide = button(d, "Hide:");
                Expect.isFalse(only.isEnabled(), "Hide ticked: Show only greyed");
                Expect.isTrue(hide.isEnabled(), "Hide itself open");
                hide.doClick(0);
                Expect.isTrue(only.isEnabled() && hide.isEnabled(), "neither ticked: both open");
                only.doClick(0);
                Expect.isFalse(hide.isEnabled(), "Show only ticked: Hide greyed");
                only.doClick(0);
                Expect.isTrue(hide.isEnabled(), "unticked: Hide open again");
            } finally { d.dispose(); }
            HistoryFilter both = new HistoryFilter();
            both.extShowOnlyOn = true; both.extHideOn = true;
            FilterDialog d2 = FilterDialog.forProxyHistory(null, both, () -> { });
            try {
                Expect.isTrue(button(d2, "Show only:").isEnabled() && button(d2, "Hide:").isEnabled(), "both saved ticked: neither stuck");
            } finally { d2.dispose(); }
        }));
    }
}
