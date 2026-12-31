package osertsuite.proxy;

import osertsuite.core.HttpService;

import java.net.InetAddress;
import java.util.regex.Pattern;

/**
 * Turns a host, a port and a protocol typed into the intercept's "Edit target" box into the {@link HttpService} the held
 * request is sent to. Only a plain ASCII host name, an IPv4 address or a bracketed IPv6 address is taken: whatever else could
 * be typed (a path, a scheme, user information, spaces, line breaks) is refused with a reason the dialog can show, so the
 * address that goes to the connection is always one a person meant.
 */
public final class TargetEdit {
    private TargetEdit() {}

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_-]*(?:\\.[A-Za-z0-9_][A-Za-z0-9_-]*)*");
    private static final Pattern NUMERIC = Pattern.compile("[0-9.]+");
    private static final Pattern IPV4 = Pattern.compile("(?:(?:25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])\\.){3}(?:25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])");
    private static final Pattern IPV6_CHARS = Pattern.compile("[0-9A-Fa-f:.]+");
    private static final Pattern PORT = Pattern.compile("[0-9]{1,5}");

    /**
     * @param host   a name, an IPv4 address, or an IPv6 address in brackets; surrounding spaces are ignored
     * @param port   1 to 65535, or empty (or null) for the port of the protocol: 443 with TLS, 80 without
     * @param secure whether the connection uses TLS
     * @throws IllegalArgumentException with a message fit to show to the person who typed it
     */
    public static HttpService parse(String host, String port, boolean secure) {
        String h = host == null ? "" : host.strip();
        if (h.isEmpty()) throw new IllegalArgumentException("Enter a host name or an IP address.");
        if (h.startsWith("[") || h.endsWith("]")) {
            if (!(h.startsWith("[") && h.endsWith("]")) || h.length() < 4)
                throw new IllegalArgumentException("An IPv6 address goes in brackets, like [::1].");
            String inner = h.substring(1, h.length() - 1);
            if (!IPV6_CHARS.matcher(inner).matches() || inner.indexOf(':') < 0 || inner.indexOf(':', inner.indexOf(':') + 1) < 0)
                throw new IllegalArgumentException("'" + h + "' is not an IPv6 address.");
            try { InetAddress.getByName(h); }   // a literal in brackets is parsed, never looked up
            catch (java.net.UnknownHostException e) { throw new IllegalArgumentException("'" + h + "' is not an IPv6 address."); }
            h = inner;
        } else if (!NAME.matcher(h).matches() || h.length() > 253 || longLabel(h)
                || NUMERIC.matcher(h).matches() && !IPV4.matcher(h).matches()) {
            throw new IllegalArgumentException("'" + show(h) + "' is not a host name. Type only the host, without a scheme, path or port.");
        }
        String p = port == null ? "" : port.strip();
        int n = secure ? 443 : 80;
        if (!p.isEmpty()) {
            if (!PORT.matcher(p).matches()) throw new IllegalArgumentException("The port is a number from 1 to 65535.");
            n = Integer.parseInt(p);
            if (n < 1 || n > 65535) throw new IllegalArgumentException("The port is a number from 1 to 65535.");
        }
        return new HttpService(h, n, secure);
    }

    private static boolean longLabel(String h) {
        for (String label : h.split("\\.")) if (label.length() > 63) return true;
        return false;
    }

    /** The text as typed, with anything that is not printable shown as a question mark, and cut short. */
    private static String show(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length() && i < 60; i++) {
            char c = s.charAt(i);
            b.append(c < 0x20 || c == 0x7f ? '?' : c);
        }
        return b.toString();
    }
}
