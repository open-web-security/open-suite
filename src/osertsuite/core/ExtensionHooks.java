package osertsuite.core;

import java.util.List;

/**
 * What an extension can add to the suite's own screens and traffic, besides a
 * tool of its own: a tab in the message editor, items in the right-click
 * menus, and a handler that sees every request and response the suite sends.
 * Each is registered in {@code init} through {@link SuiteContext} and taken
 * away again when the extension is removed.
 *
 * <p>The suite waits for these, so a call into an extension's hook runs on the
 * extension's own thread within a time limit. One that is late or throws counts
 * as having nothing to add: the tab is left out, the menu has no items from it,
 * the message goes on unchanged. The extension's row says what happened.
 */
public final class ExtensionHooks {
    private ExtensionHooks() {}

    /** How long the message editor waits for an extension's tab. */
    public static final long EDITOR_MILLIS = 2000;
    /** How long a right-click menu waits for an extension's items. */
    public static final long MENU_MILLIS = 1000;
    /** How long a request or response waits for an extension's handler. */
    public static final long TRAFFIC_MILLIS = 5000;

    /** Makes the tab an extension adds to each message editor. */
    public interface EditorTabFactory {
        /**
         * A tab for one new editor: an editor of requests or of responses, and
         * whether the user can change what it shows. Null adds no tab to it.
         */
        EditorTab create(boolean request, boolean editable);
    }

    /** An extension's tab in one message editor, beside Pretty, Raw and Hex. */
    public interface EditorTab {
        /** The tab's caption. Read once, when the tab is made. */
        String caption();

        /** What the tab shows. Read once, when the tab is made. */
        javax.swing.JComponent component();

        /** Whether the tab is offered for this message. Asked each time the editor is given a message. */
        boolean enabledFor(HttpService service, HttpMessage message);

        /** The message the editor holds, given each time the tab is chosen. The tab may keep it. */
        void setMessage(HttpService service, HttpMessage message);

        /**
         * The message as changed in the tab, or null when it was not changed.
         * Asked only in an editor the user can change, when the user leaves the
         * tab or the editor's message is taken (to send it, for one).
         */
        HttpMessage edited();
    }

    /** Adds items to the right-click menus of the history, the site map and the message editors. */
    public interface MenuItemsProvider {
        /** The items to show for what was right-clicked; empty or null for none. */
        List<MenuItem> menuItems(MenuContext context);
    }

    /** One item in a right-click menu. Its action runs on the extension's thread when the item is chosen. */
    public record MenuItem(String label, Runnable action) {}

    /**
     * What a right-click menu was opened on: the tool, the history items chosen
     * (empty in a message editor), and in a message editor the message it holds
     * and the selection in the view shown (start equal to end when there is none).
     */
    public record MenuContext(String tool, List<LogEntry> selected, HttpService service, HttpMessage message,
                              int selectionStart, int selectionEnd) {
        public MenuContext {
            tool = tool == null ? "" : tool;
            selected = selected == null ? List.of() : List.copyOf(selected);
        }

        /** For items chosen in a table. */
        public static MenuContext ofItems(String tool, List<LogEntry> selected) {
            return new MenuContext(tool, selected, null, null, 0, 0);
        }

        /** For a message editor. */
        public static MenuContext ofEditor(String tool, HttpService service, HttpMessage message, int start, int end) {
            return new MenuContext(tool, List.of(), service, message == null ? null : message.copy(), start, end);
        }
    }

    /**
     * Sees each request the suite sends, from any tool, the proxy included, and
     * each response that comes back, and may change them. Returning null leaves
     * the message as it was. The tool is the one that sent it: "proxy",
     * "repeater", "intruder", "sequencer" and so on. A message a handler
     * returns is copied, on the extension's thread, as it is returned: the suite
     * never keeps the buffer the handler built it on.
     */
    public interface TrafficHandler {
        /** The request about to be sent; the one to send instead, or null to send it unchanged. */
        default HttpMessage request(String tool, HttpService service, HttpMessage request) { return null; }

        /** The response that came back; the one to use instead, or null to keep it. */
        default HttpMessage response(String tool, HttpService service, HttpMessage request, HttpMessage response) { return null; }
    }

    /** One extension's items for one menu, under its name. */
    public record MenuGroup(String owner, List<MenuItem> items) {}
}
