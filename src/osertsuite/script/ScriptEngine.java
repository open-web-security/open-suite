package osertsuite.script;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import osertsuite.core.Debug;
import osertsuite.core.HttpMessage;
import osertsuite.core.HttpService;
import osertsuite.script.api.HttpRequest;
import osertsuite.script.api.HttpRequestResponse;
import osertsuite.script.api.HttpResponse;
import osertsuite.script.api.Utilities;

/**
 * Compiles and runs the script library's scripts for the whole suite, one run
 * at a time, never on the caller's thread and within a time limit.
 */
public final class ScriptEngine {

    private static final long TIMEOUT_MILLIS = 10_000;
    private static final String STILL_RUNNING = "; it is still running, restart OSERT Suite to stop it";

    private final ScriptCompiler compiler;
    private final ScriptRunner runner;
    private final ReentrantLock oneAtATime = new ReentrantLock(true);
    private final AtomicBoolean warmed = new AtomicBoolean();
    private volatile Consumer<String> libraryOpener = name -> { };
    private volatile Runnable scanChecksOpener = () -> { };

    public ScriptEngine() { this(ToolProvider.getSystemJavaCompiler(), TIMEOUT_MILLIS); }

    /** @param compiler the Java compiler, or null when the runtime has none */
    public ScriptEngine(JavaCompiler compiler, long timeoutMillis) {
        this.compiler = new ScriptCompiler(compiler);
        this.runner = new ScriptRunner(timeoutMillis);
    }

    public ScriptCompiler compiler() { return compiler; }

    int abandonedThreads() { return runner.abandoned(); }

    /** Load the compiler in the background, once, so the first run does not wait for it. */
    public void warmUp() {
        if (!compiler.available() || !warmed.compareAndSet(false, true)) return;
        Thread t = new Thread(() -> compiler.compileCustomAction("int a = 0;"), "osertsuite-script-warmup");
        t.setDaemon(true);
        t.start();
    }

    /** How the script library shows a script by name; set by the tool that holds the library. */
    public void setLibraryOpener(Consumer<String> opener) { libraryOpener = opener; }

    public void openInLibrary(String name) { libraryOpener.accept(name); }

    /** How the custom scan checks tab is shown; set by the tool that holds it. */
    public void setScanChecksOpener(Runnable opener) { scanChecksOpener = opener; }

    public void openScanChecks() { scanChecksOpener.run(); }

    /**
     * Run a custom action on copies of a request and its response. Blocks until
     * the run ends, so call it off the event thread. It never throws.
     *
     * @param response  the response beside the request, or null
     * @param clipboard where the script's clipboard text goes
     * @param stop      set to end this run; a stop given before the run starts is kept
     */
    public RunResult runCustomAction(String source, HttpService svc, HttpMessage request, HttpMessage response,
                                     Consumer<String> clipboard, AtomicBoolean stop) {
        try {
            return run(source, svc, request, response, clipboard, stop);
        } catch (RuntimeException | LinkageError e) {
            Debug.error("script engine failed", e);
            return RunResult.failed(RunResult.Status.FAILED, "internal error: " + describe(e, null));
        }
    }

    private RunResult run(String source, HttpService svc, HttpMessage request, HttpMessage response,
                          Consumer<String> clipboard, AtomicBoolean stop) {
        oneAtATime.lock();
        try {
            if (runner.abandoned() >= ScriptRunner.MAX_ABANDONED) {
                return RunResult.failed(RunResult.Status.FAILED, ScriptRunner.MAX_ABANDONED
                        + " scripts are still running and could not be stopped; restart OSERT Suite to stop them");
            }
            if (stop.get()) return RunResult.failed(RunResult.Status.STOPPED, "stopped");
            Compiled<CustomActionFn> c = compiler.compileCustomAction(source);
            if (!c.ok()) return RunResult.failed(RunResult.Status.FAILED, String.join("\n", c.errors()));
            if (stop.get()) return RunResult.failed(RunResult.Status.STOPPED, "stopped");

            HttpRequestResponse rr = new HttpRequestResponse(HttpRequest.of(svc, request),
                    response == null ? null : HttpResponse.of(response));
            Utilities utilities = new Utilities(clipboard);
            ScriptRunner.Result<Void> ran = runner.call(() -> { c.fn().action(rr, utilities); return null; }, stop::get);
            String still = ran.abandoned() ? STILL_RUNNING : "";

            RunResult.Status status = switch (ran.outcome()) {
                case DONE -> ran.thrown() == null ? RunResult.Status.OK : RunResult.Status.FAILED;
                case TIMEOUT -> RunResult.Status.TIMEOUT;
                case STOPPED -> RunResult.Status.STOPPED;
            };
            String error = switch (ran.outcome()) {
                case DONE -> ran.thrown() == null ? null : describe(ran.thrown(), c.className());
                case TIMEOUT -> "stopped after " + runner.timeoutSeconds() + " s (time limit)" + still;
                case STOPPED -> "stopped" + still;
            };
            HttpMessage newRequest = status == RunResult.Status.OK && rr.replacement() != null ? rr.replacement().message() : null;
            return new RunResult(status, utilities.logLines(), utilities.logCut(), error, ran.millis(), newRequest);
        } finally {
            oneAtATime.unlock();
        }
    }

    static String describe(Throwable t, String className) {
        int line = ScriptCompiler.scriptLine(className, t.getStackTrace());
        return t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage())
                + (line > 0 ? " at line " + line : "");
    }
}
