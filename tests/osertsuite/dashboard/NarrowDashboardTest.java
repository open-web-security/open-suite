package osertsuite.dashboard;

import osertsuite.testkit.Expect;
import osertsuite.testkit.Harness;

import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import java.awt.Dimension;

/** In a narrow window the Summary tab keeps its two cards whole and scrolls sideways instead of cutting their words. */
public final class NarrowDashboardTest {

    private static JScrollPane list(java.awt.Container c) {
        for (java.awt.Component k : c.getComponents()) {
            if (k instanceof JScrollPane sp && sp.getViewport().getView() instanceof DashboardTool.FitWidth) return sp;
            if (k instanceof java.awt.Container cc) { JScrollPane found = list(cc); if (found != null) return found; }
        }
        return null;
    }

    public void run() {
        Harness.suite("narrow windows");

        Harness.test("the summary cards keep their least width and scroll below it, and follow the window above it", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    DashboardTool.SummaryCards cards = new DashboardTool.SummaryCards();
                    cards.add(new JLabel("a"));
                    cards.add(new JLabel("b"));
                    JScrollPane sp = new JScrollPane(cards);
                    int least = DashboardTool.SummaryCards.least();

                    sp.setSize(new Dimension(least / 2, 400));
                    sp.doLayout(); sp.getViewport().doLayout();
                    Expect.equal(cards.getWidth() >= least, true, "narrow: not squeezed below the least width");
                    Expect.equal(sp.getHorizontalScrollBar().isVisible(), true, "narrow: the tab scrolls sideways");

                    sp.setSize(new Dimension(least * 2, 400));
                    sp.doLayout(); sp.getViewport().doLayout();
                    Expect.equal(cards.getWidth(), sp.getViewport().getWidth(), "wide: the cards fill the tab");
                    Expect.equal(sp.getHorizontalScrollBar().isVisible(), false, "wide: no scrollbar");
                });
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause() instanceof RuntimeException r ? r : new RuntimeException(e.getCause());
            } catch (InterruptedException e) { throw new RuntimeException(e); }
        });

        Harness.test("a task card's long status line never widens the list: it is cut at the pane's edge, its tip saying it all", () -> {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    String said = "Not started: no login page was found at the target. " + "x".repeat(400);
                    JLabel status = new JLabel(said);
                    status.setToolTipText(said);
                    status.setMinimumSize(new Dimension(0, status.getPreferredSize().height));
                    javax.swing.JPanel row = new javax.swing.JPanel(new java.awt.BorderLayout());
                    row.add(status, java.awt.BorderLayout.CENTER);
                    javax.swing.JPanel list = new javax.swing.JPanel();
                    list.setLayout(new javax.swing.BoxLayout(list, javax.swing.BoxLayout.Y_AXIS));
                    list.add(row);
                    DashboardTool.FitWidth holder = new DashboardTool.FitWidth(new java.awt.BorderLayout());
                    holder.add(list, java.awt.BorderLayout.NORTH);
                    JScrollPane sp = new JScrollPane(holder);
                    sp.setHorizontalScrollBarPolicy(javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
                    sp.setSize(new Dimension(500, 300));
                    sp.doLayout(); sp.getViewport().doLayout(); holder.doLayout(); list.doLayout(); row.doLayout();
                    Expect.isTrue(status.getPreferredSize().width > 2000, "the line is far wider than the pane");
                    Expect.equal(holder.getWidth(), sp.getViewport().getWidth(), "the list is the pane's width");
                    Expect.isTrue(status.getWidth() <= sp.getViewport().getWidth(), "the line ends inside the pane");
                    Expect.equal(status.getToolTipText(), said, "its tip says it all");
                });
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause() instanceof RuntimeException r ? r : new RuntimeException(e.getCause());
            } catch (InterruptedException e) { throw new RuntimeException(e); }
        });

        Harness.test("the task list stays where it was scrolled while a running task changes: a card's text does not pull the view to itself", () -> {
            try {
                osertsuite.core.SuiteContext ctx = new osertsuite.core.SuiteContext();
                DashboardTool[] d = new DashboardTool[1];
                javax.swing.JFrame[] f = new javax.swing.JFrame[1];
                osertsuite.core.ScanTask[] running = new osertsuite.core.ScanTask[1];
                SwingUtilities.invokeAndWait(() -> {
                    d[0] = new DashboardTool();
                    d[0].init(ctx);
                    for (int i = 0; i < 12; i++) {
                        osertsuite.core.ScanTask t = new osertsuite.core.ScanTask(osertsuite.core.ScanTask.Type.AUDIT, "Crawl and audit of site" + i + ".example", "Crawl and audit - Deep");
                        t.setState(i == 11 ? osertsuite.core.ScanTask.State.RUNNING : osertsuite.core.ScanTask.State.FINISHED);
                        ctx.addTask(t);
                        running[0] = t;
                    }
                    f[0] = new javax.swing.JFrame();
                    f[0].setContentPane((javax.swing.JComponent) d[0].tabs()[0].component());
                    f[0].setSize(1280, 700);
                    f[0].setVisible(true);
                });
                try {
                    Thread.sleep(1500);
                    JScrollPane sp = list(f[0].getContentPane());
                    Expect.notNull(sp, "the task list");
                    SwingUtilities.invokeAndWait(() -> sp.getVerticalScrollBar().setValue(0));
                    for (int round = 0; round < 3; round++) {
                        SwingUtilities.invokeAndWait(() -> { running[0].log("progress"); ctx.taskChanged(running[0]); });
                        Thread.sleep(800);
                        for (int i = 0; i < 3; i++) SwingUtilities.invokeAndWait(() -> { });
                        int[] at = new int[1];
                        SwingUtilities.invokeAndWait(() -> at[0] = sp.getVerticalScrollBar().getValue());
                        Expect.equal(at[0], 0, "still at the top after an update");
                    }
                } finally {
                    SwingUtilities.invokeAndWait(f[0]::dispose);
                }
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause() instanceof RuntimeException r ? r : new RuntimeException(e.getCause());
            } catch (InterruptedException e) { throw new RuntimeException(e); }
        });

        Harness.test("a card heading cut short gives its whole title as a tooltip, and one shown whole gives none", () -> {
            try {
                DashboardTool d = new DashboardTool();
                java.lang.reflect.Method m = DashboardTool.class.getDeclaredMethod("sectionHeader",
                        String.class, javax.swing.Icon.class, String.class, Runnable.class);
                m.setAccessible(true);
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        javax.swing.JComponent card = (javax.swing.JComponent) m.invoke(d, "Most serious vulnerabilities found (live)", null, null, null);
                        JLabel h = (JLabel) card.getClientProperty("heading");
                        Expect.notNull(h, "the heading is there");
                        Dimension whole = h.getPreferredSize();
                        h.setSize(whole);
                        Expect.equal(h.getToolTipText(), null, "shown whole: no tooltip");
                        h.setSize(new Dimension(whole.width / 2, whole.height));
                        Expect.equal(h.getToolTipText(), h.getText(), "cut short: the whole title");
                    } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
                });
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause() instanceof RuntimeException r ? r : new RuntimeException(e.getCause());
            } catch (Exception e) { throw new RuntimeException(e); }
        });

        Harness.test("a welcome sketch wider than its half is drawn smaller, never cut, and never below 0.4", () -> {
            Expect.equal(osertsuite.ui.ToolIntro.fit(600, 700, 446, 408, 16), 1.0, "it fits: full size");
            double k = osertsuite.ui.ToolIntro.fit(400, 700, 446, 408, 16);
            Expect.equal(k < 1.0 && 446 * k <= 400 - 32 + 0.001, true, "narrow: fits inside the margins");
            Expect.equal(osertsuite.ui.ToolIntro.fit(50, 50, 446, 408, 16), 0.4, "tiny: a floor");
        });

        Harness.test("the Discover hero sentence keeps its width where it fits and shrinks in proportion where it does not", () -> {
            Expect.equal(osertsuite.discover.DiscoverTool.blurbWidth(560, 700, 800), 560, "fits: unchanged");
            Expect.equal(osertsuite.discover.DiscoverTool.blurbWidth(560, 700, 350), 280, "half the room: half the width");
            Expect.equal(osertsuite.discover.DiscoverTool.blurbWidth(560, 700, 100), 176, "tiny room: the floor of 220 shown");
        });
    }
}
