package osertsuite.ui;

import javax.swing.JTabbedPane;
import java.awt.Component;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Puts a {@link TabLayout} on the main tool strip. A hidden tool's page is not
 * thrown away: it is parked, whole, and put back as it was, so what the tool
 * holds and any task it is running are untouched. Only the tabs that changed
 * place are taken out and put in again, and the tool on show stays on show.
 * Event thread only.
 */
public final class TabArranger {
    /** A tab that is not on the strip. */
    private record Parked(Component page, String title, String tip) {}

    private final JTabbedPane tabs;
    private final Map<String, Parked> parked = new LinkedHashMap<>();
    private int depth;

    TabArranger(JTabbedPane tabs) { this.tabs = tabs; }

    /** Whether an arrangement is under way, so a listener can tell its selection changes from the user's. */
    boolean arranging() { return depth > 0; }

    private static int moving;

    /**
     * Whether pages are being taken out of the strip and put back only to change their place or to
     * keep them off it. A page that tears something down when it leaves its window (a connection, a
     * picture) must not, then: the tool is still there and still running.
     */
    public static boolean reparenting() { return moving > 0; }

    /** The page of a tool kept off the strip, or null. */
    Component parkedPage(String name) { Parked p = parked.get(name); return p == null ? null : p.page(); }

    /** A tool that has left the window altogether: nothing of it is kept. */
    void forget(String name) { parked.remove(name); }

    /** Make the strip show the layout's visible tools in the layout's order. */
    void apply(TabLayout layout) {
        depth++;
        moving++;
        try {
            Component shown = tabs.getSelectedComponent();
            int shownAt = tabs.getSelectedIndex();
            Map<String, Parked> have = new LinkedHashMap<>(parked);
            for (int i = 0; i < tabs.getTabCount(); i++)
                have.put(SuiteFrame.plainTitle(tabs.getTitleAt(i)), new Parked(tabs.getComponentAt(i), tabs.getTitleAt(i), tabs.getToolTipTextAt(i)));
            List<String> want = layout.visible().stream().filter(have::containsKey).toList();
            for (int i = 0; i < want.size(); i++) {
                String name = want.get(i);
                if (i < tabs.getTabCount() && SuiteFrame.plainTitle(tabs.getTitleAt(i)).equals(name)) continue;
                Parked p = have.get(name);
                for (int j = i + 1; j < tabs.getTabCount(); j++)
                    if (SuiteFrame.plainTitle(tabs.getTitleAt(j)).equals(name)) { tabs.removeTabAt(j); break; }
                tabs.insertTab(p.title(), null, p.page(), p.tip(), i);
            }
            while (tabs.getTabCount() > want.size()) tabs.removeTabAt(tabs.getTabCount() - 1);
            parked.clear();
            for (Map.Entry<String, Parked> e : have.entrySet()) if (!want.contains(e.getKey())) parked.put(e.getKey(), e.getValue());
            for (int i = 0; i < want.size(); i++) tabs.setIconAt(i, layout.isPinned(want.get(i)) ? Glyphs.pin(12, null) : null);
            int at = shown == null ? -1 : tabs.indexOfComponent(shown);
            if (at >= 0) tabs.setSelectedIndex(at);
            else if (tabs.getTabCount() > 0) tabs.setSelectedIndex(Math.max(0, Math.min(shownAt, tabs.getTabCount() - 1)));
        } finally {
            moving--;
            depth--;
        }
    }
}
