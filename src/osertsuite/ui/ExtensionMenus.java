package osertsuite.ui;

import osertsuite.core.ExtensionHooks;
import osertsuite.core.SuiteContext;

import javax.swing.JMenu;
import javax.swing.JMenuItem;
import java.util.List;

/**
 * The Extensions submenu of a right-click menu: one submenu for each extension
 * that has items for what was right-clicked, named as the extension is. Left
 * out when no extension has any.
 */
public final class ExtensionMenus {
    private ExtensionMenus() {}

    /** The submenu for {@code context}, or null when no extension adds anything to it. */
    public static JMenu menu(SuiteContext ctx, ExtensionHooks.MenuContext context) {
        if (ctx == null) return null;
        List<ExtensionHooks.MenuGroup> groups = ctx.menuItemsFor(context);
        if (groups.isEmpty()) return null;
        JMenu all = new JMenu(osertsuite.i18n.I18n.t("Extensions"));
        all.setFont(Ui.PLAIN);
        for (ExtensionHooks.MenuGroup g : groups) {
            JMenu one = new JMenu(Untrusted.text(g.owner().isEmpty() ? "OSERT Suite" : g.owner()));
            one.setFont(Ui.PLAIN);
            for (ExtensionHooks.MenuItem i : g.items()) {
                JMenuItem mi = new JMenuItem(Untrusted.text(i.label()));
                mi.setFont(Ui.PLAIN);
                Runnable act = i.action();
                mi.addActionListener(e -> act.run());
                one.add(mi);
            }
            all.add(one);
        }
        return all;
    }
}
