package osertsuite.ui;

import osertsuite.core.Debug;
import osertsuite.core.SuiteContext;
import osertsuite.core.ToolModule;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/**
 * OSERT Suite with no window ({@code --headless}): the same tools, the proxy
 * listeners, the REST API and the MCP server, with the project named on the
 * command line. Every tool is set up as it is with a window, and none is asked
 * for its tabs. What each service does is what it does today: a change an
 * agent asks for that needs an answer is refused, because there is no one to
 * ask.
 *
 * <p>It is stopped with the system's stop signal (Ctrl+C, SIGTERM): the
 * project is saved on the way out, as closing the window does.
 */
public final class HeadlessMain {
    private HeadlessMain() {}

    /** A suite that is up with no window. */
    public static final class Running {
        private final SuiteContext ctx;
        private final List<ToolModule> tools;
        private boolean stopped;
        private volatile Thread autosave;

        private Running(SuiteContext ctx, List<ToolModule> tools) { this.ctx = ctx; this.tools = tools; }

        public SuiteContext context() { return ctx; }

        /** Save the project and stop everything; harmless when done twice. */
        public synchronized void stop() {
            if (stopped) return;
            stopped = true;
            Thread a = autosave;
            if (a != null) a.interrupt();
            // No new request may arrive while the project is written.
            ctx.restApi().close();
            ctx.mcp().close();
            settle();
            File project = ctx.projectFile();
            if (project != null) {
                try { StateIO.save(ctx, project); }
                // Nobody can be asked whether to leave without saving; the project streams to its file as it goes, so say so and go on.
                catch (Exception e) { System.err.println("Could not save the project to " + project + ": " + e.getMessage()); }
            }
            SuiteShutdown.finish(ctx, tools);
        }

        /**
         * Let the event thread finish what it has been given: a request sent to a tool is in the tool, and so in the project,
         * only once that is done. Not waited for without end, as a stop has to come to one.
         */
        private static void settle() {
            if (javax.swing.SwingUtilities.isEventDispatchThread()) return;
            CountDownLatch done = new CountDownLatch(1);
            javax.swing.SwingUtilities.invokeLater(done::countDown);
            try { if (!done.await(10, java.util.concurrent.TimeUnit.SECONDS)) Debug.log("the event thread is busy: saving without waiting for it"); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    /** Start the suite and wait until the process is told to stop. */
    public static void run(String[] args) {
        Running running;
        try {
            running = start(args, Path.of(System.getProperty("user.home"), ".osertsuite"));
        } catch (Throwable t) {
            Debug.error("startup failed", t);
            System.err.println("OSERT Suite could not start: " + t);
            System.exit(1);
            return;
        }
        Running r = running;
        CountDownLatch done = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> { r.stop(); done.countDown(); }, "headless-shutdown"));
        SuiteContext ctx = r.context();
        System.out.println("osertsuite-headless-ready proxy=" + ctx.proxyPort() + " rest=" + ctx.restApi().port()
                + " mcp=" + (ctx.mcp().running() ? ctx.mcp().endpoint() : "off")
                + " project=" + (ctx.projectFile() == null ? "temporary" : ctx.projectFile())
                + " headless=" + java.awt.GraphicsEnvironment.isHeadless());
        System.out.flush();
        try { done.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    /** Set the suite up and open the project the arguments name; the caller says when to stop it. */
    static Running start(String[] args, Path home) throws Exception {
        File project = projectNamed(args);   // before anything starts: a wrong name should not leave a half-started suite
        osertsuite.core.PrivateFiles.ensureDirectory(home);
        SuiteContext ctx = new SuiteContext();
        ctx.store().useDiskStore(home.resolve("traffic"));
        ctx.wsStore().useDiskStore(home.resolve("ws-traffic"));
        SuiteWiring.bind(ctx);
        List<ToolModule> tools = onEventThread(() -> Bootstrap.registerHeadless(ctx));
        ctx.restApi().sync();   // listens only if Settings > Suite > REST API has it running
        ctx.mcp().sync();       // listens only while Settings > AI has it on and there is an agent to serve
        // Settings > Suite > Performance: the memory limit goes to the launchers, the log runs while ticked.
        osertsuite.core.Launch.writeMemoryFile(ctx.settings(), home);
        ctx.settings().addListener(key -> {
            if (key == null || key.startsWith("perf.memory.")) osertsuite.core.Launch.writeMemoryFile(ctx.settings(), home);
        });
        osertsuite.core.Launch.startPerformanceLog(ctx);
        AutoBackup.start(ctx);   // Settings > Project > Automatic backup
        Running running = new Running(ctx, tools);
        try {
            open(ctx, project);
            // A session bound to a project file is written back every 30 seconds when something changed, as it is with a window, so a
            // process that is killed costs half a minute at most.
            Thread autosave = new Thread(() -> {
                while (true) {
                    try { Thread.sleep(30_000); } catch (InterruptedException e) { return; }
                    try { StateIO.autosave(ctx); } catch (RuntimeException e) { Debug.error("autosave failed", e); }
                }
            }, "headless-autosave");
            autosave.setDaemon(true);
            autosave.start();
            running.autosave = autosave;
        } catch (Exception e) {
            running.stop();
            throw e;
        }
        return running;
    }

    /**
     * Do this on the event thread and wait for it. The tools are made of components, window or not, and their timers, and
     * what their listeners hand on, run there from the moment they exist: built on another thread, both would change the
     * same lists at once.
     */
    private static <T> T onEventThread(java.util.concurrent.Callable<T> work) throws Exception {
        if (javax.swing.SwingUtilities.isEventDispatchThread()) return work.call();
        java.util.concurrent.FutureTask<T> task = new java.util.concurrent.FutureTask<>(work);
        javax.swing.SwingUtilities.invokeLater(task);
        try { return task.get(); }
        catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof Error x) throw x;
            throw (Exception) e.getCause();
        }
    }

    /**
     * The project file the arguments name, or null when none is named. A name that is not a project file is an error rather
     * than a temporary session: with no one watching, work saved nowhere would be lost on exit.
     */
    static File projectNamed(String[] args) {
        File file = Main.projectArg(args);
        if (file != null) return file;
        for (String a : args) {
            if (a != null && !a.startsWith("--"))
                throw new IllegalArgumentException("\"" + a + "\" is not a project file: a project file ends in " + StateIO.EXT);
        }
        return null;
    }

    /** Open the project file, or make it when it is not there yet; with none named the session is a temporary one. */
    private static void open(SuiteContext ctx, File file) throws Exception {
        if (file == null) return;
        String name = file.getName();
        if (file.exists()) {
            int n = StateIO.restore(ctx, file);
            // As on the first screen, a reopened project's scans and live tasks wait to be resumed (by an agent, here).
            if (ctx.settings().getBool("startup.pauseTasks", true)) ctx.pauseAllTasks();
            ctx.setProjectFile(file);
            RecentProjects.record(name, file);
            ctx.alert("suite", "Opened project " + name + " (" + n + " items)");
        } else {
            StateIO.bindNew(ctx, file, StateIO.SaveOptions.fromSettings(ctx));
            ctx.setProjectFile(file);
            RecentProjects.record(name, file);
            ctx.alert("suite", "New project: " + name);
        }
    }
}
