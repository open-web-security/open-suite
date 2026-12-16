package opensuite.ui;

import java.awt.Desktop;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Which addresses the suite hands to the system to open when a link in one of its pages is clicked,
 * and the opening of them. A page can hold any link, and the system opens a file, a share or a
 * program as readily as a site; on Windows an address on another machine sends the user's login hash
 * with it. So only a plain web address goes: {@code http} or {@code https}, a host written in ASCII
 * (an address, a name with letters, digits, dots, hyphens and underscores, or an IPv6 address without a
 * zone), no user name before it (which a browser shows as part of the page's own name), a port that is
 * a port, and no space, control character or backslash anywhere, which a browser reads in ways a check
 * of the front of the text does not. What follows the host is written out in ASCII, as a browser would.
 * A host in letters outside ASCII has to be written in its {@code xn--} form.
 */
public final class WebLinks {
    private WebLinks() {}

    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9._-]+");
    private static final Pattern IPV6 = Pattern.compile("(?=.*:)[0-9A-Fa-f:.]+");
    private static final Pattern PORT = Pattern.compile("\\d{1,5}");
    private static final int MOST_PORT = 65535;
    private static final String KEPT_IN_TAIL = "!#$&'()*+,/:;=?@-._~%";

    /**
     * The address as it is opened, or null when it is not one to open: trimmed, with what follows the host
     * written in ASCII (a character a URI does not take is written as its bytes, as a browser sends it).
     */
    public static String checked(String url) {
        if (url == null) return null;
        String u = url.trim();
        for (int i = 0; i < u.length(); i++) {
            char c = u.charAt(i);
            if (c <= ' ' || c == 0x7f || c == '\\') return null;
        }
        String lower = u.toLowerCase(Locale.ROOT);
        int schemeEnd = lower.startsWith("https://") ? 8 : lower.startsWith("http://") ? 7 : -1;
        if (schemeEnd < 0) return null;
        int authorityEnd = schemeEnd;
        while (authorityEnd < u.length() && "/?#".indexOf(u.charAt(authorityEnd)) < 0) authorityEnd++;
        String authority = u.substring(schemeEnd, authorityEnd);
        if (!authorityIsPlain(authority)) return null;
        String result = u.substring(0, authorityEnd) + encodeTail(u.substring(authorityEnd));
        try { new URI(result); } catch (URISyntaxException e) { return null; }
        return result;
    }

    /** {@code host} or {@code host:port}, or the same with an IPv6 address in brackets; no user name, no zone, no empty host. */
    private static boolean authorityIsPlain(String authority) {
        String host = authority, port = null;
        if (authority.startsWith("[")) {
            int close = authority.indexOf(']');
            if (close < 0) return false;
            host = authority.substring(1, close);
            String rest = authority.substring(close + 1);
            if (!rest.isEmpty()) { if (!rest.startsWith(":")) return false; port = rest.substring(1); }
            if (!IPV6.matcher(host).matches()) return false;
        } else {
            int colon = authority.lastIndexOf(':');
            if (colon >= 0) { host = authority.substring(0, colon); port = authority.substring(colon + 1); }
            if (!HOST.matcher(host).matches()) return false;
        }
        if (port == null) return true;
        return PORT.matcher(port).matches() && Integer.parseInt(port) <= MOST_PORT;
    }

    /** The path, query and fragment, with what a URI does not take written as percent-escapes of its UTF-8 bytes. */
    private static String encodeTail(String tail) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tail.length(); ) {
            int cp = tail.codePointAt(i);
            int len = Character.charCount(cp);
            char c = tail.charAt(i);
            if (c == '%' && i + 2 < tail.length() && isHex(tail.charAt(i + 1)) && isHex(tail.charAt(i + 2))) sb.append(c);
            else if (c < 0x80 && (Character.isLetterOrDigit(c) || KEPT_IN_TAIL.indexOf(c) >= 0) && c != '%') sb.append(c);
            else for (byte b : new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8)) sb.append('%').append(String.format("%02X", b & 0xff));
            i += len;
        }
        return sb.toString();
    }

    private static boolean isHex(char c) { return Character.digit(c, 16) >= 0 && c < 0x80; }

    /** Whether {@code url} is a web address the suite opens. */
    public static boolean isWebAddress(String url) { return checked(url) != null; }

    /**
     * Hand a web address to the system's browser; false when the address is not one to open, or nothing
     * could be started. No dialog: the caller says what a refusal means in its own place.
     */
    public static boolean launch(String url) {
        String checked = checked(url);
        if (checked == null) return false;
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(checked));
                return true;
            }
        } catch (Exception ignored) { }
        // Desktop.browse is frequently a no-op on Linux (especially Wayland), so
        // fall back to the system URL opener.
        for (String[] cmd : openers(checked, opensuite.core.Os.MAC)) {
            try { new ProcessBuilder(cmd).start(); return true; } catch (Exception ignored) { }
        }
        return false;
    }

    /** Open a web address; any other kind is not opened, and the user is told so in a dialog. */
    public static void open(String url) { open(url, WebLinks::refused); }

    /** As {@link #open(String)}, saying to {@code refusal} what it will not open. */
    static void open(String url, Consumer<String> refusal) {
        if (checked(url) == null) refusal.accept(String.valueOf(url));
        else launch(url);
    }

    /** The commands that open an address when the desktop will not, in the order they are tried. */
    static String[][] openers(String url, boolean mac) {
        return mac ? new String[][]{{"/usr/bin/open", url}}
                   : new String[][]{{"xdg-open", url}, {"gio", "open", url}, {"x-www-browser", url}};
    }

    /** What the dialog of a refused link says. */
    static String refusalText(String url) {
        String shown = url.length() > 200 ? url.substring(0, 200) + "..." : url;
        boolean letters = url.chars().anyMatch(c -> c > 0x7e);
        return "This link was not opened because it is not a plain http or https address:\n" + Untrusted.text(shown)
                + (letters ? "\nA host written in letters outside ASCII has to be written in its xn-- form." : "");
    }

    private static final AtomicBoolean SHOWING = new AtomicBoolean();

    /** Tell the user a link was not opened; one dialog at a time, whatever the number of clicks. */
    private static void refused(String url) {
        if (java.awt.GraphicsEnvironment.isHeadless()) { opensuite.core.Debug.log("a link was not opened: " + url); return; }
        if (!SHOWING.compareAndSet(false, true)) return;
        javax.swing.SwingUtilities.invokeLater(() -> {
            try {
                javax.swing.JOptionPane pane = refusalPane(url);
                javax.swing.JDialog dialog = pane.createDialog(java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow(), REFUSAL_TITLE);
                dialog.setVisible(true);   // waits for the answer
                dialog.dispose();
                answered(pane.getValue(), url, WebLinks::toClipboard);
            } finally { SHOWING.set(false); }
        });
    }

    static final String REFUSAL_TITLE = "Open Suite", COPY = "Copy address", CLOSE = "Close";

    /** The message of a link that was not opened, with its two buttons; Close is the one a key press takes. */
    static javax.swing.JOptionPane refusalPane(String url) {
        Object[] choices = { COPY, CLOSE };
        return new javax.swing.JOptionPane(refusalText(url), javax.swing.JOptionPane.INFORMATION_MESSAGE, javax.swing.JOptionPane.DEFAULT_OPTION, null, choices, choices[1]);
    }

    /** What the user's answer does: the address goes to {@code clipboard} when Copy address was chosen, and nowhere otherwise. */
    static void answered(Object choice, String url, Consumer<String> clipboard) {
        if (COPY.equals(choice)) clipboard.accept(url);
    }

    private static void toClipboard(String url) {
        try { java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(url), null); }
        catch (Exception | java.lang.Error ignored) { }
    }
}
