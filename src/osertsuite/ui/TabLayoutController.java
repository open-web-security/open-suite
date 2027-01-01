package osertsuite.ui;

import osertsuite.core.Settings;


import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * Keeps the main tool strip arranged as the user has set it. The layout is one
 * saved setting ({@link TabLayout#KEY}); every way of changing it (dragging, the
 * tab's menu, the View menu, reset) writes that setting, and the strip
 * follows the setting, so there is one path from a change to the screen and a
 * layout saved by one window is the one the next window reads.
 *
 * <p>A tool is shown again only when it is asked for by name ({@link #reveal});
 * something sent to a hidden tool, by a menu or by an agent or extension, only
 * says where the tab is, so that automated sends cannot undo what the user
 * chose. Event thread only.
 */
final class TabLayoutController implements TabReorder.Host {
    private final JTabbedPane tabs;
    private final Settings settings;
    private final List<String> toolNames;
    private final UnaryOperator<String> titleOf;
    private final Consumer<String> status;
    private final Runnable arranged;
    private final TabArranger arranger;
    private TabLayout layout;
    private String told;

    /**
     * @param toolNames the tools in registration order; read afresh each time, so tools may come and go
     * @param titleOf   a tool's tab title as it should read now (its name and any count)
     * @param status    where a short notice for the user goes
     * @param arranged  called after the strip was rearranged
     */
    TabLayoutController(JTabbedPane tabs, Settings settings, List<String> toolNames, UnaryOperator<String> titleOf,
                        Consumer<String> status, Runnable arranged) {
        this.tabs = tabs;
        this.settings = settings;
        this.toolNames = toolNames;
        this.titleOf = titleOf;
        this.status = status;
        this.arranged = arranged;
        this.arranger = new TabArranger(tabs);
        this.layout = TabLayout.of(toolNames, settings.get(TabLayout.KEY, ""));
        arranger.apply(layout);
        new TabReorder(tabs, this);
        settings.addListener(key -> { if (TabLayout.KEY.equals(key)) SwingUtilities.invokeLater(this::reload); });
    }

    boolean arranging() { return arranger.arranging(); }

    /** A tool's page when its tab is hidden, else null. */
    Component parkedPage(String name) { return arranger.parkedPage(name); }

    boolean isHidden(String name) { return layout.isHidden(name); }

    /** Tools that came or went since the layout was read. */
    void toolAdded(String name) { toolAdded(name, null); }
    void toolAdded(String name, String after) { layout.add(name, after); arranger.apply(layout); finishArranging(); }
    void toolRemoved(String name) { arranger.forget(name); layout.remove(name); }

    /** Save the layout and show it at once; the setting's own listener will read the same text again and change nothing. */
    private void save() {
        settings.set(TabLayout.KEY, layout.serialize());
        reload();
    }

    /** Read the saved layout again and put it on the strip. */
    void reload() {
        layout = TabLayout.of(toolNames, settings.get(TabLayout.KEY, ""));
        arranger.apply(layout);
        finishArranging();
    }

    private void finishArranging() {
        for (int i = 0; i < tabs.getTabCount(); i++) {
            String title = tabs.getTitleAt(i), name = SuiteFrame.plainTitle(title);
            String fresh = titleOf.apply(name) + (title.endsWith(" \u2022") ? " \u2022" : "");
            if (!fresh.equals(title)) tabs.setTitleAt(i, fresh);
        }
        arranged.run();
    }

    /** Back to the registration order, everything shown, nothing pinned. */
    void reset() { layout.reset(); save(); }

    /** Show a hidden tool because it was asked for by name; true when it was hidden. */
    boolean reveal(String name) {
        if (!layout.isHidden(name) || !toolNames.contains(name)) return false;
        layout.show(name);
        save();   // shown at once: the caller selects the tab next
        return true;
    }

    /**
     * Something was sent to a tool. When its tab is hidden it stays hidden, and a
     * notice says where to find it. True when the tool is hidden.
     */
    boolean sentTo(String name) {
        if (!layout.isHidden(name) || !toolNames.contains(name)) return false;
        if (!name.equals(told)) status.accept(Ui.sentence(name) + " has something new, and its tab is hidden: choose it from the View menu to show it again.");
        told = name;
        return true;
    }

    // ---- TabReorder.Host ----

    @Override public void moved(String name, int index) { layout.move(name, index); save(); }

    @Override public int landing(String name, int index) { return layout.landing(name, index); }

    @Override public JPopupMenu menuFor(String name) {
        JPopupMenu menu = new JPopupMenu();
        JMenuItem hide = item(osertsuite.i18n.I18n.t("Hide tab"), () -> hide(name), layout.visible().size() > 1);
        hide.setToolTipText(osertsuite.i18n.I18n.t("The tool keeps running. Choose it from the View menu to bring its tab back."));
        menu.add(hide);
        return menu;
    }

    private void hide(String name) {
        if (!layout.hide(name)) return;
        save();
        status.accept(osertsuite.i18n.I18n.t("{0} tab hidden; the tool keeps running. Choose it from the View menu to bring it back.", Ui.sentence(name)));
    }

    private static JMenuItem item(String text, Runnable run, boolean enabled) {
        JMenuItem mi = new JMenuItem(text);
        mi.setFont(Ui.PLAIN);
        mi.setEnabled(enabled);
        mi.addActionListener(e -> run.run());
        return mi;
    }
}
