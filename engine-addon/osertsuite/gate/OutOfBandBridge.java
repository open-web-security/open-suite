package osertsuite.gate;

import org.parosproxy.paros.control.Control;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;

/**
 * What OSERT Suite asks of the engine's out-of-band client beyond what the engine's own API offers: whether it is
 * registered with its server, to register now, and to ask the server at once what has called.
 *
 * <p>The client belongs to another add-on, so it is reached by name. The engine asks its server on a timer of its own,
 * first up to a minute after it started; a scan that ends before then would not hear of a call back. Asked here, the
 * client asks at once and hands what it hears to the rules that are waiting, before the answer is given.
 *
 * <p>The client builds its request for the server once and keeps it. Given another server it registers there and goes on
 * asking the first one; {@link #register} with {@code fresh} has it build the request again.
 */
final class OutOfBandBridge {

    private OutOfBandBridge() {}

    private static Object client() throws Exception {
        Object ext = Control.getSingleton().getExtensionLoader().getExtension("ExtensionOast");
        if (ext == null) throw new IllegalStateException("the engine has no out-of-band add-on");
        Object client = ext.getClass().getMethod("getInteractshService").invoke(ext);
        if (client == null) throw new IllegalStateException("the engine has no out-of-band client");
        return client;
    }

    private static boolean registered(Object client) throws Exception {
        return Boolean.TRUE.equals(client.getClass().getMethod("isRegistered").invoke(client));
    }

    private static void forgetRequest(Object client) throws Exception {
        Field kept = client.getClass().getDeclaredField("pollMsg");
        kept.setAccessible(true);
        synchronized (client) { kept.set(client, null); }
    }

    private static String why(Throwable e) {
        Throwable t = e instanceof InvocationTargetException && e.getCause() != null ? e.getCause() : e;
        String m = t.getMessage();
        return m == null || m.isBlank() ? t.getClass().getSimpleName() : m;
    }

    /**
     * Have the client registered with its server: it registers now if it is not. Empty when it is registered, or else why not.
     *
     * @param fresh the server has changed since the client last asked one: the request it kept for the earlier server is dropped
     */
    static String register(boolean fresh) {
        try {
            Object client = client();
            if (fresh || !registered(client)) forgetRequest(client);
            if (!registered(client)) client.getClass().getMethod("register").invoke(client);
            return registered(client) ? "" : "the server did not take the registration";
        } catch (Exception | LinkageError e) {
            return why(e);
        }
    }

    /**
     * The server no longer holds the client's registration, as after it was restarted: the client, which still takes itself
     * to be registered, registers again. It has the identifier it had, so what was sent out before is still its own.
     * Empty when it is registered, or else why not.
     */
    static String again() {
        try {
            Object client = client();
            synchronized (client) {
                client.getClass().getMethod("deregister").invoke(client);   // leaves it unregistered, whatever the server says to it
                forgetRequest(client);
                client.getClass().getMethod("register").invoke(client);
            }
            return registered(client) ? "" : "the server did not take the registration";
        } catch (Exception | LinkageError e) {
            return why(e);
        }
    }

    /** Ask the server now what has called, and hand it to the rules that wait for it. Empty when asked, or else why not. */
    static String poll() {
        try {
            Object client = client();
            if (!registered(client)) return "not registered with the server";
            Class<?> poller = Class.forName("org.zaproxy.addon.oast.services.interactsh.InteractshPoller", true, client.getClass().getClassLoader());
            Object once = poller.getConstructor(client.getClass()).newInstance(client);
            ((Runnable) once).run();
            return "";
        } catch (Exception | LinkageError e) {
            return why(e);
        }
    }
}
