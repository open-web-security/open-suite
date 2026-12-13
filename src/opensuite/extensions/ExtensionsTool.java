package opensuite.extensions;

import opensuite.core.SuiteContext;
import opensuite.core.ToolModule;
import opensuite.ui.SettingsDialog;
import opensuite.ui.SuiteFrame;

import javax.swing.*;

/**
 * Extensions tool: load and manage add-ons that customise the suite.
 * Six sub-tabs: Installed (what is loaded), Store (the engine's marketplace),
 * APIs (the module contract), Custom scan checks and Script library (user
 * scripts, one function or all), and the settings launcher.
 */
public class ExtensionsTool implements ToolModule {

    private final ExtensionLoader extensions;
    private SuiteContext ctx;

    /** @param extensions the loader that runs the extensions listed under Installed, made by the shell so it outlives this tool's tab. */
    public ExtensionsTool(ExtensionLoader extensions) { this.extensions = extensions; }

    @Override public String name() { return "extensions"; }

    @Override public boolean alwaysTabbed() { return true; }

    @Override public void init(SuiteContext ctx) {
        this.ctx = ctx;
        SettingsDialog.register("Extensions", () -> new CoreExtensionSettingsPanel(ctx.settings()));
    }

    /** What Check compiles a script as, for each kind that can be checked. */
    private static java.util.function.BiFunction<opensuite.script.ScriptKind, String, java.util.List<String>> checker(SuiteContext ctx) {
        if (ctx == null) return null;
        return (kind, source) -> kind.runnable() ? ctx.scripts().compiler().compile(kind, source).errors() : null;
    }

    @Override public Tab[] tabs() {
        JComponent settings = ctx == null ? new JPanel()
                : SettingsDialog.launcher(ctx, "Extensions", "Extensions settings",
                        "Startup and load behaviour for extensions, and the Java, Python and Ruby runtimes they use, are configured under Settings > Extensions.");
        ScriptLibraryPanel library = new ScriptLibraryPanel(null,
                "Script library",
                "A script is a small piece of Java that a tool runs to do a job: a filter, a custom action, a custom column or a scan check. The library keeps your scripts in one place, ready to load into any tool that takes them.",
                "Customize Open Suite with Java-based scripts",
                "To begin, create a script or import one. For ideas, start from a built-in template or look through the ready-made scripts in the project's GitHub repository.",
                checker(ctx));
        // "edit script" in a custom actions panel opens the script here.
        if (ctx != null) ctx.scripts().setLibraryOpener(script -> {
            if (ctx.frame() instanceof SuiteFrame frame) frame.selectTool(name());
            library.reveal(script);
        });
        ScriptLibraryPanel scanChecks = new ScriptLibraryPanel(
                opensuite.script.ScriptKind.SCAN_CHECK,
                "Custom scan checks",
                "Extend the scanner with your own checks. A custom scan check is a script that inspects a request "
              + "and its response and reports issues. Enabled checks read each response a scan crawls, and proxied responses while live audit is on, in scope. During a scan a check can also send requests of its own, to the server of the message it is checking and at most " + opensuite.script.api.Http.MAX_REQUESTS + " for each message; on proxied responses and the history it sends nothing.",
                "Extend the scanner with custom scan checks",
                "Write a check once and the scanner applies it to each response it sees. To get started, add the sample, create a new check or import one.",
                checker(ctx), ctx == null ? null : new ScanCheckControls(ctx.scanChecks()));
        if (ctx != null) ctx.scripts().setScanChecksOpener(() -> {
            if (ctx.frame() instanceof SuiteFrame frame) frame.selectTool(name());
            scanChecks.showTab();
        });
        return new Tab[]{
                new Tab("Installed", new InstalledPanel(extensions)),
                new Tab("Store", new StorePanel()),
                new Tab("APIs", new ApisPanel(ctx == null ? null : ctx.settings())),
                new Tab("Custom scan checks", scanChecks),
                new Tab("Script library", library),
                new Tab("Extensions settings", settings),
        };
    }
}
