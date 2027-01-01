package osertsuite.core;

import java.nio.file.Path;

/**
 * A testing browser opened for an extension, with a profile folder of its own: its cookies, storage and cache are
 * shared with no other browser. It goes through the suite's proxy like the browser of Proxy > Intercept. It has a
 * window of its own, or none: one without a window is seen and used only through its DevTools protocol.
 */
public interface BrowserSession {

    /**
     * Where the browser's DevTools protocol is reached: a {@code ws://127.0.0.1:<port>/devtools/browser/<id>} address on
     * this computer only. The browser accepts a connection there from a program, not from a web page.
     */
    String debugAddress();

    /** The profile folder the browser was opened with. */
    Path profile();

    /** Whether the browser is still open. */
    boolean running();

    /** Close the browser. Its profile folder is left as it is. */
    void close();

    /** How a browser session is opened; the Proxy tool supplies it. */
    interface Opener {
        BrowserSession open(Path profile, String startUrl, boolean window) throws java.io.IOException;
    }
}
