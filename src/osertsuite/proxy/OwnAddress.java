package osertsuite.proxy;

import java.net.InetAddress;
import java.net.NetworkInterface;

/**
 * Whether a host name or address a client asked the proxy to reach is this machine. A request for a listener of the proxy itself, written
 * as {@code 127.1}, {@code [::1]}, {@code 0.0.0.0}, a trailing dot, the machine's own LAN address or a name that resolves to one, would
 * otherwise be forwarded to the proxy, which forwards it again: each hop holds a connection permit until the proxy has none left.
 */
final class OwnAddress {
    private OwnAddress() {}

    /**
     * True when a connection to {@code host} would arrive at a listener bound to {@code bound}: the target is that address, or the
     * wildcard address (which connects to this machine), or the listener is on every interface and the target is any address of this
     * machine. A name that cannot be resolved is not this machine. A service on the same port number at another address is not it.
     */
    static boolean reaches(String host, InetAddress bound) {
        InetAddress a = resolve(host);
        if (a == null) return false;
        if (a.isAnyLocalAddress()) return true;
        if (bound == null || bound.isAnyLocalAddress()) return a.isLoopbackAddress() || isInterface(a);
        return a.equals(bound);
    }

    /** True when {@code host} is, or resolves to, a loopback, wildcard or interface address of this machine; false when it cannot be resolved. */
    static boolean is(String host) {
        InetAddress a = resolve(host);
        return a != null && (a.isAnyLocalAddress() || a.isLoopbackAddress() || isInterface(a));
    }

    private static boolean isInterface(InetAddress a) {
        try { return NetworkInterface.getByInetAddress(a) != null; } catch (Exception e) { return false; }
    }

    private static InetAddress resolve(String host) {
        if (host == null || host.isBlank()) return null;
        String h = host.strip();
        if (h.startsWith("[") && h.endsWith("]")) h = h.substring(1, h.length() - 1);
        if (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        if (h.isEmpty()) return null;
        // As a send would find it: the user's DNS overrides first, then the suite's own lookup.
        try { return osertsuite.core.NetworkConfig.resolve(h); } catch (Exception e) { return null; }
    }
}
