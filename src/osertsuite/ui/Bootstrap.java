package osertsuite.ui;

import osertsuite.core.SuiteContext;
import osertsuite.core.ToolModule;
import javax.swing.SwingUtilities;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Registers every tool with the suite shell, in tab order. */
public final class Bootstrap {
    private Bootstrap() {}

    /** Registers every tool with the suite shell, in tab order, and returns the loader that runs extensions loaded at run time. */
    public static osertsuite.extensions.ExtensionLoader registerTools(SuiteContext ctx, SuiteFrame frame, Path home) throws Exception {
        // Extensions loaded at run time come and go after the window is built; their loader is made here so it lives as long as the shell,
        // and keeps its list under the home folder so the extensions load again next time.
        osertsuite.extensions.ExtensionLoader extensions =
                new osertsuite.extensions.ExtensionLoader(ctx, frame, home.resolve("extensions.tsv"));

        for (ToolModule m : builtInTools(ctx, extensions)) frame.register(m);

        registerEngagementActions(ctx);
        return extensions;
    }

    /** The tools the suite is made of, in the order of their tabs. WebSockets lives under Proxy; session handling is a window from the menu. */
    private static List<ToolModule> builtInTools(SuiteContext ctx, osertsuite.extensions.ExtensionLoader extensions) {
        List<ToolModule> tools = new ArrayList<>(List.of(
                new osertsuite.dashboard.DashboardTool(),
                new osertsuite.target.TargetTool(),
                new osertsuite.proxy.ProxyTool(),
                new osertsuite.scanner.ScannerTool(),
                new osertsuite.intruder.IntruderTool(ctx),
                new osertsuite.repeater.RepeaterTool(),
                new osertsuite.collaborator.CollaboratorTool(),
                new osertsuite.sequencer.SequencerTool(),
                new osertsuite.decoder.DecoderTool(),
                new osertsuite.comparer.ComparerTool(),
                new osertsuite.logger.LoggerTool(),
                new osertsuite.organizer.OrganizerTool(),
                new osertsuite.mcp.AgentsTool(),
                new osertsuite.locator.LocatorTool()));
        if (extensions != null) tools.add(new osertsuite.extensions.ExtensionsTool(extensions));
        tools.add(new osertsuite.discover.DiscoverTool());
        return tools;
    }

    /**
     * The same tools with no window: each is registered and set up, and none is asked for its tabs.
     * Extensions are not loaded, for their tabs and menus have no window to join.
     */
    static List<ToolModule> registerHeadless(SuiteContext ctx) {
        List<ToolModule> tools = builtInTools(ctx, null);
        for (ToolModule m : tools) ctx.registerTool(m);
        for (ToolModule m : tools) m.init(ctx);
        registerEngagementActions(ctx);
        return tools;
    }

    /**
     * Right-click actions that open their own window (engagement tools),
     * surfaced through the context menu rather than as main tabs.
     */
    private static void registerEngagementActions(SuiteContext ctx) {
        // Registered in the order the submenu lists them.
        ctx.registerSink("find references", (svc, req, resp, cap) -> SwingUtilities.invokeLater(() ->
                new osertsuite.engagement.FindWindow(ctx, osertsuite.engagement.FindWindow.Kind.REFERENCES, svc, req).setVisible(true)));
        ctx.registerSink("find comments", (svc, req, resp, cap) -> SwingUtilities.invokeLater(() ->
                new osertsuite.engagement.FindWindow(ctx, osertsuite.engagement.FindWindow.Kind.COMMENTS, svc, req).setVisible(true)));
        ctx.registerSink("find scripts", (svc, req, resp, cap) -> SwingUtilities.invokeLater(() ->
                new osertsuite.engagement.FindWindow(ctx, osertsuite.engagement.FindWindow.Kind.SCRIPTS, svc, req).setVisible(true)));
        ctx.registerSink("analyse target", (svc, req, resp, cap) -> SwingUtilities.invokeLater(() ->
                new osertsuite.engagement.AnalysisWindow(ctx, svc, req).setVisible(true)));
        ctx.registerSink("compare site maps", (svc, req, resp, cap) -> SwingUtilities.invokeLater(() ->
                new osertsuite.engagement.CompareSiteMapsWindow(ctx, svc, req).setVisible(true)));
        ctx.registerSink("CSRF PoC", (svc, req, resp, cap) ->
                SwingUtilities.invokeLater(() -> new osertsuite.csrf.CsrfWindow(ctx, svc, req).setVisible(true)));
        ctx.registerSink("clickjacking PoC", (svc, req, resp, cap) ->
                SwingUtilities.invokeLater(() -> new osertsuite.clickjack.ClickjackWindow(ctx, svc, req).setVisible(true)));
        ctx.registerSink("content discovery", (svc, req, resp, cap) ->
                SwingUtilities.invokeLater(() -> new osertsuite.discovery.DiscoveryWindow(ctx, svc).setVisible(true)));
    }
}
