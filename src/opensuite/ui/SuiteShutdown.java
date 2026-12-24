package opensuite.ui;

import opensuite.core.Debug;
import opensuite.core.SuiteContext;
import opensuite.core.ToolModule;

import java.util.List;

/** What closing the suite does once the project is saved, with a window or without one. */
final class SuiteShutdown {
    private SuiteShutdown() {}

    static void finish(SuiteContext ctx, List<ToolModule> tools) {
        // The project's settings go with it; the user's own come back.
        StateIO.closeProject(ctx);
        for (ToolModule m : tools) {
            try { m.shutdown(); }
            catch (Throwable e) {
                // Exit continues regardless, but a tool that failed to shut
                // down (a listener still bound, a socket left open, or an
                // Error out of its own code) is worth a trace rather than
                // silence, and must not keep the tools after it from
                // shutting down or hold the window open.
                Debug.error("tool '" + m.name() + "' failed to shut down", e);
            }
        }
        try { opensuite.proxy.EmbeddedBrowser.shutdown(); }
        catch (Throwable e) { Debug.error("the testing browser failed to close", e); }
        AutoBackup.onCleanExit(ctx);
    }
}
